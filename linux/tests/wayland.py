"""Exercise the shipped binary on a private Wayland seat, with real GTK file dialogs."""
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import time

import cairo
import gi

from fixtures import make

gi.require_version("Atspi", "2.0")
from gi.repository import Atspi, GLib

BINARY, WORK = map(Path, sys.argv[1:])
RUN = Path(os.environ["XDG_RUNTIME_DIR"])
DATA = Path(os.environ["XDG_DATA_HOME"]) / "io.github.gwx90.ReVenera"
FILES = Path.home() / "input"
REPORT = WORK.parent / "Review"
REPORT.mkdir(exist_ok=True)
LOG = REPORT / "reader.log"
screen = "HEADLESS-1"
process = None


def check(value, title):
    if not value:
        raise AssertionError(title)
    print("PASS", title, flush=True)


def wait(predicate, title, seconds=7):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if process and process.poll() is not None:
            raise RuntimeError("Unexpected exit\n" + LOG.read_text()[-1000:])
        try:
            result = predicate()
            if result:
                return result
        except (GLib.Error, FileNotFoundError):
            pass
        time.sleep(0.12)
    raise AssertionError("Timed out waiting for " + title)


def nodes(view):
    yield view
    for i in range(view.get_child_count()):
        child = view.get_child_at_index(i)
        if child is not None:
            yield from nodes(child)


def find(role, prefix="", state=None):
    for item in nodes(Atspi.get_desktop(0)):
        if (item.get_role_name() == role and item.get_name().startswith(prefix)
                and (not state or item.get_state_set().contains(state))):
            return item
    return None


def control(role, text, state=None):
    return wait(lambda: find(role, text, state), f"{role} {text}")


def press(text, role="button"):
    item = control(role, text)
    # AdwSwitchRow exposes both the labelled row and its operable switch.
    if role == "check box" and not item.get_n_actions():
        item = next(node for node in nodes(item) if node.get_role_name() == role and node.get_n_actions())
    if not item.do_action(0):
        raise AssertionError(f"Unable to activate {text}")
    time.sleep(0.4)


def keys(*events):
    # Allow the virtual keyboard to acquire focus before the first key.
    sp.run(["wtype", "-s", "120", *events, "-s", "180"], check=True, timeout=8)


def key(name):
    keys("-k", name)


def ctrl(name):
    keys("-M", "ctrl", "-k", name, "-m", "ctrl")


def command(*args):
    return json.loads(sp.check_output(["swaymsg", "-r", *args], timeout=5))


def resize(width, height, scale=1):
    command("output", screen, "mode", f"{width*scale}x{height*scale}", "scale", str(scale))
    time.sleep(0.5)
    output = command("-t", "get_outputs")[0]
    assert output["scale"] == scale and output["rect"]["width"] == width


def shot(name):
    time.sleep(0.6)
    dest = REPORT / (name + ".png")
    sp.run(["grim", "-o", screen, dest], check=True, timeout=5)
    return cairo.ImageSurface.create_from_png(str(dest))


def library():
    return json.loads((DATA / "Library.json").read_text())


def start(*, contrast=False):
    global process
    env = os.environ.copy()
    env["ADW_DEBUG_COLOR_SCHEME"] = "prefer-dark" if contrast else "prefer-light"
    env["ADW_DEBUG_HIGH_CONTRAST"] = "1" if contrast else "0"
    with LOG.open("ab") as target:
        process = sp.Popen([BINARY], env=env, stdout=target, stderr=target)
    # Allow GTK to register its accessibility bus objects before traversing them.
    time.sleep(0.45)
    control("frame", "ReVenera")
    time.sleep(0.25)


def stop():
    global process
    ctrl("q")
    assert process.wait(timeout=7) == 0
    process = None
    time.sleep(0.45)


def choose(path, *, retry=False):
    if retry:
        press("重新选择")
    else:
        ctrl("o")
    control("dialog", "导入漫画")
    if path is None:
        key("Escape")
    else:
        keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "120", str(path), "-s", "350", "-k", "Return")
    wait(lambda: not find("dialog", "导入漫画"), "file picker dismissed")


