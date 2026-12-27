#!/usr/bin/env bash
set -euo pipefail
PKG=io.personal.filemanager
mkdir -p sender-v75-proof
trap 'adb exec-out screencap -p > sender-v75-proof/screen.png || true; adb logcat -d -t 3000 > sender-v75-proof/logcat.txt || true' EXIT
adb install -g "$APP_APK"
adb install "$TEST_APK"
adb shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow
if [[ "${OFFLINE_ONLY:-0}" != 1 ]]; then adb push "$SIGNED_APK" /sdcard/Download/pfm-known-qa.apk; fi
run_case() {
  local name="$1" id="$2"
  shift 2
  set +e
  adb shell am instrument -w -r -e class "$name" "$@" "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "sender-v75-proof/$id.log"
  local rc=${PIPESTATUS[0]}
  set -e
  [[ "$rc" = 0 ]] && grep -q 'OK (' "sender-v75-proof/$id.log" && ! grep -q FAILURES "sender-v75-proof/$id.log"
}
if [[ "${OFFLINE_ONLY:-0}" == 1 ]]; then
  run_case "$PKG.TransferReconnectV75UiTest#rememberedPeerChangedPortAndMixedFilesRetriedExactlyOnce" sender -e offlineOnly true
else
  run_case "$PKG.TransferReconnectV75UiTest#rememberedPeerChangedPortAndMixedFilesRetriedExactlyOnce" sender
  adb pull /sdcard/Download/pfm-verified-qa.apk sender-v75-proof/received.apk
  cmp "$SIGNED_APK" sender-v75-proof/received.apk
  sha256sum "$SIGNED_APK" sender-v75-proof/received.apk | tee sender-v75-proof/apk-digests.txt
  tools=$(find "$ANDROID_HOME/build-tools" -type f -name apksigner -printf '%h\n' | sort -V | tail -1)
  "$tools/apksigner" verify --min-sdk-version 28 --print-certs sender-v75-proof/received.apk | tee sender-v75-proof/received-signature.txt
fi
# Separate Android receiver QR upload scenario, actual app, no user data.
adb shell am force-stop "$PKG"
run_case "$PKG.TransferIntegrationTest#qrBrowserUploadSavesExactBytes" android-browser
# No need to publish duplicate APK bytes in a proof artifact.
rm -f sender-v75-proof/received.apk
