#!/usr/bin/env python3
"""Turn one speaker of the DODa Darija recordings into a Piper training set.

Usage: prepare_darija_voice_data.py <parquet dir> <speaker> <out dir> [--limit N]

<parquet dir>  the train/parquet files of Jip7e/doda-darija-cosyvoice2 (CC BY 4.0)
<speaker>      F1, F2, F3, F4, M1, M2 or M3
<out dir>      gets wav/<utt>.wav and metadata.csv (file|text), the layout Piper trains from

The text is prepared the way the Alal app prepares it before speaking (letters the voice
never sees are mapped, Arabic punctuation becomes Latin), so training and use match.
Clips with Latin letters or digits are left out: the phonemizer reads them as Standard
Arabic or English, which is not what was said. Prints what it kept and why it dropped
the rest.
"""
import argparse, collections, glob, io, os, re, sys

import pyarrow.parquet as pq
import soundfile as sf

LETTERS = str.maketrans({"ڭ": "ق", "گ": "ق", "ڤ": "ف", "ڥ": "ف", "پ": "ب", "ی": "ي", "ک": "ك",
                         "،": ",", "؛": ";", "؟": "?", "۔": "."})
DROP = re.compile("[\u0640\u200e\u200f\u061c]")
FOREIGN = re.compile("[A-Za-z0-9\u0660-\u0669]")


def normalize(text: str) -> str:
    return re.sub(r"\s+", " ", DROP.sub("", text).translate(LETTERS)).strip()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("parquet_dir"); ap.add_argument("speaker"); ap.add_argument("out_dir")
    ap.add_argument("--limit", type=int, default=0, help="keep only the first N clips (for a rehearsal)")
    ap.add_argument("--min-seconds", type=float, default=0.7)
    ap.add_argument("--max-seconds", type=float, default=15.0)
    a = ap.parse_args()
    files = sorted(glob.glob(os.path.join(a.parquet_dir, "*.tar")) + glob.glob(os.path.join(a.parquet_dir, "*.parquet")))
    if not files:
        print(f"No parquet files in {a.parquet_dir}", file=sys.stderr); return 2
    os.makedirs(os.path.join(a.out_dir, "wav"), exist_ok=True)
    why = collections.Counter(); seconds = 0.0; rows = []
    for path in files:
        table = pq.ParquetFile(path).read(columns=["utt", "audio_data", "text", "spk"]).to_pandas()
        for utt, audio, text, spk in zip(table.utt, table.audio_data, table.text, table.spk):
            if spk != a.speaker: continue
            if a.limit and len(rows) >= a.limit: break
            text = normalize(text)
            info = sf.info(io.BytesIO(audio)); dur = info.frames / info.samplerate
            if FOREIGN.search(text): why["latin letters or digits"] += 1; continue
            if not re.search("[\u0621-\u064a]", text): why["no Arabic letters"] += 1; continue
            if dur < a.min_seconds: why["too short"] += 1; continue
            if dur > a.max_seconds: why["too long"] += 1; continue
            with open(os.path.join(a.out_dir, "wav", f"{utt}.wav"), "wb") as f: f.write(audio)
            rows.append(f"{utt}.wav|{text}"); seconds += dur
    if not rows:
        print(f"No clips for speaker {a.speaker}", file=sys.stderr); return 3
    with open(os.path.join(a.out_dir, "metadata.csv"), "w", encoding="utf-8") as f: f.write("\n".join(rows) + "\n")
    print(f"speaker {a.speaker}: kept {len(rows)} clips, {seconds / 3600:.2f} h, mean {seconds / len(rows):.2f} s")
    for k, v in why.items(): print(f"  dropped {v}: {k}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
