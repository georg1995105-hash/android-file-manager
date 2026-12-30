#!/usr/bin/env bash
set -euo pipefail
app=io.personal.filemanager
mkdir -p handheld-proof
adb install -r app/build/outputs/apk/debug/app-universal-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# The emulator reuses the app's documented storage consent, with disposable synthetic files only.
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE allow
# Exercise the granted camera path; the system permission activity is outside the Compose test tree.
adb shell pm grant "$app" android.permission.CAMERA
adb shell dumpsys package "$app" | grep -F "android.permission.CAMERA: granted=true"
adb shell mkdir -p /sdcard/000-Files-v86-QA
printf 'Files QA v86\n' > "$RUNNER_TEMP/ui-picker-check.txt"
adb push "$RUNNER_TEMP/ui-picker-check.txt" /sdcard/000-Files-v86-QA/ui-picker-check.txt
video="$(base64 -w0 "$RUNNER_TEMP/history-green.mp4")"
if [[ "$TRANSFER_LAYOUT" == tablet ]]; then
  forms=(tablet-landscape tablet-portrait)
  adb shell wm size 1600x2560
  adb shell wm density 240
else forms=(phone); fi
collect() {
  local name
  for name in main list grid selection; do
    local f="$form-$name.png"
    if adb shell run-as "$app" test -s "cache/v86-handheld-proof/$f"; then
      adb exec-out run-as "$app" cat "cache/v86-handheld-proof/$f" > "handheld-proof/$f"
    fi
  done
}
for form in "${forms[@]}"; do
  if [[ "$form" == tablet-landscape ]]; then rot=1; else rot=0; fi
  adb shell wm user-rotation lock "$rot"
  adb shell am force-stop "$app"
  visual=false; if [[ "$form" == tablet-portrait ]]; then visual=true; fi
  adb shell am instrument -w -r -e visualOnly "$visual" -e class io.personal.filemanager.TransferHistoryV82UiTest#v86HandheldTransferAndForegroundEvidence -e form "$form" -e historyVideoBase64 "$video" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee "handheld-proof/$form.log"
  collect
  grep -Fq 'OK (1 test)' "handheld-proof/$form.log"
  test -s "handheld-proof/$form-main.png"
  if [[ "$form" != phone ]]; then
    views=(list grid); if [[ "$visual" != true ]]; then views+=(selection); fi
    for v in "${views[@]}"; do test -s "handheld-proof/$form-$v.png"; done
  fi
done
sha256sum handheld-proof/*.png > handheld-proof/sha256sums.txt
