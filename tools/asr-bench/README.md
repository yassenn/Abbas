# Speech recognition host harness

`asr_host.cpp` drives `llama/src/main/cpp/asr_core.cpp` (the code that ships in the app) on a
desktop, so a speech model can be checked without a phone.

    asr_host <model.gguf> <mmproj.gguf> <clip.f32> [more clips...]

Clips are raw 16 kHz mono 32-bit float (`ffmpeg -i in.wav -ac 1 -ar 16000 -f f32le clip.f32`).
Each line of output is: file, result code, seconds of audio, seconds taken, the model's answer.

Build it against a llama.cpp checkout at the vendored commit (`3d10bcd1`, b10956) built with
`llama-mtmd-cli`, linking `llama-common`, `mtmd`, `llama`, `ggml` and `ggml-base`.
