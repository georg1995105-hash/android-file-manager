#!/usr/bin/env bash
# Exact signed TV9 diagnostic only; no build, release, or all-route acceptance.
set -euo pipefail
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
dir=tools/nexus-tvdiag
out=nexus-tvdiag-evidence
mkdir -p "$out"

printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
sdk="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$sdk" == 28 ]] || { echo "Expected real Android TV 9 API 28; got $sdk"; exit 1; }
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
features="$(adb shell pm list features | tr -d '\r')"
grep -Fxq 'feature:android.software.leanback' <<< "$features"
installed="$(adb shell pm path "$pkg" 2>/dev/null || true)"
if grep -q '^package:' <<< "$installed"; then
  echo "Unexpected existing app on the supposedly clean disposable AVD; no data cleared."
  exit 1
fi

# Same fresh-install and screen geometry as the existing TV9 acceptance.
# API 28 has runtime storage permissions, not MANAGE_EXTERNAL_STORAGE.
adb install -g "$apk"
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell wm size 1920x1080
adb shell wm density 240
sleep 1

# Separate cases retain their own actual evidence, including intermediate failed UI.
# Do not hide a failure, and do not let an earlier case prevent the other evidence.
links_rc=0
links_capture_rc=0
extras_rc=0
extras_capture_rc=0
primary_before_rc=0
primary_links_rc=0

python3 "$dir/primary_tv.py" "$out/primary" main || primary_before_rc=$?
python3 "$dir/tv_links_probe.py" "$out/links" || links_rc=$?
python3 "$dir/capture.py" "$out/post-links" || links_capture_rc=$?
python3 "$dir/primary_tv.py" "$out/primary" links || primary_links_rc=$?

python3 "$dir/extra_probe.py" "$out/files-search" || extras_rc=$?
python3 "$dir/capture.py" "$out/post-files-search" || extras_capture_rc=$?

proof_rc=0
python3 - "$out/diagnostic-run.json" "$links_rc" "$links_capture_rc" "$extras_rc" "$extras_capture_rc" "$primary_before_rc" "$primary_links_rc" <<'PY' || proof_rc=$?
import hashlib, json, os, sys
from pathlib import Path
out, links, links_capture, extras, extras_capture, primary_before, primary_links = sys.argv[1:]
data = {
    "diagnosticOnly": True,
    "sourceSha": os.environ["NEXUS_SOURCE_SHA"],
    "apkSha256": os.environ["NEXUS_APK_SHA"],
    "buildRun": os.environ["NEXUS_BUILD_RUN"],
    "artifactId": os.environ["NEXUS_ARTIFACT_ID"],
    "harnessSha": os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],
    "deviceType": "Android TV emulator",
    "api": 28,
    "probeExitCodes": {"links": int(links), "filesAndSearch": int(extras),
                       "primaryBeforeLinks": int(primary_before), "primaryAfterLinks": int(primary_links)},
    "postCaptureExitCodes": {"links": int(links_capture), "filesAndSearch": int(extras_capture)},
}
proof_errors = []
for role, required in (("links", ("links_view",)),
                       ("files-search", ("extra_fixture_install", "extra_file_actions", "extra_search")),
                       ("primary", ("primary_storage", "primary_transfer", "primary_settings", "primary_links"))):
    try:
        manifest = json.loads((Path(out).parent / role / "manifest.json").read_text())
        if (manifest.get("diagnosticOnly") is not True or
                manifest.get("sourceSha") != data["sourceSha"] or
                manifest.get("apkSha256") != data["apkSha256"]):
            raise ValueError("wrong or missing exact diagnostic identity")
        events = manifest["checks"]
        for name in required:
            found = [e for e in events if e.get("check") == name]
            if len(found) != 1 or found[0].get("status") != "pass":
                raise ValueError("required case not proven: " + name)
        if any(e.get("status") == "fail" for e in events):
            raise ValueError("actual check failure")
        if not manifest.get("screens"):
            raise ValueError("no actual screen evidence")
        if role=="primary":
            required_screens={"primary-storage","primary-transfer","primary-settings","primary-links","primary-focus-before-transfer"}
            frames={row["name"]:row for row in manifest["screens"]}
            for name in sorted(required_screens):
                row=frames[name]
                frame=(Path(out).parent / role / row["file"]).read_bytes()
                if (row["width"],row["height"])!=(1920,1080) or not frame.startswith(b"\x89PNG\r\n\x1a\n") or hashlib.sha256(frame).hexdigest()!=row["sha256"]:
                    raise ValueError("bad actual frame: "+name)
            scene_proof=manifest["primaryProof"]
            if manifest.get("harnessSha")!=data["harnessSha"] or set(scene_proof)!={"STORAGE","TRANSFER","LINKS","SETTINGS"}:
                raise ValueError("missing exact primary scene identity")
            for key, scene in scene_proof.items():
                if scene["focusedTab"]!=key or scene["selectedTab"]!=key or len(scene["tabBounds"])!=4:
                    raise ValueError("missing actual D-pad focused/selected tab evidence")
                if not (Path(out).parent / role / scene["focusHierarchy"]).is_file():
                    raise ValueError("missing live focus hierarchy")
            if not scene_proof["TRANSFER"].get("visibleUrlMatch") or scene_proof["TRANSFER"].get("liveHttpStatus")!=200 or not scene_proof["LINKS"].get("savedCardCount"):
                raise ValueError("missing decoded live transfer address or actual saved link")
            if scene_proof["TRANSFER"].get("focusPngSha256")!=frames["primary-focus-before-transfer"]["sha256"]:
                raise ValueError("missing actual focus frame")
    except (OSError, ValueError, TypeError, KeyError) as err:
        proof_errors.append(f"{role}: {err}")
data["proofErrors"] = proof_errors
Path(out).write_text(json.dumps(data, indent=2) + "\n")
for err in proof_errors:
    print(err)
raise SystemExit(1 if proof_errors else 0)
PY
if (( links_rc || links_capture_rc || extras_rc || extras_capture_rc || primary_before_rc || primary_links_rc || proof_rc )); then
  echo "At least one TV diagnostic probe or required actual capture failed; retain evidence, do not report acceptance."
  exit 1
fi
echo "Exact TV9 diagnostic cases, four real primary scenes and D-pad focus passed; NOT a release gate."
