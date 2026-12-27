#!/usr/bin/env bash
#
# Builds the three prebuilt executables Linttix runs under PRoot: arm64-v8a,
# with the Android NDK, 16 KB page aligned.
#
#   libproot.so          PRoot, built from termux/proot (GPL-2.0-or-later)
#   libproot-loader.so   its loader, unbundled (same licence)
#   libbusybox.so        BusyBox, static (GPL-2.0)
#
# talloc (LGPL-3.0-or-later) is linked statically into libproot.so; see
# app/src/main/jniLibs/README.md for what that means for a release.
#
# Downloads, sources and build trees live under build-native/, which is
# gitignored and can be deleted at any time. Archives are checked against the
# hashes below before anything is extracted, and the signatures as well when
# gpg has the signing keys: import them, or point GNUPGHOME at a keyring that
# does.
#
#   scripts/build-native-deps.sh                   build, verify, install
#   PROOT_REF=<commit> scripts/build-native-deps.sh
#                              build that proot commit, not the latest
#
# Needs the NDK named in app/build.gradle.kts, and make, gcc, git, curl,
# patch, file and sha256sum. Linux only (GNU sed).

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
HERE=$ROOT/scripts/native-deps
WORK=$ROOT/build-native
OUT=$WORK/out
LOGS=$WORK/log
JNI_LIBS=$ROOT/app/src/main/jniLibs/arm64-v8a

NDK_VERSION=28.2.13676358      # = ndkVersion in app/build.gradle.kts
API=28                         # Android API level the binaries are built for
CC_TRIPLE=aarch64-linux-android

TALLOC_VERSION=2.4.4
TALLOC_URL=https://www.samba.org/ftp/talloc/talloc-$TALLOC_VERSION.tar.gz
TALLOC_SHA256=55e47994018c13743485544e7206780ffbb3c8495e704a99636503e6e77abf59
TALLOC_KEY=9147A339719518EE9011BCB54793916113084025    # Samba Library Distribution Key

BUSYBOX_VERSION=1.38.0
BUSYBOX_URL=https://busybox.net/downloads/busybox-$BUSYBOX_VERSION.tar.bz2
BUSYBOX_SHA256=34f9ea6ff8636f2c9241153b9114eefa9e65674a45318ae1ef95bb5f31c53bb2
BUSYBOX_KEY=C9E9416F76E610DBD09D040F47B70C55ACC9965B     # Denis Vlasenko
BUSYBOX_EPOCH=1778630400        # 2026-05-13, the newest file in the tarball

PROOT_REPO=https://github.com/termux/proot.git
PROOT_REF=${PROOT_REF:-}       # empty: the latest commit on the default branch
# Where proot looks for its loader when PROOT_LOADER is not set. The app
# always sets PROOT_LOADER; this is what a plain "proot" would fall back to.
PROOT_LOADER_DIR=/data/local/tmp/linttix-proot

# Bionic has none of these; each option needs one and is of no use under
# Android anyway. Applets depending on another one here go with it.
#   LOADFONT, SETFONT       <sys/kd.h>: Linux console fonts
#   CONSPY                  <sys/kd.h>: Linux console screenshots
#   HOSTID                  gethostid()
#   ADJTIMEX                adjtimex(), which it uses without including <sys/timex.h>
#   ETHER_WAKE              ether_hostton(), and raw sockets
#   FEATURE_UTMP, _WTMP     updwtmpx() and utmpxname(); Android has no utmp
#   FEATURE_SU_CHECKS_SHELLS  getusershell()
#   FSCK_MINIX, MKFS_MINIX  setbit() and clrbit(), glibc's <sys/fs.h>
#   IPCS, IPCRM             union semun, which bionic's <sys/sem.h> defines too
#   SWAPON, SWAPOFF         BusyBox skips <sys/swap.h> on bionic, then calls it
#   TC                      TCA_CBQ_* constants that current kernel headers lack
BUSYBOX_OFF=(LOADFONT SETFONT CONSPY HOSTID ADJTIMEX ETHER_WAKE FEATURE_UTMP FEATURE_WTMP
             FEATURE_SU_CHECKS_SHELLS FSCK_MINIX MKFS_MINIX IPCS IPCRM SWAPON SWAPOFF TC)
