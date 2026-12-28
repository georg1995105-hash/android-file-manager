#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
dir="$GITHUB_WORKSPACE/v78-selection-evidence"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb install -g "$OLD_APK"
adb install -g "$TEST_APK"
for phase in base candidate; do
  if [[ "$phase" == candidate ]]; then adb install -r -g "$NEW_APK"; fi
  adb shell dumpsys package "$pkg" | grep -m1 'userId=' > "$dir/$phase.uid"
  adb logcat -c; adb logcat -b events -c
  mkdir "$dir/$phase"
  rc=0
  timeout 240 adb shell am instrument -w -r -e phase "$phase" -e class "$pkg.TransferV78TvSelectionTest#realRemoteSelectionEdgesAndDelete" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" > "$dir/$phase/test.log" 2>&1 || rc=$?
  cat "$dir/$phase/test.log"
  adb logcat -d -s TransferV78Selection:I > "$dir/$phase/steps.txt" || true
  adb exec-out screencap -p > "$dir/$phase/last.png" || true
  adb pull "/sdcard/Android/data/$pkg/files/v78-selection-proof/." "$dir/$phase/" >/dev/null || true
  adb logcat -b events -d | grep -E 'am_anr|am_crash' > "$dir/$phase/crashes.txt" || true
  adb shell am force-stop "$pkg"
  [[ "$rc" = 0 ]] && grep -q 'OK (' "$dir/$phase/test.log" && ! grep -q FAILURES "$dir/$phase/test.log"
  ! grep -Fq "$pkg" "$dir/$phase/crashes.txt"
done
cmp "$dir/base.uid" "$dir/candidate.uid"
grep -q 'direct_left_toolbar=false' "$dir/base/steps.txt"
grep -q 'direct_left_toolbar=true' "$dir/candidate/steps.txt"
grep -q 'list_left_right_up_exact_return=true' "$dir/candidate/steps.txt"
grep -q 'real_list_deleted_two_only=true' "$dir/candidate/steps.txt"
grep -q 'grid_left_middle_right_edges_and_exact_return=true' "$dir/candidate/steps.txt"
grep -q 'candidate_complete=true' "$dir/candidate/steps.txt"
