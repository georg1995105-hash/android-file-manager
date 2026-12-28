#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
dir="$GITHUB_WORKSPACE/v78-picker-evidence"
mkdir -p "$dir"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb shell pm list features | grep 'android.hardware.type.television'
adb install -g "$OLD_APK"
adb install -g "$TEST_APK"
for phase in base candidate; do
  if [[ "$phase" == candidate ]]; then adb install -r -g "$NEW_APK"; fi
  adb shell dumpsys package "$pkg" | grep -m1 'userId=' > "$dir/$phase.uid"
  adb logcat -c
  mkdir "$dir/$phase"
  rc=0
  timeout 240 adb shell am instrument -w -r -e phase "$phase" -e class "$pkg.TransferV78TvPickerTest#physicalRemoteRoute" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" > "$dir/$phase/test.log" 2>&1 || rc=$?
  cat "$dir/$phase/test.log"
  adb logcat -d -s TransferV78Picker:I > "$dir/$phase/steps.txt" || true
  adb exec-out screencap -p > "$dir/$phase/last.png" || true
  adb pull "/sdcard/Android/data/$pkg/files/v78-picker-proof/." "$dir/$phase/" >/dev/null || true
  adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$dir/$phase/crashes.txt" || true
  adb shell am force-stop "$pkg"
  [[ "$rc" = 0 ]] && grep -q 'OK (' "$dir/$phase/test.log" && ! grep -q FAILURES "$dir/$phase/test.log"
  ! grep -Fq "$pkg" "$dir/$phase/crashes.txt"
done
cmp "$dir/base.uid" "$dir/candidate.uid"
grep -q 'old_narrow_modal_reproduced=true' "$dir/base/steps.txt"
grep -q 'folder_back_exact_focus=true' "$dir/candidate/steps.txt"
grep -q 'actual_files_selected_two=true original_hashes_retained=true recipient_selection_reached=true' "$dir/candidate/steps.txt"
grep -q 'candidate_complete=true' "$dir/candidate/steps.txt"
