#!/usr/bin/env bash
# Both KWin instances, all input and all data are confined to temporary sessions.
set -euo pipefail
cd "$(dirname "$0")/.."
binary="$(realpath -e "$1")"
mkdir -p target
case "${2:-both}" in
    wayland|x11) backends=("$2") ;;
    both) backends=(wayland x11) ;;
    *) echo "Usage: $0 <binary> [wayland|x11]" >&2; exit 2 ;;
esac
for backend in "${backends[@]}"; do
    (
        work="$(mktemp -d "$PWD/target/kwin.XXXXXXXX")"
        trap 'rm -rf -- "$work"' EXIT
        unset DISPLAY WAYLAND_DISPLAY WAYLAND_SOCKET SESSION_MANAGER AT_SPI_BUS_ADDRESS DBUS_SESSION_BUS_ADDRESS
        export XDG_RUNTIME_DIR="$work/run" HOME="$work/home"
        export XDG_DATA_HOME="$work/data" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
        mkdir -m 700 "$XDG_RUNTIME_DIR" "$HOME" "$XDG_DATA_HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME"
        export GDK_BACKEND="$backend" XDG_SESSION_TYPE="$backend" XDG_CURRENT_DESKTOP=KDE KDE_SESSION_VERSION=6
        export GTK_A11Y=atspi GSK_RENDERER=cairo GSETTINGS_BACKEND=memory LC_ALL=C.UTF-8
        export GIO_USE_VFS=local LIBGL_ALWAYS_SOFTWARE=1 QT_QUICK_BACKEND=software
        xvfb-run -a -s '-screen 0 1280x900x24 -nolisten tcp' dbus-run-session -- \
            /usr/bin/python3 -B tests/kwin.py "$binary" "$work"
    )
done
