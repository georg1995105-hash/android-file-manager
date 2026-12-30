#!/usr/bin/env bash
set -euo pipefail
mkdir -p tv-layout-proof
apk=app/build/outputs/apk/debug/app-universal-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list features | grep 'android.software.leanback'
adb shell wm size
adb shell wm density
adb install -r "$apk"
adb install -r "$testapk"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
video=$(base64 -w0 "$RUNNER_TEMP/history-green.mp4")
set +e
adb shell am instrument -w -r -e class 'io.personal.filemanager.TransferHistoryV82UiTest#tvCompactReceivedLayoutsAndRemoteFocus' -e historyVideoBase64 "$video" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee tv-layout-proof/instrumentation.txt
result=${PIPESTATUS[0]}
set -e
# Capture happens INSIDE the resumed app test; do not capture after instrumentation closes the activity.
for name in Peredacha-TV-empty Peredacha-TV-cards Peredacha-TV-scrolled Peredacha-TV-list Peredacha-TV-selected; do
  if adb shell run-as io.personal.filemanager test -f "cache/tv-layout-proof/$name.png"; then
    adb exec-out run-as io.personal.filemanager cat "cache/tv-layout-proof/$name.png" > "tv-layout-proof/$name.png"
    file "tv-layout-proof/$name.png"
    sha256sum "tv-layout-proof/$name.png"
  fi
done
adb logcat -d > tv-layout-proof/logcat.txt
test "$result" = 0
grep -q 'OK (1 test)' tv-layout-proof/instrumentation.txt
grep -Fq 'v86-TV-layout-QR-stable-five-compact-real-cards-list-DPAD-open-select-delete-PASS' tv-layout-proof/instrumentation.txt
! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_ABORTED' tv-layout-proof/instrumentation.txt
test -s tv-layout-proof/Peredacha-TV-empty.png
test -s tv-layout-proof/Peredacha-TV-cards.png
test -s tv-layout-proof/Peredacha-TV-scrolled.png
test -s tv-layout-proof/Peredacha-TV-list.png
test -s tv-layout-proof/Peredacha-TV-selected.png
