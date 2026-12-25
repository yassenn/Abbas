# Reusable entry points (also what the remote assistant runs through Claude Connect).
.PHONY: build desktop-build audit verify-models verify-candidates device-audit catalog-key catalog catalog-verify voice-hashes vendor-sherpa

build:
	./scripts/build-apk.sh

# Linux desktop app (desktop/): native engine, compile, test, package, sha256, report in dist/.
# Start checks are opt-in, e.g.: make desktop-build SMOKE_SECONDS=8 SELFTEST_ARGS="--self-test /path/model.gguf"
# Several runs are separated by ";". Others: --screen-check <folder> (a picture of every screen, test data only),
# --self-test-docs /path/model.gguf (answers a question from a test document), --self-test-store write|read|forget.
# --self-test-voice checks the bundled speech engine (sherpa-onnx, pinned and checksummed in desktop/build.gradle.kts)
# and says which sound devices the app can see.
# --self-test-agent <model file> gives the agent one small task that writes a file after a confirmation the test answers.
# --self-test-images [model file] loads the chat and image engines in one process, and draws a small image when given a model.
# Besides the .tar.gz it makes a .deb, and an AppImage when appimagetool is installed. The icon in desktop/packaging
# is drawn from the Android launcher icon by scripts/android-vector-icon.py. See desktop/README.md.
desktop-build:
	NEED_TOOLS="cmake cargo cc c++" NATIVE_DIR=build/appResources/linux-x64 \
	NATIVE_OPTIONAL="libalal-gpu-vulkan.so|graphics card support for chat|the Vulkan headers, glslc and the spirv-headers package;libalal-sd-vulkan.so|graphics card support for images|the Vulkan headers, glslc and the spirv-headers package" \
	PKG_FORMATS="deb appimage" PKG_ICON=desktop/packaging/alal.png PKG_DESCRIPTION="Private AI that runs on this computer" \
	PKG_MAINTAINER="Alal <noreply@localhost>" PKG_CATEGORIES="Utility;Office;" \
	SMOKE_ENV="ALAL_KEYRING=off" \
	APPIMAGETOOL="$${APPIMAGETOOL:-$$(command -v appimagetool || echo $$HOME/.local/share/alal-build-deps/appimagetool-x86_64.AppImage)}" \
	./scripts/build-desktop.sh desktop

audit:
	python3 tools/security/android_static_audit.py . --module app --out dist/security-audit.md --fail-on none

verify-models:
	python3 tools/models/verify_models.py app/src/main/java/ai/alal/app/data/ModelConfig.kt --out dist/models-verified.json

verify-candidates:
	python3 tools/models/verify_models.py tools/models/candidates.json --out dist/candidates-verified.json

device-audit:
	./tools/security/android_device_audit.sh ai.alal.app dist/device-audit.md

voice-hashes:
	grep -o 'https://[^"]*\.tar\.bz2' app/src/main/java/ai/alal/app/voice/neural/VoicePack.kt | sort -u | xargs python3 scripts/remote-sha256.py

SHERPA_VERSION ?= 1.13.8
SHERPA_AAR ?= app/libs/sherpa-onnx-static-link-onnxruntime-$(SHERPA_VERSION).aar
SHERPA_URL ?= https://github.com/k2-fsa/sherpa-onnx/releases/download/v$(SHERPA_VERSION)/sherpa-onnx-static-link-onnxruntime-$(SHERPA_VERSION).aar
# Pinned (38691998 bytes). 1.13.8 is the last release with the built-in espeak-ng phonemizer:
# 2.0 removed it, and every Piper, Kokoro, Kitten and Matcha pack stops speaking there. Set empty (SHERPA_SHA256=) to download and print the hash only.
SHERPA_SHA256 ?= b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471

vendor-sherpa:
	python3 scripts/fetch-verified.py $(SHERPA_URL) $(SHERPA_AAR) $(SHERPA_SHA256)

catalog-key:
	./tools/catalog/catalog.sh keygen

catalog:
	./tools/catalog/catalog.sh publish

catalog-verify:
	./tools/catalog/catalog.sh verify
