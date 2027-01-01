#!/usr/bin/env bash
# Install locally built test packages into a disposable dpkg database. Runtime
# dependencies come from the test system. No part of the host /usr is changed.
set -euo pipefail
if [[ $# -ne 2 ]]; then
    echo "Usage: $0 <previous.deb> <current.deb>" >&2
    exit 2
fi
old=$(realpath -e "$1")
new=$(realpath -e "$2")
for package in "$old" "$new"; do
    test "$(dpkg-deb -f "$package" Package)" = revenera
    test "$(dpkg-deb -f "$package" Architecture)" = "$(dpkg --print-architecture)"
done
dpkg --compare-versions "$(dpkg-deb -f "$old" Version)" lt "$(dpkg-deb -f "$new" Version)"
cd "$(dirname "$0")/.."
mkdir -p target
root=$(mktemp -d "$PWD/target/upgrade.XXXXXXXX")
trap 'rm -rf -- "$root"' EXIT
mkdir -p "$root/var/lib/dpkg/updates"
touch "$root/var/lib/dpkg/status"
unshare --user --map-root-user --mount dpkg --root="$root" --log="$root/dpkg.log" --force-depends --install "$old"
REVENERA_UPGRADE_OLD="$old" REVENERA_UPGRADE_NEW="$new" tests/wayland.sh "$root/usr/bin/revenera"
