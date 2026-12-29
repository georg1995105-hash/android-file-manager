#!/usr/bin/env bash
# Canonical signed OTA checks. No global SDK license acceptance, silent yes, snapshots,
# physical hardware, or fallback to another image/profile.
set -Eeuo pipefail
trap 'echo "QA predicate failed: line $LINENO, status $?" >&2' ERR
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test -n "${RUNNER_TEMP:-}" && test -d "$RUNNER_TEMP"
test -n "${ANDROID_HOME:-}" && test -d "$ANDROID_HOME"
test -c /dev/kvm && test -r /dev/kvm && test -w /dev/kvm

mode=${1:-}
case "$mode" in
  tv) sdk_api=30; image_api=30; target=android-tv; arch=x86; profile=tv_1080p ;;
  phone) sdk_api=37; image_api=37.0; target=google_apis; arch=x86_64; profile=pixel_6 ;;
  *) echo 'Usage: scoped_release_emulator.sh tv|phone' >&2; exit 2 ;;
esac
test "$#" -eq 1
export ANDROID_SDK_ROOT="$ANDROID_HOME"
sdk="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
avdmanager="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
test -x "$sdk" && test -x "$avdmanager"
image="system-images;android-${image_api};${target};${arch}"
image_dir="$ANDROID_HOME/system-images/android-${image_api}/$target/$arch"

# Install only missing, named packages. An accepted license on the runner
# works without input; a new/changed agreement is never answered here.
install_if_missing() {
  local required=$1; shift
  if [[ ! -f "$required" ]]; then
    timeout --kill-after=10s 360s "$sdk" --sdk_root="$ANDROID_HOME" --channel=0 --install "$@" </dev/null
  fi
  test -f "$required"
}
install_if_missing "$ANDROID_HOME/emulator/package.xml" emulator
install_if_missing "$ANDROID_HOME/platform-tools/package.xml" platform-tools
if [[ $mode == tv ]]; then
  if [[ ! -f "$image_dir/package.xml" ]]; then
    timeout --kill-after=10s 390s python3 -I -B tools/scoped_android_tv30_image.py </dev/null
  fi
else
  install_if_missing "$image_dir/package.xml" "$image"
