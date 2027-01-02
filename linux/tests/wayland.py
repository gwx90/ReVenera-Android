"""Exercise the shipped binary on a private Wayland seat, with real GTK file dialogs."""
import hashlib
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
WEB_LOGIN = BINARY.name == "web_login.py"
RUN = Path(os.environ["XDG_RUNTIME_DIR"])
DATA = Path(os.environ["XDG_DATA_HOME"]) / "io.github.gwx90.ReVenera"
FILES = Path.home() / "input"
REPORT = (WORK if WEB_LOGIN else WORK.parent) / "Review"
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


def start(*, contrast=False, disconnected=False):
    global process
    env = os.environ.copy()
    env["ADW_DEBUG_COLOR_SCHEME"] = "prefer-dark" if contrast else "prefer-light"
    env["ADW_DEBUG_HIGH_CONTRAST"] = "1" if contrast else "0"
    with LOG.open("ab") as target:
        command = ["unshare", "--user", "--map-current-user", "--net", BINARY] if disconnected else [BINARY]
        process = sp.Popen(command, env=env, stdout=target, stderr=target)
    # Allow GTK to register its accessibility bus objects before traversing them.
    time.sleep(0.45)
    control("frame", "ReVenera")
    if disconnected:
        interfaces = (Path("/proc") / str(process.pid) / "net/dev").read_text().splitlines()[2:]
        assert [line.split(":")[0].strip() for line in interfaces] == ["lo"]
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
        ("追更", "label", "暂无新章节"),
        ("图片收藏", "label", "还没有收藏图片"),
        ("下载", "label", "还没有下载"),
        ("管理漫画源", "label", "还没有漫画源"),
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
    control("label", "暂无新章节")
    ctrl("1")
    ctrl("comma")
    press("恢复默认")
    press("保存")
    control("button", "继续阅读，远行")
    check(library()["auto_hide"], "restore default reader preference")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "clean GTK exit and no layout warnings")


def respond(title):
    # AT-SPI can enumerate the obscured details screen, including 取消收藏.
    def response():
        return next((item for item in nodes(Atspi.get_desktop(0))
                     if item.get_role_name() == "button" and item.get_name() == title), None)
    button = wait(response, "alert response " + title)
    assert button.do_action(0)
    wait(lambda: not response(), "alert dismissed")
    time.sleep(0.35)


def multi_history():
    # GtkCheckButton exposes its checked state through AT-SPI and toggles with Space.
    def mark(title):
        for _ in range(10):
            if find("check box", "选择 " + title + "，", Atspi.StateType.FOCUSED):
                key("space")
                return
            key("Tab")
        raise AssertionError("Could not focus " + title)

    before = library()
    press("选择记录")
    check(not find("button", "清除所选记录", Atspi.StateType.SENSITIVE), "no history preselected")
    mark("校验")
    respond("取消")
    check(library()["history"] == before["history"], "cancelled multiple selection keeps history")
    press("选择记录")
    mark("校验")
    mark("目录")
    shot("HistorySelection")
    respond("清除所选记录")
    saved = library()
    check(saved["history"] == ["分卷.cbz"] and saved["pages"] == {"分卷.cbz": before["pages"]["分卷.cbz"]}
          and saved["opens"] == {"分卷.cbz": before["opens"]["分卷.cbz"]}, "only selected history is removed")
    check(set(saved["favorites"]) == set(before["favorites"]) and
          all((DATA / "Books" / name).is_file() for name in before["history"]), "selection retains favorites and files")


def local_review():
    """Drive the real reader on a fixture shared with the other native clients."""
    from zipfile import ZipFile

    resize(1024, 800)
    FILES.mkdir(exist_ok=True)
    fixture = Path(__file__).resolve().parents[2] / "protocol/reading/chapters.cbz"
    external = FILES / "分卷.cbz"
    shutil.copyfile(fixture, external)
    with ZipFile(external, "a") as archive:
        archive.writestr("metadata.json", json.dumps({"title": "分卷图集"}))
    original_bytes = external.read_bytes()
    copy = DATA / "Books" / external.name
    key3 = "卷二/第10话/2.png"

    def page_three(name, indicator="3 / 4"):
        control("label", indicator)
        pos = library()["pages"][external.name]
        check((pos["group"], pos["chapter"], pos["key"]) == ("卷二", "第10话", key3),
              f"{name} restored group, chapter and member")
        picture = shot(name)
        pixels = bytes(picture.get_data())
        check(pixels.count(bytes.fromhex("6b8218ff")) > 30_000, name + " shows the green third page")

    start()
    # The folder chooser selects the first subfolder after navigating to
    # this dedicated parent. Include a group and a chapter in the book.
    folder = FILES / "单本" / "目录"
    chapter = folder / "组" / "第一话"
    chapter.mkdir(parents=True)
    with ZipFile(fixture) as source:
        for i in (1, 2):
            (chapter / f"{i}.png").write_bytes(source.read(f"卷一/第2话/{i}.png"))
    press("导入图片文件夹")
    respond("选择文件夹")
    control("dialog", "导入图片文件夹")
    keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "170", str(folder.parent), "-s", "550", "-k", "Return")
    time.sleep(0.75)
    if find("dialog", "导入图片文件夹"):
        respond("导入")
    control("label", "1 / 2")
    check(library()["pages"]["目录.cbz"]["key"] == "组/第一话/1.png"
          and (chapter / "1.png").exists(), "folder copied as one book with original images and chapters")
    ctrl("1")
    damaged = FILES / "不可读.zip"
    damaged.write_bytes(b"bad archive")
    choose(damaged)
    control("label", "无法打开漫画")
    check(not (DATA / "Books" / damaged.name).exists(), "reject damaged zip without partial copy")
    choose(external, retry=True)
    control("label", "1 / 4")
    check(library()["titles"][external.name] == "分卷图集", "use archive title without changing file name")
    key("bracketright")
    page_three("Chapter")
    ctrl("d")
    resize(390, 730, 2)
    key("equal")
    page_three("ChapterZoom")
    key("0")
    ctrl("1")
    stop()
    resize(1024, 800)
    start()
    press("继续阅读，分卷")
    page_three("ChapterResume")
    ctrl("2")
    press("打开 分卷")
    press("继续阅读 · 第 3 页")
    page_three("ChapterFavorite")
    ctrl("1")
    press("阅读历史")
    press("打开 分卷")
    press("继续阅读 · 第 3 页")
    page_three("ChapterHistory")
    ctrl("1")
    stop()
    # Insert an earlier chapter and make page 3 become page 4.
    with ZipFile(copy, "a") as archive:
        archive.writestr("卷一/第1话/1.png", archive.read("卷一/第2话/1.png"))
    start()
    press("继续阅读，分卷")
    page_three("ChapterReorder", "4 / 5")
    copy.chmod(0)
    key("Right")
    control("button", "重试")
    check(library()["pages"][external.name]["key"] == key3, "permission loss keeps the saved key")
    copy.chmod(0o600)
    press("重试")
    control("label", "5 / 5")
    check(library()["pages"][external.name]["key"].endswith("/10.png"), "retry opens requested page")
    key("Left")
    control("label", "4 / 5")
    ctrl("1")
    stop()
    with ZipFile(external) as original, ZipFile(copy, "w") as archive:
        for item in original.infolist():
            if item.filename != key3:
                archive.writestr(item, original.read(item))
    start()
    press("继续阅读，分卷")
    control("label", "原阅读页已缺失")
    check(library()["pages"][external.name]["key"] == key3, "missing member warns and preserves original key")
    ctrl("1")
    stop()
    shutil.copyfile(external, copy)
    # Three additional, unread books put the daily picker beyond one 3-book batch.
    for number in range(3):
        shutil.copyfile(external, copy.with_name(f"Extra {number}.cbz"))
    start()
    press("继续阅读，分卷")
    page_three("ChapterRepair")
    reader_controls()
    ctrl("1")
    module_controls()
    press("打开 分卷")
    press("编辑书名")
    control("alert", "编辑书名")
    ctrl("a")
    keys("分卷新名")
    respond("保存书名")
    check(library()["titles"][external.name] == "分卷新名" and library()["pages"][external.name]["key"] == key3,
          "editing a title preserves identity and saved position")
    press("清除阅读记录")
    respond("取消")
    check(copy.exists() and library()["pages"][external.name]["key"], "cancel record removal")
    press("清除阅读记录")
    respond("清除记录")
    control("button", "开始阅读")
    check(copy.exists() and external.name in library()["favorites"] and external.name not in library()["pages"],
          "forget progress keeps favorite and files")
    press("开始阅读")
    control("label", "1 / 4")
    ctrl("1")
    additional = FILES / "校验.zip"
    shutil.copyfile(fixture, additional)
    choose(additional)
    control("label", "1 / 4")
    ctrl("1")
    press("阅读历史")
    multi_history()
    press("清空阅读历史")
    respond("清空历史")
    check(not library()["history"] and not library()["pages"] and copy.exists(), "clear history keeps copies")
    ctrl("1")
    press("打开 分卷")
    press("删除书库副本")
    key("Escape")
    wait(lambda: not find("alert", "删除书库副本"), "dismiss deletion alert")
    check(copy.exists(), "Escape cancels deletion")
    press("删除书库副本")
    respond("删除副本")
    check(not copy.exists() and external.name not in library()["favorites"]
          and external.read_bytes() == original_bytes, "delete the copy and keep external original")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "clean GTK exit after editing modules, reading and deleting")


def tabs(count):
    keys(*(["-k", "Tab"] * count))


def select_row(title, index):
    control("combo box", title, Atspi.StateType.FOCUSED)
    key("space")
    time.sleep(0.25)
    keys("-k", "Home", *(["-k", "Down"] * index), "-k", "Return")
    time.sleep(0.3)


def choose_chapter(index):
    key("g")
    control("alert", "章节与阅读方式")
    tabs(1)
    select_row("章节", index)
    respond("应用")
    control("button", "章节与阅读方式", Atspi.StateType.SENSITIVE)


def reader_controls():
    def mode(index, name):
        key("g")
        control("alert", "章节与阅读方式")
        tabs(3)
        select_row("阅读方式", index)
        respond("应用")
        wait(lambda: library()["mode"] == name, "mode applied " + name)
        control("button", "章节与阅读方式", Atspi.StateType.SENSITIVE)

    opens = library()["opens"]["分卷.cbz"]
    mode(1, "RightToLeft")
    key("Left")
    control("label", "4 / 4")
    key("Right")
    control("label", "3 / 4")
    check(True, "RTL arrows follow page order")
    mode(4, "SpreadRightToLeft")
    control("label", "3–4 / 4")
    spread = shot("Spread")
    pixels = bytes(spread.get_data())
    row = spread.get_stride() * 220
    check(pixels[row + 4 * 256:row + 4 * 257] == bytes.fromhex("ac4e47ff") and
          pixels[row + 4 * 768:row + 4 * 769] == bytes.fromhex("6b8218ff"), "RTL spread puts next image on left")
    mode(2, "Vertical")
    control("label", "3 / 4")
    keys("-k", "Down", "-s", "350", "-k", "Down")
    control("label", "4 / 4")
    check(bytes(shot("Continuous").get_data()).count(bytes.fromhex("ac4e47ff")) > 50_000,
          "continuous scroll advances to the final image")
    mode(0, "Paged")
    key("Left")
    control("label", "3 / 4")
    check(library()["opens"]["分卷.cbz"] == opens, "page turns and mode switches are not new opens")


