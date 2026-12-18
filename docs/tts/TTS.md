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
| Streaming zipformer en 20M (https://github.com/k2-fsa/icefall) | Apache-2.0 code; weights not stated | ...-en-20M-2023-02-17-mobile 107,569,151 | RTF 0.038 int8, hardware not stated |
| Silero VAD (https://github.com/snakers4/silero-vad) | MIT | silero_vad.onnx 643,854 | — |
| TEN VAD | Apache-2.0 + non-compete clause | ten-vad.onnx 332,211 | avoid |

## Direction taken

- Low-end default: Piper medium with a clean licence, replacing lessac and alan (v1.6.62).
- Text normalisation, pauses and first-sentence streaming are engine-independent (v1.6.62).
- Conversation mode: see the section added with it.
