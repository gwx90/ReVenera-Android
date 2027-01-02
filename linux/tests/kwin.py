"""Use KWin under Xvfb as a nested Wayland compositor and an X11 window manager."""
import os
from pathlib import Path
import subprocess as sp
import time

import cairo
import wayland as ui

BACKEND = os.environ["GDK_BACKEND"]
REPORT = ui.REPORT / ("KWin-" + BACKEND)
REPORT.mkdir(exist_ok=True)
ui.LOG = REPORT / "reader.log"


def xdo(*args):
    sp.run(["xdotool", *args], check=True, timeout=5)


def key(name):
    xdo("key", "--clearmodifiers", name)
    time.sleep(0.25)


def snapshot(name):
    dest = REPORT / (name + ".png")
    sp.run(["import", "-window", "root", str(dest)], timeout=6, check=True)
    return cairo.ImageSurface.create_from_png(str(dest))


def exercise():
    ui.make(ui.DATA / "Books")
    ui.start()
    if BACKEND == "wayland":
        tree = sp.check_output(["xwininfo", "-root", "-tree"], text=True)
        window = next(line.split()[0] for line in tree.splitlines() if "Wayland Compositor" in line)
        xdo("windowfocus", window)
    else:
        # KWin activates the main window. GTK also owns a hidden application window.
        # _NET_ACTIVE_WINDOW can be unset until KWin finishes mapping the frame.
        ui.wait(lambda: b"ReVenera" in sp.run(
            ["xdotool", "getactivewindow", "getwindowname"],
            stdout=sp.PIPE, stderr=sp.DEVNULL, timeout=3).stdout, "active KWin window")
    ui.control("button", "打开 远行")
    snapshot("Library")
    key("ctrl+o")
    ui.control("dialog", "导入漫画")
    key("Escape")
    ui.wait(lambda: not ui.find("dialog", "导入漫画"), "cancel file picker")
    ui.press("打开 远行")
    ui.press("开始阅读")
    ui.control("label", "1 / 2")
    key("Right")
    ui.control("label", "2 / 2")
    xdo("mousemove", "600", "414")
    key("F11")
    ui.control("button", "退出全屏")
    # KWin may generate synthetic motion on every frame of the hide animation.
    # Sample well after the animation to catch an accidental reveal loop.
    time.sleep(4)
    hidden = snapshot("Reading")
    ui.check(ui.bars_match(hidden, False), BACKEND + " hides controls with a stationary pointer")
    ui.check(bytes(hidden.get_data()).count(bytes.fromhex("93eaffff")) > 1500,
             BACKEND + " displays the actual second page")
    xdo("mousemove", "720", "412")
    ui.wait(lambda: ui.bars_match(snapshot("Motion")), "motion reveals both bars", seconds=1.6)
    time.sleep(0.35)
    ui.check(ui.bars_match(snapshot("Motion")), BACKEND + " restores controls on motion")
    # Capturing two Xvfb frames can outlast the idle timer on a busy host.
    # Move to the click point immediately before clicking so controls are up.
    xdo("mousemove", "724", "414", "sleep", "0.15", "click", "1")
    # Allow the compositor to finish the transition, but fail before the idle timeout.
    ui.wait(lambda: ui.bars_match(snapshot("Click"), False), "click hides both bars", seconds=1.6)
    time.sleep(0.3)
    ui.check(ui.bars_match(snapshot("Click"), False), BACKEND + " toggles controls on click")
    key("Escape")
    ui.control("button", "全屏")
    key("Escape")
    ui.control("button", "继续阅读 · 第 2 页")
    key("ctrl+comma")
    ui.control("check box", "自动隐藏工具栏")
    ui.press("减少动态效果", "check box")
    ui.press("保存")
    ui.control("button", "继续阅读 · 第 2 页")
    ui.check(ui.library()["profile"]["reduce_motion"], BACKEND + " saves device motion preferences")
    key("ctrl+comma")
    ui.press("恢复默认")
    ui.press("保存")
    ui.control("button", "继续阅读 · 第 2 页")
    ui.check(not ui.library()["profile"]["reduce_motion"], BACKEND + " clears the saved override")
    key("ctrl+3")
    ui.press("管理漫画源")
    # KWin provides input through Xvfb, including on the nested Wayland seat.
    row = ui.control("list item", "从文件导入")
    for _ in range(28):
        row.clear_cache()
        if row.get_state_set().contains(ui.Atspi.StateType.FOCUSED):
            break
        key("Tab")
    key("Return")
    ui.control("dialog", "导入漫画源")
    time.sleep(0.5)
    key("ctrl+l")
    fixture = Path(__file__).resolve().parents[2] / "protocol/source/v1/browse.js"
    key("ctrl+a")
    xdo("type", "--clearmodifiers", "--delay", "2", str(fixture))
    # X11 can append a directory completion after the current insertion point.
    time.sleep(0.4)
    key("shift+End")
    key("Delete")
    key("Return")
    ui.respond("确认安装")
    ui.control("list item", "云帆")
    key("ctrl+4")
    ui.press("打开 风眼，云帆")
    ui.control("list item", "启程")
    snapshot("Browse")
    ui.press("开始阅读")
    ui.control("label", "1 / 2")
    ui.control("button", "章节与阅读方式", ui.Atspi.StateType.SENSITIVE)
    # Chapter shortcuts stay in the current online volume. Choose the next
    # volume explicitly using the native picker, as in the Sway regression.
    key("bracketright")
    ui.check(ui.control("label", "上卷 · 启程"), BACKEND + " chapter shortcut stays within the volume")
    key("g")
    ui.control("alert", "章节与阅读方式")
    key("Tab")
    ui.control("combo box", "章节", ui.Atspi.StateType.FOCUSED)
    key("space")
    key("Home")
    key("Down")
    key("Return")
    ui.respond("应用")
    ui.control("label", "下卷 · 归途")
    ui.control("button", "下一页", ui.Atspi.StateType.SENSITIVE)
    key("Right")
    ui.control("label", "2 / 2")
    snapshot("BrowseReader")
    key("Escape")
    ui.check(ui.control("label", "下卷 · 归途 · 第 2 页"), BACKEND + " source category, chapter and progress")
    ui.press("本地收藏")
    ui.respond("保存收藏")
    key("ctrl+2")
    ui.check(ui.control("button", "直接阅读 风眼"), BACKEND + " saved the online favorite")
    ui.press("打开 风眼")
    ui.press("下载章节")
    ui.control("alert", "下载章节")
    for _ in range(8):
        if ui.find("check box", "选择全部章节", ui.Atspi.StateType.FOCUSED):
            break
        key("Tab")
    key("space")
    ui.control("check box", "选择全部章节", ui.Atspi.StateType.CHECKED)
    ui.respond("加入队列")
    key("ctrl+j")
    ui.control("button", "离线阅读 风眼 · 上卷")
    ui.press("离线阅读 风眼 · 下卷")
    ui.control("label", "下卷 · 归途")
    ui.check(ui.control("label", "2 / 2"), BACKEND + " multi-select and open the second volume offline")
    key("ctrl+comma")
    row = ui.control("list item", "备份与同步")
    for _ in range(30):
        row.clear_cache()
        if row.get_state_set().contains(ui.Atspi.StateType.FOCUSED):
            break
        key("Tab")
    key("Return")
    ui.check(ui.control("list item", "导出书库备份") and ui.control("list item", "上传到 WebDAV"),
             BACKEND + " exposes portable backup and WebDAV actions")
    snapshot("Backup")
    key("Escape")
    ui.wait(lambda: not ui.find("list item", "导出书库备份"), "backup dialog closed")
    key("ctrl+q")
    ui.check(ui.process.wait(timeout=7) == 0, BACKEND + " clean application exit")
    ui.check(not any(term in ui.LOG.read_text() for term in ("CRITICAL", "WARNING", "panicked")),
             BACKEND + " no GTK or rendering warnings")


def main():
    ui.LOG.write_text("")
    if BACKEND == "wayland":
        command = ["kwin_wayland", "--x11-display", os.environ["DISPLAY"], "--width", "1280",
                   "--height", "900", "--no-lockscreen", "--no-global-shortcuts",
                   "--socket", "rv-wayland"]
    else:
        command = ["kwin_x11"]
    with (REPORT / "compositor.log").open("wb") as log:
        wm = sp.Popen(command, stdout=log, stderr=log)
    try:
        if BACKEND == "wayland":
            ui.wait(lambda: (ui.RUN / "rv-wayland").is_socket(), "KWin Wayland socket")
            os.environ["WAYLAND_DISPLAY"] = "rv-wayland"
        else:
            ui.wait(lambda: b"window id" in sp.check_output(
                ["xprop", "-root", "_NET_SUPPORTING_WM_CHECK"]), "KWin window manager")
        if wm.poll() is not None:
            raise RuntimeError("KWin stopped before the review")
        exercise()
    except Exception:
        snapshot("Failure")
        raise
    finally:
        for child in (ui.process, wm):
            if child and child.poll() is None:
                child.terminate()
                child.wait(timeout=8)


if __name__ == "__main__":
    main()