def module_controls():
    press("自定义首页")
    for i in (1, 2):
        press("添加阅读榜")
        tabs(4)
        select_row("来源", i)
        if i == 1:
            key("Tab")
            select_row("视图", 1)
        press(f"授权本地阅读榜 {i}", "check box")
    press("添加每日推荐")
    tabs(6)
    select_row("显示数量", 1)
    press("授权每日推荐", "check box")
    press("保存")
    first = "local.ranking.1"
    second = "local.ranking.2"
    config = library()["layout"]["modules"]
    check((config[first]["source"], config[first]["view"]) == ("Favorites", "Grid")
          and (config[second]["source"], config[second]["view"]) == ("History", "List"),
          "independent ranking sources and views")
    control("button", "本地阅读榜 1，")
    control("button", "本地阅读榜 2，")
    control("button", "每日推荐，")
    check(config["local.daily"]["limit"] == 3, "native count selector persists the daily batch size")
    def picks():
        return {node.get_name() for node in nodes(Atspi.get_desktop(0))
                if node.get_role_name() == "button" and node.get_name().startswith("每日推荐，")}
    before = picks()
    press("每日推荐下一项")
    press("换一批推荐")
    check(picks() != before, "next daily batch displays a different subset")
    shot("Modules")
    press("自定义首页")
    press("上移本地阅读榜 1")
    press("授权本地阅读榜 1", "check box")
    press("保存")
    control("label", "本地阅读榜 1 未授权")
    control("button", "本地阅读榜 2，")
    check(not library()["layout"]["modules"][first]["authorized"] and
          library()["layout"]["modules"][second]["authorized"], "revocation only affects one ranking")
    check(not find("button", "本地阅读榜 1，"), "revoked ranking has no active cards")
    press("本地阅读榜 2，")
    control("button", "编辑书名")
    key("Escape")
    check(control("button", "本地阅读榜 2，", Atspi.StateType.FOCUSED),
          "other instance still opens details and restores the selected card")
    press("自定义首页")
    press("移除本地阅读榜 1")
    press("恢复默认")
    press("保存")
    check(not library()["layout"]["modules"], "reset removes instances and grants")


def select_all_files(folder):
    ctrl("o")
    control("dialog", "导入漫画")
    keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "170", str(folder), "-s", "500", "-k", "Return")
    # Let the chooser leave the location entry and enumerate its file rows
    # before Select All, even on a busy headless system.
    names = {file.name for file in folder.iterdir()}

    def chosen(state):
        return {item.get_name() for item in nodes(Atspi.get_desktop(0))
                if item.get_role_name() == "table cell" and item.get_name() in names
                and (state is None or item.get_parent().get_state_set().contains(state))}

    wait(lambda: chosen(None) == names, "folder listing available")

    # GTK does not always focus a row after asynchronous folder completion.
    def focus_list():
        if chosen(Atspi.StateType.FOCUSED):
            return True
        key("Tab")

    wait(focus_list, "file list keyboard focus", seconds=20)
    ctrl("a")
    wait(lambda: chosen(Atspi.StateType.SELECTED) == names, "all file rows selected")


def import_while_navigating(fixture):
    # Pause the app's read at open(2) using a Linux file lease. No oversized
    # fixtures, machine-dependent delays, or hooks in the release binary.
    import fcntl
    import signal

    folder = WORK / "pending"
    folder.mkdir()
    source = folder / "后台.cbz"
    shutil.copyfile(fixture, source)
    (folder / "坏包.zip").write_bytes(b"invalid")
    select_all_files(folder)
    requests = []
    previous = signal.signal(signal.SIGIO, lambda *_: requests.append(True))
    try:
        with source.open("r+b") as locked:
            try:
                fcntl.fcntl(locked, fcntl.F_SETLEASE, fcntl.F_WRLCK)
            except OSError as error:
                key("Escape")
                print("SKIP page switch test, file leases unavailable:", error, flush=True)
                return
            respond("导入")
            wait(lambda: requests, "import worker started")
            wait(lambda: not find("dialog", "导入漫画"), "file picker dismissed")
            ctrl("4")
            control("label", "按来源浏览")
    finally:
        signal.signal(signal.SIGIO, previous)
    control("button", "查看详情")
    check(find("label", "按来源浏览") and not find("alert", "已导入"),
          "switching pages during import stays on Categories")
    press("查看详情")
    control("alert", "已导入 1 本，失败 1 项")
    control("label", "坏包.zip")
    respond("完成")
    check(find("label", "按来源浏览"), "deferred import report keeps the new page")
    ctrl("1")
    control("button", "打开 后台")


def batch_review():
    """Select valid, duplicate and broken files together in GtkFileDialog."""
    from zipfile import ZipFile

    resize(1024, 800)
    fixture = Path(__file__).resolve().parents[2] / "protocol/reading/chapters.cbz"
    folder = WORK / "batch"
    folder.mkdir()
    originals = WORK / "originals"
    make(originals)
    shutil.copyfile(fixture, originals / "已有.cbz")
    shutil.copyfile(originals / "远行.pdf", folder / "新书.pdf")
    shutil.copyfile(fixture, folder / "新书.cbz")
    with ZipFile(folder / "新书.cbz", "a") as archive:
        archive.writestr("metadata.json", json.dumps({"title": "批量图集"}))
    (folder / "已有.cbz").write_bytes(b"conflicting content")
    (folder / "损坏.zip").write_bytes(b"broken archive")
    sources = {path.name: path.read_bytes() for path in folder.iterdir()}

    start()
    choose(originals / "已有.cbz")
    control("label", "1 / 4")
    key("Right")
    control("label", "2 / 4")
    ctrl("d")
    ctrl("1")
    control("button", "继续阅读，已有")
    before = library()
    select_all_files(folder)
    respond("导入")
    control("alert", "已导入 2 本，失败 2 项")
    control("label", "已有.cbz")
    control("label", "损坏.zip")
    shot("BatchImport")
    respond("完成")
    check(find("button", "打开 新书") and find("button", "打开 批量图集"),
          "mixed selection adds a PDF and CBZ without starting a reader")
    after = library()
    check(all(before[key] == after[key] for key in ("history", "pages", "opens", "favorites")),
          "batch leaves history, progress, counts and favorites unchanged")
    books = DATA / "Books"
    check((books / "已有.cbz").read_bytes() == fixture.read_bytes()
          and not (books / "损坏.zip").exists() and len(list(books.iterdir())) == 3
          and all((folder / name).read_bytes() == content for name, content in sources.items()),
          "batch preserves original files and duplicate, discards broken copy")
    import_while_navigating(fixture)

    valid = WORK / "valid"
    valid.mkdir()
    archives = Path(__file__).resolve().parents[2] / "core/storage/src/test/resources"
    shutil.copyfile(archives / "solid-pages.7z", valid / "分卷.7z")
    shutil.copyfile(archives / "solid-pages.7z", valid / "相册.cb7")
    shutil.copyfile(fixture, valid / "分页.zip")
    select_all_files(valid)
    respond("导入")
    control("label", "已导入 3 本漫画")
    check(all((books / path.name).read_bytes() == path.read_bytes() for path in valid.iterdir())
          and library()["history"] == before["history"] and not find("alert", "已导入"),
          "successful 7Z, CB7 and ZIP selection reports the total and keeps history")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "clean GTK exit after batch import")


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


def source_focus(title, role="list item"):
    item = control(role, title)
    for _ in range(60):
        item.clear_cache()
        if item.get_state_set().contains(Atspi.StateType.FOCUSED):
            return
        key("Tab")
    raise AssertionError("Unable to focus " + title)


def source_press(title):
    source_focus(title)
    key("Return")


def source_file(path, title="从文件导入"):
    source_press(title)
    control("dialog", "导入漫画源")
    keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "120", str(path), "-s", "350")
    # GTK may consume Return for path completion before it accepts the
    # selection. Activate the actual submit button in this dialog only.
    def submit():
        dialog = find("dialog", "导入漫画源")
        if dialog is not None:
            return next((node for node in nodes(dialog)
                         if node.get_role_name() == "button" and node.get_name() == "检查"
                         and node.get_state_set().contains(Atspi.StateType.SENSITIVE)), None)

    if not wait(submit, "source file selection").do_action(0):
        raise AssertionError("Unable to accept source selection")
    wait(lambda: not find("dialog", "导入漫画源"), "source picker dismissal")


def source_login(password, username="fixture"):
    source_press("账号登录")
    control("alert", "账号登录")
    keys(username, "-k", "Tab", password)
    respond("登录")


def source_review():
    fixtures = Path(__file__).resolve().parents[2] / "protocol/source/v1"
    resize(1060, 850)
    start()
    ctrl("3")
    control("label", "还没有漫画源")
    press("管理漫画源")
    control("label", "还没有漫画源")
    shot("Sources")
    source_press("Venera 原版")
    control("dialog", "Venera 原版")
    key("Escape")
    wait(lambda: not find("dialog", "Venera 原版"), "dismiss official catalog")
    source_press("社区增强")
    control("dialog", "社区增强")
    key("Escape")
    wait(lambda: not find("dialog", "社区增强"), "dismiss community catalog")
    source_file(fixtures / "source.js")
    control("alert", "安装漫画源")
    shot("SourceTrust")
    respond("取消")
    check(find("label", "还没有漫画源"), "declined script is not installed")
    source_file(fixtures / "source.js")
    respond("确认安装")
    control("list item", "卷册")
    source_press("卷册")
    shot("SourceDetails")
    source_press("测试连接")
    control("label", "连接成功 · 风眼")
    ctrl("3")
    control("label", "排行榜尚未获得")
    press("允许读取排行榜", "check box")
    control("label", "请登录此漫画源")
    source_login("wrong")
    control("label", "登录失败")
    source_login("accept")
    check(control("label", "风向"), "grant and sign in from Discover, retry and return to the selected ranking")
    shot("SourceRank")
    press("管理漫画源")
    source_file(fixtures / "second.js")
    respond("确认安装")
    source_press("另一个书架")
    source_press("测试连接")
    control("label", "连接成功 · 另一部")
    ctrl("3")
    control("label", "此漫画源未提供")
    check(not find("label", "风向"), "separate result for comic 007 from the second source")
    source_press("查看作品")
    check(control("label", "另一部"), "manual preview when no ranking is available")
    source_focus("当前漫画源", "combo box")
    select_row("当前漫画源", 0)
    control("label", "风向")
    press("管理漫画源")
    source_press("卷册")
    source_press("退出登录")
    respond("确认退出")
    control("label", "账号登录")
    updated = WORK / "update.js"
    updated.write_text((fixtures / "source.js").read_text().replace("version = '1.0.0'", "version = '1.1.0'"))
    source_file(updated, "从文件更新")
    respond("确认更新")
    control("label", "脚本 · b2_local · 1.1.0")
    check(not find("check box", "允许读取排行榜", Atspi.StateType.CHECKED), "update requires fresh permissions")
    press("启用漫画源", "check box")
    check(not find("label", "账号登录"), "inactive source hides login")
    press("启用漫画源", "check box")
    control("label", "账号登录")
    source_press("移除漫画源")
    respond("确认移除")
    control("list item", "另一个书架")
    check(not find("list item", "卷册"), "removal returns to the source list")
    stop()
    start()
    control("list item", "另一个书架")
    check(not find("list item", "卷册"), "restart preserves source changes")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked", "fixture", "accept")),
          "no GTK diagnostics or account log output")


