#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
proof="$GITHUB_WORKSPACE/native-failure-evidence"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep 'android.hardware.type.television'
adb install -g "$RUNNER_TEMP/exact-ab/old.apk"
adb install -g "$RUNNER_TEMP/exact-ab/test.apk"
adb shell appops set "$pkg" REQUEST_INSTALL_PACKAGES allow
adb shell dumpsys package "$pkg" > "$proof/before-package.txt"
grep -q versionCode=77 "$proof/before-package.txt"
ffmpeg -hide_banner -loglevel error -y -f lavfi -i testsrc2=size=320x240:rate=24 -t 4 -c:v libx264 -pix_fmt yuv420p "$RUNNER_TEMP/pfm-tv-test.mp4"
adb push "$RUNNER_TEMP/pfm-tv-test.mp4" /sdcard/Download/pfm-tv-test.mp4
failure=0
for version in old new;do
 if [[ "$version" = new ]];then
   adb shell am force-stop "$pkg"
   adb install -r -g "$RUNNER_TEMP/exact-ab/new.apk"
   adb shell dumpsys package "$pkg" > "$proof/after-package.txt"
   grep -q versionCode=78 "$proof/after-package.txt"
   cmp <(grep -m1 userId= "$proof/before-package.txt") <(grep -m1 userId= "$proof/after-package.txt")
 fi
 dir="$proof/$version";mkdir -p "$dir"
 for name in TransferBatchLifecycleTest TransferUiTest OtaInstallTest;do
   adb shell am force-stop "$pkg"
   # Clear the exact buffer later inspected; default logcat -c is not sufficient.
   adb logcat -b events -c
   adb logcat -c
   rc=0
   timeout 240 adb shell am instrument -w -r -e class "$pkg.$name" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" >"$dir/$name.log" 2>&1 || rc=$?
   cat "$dir/$name.log"
   adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$dir/$name.crashes.txt" || true
   adb logcat -d -t 3000 > "$dir/$name.logcat.txt" || true
   if [[ "$rc" = 0 ]] && grep -q 'OK (' "$dir/$name.log" && ! grep -Eq 'FAILURES!!!|Process crashed|INSTRUMENTATION_FAILED' "$dir/$name.log" &&
      ! grep -Fq "$pkg" "$dir/$name.crashes.txt"; then
      echo "$version $name PASS" | tee -a "$proof/results.txt"
      if [[ "$name" = TransferUiTest ]];then
        grep -F 'Actual received browser and media, immediate Back x3, stop/resume during browser entry, no lost files' "$dir/$name.logcat.txt" || { echo 'Missing actual lifecycle observation';failure=1; }
      fi
   else
      echo "$version $name FAIL" | tee -a "$proof/results.txt"
      adb exec-out screencap -p > "$dir/$name.failure.png" || true
      failure=1
   fi
 done
done
cat "$proof/results.txt"
test "$failure" = 0
