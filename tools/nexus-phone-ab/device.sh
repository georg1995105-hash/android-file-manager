#!/usr/bin/env bash
# Exact old/new signed APK on one clean disposable emulator, never production OTA.
set -euo pipefail
out=nexus-phone-ab-evidence
pkg=io.personal.filemanager
old="$RUNNER_TEMP/nexus-old.apk"
new="$RUNNER_TEMP/nexus-signed.apk"
mkdir -p "$out/old" "$out/new"
printf '%s  %s\n' "$OLD_APK_SHA" "$old" | sha256sum -c -
printf '%s  %s\n' "$NEXUS_APK_SHA" "$new" | sha256sum -c -
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
if adb shell pm path "$pkg" | grep -q '^package:'; then
  echo 'Expected clean disposable AVD; data NOT cleared.'
  exit 1
fi
adb install -g "$old"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell wm size 1080x2400
adb shell wm density 420
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
sleep 1
# Persist actual setup even if a fixture or later precondition fails.
{ adb shell wm density; adb shell wm size; adb shell settings get system user_rotation; adb shell getprop ro.build.version.sdk; } > "$out/initial-avd-geometry.txt"
first_install() {
  adb shell dumpsys package "$pkg" | tr -d '\r' | awk '/firstInstallTime=/ && !seen { sub(/^[ ]*/,""); print; seen=1 }'
}
install_before="$(first_install)"
test -n "$install_before"
# Exact old signed APK installed BEFORE fixtures; create once and never recreate.
NEXUS_SOURCE_SHA="$OLD_SOURCE_SHA" NEXUS_APK_SHA="$OLD_APK_SHA" \
 python3 tools/nexus-phone-ab/smoke.py "$out/old" fixtures unused
old_rc=0
NEXUS_SOURCE_SHA="$OLD_SOURCE_SHA" NEXUS_APK_SHA="$OLD_APK_SHA" \
 python3 tools/nexus-phone-ab/smoke.py "$out/old" old unused || old_rc=$?
test -s "$out/old/manifest.json"
test -s "$out/old/diagnostic-phase.json"
adb install -r -g "$new"
install_after="$(first_install)"
[[ "$install_before" == "$install_after" ]] || { echo "Install provenance changed; cannot claim in-place"; exit 1; }
adb shell appops get "$pkg" MANAGE_EXTERNAL_STORAGE > "$out/storage-appop-after-upgrade.txt"
grep -q allow "$out/storage-appop-after-upgrade.txt"
new_rc=0
python3 tools/nexus-phone-ab/smoke.py "$out/new" new unused || new_rc=$?
test -s "$out/new/manifest.json"
test -s "$out/new/diagnostic-phase.json"
python3 - "$out" "$install_before" "$install_after" "$old_rc" "$new_rc" <<'PY'
import os,json,sys
from pathlib import Path
out,before,after,old_rc,new_rc=sys.argv[1:]
out=Path(out)
a=json.loads((out/"old/diagnostic-phase.json").read_text())
b=json.loads((out/"new/diagnostic-phase.json").read_text())
assert a["source"]==os.environ["OLD_SOURCE_SHA"] and a["apk"]==os.environ["OLD_APK_SHA"]
assert b["source"]==os.environ["NEXUS_SOURCE_SHA"] and b["apk"]==os.environ["NEXUS_APK_SHA"]
assert a["sameFixtureSHA"]==b["sameFixtureSHA"] and a["actualVolume"]==b["actualVolume"]
ma,mb=(json.loads((out/p/"manifest.json").read_text()) for p in ("old","new"))
required={"selected_test","short_swipe","slow_and_reverse","clickable_swipe","guard_gestures","nested_guard","volume_route"}
for m in (ma,mb):
 assert m["diagnosticOnly"] and required=={x["check"] for x in m["checks"]}
 assert m["screens"] and m["api"]=="35"
proof={"diagnosticOnly":True,"harnessSha":os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],"sameFirstInstallTime":before==after,"sameFixtures":True,"installationCommand":"adb install -r -g","observedOldExit":int(old_rc),"observedNewExit":int(new_rc),"old":ma["checks"],"new":mb["checks"]}
(out/"ab-proof.json").write_text(json.dumps(proof,ensure_ascii=False,indent=2))
if int(new_rc) or any(x["status"]!="pass" for x in mb["checks"]):raise SystemExit("new exact signed APK still failed addressed runtime check")
PY