# What the app relies on: static, and tar able to unpack the rootfs image
# with long options and xz. BUSYBOX is the multi-call entry the app calls
# ("busybox tar ...").
BUSYBOX_ON=(STATIC BUSYBOX TAR FEATURE_TAR_FROM FEATURE_TAR_LONG_OPTIONS
            FEATURE_SEAMLESS_XZ FEATURE_SEAMLESS_LZMA FEATURE_SEAMLESS_GZ)

HOSTCC=${HOSTCC:-gcc}
NDK_DIR=${NDK_DIR:-}

log() { printf '\n== %s\n' "$*" >&2; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

# ---- Tools --------------------------------------------------------------------------

if [ "${1:-}" = --help ] || [ "${1:-}" = -h ]; then
    sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'
    exit 0
fi

for tool in make git curl patch file awk; do
    command -v "$tool" >/dev/null || die "$tool is not installed"
done
command -v "$HOSTCC" >/dev/null || die "host compiler $HOSTCC is not installed"
if command -v nproc >/dev/null; then
    JOBS=$(nproc)
else
    JOBS=$(getconf _NPROCESSORS_ONLN)
fi
sha256_of() {
    if command -v sha256sum >/dev/null; then
        sha256sum "$1" | cut -d' ' -f1
    else
        shasum -a 256 "$1" | cut -d' ' -f1
    fi
}

if [ -z "$NDK_DIR" ]; then
    # Same lookup as Gradle: local.properties, then the usual SDK locations.
    sdk=
    if [ -f "$ROOT/local.properties" ]; then
        sdk=$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | head -n 1 | sed 's/\\:/:/g')
    fi
    for candidate in "$sdk" "${ANDROID_HOME:-/nonexistent}" "${ANDROID_SDK_ROOT:-/nonexistent}" "$HOME/Android/Sdk"; do
        if [ -n "$candidate" ] && [ -x "$candidate/ndk/$NDK_VERSION/toolchains/llvm/prebuilt" ]; then
            NDK_DIR=$candidate/ndk/$NDK_VERSION
            break
        fi
    done
fi
[ -d "$NDK_DIR/toolchains/llvm/prebuilt" ] || die "NDK $NDK_VERSION not found; set NDK_DIR"
NDK_TAG=$(ls "$NDK_DIR/toolchains/llvm/prebuilt" | head -n 1)
TC=$NDK_DIR/toolchains/llvm/prebuilt/$NDK_TAG/bin
CC_TARGET=$TC/$CC_TRIPLE$API-clang
"$CC_TARGET" --version >/dev/null || die "$CC_TARGET does not run"
CLANG_VERSION=$("$CC_TARGET" --version | head -n 1 | sed 's/.*version //')

# Runs a command with its output in a log file, showing the end of it if the
# command fails. The builds are far too chatty for the terminal.
build() {   # build <log name> <command...>
    local name=$1
    shift
    if ! "$@" >"$LOGS/$name.log" 2>&1; then
        tail -n 40 "$LOGS/$name.log"
        die "$name failed; full output in $LOGS/$name.log"
    fi
}

