#!/usr/bin/env bash
set -euo pipefail
apk=$(find reliability-apks -name app-universal-debug.apk -print -quit)
test_apk=$(find reliability-apks -name app-debug-androidTest.apk -print -quit)
bash tools/check_debug_signatures.sh "$apk" "$test_apk"
adb install -r "$apk"
adb install -r "$test_apk"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant io.personal.filemanager android.permission.POST_NOTIFICATIONS || true
classes=io.personal.filemanager.TransferBackgroundV87Test,io.personal.filemanager.TransferBatchLifecycleTest,io.personal.filemanager.TransferTrustTest
if [[ "${1:?device}" == phone17 ]]; then classes="$classes,io.personal.filemanager.TransferExternalSendV87Test"; fi
set +e
adb shell am instrument -w -r -e class "$classes" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee reliability-instrumentation.log
status=${PIPESTATUS[0]}
set -e
adb logcat -d > reliability-logcat.txt
adb shell input keyevent 224 || true
adb exec-out screencap -p > reliability-screen.png
grep -iE 'v87|FATAL EXCEPTION|AndroidRuntime|AssertionError|Caused by' reliability-logcat.txt | tail -60 || true
test "$status" -eq 0
grep -q 'OK (' reliability-instrumentation.log
! grep -q 'FAILURES!!!' reliability-instrumentation.log
