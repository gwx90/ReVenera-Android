#!/usr/bin/env bash
# The user namespace maps the caller to root inside this private dpkg database.
# GTK and its runtime dependencies are provided by the test system.
set -euo pipefail
package=$(realpath -e "$1")
test "$(dpkg-deb -f "$package" Package)" = revenera
test "$(dpkg-deb -f "$package" Architecture)" = "$(dpkg --print-architecture)"
cd "$(dirname "$0")/.."
mkdir -p target
root=$(mktemp -d "$PWD/target/installed.XXXXXXXX")
trap 'rm -rf -- "$root"' EXIT
mkdir -p "$root/var/lib/dpkg/updates"
touch "$root/var/lib/dpkg/status"
unshare --user --map-root-user --mount dpkg --root="$root" --log="$root/dpkg.log" --force-depends --install "$package"
REVENERA_INSTALLED=1 tests/wayland.sh "$root/usr/bin/revenera"
