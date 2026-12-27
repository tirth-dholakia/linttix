# Linttix — Your Linux. Anywhere.

A rootless Android app that runs a Debian ARM64 XFCE desktop under PRoot,
with the X server built into the app.

**Status:** early. Setup and the XFCE desktop have been run on one device, a
Redmi Note 9S with Android 12. Expect rough edges.

* No root, no Termux and no separate X server app.
* Guided setup with progress, cancel, retry and repair.
* Needs an arm64 phone with Android 8.0 or newer, about 2 GB of free space
  and a network connection for the setup.


```
Kotlin + Jetpack Compose (Material 3)
        │  binds to
LinuxSessionService ── foreground, owns one PtySession
        │  JNI (libpty_bridge.so)
   pseudo-terminal ── execve
libproot.so ──-0 --link2symlink──▶ files/rootfs/debian  ──▶ start-desktop ──▶ XFCE
                                                              │
                                        Termux:X11 (:xlorie)  │  or TigerVNC :1
```

| Piece | Where | What it does |
| --- | --- | --- |
| PTY bridge | `app/src/main/cpp/` | Forks a child on a pseudo-terminal from Kotlin. |
| PRoot launcher | `core/ProotCommandBuilder.kt` | Builds the proot command line, bindings and environment. |
| Rootfs manager | `core/RootfsManager.kt` | Downloads, verifies and unpacks Debian. |
| Bootstrap | `app/src/main/assets/bootstrap-xfce.sh` | Installs XFCE inside the rootfs and writes `start-desktop`. |
| Session service | `service/LinuxSessionService.kt` | Keeps the session alive in the foreground; streams its output. |
| X server | `xlorie/` | Termux:X11 running in the app process; see its README. |

## Install

Download the APK from the
[releases page](https://github.com/tirth-dholakia/linttix/releases), open it on
the phone and allow installing from that source.

## Distributions

Debian, Ubuntu 24.04, Arch, Alpine and Fedora can be installed side by side,
each in `files/rootfs/<id>`; the chips on the setup screen switch between them.
The downloads are proot-distro's, pinned by SHA-256 in `core/Distro.kt`. The
setup script has been run for all but Debian in x86 containers; only Debian has
been run on a phone.

## Build

Requirements: JDK 17, Android SDK with platform 36, NDK `28.2.13676358`, CMake 3.22.1.
The X server also needs git, patch, make, m4, python3 and a host C compiler.
`local.properties` holds `sdk.dir` on each machine.

```sh
scripts/build-native-deps.sh        # once: PRoot, its loader and BusyBox for arm64
scripts/build-xlorie-deps.sh        # once: Termux:X11 sources for libXlorie.so
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # pure-logic unit tests
./gradlew :app:assembleRelease      # signed if ~/.linttix-signing/keystore.properties exists
```

The app builds without the prebuilt PRoot executables, but it cannot do
anything until they are in `app/src/main/jniLibs/arm64-v8a/`: the script
puts them there and checks them (arm64, 16 KB alignment, dependencies).
It needs the NDK, a host compiler and network access; see
`app/src/main/jniLibs/README.md`.

**Adding a source file?** The application id starts with `in`, which is a
Kotlin keyword. Package and import lines have to escape it with backticks:

```kotlin
package `in`.vittix.linttix.ui
import `in`.vittix.linttix.core.PtyBridge
```

## Using it

1. Open the app. On first launch it asks for the notification permission:
   the session runs as a foreground service and reports there.
2. Pick a backend and download Debian (about 35 MB, verified by SHA-256).
3. The rootfs is unpacked, then `bootstrap-xfce.sh` installs XFCE. The setup
   screen shows each step and the overall progress; **Show details** has the
   raw output. **Repair desktop** runs it again without a new download.
4. **Launch desktop** opens the desktop; **Open terminal** gives a rootfs
   shell.

The desktop keeps running when you leave the screen. **Stop** in the
notification, or on the terminal screen, ends it.

### Backends

* **Termux:X11** draws inside the app, on display `:0`. If the screen stays
  black or garbled, turn on **Legacy drawing** in the desktop toolbar and
  force-stop the app once.
* **TigerVNC** runs `vncserver :1` inside the rootfs on `127.0.0.1:5901`
  with no password, reachable only from the phone itself. The desktop screen
  hands that address to whichever VNC viewer is installed.

### On the desktop

* Touch or touchpad input, pinch to zoom, and a two-row key bar, adapted from
  [AVNC](https://github.com/gujjwal00/avnc) by Gaurav Ujjwal (GPL-3.0-or-later).
  The in-app Help lists the gestures.
* **Zoom** in the toolbar sets how large XFCE is drawn (100% to 250%).
* **Sound:** PulseAudio in the rootfs serves its output on
  `127.0.0.1:4718`, and the app plays it. That port has no password, so other
  apps on the phone could listen to what Linux is playing. Desktops set up by
  an older build need **Repair desktop** once.
* **Phone files:** allow access on the setup screen to get them at `/sdcard`
  and in the `Phone` folder. Everything in the rootfs can then read and
  change them.

## Android limits worth knowing

**Phantom process killer (Android 12+).** The OS kills an app's child
processes once there are more than about 32 of them, and XFCE gets close.
A session that dies with `SIGKILL` is reported as *killed by signal 9*. To
turn the limit off: Developer options → *Disable child process
restrictions*, or

```sh
adb shell device_config put activity_manager max_phantom_processes 2147483647
adb shell device_config set_sync_disabled_for_tests persistent
adb shell settings put global settings_enable_monitor_phantom_procs false
```

**16 KB pages.** `libpty_bridge.so` is linked with 16 KB alignment for
devices with 16 KB page sizes, and so are the prebuilt executables, which is
why the project pins NDK r28. `scripts/build-native-deps.sh` checks every
`LOAD` segment of them before installing.

## Licence

Copyright (C) 2026 Tirth Dholakia.

Linttix is free software: you can redistribute it and/or modify it under the
terms of the GNU General Public License, version 3 or (at your option) any
later version. It comes with no warranty. See [LICENSE](LICENSE).

### Third-party components

The keyboard data in `xlorie/src/main/assets/xkb/` comes from
[xkeyboard-config](https://gitlab.freedesktop.org/xkeyboard-config/xkeyboard-config)
2.44, under its own permissive licences.

PRoot and BusyBox are GPLv2; talloc, linked into PRoot, is LGPLv3;
Termux:X11 (`libXlorie.so`, built from
[termux/termux-x11](https://github.com/termux/termux-x11) at
`8560da9dcff85a97b63238f162474c1e9ef31824`, v1.03.03, and `LorieView.java`,
adapted from it) is GPLv3, so the APK as a whole is distributed under the
GPLv3; see `xlorie/README.md` for attribution and sources. An APK that ships them has to honour those licences;
`app/src/main/jniLibs/README.md` says what that involves for the prebuilt
executables.
