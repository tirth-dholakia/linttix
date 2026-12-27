#!/bin/bash
# Linttix: turn a bare Debian rootfs into a minimal XFCE desktop.
#
# Runs inside the rootfs, under PRoot. Linttix copies it to /tmp and calls
#
#     bash /tmp/bootstrap-xfce.sh x11|vnc
#
#   x11  the desktop is drawn by Linttix's embedded X server (DISPLAY=:0)
#   vnc  TigerVNC serves the desktop on 127.0.0.1:5901 (DISPLAY=:1)
#
# It is safe to run again: packages already installed are skipped, and an
# interrupted install is finished first.
#
# "@@linttix <stage>" lines and apt's status lines drive the app's progress bar.

set -euo pipefail

MODE="${1:-x11}"
case "$MODE" in
    x11|vnc) ;;
    *) echo "usage: $0 x11|vnc" >&2; exit 2 ;;
esac

BACKEND_STAMP=/etc/linttix-backend
START_DESKTOP=/usr/local/bin/start-desktop
XFWM4_CONF=/root/.config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml
XDG_RUNTIME_DIR=/tmp/runtime-dir

log() { printf '\n\033[1;32m[linttix]\033[0m %s\n' "$*"; }
stage() { printf '@@linttix %s\n' "$1"; }

[ -f /etc/debian_version ] || { echo "linttix: this is not a Debian rootfs" >&2; exit 1; }

export DEBIAN_FRONTEND=noninteractive

# No init system runs under PRoot, so package scripts must not try to start services.
if [ ! -e /usr/sbin/policy-rc.d ]; then
    printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d
    chmod +x /usr/sbin/policy-rc.d
fi

APT=(apt-get -o Acquire::Retries=3)

stage lists
# A setup which was stopped halfway leaves packages unconfigured, and apt refuses to go on.
dpkg --configure -a

log "Updating package lists"
"${APT[@]}" update

PACKAGES=(
    xfce4
    xfce4-terminal
    dbus-x11
    x11-xserver-utils
    fonts-dejavu-core
    adwaita-icon-theme
    sudo
    ca-certificates
    curl
)
[ "$MODE" = vnc ] && PACKAGES+=(tigervnc-standalone-server)

stage packages
log "Installing XFCE (${PACKAGES[*]})"
"${APT[@]}" -o APT::Status-Fd=1 install -y --no-install-recommends "${PACKAGES[@]}"

stage finish
log "Removing screen lockers and the screensaver"
apt-get purge -y xfce4-screensaver light-locker || true

log "Disabling xfwm4 compositing"
mkdir -p "$(dirname "$XFWM4_CONF")"
if [ -f "$XFWM4_CONF" ] && grep -q 'name="use_compositing"' "$XFWM4_CONF"; then
    sed -i -E 's|(<property name="use_compositing" type="bool" value=")[^"]*(")|\1false\2|' "$XFWM4_CONF"
else
    cat > "$XFWM4_CONF" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>

<channel name="xfwm4" version="1.0">
  <property name="general" type="empty">
    <property name="use_compositing" type="bool" value="false"/>
  </property>
</channel>
XML
fi

if [ "$MODE" = x11 ]; then
    LAUNCH='exec dbus-launch --exit-with-session startxfce4'
else
    LAUNCH='exec vncserver :1 -localhost yes -SecurityTypes None -fg'
    # TigerVNC runs this instead of a session manager when the VNC display comes up.
    mkdir -p /root/.vnc
    cat > /root/.vnc/xstartup <<'SH'
#!/bin/sh
export XDG_RUNTIME_DIR=/tmp/runtime-dir
mkdir -p "$XDG_RUNTIME_DIR" && chmod 700 "$XDG_RUNTIME_DIR"
exec dbus-launch --exit-with-session startxfce4
SH
    chmod +x /root/.vnc/xstartup
fi

log "Writing $START_DESKTOP ($MODE mode)"
cat > "$START_DESKTOP" <<SH
#!/bin/sh
# Starts the Linttix desktop session inside this rootfs.
export XDG_RUNTIME_DIR=$XDG_RUNTIME_DIR
mkdir -p "\$XDG_RUNTIME_DIR" && chmod 700 "\$XDG_RUNTIME_DIR"
$LAUNCH
SH
chmod +x "$START_DESKTOP"

# Written last: its presence with this value is what tells Linttix the setup succeeded.
echo "$MODE" > "$BACKEND_STAMP"

log "Done. Start the desktop with $START_DESKTOP"
