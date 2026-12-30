#!/usr/bin/env bash
set -euo pipefail
apk=$(find artifacts -name app-universal-debug.apk -print -quit)
test_apk=$(find artifacts -name app-debug-androidTest.apk -print -quit)
bash tools/check_debug_signatures.sh "$apk" "$test_apk"
adb install -r "$apk"
adb install -r "$test_apk"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
fixture="$RUNNER_TEMP/pfm-tv-test.mp4"
ffmpeg -v error -f lavfi -i color=c=green:s=160x128:r=10 -t 1 -c:v libx264 -pix_fmt yuv420p -movflags +faststart -y "$fixture"
adb shell mkdir -p /sdcard/Download
adb push "$fixture" /sdcard/Download/pfm-tv-test.mp4
adb shell am instrument -w -r -e class io.personal.filemanager.TransferIntegrationTest,io.personal.filemanager.TransferUiTest,io.personal.filemanager.TransferBatchLifecycleTest io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee transfer-instrumentation.log
adb logcat -d > transfer-logcat.txt
# Artifacts may be unreachable for reviewers; keep bounded diagnostics in the job log.
grep -iE 'ssl|keystore|conscrypt|transfer|FATAL|filemanager' transfer-logcat.txt | grep -viE 'chatty|gms' | tail -n 80 || true
adb exec-out screencap -p > transfer-screen.png
grep -q 'OK (' transfer-instrumentation.log && ! grep -q 'FAILURES!!!' transfer-instrumentation.log
