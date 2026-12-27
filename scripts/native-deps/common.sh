# What the native build scripts share: downloads that are verified before
# anything is built from them, and build steps that keep their output in a
# log instead of the terminal.
#
# The script including this defines ROOT (the repository), WORK (its scratch
# directory) and LOGS (WORK/log).

log() { printf '\n== %s\n' "$*" >&2; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

# Runs a command with its output in a log file, showing the end of it if the
# command fails. Native builds are far too chatty for the terminal.
build() {   # build <log name> <command...>
    local name=$1
    shift
    if ! "$@" >"$LOGS/$name.log" 2>&1; then
        tail -n 40 "$LOGS/$name.log"
        die "$name failed; full output in $LOGS/$name.log"
    fi
}

sha256_of() {
    if command -v sha256sum >/dev/null; then
        sha256sum "$1" | cut -d' ' -f1
    else
        shasum -a 256 "$1" | cut -d' ' -f1
    fi
}

# Downloads <url> into its own directory unless a copy with the right hash is
# already there. Pass "-" to skip the hash (signature sidecars). Prints the
# file's path.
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
# Samba signs the uncompressed tarball: <signature> alone then means "the
# archive next to me, gunzipped".
signed_by() {   # signed_by <fingerprint> <signature> [<signed file>]
    local key=$1 sig=$2 data=${3:-} status
    command -v gpg >/dev/null || { printf '   (gpg not installed: %s not checked)\n' "${sig##*/}"; return; }
    if ! gpg --list-keys "$key" >/dev/null 2>&1; then
        printf '   (key %s not in keyring: %s not checked)\n' "$key" "${sig##*/}"
        return
    fi
    if [ -n "$data" ]; then
        status=$(gpg --status-fd 1 --verify "$sig" "$data" 2>/dev/null) || true
    else
        status=$(gzip -dc "${sig%.tar.asc}.tar.gz" | gpg --status-fd 1 --verify "$sig" - 2>/dev/null) || true
    fi
    grep "^\\[GNUPG:\\] VALIDSIG $key" >/dev/null <<< "$status" || die "$sig: not signed by $key"
}