def source_settings_review():
    fixtures = Path(__file__).resolve().parents[2] / "protocol/source/v1"
    script = WORK / "source-settings.js"
    settings = """settings = {
        theme: { type: 'select', title: '主题', default: 'blue',
                 options: [{ value: 'blue', text: '蓝色' }, { value: 'red', text: '红色' }] },
        safe: { type: 'switch', title: '安全模式', default: false },
        token: { type: 'input', title: '访问令牌', default: '', validator: '^[a-z]{4,}$' },
        reset: { type: 'callback', title: '连接检查', buttonText: '立即检查',
                 callback() { this.title = '已手动检查' } }
    }
    search = {"""
    script.write_text((fixtures / "second.js").read_text().replace("search = {", settings))
    resize(1040, 850)
    start()
    ctrl("3")
    press("管理漫画源")
    source_file(script)
    respond("确认安装")
    press("检查更新")
    control("label", "没有可用的漫画源更新")
    source_press("另一个书架")
    source_press("源设置")
    control("label", "访问令牌")
    control("label", "连接检查")
    press("安全模式", "check box")
    control("check box", "安全模式", Atspi.StateType.CHECKED)
    source_focus("主题", "combo box")
    select_row("主题", 1)
    control("label", "红色")
    shot("SourceSettings")
    source_focus("访问令牌", "text")
    keys("x", "-k", "Return")
    control("label", "输入格式不正确")
    source_focus("访问令牌", "text")
    keys("fixture", "-k", "Return")
    wait(lambda: not find("label", "输入格式不正确"), "valid setting accepted")
    source_press("连接检查")
    check(control("label", "已手动检查"), "source callback runs on explicit activation")
    key("Escape")
    source_press("编辑脚本")
    control("dialog", "编辑脚本")
    shot("SourceEditor")
    respond("取消")
    source_press("编辑脚本")
    control("dialog", "编辑脚本")
    respond("保存")
    control("alert", "更新漫画源")
    respond("确认更新")
    check(control("list item", "源设置"), "script editor cancellation, confirmation and reinstallation")
    ctrl("3")
    source_press("查看作品")
    check(control("label", "另一部"), "preview a source without rankings")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked", "fixture")),
          "no GTK diagnostics or settings value log output")


def online_module_controls():
    ctrl("1")
    press("自定义首页")
    for item, label in (("每日推荐", "每日推荐"), ("阅读榜", "漫画源排行 1")):
        press("添加" + item)
        tabs(4)
        select_row("来源", 3)
        press("授权" + label, "check box")
    press("保存")
    daily = "每日推荐，风眼"
    rank = "漫画源排行 1，1   风眼"
    control("button", daily)
    control("label", "还需在「发现」中允许")
    check(not find("button", rank), "a module grant alone cannot query a source ranking")
    config = library()["layout"]["modules"]
    check(all(item["online"]["key"] == "f5_a" and item["online"]["granted"]
              and not item["authorized"] for item in config.values()),
          "online module grants cannot be interpreted as offline library grants")
    ctrl("3")
    press("允许读取排行榜", "check box")
    control("button", "加载更多 · 云帆 · 排行榜")
    ctrl("1")
    control("button", daily)
    control("button", rank)
    press("加载更多 · 漫画源排行 1")
    check(control("button", "漫画源排行 1，2   风向"), "online ranking order and home cursor are independent")
    press("自定义首页")
    press("上移漫画源排行 1")
    press("授权漫画源排行 1", "check box")
    press("保存")
    control("label", "漫画源排行 1 未授权")
    check(not find("button", rank), "revoked source ranking discards its previous cards")
    press(daily)
    check(control("label", "灯塔旁的航海故事"), "authorized Discover picks still open the selected source")
    key("Escape")
    control("button", daily)
    press("自定义首页")
    press("上移每日推荐")
    source_focus("栏目", "combo box")
    select_row("栏目", 1)
    press("保存")
    control("label", "每日推荐 未授权")
    changed = library()["layout"]["modules"]["local.daily"]["online"]
    check(changed["period"] == "1" and not changed["granted"] and not find("button", daily),
          "switching Discover channel invalidates both access and cached recommendations")
    press("自定义首页")
    press("上移每日推荐")
    press("授权每日推荐", "check box")
    press("保存")
    control("button", "每日推荐，风向")
    check(control("label", "每日推荐 · 云帆 · 航海精选") and not find("button", daily),
          "only the selected Discover channel loads after renewed consent")
    press("自定义首页")
    press("恢复默认")
    press("保存")
    ctrl("3")
    control("button", "加载更多 · 云帆 · 排行榜")


def mixed_review():
    """The two offline scripts publish distinct books with overlapping IDs."""
    fixture = Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js"
    FILES.mkdir(exist_ok=True)
    second = FILES / "alternate.js"
    second.write_text(fixture.read_text().replace("f5_a", "f5_other").replace("云帆", "远洋")
                      .replace("风眼", "雨燕").replace("风向", "风向图").replace("灯塔旁的航海故事", "远洋日志")
                      .replace("explore = [{", """account = {
                          login: (user, password) => {
                              this.saveData('expired', password === 'accept')
                              return user === 'fixture' && ['accept', 'renew'].includes(password)
                          }, logout() {}
                      }
                      explore = [{""")
                      .replace("loadNext: cursor =>", """loadNext: cursor => this.loadData('expired')
                          ? (() => { throw new Error('Login expired') })() :"""))
    resize(1024, 825)
    start()
    ctrl("3")
    press("管理漫画源")
    for source in (fixture, second):
        source_file(source)
        respond("确认安装")
    source_press("远洋")
    source_login("accept")
    control("list item", "退出登录")
    ctrl("1")
    press("自定义首页")
    press("添加每日推荐")
    tabs(4)
    select_row("来源", 3)
    source_focus("视图", "combo box")
    select_row("视图", 0)
    press("授权每日推荐", "check box")
    press("同时推荐 · ", "check box")
    press("保存")
    control("label", "每日推荐 未授权")
    config = library()["layout"]["modules"]["local.daily"]["online"]
    check(not config["granted"] and {config["key"], config["extra"][0]["key"]} == {"f5_a", "f5_other"},
          "adding a secondary source clears the existing daily grant")
    press("自定义首页")
    press("上移每日推荐")
    press("授权每日推荐", "check box")
    press("保存")
    control("label", "登录已过期")
    check(not find("button", "每日推荐，"), "the expired secondary account clears all stale cards")
    source_login("renew")
    control("button", "每日推荐，风眼，云帆")
    check(control("button", "每日推荐，雨燕，远洋"), "equal IDs from different Discover feeds both appear")
    press("每日推荐，雨燕，远洋")
    check(control("label", "远洋日志"), "mixed cards open the correct source details")
    key("Escape")
    press("自定义首页")
    press("上移每日推荐")
    source_focus("推荐标签", "text")
    keys("风向，风向")
    source_focus("显示数量", "combo box")
    select_row("显示数量", 0)
    press("保存")
    control("label", "每日推荐 未授权")
    config = library()["layout"]["modules"]["local.daily"]["online"]
    check(config["tags"] == ["风向"] and not config["granted"], "tags are normalized and require new consent")
    press("自定义首页")
    press("下移每日推荐")
    press("授权每日推荐", "check box")
    press("保存")
    first = control("button", "每日推荐，风向").get_name()
    check(not find("button", "每日推荐，雨燕"), "tagged search replaces the unfiltered Discover feeds")
    press("换一批推荐")
    second = control("button", "每日推荐，风向").get_name()
    check({name.split(" · ")[0] for name in (first, second)} == {"每日推荐，风向，云帆", "每日推荐，风向图，远洋"},
          "mixed daily refresh prioritizes the unseen source-qualified book")
    stop()
    start()
    ctrl("1")
    control("button", "每日推荐，风向")
    ctrl("3")
    press("管理漫画源")
    source_press("远洋")
    press("启用漫画源", "check box")
    ctrl("1")
    control("label", "原漫画源不可用")
    check(not find("button", "每日推荐，"), "disabling one origin invalidates every card in the mixed feed")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked", "data:image")),
          "clean GTK diagnostics for mixed daily recommendations")


def search_review():
    """Use two offline sources, two accounts and a temporary desktop profile."""
    fixtures = Path(__file__).resolve().parents[2] / "protocol/source/v1"

    def submit(term):
        ctrl("f")
        keys(term, "-k", "Return")

    def switch(password):
        ctrl("3")
        press("管理漫画源")
        source_press("云帆")
        source_login(password, "second")
        if password != "accept":
            control("label", "登录失败")
        else:
            control("list item", "退出登录")
        keys("-k", "Escape", "-k", "Escape", "-k", "Escape")

    resize(1010, 830)
    start()
    ctrl("3")
    press("管理漫画源")
    for fixture in ("browse.js", "second.js"):
        source_file(fixtures / fixture)
        respond("确认安装")
    source_press("云帆")
    source_login("accept", "first")
    source_press("源设置")
    press("宽屏", "check box")
    control("check box", "宽屏", Atspi.StateType.CHECKED)
    key("Escape")
    ctrl("f")
    source_focus("搜索范围", "combo box")
    select_row("搜索范围", 3)
    press("设为默认")
    submit("whoami")
    check(control("button", "打开 zh_CN/first/true"), "source receives UI language, account and dynamic setting")
    switch("wrong")
    check(control("button", "打开 zh_CN/first/true"), "failed switch preserves the previous account")
    switch("accept")
    control("button", "打开 zh_CN/second/true")
    check(not find("button", "打开 zh_CN/first"), "return to a search after switching drops the old account's row")
    submit("007")
    control("list item", "打开 云帆")
    check(control("label", "另一部"), "ID shortcut and independent keyword results coexist")
    submit("https://books.example/007")
    control("list item", "打开 云帆")
    check(not find("label", "另一部"), "a pasted link never enters aggregate keyword search")
    shot("DirectLink")
    source_press("打开 云帆")
    control("label", "灯塔旁的航海故事")
    key("Escape")
    submit("https://books.example.other/007")
    control("label", "所选漫画源无法识别")
    check(not find("list item", "打开 云帆") and not find("label", "另一部"),
          "a similar host cannot open a book or leak the query to another source")
    ctrl("f")
    keys("wind language:汉语")
    press("搜索标签 language:chinese · 汉语")
    control("label", "另一部")
    check(library()["online"]["history"][0] == "wind language:chinese",
          "a local dictionary suggestion keeps the aggregate scope and skips per-source callbacks")
    key("Escape")
    source_focus("搜索范围", "combo box")
    select_row("搜索范围", 1)
    ctrl("f")
    keys("draft")
    control("button", "搜索标签 script suggestion")
    ctrl("f")
    keys("wind language:汉语")
    press("搜索标签 language:chinese · 汉语")
    wait(lambda: library()["online"]["history"][0] == "wind language=chinese", "tag callback")
    check(not find("label", "另一部"), "source-specific tag selection rewrites only its last token")
    key("Escape")
    submit("expired")
    control("label", "登录已过期")
    check(control("list item", "账号登录"), "expired account can reauthenticate within its source")
    ctrl("f")
    key("BackSpace")
    press("删除搜索记录 007")
    kept = ["expired", "wind language=chinese", "wind language:chinese", "whoami"]
    check(library()["online"]["history"] == kept, "remove one query and do not persist links")
    stop()

    # Configure the isolated profile at rest. Settings controls and language
    # selection are exercised separately in settings_review.
    saved = library()
    saved["profile"].update(language="English", private_reading=True, blocked="Ocean", blocked_comments="出航")
    (DATA / "Library.json").write_text(json.dumps(saved))
    start()
    ctrl("f")
    source_focus("Search in", "combo box")
    select_row("Search in", 1)
    ctrl("f")
    keys("draft")
    control("button", "Search Tag Ocean")
    time.sleep(0.8)  # Past the normal 250 ms suggestion delay.
    check(not find("button", "Search Tag script suggestion"), "a private draft skips script suggestions")
    ctrl("f")
    keys("language:chinese")
    control("button", "Search Tag language:chinese")
    submit("风")
    control("label", "No visible comics")
    check(not find("button", "Open 风眼") and not find("button", "Search Tag Ocean"),
          "tag blocking hides both the cover and its result tags")
    press("Load More · 云帆")
    check(control("button", "Open 风向"), "blocking the first page does not hide later results")
    submit("007")
    source_press("Open 云帆")
    control("button", "Search Tag Genre · Ocean")
    check(not find("label", "Comments"), "a hidden comment leaves no empty group")
    press("Search Tag Style · Ocean")
    control("button", "Refresh Categories")
    check(control("label", "Descending"), "translated, same-named tags keep their source namespaces and sort order")
    ctrl("3")
    source_focus("Current Source", "combo box")
    select_row("Current Source", 0)
    check(control("label", "Daily"), "ranking period uses the source translation in the active UI language")
    shot("RankingLanguage")
    stop()
    check(library()["online"]["history"] == kept, "private searches leave the reopened history intact")
    check(not any(item in LOG.read_text() for item in ("CRITICAL", "WARNING", "panicked", "accept", "books.example")),
          "no GTK warnings, credentials or links in the process log")


