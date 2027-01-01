"""Small deterministic comics for native UI tests. No personal books or saved state."""
from pathlib import Path
from struct import pack
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED
from zlib import compress, crc32


def page(rgb, count):
    def chunk(tag, payload):
        return pack(">I", len(payload)) + tag + payload + pack(">I", crc32(tag + payload))
    # Color and the number of light bands both identify the page.
    rows = [b"\0" + (bytes([248, 250, 244]) if 0 <= y-60 < 18*count and (y-60) % 18 < 9 else bytes(rgb)) * 144 for y in range(192)]
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", 144, 192, 8, 2, 0, 0, 0)) +
            chunk(b"IDAT", compress(b"".join(rows))) + chunk(b"IEND", b""))


def write(destination):
    with ZipFile(destination, "w") as archive:
        for path, color, stripes in [
            ("卷二/第10话/10.png", (71, 78, 172), 4),
            ("卷二/第10话/2.png", (24, 130, 107), 3),
            ("卷一/第2话/2.png", (210, 122, 6), 2),
            ("卷一/第2话/1.png", (137, 45, 72), 1),
            ("cover.png", (60, 60, 70), 0),
        ]:
            archive.writestr(ZipInfo(path), page(color, stripes), ZIP_DEFLATED)


if __name__ == "__main__":
    write(Path(__file__).with_name("chapters.cbz"))
