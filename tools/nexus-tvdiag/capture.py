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

    # Capture the actual active window, including a system IME if present.
    # This file name is only used on the freshly verified disposable emulator.
    remote = "/sdcard/nexus-tvdiag-scene.xml"
    xml_path = out / "window.xml"
    for attempt in range(2):
        try:
            cleared = adb("shell", "rm", "-f", remote, timeout=5)
            if cleared.returncode:
                raise ValueError("could not clear our previous diagnostic dump")
            p = adb("shell", "uiautomator", "dump", remote, timeout=18)
            if p.returncode:
                raise ValueError("uiautomator dump: " + p.stderr.decode(errors="replace")[-300:])
            p = adb("pull", remote, str(xml_path), timeout=15)
            if p.returncode:
                raise ValueError("uiautomator pull: " + p.stderr.decode(errors="replace")[-300:])
            root = ET.parse(xml_path).getroot()
            evidence["xml"] = "window.xml"
            evidence["focusedNodes"] = [
                {key: n.get(key, "") for key in ("package", "class", "resource-id", "text",
                                                "content-desc", "bounds", "selected")}
                for n in root.iter("node") if n.get("focused") == "true"
            ][:15]
            break
        except (OSError, ValueError, ET.ParseError, sp.TimeoutExpired) as exc:
            if xml_path.exists():
                xml_path.unlink()
            if attempt == 1:
                errors.append("XML: " + str(exc))
            else:
                time.sleep(.5)
        finally:
            try:
                adb("shell", "rm", "-f", remote, timeout=5)
            except (OSError, sp.TimeoutExpired) as exc:
                errors.append("diagnostic XML cleanup: " + str(exc))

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
