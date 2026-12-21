# stable-diffusion.cpp (vendored)

- Upstream: https://github.com/leejet/stable-diffusion.cpp (MIT, see LICENSE)
- Pinned commit: 4aaf34b9868d73d60405e241e1f448428e38f941 (release tag master-1260-4aaf34b)
- Bundled ggml: a89401226452b21f201c7f45eeed700d84748422 (MIT, see ggml/LICENSE). This is
  upstream's own patched ggml and is NOT the ggml used by llama.cpp-vendor. It is linked
  statically into libalal-sd.so with hidden symbols so the two never meet.

## What was left out

Only what the library build needs is here: CMakeLists.txt, cmake/, include/, src/, ggml/
(CMakeLists.txt, cmake/, include/, src/) and thirdparty/. Not copied: examples/, docs/,
assets/, scripts/, docker/, the top-level dgl folders, thirdparty/libwebp, thirdparty/libwebm,
thirdparty/cutlass and thirdparty/httplib.h (WebP, WebM, CUDA and the HTTP server are off).

## Local patch

Two files differ from upstream.

src/dgl/ops/ffmpeg_process.cpp: on Android the helper that would start an external FFmpeg
program throws instead (the app never starts other programs, and posix_spawn needs API 28).
Only video file decoding used it.

src/tokenizers/vocab/vocab.cpp: it embeds only the CLIP
vocabulary; the T5, UMT5, Qwen, Mistral and Gemma tables (about 28 MB) and their .hpp files
were removed. Stable Diffusion 1.x, 2.x, SDXL and their Turbo variants work; model families
that need those tokenizers do not load.

## Updating

Clone upstream at the new commit with its ggml submodule, copy the same set of folders over
this one, re-apply the two patches, and update the hashes above.
