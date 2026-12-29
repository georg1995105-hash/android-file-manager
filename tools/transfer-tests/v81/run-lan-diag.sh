#!/usr/bin/env bash
# Exact signed-APK diagnostic only; invoked after v81/artifacts.py and workflow setup.
# Canonical official phone35 and TV30 profiles, ADB identity before guest boot.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-}" = github-hosted
D="$RUNNER_TEMP/files81"; export ANDROID_AVD_HOME="$D/lan-avds"
src=tools/transfer-tests/v81
mkdir -p "$D" "$ANDROID_AVD_HOME" files81-evidence
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
test -r "$D/baseline.apk" && test -r "$D/candidate.apk" && test -r "$D/identity.json"
test -r /dev/kvm && test -w /dev/kvm
# Match the existing signed lane, no tablet, camera, Android sharesheet or history replay.
phone='system-images;android-35;google_apis;x86_64'; tv='system-images;android-30;android-tv;x86'
sdkmanager --install emulator platform-tools "$phone"
python3 "$src/check_tv_image.py"
ver="$(emulator -version | sed -nE 's/.*[Ee]mulator version ([0-9]+\.[0-9]+(\.[0-9]+)?).*/\1/p' | head -1)"
test -n "$ver" && test "$(printf '%s\n' 36.5 "$ver" | sort -V | head -1)" = 36.5
adb start-server >/dev/null
test -s "$HOME/.android/adbkey.pub"
# Never target another already-running guest.
! adb devices | grep -Eq '^emulator-(5554|5556)[[:space:]]'
! adb devices | grep -Eq '^[^[:space:]]+[[:space:]]+(device|unauthorized|offline)$'
cleanup(){ for s in emulator-5554 emulator-5556; do adb -s "$s" emu kill >/dev/null 2>&1 || :; done; }
trap cleanup EXIT
# The separate fixture carries no Files signing material or product permission changes.
bash "$src/lan/build.sh" "$D/lan-fixture.apk"
create(){ echo no | avdmanager create avd --force -n "$1" -k "$2" -d "$3"; printf '\ndisk.dataPartition.size=2600M\n' >> "$ANDROID_AVD_HOME/$1.avd/config.ini"; }
boot(){
 local name="$1" port="$2" s="emulator-$2"
 emulator "@$name" -port "$port" -accel on -cores 2 -memory 2048 -no-window -gpu swiftshader -noaudio -no-snapshot -no-boot-anim -camera-back none -camera-front none >"$D/$name.log" 2>&1 &
 local pid=$! end=$((SECONDS+330))
 while test $SECONDS -lt "$end"; do
  kill -0 "$pid" || return 1
  if test "$(adb -s "$s" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1; then
   adb -s "$s" shell svc wifi enable
   for key in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb -s "$s" shell settings put global "$key" 0
   done
   printf 'Official guest %s booted using SDK ADB identity\n' "$name"
   return 0
  fi
  sleep 2
 done
 echo "Boot timeout for disposable $name"; return 1
}
create lan-phone "$phone" pixel_7
create lan-tv "$tv" tv_1080p
# Boot concurrently once the independent official AVD profiles are created.
boot lan-phone 5554 & p=$!
boot lan-tv 5556 & t=$!
rc=0
wait "$p" || rc=1
wait "$t" || rc=1
test "$rc" = 0
adb -s emulator-5556 shell pm list features | grep -F 'android.software.leanback' >/dev/null
FILES81_EMULATOR_VERSION="$ver" /usr/bin/python3 "$src/lan_diag.py"
