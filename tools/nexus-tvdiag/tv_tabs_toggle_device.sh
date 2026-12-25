#!/usr/bin/env bash
# Exact signed TV9 diagnostic only; no build, release, or all-route acceptance.
set -euo pipefail
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
dir=tools/nexus-tvdiag
out=nexus-tv9-tabs-toggle-evidence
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

# No deep cases, seeded data, transfer start, native editor, or phone/tablet jobs.
python3 "$dir/tv_tabs_toggle_smoke.py" "$out"