def fullscreen():
    def active(node):
        return (node.get("app_id") == "io.github.gwx90.ReVenera" and node.get("fullscreen_mode", 0)) or any(
            active(kid) for kid in node["nodes"] + node["floating_nodes"])
    return active(command("-t", "get_tree"))


def bars_match(surface, visible=True):
    # Full-width header and footer contrast with the dark gutters of the page.
    pixels = bytes(surface.get_data())
    def bright(y):
        i = y * surface.get_stride() + 100 * 4
        return min(pixels[i:i + 3]) > 175
    return bright(8) == visible and bright(surface.get_height() - 8) == visible


def second():
    control("label", "2 / 2")
    wait(lambda: library()["pages"]["远行.pdf"]["page"] == 1, "page persisted")
    screen_image = shot("Reader")
    # The second page has a large pale yellow moon and navy sky. The cover doesn't.
    pixels = bytes(screen_image.get_data())
    yellow = pixels.count(bytes.fromhex("93eaffff"))
    check(yellow > 1500, "lighthouse moon in the actual second-page pixels")
    return yellow


def review():
    make(FILES)
    first = FILES / "远行.pdf"
    original = first.read_bytes()
    resize(1140, 810)
    start()
    control("label", "从一本漫画开始")
    shot("Empty")
    choose(None)
    check(not list((DATA / "Books").iterdir()), "native picker cancel kept the library empty")
    damaged = FILES / "损坏.pdf"
    damaged.write_bytes(b"%PDF-broken")
    choose(damaged)
    control("button", "重新选择")
    check(not list((DATA / "Books").iterdir()), "rejected unreadable document with retry")
    denied = FILES / "权限.pdf"
    denied.write_bytes(original)
    denied.chmod(0)
    choose(denied, retry=True)
    control("label", "文件已移动或无权读取")
    check(not list((DATA / "Books").iterdir()), "denied file left no copy")
    choose(first, retry=True)
    control("label", "1 / 2")
    check(not find("list", "主导航"), "reader takes over the entire window")
    key("Right")
    fitted = second()
    key("F11")
    wait(lambda: fullscreen(), "fullscreen reader")
    time.sleep(3.1)
    hidden = shot("Immersive")
    check(bars_match(hidden, False), "idle reader hides toolbar pixels")
    key("Tab")
    shown = shot("Tools")
    check(bars_match(shown), "Tab reveals controls")
    control("button", "退出全屏")
    key("Escape")
    wait(lambda: not fullscreen(), "Esc exits fullscreen first")
    control("label", "2 / 2")
    key("equal")
    moon = bytes.fromhex("93eaffff")
    check(bytes(shot("Zoom").get_data()).count(moon) > 2 * fitted, "zoom enlarged the moon")
    key("0")
    second()
    ctrl("d")
    wait(lambda: "远行.pdf" in library()["favorites"], "favorite")
    key("Escape")
    control("button", "继续阅读 · 第 2 页")
    key("Escape")
    control("button", "继续阅读，远行")
    choose(first)
    control("label", "已有同名漫画")
    check(first.read_bytes() == original == (DATA / "Books" / first.name).read_bytes(), "duplicate kept both originals")
    stop()

    # Model an existing offline library, then remove access to the external file.
    for pdf in FILES.glob("*.pdf"):
        if pdf.stem not in ("损坏", "权限", "远行"):
            shutil.copyfile(pdf, DATA / "Books" / pdf.name)
    first.unlink()
    start()
    control("button", "继续阅读，远行，第 2 页")
    shot("Home")
    wide = control("button", "打开 夏末车站").get_extents(Atspi.CoordType.WINDOW)
    ctrl("3")
    control("button", "打开 远行")
    shot("Library")
    ctrl("1")
    stop()
    start(contrast=True)
    control("button", "继续阅读，远行，第 2 页")
    dark = shot("Contrast")
    bg = 750 * dark.get_stride() + 1090 * 4
    check(max(bytes(dark.get_data())[bg:bg + 3]) < 90, "Adwaita dark high-contrast preview")
    stop()
    start()
    copy = DATA / "Books" / first.name
    copy.chmod(0)
    press("继续阅读，远行")
    control("button", "重试")
    check(library()["pages"]["远行.pdf"]["page"] == 1, "failed read kept progress")
    copy.chmod(0o600)
    press("重试")
    second()
    key("Escape")
    control("button", "继续阅读，远行", Atspi.StateType.FOCUSED)
    ctrl("2")
    press("打开 远行")
    press("继续阅读 · 第 2 页")
    second()
    ctrl("1")
    press("阅读历史")
    press("打开 远行")
    press("继续阅读 · 第 2 页")
    second()
    ctrl("1")
    ctrl("f")
    keys("远")
    control("button", "打开 远行")
    check(not find("button", "打开 风眼"), "search filters unrelated titles")
    key("Return")
    control("button", "取消收藏")
    key("Escape")
    control("button", "打开 远行", Atspi.StateType.FOCUSED)
    check(not find("button", "打开 风眼"), "Esc restored filter and focus")
    shot("Search")
    keys("-M", "shift", "-k", "F10", "-m", "shift")
    control("menu", "")
    shot("Menu")
    key("Escape")
    control("button", "打开 远行", Atspi.StateType.FOCUSED)
    keys("-M", "shift", "-k", "F10", "-m", "shift")
    control("menu", "")
    keys("-k", "Down", "-k", "Return")
    second()
    key("Escape")
    control("button", "打开 远行", Atspi.StateType.FOCUSED)
    key("Escape")
    resize(320, 630)
    control("button", "自定义首页")
    shot("Compact")
    covers = [control("button", "打开 " + n).get_extents(Atspi.CoordType.WINDOW)
              for n in ("夏末车站", "昼夜航线", "花房日记")]
    check(covers[0].y == covers[1].y < covers[2].y and covers[1].x > covers[0].x
          and wide.width > covers[0].width, "two responsive book columns at 320 px")
    resize(400, 760, 2)
    snap = shot("Narrow")
    check(snap.get_width() == 800 and snap.get_height() == 1520, "2x Wayland output")
    cells = [control("button", n).get_extents(Atspi.CoordType.WINDOW)
             for n in ("本地漫画", "阅读历史", "追更", "图片收藏")]
    check(cells[0].y == cells[1].y < cells[2].y == cells[3].y, "two compact shortcut rows")
    key("F9")
    control("list item", "首页", Atspi.StateType.FOCUSED)
    shot("Sidebar")
    keys("-k", "Down", "-k", "Return")
    control("button", "打开 远行")
    wait(lambda: not find("list", "主导航"), "sidebar dismissal")
    check(not find("button", "打开 风眼"), "keyboard sidebar navigation")
    ctrl("1")
    resize(1140, 810)
    control("list item", "首页", Atspi.StateType.SELECTED)
    check(find("button", "自定义首页"), "active sidebar row matches Home after expanding")
    ctrl("comma")
    control("button", "下移快捷入口")
    shot("Settings")
    press("下移快捷入口")
    press("自动隐藏工具栏", "check box")
    press("取消")
    check(library()["auto_hide"], "cancel reader preference")
    check(library()["layout"]["order"][0] == "local.shortcuts", "cancel layout draft")
    ctrl("comma")
    press("下移快捷入口")
    press("快捷入口", "check box")
    press("最近阅读", "check box")
    press("自动隐藏工具栏", "check box")
    press("保存")
    control("label", "已隐藏所有首页模块")
    stop()
    long_book = "Book 01 · 去往夏末车站的最后一班夜车与开往次日清晨的海边列车"
    for n in range(20):
        title = long_book if n == 1 else f"Book {n:02}"
        shutil.copyfile(copy, DATA / "Books" / f"{title}.pdf")
    start()
    control("label", "已隐藏所有首页模块")
    check(library()["layout"]["order"][0] == "local.recent" and not find("button", "继续阅读，"),
          "order and all-hidden layout survived restart")
    check(not library()["auto_hide"], "pinned toolbar setting survived restart")
    ctrl("2")
    press("打开 远行")
    press("继续阅读 · 第 2 页")
    control("label", "2 / 2")
    time.sleep(3.1)
    check(bars_match(shot("Pinned")), "pinned controls stay visible")
    ctrl("1")
    # Exercise actual routes, including the ones without an online service.
    resize(400, 760)
    cell = control("button", "打开 " + long_book).get_extents(Atspi.CoordType.WINDOW)
    check(0 < cell.width <= 200 and cell.x + cell.width <= 400, "long title keeps full accessible name within grid")
    for index, (section, role, expected) in enumerate([
        ("收藏", "button", "打开 远行"),
        ("发现", "button", "打开 Book 00"),
        ("分类", "label", "按来源浏览"),
        ("本地漫画", "button", "打开 Book 00"),
        ("阅读历史", "button", "打开 远行"),
        ("追更", "label", "本地 PDF 没有连载更新"),
        ("图片收藏", "label", "暂未支持从阅读器收藏单页"),
        ("管理漫画源", "label", "当前支持本地 PDF"),
        ("设置", "button", "上移快捷入口"),
    ], start=1):
        key("F9")
        control("list item", "首页", Atspi.StateType.FOCUSED)
        keys(*(["-k", "Down"] * index))
        control("list item", section, Atspi.StateType.FOCUSED)
        key("Return")
        wait(lambda: not find("list", "主导航"), "sidebar dismissal")
        control(role, expected)
        check(not find("label", "已隐藏所有首页模块"), "sidebar opens " + section)
        key("Escape")
        control("label", "已隐藏所有首页模块")
    resize(1140, 810)
    press("查看全部")
    control("list item", "本地漫画", Atspi.StateType.SELECTED)
    control("button", "打开 Book 00")
    check(not find("button", "打开 风眼"), "bounded first batch")
    press("下一批漫画")
    press("打开 风眼")
    control("button", "开始阅读")
    keys("-M", "alt", "-k", "Left", "-m", "alt")
    control("button", "打开 风眼", Atspi.StateType.FOCUSED)
    check(not find("button", "打开 Book 00"), "Alt+Left restored book batch and focus")
    ctrl("4")
    control("label", "按来源浏览")
    ctrl("5")
    control("label", "本地 PDF 没有连载更新")
    ctrl("1")
    ctrl("comma")
    press("恢复默认")
    press("保存")
    control("button", "继续阅读，远行")
    check(library()["auto_hide"], "restore default reader preference")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "clean GTK exit and no layout warnings")


