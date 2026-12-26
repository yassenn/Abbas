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
- Interrupting by voice on the loudspeaker is off by default (1.9.1). Measured on a Galaxy S25
  at full volume with `scripts/darija-playback-test.sh`: with the echo canceller on, the
  microphone still heard 3.0 to 7.5 s of each 8 to 11 s reply as speech and the cut-in rule
  fired 5 to 13 times per reply, the first time 1.4 to 2.8 s in. That stopped every reply
  mid-word. Tap the circle to interrupt, or use headphones. Playing the reply as a call
  (voice-communication stream) cut this to 0 to 4 cut-ins per reply but moves the reply to
  the call volume, so it was not adopted.
- The voice learned from 3.35 hours of short everyday phrases (median 19 letters). It says
  everyday Darija well and stumbles on rarer or formal words: read back by the recognizer,
  30 everyday sentences came back with about 1 word in 4 changed (the recognizer's own error
  on real speech is about the same), a weather forecast in formal words with half. Speed,
  noise settings and cutting sentences shorter made no measurable difference.
- The phonemizer drops Arabic punctuation (، ؛ ؟), so it is turned into , ; ? before speaking;
  otherwise the voice does not pause there.
- The app's own menus stay in English.

## The optional high quality voice (NeuTTS, 2.0.17, added voices 2.0.18)

Settings > Voice conversation > Darija offers a second voice, off by default. Piper stays the default.

- Speech model: `Tilas/neutts-air-darija-v1`, Q4_K_M (Apache-2.0), run by llama.cpp (`tts_core.cpp`).
- Phonemes: espeak-ng 1.52.0 `ar` (GPL-3.0-or-later), fetched by `make vendor-espeak`, never committed.
  `tts_phonemes.cpp` copies what the Python phonemizer package does, because the model was
  trained on that output: 576 of 576 test lines came out identical. Builds without the
  espeak-ng source work, but this voice then reports that it is not included.
- Sound: the NeuCodec ONNX decoder, int8 (Apache-2.0), 24 kHz, run by onnxruntime 1.22.0. This
  adds about 18 MB to the arm64 libraries.
- Voices: seven speakers of the DODa recordings (CC BY 4.0), four women and three men, stored as
  phonemes and codec tokens of one 3 to 6 s clip each.
- Added voices: "Add a voice" records 15 s at most or reads an audio file, picks 3 to 8 s of speech
  (`VoiceClip`), has the Darija recognizer write it down, and turns the sound into tokens with the
  encoder of `neuphonic/distill-neucodec` (Apache-2.0, int8, 126 MB, made by
  `tools/neutts-encoder/export_encoder.py`). Everything runs on the phone. The recording and its
  text are never stored or logged; only phonemes and tokens are, one encrypted file per voice.
- A new voice is tested before it is saved (`VoiceCheck`): it says four sentences silently, the
  Darija recognizer writes them down, and a sentence with over 30% of its letters wrong counts as
  garbled. One gives a warning, two or more call the voice bad. The pass mark was chosen on ten
  voices made from clips. Prepared and retried like in the app, 6 of those were good, 2 got the
  warning and 2 were bad; two voices broken on purpose (text of another clip) were bad.
- Files: 1035 MB in one folder, copied from the phone's storage with a pinned SHA-256 for each.
  The app does not download them.
- The model samples, so a take can come out silent, cut short or endless. `NeuTtsSpeech` spots
  that and makes the sentence again, three times at most.
- Checked on a PC with the Darija recognizer: six sentences per voice, 0 to 3% of letters wrong.
- Speed on a Galaxy S25 is not settled. Measured in the background while the phone was hot and
  in use: 5 to 8 s for a sentence of 2.4 to 3.2 s, which is slower than speech.
- Checks: `tools/neutts-cli` runs the same C++ on a PC, `scripts/neutts-device-test.sh` times
  it on a phone without playing anything.
