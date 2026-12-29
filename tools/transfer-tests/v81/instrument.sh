#!/usr/bin/env bash
set -euo pipefail
mkdir -p files81-instrumented
adb install app/build/outputs/apk/debug/app-universal-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
p=io.personal.filemanager
for suite in TransferQrRotationTest TransferReciprocalV77Test;do
 adb shell am instrument -w -r -e class "$p.$suite" "$p.test/androidx.test.runner.AndroidJUnitRunner" | tee "files81-instrumented/$suite.log"
 grep -Eq 'OK \([1-9][0-9]* tests?\)' "files81-instrumented/$suite.log"
 ! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "files81-instrumented/$suite.log"
done
