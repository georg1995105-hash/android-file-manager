#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
proof="$GITHUB_WORKSPACE/native-failure-evidence";mkdir -p "$proof"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep 'android.hardware.type.television'
adb install -g "$RUNNER_TEMP/exact-ab/new.apk";adb install -g "$RUNNER_TEMP/exact-ab/test.apk"
adb shell appops set "$pkg" REQUEST_INSTALL_PACKAGES allow
adb shell dumpsys package "$pkg" > "$proof/package.txt";grep -q versionCode=78 "$proof/package.txt"
ffmpeg -hide_banner -loglevel error -y -f lavfi -i testsrc2=size=320x240:rate=24 -t 4 -c:v libx264 -pix_fmt yuv420p "$RUNNER_TEMP/pfm-tv-test.mp4"
adb push "$RUNNER_TEMP/pfm-tv-test.mp4" /sdcard/Download/pfm-tv-test.mp4
adb logcat -b events -c;adb logcat -c
rc=0
timeout 240 adb shell am instrument -w -r -e class "$pkg.TransferUiTest#receivedFilesAppearImmediatelyAndOpenFromRemote" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" >"$proof/test.log" 2>&1 || rc=$?
cat "$proof/test.log"
adb logcat -d -s TVLifecycleProof:V AndroidRuntime:E > "$proof/diagnostic.txt" || true
cat "$proof/diagnostic.txt"
adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$proof/crashes.txt" || true
adb exec-out screencap -p > "$proof/last.png" || true
adb logcat -d -t 3000 > "$proof/logcat.txt" || true
test "$rc" = 0
grep -q 'OK (1 test)' "$proof/test.log"
! grep -Eq 'FAILURES!!!|Process crashed|INSTRUMENTATION_FAILED' "$proof/test.log"
! grep -Fq "$pkg" "$proof/crashes.txt"
grep -Fq 'Actual received browser and media, immediate Back valid root, no delayed navigation, re-entered same four exact files' "$proof/diagnostic.txt"
