#!/usr/bin/env bash
# Assemble user-test packages without writing to /usr or installing anything.
set -euo pipefail
cd "$(dirname "$0")"
umask 022
if [[ $(dpkg --print-architecture) != amd64 ]]; then
    echo "This test package targets Debian amd64." >&2
    exit 1
fi
app=io.github.gwx90.ReVenera
desktop-file-validate "$app.desktop"
target_dir="${CARGO_TARGET_DIR:-target}"
cargo build --locked --release --target-dir "$target_dir"
mkdir -p out target
stage=$(mktemp -d "$PWD/target/package.XXXXXXXX")
trap 'rm -r -- "$stage"' EXIT
chmod 755 "$stage"
install -Dm755 "$target_dir/release/revenera" "$stage/usr/bin/revenera"
install -Dm644 "$app.desktop" "$stage/usr/share/applications/$app.desktop"
install -Dm644 ../docs/images/logo.png "$stage/usr/share/icons/hicolor/256x256/apps/$app.png"
install -Dm644 ../LICENSE "$stage/usr/share/doc/revenera/copyright"
# Resolve relative repository links for readers outside the source tree.
repo=https://github.com/gwx90/ReVenera-Android
sed -E "s@src=\"\.\./@src=\"$repo/raw/main/@g; s@\]\(\.\./@]($repo/blob/main/@g; s@\]\((src|assets|examples|tests)/@]($repo/blob/main/linux/\1/@g" \
    README.md > "$stage/usr/share/doc/revenera/README.md"
archive=ReVenera-linux-x86_64.tar.gz
tar --owner=0 --group=0 -czf "out/$archive" -C "$stage/usr" bin share
# The installed Debian program can receive a GNOME notification action
# after exit. A portable archive has no fixed executable path.
install -Dm644 "$app.service" "$stage/usr/share/dbus-1/services/$app.service"
version=$(python3 -c 'import tomllib; print(tomllib.load(open("Cargo.toml","rb"))["package"]["version"])')
package="revenera_${version}~preview3_amd64.deb"
mkdir "$stage/DEBIAN"
cat >"$stage/DEBIAN/control" <<CONTROL
Package: revenera
Version: $version~preview3
Section: graphics
Priority: optional
Architecture: amd64
Maintainer: ReVenera contributors <gwx90@users.noreply.github.com>
Homepage: https://github.com/gwx90/ReVenera-Android
Depends: libadwaita-1-0 (>= 1.5), libgtk-4-1 (>= 4.12), libpoppler-glib8t64, libglib2.0-0t64, libcairo2, libcairo-gobject2, libgdk-pixbuf-2.0-0, libpango-1.0-0, libgcc-s1, libc6 (>= 2.34)
Recommends: fonts-noto-cjk, librsvg2-common, libsecret-tools
Suggests: python3-gi, gir1.2-adw-1, gir1.2-webkit-6.0
Description: ReVenera local comic reader (Linux preview)
 Import local comics and save favorites, reading positions and home layouts.
CONTROL
dpkg-deb --build --root-owner-group "$stage" "out/$package"
cd out
sha256sum "$archive" "$package" >SHA256SUMS.txt
sha256sum --check SHA256SUMS.txt
