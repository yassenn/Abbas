# On-device TTS / STT (research v1.6.60, shipped v1.6.62)

## What ships in v1.6.62

- **Default voice: Piper `en_US-ljspeech-medium`** (64 MB download). Piper medium runs
  faster than real time on low-end ARM (RTF 0.36 on a Raspberry Pi 4); Kokoro is about 3x
  slower than real time there. Kokoro stays in the list as the "most natural, fast phones"
  option. The first installed pack is the default voice.
- Other voices offered: Piper `en_US-kristin-medium`, `en_US-norman-medium`,
  `en_GB-cori-medium`, Kokoro English v0.19, Kokoro multi-language int8.
- **Retired: `en_US-lessac-medium` and `en_GB-alan-medium`** (voice data not licensed for
  commercial use). They are no longer offered for download; a copy already on the phone
  keeps working and is labelled.
- Text is spelled out before it reaches any engine (`SpeechNormalizer`, English only):
  numbers, ordinals, years, dates, times, currency, percent, units, ranges, fractions,
  common abbreviations and symbols. Markdown, code, URLs, HTML tags, citation marks and
  emoji are dropped (`SpeechText`).
- One sentence per chunk, split with care for initials and abbreviations; pauses depend on
  the boundary: clause 90 ms, sentence 260 ms, question 320 ms, list item or heading
  380 ms, paragraph 560 ms (`SpeechPlan`). Each chunk's own silence is trimmed and its
  edges faded so the rhythm is even and joins do not click (`PcmShaping`).
- **Streaming**: with "Read replies aloud" on, a reply is spoken while it is still being
  written. A sentence is released as soon as it is complete; the very first chunk may be
  a long opening clause so speech starts sooner (`SpeechStream`).
- Piper runs on 2 threads (it shares the CPU with the language model while streaming).

### Licences, as stated on the official pages (checked 2026-12-18)

| Item | Licence | Source |
|---|---|---|
| sherpa-onnx runtime | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx |
| ONNX Runtime (inside the AAR) | MIT | https://github.com/microsoft/onnxruntime |
| Piper (code, archived) | MIT | https://github.com/rhasspy/piper |
| Piper voices repository | MIT, data per voice | https://huggingface.co/rhasspy/piper-voices |
| ljspeech-medium | public domain (LJ Speech), trained from scratch | `en/en_US/ljspeech/medium/MODEL_CARD` |
| kristin-medium | public domain (LibriVox), trained from scratch | `en/en_US/kristin/medium/MODEL_CARD` |
| norman-medium | public domain (LibriVox), trained from scratch | `en/en_US/norman/medium/MODEL_CARD` |
| cori-medium | CC BY 4.0 (Hi-Fi Multi-Speaker English TTS Dataset, NVIDIA): attribution shown in the pack list | `en/en_GB/cori/medium/MODEL_CARD` |
| lessac-medium (retired) | Blizzard 2013 research licence | `en/en_US/lessac/medium/MODEL_CARD` |
| alan-medium (retired) | "All Rights Reserved ... Not licensed for commercial use" | `en/en_GB/alan/medium/MODEL_CARD` |
| Kokoro | Apache-2.0 (code and weights) | https://github.com/hexgrad/kokoro, https://huggingface.co/hexgrad/Kokoro-82M |
| espeak-ng data (inside every Piper and Kokoro pack) | **GPL-3.0** | https://github.com/espeak-ng/espeak-ng |

Voices avoided because the card says non-commercial or unclear: ryan (CC BY-NC-SA),
hfc_female (CC BY-NC-SA), amy and danny ("see URL"), kathleen (CC0 data but fine-tuned
from ryan), jenny_dioco ("see URL").

**Open: espeak-ng is GPL-3.0.** Its data files are part of each downloaded voice pack (not
of the APK). Whether that is acceptable for a closed-source app needs a decision; there is
no espeak-free English voice in sherpa-onnx 1.12.21 that is also fast on low-end phones.

Not verified here: how the voices sound, and real-time factors on a phone. Both need a
listening test on a low-end device.

## Research notes (v1.6.60)

Runtime: sherpa-onnx Android AAR 1.12.21 (TTS: Kokoro, VITS/Piper, Matcha, Kitten v0.1/v0.2;
STT: Whisper, Moonshine v1, zipformer, NeMo; VAD: Silero, TEN). Sizes are release-asset
bytes from the k2-fsa/sherpa-onnx `tts-models` / `asr-models` releases.

## Findings that affect what ships today