fi
test -s "$image_dir/package.xml"
test -x "$ANDROID_HOME/emulator/emulator" && test -x "$ANDROID_HOME/platform-tools/adb"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
# Exact image and profile must actually be present. No default image fallback.
export ANDROID_AVD_HOME
ANDROID_AVD_HOME=$(mktemp -d "$RUNNER_TEMP/ota-$mode-avd.XXXXXX")
avd_name="release-proof-$mode"
emu_log="$RUNNER_TEMP/ota-$mode-emulator.log"
emu_pid=''
adb_home=''
adb_owned=false
export ANDROID_SERIAL=emulator-5554
cleanup() {
  local result=$?
  trap - EXIT INT TERM
  set +e
  if [[ -n "$emu_pid" ]]; then
    timeout --kill-after=5s 15s adb emu kill >/dev/null 2>&1
    for _ in {1..15}; do
      kill -0 "$emu_pid" 2>/dev/null || break
      sleep 1
    done
    if kill -0 "$emu_pid" 2>/dev/null; then
      kill -TERM "$emu_pid" 2>/dev/null
      sleep 2
      kill -KILL "$emu_pid" 2>/dev/null
    fi
    wait "$emu_pid" 2>/dev/null
    # Wait until ADB has observed the disconnect before the next canonical check.
    for _ in {1..15}; do
      devices=$(timeout --kill-after=2s 5s adb devices 2>/dev/null) || break
      grep -q '^emulator-5554[[:space:]]' <<<"$devices" || break
      sleep 1
    done
  fi
  if [[ "$adb_owned" == true ]]; then
    timeout --kill-after=5s 15s adb kill-server >/dev/null 2>&1
  fi
  if [[ -n "$adb_home" ]]; then rm -rf -- "$adb_home"; fi
  if [[ "$result" -ne 0 && -f "$emu_log" ]]; then
    echo "Emulator log tail ($mode):"
    tail -n 150 "$emu_log"
  fi
  rm -rf -- "$ANDROID_AVD_HOME"
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
# adb defaults to HOME/.android/adbkey; a fresh emulator reads adbkey.pub
# during userdata creation. Prepare that normal pair before either starts.
# This directory is unique to the verified GitHub-hosted run, never the owner's.
adb_home=$(mktemp -d "$RUNNER_TEMP/ota-$mode-adb.XXXXXX")
if [[ "$mode" == tv ]]; then
  # Exact declared QR decoder copied from the sole build artifact.
  test -s "$QA_ZXING"
  cache_sha="$(sha1sum "$QA_ZXING" | cut -d' ' -f1)"
  test "$cache_sha" = "$QA_ZXING_SHA1"
  dst="$adb_home/.gradle/caches/modules-2/files-2.1/com.google.zxing/core/3.5.3/$cache_sha"
  mkdir -p "$dst" && cp -- "$QA_ZXING" "$dst/core-3.5.3.jar"
fi
export HOME="$adb_home"
export ANDROID_USER_HOME="$HOME/.android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_SDK_HOME="$HOME"
unset ADB_VENDOR_KEYS ADB_SERVER_SOCKET ANDROID_ADB_SERVER_ADDRESS ANDROID_ADB_SERVER_PORT
mkdir -m 700 "$ANDROID_USER_HOME"
key="$ANDROID_USER_HOME/adbkey"
(umask 077; timeout --kill-after=5s 30s adb keygen "$key" >/dev/null)
test -s "$key" && test -s "$key.pub"
# Compare the encoded public key, not its optional host/user label.
derived=$(timeout --kill-after=5s 15s adb pubkey "$key" | awk 'NR==1 {print $1}')
stored=$(awk 'NR==1 {print $1}' "$key.pub")
test -n "$stored" && test "$stored" = "$derived"
unset stored derived key
# A runner may already have an idle local adb daemon. Refuse any attached
# device; then restart only the empty loopback daemon with the new HOME.
devices=$(timeout --kill-after=5s 30s adb devices)
if ! grep -Fxq 'List of devices attached' <<<"$devices" ||
   awk 'NR>1 && NF {found=1} END {exit !found}' <<<"$devices"; then
  echo 'Unexpected existing ADB device or server response; refusing restart' >&2
  exit 1
fi
timeout --kill-after=5s 15s adb kill-server
adb_owned=true
timeout --kill-after=5s 30s adb start-server
echo 'ADB preflight: matched ephemeral key pair prepared before first boot'
# 'no' only declines avdmanager's optional custom hardware profile (not SDK terms).
printf 'no\n' | timeout --kill-after=5s 90s "$avdmanager" create avd --name "$avd_name" \
  --package "$image" --device "$profile" --force
cfg="$ANDROID_AVD_HOME/$avd_name.avd/config.ini"
test -f "$cfg"
sed -i '/^disk\.dataPartition\.size[[:space:]]*=/d' "$cfg"
printf '\ndisk.dataPartition.size=4096M\n' >> "$cfg"
# Reject accidental cross-image boot and make the acceleration requirement explicit.
timeout --kill-after=5s 30s emulator -accel-check
devices=$(timeout --kill-after=5s 15s adb devices)
if ! grep -Fxq 'List of devices attached' <<<"$devices" ||
   awk 'NR>1 && NF {found=1} END {exit !found}' <<<"$devices"; then
  echo 'ADB is not empty immediately before launch; refusing to reuse any device' >&2
  exit 1
fi
emulator -avd "$avd_name" -port 5554 -accel on -no-window -gpu swiftshader_indirect \
  -noaudio -no-boot-anim -camera-back none -no-snapshot -wipe-data >"$emu_log" 2>&1 &
emu_pid=$!
# The original canonical steps use a 900s boot deadline, not an unlimited
# wait-for-device. Include a bounded package manager readiness check.
SECONDS=0
last_state=''
while (( SECONDS < 900 )); do
  kill -0 "$emu_pid" || { echo "Emulator exited before readiness" >&2; exit 1; }
  state=$(timeout --kill-after=2s 6s adb devices 2>/dev/null | awk '$1=="emulator-5554" {print $2}' || true)
  case "$state" in device|offline|unauthorized) ;; *) state=waiting ;; esac
  if [[ "$state" != "$last_state" ]]; then echo "ADB emulator state: $state"; last_state=$state; fi
  if [[ "$state" != device ]]; then sleep 2; continue; fi
  boot=$(timeout --kill-after=2s 6s adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)
  if [[ "$boot" == 1 ]] && packages=$(timeout --kill-after=2s 8s adb shell pm path android) && grep -q '^package:' <<<"$packages"; then
    break
  fi
  sleep 2
done
if (( SECONDS >= 900 )); then echo "Android boot timed out; last ADB state=$last_state" >&2; exit 1; fi
prop() { timeout --kill-after=2s 15s adb shell getprop "$1" | tr -d '\r'; }
test "$(prop ro.build.version.sdk)" = "$sdk_api"
test "$(prop ro.product.cpu.abi)" = "$arch"
if [[ $mode == tv ]]; then
  features=$(timeout --kill-after=2s 15s adb shell pm list features | tr -d '\r')
  grep -Fxq 'feature:android.software.leanback' <<<"$features"
