# `:xlorie` — Termux:X11 in the app process

An X server (`libXlorie.so`, display `:0`) loaded into Linttix itself. There
is no `app_process` helper, no binder or AIDL, and none of Termux:X11's
`MainActivity`. The namespace is upstream's, `com.termux.x11`, so its JNI
names resolve unchanged. `BUILD-INFO.txt` records the upstream commit.

## Building

```sh
scripts/build-xlorie-deps.sh          # once: fetches and patches the sources
./gradlew :app:assembleDebug
```

The sources land in `build-native/xlorie/termux-x11` (gitignored), and Gradle
runs upstream's CMake build there. Run the script again after deleting
`build-native/` or changing a patch. It resets the checkout, so turn edits
made there into a patch first:

```sh
git -C build-native/xlorie/termux-x11 diff --ignore-submodules > xlorie/patches/0001-linttix-embed-in-process.patch
```

`--xkb` also regenerates the committed keyboard data in `src/main/assets/xkb`.

## Pieces

| File | What it does |
| --- | --- |
| `XlorieServer.kt` | Starts the server once per process; hands out view connections. |
| `XkbExtractor.kt` | Unpacks the XKB data to `files/usr/share/X11/xkb`. |
| `LorieView.java` | Draws the screen, takes input and IME text, syncs the clipboard. |
| `CmdEntryPoint.java` | The server's native methods. |
| `input/InputStub.kt` | Button numbers and evdev key codes. |

The server still talks to the view over a socket pair and shared memory, as
upstream does; only the way the two ends are introduced has changed. Its
socket is `files/shared-tmp/.X11-unix/X0`, which PRoot shows the guest as
`/tmp/.X11-unix/X0`.

## What the patch changes

Native code:

* `MainActivity`, binder (`binder-adapter.cpp`), the `app_process` loader
  (`loader.c`, `lorieMain`), the TCP "knock" listener and the stderr redirect
  are removed or left out of the build.
* A new `CmdEntryPoint.ready()`, set from `ddxReady()`, says when the server
  can take a connection.
* Clipboard text reaches Java as `byte[]`, through `setClipboardText`.
* `CPU_ZERO` before the affinity mask is filled in.
* `__builtin_available` guards rewritten into the form clang accepts.
* CMake: third-party static libraries are compiled with `-w`. Upstream's own
  `lorie/` sources keep their warnings.

`LorieView.java` is rewritten from upstream's: no preferences, so the X
screen is always the view's size; no zoom, picture-in-picture, DeX or extra
keys; key codes passed to `sendKeyEvent` are Linux evdev codes.

## Limits

* X.Org cannot be restarted inside a process. A fatal server error ends the
  app, and a changed "Legacy drawing" setting applies after the app is
  force-stopped.
* Touch is mouse emulation only; no stylus or direct touch.

## Licensing and attribution

Termux:X11, © its authors (Termux:X11 was started by Twaik Yont), is
licensed under the GNU General Public License v3.0. `libXlorie.so` and
`LorieView.java` derive from it, and an APK containing them must be
distributed under terms compatible with the GPLv3, with the corresponding
source: the upstream commit and submodules in `BUILD-INFO.txt` plus
`patches/`. The library links X.Org server, pixman, libXfont2 and related
libraries under their own MIT/X11-style licences. The keyboard data is from
xkeyboard-config; see `src/main/assets/xkb/COPYING`.