def browse_review():
    fixtures = Path(__file__).resolve().parents[2] / "protocol/source/v1"

    def choose_option(title, index):
        source_focus(title, "combo box")
        select_row(title, index)

    def progress():
        return list(library()["online"]["progress"].values())

    resize(1024, 825)
    start()
    ctrl("3")
    press("管理漫画源")
    # Add a second Discover channel to the existing offline F5 fixture.
    FILES.mkdir(exist_ok=True)
    source = FILES / "channels.js"
    source.write_text((fixtures / "browse.js").read_text().replace("}]\n    category = {", """}, {
        title: '航海精选', type: 'multiPageComicList',
        loadNext: () => ({ comics: [this.books[1]], next: null })
    }]
    category = {""", 1))
    source_file(source)
    respond("确认安装")
    ctrl("3")
    control("label", "编辑推荐")
    control("button", "打开 风眼，云帆")
    press("加载更多 · 云帆 · 发现")
    control("button", "打开 风向，云帆")
    check(not find("button", "加载更多 · 云帆 · 发现"), "cursor paging ends on the second page")
    # Let the installation toast finish its native transition before capturing.
    wait(lambda: not find("label", "已安装漫画源"), "install toast dismissal")
    shot("BrowseDiscover")
    control("label", "排行榜尚未获得")
    online_module_controls()
    press("加载更多 · 云帆 · 排行榜")
    check(control("label", "02"), "rankings require consent and keep a separate page index")
    ctrl("4")
    control("label", "冒险")
    control("button", "打开 风眼，云帆")
    choose_option("排序", 1)
    control("button", "打开 风向，云帆")
    check(not find("button", "打开 风眼，云帆"), "category sort replaces existing results")
    choose_option("分类", 1)
    control("button", "打开 风眼，云帆")
    check(not find("button", "打开 风向，云帆"), "category selection replaces previous results")
    resize(420, 800)
    shot("BrowseCompact")
    press("打开 风眼，云帆")
    control("label", "灯塔旁的航海故事")
    control("label", "读者 · 期待")
    control("label", "评分 4.5")
    control("label", "预览")
    control("button", "打开 风向，云帆")
    control("list item", "启程")
    shot("BrowseDetailCompact")
    resize(1024, 825)
    shot("BrowseDetail")
    control("button", "搜索标签 题材 · 海洋")
    press("搜索标签 风格 · 海洋")
    control("button", "刷新分类")
    control("button", "打开 风眼，云帆")
    key("Escape")
    control("label", "灯塔旁的航海故事")
    press("搜索标签 冒险")
    control("button", "刷新分类")
    control("button", "打开 风向，云帆")
    check(not find("button", "打开 风眼，云帆"), "a detail tag opens its category with the source's sort order")
    key("Escape")
    control("label", "灯塔旁的航海故事")
    press("章节倒序")
    control("button", "章节正序")
    check([row.get_name().split()[0] for row in nodes(Atspi.get_desktop(0))
           if row.get_role_name() == "list item" and row.get_name().startswith(("启程", "归途"))][0].startswith("归途"),
          "chapter reversal keeps the two volume labels")
    press("开始阅读")
    control("label", "上卷 · 启程")
    control("label", "1 / 2")
    key("Right")
    control("label", "2 / 2")
    first = progress()[0]
    key("Right")
    key("bracketright")
    check(not find("button", "下一章", Atspi.StateType.SENSITIVE) and progress()[0] == first,
          "page and chapter shortcuts stop at the end of a volume")
    choose_chapter(1)
    control("label", "下卷 · 归途")
    control("label", "1 / 2")
    key("Right")
    control("label", "2 / 2")
    check(progress()[0]["chapter"] != first["chapter"] and progress()[0]["page"] == 1,
          "explicit selection enters the next volume without reusing previous progress")
    final_color = bytes.fromhex("ac4e47ff")
    fitted = bytes(shot("BrowseReader").get_data()).count(final_color)
    check(fitted > 50_000, "reader displays the fourth source page pixels")
    key("plus")
    control("button", "适应窗口", Atspi.StateType.SENSITIVE)
    check(bytes(shot("BrowseZoom").get_data()).count(final_color) > fitted, "online zoom enlarges the page pixels")
    key("minus")
    key("bracketleft")
    control("label", "下卷 · 归途")
    choose_chapter(0)
    control("label", "上卷 · 启程")
    check(control("label", "2 / 2"), "the chapter picker resumes volume one independently")
    choose_chapter(1)
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "the chapter picker resumes volume two independently")
    key("Escape")
    control("button", "继续阅读")
    press("打开 风向，云帆")
    press("开始阅读")
    control("label", "1 / 1")
    check(len(progress()) == 2, "related book with a single unnamed chapter uses a different progress key")
    key("Escape")
    key("Escape")
    control("button", "继续阅读")
    key("Escape")
    control("button", "打开 风眼，云帆", Atspi.StateType.FOCUSED)
    check(control("label", "海洋"), "back restores the selected category and focused cover")
    press("搜索标签 海洋")
    control("button", "打开 风眼，云帆")
    check(not find("button", "打开 风向，云帆") and library()["online"]["history"] == ["海洋"],
          "tag searches use the source of the book")
    key("Escape")
    press("管理漫画源")
    source_file(fixtures / "second.js")
    respond("确认安装")
    ctrl("f")
    choose_option("搜索范围", 3)
    press("设为默认")
    ctrl("f")
    keys("风", "-k", "Return")
    control("button", "打开 风眼，云帆")
    control("label", "另一部")
    check(not find("button", "打开 另一部") and not find("combo box", "语言"),
          "same ID on two sources and no unsupported detail or language action")
    press("加载更多 · 云帆 · 搜索")
    control("button", "打开 风向，云帆")
    sidebar = control("list", "主导航")
    check(not any(item.get_state_set().contains(Atspi.StateType.SELECTED) for item in nodes(sidebar)),
          "search clears the previous sidebar selection")
    shot("BrowseSearch")
    press("打开 风向，云帆")
    control("button", "继续阅读")
    key("Escape")
    control("button", "打开 风向，云帆", Atspi.StateType.FOCUSED)
    check(find("label", "另一部") and not find("button", "加载更多 · 云帆 · 搜索"),
          "back preserves both sources and loaded pages")
    choose_option("排序", 1)
    control("button", "打开 风向，云帆")
    check(not find("button", "打开 风眼，云帆"), "search filter updates the affected source")
    ctrl("f")
    keys("error", "-k", "Return")
    control("list item", "重试")
    check(find("label", "另一部"), "one source can fail independently of the other")
    source_press("重试")
    control("list item", "重试")
    ctrl("f")
    keys("风", "-k", "Return", "-k", "Escape")
    check(control("list item", "另一个书架"), "cancelled search cannot replace the previous screen")
    stop()
    start()
    ctrl("f")
    control("label", "多个漫画源")
    source_press("风")
    press("打开 风眼，云帆")
    press("继续阅读")
    control("label", "下卷 · 归途")
    control("label", "2 / 2")
    check(bytes(shot("BrowseRestored").get_data()).count(final_color) > 50_000,
          "restart preserves default search, history, chapter identity and page pixels")
    key("Escape")
    key("Escape")
    key("Escape")
    press("清空搜索历史")
    check(not library()["online"]["history"], "clear online search history")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked", "data:image"))
          and "data:image" not in (DATA / "Library.json").read_text(), "no GTK diagnostics or persisted references")


def notification_review():
    """Invoke the same GApplication action as a desktop notification."""
    app = "io.github.gwx90.ReVenera"
    target = hashlib.sha256(b"4:f5_a007").hexdigest()
    service = Path(os.environ["XDG_DATA_HOME"]) / "dbus-1/services" / (app + ".service")
    service.parent.mkdir(exist_ok=True, parents=True)
    template = Path(__file__).resolve().parents[1] / service.name
    service.write_text(template.read_text().replace("/usr/bin/revenera", f'"{BINARY}"'))
    sp.run(["dbus-update-activation-environment", "WAYLAND_DISPLAY"], check=True, timeout=5)

    def activate():
        sp.run(["gapplication", "action", app, "open-update", f"'{target}'"],
               check=True, timeout=10)
        control("label", "灯塔旁的航海故事")
        key("Escape")

    resize(990, 800)
    start()
    ctrl("3")
    press("管理漫画源")
    template = Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js"
    script = WORK / "dated.js"
    script.write_text(template.read_text().replace("题材: book.tags", "题材: book.tags, 更新: ['2026年2月9日']"))
    source_file(script)
    respond("确认安装")
    ctrl("4")
    press("打开 风眼，云帆")
    press("本地收藏")
    respond("保存收藏")
    ctrl("3")
    press("管理漫画源")
    source_press("云帆")
    script.write_text(script.read_text().replace("2026年2月9日", "2026年2月10日").replace(
        "version = '1.0.0'", "version = '1.0.1'"))
    source_file(script, "从文件更新")
    respond("确认更新")
    ctrl("5")
    press("检查更新")
    control("button", "标为已读 风眼")
    ctrl("1")
    check(control("button", "追更，1 部未读"),
          "localized date-only updates are counted on the home shortcut")
    ctrl("5")
    press("标为已读 风眼")
    check(control("label", "暂无新章节"), "mark read clears the update without opening a chapter")
    ctrl("2")
    control("button", "管理收藏 风眼")
    activate()
    check(control("button", "管理收藏 风眼"),
          "the running notification action opens its comic and returns to Favorites")
    stop()
    activate()
    check(control("button", "检查更新"),
          "D-Bus cold activation opens the intended comic and returns to Updates")
    ctrl("q")
    wait(lambda: not find("frame", "ReVenera"), "activated application quit")


