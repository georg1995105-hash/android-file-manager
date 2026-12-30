#!/usr/bin/env bash
set -euo pipefail
apk=$(find artifacts -name app-universal-debug.apk -print -quit)
test_apk=$(find artifacts -name app-debug-androidTest.apk -print -quit)
bash tools/check_debug_signatures.sh "$apk" "$test_apk"
adb install -r "$apk"
adb install -r "$test_apk"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
fixture="$RUNNER_TEMP/history-green.mp4"
printf '%s  %s\n' edc549bb8711b65fd4ed349a18d3c2c97bedd557611fdec63cd5504cca6f0f15 "$fixture" | sha256sum --strict -c -
if [[ "${TRANSFER_LAYOUT:-}" == tablet ]]; then
  adb shell wm size 1600x2560
  adb shell wm density 240
  adb shell am force-stop io.personal.filemanager
fi
adb shell mkdir -p /sdcard/Download
adb push "$fixture" /sdcard/Download/pfm-tv-test.mp4
classes=io.personal.filemanager.TransferUiTest
if [[ "${TRANSFER_LAYOUT:-}" != tablet ]]; then classes=io.personal.filemanager.TransferIntegrationTest,io.personal.filemanager.TransferUiTest,io.personal.filemanager.TransferBatchLifecycleTest; fi
adb shell am instrument -w -r -e class "$classes" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee transfer-instrumentation.log
adb logcat -d > transfer-logcat.txt
# Artifacts may be unreachable for reviewers; keep bounded diagnostics in the job log.
grep -iE 'ssl|keystore|conscrypt|transfer|FATAL|filemanager' transfer-logcat.txt | grep -viE 'chatty|gms' | tail -n 80 || true
adb exec-out screencap -p > transfer-screen.png
grep -q 'OK (' transfer-instrumentation.log && ! grep -q 'FAILURES!!!' transfer-instrumentation.log
