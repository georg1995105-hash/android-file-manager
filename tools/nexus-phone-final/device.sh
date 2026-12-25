#!/usr/bin/env bash
# One fresh disposable phone. Only the exact previously signed APK, no rebuild or OTA.
set -euo pipefail
out=nexus-phone-final-evidence
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
mkdir -p "$out"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
if adb shell pm path "$pkg" | grep -q '^package:'; then
  echo 'Expected clean disposable AVD; data NOT cleared.'
  exit 1
fi
# Final raw evidence survives any Python/native setup failure.
capture_exit() {
  local rc="$?"
  trap - EXIT
  set +e
  adb exec-out screencap -p > "$out/final-raw.png" 2>"$out/final-png-error.txt"
  remote="/data/local/tmp/nexus-final-exit-$$.xml"
  adb shell uiautomator dump "$remote" > "$out/final-xml-command.txt" 2>&1
  adb exec-out cat "$remote" > "$out/final-raw.xml" 2>"$out/final-xml-error.txt"
  adb shell rm -f "$remote"
  adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp|PermissionController|SetupWizard|Keyguard|io.personal.filemanager' > "$out/final-windows.txt"
  adb shell dumpsys activity activities | grep -E 'ResumedActivity|PermissionController|SetupWizard|io.personal.filemanager' > "$out/final-activities.txt"
  adb logcat -d -t 1600 | grep -E 'FATAL EXCEPTION|AndroidRuntime|ANR in|am_crash|am_anr|io.personal.filemanager|PermissionController|SetupWizard|Keyguard' | tail -120 > "$out/final-logcat-tail.txt"
  exit "$rc"
}
trap capture_exit EXIT
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
# System overlay only on the already proven disposable AVD; never on real device.
adb shell cmd overlay enable-exclusive --user 0 --category com.android.internal.systemui.navbar.threebutton
adb shell wm size 1080x2400
adb shell wm density 420
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
sleep 1
{ adb shell wm density; adb shell wm size; adb shell settings get secure navigation_mode; adb shell cmd overlay list --user 0 | grep navbar; } > "$out/initial-avd.txt"
adb install -g "$apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell appops get --uid "$pkg" MANAGE_EXTERNAL_STORAGE > "$out/storage-appop.txt"
grep -q allow "$out/storage-appop.txt"
python3 tools/nexus-phone-final/smoke.py "$out"