def popup(title, index):
    press(title, "toggle button")
    keys("-k", "Home", *(["-k", "Down"] * index), "-k", "Return")


def exchange_review():
    make(DATA / "Books")
    resize(990, 800)
    original = WORK / "android.json"
    original.write_text(json.dumps({
        "name": "出行", "comics": [
            {"id": "远行.pdf", "name": "远行", "sourceKey": "local", "type": 0},
            {"id": "未安装.pdf", "name": "未安装", "sourceKey": "local", "type": 0},
            {"id": "42", "name": "星空", "sourceKey": "other", "type": 1},
        ]
    }))
    start()
    ctrl("2")
    control("label", "还没有收藏")
    popup("收藏夹操作", 0)
    control("dialog", "导入收藏夹")
    keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "120", str(original), "-s", "350", "-k", "Return")
    control("button", "打开 星空")
    control("button", "打开 未安装，缺少本地副本")
    check(control("button", "打开 远行") and library()["favorites"] == ["远行.pdf"],
          "Android folder import matches only known local files")
    popup("收藏夹操作", 2)
    source_focus("选择全部漫画", "check box")
    key("space")
    control("check box", "选择全部漫画", Atspi.StateType.CHECKED)
    respond("确定")
    manifest = DATA / "Sources/personal/library.json"

    def entries():
        return json.loads(manifest.read_text())["favorites"]

    check(len(entries()) == 3 and all(e["folder"] == "默认收藏" for e in entries()),
          "multi-selection moves all books to the chosen folder")
    popup("收藏夹操作", 1)
    control("dialog", "导出收藏夹")
    saved = WORK / "favorites.json"
    keys("-M", "ctrl", "-k", "a", "-m", "ctrl", str(saved), "-s", "400", "-k", "Return")
    wait(lambda: saved.stat().st_size, "exported folder")
    file = json.loads(saved.read_text())
    check(file["name"] == "默认收藏" and len(file["comics"]) == 3,
          "the native save dialog exports an Android reading list")
    stop()
    start()
    ctrl("2")
    check(control("button", "打开 未安装，缺少本地副本") and len(entries()) == 3,
          "unavailable imported books survive restart")
    late = WORK / "未安装.pdf"
    shutil.copyfile(DATA / "Books/远行.pdf", late)
    choose(late)
    control("label", "1 / 2")
    key("Escape")
    check(control("button", "取消收藏") and "未安装.pdf" in library()["favorites"],
          "adding the local file later restores its original folder selection")
    ctrl("2")
    ctrl("comma")
    press("点按收藏封面直接阅读", "check box")
    source_focus("新增收藏的位置", "combo box")
    select_row("新增收藏的位置", 1)
    press("保存")
    press("打开 远行")
    check(control("label", "1 / 2") and json.loads(manifest.read_text())["insert"] == "first",
          "preferences let a cover open the reader directly and insert new favorites first")
    ctrl("3")
    press("管理漫画源")
    source_file(Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js")
    respond("确认安装")
    ctrl("4")
    press("打开 风眼，云帆")
    press("网络收藏")
    respond("加入网络收藏")
    ctrl("2")
    press("网络收藏", "toggle button")
    control("button", "打开 风眼，云帆")
    press("同步到本地收藏")
    respond("确认同步")
    # Earlier confirmations are queued in the native AdwToastOverlay.
    wait(lambda: len(entries()) == 4 and find("label", "已加入 1 部漫画"),
         "first linked folder sync", 20)
    press("同步到本地收藏")
    respond("确认同步")
    check(control("label", "已加入 0 部漫画") and len(entries()) == 4,
          "repeating network folder sync adds no duplicates")
    press("本地收藏", "toggle button")
    check(control("button", "打开 风眼，云帆"), "synchronized favorite appears in the local collection")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked")),
          "folder exchange produced no GTK diagnostics")


def archive_review():
    """Exercise the native archive picker without contacting the test host."""
    script = (Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js").read_text()
    fixture = WORK / "archives.js"

    def show(source, action):
        fixture.write_text(source)
        make(DATA / "Books")
        resize(750, 720)
        start()
        ctrl("3")
        press("管理漫画源")
        source_file(fixture)
        respond("确认安装")
        ctrl("4")
        press("打开 风眼，云帆")
        press(action)
        control("alert", action)

    # A source can offer archives without implementing chapter loading. An
    # invalid endpoint deliberately exercises the failure path before HTTP.
    show(script.replace("loadEp:", "disabledEp:").replace('"https://books.invalid/chapters.cbz"', 'null'), "整包下载")
    control("combo box", "下载方式", Atspi.StateType.SENSITIVE)
    check(not control("button", "加入队列").get_state_set().contains(Atspi.StateType.SENSITIVE),
          "an archive-only source requires an explicit choice")
    source_focus("下载方式", "combo box")
    select_row("下载方式", 1)
    check(control("label", "Four pages") and not find("check box", "上卷"),
          "the selected package description replaces the chapter controls")
    respond("加入队列")
    ctrl("j")
    check(control("button", "重试下载 风眼"), "a rejected archive offers retry")
    press("取消下载 风眼")
    respond("取消下载")
    check(control("label", "还没有下载"), "the incomplete archive can be removed")
    stop()
    DATA.rename(WORK / "archive-only")

    show(script.replace("getArchives: id =>", 'getArchives: () => {throw new Error()}, unused: id =>'), "下载章节")
    check(control("label", "整包暂时不可用"), "the unavailable package has an explanation")
    source_focus("上卷", "check box")
    key("space")
    control("button", "加入队列", Atspi.StateType.SENSITIVE)
    respond("加入队列")
    ctrl("j")
    check(control("button", "离线阅读 风眼"), "chapter downloads still work when the package list fails")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked")),
          "no GTK diagnostics in archive dialogs")


def collection_review():
    """Run against a private profile and an offline source; no test-only UI hooks."""
    fixture = Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js"
    manifest = DATA / "Sources/personal/library.json"

    def state():
        return json.loads(manifest.read_text())

    def favorites():
        return [e["book"]["title"] for e in state()["favorites"]]

    def choose_order(index, value):
        ctrl("comma")
        source_focus("阅读后调整收藏位置", "combo box")
        select_row("阅读后调整收藏位置", index)
        press("保存")
        wait(lambda: state()["order"] == value, "order preference")

    def read(title):
        press("直接阅读 " + title)
        control("button", "收藏当前页", Atspi.StateType.SENSITIVE)
        key("Escape")
        control("button", "直接阅读 " + title)

    make(DATA / "Books")
    resize(990, 800)
    start()
    ctrl("3")
    press("管理漫画源")
    source_file(fixture)
    respond("确认安装")
    ctrl("4")
    press("打开 风眼，云帆")
    press("本地收藏")
    respond("保存收藏")
    check(favorites() == ["风眼"], "add online comic to the default local folder")
    press("网络收藏")
    respond("加入网络收藏")
    ctrl("2")
    press("网络收藏", "toggle button")
    check(control("button", "打开 风眼，云帆"), "network folder returns the same source ID")
    press("打开 风眼，云帆")
    press("网络收藏")
    respond("移出网络收藏")
    key("Escape")
    check(control("label", "没有符合条件的漫画"), "remote removal invalidates the previous network list")

    ctrl("1")
    press("打开 远行")
    press("加入收藏")
    press("开始阅读")
    control("label", "1 / 2")
    key("Right")
    control("label", "2 / 2")
    press("收藏当前页")
    wait(lambda: library()["pictures"], "local page saved")
    key("Left")
    control("label", "1 / 2")
    ctrl("2")
    check(favorites() == ["风眼", "远行"], "local and online favorites coexist")
    choose_order(1, "first")
    read("远行")
    check(favorites() == ["远行", "风眼"], "reading moves a local book to the front")
    choose_order(2, "last")
    read("远行")
    check(favorites() == ["风眼", "远行"], "reading moves the local book to the end")
    choose_order(0, "keep")
    read("风眼")
    check(favorites() == ["风眼", "远行"], "keep position after reading")
    stop()
    start()
    ctrl("2")
    control("button", "管理收藏 风眼")
    # The first fixture cover is a solid RGB(60, 60, 70) tile.
    cover = bytes(shot("FavoriteBooks").get_data())
    check(cover.count(bytes.fromhex("463c3cff")) > 20000,
          "saved cover pixels are displayed after a cold start")
    press("新建收藏夹")
    keys("海上")
    respond("保存")
    control("label", "还没有收藏")
    ctrl("1")
    ctrl("2")
    press("管理收藏 风眼")
    source_focus("收藏到", "combo box")
    select_row("收藏到", 1)
    respond("保存收藏")
    check(next(e["folder"] for e in state()["favorites"] if e["book"]["id"] == "007") == "海上",
          "moving an online favorite keeps the selected folder")
    ctrl("5")
    control("label", "暂无新章节")
    check(not library()["notify_updates"], "desktop notifications are optional")
    ctrl("3")
    press("管理漫画源")
    source_press("云帆")
    version = WORK / "update.js"
    version.write_text(fixture.read_text().replace("version = '1.0.0'", "version = '1.1.0'").replace(
        "'e/2': '归途'", "'e/2': '归途', '03': '新旅程'"))
    source_file(version, "从文件更新")
    respond("确认更新")
    ctrl("5")
    press("检查更新")
    wait(lambda: any(e["updated"] for e in state()["favorites"]), "new chapter found")
    check(control("list item", "风眼"), "manual update check works without notifications")
    stop()
    start()
    ctrl("5")
    control("button", "标为已读 风眼")
    shot("FavoriteUpdates")
    source_press("风眼")
    control("label", "灯塔旁的航海故事")
    press("继续阅读")
    control("label", "1 / 2")
    choose_chapter(1)
    key("Right")
    control("label", "下卷 · 归途")
    control("label", "2 / 2")
    press("收藏当前页")
    wait(lambda: state()["pictures"], "saved online picture")
    check(not any(e["updated"] for e in state()["favorites"]), "reading clears the matching update")
    key("Escape")
    press("下载章节")
    control("alert", "下载章节")
    control("combo box", "下载方式", Atspi.StateType.SENSITIVE)
    check(control("check box", "上卷") and
          not control("button", "加入队列").get_state_set().contains(Atspi.StateType.SENSITIVE),
          "chapter selection is the default and an empty selection cannot be queued")
    source_focus("下载方式", "combo box")
    select_row("下载方式", 1)
    check(control("alert", "整包下载") and control("label", "Four pages") and
          control("button", "加入队列", Atspi.StateType.SENSITIVE) and not find("check box", "上卷"),
          "selecting the whole archive shows the source description and hides chapter selection")
    source_focus("下载方式", "combo box")
    select_row("下载方式", 0)
    source_focus("上卷", "check box")
    key("Down")
    control("check box", "下卷", Atspi.StateType.FOCUSED)
    key("space")
    control("check box", "下卷", Atspi.StateType.CHECKED)
    respond("加入队列")
    ctrl("j")
    control("button", "离线阅读 风眼")
    check(len(state()["downloads"]) == 1 and state()["downloads"][0]["status"] == "complete",
          "the queue publishes only the requested chapter")
    check(state()["downloads"][0]["position"] == 1,
          "a partial download retains its full source directory position")
    stop()
    start()
    ctrl("j")
    control("button", "离线阅读 风眼")
    shot("Downloads")
    press("清理缓存")
    check(len(state()["downloads"]) == 1 and state()["pictures"] and len(favorites()) == 2,
          "clearing cache preserves pictures, downloads and favorites")
    ctrl("3")
    press("管理漫画源")
    source_press("云帆")
    source_press("移除漫画源")
    respond("确认移除")
    stop()
    start()
    ctrl("j")
    press("离线阅读 风眼")
    control("label", "下卷 · 归途")
    control("label", "2 / 2")
    page = bytes(shot("OfflineReader").get_data())
    check(page.count(bytes.fromhex("ac4e47ff")) > 50000, "after process restart, source removal and cache cleanup the fourth page is readable")
    key("Left")
    control("label", "1 / 2")
    ctrl("1")
    press("图片收藏")
    control("button", "返回原页 风眼")
    shot("SavedPictures")
    keys("远行")
    check(control("button", "返回原页 远行") and not find("button", "返回原页 风眼"),
          "picture search filters titles without changing saved items")
    ctrl("a")
    key("BackSpace")
    press("返回原页 风眼")
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "picture opens the original offline chapter and page, overriding later progress")
    key("Escape")
    press("返回原页 远行")
    check(control("label", "2 / 2"), "local PDF picture opens the original page")
    ctrl("j")
    press("删除下载")
    respond("删除下载")
    check(not state()["downloads"] and state()["pictures"], "deleting a download preserves the picture copy")
    ctrl("1")
    press("图片收藏")
    press("查看收藏原图")
    control("dialog", "收藏原图")
    key("Escape")
    popup("图片操作 风眼", 0)
    control("dialog", "图片另存为")
    image = WORK / "image.png"
    keys("-M", "ctrl", "-k", "a", "-m", "ctrl", str(image), "-s", "400", "-k", "Return")
    wait(lambda: image.stat().st_size, "exported image")
    check(image.read_bytes().startswith(b"\x89PNG"), "save original bytes through the native file chooser")
    popup("图片操作 风眼", 1)
    check(control("label", "图片已复制"), "the native clipboard receives the saved image")
    popup("图片操作 风眼", 2)
    respond("移除图片")
    check(not state()["pictures"], "a saved picture can be viewed and removed without its source")
    stop()
    check(not any(x in LOG.read_text() for x in ("CRITICAL", "WARNING", "panicked", "data:image")),
          "no GTK diagnostics or raw image logs")


