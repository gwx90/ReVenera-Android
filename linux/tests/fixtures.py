"""Original, offline vector PDFs. Distinct page colors make false resumes visible."""
import math
from pathlib import Path
import cairo

TITLES = ("远行", "风眼", "雾港旧事", "昼夜航线", "花房日记", "夏末车站")
PALETTES = [
    ("6946ac", "ff957e", "ffe294", "ae526d", "613374", "271e48"),
    ("094175", "40b7b5", "fbffd2", "258696", "1b646d", "0d344f"),
    ("465590", "e09696", "feedd6", "965270", "4b4668", "253658"),
    ("121955", "7464cd", "fff1c3", "5245a1", "313673", "171948"),
    ("185554", "e4bd76", "fff39c", "547c4f", "235053", "0b353e"),
    ("c74143", "ff9b50", "ffeeae", "bd514d", "85324d", "481e43"),
]


def paint(ctx, index, second):
    def rgb(hex_color):
        return tuple(c / 255 for c in bytes.fromhex(hex_color))

    def path(color, *points):
        ctx.set_source_rgb(*rgb(color))
        for point in points:
            ctx.line_to(*point)
        ctx.close_path()
        ctx.fill()

    def rect(color, x, y, width, height):
        ctx.set_source_rgb(*rgb(color))
        ctx.rectangle(x, y, width, height)
        ctx.fill()

    top, sky, light, far, middle, ground = PALETTES[index]
    if second:
        top, sky, light, far, middle, ground = ("101843", "436dbc", "ffea93", "274694", "19295e", "101636")
    grad = cairo.LinearGradient(0, 0, 0, 390)
    grad.add_color_stop_rgb(0, *rgb(top))
    grad.add_color_stop_rgb(1, *rgb(sky))
    ctx.set_source(grad)
    ctx.paint()
    if second or index == 3:
        for n in range(58):
            rect("ffffff", n*131 % 356, n*n*21 % 218, 1+n % 2, 1+n % 2)
    x = 112 if second else [230, 152, 260, 88, 178, 91][index]
    ctx.set_source_rgb(*rgb(light))
    ctx.arc(x, 152, 62, 0, 2 * math.pi)
    ctx.fill()
    for i, color in enumerate([far, middle, ground]):
        y = 218 + 48*i
        path(color, (0, y), (90+i*23, y+24), (198, y-39), (248, y+2),
             (360, y-74+i*27), (360, 480), (0, 480))
    if second or index == 2:
        path(light, (206, 338), (226, 203), (244, 203), (264, 338))
        rect("d24a53", 221, 241, 28, 22)
        rect("d24a53", 215, 286, 40, 22)
        rect(ground, 211, 193, 48, 14)
        rect("ffffe5", 221, 170, 28, 23)
        path(ground, (212, 171), (234, 146), (258, 171))
        path(ground, (90, 440), (235, 316), (360, 336), (360, 480), (90, 480))
    elif index in (0, 5):
        rect(ground, 0, 316, 360, 10)
        rect(light, 0, 311, 360, 5)
        for x in range(28, 350, 95):
            rect(ground, x, 320, 6, 140)
        for x in range(39, 300, 70):
            rect("e74738", x, 280, 68, 31)
            rect(light, x, 294, 68, 5)
            for dx in range(5, 61, 15):
                rect(ground, x + dx, 284, 12, 9)
    elif index == 1:
        rect(middle, 0, 288, 360, 192)
        path(light, (148, 306), (206, 189), (206, 306))
        path("ffa453", (212, 239), (241, 306), (212, 306))
        path(ground, (132, 313), (254, 313), (232, 335), (158, 335))
        path(ground, (0, 390), (360, 345), (360, 480), (0, 480))
    else:
        for x in range(0, 380, 31):
            y = 367 - (7*x % 95)
            rect(ground, x, y, 29, 190)
            for yy in range(y+6, 460, 16):
                rect(light, x+5, yy, 6, 5)
                rect(sky, x+16, yy, 6, 5)
    ctx.set_source_rgb(1, 1, 1)
    ctx.select_font_face("Sans", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
    ctx.set_font_size(16)
    ctx.move_to(24, 448)
    ctx.show_text("02 / 02" if second else "01 / 02")
    ctx.show_page()


def make(directory: Path):
    directory.mkdir(parents=True, exist_ok=True)
    for index, title in enumerate(TITLES):
        doc = cairo.PDFSurface(str(directory / (title + ".pdf")), 360, 480)
        ctx = cairo.Context(doc)
        paint(ctx, index, False)
        paint(ctx, index, True)
        doc.finish()
