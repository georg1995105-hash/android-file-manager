#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
sdk="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$sdk" == 37 ]] || { echo "Expected Android 17 API 37; got $sdk"; exit 1; }
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
# Clean disposable Android17 AVD, exact verified signed release; no build/upgrade duplicate.
adb install -g "$apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
adb shell wm size 1080x2400
adb shell wm density 420
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
sleep 1
python3 tools/nexus-diagnostic/visual.py phone nexus-diagnostic-evidence/phone