def fresh_offline_review():
    """Create a new archive, without preloading anything into app storage."""
    from zipfile import ZipFile
    from io import BytesIO
    resize(1024, 825)
    title = "Meridian"
    comic = WORK / (title + ".cbz")
    with ZipFile(comic, "w") as book:
        for chapter in (1, 2):
            for page in (1, 2, 3):
                image = cairo.ImageSurface(cairo.FORMAT_RGB24, 340, 460)
                draw = cairo.Context(image)
                draw.set_source_rgb(chapter / 3, page / 4, 0.25)
                draw.paint()
                draw.set_source_rgb(1, 1, 1)
                draw.set_font_size(40)
                draw.move_to(84, 250)
                draw.show_text(f"{chapter} / {page}")
                data = BytesIO()
                image.write_to_png(data)
                book.writestr(f"Volume{chapter}/Chapter{chapter}/{page}.png", data.getvalue())
    assert not DATA.exists()
    start(disconnected=True)
    check(control("label", "从一本漫画开始") and not (DATA / "Sources").exists(),
          "clean offline install starts without comics or sources")
    choose(comic)
    control("label", "1 / 6")
    key("bracketright")
    control("label", "4 / 6")
    key("Right")
    control("label", "5 / 6")
    pos = library()["pages"][comic.name]
    check((pos["group"], pos["chapter"], pos["key"]) == ("Volume2", "Chapter2", "Volume2/Chapter2/2.png"),
          "second volume, middle page of the second chapter")
    time.sleep(3.5)
    original = bytes(shot("MidChapter").get_data())
    check(original.count(bytes.fromhex("4080aaff")) > 100000, "generated page is visible")
    ctrl("d")
    ctrl("1")
    stop()
    comic.unlink()
    start(disconnected=True)
    press("继续阅读，Meridian")
    control("label", "5 / 6")
    time.sleep(3.5)
    check(original == bytes(shot("MidChapterAfterRestart").get_data()) and library()["pages"][comic.name] == pos,
          "cold Home resume after removing the original preserves position and every visible pixel")
    ctrl("1")
    press("本地漫画")
    press("打开 Meridian")
    press("继续阅读 · 第 5 页")
    check(control("label", "5 / 6"), "the local library reopens the same page")
    ctrl("2")
    press("直接阅读 Meridian")
    check(control("label", "5 / 6"), "the local favorite reopens the same page")
    stop()


def installed_review():
    root = BINARY.parents[2]
    assert root.name.startswith("installed.") and (root / "var/lib/dpkg/status").is_file()
    fresh_offline_review()
    if os.environ.get("REVENERA_PUBLIC_XKCD"):
        DATA.rename(WORK / "local-offline")
        xkcd_review()
    original = (DATA / "Library.json").read_bytes()
    sp.run(["unshare", "--user", "--map-root-user", "--mount", "dpkg",
            "--root=" + str(root), "--log=" + str(root / "dpkg.log"), "--purge", "revenera"], timeout=45, check=True)
    check(not BINARY.exists() and (DATA / "Library.json").read_bytes() == original,
          "package purge removes the executable and preserves private user data")
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "installed app exits without GTK warnings")


def upgrade_review():
    """Exercise a real package upgrade, then roll back program and data together."""
    root = BINARY.parents[2]
    assert root.name.startswith("upgrade.") and (root / "var/lib/dpkg/status").is_file()
    old = Path(os.environ["REVENERA_UPGRADE_OLD"])
    new = Path(os.environ["REVENERA_UPGRADE_NEW"])

    def installed(package):
        expected = sp.check_output(["dpkg-deb", "-f", package, "Version"], text=True).strip()
        actual = sp.check_output(["dpkg-query", "--root=" + str(root), "-W", "-f=${Version}", "revenera"],
                                 text=True).strip()
        return expected == actual

    def install(package, failing=False):
        result = sp.run(["unshare", "--user", "--map-root-user", "--mount", "dpkg",
                         "--root=" + str(root), "--log=" + str(root / "dpkg.log"), "--force-depends", "--install", package],
                        stdout=sp.PIPE, stderr=sp.STDOUT, timeout=60)
        if bool(result.returncode) != failing:
            raise RuntimeError(result.stdout.decode(errors="replace"))

    check(installed(old), "previous package installed in a private dpkg root")
    resize(1040, 835)
    protocol = Path(__file__).resolve().parents[2] / "protocol"
    manifest = DATA / "Sources/personal/library.json"
    start()
    choose(protocol / "reading/chapters.cbz")
    control("label", "1 / 4")
    key("bracketright")
    control("label", "3 / 4")
    ctrl("d")
    ctrl("3")
    press("管理漫画源")
    source_file(protocol / "source/v1/browse.js")
    respond("确认安装")
    ctrl("4")
    press("打开 风眼，云帆")
    press("本地收藏")
    respond("保存收藏")
    press("开始阅读")
    control("label", "1 / 2")
    key("bracketright")
    control("label", "下卷 · 归途")
    key("Right")
    control("label", "2 / 2")
    key("Escape")
    press("下载章节")
    source_focus("上卷", "check box")
    key("Down")
    key("space")
    respond("加入队列")
    ctrl("j")
    control("button", "离线阅读 风眼")
    stop()
    check(len(json.loads(manifest.read_text())["favorites"]) == 2 and "profile" not in library(),
          "old app created local and online favorites, a download and legacy progress")
    previous = next(iter(library()["online"]["progress"]))
    backup = WORK / "before-upgrade"
    shutil.copytree(DATA, backup)
    malformed = WORK / "truncated.deb"
    with new.open("rb") as package:
        malformed.write_bytes(package.read(80))
    install(malformed, failing=True)
    check(installed(old) and BINARY.is_file(), "failed upgrade retains previous executable")
    install(new)
    check(installed(new) and (DATA / "Library.json").read_bytes() == (backup / "Library.json").read_bytes(),
          "dpkg upgrades the binary without touching private app data")
    start()
    press("离线阅读 风眼")
    check(control("label", "下卷 · 归途") and control("label", "2 / 2"),
          "legacy fingerprint resumes the downloaded chapter at page two")
    portable = hashlib.sha256(b"4:f5_a007").hexdigest()
    check(portable in library()["online"]["progress"] and previous not in library()["online"]["progress"],
          "first read upgrades legacy progress to the portable fingerprint")
    ctrl("1")
    press("继续阅读，风眼")
    check(control("label", "2 / 2"), "upgraded Home resumes the last offline read")
    ctrl("1")
    press("阅读历史")
    press("打开 chapters")
    press("继续阅读 · 第 3 页")
    control("label", "3 / 4")
    check(bytes(shot("Upgrade").get_data()).count(bytes.fromhex("6b8218ff")) > 30_000,
          "upgraded app resumes the correct archived page")
    stop()
    install(old)
    DATA.rename(WORK / "after-upgrade")
    backup.rename(DATA)
    start()
    press("离线阅读 风眼")
    check(installed(old) and control("label", "2 / 2"), "old binary and snapshot work after downgrade")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "clean upgrade and rollback with no GTK warnings")


def preference(title):
    if title in ("设置或更改应用锁", "关闭应用锁"):
        tabs(23)
    elif title == "备份与同步":
        tabs(7)
    item = control("list item", title)
    if item.get_n_actions() and item.do_action(0):
        time.sleep(0.4)
        return
    source_press(title)


def backup_menu():
    ctrl("comma")
    preference("备份与同步")
    control("list item", "导出书库备份")


def import_backup(file):
    preference("导入书库备份")
    control("dialog", "导入书库备份")
    keys("-M", "ctrl", "-k", "l", "-m", "ctrl", "-s", "200", str(file), "-s", "1200", "-k", "Return")
    # Each caller waits for either the preview or a rejection. Scanning
    # every settings row here can miss a transient error on a busy machine.


