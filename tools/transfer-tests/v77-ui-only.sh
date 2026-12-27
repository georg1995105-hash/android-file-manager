#!/usr/bin/env bash
set -euo pipefail
PKG=io.personal.filemanager
trap 'adb exec-out screencap -p > ui-v77-proof/screen.png || true; adb logcat -d -t 4500 > ui-v77-proof/logcat.txt || true' EXIT
adb install -g "$APP_APK"
adb install "$TEST_APK"
adb shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow
set +e
adb shell am instrument -w -r -e class "$PKG.TransferExpiryV77UiTest#expiredKnownSessionPhotoDeliveredExactlyOnceWithoutQr" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee ui-v77-proof/expired-user-ui.log
rc=${PIPESTATUS[0]}
set -e
[[ "$rc" = 0 ]] && grep -q 'OK (' ui-v77-proof/expired-user-ui.log && ! grep -q FAILURES ui-v77-proof/expired-user-ui.log