# Downloads <url> into its own directory unless a copy with the right hash is
# already there. Pass "-" to skip the hash (signature sidecars).
fetch() {   # fetch <url> <sha256 or -> <directory>
    local url=$1 sum=$2 dir=$3 file
    file=$dir/${url##*/}
    if [ ! -f "$file" ] || { [ "$sum" != - ] && [ "$(sha256_of "$file")" != "$sum" ]; }; then
        log "Downloading ${url##*/}"
        curl -fsSL --retry 3 -o "$file" "$url" || die "download failed: $url"
    fi
    if [ "$sum" != - ]; then
        [ "$(sha256_of "$file")" = "$sum" ] || die "$file: SHA-256 mismatch"
    fi
    printf '%s\n' "$file"
}

# Checks a signature when gpg and its key are around, and says so when not.
signed_by() {   # signed_by <fingerprint> <signature> [<signed file>]
    local key=$1 sig=$2 data=${3:-}
    command -v gpg >/dev/null || { printf '   (gpg not installed: %s not checked)\n' "${sig##*/}"; return; }
    if ! gpg --list-keys "$key" >/dev/null 2>&1; then
        printf '   (key %s not in keyring: %s not checked)\n' "$key" "${sig##*/}"
        return
    fi
    if [ -n "$data" ]; then
        status=$(gpg --status-fd 1 --verify "$sig" "$data" 2>/dev/null) || true
    else
        # Samba signs the uncompressed tarball.
        status=$(gzip -dc "${sig%.tar.asc}.tar.gz" | gpg --status-fd 1 --verify "$sig" - 2>/dev/null) || true
    fi
    grep "^\\[GNUPG:\\] VALIDSIG $key" >/dev/null <<< "$status" || die "$sig: not signed by $key"
}

# Every LOAD segment at 16 KB or above, which is what devices with 16 KB
# pages need; the NDK's default would be 4 KB.
check_load_alignment() {   # check_load_alignment <file>
    local f=$1 align
    local loads
    loads=$("$TC/llvm-readelf" -lW "$f" | awk '$1 == "LOAD" { print $NF }')
    [ -n "$loads" ] || die "$f: no LOAD segments"
    for align in $loads; do
        [ $((align)) -ge 16384 ] || die "$f: LOAD segment aligned $align, below 16 KB"
    done
}

check_arm64_elf() {   # check_arm64_elf <file>
    local f=$1
    file "$f" | grep 'ELF 64-bit LSB.*ARM aarch64' >/dev/null || die "$f: $(file -b "$f")"
    check_load_alignment "$f"
    if "$TC/llvm-readelf" -S "$f" | grep '\.symtab' >/dev/null; then die "$f: not stripped"; fi
}

check_static() {   # check_static <file>
    local f=$1
    if "$TC/llvm-readelf" -d "$f" 2>/dev/null | grep NEEDED >/dev/null; then die "$f: depends on shared libraries"; fi
}

# ---- Start --------------------------------------------------------------------------

rm -rf "$OUT" "$LOGS"
mkdir -p "$OUT" "$LOGS" "$WORK/dl/busybox" "$WORK/dl/talloc"
printf 'NDK %s (%s, clang %s), API %d, %d jobs\n' "$NDK_DIR" "$NDK_TAG" "$CLANG_VERSION" "$API" "$JOBS"

# ---- talloc -------------------------------------------------------------------------

log 'talloc 2.4.4'
TALLOC_ARC=$(fetch "$TALLOC_URL" "$TALLOC_SHA256" "$WORK/dl/talloc")
TALLOC_ASC=$(fetch "${TALLOC_URL%.tar.gz}.tar.asc" - "$WORK/dl/talloc")
signed_by "$TALLOC_KEY" "$TALLOC_ASC"
rm -rf "$WORK/src/talloc" && mkdir -p "$WORK/src/talloc"
tar -xzf "$TALLOC_ARC" -C "$WORK/src/talloc"
TALLOC_SRC=$WORK/src/talloc/talloc-$TALLOC_VERSION

# One source file; Samba's build system is not worth dragging in for it.
build talloc "$CC_TARGET" -O2 -fPIC -I"$HERE/talloc" -I"$TALLOC_SRC" -c "$TALLOC_SRC/talloc.c" -o "$OUT/talloc.o"
"$TC/llvm-ar" rcs "$OUT/libtalloc.a" "$OUT/talloc.o"

# ---- PRoot --------------------------------------------------------------------------

log "PRoot ($PROOT_REPO${PROOT_REF:+ at $PROOT_REF})"
rm -rf "$WORK/src/proot"
build proot-clone git clone --quiet "$PROOT_REPO" "$WORK/src/proot"
if [ -n "$PROOT_REF" ]; then
    build proot-checkout git -C "$WORK/src/proot" checkout --quiet "$PROOT_REF"
fi
PROOT_COMMIT=$(git -C "$WORK/src/proot" rev-parse HEAD)
PROOT_DATE=$(git -C "$WORK/src/proot" log -1 --format=%cs)
PROOT_SUBJECT=$(git -C "$WORK/src/proot" log -1 --format=%s)
printf '   %s (%s) %s\n' "$PROOT_COMMIT" "$PROOT_DATE" "$PROOT_SUBJECT"

# PROOT_UNBUNDLE_LOADER makes the loader a separate file instead of a blob
# inside proot. LINTTIX_LIBPATH (see ndk-clang-16k) is where -ltalloc is
# found; CPPFLAGS has to come from the environment, the Makefile adds to it.
# The Makefile is told not to strip: talloc is verified on the symbols first.
export LINTTIX_REAL_CC=$CC_TARGET
export LINTTIX_LIBPATH=$OUT
export CPPFLAGS="-I$TALLOC_SRC"
build proot-clean make -C "$WORK/src/proot/src" clean
build proot make -C "$WORK/src/proot/src" -j "$JOBS" \
    CC="$HERE/ndk-clang-16k" STRIP=true \
    OBJCOPY="$TC/llvm-objcopy" OBJDUMP="$TC/llvm-objdump" \
    PROOT_UNBUNDLE_LOADER="$PROOT_LOADER_DIR"
unset LINTTIX_REAL_CC LINTTIX_LIBPATH CPPFLAGS
# talloc has to be inside the executable, not expected next to it.
"$TC/llvm-nm" "$WORK/src/proot/src/proot" | grep ' [TR] talloc_init$' >/dev/null \
    || die 'proot: talloc is not linked in'
"$TC/llvm-strip" -o "$OUT/libproot.so" "$WORK/src/proot/src/proot"
"$TC/llvm-strip" -o "$OUT/libproot-loader.so" "$WORK/src/proot/src/loader/loader"

# ---- BusyBox ------------------------------------------------------------------------

log "BusyBox $BUSYBOX_VERSION"
BUSYBOX_ARC=$(fetch "$BUSYBOX_URL" "$BUSYBOX_SHA256" "$WORK/dl/busybox")
BUSYBOX_SIG=$(fetch "$BUSYBOX_URL.sig" - "$WORK/dl/busybox")
signed_by "$BUSYBOX_KEY" "$BUSYBOX_SIG" "$BUSYBOX_ARC"
rm -rf "$WORK/src/busybox" && mkdir -p "$WORK/src/busybox"
tar -xjf "$BUSYBOX_ARC" -C "$WORK/src/busybox"
BB_SRC=$WORK/src/busybox/busybox-$BUSYBOX_VERSION

# The same sources should give the same file, so that anyone can check a
# shipped one against them. BusyBox puts the time of its configuration step
# into its version banner: kconfig can be told not to record one, and the
# banner then carries the release's date instead (BUSYBOX_EPOCH).
export KCONFIG_NOTIMESTAMP=1
export SOURCE_DATE_EPOCH=$BUSYBOX_EPOCH

build busybox-patch patch -d "$BB_SRC" -p1 --fuzz=0 < "$HERE/busybox-$BUSYBOX_VERSION-bionic.patch"
build busybox-defconfig make -C "$BB_SRC" HOSTCC="$HOSTCC" defconfig

# defconfig, then what Bionic cannot do goes out and static comes in.
off=$(IFS="|"; printf '%s' "${BUSYBOX_OFF[*]}")
sed -i -E "s@^# CONFIG_STATIC is not set\$@CONFIG_STATIC=y@
           s@^CONFIG_(${off})=y\$@# CONFIG_\1 is not set@" "$BB_SRC/.config"
# Settles the configuration, answering any new question with its default.
# yes ends on SIGPIPE (141) once make stops reading: that is success.
yes '' | make -C "$BB_SRC" HOSTCC="$HOSTCC" oldconfig >"$LOGS/busybox-oldconfig.log" 2>&1 || [ "$?" -eq 141 ]
for sym in "${BUSYBOX_ON[@]}"; do
    grep -q "^CONFIG_$sym=y\$" "$BB_SRC/.config" || die "BusyBox config: CONFIG_$sym is not set"
done
for sym in "${BUSYBOX_OFF[@]}"; do
    grep -q "^# CONFIG_$sym is not set\$" "$BB_SRC/.config" || die "BusyBox config: CONFIG_$sym is still set"
done

# LDLIBS on the command line replaces the Makefile's list, which asks for
# -lresolv because the compiler's triple contains "linux". Bionic keeps the
# resolver in libc and ships no libresolv.
export LINTTIX_REAL_CC=$CC_TARGET
# The date goes in as a C string literal: single quotes for the shell, double
# quotes for the compiler, the same way the Makefile defines BB_VER.
export CPPFLAGS="-include $HERE/bionic-compat.h -DBB_EXTRA_VERSION='\" ($(date -u -d "@$BUSYBOX_EPOCH" +%F))\"'"
build busybox make -C "$BB_SRC" -j "$JOBS" \
    HOSTCC="$HOSTCC" CC="$HERE/ndk-clang-16k" STRIP="$TC/llvm-strip" LDLIBS=m
unset LINTTIX_REAL_CC CPPFLAGS KCONFIG_NOTIMESTAMP SOURCE_DATE_EPOCH
cp "$BB_SRC/busybox" "$OUT/libbusybox.so"

# ---- Verify -------------------------------------------------------------------------

log 'Verifying'
for f in libproot.so libproot-loader.so libbusybox.so; do
    check_arm64_elf "$OUT/$f"
done
check_static "$OUT/libproot-loader.so"
check_static "$OUT/libbusybox.so"

# A dynamic executable can only start through Android's linker.
"$TC/llvm-readelf" -lW "$OUT/libproot.so" \
    | grep 'Requesting program interpreter: /system/bin/linker64' >/dev/null \
    || die "libproot.so: not linked for /system/bin/linker64"
needed=$("$TC/llvm-readelf" -d "$OUT/libproot.so" | awk -F'[][]' '/NEEDED/ { print $2 }' | sort | tr '\n' ' ')
for lib in $needed; do
    case $lib in
        libc.so|libm.so|libdl.so|liblog.so) ;;
        *) die "libproot.so needs $lib, which is not a standard Bionic library" ;;
    esac
