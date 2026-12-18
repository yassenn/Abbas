# On-device TTS / STT options (research notes, v1.6.60)

Status: research only. Nothing in the voice code has changed yet.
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
(CC0), en_GB cori (public domain), alba and libritts-high (CC BY 4.0).

## STT + VAD candidates

| Model | Licence | Asset (bytes) | Speed |
|---|---|---|---|
| Moonshine tiny en int8 (https://github.com/moonshine-ai/moonshine) | MIT (English) | sherpa-onnx-moonshine-tiny-en-int8 107,600,538 | RTF 0.032, 1 thread, hardware not stated |
| Whisper tiny.en (https://github.com/openai/whisper) | MIT | sherpa-onnx-whisper-tiny.en 118,071,777 | RTF 0.39, RPi4 4 threads |
| Streaming zipformer en 20M (https://github.com/k2-fsa/icefall) | Apache-2.0 code; weights not stated | ...-en-20M-2023-02-17-mobile 107,569,151 | RTF 0.038 int8, hardware not stated |
| Silero VAD (https://github.com/snakers4/silero-vad) | MIT | silero_vad.onnx 643,854 | — |
| TEN VAD | Apache-2.0 + non-compete clause | ten-vad.onnx 332,211 | avoid |

## Proposed direction (not implemented, needs a go)

- Low-end default: a Piper medium voice with a clean licence (ljspeech / kristin / cori),
  replacing lessac and alan. Kokoro int8 stays as the "quality" option for faster phones.
- Conversation mode: Silero VAD + Moonshine tiny (new downloadable pack, same host and
  checksum mechanism as voice packs), with the platform recognizer as fallback.
- Text normalisation, pauses and first-sentence streaming are engine-independent and can
  be done first.
