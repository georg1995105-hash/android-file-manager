#!/usr/bin/env bash
set -euo pipefail
lane=${1:?device}
p=$(find qa-apks -name app-universal-debug.apk -print -quit)
t=$(find qa-apks -name app-debug-androidTest.apk -print -quit)
test -f "$p"; test -f "$t"
bash tools/check_debug_signatures.sh "$p" "$t"
mkdir -p proof
trap 'adb logcat -d > proof/logcat.txt || true' EXIT
adb install -r "$p"
adb install -r "$t"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
adb shell pm grant io.personal.filemanager android.permission.POST_NOTIFICATIONS || true
run() {
  local name=$1 klass=$2
  adb shell am instrument -w -r -e class "$klass" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee "proof/$name.log"
  grep -Eq '^OK \([1-9][0-9]* tests?\)' "proof/$name.log"
  ! grep -q 'FAILURES!!!' "proof/$name.log"
}
capture() {
  local out=$1 folder=$2
  mkdir -p "proof/$out"
  local files
  files=$(adb shell run-as io.personal.filemanager ls "cache/$folder" | tr -d '\r')
  test -n "$files"
  for f in $files; do
    [[ "$f" =~ ^[a-zA-Z0-9._-]+\.png$ ]]
    adb exec-out run-as io.personal.filemanager cat "cache/$folder/$f" > "proof/$out/$f"
    test "$(wc -c < "proof/$out/$f")" -gt 1000
  done
}
history='io.personal.filemanager.TransferHistoryV82UiTest#v88HistoryRealPreviewListRemoteLongPressAndSafeDelete'
devices='io.personal.filemanager.TransferHistoryV82UiTest#v88DeviceCollapsePersistsAndExactForgetIsReachable'
if [[ "$lane" == phone ]]; then
  adb shell wm size 1080x2400
  adb shell wm density 440
  adb shell pm grant io.personal.filemanager android.permission.CAMERA
  run history "$history"
  capture phone-history history-v88-proof
  run devices "$devices"
  capture phone-devices devices-v88-proof
  run narrow-dock 'io.personal.filemanager.ui.transfer.TransferPhoneDockV88Test'
  run exact-pin 'io.personal.filemanager.TransferReciprocalV77Test#forgettingOneExactPinRequiresFreshQrAndPreservesOtherPeer'
  run storage-home 'io.personal.filemanager.ui.hub.StorageRecentHome40Test#liveHomeSelectCancelDeleteAndSharedLayout'
  mkdir -p proof/phone-storage
  for f in compact recent_grid recent_list; do
    adb pull "/sdcard/Download/.pfm-test-shots/storage40_home_${f}.png" "proof/phone-storage/storage40_home_${f}.png"
    test "$(wc -c < "proof/phone-storage/storage40_home_${f}.png")" -gt 1000
  done

elif [[ "$lane" == tablet ]]; then
  adb shell wm size 2560x1600
  adb shell wm density 240
  run history "$history"
  capture tablet-history history-v88-proof
  run devices "$devices"
  capture tablet-devices devices-v88-proof
else
  adb shell wm size 1920x1080
  adb shell wm density 320
  run history-1080 "$history"
  capture tv-1080-history history-v88-proof
  run devices-1080 "$devices"
  capture tv-1080-devices devices-v88-proof
  adb shell wm size 1280x720
  adb shell wm density 240
  run history-720 "$history"
  capture tv-720-history history-v88-proof
fi
printf 'PASS exact source, %s targeted UI\n' "$lane"
