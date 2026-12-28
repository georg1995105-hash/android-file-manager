#!/usr/bin/env bash
set -euo pipefail
role=$1; pkg=io.personal.filemanager
apk="$RUNNER_TEMP/exact-integrated/app-universal-debug.apk"
testapk="$RUNNER_TEMP/exact-integrated/app-debug-androidTest.apk"
proof="$GITHUB_WORKSPACE/handheld-evidence";mkdir -p "$proof"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
if [[ "$role" == tablet ]];then
 python3 tools/nexus-qa/avd_startup.py prepare landscape "$proof/before-install"
fi
adb install -g "$apk";adb install "$testapk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
if [[ "$role" == phone ]];then
 adb shell wm size 1080x2400;adb shell wm density 420
 adb shell settings put system accelerometer_rotation 0
 adb shell settings put system user_rotation 0
fi
adb shell dumpsys package "$pkg" | grep -m1 versionCode= | tee "$proof/package.txt"
grep -q versionCode=78 "$proof/package.txt"
run_role() {
 local target="$1"
 mkdir -p "$proof/$target"
 adb shell wm size > "$proof/$target/device.txt";adb shell wm density >> "$proof/$target/device.txt"
 adb logcat -c
 rc=0
 timeout 280 adb shell am instrument -w -r -e role "$target" -e class "$pkg.TransferV78HandheldTest#pickerToActualReceiverThenSecondFile" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" >"$proof/$target/test.log" 2>&1 || rc=$?
 cat "$proof/$target/test.log"
 adb logcat -d -s V78_HANDHELD:I AndroidRuntime:E > "$proof/$target/android.log" || true
 adb shell dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' > "$proof/$target/focus.txt" || true
 adb exec-out screencap -p > "$proof/$target/last.png" || true
 adb pull "/sdcard/Android/data/$pkg/files/handheld-proof/." "$proof/$target/" || true
 test "$rc" = 0
 grep -Fq 'OK (1 test)' "$proof/$target/test.log"
 ! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$proof/$target/test.log"
 adb shell am force-stop "$pkg"
}
if [[ "$role" == tablet ]]; then
 for orientation in landscape portrait;do
   python3 tools/nexus-qa/avd_startup.py launch "$orientation" "$proof/tablet-startup-$orientation"
   run_role "tablet-$orientation"
 done
else
 run_role phone
fi
