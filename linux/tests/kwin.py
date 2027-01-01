"""Use KWin under Xvfb as a nested Wayland compositor and an X11 window manager."""
import os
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
    key("Escape")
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