def backup_review():
    protocol = Path(__file__).resolve().parents[2] / "protocol"
    fixture = protocol / "library/v1/reading.json"
    manifest = DATA / "Sources/personal/library.json"
    saved = WORK / "backup.json"
    resize(1024, 835)
    start()
    renamed = WORK / "Journey.cbz"
    shutil.copyfile(protocol / "reading/chapters.cbz", renamed)
    choose(renamed)
    key("Tab")  # Restore controls if scanning the file dialog outlasted auto-hide.
    control("label", "1 / 4")
    ctrl("1")
    backup_menu()
    shot("Backup")
    import_backup(fixture)
    control("alert", "确认恢复书库？")
    shot("Preview")
    key("Escape")
    wait(lambda: not find("alert", "确认恢复书库？"), "preview dismissed")
    check(library()["pages"][renamed.name]["page"] == 0 and not library()["favorites"],
          "cancelling the preflight preserves existing progress and stars")
    preference("备份与同步")
    import_backup(fixture)
    respond("合并备份")
    wait(lambda: library()["profile"]["theme"] == "dark", "portable theme")
    state = library()
    pos = state["pages"][renamed.name]
    check(pos["page"] == 3 and pos["chapter"] == "第10话" and pos["key"] == "卷二/第10话/10.png"
          and state["profile"]["overrides"][renamed.name] == "RightToLeft",
          "cross-client backup remaps a renamed copy by SHA-256 and restores its exact chapter, page and mode")
    collection = json.loads(manifest.read_text())
    check(state["favorites"] == [renamed.name] and len(collection["favorites"]) == 2
          and collection["downloads"][0]["status"] == "paused",
          "favorites use the actual local identity and downloads await manual approval")
    ctrl("1")
    press("继续阅读，")
    control("label", "4 / 4")
    check(bytes(shot("Restored").get_data()).count(bytes.fromhex("ac4e47ff")) > 50_000,
          "the actual fourth page is visible after applying the common file")
    key("Right")
    control("label", "3 / 4")
    press("收藏当前页")
    ctrl("1")
    backup_menu()
    preference("导出书库备份")
    control("dialog", "导出书库备份")
    keys("-M", "ctrl", "-k", "a", "-m", "ctrl", str(saved), "-s", "400", "-k", "Return")
    wait(lambda: saved.stat().st_size, "exported backup")
    archive = json.loads(saved.read_text())
    check(archive["host"]["local"][0]["page"] == 3 and archive["host"]["pictures"][0]["page"] == 3
          and archive["host"]["online"][0]["page"] == 2 and "profile" not in saved.read_text(),
          "native export includes one-based bookmarks and two independent reading positions")
    ctrl("3")
    press("管理漫画源")
    source_file(protocol / "source/v1/browse.js")
    respond("确认安装")
    ctrl("4")
    press("打开 风眼，云帆")
    press("继续阅读")
    check(control("label", "下卷 · 归途") and control("label", "2 / 2"),
          "the restored fingerprint selects volume two, chapter e/2, page two")
    ctrl("j")
    press("继续下载 风眼")
    control("button", "离线阅读 风眼")
    press("清理缓存")
    ctrl("3")
    press("管理漫画源")
    source_press("云帆")
    source_press("移除漫画源")
    respond("确认移除")
    stop()
    start()
    check(control("button", "自定义首页"), "portable Home choice takes precedence over the last page")
    press("继续阅读，风眼")
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "Home resumes the correct download after source removal")
    ctrl("j")
    press("离线阅读 风眼")
    check(control("label", "下卷 · 归途") and control("label", "2 / 2"),
          "restarted without the source, restored chapter remains readable offline")
    ctrl("1")
    backup_menu()
    corrupted = WORK / "invalid.json"
    corrupted.write_text('{"format":"revenera.portable","version":1}')
    before = library()["pages"]
    import_backup(corrupted)
    rejected = wait(lambda: find("label", "无法识别书库备份"), "invalid backup notice", 16)
    check(rejected and library()["pages"] == before,
          "invalid backups are rejected without disturbing progress")
    stop()
    DATA.rename(WORK / "previous-profile")
    start()
    choose(renamed)
    key("Tab")  # Restore controls if scanning the file dialog outlasted auto-hide.
    control("label", "1 / 4")
    ctrl("1")
    backup_menu()
    import_backup(saved)
    respond("合并备份")
    wait(lambda: library()["pictures"], "restored local bookmark")
    stop()
    start()
    press("继续阅读，")
    control("label", "3 / 4")
    check(bytes(shot("ResumedBackup").get_data()).count(bytes.fromhex("6b8218ff")) > 30_000,
          "a fresh profile reopens page three from the local export")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "backup and recovery exit without GTK warnings")


def position_review():
    """A direct read must not replace an Android bookmark when a chapter disappears."""
    protocol = Path(__file__).resolve().parents[2] / "protocol"
    sample = json.loads((protocol / "library/v1/reading.json").read_text())
    point = sample["host"]["online"][0]
    grouped = point["chapter"]
    file = WORK / "position.json"

    def merge(eid):
        point["chapter"] = hashlib.sha256(("0:" + eid).encode()).hexdigest()
        point["android"] = {
            "key": "f5_a", "id": "007", "title": "风眼", "eid": eid, "ep": 1, "group": 2, "read": "2-1",
        }
        file.write_text(json.dumps({
            "format": sample["format"], "version": 1, "host": {"online": [point]},
            "folders": sample["folders"], "favorites": [sample["favorites"][0]],
        }))
        backup_menu()
        import_backup(file)
        respond("合并备份")
        wait(lambda: library()["online"]["progress"].get(point["book"], {}).get("chapter") == point["chapter"],
             "restored Android bookmark")
        ctrl("2")
        control("button", "直接阅读 风眼")

    resize(1024, 835)
    start()
    ctrl("3")
    press("管理漫画源")
    source_file(protocol / "source/v1/browse.js")
    respond("确认安装")
    ctrl("1")
    merge("retired")
    before = library()["online"]["progress"]
    press("直接阅读 风眼")
    control("label", "无法确认上次阅读的章节")
    check(find("button", "直接阅读 风眼") and before == library()["online"]["progress"],
          "direct read refuses a missing chapter and keeps the original bookmark")
    stop()
    start()
    check(before == library()["online"]["progress"], "the unresolved position survives a restart")
    merge("e/2")
    press("直接阅读 风眼")
    control("label", "下卷 · 归途")
    control("label", "2 / 2")
    check(library()["online"]["progress"][point["book"]]["chapter"] == grouped,
          "direct read resumes a unique Android episode at the saved page and records its volume")
    before = library()["online"]
    ctrl("1")
    press("阅读历史")
    press("清空阅读历史")
    respond("只清未收藏")
    check(library()["online"] == before, "clearing non-favorites keeps every online favorite chapter")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "reading imported Android positions produced no GTK warnings")


def chapter_history_review():
    """Two volumes with the same episode ID, no favorite and no download."""
    protocol = Path(__file__).resolve().parents[2] / "protocol"
    sample = protocol / "library/v1/multi-chapter.json"
    expected = json.loads(sample.read_text())["host"]["online"]
    saved = WORK / "chapters.json"
    source = WORK / "repeated.js"
    source.write_text((protocol / "source/v1/browse.js").read_text().replace("'01': '启程'", "'e/2': '启程'"))
    resize(1024, 835)
    start()
    choose(protocol / "reading/chapters.cbz")
    control("label", "1 / 4")
    ctrl("d")
    wait(lambda: "chapters.cbz" in library()["favorites"], "a local favorite")
    ctrl("3")
    press("管理漫画源")
    source_file(source)
    respond("确认安装")
    ctrl("1")
    backup_menu()
    import_backup(sample)
    control("alert", "确认恢复书库？")
    check(control("label", "本地进度 0 条，在线进度 2 章"), "the native preview counts chapters")
    shot("ChapterPreview")
    respond("合并备份")
    wait(lambda: library()["online"]["progress"], "chapter positions saved")
    stop()
    start()
    backup_menu()
    preference("导出书库备份")
    control("dialog", "导出书库备份")
    keys("-M", "ctrl", "-k", "a", "-m", "ctrl", str(saved), "-s", "400", "-k", "Return")
    wait(lambda: saved.stat().st_size, "exported chapter positions")
    check(json.loads(saved.read_text())["host"]["online"] == expected,
          "a native import, restart and export preserve both volumes and their pages")
    ctrl("4")
    press("打开 风眼，云帆")
    press("继续阅读")
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "the latest saved chapter resumes at page two")
    key("Escape")
    source_press("启程")
    control("label", "上卷 · 启程")
    check(control("label", "1 / 2"), "explicit selection restores the other chapter's page")
    choose_chapter(1)
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "the reader picker still has volume two at page two")
    ctrl("1")
    stop()
    start()
    press("继续阅读，风眼")
    control("label", "下卷 · 归途")
    check(control("label", "2 / 2"), "Home reopens a non-favorited online work after restart")
    ctrl("1")
    press("阅读历史")
    control("button", "打开 chapters")
    shot("MixedHistory")
    press("继续阅读，风眼")
    check(control("label", "2 / 2"), "mixed history can return to the online position")
    ctrl("1")
    ctrl("comma")
    press("私密阅读", "check box")
    press("保存")
    before = library()["online"]
    press("继续阅读，风眼")
    control("label", "2 / 2")
    key("Left")
    control("label", "1 / 2")
    ctrl("1")
    check(library()["online"] == before, "a private visit does not overwrite public progress")
    ctrl("3")
    press("管理漫画源")
    source_press("云帆")
    source_press("移除漫画源")
    respond("确认移除")
    ctrl("1")
    press("继续阅读，风眼")
    control("list item", "管理漫画源")
    shot("UnavailableSource")
    check(not find("button", "继续阅读，风眼") and library()["online"] == before,
          "a removed source leads to source management and preserves progress")
    ctrl("1")
    press("阅读历史")
    press("清空阅读历史")
    respond("只清未收藏")
    wait(lambda: not library()["online"]["progress"], "only non-favorites removed")
    online = library()["online"]
    check(not online["earlier"] and not online["origins"]
          and "chapters.cbz" in library()["pages"], "clearing non-favorites removes all chapters but keeps local favorites")
    press("选择记录")
    source_focus("选择 chapters，", "check box")
    key("space")
    respond("清除所选记录")
    check(not library()["pages"] and "chapters.cbz" in library()["favorites"],
          "deleting selected history leaves favorites intact")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "no GTK warnings during mixed history and chapter restore")


def settings_review():
    resize(1010, 830)
    protocol = Path(__file__).resolve().parents[2] / "protocol"
    start()
    choose(protocol / "reading/chapters.cbz")
    control("label", "1 / 4")
    key("g")
    control("alert", "章节与阅读方式")
    tabs(3)
    select_row("阅读方式", 1)
    key("Tab")
    select_row("阅读方式适用范围", 2)
    respond("应用")
    check(library()["mode"] == "Paged" and library()["profile"]["overrides"] == {"chapters.cbz": "RightToLeft"},
          "a per-book mode does not alter the global mode")
    key("Left")
    control("label", "2 / 4")
    key("g")
    control("alert", "章节与阅读方式")
    tabs(4)
    select_row("阅读方式适用范围", 3)
    respond("应用")
    key("Right")
    check(control("label", "3 / 4") and not library()["profile"]["overrides"],
          "clearing the override restores inherited keyboard behavior")
    ctrl("1")
    ctrl("comma")
    tabs(8)
    source_focus("启动页", "combo box")
    select_row("启动页", 6)
    key("Tab")
    select_row("外观", 2)
    key("Tab")
    select_row("文字大小", 1)
    key("Tab")
    select_row("界面语言", 3)
    press("保存")
    check(library()["profile"]["start"] == "Local" and library()["profile"]["theme"] == "dark"
          and library()["profile"]["font"] == 115, "startup, dark appearance and type size saved")
    stop()
    start()
    check(control("label", "Local Comics") and control("button", "Open chapters"),
          "English UI starts on the selected page")
    ctrl("comma")
    control("list item", "Backup and Sync")
    shot("EnglishPreferences")
    tabs(8)
    source_focus("Language (restart", "combo box")
    select_row("Language (restart", 2)
    press("Save")
    stop()
    start()
    ctrl("comma")
    check(control("list item", "備份與同步") and control("button", "儲存"),
          "Traditional Chinese preferences after restart")
    shot("TraditionalPreferences")
    resize(430, 760)
    shot("NarrowPreferences")
    stop()
    check(not any(marker in LOG.read_text() for marker in ("CRITICAL", "WARNING", "panicked")),
          "no GTK warnings with localized labels and larger type")


