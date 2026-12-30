# Reusable entry points (also what the remote assistant runs through Claude Connect).
.PHONY: build desktop-build desktop-audit audit verify-models verify-candidates device-audit catalog-key catalog catalog-verify voice-hashes vendor-sherpa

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
	SMOKE_ENV="ALAL_KEYRING=off" LOW_MEMORY_ARGS="-PnativeJobs=1" EXTRA_LOCKS=/tmp/alal-gradle.lock \
	APPIMAGETOOL="$${APPIMAGETOOL:-$$(command -v appimagetool || echo $$HOME/.local/share/alal-build-deps/appimagetool-x86_64.AppImage)}" \
	./scripts/build-desktop.sh desktop

# Security audit of the packaged desktop app (scripts/desktop-audit.sh does the work and knows nothing about Alal).
# Run it after desktop-build, on test data only. With MODEL=/path/model.gguf it also watches a local chat.
# ADVISORIES=1 looks the libraries up at osv.dev by name and version. The report is dist/desktop-security-audit.md.
# The package is unpacked into a new temp folder, which is left there (it is named at the start).
DESKTOP_VERSION = $(shell sed -n 's/^alalDesktopVersion=//p' desktop/gradle.properties)
SELFTEST_SOURCE = desktop/src/main/kotlin/ai/alal/desktop/SelfTest.kt
desktop-audit:
	cd desktop && for c in runtimeClasspath sqliteDriver; do ./gradlew -q dependencies --configuration $$c --console=plain; done \
	  | python3 ../scripts/gradle-libraries.py > ../dist/desktop-libraries.txt
	folder=$$(mktemp -d) && echo "unpacked in $$folder" && tar xzf dist/Alal-$(DESKTOP_VERSION)-linux-x86_64.tar.gz -C "$$folder" && \
	RUN_LOCKS="/tmp/gradle-build.lock /tmp/alal-gradle.lock" ./scripts/limited-run.sh ./scripts/desktop-audit.sh --app "$$folder/Alal/bin/Alal" --package "$$folder/Alal" \
	  --report dist/desktop-security-audit.md --env ALAL_KEYRING=off --deps dist/desktop-libraries.txt $(if $(ADVISORIES),--advisories) \
	  --write-run "--self-test-store write" --proxy-run "--self-test-dead-proxy" --proxy 127.0.0.1:9 \
	  $(if $(MODEL),--local-run "--self-test $(MODEL)" --local-run "--self-test-docs $(MODEL)") \
	  --phrase "$$(sed -n 's/.*TEST_TEXT = "\([^"]*\)".*/\1/p' $(SELFTEST_SOURCE))" \
	  --secret "$$(sed -n 's/.*TEST_PASSPHRASE = "\([^"]*\)".*/\1/p' $(SELFTEST_SOURCE))" \
	  --allow-text 'ai/alal/desktop/SelfTest' --start-seconds 8 --crash-check

# One self-test of the packaged app with a real model, inside a memory limit and never beside a build:
#   make desktop-model-test TEST="--self-test /path/model.gguf"
desktop-model-test:
	RUN_LOCKS="/tmp/gradle-build.lock /tmp/alal-gradle.lock" ./scripts/limited-run.sh desktop/build/compose/binaries/main/app/Alal/bin/Alal $(TEST)

# Asks each host whether every file the desktop app offers is still there with the listed size and checksum. Downloads none of them.
desktop-links:
	folder=$$(mktemp -d) && tar xzf dist/Alal-$(DESKTOP_VERSION)-linux-x86_64.tar.gz -C "$$folder" && \
	"$$folder/Alal/bin/Alal" --self-test-list | python3 scripts/check-downloads.py --out dist/desktop-links.json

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
