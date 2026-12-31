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

## What the agent may reach

Everything here is off until it is switched on in the app, under Agent > Tools > Permissions.

- **Read my files**: the agent can list, search and read the home folder, which its paths call
  `Home`. Names that start with a dot are never reachable, links are never followed.
- **Change my files**: writing, moving and deleting in the home folder. Each change is shown and
  waits for a yes. The folders directly inside the home folder cannot be moved or deleted.
  Scheduled tasks never get the home folder.
- **Use other apps**: the agent reads the window of a program on the allow list as a numbered
  list (through AT-SPI, the desktop's accessibility service; no screenshots), clicks items by
  number, types into inputs and presses keys. Password fields are never read or filled.
  Terminals, system settings, installers, and banking, payment and password programs cannot be
  allowed. It needs an X11 session, `/usr/bin/python3`, and the packages `python3-gi`,
  `gir1.2-atspi-2.0`, `gir1.2-wnck-3.0` and `gir1.2-gtk-3.0` (all part of a standard Ubuntu
  desktop). It cannot work while the screen is locked.
- **Control**: its own screen. Say or type a command; Alal carries it out in the allowed programs
  without a question before each click, says what happened and listens again. Moving the mouse
  stops it at once. Changes to files still wait for a yes. It is Alal's own design, made from
  what is publicly known of how voice computer-use assistants behave; no other product's code
  or model is in it, and everything runs on this computer.
  How fast it is: nearly all of a command's time is the model reading its prompt, so the
  prompt is kept short (only the tools a command needs), read ahead of the first command and
  remembered between commands; opening a program returns its window, and one step can click
  several named items. With the graphics card on (Settings), the Calculator check takes about
  8 seconds on the test machine, and about 23 on the processor alone.
  `ALAL_ONLY=control --self-test-desktop-agent <model> <program>` prints the timing of every reply.
- **Say the task**: on the Agent screen, with a speech recognition pack installed. The result is
  read aloud when a voice is installed.

Checks that open real windows, run by hand: `Alal --self-test-computer org.gnome.Calculator 7 + 8 =`
and `Alal --self-test-desktop-agent <model.gguf> org.gnome.Calculator`. `Alal --button-sweep <folder>`
presses every button on every screen with test data; run it as `unshare -rn Alal --button-sweep <folder>`
so that nothing it presses can connect.

## Icon

`packaging/alal.png` is drawn from the Android launcher icon:

```bash
python3 scripts/android-vector-icon.py desktop/packaging/alal.png 256 app/src/main/res/drawable/ic_launcher_background.xml app/src/main/res/drawable/ic_launcher_foreground.xml
```

## AppImage

The build makes an AppImage when it finds `appimagetool`: on the PATH, or the official release
file at `~/.local/share/alal-build-deps/appimagetool-x86_64.AppImage`
(https://github.com/AppImage/appimagetool/releases, version 1.9.1). The build script checks the
file's sha256 before running it; set `APPIMAGETOOL_SHA256` for another version.

## Network

Alal is offline until “Allow network” is turned on in Settings. Every connection the app
makes goes through one class, `ai.alal.desktop.net.NetworkGate` (OkHttp 4.12.0, the Android
app's HTTP client): HTTPS only, the system's certificate authorities, no redirect to plain
HTTP, and each feature may start a connection only to the hosts it lists. A test fails the
build when another class could open a connection. Routing mirrors the Android app: direct,
Tor on this computer (127.0.0.1:9050) or a SOCKS5 proxy; with a proxy, host names are looked
up by the proxy and nothing falls back to a direct connection.

Three features have a switch of their own besides “Allow network”. All are off by default:

- **Cloud models** (the Android app's `CloudLlm`, compiled in place): OpenRouter, DeepSeek, Groq,
  Gemini, Mistral and Cerebras, with the person's own key. Every conversation starts on this
  computer; the cloud model is switched on per conversation. Documents go along only when
  allowed; mail and the agent's memory never do.
- **Web search** (`WebSearchRepository`, compiled in place): DuckDuckGo Lite and the pages it
  finds, never an address on this computer or its network. Questions that look like they are
  about the person's own mail or documents are not searched (the Android app's word list). The
  agent has it as a tool that asks before every search; schedules cannot use it.
- **Email**: reads the inbox over IMAP when asked, read-only, with jakarta.mail 1.6.8 (the JVM
  build of the Android app's library). The library opens no connection: the gate hands it a
  socket that is already routed and TLS-checked. Outlook uses Microsoft's device-code sign-in
  and needs the person's own app registration. Messages with a one-time code are not stored.
  Mail is summarized by the model on this computer only.

Keys, passwords and mail are in the encrypted database. Text from pages and mail reaches a
model only as marked data, and nothing in it can start an action without the person's yes.

Downloads (chat models from the signed list, voice and recognition packs, the pinned image
model) take their addresses and checksums from the Android source and the signed catalogue.
A download continues from where it stopped, checks free space first, and only becomes a
usable file after its SHA-256 matched; a file that does not match is deleted. A newer model
list is used only when its signature verifies and its version is newer than the one in use.
Tests use a local HTTPS server and a local fake SOCKS proxy; none touches the internet.

`--self-test-download <item> [tor]` downloads one catalogue item through the app's own
download path into the data folder (set `XDG_DATA_HOME` to a scratch folder) and reports
its size and time. It needs the internet, so `make desktop-build` does not run it.
