# Alal for Linux

The desktop app. It compiles the Android app's shared code in place (see `shared-sources.txt`)
and adds a desktop interface, storage and native builds. Everything runs on this computer.

## Build

From the repository root:

```bash
make desktop-build
```

This builds the native engines, compiles, runs the tests and packages the app into `dist/`:
a `.tar.gz`, a `.deb`, and an AppImage when `appimagetool` is installed. Each artifact's size
and sha256 are in `dist/desktop-build-report.txt`. The version comes from `alalDesktopVersion`
in `gradle.properties` and nowhere else.

Needed: Java 17 or newer, cmake, a C and C++ compiler, cargo. For the `.deb`: `dpkg-deb`.

### Graphics card support (optional)

Chat and images can run on a graphics card through Vulkan. Both are off until switched on in
Settings. To build that support the machine needs the Vulkan headers, `glslc` and the
`spirv-headers` package:

```bash
sudo apt install libvulkan-dev glslc spirv-headers
```

Without them the build still passes and the app runs on the processor only; the build report
says which it was ("native: ... is built in" or "native: WITHOUT ..."). `spirv-headers` is
header-only, so an unpacked copy also works: put its folder in `CMAKE_PREFIX_PATH`.

## Checks

`make desktop-build SMOKE_SECONDS=8 SELFTEST_ARGS="..."` starts the packaged app and runs its
self-tests; the Makefile lists them. They use test data and a scratch store opened with a test
passphrase, never the keyring. Point `XDG_DATA_HOME` at a scratch folder when running them.

## Icon

`packaging/alal.png` is drawn from the Android launcher icon:

```bash
python3 scripts/android-vector-icon.py desktop/packaging/alal.png 256 app/src/main/res/drawable/ic_launcher_background.xml app/src/main/res/drawable/ic_launcher_foreground.xml
```
