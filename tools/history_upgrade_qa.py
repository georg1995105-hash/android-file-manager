#!/usr/bin/env python3
"""Exercise non-debuggable RELEASE -> RELEASE on an empty emulator using real UI."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from release_signing import PACKAGE, build_tools, inspect, pinned_certificate

TITLE = "release-upgrade-fixture"
BODY = "preserved-note-content-123456"
WINDOW = "/sdcard/Download/pfm-release-window.xml"


def find_node(tree, text):
    # Compose can merge title/body into one accessibility node. Prefer exact labels.
    for partial in (False, True):
        for node in tree.iter("node"):
            values = (node.get("text", ""), node.get("content-desc", ""))
            if any(value == text or (partial and text in value) for value in values):
                bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
                if bounds:
                    left, top, right, bottom = map(int, bounds.groups())
                    if right > left and bottom > top:
                        return (left + right) // 2, (top + bottom) // 2
    return None


def adb(*args):
    result = subprocess.run(["adb", *args], capture_output=True, timeout=90)
    output = result.stdout.decode(errors="replace").strip()
    if result.returncode:
        error = result.stderr.decode(errors="replace").strip()
        raise RuntimeError(f"adb {' '.join(args)} failed ({result.returncode}): {output}\n{error}")
    return output


def defer_verified_update(tree):
    nodes = [n for n in tree.iter("node") if n.get("package")==PACKAGE]
    def positions(label):
        return [find_node(n,label) for n in nodes if label in (n.get("text"),n.get("content-desc"))]
    if not positions("Обновление «Передача»"):
        return False
    later, install = positions("Позже"), positions("Обновить")
    if len(later)!=1 or len(install)!=1 or not later[0] or not install[0] or later==install:
        raise ValueError("Ambiguous update prompt")
    if not any(n.get("text","").startswith("Доступна новая версия") for n in nodes):
        raise ValueError("Unrecognised update prompt")
    print("Verified update prompt on predecessor; selecting Later",flush=True)
    ET.ElementTree(tree).write("focused-proof/deferred-update.xml",encoding="utf-8")
    adb("shell","input","tap",*map(str,later[0]))
    time.sleep(.8)
    return True


def wait_node(text, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            adb("shell", "rm", "-f", WINDOW)
            adb("shell", "uiautomator", "dump", "--compressed", WINDOW)
            tree = ET.fromstring(adb("shell", "cat", WINDOW))
            if defer_verified_update(tree):
                continue
            position = find_node(tree, text)
            if position:
                return position
        except (RuntimeError, ET.ParseError):
            pass
        time.sleep(1)
    raise RuntimeError("Release UI did not show expected fixture element: " + text)


def enter_local_files():
    # Let the old release finish its cold launch before choosing a storage route.
    time.sleep(2)
    try:
        wait_node("Мои файлы", timeout=8)
    except RuntimeError:
        tap("Внутренняя память")
        wait_node("Мои файлы")

def tap(text):
    x, y = wait_node(text)
    adb("shell", "input", "tap", str(x), str(y))


def enter_exact_fixture(label, value):
    tap(label)
    time.sleep(1.2)
    adb("shell", "input", "text", value)
    # Allow pending key events and Compose redraw to settle before reading.
    # Verify the actual field, correcting only a missing prefix/suffix of the
    # synthetic test input (not changing the required persisted value).
    last = None
    for attempt in range(16):
        time.sleep(1.5)
        try:
            adb("shell", "uiautomator", "dump", WINDOW)
            tree = ET.fromstring(adb("shell", "cat", WINDOW))
        except (RuntimeError, ET.ParseError):
            continue
        editable = [n for n in tree.iter("node") if n.get("class") == "android.widget.EditText" and n.get("focused") == "true"]
        if len(editable) != 1:
            continue
        actual = editable[0].get("text", "")
        if actual == value:
            print("PASS exact fixture entry:", label, flush=True)
            return
        if actual != last:
            last = actual
            continue
        if actual and value.startswith(actual):
            remaining = value[len(actual):]
            adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
            time.sleep(.4)
            adb("shell", "input", "text", remaining[:4])
        elif actual and value[1:].startswith(actual):
            adb("shell", "input", "keyevent", "KEYCODE_MOVE_HOME")
            time.sleep(.4)
            adb("shell", "input", "text", value[0])
        else:
            raise RuntimeError("Unexpected fixture input: " + repr(actual))
        last = None
    raise RuntimeError("Could not enter exact fixture: " + value)

def uid():
    output = adb("shell", "pm", "list", "packages", "-U", PACKAGE)
    match = re.search(r"uid:(\d+)", output)
    if not match:
        raise RuntimeError("Cannot determine the release application's UID")
    return match[1]


def launch():
    resolved = adb("shell", "cmd", "package", "resolve-activity", "--brief",
                   "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", PACKAGE)
    component = resolved.splitlines()[-1].strip()
    if not re.fullmatch(re.escape(PACKAGE) + r"/[A-Za-z0-9_.$]+", component):
        raise RuntimeError("Cannot resolve the installed release launcher: " + resolved)
    output = adb("shell", "am", "start", "-W", "-n", component)
    if "Error:" in output or "Exception" in output:
        raise RuntimeError("Release launcher failed: " + output)


def failure_evidence():
    # android-emulator-runner stops the emulator after script failure. Capture here,
    # while it is still alive, and bound every command so diagnostics cannot hang.
    try:
        serial = subprocess.run(["adb", "get-serialno"], capture_output=True, timeout=5)
        if serial.returncode or not serial.stdout.strip().startswith(b"emulator-"):
            return
        qemu = subprocess.run(["adb", "shell", "getprop", "ro.kernel.qemu"], capture_output=True, timeout=5)
        if qemu.returncode or qemu.stdout.strip() != b"1":
            return
    except subprocess.TimeoutExpired:
        return
    for name, args in (
        ("release-emulator.log", ["logcat", "-d", "-t", "400"]),
        ("release-emulator.png", ["exec-out", "screencap", "-p"]),
    ):
        try:
            result = subprocess.run(["adb", *args], capture_output=True, timeout=15)
            if result.returncode == 0:
                Path(name).write_bytes(result.stdout)
        except subprocess.TimeoutExpired:
            pass
    try:
        subprocess.run(["adb", "shell", "uiautomator", "dump", WINDOW], capture_output=True, timeout=15)
        result = subprocess.run(["adb", "shell", "cat", WINDOW], capture_output=True, timeout=10)
        if result.returncode == 0:
            Path("release-emulator.xml").write_bytes(result.stdout)
    except subprocess.TimeoutExpired:
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", required=True)
    parser.add_argument("--next", required=True)
    parser.add_argument("--certificate-file", required=True)
    parser.add_argument("--report", required=True)
    args = parser.parse_args()
    expected = pinned_certificate(args.certificate_file)
    tools = build_tools()
    previous = inspect(Path(args.previous), expected, tools)
    following = inspect(Path(args.next), expected, tools)
    if following["version_code"] <= previous["version_code"]:
        raise ValueError("Upgrade requires a strictly increasing versionCode")
    if not adb("get-serialno").startswith("emulator-") or adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("This disposable-fixture test only runs on an emulator")
    installed = subprocess.run(["adb", "shell", "pm", "path", PACKAGE], capture_output=True, timeout=30)
    if installed.returncode not in (0, 1):
        raise RuntimeError("Cannot check emulator package state")
    if b"package:" in installed.stdout:
        raise RuntimeError("Emulator already has this app; refusing to replace or uninstall it")
    adb("shell", "mkdir", "-p", "/sdcard/Download")
    adb("shell", "svc", "power", "stayon", "true")
    adb("shell", "input", "keyevent", "224")
    adb("shell", "wm", "dismiss-keyguard")
    adb("install", args.previous)
    adb("shell", "appops", "set", "--uid", PACKAGE, "MANAGE_EXTERNAL_STORAGE", "allow")
    launch()
    enter_local_files()
    tap("Заметки")
    tap("Новая заметка")
    enter_exact_fixture("Заголовок", TITLE)
    wait_node(TITLE)
    enter_exact_fixture("Текст заметки", BODY)
    wait_node(BODY)
    wait_node("Сохранено")
    tap("Назад")
    wait_node(TITLE)
    # Prove the exact fixture was persisted by the OLD APK before upgrading.
    tap(TITLE)
    wait_node(TITLE)
    wait_node(BODY)
    wait_node("Сохранено")
    tap("Назад")
    wait_node(TITLE)
    print("PASS predecessor contains exact note title and body", flush=True)
    original_uid = uid()
    adb("shell", "am", "force-stop", PACKAGE)
    adb("install", "-r", args.next)
    if uid() != original_uid:
        raise RuntimeError("Application UID changed during install-r")
    launch()
    enter_local_files()
    tap("Заметки")
    tap(TITLE)
    wait_node(BODY)
    report = {"result": "PASS", "previous": previous, "next": following,
              "same_uid": True, "note_title_preserved": True, "note_body_preserved": True,
              "uninstall_performed": False, "data_clear_performed": False,
              "scope": "empty emulator API " + adb("shell", "getprop", "ro.build.version.sdk") + "; disposable note fixture"}
    Path(args.report).write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        failure_evidence()
        raise
