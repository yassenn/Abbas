# Reusable entry points (also what the remote assistant runs through Claude Connect).
.PHONY: build audit verify-models verify-candidates device-audit catalog-key catalog catalog-verify voice-hashes vendor-sherpa

build:
	./scripts/build-apk.sh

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

SHERPA_VERSION ?= 1.12.21
SHERPA_AAR ?= app/libs/sherpa-onnx-static-link-onnxruntime-$(SHERPA_VERSION).aar
SHERPA_URL ?= https://huggingface.co/csukuangfj/sherpa-onnx-libs/resolve/main/android/aar/$(SHERPA_VERSION)/sherpa-onnx-static-link-onnxruntime-$(SHERPA_VERSION).aar
# Pinned (28713506 bytes). Set empty (SHERPA_SHA256=) to download and print the hash only.
SHERPA_SHA256 ?= 6d1bf9a2ede218d9f33115f494058b83ae5c2af8a8275e64353c3de8c83a2603

vendor-sherpa:
	python3 scripts/fetch-verified.py $(SHERPA_URL) $(SHERPA_AAR) $(SHERPA_SHA256)

catalog-key:
	./tools/catalog/catalog.sh keygen

catalog:
	./tools/catalog/catalog.sh publish

catalog-verify:
	./tools/catalog/catalog.sh verify
