#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
dir="$GITHUB_WORKSPACE/v78-native-full-proof"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep 'android.hardware.type.television'
adb install -g "$APP_APK"
adb install -g "$TEST_APK"
adb shell appops set "$pkg" REQUEST_INSTALL_PACKAGES allow
adb shell dumpsys package "$pkg" > "$dir/package.txt"
grep -q 'versionCode=78' "$dir/package.txt"
ffmpeg -hide_banner -loglevel error -y -f lavfi -i testsrc2=size=320x240:rate=24 -t 4 -c:v libx264 -pix_fmt yuv420p "$RUNNER_TEMP/pfm-tv-test.mp4"
adb push "$RUNNER_TEMP/pfm-tv-test.mp4" /sdcard/Download/pfm-tv-test.mp4
failure=0
for name in TransferTrustTest TransferIntegrationTest TransferBatchLifecycleTest TransferReciprocalV77Test TransferUiTest OtaInstallTest; do
  adb shell am force-stop "$pkg"
  adb logcat -c
  ret=0
  timeout 240 adb shell am instrument -w -r -e class "$pkg.$name" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" > "$dir/$name.log" 2>&1 || ret=$?
  cat "$dir/$name.log"
  adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$dir/$name.crashes.txt" || true
  adb logcat -d -t 2500 > "$dir/$name.logcat.txt" || true
  if [[ "$ret" == 0 ]] && grep -q 'OK (' "$dir/$name.log" && ! grep -q FAILURES "$dir/$name.log" && ! grep -Fq "$pkg" "$dir/$name.crashes.txt"; then
    echo "$name PASS" | tee -a "$dir/results.txt"
  else
    echo "$name FAIL" | tee -a "$dir/results.txt"
    adb exec-out screencap -p > "$dir/$name.failure.png" || true
    failure=1
  fi
done
test "$failure" = 0
