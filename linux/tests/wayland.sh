#!/usr/bin/env bash
# Run an isolated nested compositor. Never type into the user's own session.
set -euo pipefail
cd "$(dirname "$0")/.."
binary="$(realpath -e "$1")"
mkdir -p target
work="$(mktemp -d "$PWD/target/review.XXXXXXXX")"
trap 'rm -rf -- "$work"' EXIT
unset DISPLAY WAYLAND_DISPLAY WAYLAND_SOCKET SWAYSOCK I3SOCK AT_SPI_BUS_ADDRESS
export XDG_RUNTIME_DIR="$work/runtime" HOME="$work/home"
export XDG_DATA_HOME="$work/data" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
export GTK_A11Y=atspi GDK_BACKEND=wayland GSK_RENDERER=cairo GSETTINGS_BACKEND=memory
export GIO_USE_VFS=local WLR_BACKENDS=headless WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1
export LC_ALL=C.UTF-8
mkdir -m 700 "$XDG_RUNTIME_DIR" "$HOME" "$XDG_DATA_HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME"
dbus-run-session -- /usr/bin/python3 -B tests/wayland.py "$binary" "$work"