1. **Kokoro is slower than real time on low-end ARM.** sherpa-onnx's own table: RTF 2.8-3.2
   at 4 threads on a Raspberry Pi 4 (Cortex-A72)
   (https://k2-fsa.github.io/sherpa/onnx/tts/pretrained_models/kokoro.html).
2. **`vits-piper-en_GB-alan-medium`**: model card says "Not licensed for commercial use".
3. **`vits-piper-en_US-lessac-medium`**: trained on the Blizzard 2013 Lessac data, a
   research-only licence. Voice cards: https://huggingface.co/rhasspy/piper-voices
4. **Conversation mode has no sherpa-onnx STT path to reuse**: speech input today is
   Android's on-device `SpeechRecognizer` (API 31+), not sherpa-onnx.
5. espeak-ng data (GPL-3.0) ships inside the Piper, Kokoro, Kitten and Matcha packs.
   Needs a licence decision for a closed-source app.

## TTS candidates

| Model | Licence (code / weights) | Pack (bytes) | RTF, RPi4 4 threads | Runs on 1.12.21 |
|---|---|---|---|---|
| Kokoro v0.19 (https://github.com/hexgrad/kokoro) | Apache-2.0 / Apache-2.0 | kokoro-en-v0_19 319,625,534; kokoro-int8-en-v0_19 103,248,205 | 2.77 | yes |
| Kokoro v1.0 | Apache-2.0 / Apache-2.0 | kokoro-int8-multi-lang-v1_0 132,353,410 | 3.19 | yes |
| Piper medium (https://github.com/rhasspy/piper, archived; successor OHF-Voice/piper1-gpl is GPL-3.0) | MIT / per voice | ~67 MB; int8 ~21 MB | 0.36 | yes |
| KittenTTS nano v0.1/v0.2 (https://github.com/KittenML/KittenTTS) | Apache-2.0 / Apache-2.0 | kitten-nano-en-v0_2-fp16 26,586,708 | none published | yes |
| MeloTTS (https://github.com/myshell-ai/MeloTTS) | MIT / MIT | vits-melo-tts-en 162,758,237 | ~2.5 (zh_en) | yes |
| Matcha + Vocos (https://github.com/shivammehta25/Matcha-TTS) | MIT / not stated | 76,739,781 + 53,884,024 | 0.41 | yes |
| Pocket TTS (https://github.com/kyutai-labs/pocket-tts) | MIT / CC-BY-4.0 | int8 98,337,865 | none verified | needs AAR ≥ 1.12.24 |

Piper voices with clean dataset licences: ljspeech, kristin, norman (public domain), joe
(CC0), en_GB cori and alba, libritts_r (CC BY 4.0).

## STT + VAD candidates

| Model | Licence | Asset (bytes) | Speed |
|---|---|---|---|
| Moonshine tiny en int8 (https://github.com/moonshine-ai/moonshine) | MIT (English) | sherpa-onnx-moonshine-tiny-en-int8 107,600,538 | RTF 0.032, 1 thread, hardware not stated |
| Whisper tiny.en (https://github.com/openai/whisper) | MIT | sherpa-onnx-whisper-tiny.en 118,071,777 | RTF 0.39, RPi4 4 threads |
| Streaming zipformer en 20M (https://github.com/k2-fsa/icefall) | Apache-2.0 (pack README and model card) | ...-en-20M-2023-02-17-mobile 107,569,151 | RTF 0.038 int8, hardware not stated |
| Silero VAD (https://github.com/snakers4/silero-vad) | MIT | silero_vad.onnx 643,854 | — |
| TEN VAD | Apache-2.0 + non-compete clause | ten-vad.onnx 332,211 | avoid |

## Direction taken

- Low-end default: Piper medium with a clean licence, replacing lessac and alan (v1.6.62).
- Text normalisation, pauses and first-sentence streaming are engine-independent (v1.6.62).
- Conversation mode: shipped in v1.6.63, see below.

## Voice conversation (v1.6.63)

The wave button in the chat top bar opens a hands-free conversation over the current chat.
What is said is sent as an ordinary message and the reply is read aloud sentence by sentence
while it is written, so the transcript is the chat itself. Nothing new goes over the network
at run time; the only download is the speech model, through the same checksum-verified
downloader as voice packs.

| Part | What | Licence | Where it comes from |
|---|---|---|---|
| Speech to text | sherpa-onnx streaming Zipformer, English, 20M, int8 encoder and joiner | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile.tar.bz2 (107,569,151 bytes, sha256 753a5362…e40fd), downloaded on first use; about 36 MB kept after the unused files are removed |
| Voice detection | Silero VAD | MIT | https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx (643,854 bytes, sha256 9e2449e1…1fd6), bundled in `app/src/main/assets/vad/` |
| Runtime | sherpa-onnx 1.13.8 (already used for the voices) | Apache-2.0 | vendored AAR |

How a turn works (`voice/conversation/`):

- `ConversationMachine` holds the turn-taking rules as a pure function: Listening, Thinking,
  Speaking, plus muted and paused. It is unit-tested without audio.
- `ConversationSession` runs the microphone. While it is the person's turn the recognizer
  runs and a one-second pause ends the turn. While Alal thinks or speaks the recognizer is
  off (it would compete with the language model for the CPU) and only the voice detector
  runs, watching for the person cutting in.
- Cutting in: speaking for 250 ms with a headset, 450 ms on the loudspeaker, or tapping the
  circle, stops the voice and the generation. The last 1.2 s of audio is kept, so the first
  words of the interruption are recognised too.
- On the loudspeaker, cutting in by voice needs the phone's echo canceller. Where there is
  none, only the tap works. A setting turns voice cut-in off for phones whose echo canceller
  lets Alal hear itself.
- Mute releases the microphone. So do a phone call or another app taking the sound, and the
  screen going off or the app leaving the foreground; the screen is kept awake while the
  conversation is open. There is no background microphone service, on purpose.
- Pulling out headphones stops the reply instead of continuing on the loudspeaker.
- Audio is never written to storage and neither audio nor text is logged.

Limits: English only (the recognizer writes plain words without punctuation); the phone's
own microphone is used even when a Bluetooth headset is connected; replies are spoken
through the normal media route.

## Faster voices, measured (v1.7.14)

Runtime moved from sherpa-onnx 1.12.21 to **1.13.8** (AAR from the GitHub release, sha256
b22c3fc1…5471, pinned in the Makefile). 1.13.8 is the last release with the built-in
espeak-ng phonemizer. **2.0 removed it**: on 2.0.4 every Piper, Kokoro, Kitten and Matcha
pack loads and then produces no audio ("no frontend available"); only Supertonic speaks.
Moving to 2.x needs a separate phonemizer first.

Galaxy S25 (Snapdragon 8 Elite), `scripts/phone-speed-bench.sh`, one voice per run. "First
clause" is the time to synthesize a short opening clause, which is what delays the start of a
spoken reply. Real-time factor below 1 is faster than speech. Raw files: `docs/perf/`.

| Voice | Threads | First clause | First sentence | Real-time factor | Voices | Download |
|---|---|---|---|---|---|---|
| Piper LJ (medium) | 2 | 0.23 to 0.27 s | 0.34 to 0.42 s | 0.10 to 0.13 | 1 | 67 MB |
| Matcha LJ + Vocos | 2 | 0.30 s | 0.50 s | 0.13 | 1 | 77 + 54 MB |
| Supertonic 3 int8 (5 steps) | 4 | 0.58 to 0.79 s | 0.90 to 1.44 s | 0.24 to 0.38 | 10 | 129 MB |
| Kitten nano v0.8 int8 | 4 | 0.73 to 1.12 s | 1.14 to 1.78 s | 0.32 to 0.50 | 8 | 31 MB |
| Kokoro English v0.19 | 4 | 1.16 to 1.22 s | 1.59 to 1.66 s | 0.59 to 0.62 | 11 | 320 MB |
| Kitten mini v0.8 | 4 | 1.34 to 2.00 s | 1.85 to 2.72 s | 0.63 to 0.93 | 8 | 68 MB |
| Kokoro multi-language int8 v1.1 | 4 | 1.94 to 3.17 s | 2.92 to 4.53 s | 1.17 to 1.82 | 103 | 147 MB |

Ranges are the spread between a cool phone and one warmed by earlier runs. Kokoro int8 does
not speed up with more threads (2, 4, 6, 8 all within 10 %). Sound quality was not judged
here: listen to each in Settings before choosing.

Licences, read from each pack and model card on 2026-12-20:

| Voice | Model weights | Code | Notes |
|---|---|---|---|
| Kitten mini / nano v0.8 | Apache-2.0 (LICENSE in the pack; model card KittenML/kitten-tts-mini-0.8) | Apache-2.0 | Pack contains espeak-ng-data (GPL-3.0) |
| Supertonic 3 | **OpenRAIL-M** (model card Supertone/supertonic-3): use is allowed, including commercial, under use restrictions that have to be passed on to users | MIT (the LICENSE file inside the pack is this one) | No espeak-ng data. Fixed to English in the app for now (`lang` is sent per request) |
| Matcha icefall LJ | **No licence file in the pack.** Trained on LJ Speech (public domain) with icefall (Apache-2.0); Matcha-TTS itself is MIT | Apache-2.0 / MIT | Vocoder `vocos-22khz-univ.onnx`: Vocos code is MIT, no licence stated for these weights. Pack contains espeak-ng-data (GPL-3.0) |
| sherpa-onnx 1.13.8 | n/a | Apache-2.0 | 1.x links espeak-ng (GPL-3.0) into the library. This was already true on 1.12.21 and is still an open decision for a closed-source release |
