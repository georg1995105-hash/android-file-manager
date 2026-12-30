#!/usr/bin/env bash
set -euo pipefail
app=io.personal.filemanager
mkdir -p handheld-proof
adb install -r app/build/outputs/apk/debug/app-universal-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Only a disposable QA installation containing synthetic files and unrelated saved pins.
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE allow
mockphoto=$(base64 -w0 "$RUNNER_TEMP/tv-mock.jpg")
mockvideo=$(base64 -w0 "$RUNNER_TEMP/tv-mock.mp4")

if [[ "$TRANSFER_LAYOUT" == tablet ]]; then
  forms=(tablet-landscape tablet-portrait); adb shell wm size 1600x2560; adb shell wm density 240
else forms=(phone); fi
for form in "${forms[@]}"; do
  if [[ "$form" == tablet-landscape ]]; then rot=1; else rot=0; fi
  adb shell wm user-rotation lock "$rot"
  adb shell am force-stop "$app"
  adb shell am instrument -w -r -e class io.personal.filemanager.TransferHistoryV82UiTest#approvedReferenceHandheldForeground -e form "$form" -e mockPhotoBase64 "$mockphoto" -e mockVideoBase64 "$mockvideo" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee "handheld-proof/$form.log"
  if [[ "$form" == phone ]];then views=(approved-filled);else views=(approved-list approved-grid);fi
  for fallback in peer-foreground populated-foreground; do
    f="$form-$fallback.png"; if adb shell run-as "$app" test -s "cache/v86-handheld-proof/$f"; then adb exec-out run-as "$app" cat "cache/v86-handheld-proof/$f" > "handheld-proof/$f";fi
  done
  for v in "${views[@]}"; do
    f="$form-$v.png"
    if adb shell run-as "$app" test -s "cache/v86-handheld-proof/$f"; then adb exec-out run-as "$app" cat "cache/v86-handheld-proof/$f" > "handheld-proof/$f";fi
  done
  grep -Fq 'OK (1 test)' "handheld-proof/$form.log"
  for v in "${views[@]}";do test -s "handheld-proof/$form-$v.png";done
done
sha256sum handheld-proof/*.png > handheld-proof/sha256sums.txt
