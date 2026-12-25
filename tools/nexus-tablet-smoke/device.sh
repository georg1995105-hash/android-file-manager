#!/usr/bin/env bash
# No accepted gate modification, no product source changes, no rebuild.
set -euo pipefail
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
out=nexus-tablet-filled-evidence
mkdir -p "$out"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
if adb shell pm path "$pkg" | grep -q '^package:'; then
  echo 'Expected a clean disposable AVD; no data cleared.'
  exit 1
fi
adb install -g "$apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
# Portrait AVD axes, then rotate into the real owner's pixel aspect/approximate density.
adb shell wm size 800x1280
adb shell wm density 200
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
sleep 1
python3 tools/nexus-tablet-smoke/smoke.py "$out"
