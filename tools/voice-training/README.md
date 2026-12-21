# Training another Darija voice

Alal's Darija voice (`darija_m1`) is a Piper voice fine-tuned on one speaker of the DODa
recordings. This folder trains more voices the same way, on a free Kaggle GPU. Nothing here
runs on the phone and nothing is sent anywhere by the app.

- `darija_voice_kaggle.ipynb`: the notebook to upload to Kaggle. Its first cell explains how to
  run it and how to continue in a second session. Built by `build_notebook.py`; edit that, not
  the notebook.
- `prepare_darija_voice_data.py <parquet dir> <speaker> <out dir>`: turns one speaker of
  `Jip7e/doda-darija-cosyvoice2` into the `wav/` + `metadata.csv` layout Piper trains from.
  The text is prepared the way the app prepares it before speaking.

## Speakers (measured from the recordings)

| Speaker | Clips | Hours | Notes |
|---|---|---|---|
| F1 | 2,000 | 1.19 | woman; both recording blocks match (speaker fingerprint 0.96) |
| F2 | 731 | 0.66 | woman |
| F3 | 1,000 | 0.77 | woman |
| F4 | 1,000 | 0.59 | woman |
| M1 | 4,070 | 2.99 | man, the current voice; one block (010000) sounds lower than the rest |
| M2 | 2,304 | 1.86 | man |
| M3 | 1,000 | 0.77 | man |

The notebook defaults to F1. Under about 5 hours of audio the Piper guide recommends around
2,000 epochs; the notebook is set to 800 as a first target that fits a few Kaggle sessions.
How many epochs a T4 does per hour on this data has not been measured yet.

## What was checked

On a desktop CPU with 48 clips: data preparation, training from the Arabic base checkpoint,
resuming from `last.ckpt`, export to ONNX, speaking with Piper, and loading the exported voice
in the app's speech engine (sherpa-onnx) after the app's own assembly step. The exported
config has the same phoneme table as the current voice. Not checked: the Kaggle-specific
steps (GPU, package install on their image, attaching the previous output).

## Sources and licences

- Training code: OHF-Voice/piper1-gpl (GPL-3.0), used only to train; pinned in the notebook.
- Recordings: DODa / AtlasIA via Jip7e/doda-darija-cosyvoice2, CC BY 4.0 (attribution needed).
- Base checkpoint: Piper `ar_JO-kareem` medium from rhasspy/piper-checkpoints.

## Adding the result to the app

Bring back `<voice>.onnx`, `<voice>.onnx.json` and `voice_files.txt` from the notebook's
output. The app installs Piper voices from a pinned download address with a SHA-256
(`VoicePacks` in `voice/neural/VoicePack.kt`), so the two files need a public home first.
