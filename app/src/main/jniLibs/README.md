# Prebuilt PRoot executables

Three **arm64-v8a** executables live in `arm64-v8a/`. Do not build them by
hand; run this from the repository root and commit the result:

```sh
scripts/build-native-deps.sh
```

`BUILD-INFO.txt` next to this file says what was built, from which sources
and with which NDK.

| File | What it is |
| --- | --- |
| `libproot.so` | PRoot from `termux/proot`, with talloc linked in. |
| `libproot-loader.so` | PRoot's loader, unbundled from the PRoot binary. |
| `libbusybox.so` | BusyBox 1.38.0, static. |

## Why they are named `lib*.so`

Android only lets an app execute files from `nativeLibraryDir`. The only way
into that directory is to ship a file as a native library, which is why each
executable carries a `lib*.so` name. `useLegacyPackaging = true` and
`android:extractNativeLibs="true"` make the installer unpack them there with
the executable bit set, and the app runs them straight from that path.

## What the script guarantees

* Built for `arm64-v8a` with the NDK's clang, against bionic. A Linux
  distro's `proot` or `busybox` will not run on Android.
* Every `LOAD` segment aligned to 16 KB, for devices with 16 KB pages. The
  app's own library follows the same rule; see `app/src/main/cpp/CMakeLists.txt`.
* `libbusybox.so` and `libproot-loader.so` are static: no dependencies.
* `libproot.so` needs nothing but bionic's `libc.so` and `libdl.so`, and
  imports nothing newer than the app's `minSdk`, although it is built for
  API 28. The script checks both.

## Things to know when using them

**PRoot needs `PROOT_LOADER`.** The loader is not where PRoot would look for
it by default; every PRoot invocation has to point `PROOT_LOADER` at
`libproot-loader.so`, and `PROOT_TMP_DIR` at somewhere writable.
`ProotCommandBuilder` does that for the app. Without `PROOT_LOADER`, PRoot
falls back to `/data/local/tmp/linttix-proot/loader`, which only exists if
somebody put it there.

**BusyBox is called as `busybox`.** BusyBox takes the applet from `argv[0]`
and only understands `busybox <applet>` when that name ends in "busybox";
run as `libbusybox.so tar …` it says *applet not found*. The extraction
command binds the file to `/busybox` with PRoot and runs it from there.

**BusyBox is `defconfig`, minus what Bionic has no use for.** `tar` is what
the app needs; the rest is a normal BusyBox of some 390 applets. Off:
console font tools, `conspy`, `hostid`, `adjtimex`, `ether-wake`, utmp and
wtmp support, `su`'s shell check, the Minix filesystem tools, `ipcs` and
`ipcrm`, `swapon` and `swapoff`, and `tc`. The script lists why for each.
As a static binary it cannot resolve names through Android's DNS, so
`wget`, `nslookup` and friends are of little use.

## Licence

PRoot is GPLv2-or-later and BusyBox is GPLv2. Distributing an APK that
contains them means complying with those licences, including offering the
corresponding source: the upstream archives and the clone, at the commits
recorded in `BUILD-INFO.txt`, plus `scripts/native-deps/` for the changes.

talloc is LGPL-3.0-or-later and is linked statically into `libproot.so`.
PRoot being "or-later", the combination is taken under the GPLv3, which the
LGPL is designed to be linked with. The LGPL also wants users to be able to
rebuild with a talloc of their own, which offering the sources together with
the build script covers: it regenerates every object from the recorded
inputs.
