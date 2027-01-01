#!/usr/bin/env bash
# Debian 13 with Orca 48, at-spi2-core, Xvfb, xauth, Openbox and xdotool.
# Read Orca's generated text with speech synthesis, sounds and braille disabled.
set -euo pipefail
binary="$(realpath -e "$1")"
work="$(mktemp -d)"
trap 'rm -r -- "$work"' EXIT
unset DISPLAY WAYLAND_DISPLAY WAYLAND_SOCKET SESSION_MANAGER SWAYSOCK I3SOCK XAUTHORITY
unset AT_SPI_BUS_ADDRESS DBUS_SESSION_BUS_ADDRESS DBUS_STARTER_ADDRESS NO_AT_BRIDGE
export XDG_RUNTIME_DIR="$work/run" HOME="$work/home" XDG_STATE_HOME="$work/state"
export XDG_DATA_HOME="$work/data" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
mkdir -m 700 "$XDG_RUNTIME_DIR" "$HOME" "$XDG_DATA_HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$XDG_STATE_HOME"
export GDK_BACKEND=x11 XDG_SESSION_TYPE=x11 GTK_A11Y=atspi GSK_RENDERER=cairo
export GSETTINGS_BACKEND=memory GIO_USE_VFS=local LC_ALL=C.UTF-8
export PULSE_SERVER="unix:$work/no-audio" SPEECHD_ADDRESS="unix_socket:$work/no-speech"

# Only this virtual display and session bus receive keyboard and accessibility events.
# Use a private PID namespace so Orca cannot interact with another running instance.
xvfb-run -a -s '-screen 0 1280x900x24 -nolisten tcp' \
    unshare --user --map-current-user --pid --fork --kill-child --mount-proc --net \
    dbus-run-session -- /usr/bin/python3 -B "$(dirname "$0")/orca_review.py" "$binary" "$work"
