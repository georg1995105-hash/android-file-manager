#!/usr/bin/env python3
"""Actual post-probe snapshot on the isolated TV emulator; never invent evidence."""
import json
from pathlib import Path
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args, timeout=20):
    return sp.run(["adb", *args], stdout=sp.PIPE, stderr=sp.PIPE,
                  check=False, timeout=timeout)


def filtered(args, patterns):
    try:
        p = adb(*args)
        if p.returncode:
            return {"error": p.stderr.decode(errors="replace")[-500:]}
        lines = [line.strip() for line in p.stdout.decode(errors="replace").splitlines()
                 if any(re.search(pat, line, re.I) for pat in patterns)]
        return lines[:35]
    except (OSError, sp.TimeoutExpired) as exc:
        return {"error": str(exc)}


def snapshot(out):
    serial = adb("get-serialno", timeout=5).stdout.decode(errors="replace").strip()
    sdk = adb("shell", "getprop", "ro.build.version.sdk", timeout=5).stdout.decode().strip()
    qemu = [adb("shell", "getprop", key, timeout=5).stdout.decode().strip()
            for key in ("ro.kernel.qemu", "ro.boot.qemu")]
    if not (serial.startswith("emulator-") and sdk == "28" and "1" in qemu):
        raise SystemExit("Refusing capture outside the disposable API28 emulator")
    out.mkdir(parents=True, exist_ok=True)
    evidence = {}
    errors = []
    try:
        png = adb("exec-out", "screencap", "-p", timeout=25)
        if png.returncode or not png.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
            raise ValueError("adb did not return an actual PNG")
        (out / "screen.png").write_bytes(png.stdout)
        evidence["png"] = "screen.png"
    except (OSError, ValueError, sp.TimeoutExpired) as exc:
        errors.append("PNG: " + str(exc))

    # Blink-safe, same fresh & nonce-bound Android hierarchy as the three test cases.
    # Preserve the IME and foreground evidence separately below via dumpsys.
    try:
        from tv_window_dump import read_windows
        root = read_windows()
        if root.tag != "hierarchy" or root.find(".//node") is None:
            raise ValueError("Missing live application hierarchy on TV")
        ET.ElementTree(root).write(out / "window.xml", encoding="utf-8", xml_declaration=True)
        evidence["xml"] = "window.xml"
        evidence["focusedNodes"] = [
            {key: n.get(key, "") for key in ("package", "class", "resource-id", "text",
                                            "content-desc", "bounds", "selected")}
            for n in root.iter("node") if n.get("focused") == "true"
        ][:15]
    except (OSError, ValueError, RuntimeError, AssertionError, sp.SubprocessError) as exc:
        errors.append("XML: " + str(exc))

    evidence["windowFocus"] = filtered(("shell", "dumpsys", "window", "windows"),
                                     (r"mCurrentFocus", r"mFocusedApp", r"mInputMethodWindow",
                                      r"mInputMethodTarget", r"mImeTarget", r"mImeControlTarget"))
    evidence["resumedActivity"] = filtered(("shell", "dumpsys", "activity", "activities"),
                                          (r"mResumedActivity", r"topResumedActivity"))
    evidence["inputMethod"] = filtered(("shell", "dumpsys", "input_method"),
                                       (r"mCurMethodId", r"mInputShown", r"mShowRequested",
                                        r"mServedView", r"mInputViewShown", r"mCurFocusedWindow"))
    evidence["captureErrors"] = errors
    (out / "focus.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
    print("Actual TV capture", out.name, "PNG", "png" in evidence,
          "XML", "xml" in evidence, "errors", len(errors))
    return 1 if errors else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: capture.py OUTPUT_DIR")
    raise SystemExit(snapshot(Path(sys.argv[1])))
