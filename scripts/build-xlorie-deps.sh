#!/usr/bin/env bash
#
# Prepares what :xlorie is built from:
#
#   build-native/xlorie/termux-x11   termux/termux-x11 at the pinned commit, with
#                                    its submodules and xlorie/patches applied.
#                                    Gradle builds libXlorie.so from it.
#   build-native/bison               bison, only when the host has none
#   xlorie/src/main/assets/xkb       XKB keyboard data (committed; rebuilt here)
#
#   scripts/build-xlorie-deps.sh          sources (and bison): needed before a build
#   scripts/build-xlorie-deps.sh --xkb    also regenerate the XKB assets
#
# The checkout is scratch: each run resets it to the pinned commit plus the
# patches, so turn edits made there into a patch before running this again.
#
# Needs git, curl, patch, make, a C compiler, m4, python3 and, for --xkb,
# ninja. Linux only.

set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
WORK=$ROOT/build-native
LOGS=$WORK/log
# shellcheck source=native-deps/common.sh
. "$ROOT/scripts/native-deps/common.sh"

X11_REPO=https://github.com/termux/termux-x11.git
X11_COMMIT=8560da9dcff85a97b63238f162474c1e9ef31824     # v1.03.03; also in xlorie/BUILD-INFO.txt
SRC=$WORK/xlorie/termux-x11

BISON_VERSION=3.8.2
BISON_URL=https://ftp.gnu.org/gnu/bison/bison-$BISON_VERSION.tar.xz
BISON_SHA256=9bba0214ccf7f1079c5d59210045227bcf619519840ebfa80cd3849cff5a5bf2
BISON_KEY=7DF84374B1EE1F9764BBE25D0DDCAA3278D5264E     # Akim Demaille

XKB_VERSION=2.44        # = XkbExtractor.VERSION
XKB_URL=https://www.x.org/releases/individual/data/xkeyboard-config/xkeyboard-config-$XKB_VERSION.tar.xz
XKB_SHA256=54d2c33eeebb031d48fa590c543e54c9bcbd0f00386ebc6489b2f47a0da4342a
XKB_KEY=FFB4CCD275AAA422F5F9808E0661D98FC933A145       # Sergey Udaltsov
MESON_VERSION=1.13.1

with_xkb=
case ${1:-} in
    '') ;;
    --xkb) with_xkb=1 ;;
    *) sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac

mkdir -p "$LOGS" "$WORK/xlorie"

# ---- Termux:X11 ---------------------------------------------------------------------

log "Termux:X11 at $X11_COMMIT"
if [ ! -d "$SRC/.git" ]; then
    git init --quiet "$SRC"
    git -C "$SRC" remote add origin "$X11_REPO"
fi
if ! git -C "$SRC" cat-file -e "$X11_COMMIT^{commit}" 2>/dev/null; then
    build x11-fetch git -C "$SRC" fetch --depth 1 origin "$X11_COMMIT"
fi
build x11-checkout git -C "$SRC" checkout --force "$X11_COMMIT"
build x11-submodules git -C "$SRC" submodule update --init --recursive --force --depth 1
# Upstream's CMake patches the submodules as it configures; start from pristine ones.
build x11-submodules-clean git -C "$SRC" submodule foreach --recursive 'git checkout --quiet --force . && git clean -qfdx'
for patch in "$ROOT"/xlorie/patches/*.patch; do
    build x11-patch git -C "$SRC" apply --whitespace=nowarn "$patch"
done

# ---- bison --------------------------------------------------------------------------

if ! command -v bison >/dev/null && [ ! -x "$WORK/bison/inst/bin/bison" ]; then
    log "bison $BISON_VERSION (the host has none)"
    mkdir -p "$WORK/dl/bison" "$WORK/bison"
    archive=$(fetch "$BISON_URL" "$BISON_SHA256" "$WORK/dl/bison")
    signature=$(fetch "$BISON_URL.sig" - "$WORK/dl/bison")
    signed_by "$BISON_KEY" "$signature" "$archive"
    rm -rf "$WORK/bison/bison-$BISON_VERSION"
    tar -xJf "$archive" -C "$WORK/bison"
    (
        cd "$WORK/bison/bison-$BISON_VERSION"
        build bison-configure ./configure --prefix="$WORK/bison/inst" --disable-nls
        build bison make -j "$(nproc)" install
    )
fi

# ---- XKB data -----------------------------------------------------------------------

if [ -n "$with_xkb" ]; then
    log "xkeyboard-config $XKB_VERSION"
    mkdir -p "$WORK/dl/xkb" "$WORK/dl/meson"
    archive=$(fetch "$XKB_URL" "$XKB_SHA256" "$WORK/dl/xkb")
    signature=$(fetch "$XKB_URL.sig" - "$WORK/dl/xkb")
    signed_by "$XKB_KEY" "$signature" "$archive"

    if command -v meson >/dev/null; then
        meson=(meson)
    else
        rm -rf "$WORK/tool/meson" && mkdir -p "$WORK/tool/meson"
        build meson-download python3 -I -m pip download --no-deps --only-binary=:all: \
            --dest "$WORK/dl/meson" "meson==$MESON_VERSION"
        python3 -I -m zipfile -e "$WORK/dl/meson/meson-$MESON_VERSION-py3-none-any.whl" "$WORK/tool/meson"
        meson=(env "PYTHONPATH=$WORK/tool/meson" python3 -m mesonbuild.mesonmain)
    fi

    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT
    mkdir "$tmp/src"
    tar -xJf "$archive" -C "$tmp/src" --strip-components=1
    build xkb-setup "${meson[@]}" setup "$tmp/build" "$tmp/src" --prefix=/usr -Dnls=false
    build xkb-build "${meson[@]}" compile -C "$tmp/build"
    build xkb-install "${meson[@]}" install -C "$tmp/build" --destdir "$tmp/stage"

    data=$(dirname "$(find "$tmp/stage" -type d -name symbols | head -n 1)")
    assets=$ROOT/xlorie/src/main/assets/xkb
    rm -rf "$assets" && mkdir -p "$assets/rules"
    cp -r "$data"/compat "$data"/geometry "$data"/keycodes "$data"/symbols "$data"/types "$assets/"
    # The server asks for the "evdev" rules; the .xml and .lst catalogues are for UIs.
    cp "$data/rules/evdev" "$data/rules/base" "$assets/rules/"
    cp "$tmp/src/COPYING" "$assets/COPYING"
fi

log 'Done'
