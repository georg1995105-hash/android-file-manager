#!/usr/bin/env bash
set -euo pipefail
A=io.personal.filemanager; B=io.personal.filemanager.consentpeer
proof="$GITHUB_WORKSPACE/legacy-proof";mkdir -p "$proof"
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28 ]
adb shell pm list features | grep 'android.hardware.type.television'
adb shell wm size > "$proof/device.txt";adb shell wm density >> "$proof/device.txt"
adb shell pm list packages | grep -Eq "^package:io.personal.filemanager(\\.consentpeer)?$" && exit 1 || true
for side in a b; do
 adb install -g "$RUNNER_TEMP/qa-apks/$side.apk"
 adb install "$RUNNER_TEMP/qa-apks/$side-test.apk"
done
for p in "$A" "$B"; do
 adb shell pm grant "$p" android.permission.READ_EXTERNAL_STORAGE
 adb shell pm grant "$p" android.permission.WRITE_EXTERNAL_STORAGE
done
adb shell mkdir -p /sdcard/Download/transfer-legacy-qa
adb shell pm list packages -U | grep -E "package:$A(\\.consentpeer)? uid:" | tee "$proof/uids.txt"
test "$(awk -F'uid:' '{print $NF}' "$proof/uids.txt" | sort -u | wc -l)" = 2
trap 'rc=$?; adb logcat -d -s LEGACY_TV_QA:I AndroidRuntime:E > "$proof/android.txt" || true; adb shell dumpsys window windows | grep -E "mCurrentFocus|mFocusedApp" > "$proof/window.txt" || true; adb exec-out screencap -p > "$proof/final.png" || true; exit "$rc"' EXIT
runner=androidx.test.runner.AndroidJUnitRunner
hostclass=io.personal.filemanager.TransferLegacyHostTest
uiclass=io.personal.filemanager.TransferLegacyDpadTest
run_test() {
 pkg="$1"; cls="$2"; label="$3"
 timeout 250 adb shell am instrument -w -r -e class "$cls" "$pkg.test/$runner" | tee "$proof/$label.log"
 grep -Fq 'OK (1 test)' "$proof/$label.log"
 ! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed' "$proof/$label.log"
}
wait_host() {
 label="$1"; role="$2"
 for i in {1..100}; do
  grep -Fq "INSTRUMENTATION_STATUS: ready=$role" "$proof/$label.log" && return 0
  kill -0 "$child" 2>/dev/null || break
  sleep 1
 done
 cat "$proof/$label.log";return 1
}
both_stop(){ adb shell am force-stop "$A";adb shell am force-stop "$B"; }
run_test "$A" "$hostclass#hostSeed" host-seed > "$proof/host-seed.stdout" 2>&1 & child=$!
wait_host host-seed seed
run_test "$B" "$hostclass#seedPeer" peer-seed
wait "$child";cat "$proof/host-seed.stdout";both_stop
run_test "$A" "$uiclass#inboundDpad" tv-inbound-action;both_stop
run_test "$A" "$hostclass#hostGrant" host-grant > "$proof/host-grant.stdout" 2>&1 & child=$!
wait_host host-grant grant
run_test "$B" "$uiclass#grantFromKnown" peer-consent
wait "$child";cat "$proof/host-grant.stdout";both_stop
run_test "$B" "$hostclass#hostReceive" host-receive > "$proof/host-receive.stdout" 2>&1 & child=$!
wait_host host-receive receive
run_test "$A" "$uiclass#sendFromMigrated" tv-send
wait "$child";cat "$proof/host-receive.stdout"
adb pull /sdcard/Download/transfer-legacy-qa/received-receive/legacy-payload.bin "$proof/received.bin"
adb pull /sdcard/Download/transfer-legacy-qa/legacy-payload.bin "$proof/source.bin"
cmp "$proof/source.bin" "$proof/received.bin"
sha256sum "$proof/source.bin" "$proof/received.bin" | tee "$proof/hash.txt"
echo 'Actual two UID TV9 proof complete; no physical X96 claim'
