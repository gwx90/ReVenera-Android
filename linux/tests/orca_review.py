"""Run under orca.sh to verify the text Orca sends to speech output."""
from contextlib import ExitStack
import os
from pathlib import Path
import pty
import select
import subprocess as sp
import sys
import time


binary, work = map(Path, sys.argv[1:])
if (Path.home() != work / "home" or not os.getenv("DISPLAY") or
        not Path("/proc/1/comm").read_text().startswith("dbus-run-sessio")):
    raise SystemExit("Use tests/orca.sh on a private display.")
children = []
partial = b""


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=3)
        except sp.TimeoutExpired:
            process.kill()
            process.wait()


def start(*args):
    process = sp.Popen(args, stdin=sp.DEVNULL)
    children.append(process)
    stack.callback(stop, process)


def wait_for(*targets, startup=False):
    global partial
    end = time.monotonic() + 12
    lines = []
    while time.monotonic() < end:
        for process in children:
            if process.poll() is not None:
                raise RuntimeError(f"{process.args[0]} exited with code {process.returncode}")
        if not select.select([master], [], [], 0.2)[0]:
            continue
        *records, partial = (partial + os.read(master, 65536)).split(b"\n")
        for record in records:
            line = record.decode(errors="replace").strip()
            if startup:
                lines.append(line)
            elif " - SPEECH OUTPUT: " in line:
                lines.append(line.partition(" - SPEECH OUTPUT: ")[2])
        if all(any(text in line for line in lines) for text in targets):
            return
    raise AssertionError(f"Expected {targets}, got {lines[-8:]}")


def press(key, *targets):
    sp.run(["xdotool", "key", key], check=True, timeout=5)
    wait_for(*targets)
    print("PASS", key, *targets, flush=True)


with ExitStack() as stack:
    # Orca buffers regular files. A pseudo-terminal flushes each utterance.
    master, slave = pty.openpty()
    stack.callback(os.close, master)
    stack.callback(os.close, slave)
    start("openbox")
    start("orca", "--disable=speech,sound,braille", "--debug-file", os.ttyname(slave))
    wait_for("ORCA: Starting Atspi main event loop", startup=True)
    start(binary)
    wait_for("ReVenera frame", "自定义首页 button")
    # The grid container and its nested button must not get separate Tab stops.
    for label in ("本地漫画，0 本", "阅读历史，0 本", "追更", "图片收藏"):
        press("Tab", label + " button")
    for label in ("追更", "阅读历史，0 本", "本地漫画，0 本"):
        press("shift+Tab", label + " button")
    press("space", "书库还是空的", "导入漫画 button")
    press("ctrl+comma", "阅读方式 combo box")
    press("Tab", "自动隐藏工具栏 check box checked", "按 Tab 显示")