done
# talloc is linked in, not expected at run time.
if "$TC/llvm-readelf" --dyn-syms -W "$OUT/libproot.so" | awk '$7 == "UND" { print $8 }' | grep '^talloc_' >/dev/null; then
    die 'libproot.so: talloc symbols left undefined'
fi
# Built for API 28, but the app installs from minSdk: a function from a
# newer libc would be missing on such a device. Bionic's symbol versions say
# when one appeared: LIBC and LIBC_DEPRECATED are the baseline (up to 23),
# then LIBC_N is 24, LIBC_O 26 and LIBC_P 28.
min_sdk=$(sed -n 's/^ *minSdk = \([0-9][0-9]*\).*/\1/p' "$ROOT/app/build.gradle.kts")
[ -n "$min_sdk" ] || die 'minSdk not found in app/build.gradle.kts'
for version in $("$TC/llvm-readelf" --dyn-syms -W "$OUT/libproot.so" | awk '$7 == "UND" { print $8 }' \
                    | sed -n 's/^.*@//p' | sort -u); do
    case $version in
        LIBC|LIBC_DEPRECATED) api=23 ;;
        LIBC_N) api=24 ;;
        LIBC_O) api=26 ;;
        LIBC_P) api=28 ;;
        *) api=999 ;;
    esac
    [ "$api" -le "$min_sdk" ] || die "libproot.so imports $version symbols: needs API $api, the app's minSdk is $min_sdk"