fi
# Match the canonical disabled animation behaviour and unlock before tests.
timeout --kill-after=2s 15s adb shell settings put global window_animation_scale 0
timeout --kill-after=2s 15s adb shell settings put global transition_animation_scale 0
timeout --kill-after=2s 15s adb shell settings put global animator_duration_scale 0
timeout --kill-after=2s 15s adb shell input keyevent 82
echo "Isolated targeted history device ready: API $sdk_api, $target, $arch, $profile"
mkdir -p focused-proof
test -r "$HISTORY_VIDEO_FIXTURE" || { echo "Missing prepared video" >&2; exit 1; }
fixture="$(base64 -w0 "$HISTORY_VIDEO_FIXTURE")"
if (( ${#fixture} >= 20000 || ${#fixture} < 100 )); then echo "Invalid fixture argument length: ${#fixture}" >&2; exit 1; fi
echo "Prepared media arg: ${#fixture} characters"
classes=io.personal.filemanager.TransferHistoryV82UiTest#separatedJournalShowsRealMediaOpensFilesAndHandlesMissingWithoutReset
check_runner() {
  local runner
  runner=$(adb shell pm list instrumentation | tr -d '\r')
  grep -Fq 'io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner' <<< "$runner" || {
    echo 'Expected runner absent' >&2; return 1
  }
}
save_media_proof() {
  local prefix="$1" n
  adb logcat -d -s HistoryV82Stage AndroidRuntime > "focused-proof/$prefix-logcat.txt" || true
  for n in sent-jpg sent-mp4 received-jpg received-mp4 rapid-double-open viewer-before-recreate viewer-after-recreate; do
    if adb shell run-as io.personal.filemanager test -f "cache/history-v83-proof/$n.png"; then
      adb exec-out run-as io.personal.filemanager cat "cache/history-v83-proof/$n.png" > "focused-proof/$prefix-$n.png"
    fi
  done
}
if [[ $mode == phone ]]; then
  echo 'A/B diagnostic: exact previously built .34 debug APK, only first-photo scenario, no release gates'
  test -s "$BASELINE_DEBUG"
  timeout --kill-after=5s 120s adb install "$BASELINE_DEBUG"
  timeout --kill-after=5s 120s adb install "$TEST_APK"
  check_runner
  adb logcat -c || true
  if timeout --kill-after=10s 150s adb shell am instrument -w -r -e class "$classes" \
      -e historyBaseline true -e historyVideoBase64 "$fixture" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner \
      | tee focused-proof/baseline34-instrumentation.txt; then
    echo 'Baseline instrumentation invocation finished' >> focused-proof/baseline34-result.txt
  else
    printf 'Baseline invocation returned %s\n' "$?" >> focused-proof/baseline34-result.txt
  fi
  save_media_proof baseline34
  if grep -Fq 'baseline-first-photo-returned-without-crash' focused-proof/baseline34-logcat.txt &&
     grep -Eq '^OK \(1 test\)' focused-proof/baseline34-instrumentation.txt; then
    echo 'Baseline first-photo navigation returned, no reproduction in this run' | tee -a focused-proof/baseline34-result.txt
  else
    echo 'Baseline first-photo failure/no completion; see actual phase and stack, not a gate pass' | tee -a focused-proof/baseline34-result.txt
  fi
  # Only synthetic disposable debug fixture packages, never a user's installed app.
  timeout --kill-after=5s 60s adb uninstall io.personal.filemanager.test | grep -Fxq Success
  timeout --kill-after=5s 60s adb uninstall io.personal.filemanager | grep -Fxq Success
fi
timeout --kill-after=5s 120s adb install "$APP_APK"
timeout --kill-after=5s 120s adb install "$TEST_APK"
check_runner
adb logcat -c || true
actual=0
timeout --kill-after=15s 780s adb shell am instrument -w -r -e class "$classes" \
  -e historyVideoBase64 "$fixture" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner \
  | tee "focused-proof/$mode-instrumentation.txt" || actual=$?
save_media_proof "$mode"
test "$actual" -eq 0 || { echo "Actual instrumentation invocation failed $actual"; exit 1; }
grep -Eq '^OK \(1 test\)' "focused-proof/$mode-instrumentation.txt" || { echo "Actual remaining UI test did not pass"; exit 1; }
! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_ABORTED' "focused-proof/$mode-instrumentation.txt"
grep -Fq 'separatedJournalShowsRealMediaOpensFilesAndHandlesMissingWithoutReset' "focused-proof/$mode-instrumentation.txt"
for n in sent-jpg sent-mp4 received-jpg received-mp4 rapid-double-open viewer-before-recreate viewer-after-recreate; do
  test -s "focused-proof/$mode-$n.png" || { echo "Missing actual compositor proof $n"; exit 1; }
done
adb exec-out screencap -p > "focused-proof/$mode-end.png"
# Remove ONLY our two synthetic debug packages on this verified disposable
# GitHub-hosted AVD. Official signed upgrade below never clears/uninstalls either version.
timeout --kill-after=5s 60s adb uninstall io.personal.filemanager.test | grep -Fxq Success
timeout --kill-after=5s 60s adb uninstall io.personal.filemanager | grep -Fxq Success
if [[ $mode == tv ]]; then
  timeout --kill-after=15s 900s bash tools/verify_ota_candidate.sh | tee "focused-proof/$mode-signed.txt"
else
  timeout --kill-after=15s 900s python3 tools/release_upgrade.py \
      --previous "$PREVIOUS_APK" --next "$CANDIDATE_APK" \
      --certificate-file tools/release-signing.sha256 --report focused-proof/RELEASE_UPGRADE.json \
      | tee "focused-proof/$mode-signed.txt"
fi
