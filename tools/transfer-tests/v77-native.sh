#!/usr/bin/env bash
set -euo pipefail
PKG=io.personal.filemanager
mkdir -p native-expiry-v77-proof
trap 'adb exec-out screencap -p > native-expiry-v77-proof/screen.png || true; adb logcat -d -t 3000 > native-expiry-v77-proof/logcat.txt || true' EXIT
adb install -g "$APP_APK"
adb install "$TEST_APK"
adb shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow
run_case() {
  local name="$1" id="$2"
  set +e
  adb shell am instrument -w -r -e class "$name" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "native-expiry-v77-proof/$id.log"
  local rc=${PIPESTATUS[0]}
  set -e
  [[ "$rc" = 0 ]] && grep -q 'OK (' "native-expiry-v77-proof/$id.log" && ! grep -q FAILURES "native-expiry-v77-proof/$id.log"
}
run_case "$PKG.TransferReciprocalV77Test#signedMutualGrantPartialResumeReceiptAndRevocation" native-reciprocal
adb shell am force-stop "$PKG"
run_case "$PKG.TransferExpiryV77UiTest#expiredKnownSessionPhotoDeliveredExactlyOnceWithoutQr" expired-user-ui