def cold_starts(count):
    # Reproduce startup with six simultaneous thumbnail requests, including
    # the book that appears twice (resume card and library).
    resize(1140, 810)
    make(DATA / "Books")
    start()
    press("打开 远行")
    press("开始阅读")
    control("label", "1 / 2")
    ctrl("1")
    control("button", "继续阅读，远行")
    stop()
    for n in range(1, count + 1):
        start()
        control("button", "继续阅读，远行")
        control("button", "打开 风眼")
        stop()
        if n % 10 == 0:
            print("Completed", n, "cold starts", flush=True)
    check(LOG.stat().st_size == 0, f"{count} cold starts with covers and resume card")


def main():
    LOG.write_text("")
    config = WORK / "sway.conf"
    config.write_text("default_border none\nxwayland disable\n")
    server = sp.Popen(["sway", "-c", config])
    keyboard = None
    try:
        os.environ["SWAYSOCK"] = str(wait(lambda: next(RUN.glob("sway-ipc*.sock"),None),"Sway socket"))
        os.environ["WAYLAND_DISPLAY"] = wait(lambda: next((p.name for p in RUN.glob("wayland-*") if p.is_socket()),None),
                                            "Wayland display")
        keyboard = sp.Popen(["wtype", "-s", "240000"])
        count = int(os.environ.get("REVENERA_COLD_STARTS", "0"))
        if count > 0:
            cold_starts(count)
        else:
            review()
    except Exception:
        if process and process.poll() is None:
            shot("Failure")
        print(LOG.read_text()[-1000:], file=sys.stderr)
        raise
    finally:
        for child in (process, keyboard, server):
            if child and child.poll() is None:
                child.terminate()
                child.wait(timeout=8)


if __name__ == "__main__":
    main()
