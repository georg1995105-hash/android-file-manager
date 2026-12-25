#!/usr/bin/env bash
# Exact signed video-only diagnostic; no build/upgrade/TV/full acceptance.
set -euo pipefail
role=$1
case "$role" in phone|tablet) ;; *) exit 2;; esac
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
dir=tools/nexus-video-diag
out=nexus-video-diag-evidence
mkdir -p "$out"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
sdk="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
case "$role:$sdk" in phone:37|tablet:35) ;; *) echo "Unexpected Android API: $role:$sdk"; exit 1;; esac
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
installed="$(adb shell pm path "$pkg" 2>/dev/null || true)"
if grep -q '^package:' <<< "$installed"; then
  echo "Unexpected existing app on fresh diagnostic AVD; no data cleared."
  exit 1
fi

if [[ "$role" == tablet ]]; then
  python3 "$dir/avd_startup.py" prepare landscape "$out/tablet-startup-diagnostics/before-install"
fi
adb install -g "$apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
if [[ "$role" == phone ]]; then
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard || true
  adb shell wm size 1080x2400
  adb shell wm density 420
  adb shell settings put system accelerometer_rotation 0
  adb shell settings put system user_rotation 0
  sleep 1
  python3 "$dir/probe.py" phone "$out/phone"
else
  failed=0
  for orientation in landscape portrait; do
    layout="tablet-$orientation"
    # Exact corrected preflight: verifies boot/user, interactive/keyguard-free,
    # configured geometry/rotation, then real launch and app foreground.
    if ! python3 "$dir/avd_startup.py" launch "$orientation" "$out/tablet-startup-diagnostics/$layout"; then
      failed=1
      echo "::error::Actual tablet startup failed for $layout; independent evidence retained"
      continue
    fi
    python3 "$dir/probe.py" "$layout" "$out/$layout" || failed=1
  done
  exit "$failed"
fi