def privacy_review():
    resize(1024, 835)
    start()
    ctrl("comma")
    press("减少动态效果", "check box")
    press("离线模式", "check box")
    press("轻点两侧翻页", "check box")
    press("保存")
    state = library()["profile"]
    check(state["reduce_motion"] and state["offline"] and state["tap"],
          "device controls are persisted on Save")
    ctrl("comma")
    press("恢复默认")
    press("取消")
    check(library()["profile"]["offline"], "cancel discards the draft reset")
    ctrl("comma")
    press("恢复默认")
    press("保存")
    check(not library()["profile"]["offline"], "reset restores connectivity on Save")
    ctrl("comma")
    preference("设置或更改应用锁")
    control("alert", "设置应用密码")
    secret = "temporary-fixture"
    keys(secret, "-k", "Tab", "-k", "Tab", secret)
    respond("设置密码")
    lock = DATA / "AppLock"
    wait(lambda: lock.exists(), "private verifier", 15)
    check(lock.stat().st_mode & 0o077 == 0 and secret not in (DATA / "Library.json").read_text()
          and secret.encode() not in lock.read_bytes(), "password is kept out of preferences and the private verifier")
    ctrl("1")
    command("workspace", "2")
    time.sleep(0.6)
    command("workspace", "1")
    check(control("button", "解锁"), "background transition covers the window and requests a password")
    ctrl("l")
    control("button", "解锁")
    ctrl("comma")
    check(not find("button", "保存"), "locked shortcuts do not expose settings")
    keys("incorrect", "-k", "Return")
    wait(lambda: find("label", "未解锁"), "wrong password rejected", 15)
    keys(secret, "-k", "Return")
    wait(lambda: find("button", "自定义首页"), "correct password accepted", 15)
    check(True, "wrong password leaves the app covered and the right password unlocks it")
    stop()
    start()
    check(control("button", "解锁") and not find("button", "自定义首页"), "a cold launch starts covered")
    keys(secret, "-k", "Return")
    wait(lambda: find("button", "自定义首页"), "startup unlocked", 15)
    ctrl("comma")
    preference("关闭应用锁")
    control("alert", "关闭应用锁？")
    keys(secret)
    respond("关闭应用锁")
    wait(lambda: not lock.exists(), "lock removed", 15)
    check(True, "removing the lock requires current password")
    stop()


def xkcd_review():
    """Opt-in public HTTPS test. No user library, login or external scripts."""
    resize(1024, 825)
    start()
    ctrl("3")
    press("管理漫画源")
    source_press("xkcd")
    respond("确认安装")
    ctrl("f")
    source_focus("搜索范围", "combo box")
    select_row("搜索范围", 1)
    press("设为默认")
    ctrl("f")
    keys("614", "-k", "Return")
    title = "打开 Woodpecker，xkcd"
    check(wait(lambda: find("button", title), "public issue 614", 18),
          "public search resolved issue 614")
    press(title)
    check(wait(lambda: find("label", "Randall Munroe"), "author", 18),
          "opened issue with matching author")
    press("开始阅读")
    wait(lambda: find("label", "1 / 1"), "single page", 22)
    wait(lambda: library()["online"]["progress"], "loaded image", 20)
    time.sleep(3.5)
    page = shot("PublicPage")
    check(bars_match(page, False), "idle reader reveals full page")
    data = bytes(page.get_data())
    # Only inspect ink and paper inside the page, excluding toolbars and margins.
    width, height = page.get_width(), page.get_height()
    ink = [data[y * page.get_stride() + x * 4] for y in range(height // 4, 3 * height // 4)
           for x in range(width // 4, 3 * width // 4)]
    check(sum(v < 70 for v in ink) > 4000 and sum(v > 245 for v in ink) > 40000,
          "renderer painted a nonblank black-and-white page")
    key("Escape")
    control("button", "继续阅读")
    key("Escape")
    check(control("button", title, Atspi.StateType.FOCUSED),
          "Back restored focus to the same issue")
    press(title)
    press("本地收藏")
    respond("保存收藏")
    shelf = json.loads((DATA / "Sources/personal/library.json").read_text())
    check(shelf["favorites"][0]["book"]["title"] == "Woodpecker", "public issue appears in local favorites")
    press("下载章节")
    source_focus("选择全部章节", "check box")
    key("space")
    control("check box", "选择全部章节", Atspi.StateType.CHECKED)
    respond("加入队列")
    ctrl("j")
    check(wait(lambda: find("button", "离线阅读 Woodpecker"), "downloaded issue", 30),
          "the public issue completed its chapter download")
    press("清理缓存")
    before = library()["online"]["progress"]
    stop()
    start(disconnected=True)
    ctrl("2")
    press("直接阅读 Woodpecker")
    control("label", "1 / 1")
    time.sleep(3.5)
    check(bytes(shot("OfflineFavorite").get_data()) == data,
          "without network interfaces the favorite reopens the downloaded pixels")
    ctrl("1")
    press("本地漫画")
    press("离线阅读 Woodpecker")
    control("label", "1 / 1")
    time.sleep(3.5)
    check(bytes(shot("OfflineLibrary").get_data()) == data,
          "without network interfaces the local library reopens the same downloaded pixels")
    stop()
    start()
    ctrl("2")
    press("打开 Woodpecker")
    wait(lambda: find("button", "继续阅读"), "online details after reconnecting", 18)
    press("继续阅读")
    wait(lambda: find("label", "1 / 1"), "online progress after reconnecting", 18)
    check(library()["online"]["progress"] == before, "reconnecting preserves online progress")
    ctrl("3")
    press("管理漫画源")
    source_press("xkcd")
    source_press("移除漫画源")
    respond("确认移除")
    stop()
    start(disconnected=True)
    ctrl("j")
    press("离线阅读 Woodpecker")
    control("label", "1 / 1")
    time.sleep(3.5)
    offline = shot("PublicOfflinePage")
    check(bars_match(offline, False) and bytes(offline.get_data()) == data,
          "the offline image matches the original after cache cleanup, source removal and restart")
    stop()


def web_login_review():
    """Use the same helper and arguments as the WebKitGTK login window."""
    import http.server
    import ssl
    import threading

    class Site(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            if self.path == "/signin":
                self.send_header("Set-Cookie", "session=fixture; Secure; HttpOnly; Path=/")
                self.send_header("Set-Cookie", "other=excluded; Secure; HttpOnly; Path=/other")
            self.end_headers()
            self.wfile.write(b"<title>Done</title>")
            if self.path == "/signin":
                self.wfile.write(b"<script>localStorage.setItem('token','accepted');</script>")

    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Site) as site:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(WORK / "local.pem", WORK / "local.key")
        site.socket = context.wrap_socket(site.socket, server_side=True)
        threading.Thread(target=site.serve_forever, daemon=True).start()
        try:
            def confirm(path, cookies, storage):
                url = f"https://127.0.0.1:{site.server_port}/{path}"
                command = ["/usr/bin/python3", "-I", "-B", "-c", BINARY.read_text()]
                with sp.Popen(command, stdin=sp.PIPE, stdout=sp.PIPE) as window:
                    try:
                        window.stdin.write(url.encode())
                        window.stdin.close()
                        control("button", "完成登录", Atspi.StateType.SENSITIVE)
                        press("完成登录")
                        if window.wait(timeout=10):
                            raise RuntimeError("WebKitGTK login helper exited unexpectedly")
                        return json.load(window.stdout) == dict(url=url, title="Done", cookies=cookies, storage=storage)
                    finally:
                        if window.poll() is None:
                            window.terminate()

            check(confirm("signin", "session=fixture", {"token": "accepted"}),
                  "WebKit returns the current URI's HttpOnly cookie and local storage only")
            check(confirm("fresh", "", {}), "a new WebKit login has no state from the previous window")
        finally:
            site.shutdown()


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
        keyboard = sp.Popen(["wtype", "-s", "1200000"])
        count = int(os.environ.get("REVENERA_COLD_STARTS", "0"))
        if WEB_LOGIN:
            web_login_review()
        elif os.environ.get("REVENERA_INSTALLED"):
            installed_review()
        elif os.environ.get("REVENERA_C6_LOCAL_ONLY"):
            fresh_offline_review()
        elif os.environ.get("REVENERA_UPGRADE_NEW"):
            upgrade_review()
        elif os.environ.get("REVENERA_PUBLIC_XKCD"):
            xkcd_review()
        elif os.environ.get("REVENERA_HISTORY_ONLY"):
            chapter_history_review()
        elif os.environ.get("REVENERA_POSITION_ONLY"):
            position_review()
        elif os.environ.get("REVENERA_F8_ONLY"):
            backup_review()
        elif os.environ.get("REVENERA_SETTINGS_ONLY"):
            settings_review()
        elif os.environ.get("REVENERA_PRIVACY_ONLY"):
            privacy_review()
        elif os.environ.get("REVENERA_PDF_ONLY"):
            review()
        elif os.environ.get("REVENERA_NOTIFICATIONS_ONLY"):
            notification_review()
        elif os.environ.get("REVENERA_EXCHANGE_ONLY"):
            exchange_review()
        elif os.environ.get("REVENERA_ARCHIVE_ONLY"):
            archive_review()
        elif os.environ.get("REVENERA_COLLECTION_ONLY"):
            collection_review()
        elif os.environ.get("REVENERA_MIXED_ONLY"):
            mixed_review()
        elif os.environ.get("REVENERA_SEARCH_ONLY"):
            search_review()
        elif os.environ.get("REVENERA_BROWSE_ONLY"):
            browse_review()
        elif os.environ.get("REVENERA_SOURCE_SETTINGS_ONLY"):
            source_settings_review()
        elif os.environ.get("REVENERA_SOURCES_ONLY"):
            source_review()
            DATA.rename(WORK / "source-library")
            source_settings_review()
        elif count > 0:
            cold_starts(count)
        else:
            if not os.environ.get("REVENERA_BATCH_ONLY"):
                if not os.environ.get("REVENERA_LOCAL_ONLY"):
                    review()
                    DATA.rename(WORK / "pdf-library")
                local_review()
                DATA.rename(WORK / "archive-library")
            batch_review()
            if not os.environ.get("REVENERA_BATCH_ONLY") and not os.environ.get("REVENERA_LOCAL_ONLY"):
                DATA.rename(WORK / "batch-library")
                source_review()
                DATA.rename(WORK / "source-library")
                source_settings_review()
                DATA.rename(WORK / "settings-library")
                browse_review()
                DATA.rename(WORK / "browse-library")
                search_review()
                DATA.rename(WORK / "search-library")
                mixed_review()
                DATA.rename(WORK / "mixed-library")
                collection_review()
                DATA.rename(WORK / "collection-library")
                exchange_review()
                DATA.rename(WORK / "exchange-library")
                notification_review()
                DATA.rename(WORK / "notification-library")
                backup_review()
                DATA.rename(WORK / "backup-library")
                position_review()
                DATA.rename(WORK / "position-library")
                chapter_history_review()
                DATA.rename(WORK / "history-library")
                privacy_review()
                DATA.rename(WORK / "lock-library")
                settings_review()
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
