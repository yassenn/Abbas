# Voice conversation in Moroccan Darija (v1.9.0)

Settings, Voice, Voice conversation, Language: English or الدارجة. In Darija the conversation
listens with a Darija speech model, tells the chat model to answer in Darija in Arabic
letters, and reads the answer with a Darija voice. Everything runs on the phone. The only
network use is the two downloads below, through the app's Network privacy settings, each
file checked against a pinned SHA-256.

## What is downloaded

| Pack | Files | Size | Licence |
|---|---|---|---|
| Darija speech recognition: fihrIA-ASR 0.6B (Qwen3-ASR fine-tune) | `fihria-asr-0.6b-Q4_K_M.gguf`, `mmproj-fihria-asr-0.6b-BF16.gguf`, revision `9214202` of `fihriaLab/fihrIA-ASR-0.6B-GGUF` | 721 MB | Apache-2.0 |
| Darija voice: Piper `ary_MA-darija_m1-medium-v2` | model + JSON, revision `9fa37c6` of `maromoya/piper-darija`; `espeak-ng-data.tar.bz2` from the sherpa-onnx `tts-models` release | 71 MB | CC BY 4.0 (maromoya; data DODa / AtlasIA, Jip7e); espeak-ng data GPL-3.0 |

**Open licence question.** The Darija voice was fine-tuned from the Piper `ar_JO-kareem`
checkpoint, whose model card gives its dataset licence only as "See URL". The voice's own card
says CC BY 4.0. If the app is sold, this needs the same decision as the voices that TTS.md
avoids for that reason.

## Why this recognizer

Measured on the OptiPlex on DarijaCS (CC BY 4.0, Morocco-MITNRA-Labs), sherpa-onnx 1.12.26,
two threads, simple text normalisation. Lower is better.

| Recognizer | Fits the existing speech library | Word errors | Notes |
|---|---|---|---|
| Streaming Zipformer ar/en/id/ja/ru/th/vi/zh (2025-02-10) | yes | 89% (Probe, 40 clips) | writes English or nothing for Darija |
| Omnilingual ASR 300M CTC v2 int8 | yes | 78% (Probe, 40 clips) | mixes Arabic, Latin and IPA letters |
| Whisper small int8, language `ar` | yes | 81% (Prism, 30 clips) | also 1.9x slower than real time here |
| fihrIA-ASR 0.6B Q4_K_M | no: llama.cpp | about 24% (published, both sets) | reproduced on samples: near-verbatim |

Published numbers are from `Tilas/darija-asr-edge-bench` (`results/final_table.csv`). Nothing
that runs in sherpa-onnx 1.12.21 understands Darija, so the recognizer runs on the app's own
llama.cpp instead, with its multimodal library (`llama.cpp-vendor/tools/mtmd`, copied from
upstream at the vendored commit `3d10bcd1`, b10956).

Round trip: three Darija sentences spoken by the Piper voice were written back by the
recognizer word for word, which is the evidence that the voice is intelligible.

## How it works

- `llama/src/main/cpp/asr_core.cpp`: its own model and context next to the chat model; greedy
  decoding; empty system turn plus the recording, as the model card asks.
- `AudioLlmRecognizer`: the bundled Silero voice detector finds the turn (starts after 160 ms
  of speech, ends after 900 ms of silence, 28 s at most); the whole turn is then transcribed.
  There is no text while the person is still talking; the screen shows "كنفهم شنو قلتي".
- `PiperVoiceAssembler`: the voice is published as plain Piper files. On the phone it writes
  `tokens.txt` from the JSON and appends the metadata the engine asks for to the model file.
- `ArabicSpeech`: maps ڭ/گ to ق and ڤ to ف, as the voice's card asks. Arabic question marks
  and commas split sentences and set pauses.
- The Darija voice also reads any finished message that is mostly Arabic letters.

## Limits

- Memory: the recognizer holds about 0.7 GB while the conversation screen is open, on top of
  the chat model. It is released when the screen closes.
- Speed, Galaxy S25, 6 threads (`scripts/darija-device-test.sh`): a 9.5 s recording took 7.5 s
  and a 3.3 s sentence 2.9 s, after 0.8 s to load and 1.7 s to warm up. So the answer starts
  roughly as long after you stop as you spoke. The voice makes 3.3 s of speech in 0.6 s.
  The recording came back 14 of 14 expected words; the voice's own sentence 9 of 9.
- How natural the Darija answers are depends on the chat model. No Darija chat model was
  added to the signed catalogue.
- Modern Standard Arabic speech is untested; the recognizer is tuned for Darija.
- The app's own menus stay in English.
