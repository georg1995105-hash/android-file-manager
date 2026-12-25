#!/usr/bin/env python3
"""Run only TV separate file overflow Rename→Cancel and actual search entry/result."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess as sp
import sys


def load_visual(out):
    sibling = Path(__file__).with_name("visual.py")
    # The sibling is the exact staged, import-safe visual helper, not the normal gate.
    spec = importlib.util.spec_from_file_location("nexus_tv_diagnostic_visual", sibling)
    if spec is None or spec.loader is None:
        raise RuntimeError("Visual helper unavailable")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = mod
    previous = sys.argv[:]
    try:
        sys.argv = [str(sibling), "tv", str(out)]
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


def main(out):
    serial = sp.run(["adb", "get-serialno"], capture_output=True, check=True, timeout=5).stdout.decode().strip()
    if not (serial.startswith("emulator-") and prop("getprop", "ro.build.version.sdk") == "28"
            and "1" in (prop("getprop", "ro.kernel.qemu"), prop("getprop", "ro.boot.qemu"))):
        raise SystemExit("Refusing diagnostic outside the disposable API28 emulator")
    out.mkdir(parents=True, exist_ok=True)
    required = ("extra_fixture_install", "extra_file_actions", "extra_search")
    mod = None
    runner_errors = []
    try:
        mod = load_visual(out)
        from extra_routes import run_extra_routes
        # Both requested cases use normal D-pad navigation and test-owned text fixture.
        run_extra_routes(vars(mod), diagnostic_tv=True)
    except (Exception, SystemExit) as exc:
        runner_errors.append(f"{type(exc).__name__}: {exc}")
    events = list(getattr(mod, "events", []))
    images = list(getattr(mod, "images", []))
    issues = list(getattr(mod, "issues", []))
    # Do not mark a skipped/missing case as pass, and preserve the original failure receipts.
    for name in required:
        matches = [e for e in events if e.get("check") == name]
        if len(matches) != 1 or matches[0].get("status") != "pass":
            runner_errors.append(f"Required diagnostic case not proven: {name}")
    if any(e.get("status") == "fail" for e in events):
        runner_errors.append("One or more actual route checks failed")
    manifest = {
        "diagnosticOnly": True,
        "device": "tv",
        "deviceType": "Android TV emulator",
        "api": prop("getprop", "ro.build.version.sdk"),
        "model": prop("getprop", "ro.product.model"),
        "size": prop("wm", "size"),
        "density": prop("wm", "density"),
        "sourceSha": os.environ["NEXUS_SOURCE_SHA"],
        "apkSha256": os.environ["NEXUS_APK_SHA"],
        "harnessSha": os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],
        "checks": events,
        "screens": images,
        "limitations": issues,
        "runnerErrors": runner_errors,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    for err in runner_errors:
        print(err)
    return 1 if runner_errors else 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: extra_probe.py OUTPUT_DIR")
    raise SystemExit(main(Path(sys.argv[1])))
