#!/usr/bin/env python3
"""Write darija_voice_kaggle.ipynb next to this file. Usage: build_notebook.py"""
import json, os
HERE = os.path.dirname(os.path.abspath(__file__))
PREP = open(os.path.join(HERE, "prepare_darija_voice_data.py"), encoding="utf-8").read()
cells = []
def md(t): cells.append({"cell_type": "markdown", "metadata": {}, "source": t.strip("\n").splitlines(True)})
def code(t): cells.append({"cell_type": "code", "metadata": {}, "execution_count": None, "outputs": [], "source": t.strip("\n").splitlines(True)})

md("""
# Train a Moroccan Darija voice for Alal (Piper, medium)

Fine-tunes a Piper voice on one speaker of the DODa Darija recordings (CC BY 4.0), the same recipe
as the `darija_m1` voice Alal already ships. Nothing here touches the phone or the app.

**Before you run it**
1. Settings panel: *Accelerator* = **GPU T4 x1** (one GPU), *Internet* = **On**, *Persistence* = off.
2. Use **Save Version > Save & Run All (Commit)**, not the interactive editor, so it runs unattended.
3. One run trains for about 11 hours and then exports a voice you can already listen to.
4. To continue training: open the notebook, **Add Input > Notebook Output > this notebook's last
   version**, then Save & Run All again. It finds `last.ckpt` in the input and resumes. Repeat until
   the log says `TRAINING COMPLETE`.

The files to bring back are in the Output tab under `voice/`: the `.onnx`, the `.onnx.json` and
`voice_files.txt` (sizes and SHA-256).
""")
code("""
# ---- Settings ----
SPEAKER = "F1"            # F1 F2 F3 F4 (women), M1 M2 M3 (men). F1 has the most audio: 2,000 clips, 1.2 h
VOICE = f"ary_MA-darija_{SPEAKER.lower()}-medium"
MAX_EPOCHS = 800          # fixed for the whole training: the learning-rate schedule is derived from it
SESSION_HOURS = 11.0      # stop training this long into a session, leaving time to export (Kaggle limit: 12 h)
BATCH_SIZE = 16

# Pinned sources
PIPER_REPO = "https://github.com/OHF-Voice/piper1-gpl.git"
PIPER_COMMIT = "cb32f9bd2cbb308aa01bb2c5503190654d22641d"
DATA_REPO = "Jip7e/doda-darija-cosyvoice2"
DATA_REV = "7422aa256079fc0368753534be7cbc8fe2d3bf4a"
BASE_REPO = "rhasspy/piper-checkpoints"
BASE_REV = "92247fa0cf778b8c0bf448319d3cd1db1e0d03e3"
BASE_FILE = "ar/ar_JO/kareem/medium/epoch=5079-step=1682020.ckpt"
BASE_SHA256 = "0c35979d7c8000f5dbd87a7975e593bb45b2c7e36512324a2641b8bda1410171"

import os, time
T0 = time.time()
WORK = "/kaggle/working" if os.path.isdir("/kaggle/working") else os.path.abspath("work")
SCRATCH = "/kaggle/temp" if os.path.isdir("/kaggle") else os.path.join(WORK, "temp")
os.makedirs(SCRATCH, exist_ok=True); os.makedirs(f"{WORK}/voice", exist_ok=True)
print(VOICE, WORK, SCRATCH)
""")
md("## 1. Install the training code")
code("""
import subprocess, sys
def sh(cmd, **kw):
    print("$", cmd); subprocess.run(cmd, shell=True, check=True, executable="/bin/bash", **kw)
sh("apt-get -qq update && apt-get -qq install -y build-essential cmake ninja-build > /dev/null")
if not os.path.isdir(f"{SCRATCH}/piper1-gpl"):
    sh(f"git clone -q {PIPER_REPO} {SCRATCH}/piper1-gpl && cd {SCRATCH}/piper1-gpl && git checkout -q {PIPER_COMMIT}")
# Keep the torch build that is already installed (it matches the GPU drivers).
sh(f"cd {SCRATCH}/piper1-gpl && pip install -q -e '.[train]' pyarrow soundfile huggingface_hub && ./build_monotonic_align.sh > /dev/null && python3 setup.py build_ext --inplace > /dev/null")
import torch
print("torch", torch.__version__, "cuda", torch.cuda.is_available(), torch.cuda.get_device_name(0) if torch.cuda.is_available() else "")
assert torch.cuda.is_available(), "Turn on the GPU T4 accelerator in the notebook settings."
assert hasattr(torch.jit, "script"), "This torch is too new for the training code: run  pip install 'torch==2.8.0'  in this cell and restart."
""")
md("## 2. Get the recordings of one speaker")
code("%%writefile prepare_darija_voice_data.py\n" + PREP)
code("""
from huggingface_hub import snapshot_download, hf_hub_download
data_dir = snapshot_download(DATA_REPO, repo_type="dataset", revision=DATA_REV, allow_patterns=["train/parquet/parquet_*.tar"], local_dir=f"{SCRATCH}/doda")
sh(f"python3 prepare_darija_voice_data.py {SCRATCH}/doda/train/parquet {SPEAKER} {SCRATCH}/data")
sh(f"head -3 {SCRATCH}/data/metadata.csv")
""")
md("## 3. Base checkpoint, or the checkpoint of the previous session")
code("""
import glob, hashlib, shutil
def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""): h.update(block)
    return h.hexdigest()

previous = sorted(glob.glob("/kaggle/input/**/last.ckpt", recursive=True), key=os.path.getmtime)
RESUME = previous[-1] if previous else None
if RESUME:
    print("Resuming from", RESUME)
    START = f"--ckpt_path '{RESUME}'"
else:
    base = hf_hub_download(BASE_REPO, BASE_FILE, repo_type="dataset", revision=BASE_REV, local_dir=f"{SCRATCH}/base")
    assert sha256(base) == BASE_SHA256, "The base checkpoint is not the expected file."
    print("Starting from the Arabic base voice")
    START = f"--model.warmstart_ckpt '{base}'"
""")
md("## 4. Train")
code("""
left = SESSION_HOURS * 3600 - (time.time() - T0)
assert left > 1800, "Not enough session time left to train."
max_time = "00:%02d:%02d:00" % (int(left // 3600), int(left % 3600 // 60))
RUN = f"{SCRATCH}/run"
cmd = f\"\"\"cd {SCRATCH}/piper1-gpl && python3 -m piper_tts.train fit \\
  --data.voice_name {VOICE} --data.csv_path {SCRATCH}/data/metadata.csv --data.audio_dir {SCRATCH}/data/wav \\
  --model.sample_rate 22050 --data.espeak_voice ar --data.cache_dir {SCRATCH}/cache \\
  --data.config_path {WORK}/voice/{VOICE}.onnx.json --data.batch_size {BATCH_SIZE} --data.num_workers 2 \\
  --trainer.max_epochs {MAX_EPOCHS} --trainer.max_time {max_time} --trainer.accelerator gpu --trainer.devices 1 \\
  --trainer.default_root_dir {RUN} --trainer.enable_progress_bar false --trainer.log_every_n_steps 50 \\
  --model.mos_metric none {START}\"\"\"
print(max_time)
sh(cmd)
""")
md("## 5. Export the voice and keep what the next session needs")
code("""
lasts = sorted(glob.glob(f"{RUN}/**/last.ckpt", recursive=True), key=os.path.getmtime)
assert lasts, "Training wrote no checkpoint."
last = lasts[-1]
ckpt = torch.load(last, map_location="cpu", weights_only=False)
epoch = int(ckpt["epoch"]) + 1; del ckpt  # stored as the index of the last finished epoch
onnx = f"{WORK}/voice/{VOICE}.onnx"
sh(f"cd {SCRATCH}/piper1-gpl && python3 -m piper_tts.train.export_onnx --checkpoint '{last}' --output-file '{onnx}'")
shutil.copy(last, f"{WORK}/last.ckpt")   # the only checkpoint kept: attach this output to continue
with open(f"{WORK}/voice/voice_files.txt", "w") as f:
    f.write(f"voice {VOICE}\\nspeaker {SPEAKER}\\nepochs_done {epoch} of {MAX_EPOCHS}\\n")
    for p in (onnx, onnx + ".json"):
        f.write(f"{os.path.basename(p)} {os.path.getsize(p)} bytes sha256 {sha256(p)}\\n")
print(open(f"{WORK}/voice/voice_files.txt").read())
print("TRAINING COMPLETE" if epoch >= MAX_EPOCHS else f"NOT FINISHED: {epoch} of {MAX_EPOCHS} epochs. Attach this version's output and run again.")
""")
md("## 6. Listen")
code("""
from IPython.display import Audio, display
SENTENCES = ["السلام عليكم. كيف داير اليوم?", "واخا, غادي نشرح ليك كيفاش تخدم هاد التطبيق.",
             "شنو بغيتي نعاونك فيه?", "المغرب بلاد زوينة وفيها بزاف ديال المدن اللي تستاهل الزيارة."]
os.makedirs(f"{WORK}/voice/samples", exist_ok=True)
for i, s in enumerate(SENTENCES):
    out = f"{WORK}/voice/samples/sample_{i}.wav"
    subprocess.run(["python3", "-m", "piper_tts", "-m", onnx, "-c", onnx + ".json", "-f", out], input=s.encode("utf-8"), check=True, cwd=f"{SCRATCH}/piper1-gpl")
    print(s); display(Audio(out))
""")
nb = {"cells": cells, "metadata": {"kernelspec": {"display_name": "Python 3", "language": "python", "name": "python3"}, "language_info": {"name": "python"}}, "nbformat": 4, "nbformat_minor": 5}
json.dump(nb, open(os.path.join(HERE, "darija_voice_kaggle.ipynb"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("wrote darija_voice_kaggle.ipynb", len(cells), "cells")
