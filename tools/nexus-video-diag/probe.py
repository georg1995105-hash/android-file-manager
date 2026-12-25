#!/usr/bin/env python3
"""Single video route on the exact signed candidate; never standard acceptance."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import xml.etree.ElementTree as ET


def load_visual(role, out):
    sibling = Path(__file__).with_name("visual.py")
    spec = importlib.util.spec_from_file_location("nexus_video_diagnostic_visual", sibling)
    if spec is None or spec.loader is None:
        raise RuntimeError("Visual helper unavailable")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = mod
    previous = sys.argv[:]
    try:
        sys.argv = [str(sibling), role, str(out)]
        spec.loader.exec_module(mod)
    finally:
        sys.argv = previous
    return mod


def prop(*args):
    try:
        p = sp.run(["adb", "shell", *args], stdout=sp.PIPE, stderr=sp.PIPE,
                   check=False, timeout=8)
        return p.stdout.decode(errors="replace").strip() if p.returncode == 0 else None
    except (OSError, sp.TimeoutExpired):
        return None


def main(role, out):
    expected_api = "37" if role == "phone" else "35"
    serial = sp.run(["adb", "get-serialno"], capture_output=True, check=True, timeout=5).stdout.decode().strip()
    if not (serial.startswith("emulator-") and prop("getprop", "ro.build.version.sdk") == expected_api
            and "1" in (prop("getprop", "ro.kernel.qemu"), prop("getprop", "ro.boot.qemu"))):
        raise SystemExit("Refusing diagnostic outside the requested disposable emulator")
    out.mkdir(parents=True, exist_ok=True)
    required = ("extra_fixture_install", "video-fixture-sha256", "extra_video_viewer")
    mod = None
    runner_errors = []
    try:
        fixture = Path(__file__).with_name("fixtures") / "silent-h264.mp4"
        data = fixture.read_bytes()
        if len(data) != 1647 or hashlib.sha256(data).hexdigest() != "852a3cb539be4a840e78dd0cd069958744464b16c294eb98d0ad317e8bd52345":
            raise ValueError("Pinned video-only fixture missing or changed")
        mod = load_visual(role, out)
        from extra_routes import run_extra_routes
        run_extra_routes(vars(mod), diagnostic_video=True)
    except (Exception, SystemExit) as exc:
        runner_errors.append(f"{type(exc).__name__}: {exc}")
    events = list(getattr(mod, "events", []))
    images = list(getattr(mod, "images", []))
    issues = list(getattr(mod, "issues", []))
    for name in required:
        matches = [e for e in events if e.get("check") == name]
        if len(matches) != 1 or matches[0].get("status") != "pass":
            runner_errors.append(f"Required diagnostic case not proven: {name}")
    if any(e.get("status") == "fail" for e in events):
        runner_errors.append("One or more actual route checks failed")
    names = {x.get("name") for x in images}
    for name in ("video-source-before", "extra-video-viewer", "video-source-after"):
        if name not in names:
            runner_errors.append("Missing actual screen evidence: " + name)
    actual = None
    try:
        actual = json.loads((out / "extra-video-viewer-actual-state.json").read_text())
        if (actual.get("titleVisibleInPng") is not True or actual.get("pinnedVideoFrameVisible") is not True
                or actual.get("nativeControlVisibleInPng") is not True
                or "0:02" not in actual.get("timeline", []) or not actual.get("fixture", "").endswith("-silent.mp4")):
            raise ValueError("Missing real title, decoded silent frame or positive two-second timeline")
        timing = actual.get("pairTimingMs", {})
        if (timing.get("overlap") is not True or timing["pngStart"] > timing["xmlEnd"]
                or timing["pngEnd"] < timing["xmlStart"]):
            raise ValueError("No verified temporally overlapping PNG/XML pair")
        controls = [label for node in ET.parse(out / "extra-video-viewer.xml").getroot().iter("node")
                    if node.get("package") == "io.personal.filemanager"
                    for label in (node.get("text"), node.get("content-desc"))
                    if label in ("Пауза", "Воспроизвести")]
        if not controls or actual.get("nativePlayerControl") not in controls:
            raise ValueError("Actual native Play/Pause control not proven")
        actual["nativePlayerControlsObserved"] = controls
        for name in ("video-source-before", "extra-video-viewer", "video-source-after"):
            png = out / (name + ".png")
            xml = out / (name + ".xml")
            if not png.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Not an actual PNG: " + name)
            ET.parse(xml)
    except (OSError, ValueError, TypeError, ET.ParseError) as err:
        runner_errors.append(str(err))
    manifest = {
        "diagnosticOnly": True,
        "officialAcceptance": False,
        "scope": ["pinned-silent-video", "actual-video-viewer", "back-to-source-folder"],
        "device": role,
        "deviceType": "Android emulator",
        "api": prop("getprop", "ro.build.version.sdk"),
        "model": prop("getprop", "ro.product.model"),
        "size": prop("wm", "size"),
        "density": prop("wm", "density"),
        "sourceSha": os.environ["NEXUS_SOURCE_SHA"],
        "apkSha256": os.environ["NEXUS_APK_SHA"],
        "artifactId": int(os.environ["NEXUS_ARTIFACT_ID"]),
        "artifactRunId": int(os.environ["NEXUS_BUILD_RUN"]),
        "harnessSha": os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],
        "checks": events,
        "screens": images,
        "mediaActualState": actual,
        "limitations": issues,
        "runnerErrors": runner_errors,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    for event in events:
        print(event)
    for err in runner_errors:
        print(err)
    return 1 if runner_errors else 0


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("phone", "tablet-landscape", "tablet-portrait"):
        raise SystemExit("usage: probe.py phone|tablet-landscape|tablet-portrait OUTPUT_DIR")
    raise SystemExit(main(sys.argv[1], Path(sys.argv[2])))