done
printf '   libproot.so needs: %s (nothing newer than API %s)\n' "${needed:-none}" "$min_sdk"

# ---- Install ------------------------------------------------------------------------

log "Installing into app/src/main/jniLibs/arm64-v8a"
mkdir -p "$JNI_LIBS"
for f in libproot.so libproot-loader.so libbusybox.so; do
    install -m 0755 "$OUT/$f" "$JNI_LIBS/$f"
done

{
    printf 'Made by scripts/build-native-deps.sh on %s.\n\n' "$(date -u +%Y-%m-%d)"
    printf 'Target: arm64-v8a, Android API %d, 16 KB page alignment\n' "$API"
    printf 'NDK: %s, clang %s\n\n' "$NDK_VERSION" "$CLANG_VERSION"
    printf 'libproot.so, libproot-loader.so\n'
    printf '  %s\n  commit %s (%s)\n' "$PROOT_REPO" "$PROOT_COMMIT" "$PROOT_DATE"
    printf '  PROOT_UNBUNDLE_LOADER=%s\n' "$PROOT_LOADER_DIR"
    printf '  needs: %s\n\n' "${needed:-none}"
    printf 'libbusybox.so (static)\n'
    printf '  %s\n  SHA-256 %s\n' "$BUSYBOX_URL" "$BUSYBOX_SHA256"
    printf '  defconfig, CONFIG_STATIC=y, off: %s\n' "${BUSYBOX_OFF[*]}"
printf '  built to be reproducible; banner date from BUSYBOX_EPOCH=%s\n\n' "$BUSYBOX_EPOCH"
    printf 'libtalloc.a, linked into libproot.so\n'
    printf '  %s\n  SHA-256 %s\n\n' "$TALLOC_URL" "$TALLOC_SHA256"
    printf 'SHA-256 of the files:\n'
    for f in libproot.so libproot-loader.so libbusybox.so; do
        printf '  %s  %s\n' "$(sha256_of "$JNI_LIBS/$f")" "$f"
    done
} > "$ROOT/app/src/main/jniLibs/BUILD-INFO.txt"

ls -l "$JNI_LIBS"/libproot.so "$JNI_LIBS"/libproot-loader.so "$JNI_LIBS"/libbusybox.so
printf '\nScratch kept in %s (gitignored); safe to delete.\n' "$WORK"
