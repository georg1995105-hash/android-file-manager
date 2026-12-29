#!/usr/bin/env bash
# GitHub-hosted CI, private fresh emulator data only. No signing of Files, installed grants, production access, or OTA.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-github-hosted}" = github-hosted
D="$RUNNER_TEMP/files81"; export ANDROID_AVD_HOME="$D/avds"
src=tools/transfer-tests/v81; mkdir -p "$D" "$ANDROID_AVD_HOME" files81-evidence
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
echo 'physical Android/VPN gateway, TV remote hardware and lockdown are not exercised' > files81-evidence/scope.txt
cleanup() { for s in emulator-5554 emulator-5556 emulator-5558; do adb -s "$s" emu kill >/dev/null 2>&1 || :; done; }
trap cleanup EXIT
py=/usr/bin/python3
"$py" -c 'from PIL import Image; from pyzbar.pyzbar import decode'
test -r /dev/kvm && test -w /dev/kvm
sdkmanager --install emulator platform-tools 'system-images;android-35;google_apis;x86_64'
if [[ "${FILES81_MOBILE_ONLY:-false}" != true ]]; then
tv='system-images;android-30;android-tv;x86'
"$py" "$src/check_tv_image.py"
ver="$(emulator -version | sed -nE 's/.*[Ee]mulator version ([0-9]+\.[0-9]+(\.[0-9]+)?).*/\1/p' | head -1)"
test -n "$ver" && test "$(printf '%s\n' 36.5 "$ver" | sort -V | head -1)" = 36.5 || { echo 'Emulator 36.5+ shared Wi-Fi is required'; exit 1; }
printf 'emulator=%s\ntv=%s\n' "$ver" "$tv" >> files81-evidence/scope.txt
fi
# Establish the disposable hosted runner's ordinary emulator ADB identity before the first guest boots.
# No image modification, device authorization override, external device, or exported key.
test "$RUNNER_ENVIRONMENT" = github-hosted && test "$GITHUB_ACTIONS" = true
adb start-server >/dev/null
test -s "$HOME/.android/adbkey.pub" || { echo 'Missing SDK-generated ephemeral ADB public key before emulator start'; exit 1; }
adb devices >/dev/null
bash "$src/fixture/build.sh" "$D/fixture.apk"
create(){ echo no | avdmanager create avd --force -n "$1" -k "$2" -d "$3"; printf '\ndisk.dataPartition.size=2600M\n' >> "$ANDROID_AVD_HOME/$1.avd/config.ini"; }
phone='system-images;android-35;google_apis;x86_64'
create phone81 "$phone" pixel_7
boot(){
 local name="$1" port="$2" cam="$3" s="emulator-$2"
 emulator "@$name" -port "$port" -accel on -cores 2 -memory 2048 -no-window -gpu swiftshader -noaudio -no-snapshot -no-boot-anim -camera-back "$cam" -camera-front none >"$D/$name.log" 2>&1 &
 local pid=$! end=$((SECONDS+330))
 local ready=false
 while test $SECONDS -lt "$end"; do
  kill -0 "$pid" || { echo "Official emulator $name exited before boot"; return 1; }
  if test "$(adb -s "$s" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1; then ready=true; break; fi; sleep 2
 done
 if test "$ready" != true; then
  echo "Boot timeout on disposable $name"; adb devices -l
  grep -Ei 'adb|unauthori|KVM|error:|failed|out of memory' "$D/$name.log" | grep -Eiv 'key|token|password|certificate|fingerprint|-----' | tail -10 || :
  return 1
 fi
 echo "Official $name booted, local ADB authorized by Android SDK"
 adb -s "$s" shell svc wifi enable
 for key in window_animation_scale transition_animation_scale animator_duration_scale;do adb -s "$s" shell settings put global "$key" 0;done
}
stop(){
 adb -s "emulator-$1" emu kill >/dev/null
 for i in $(seq 1 60);do if ! adb devices | grep -q "^emulator-$1[[:space:]]";then sleep 1;return;fi;sleep 1;done
 return 1
}
if [[ "${FILES81_MOBILE_ONLY:-false}" == true ]]; then
 boot phone81 5554 none
 "$py" "$src/scenario.py" old-phone
 "$py" "$src/scenario.py" phone-upgrade
 stop 5554
 td=pixel_tablet
 avdmanager list device > "$D/devices"
 if ! grep -Fq '"pixel_tablet"' "$D/devices"; then td=pixel_c; fi
 create tablet81 "$phone" "$td";boot tablet81 5558 none
 "$py" "$src/scenario.py" tablet
 cp "$D/identity.json" files81-evidence/identity.json
 echo 'PHONE/TABLET ONLY; no television, live QR pair, or release approval.' >> files81-evidence/scope.txt
 exit 0
fi
# Independent official AVD: no simulated resize of the original phone and no copying trusted state.
td=pixel_tablet
avdmanager list device > "$D/devices"
if ! grep -Fq '"pixel_tablet"' "$D/devices"; then td=pixel_c; fi
create tablet81 "$phone" "$td";boot tablet81 5558 none
"$py" "$src/scenario.py" tablet
stop 5558
# These are independent of TV boot. Preserve the same phone data for the eventual native QR pairing.
boot phone81 5554 none
"$py" "$src/scenario.py" old-phone
"$py" "$src/scenario.py" phone-upgrade
create tv81 "$tv" tv_1080p
boot tv81 5556 none
adb -s emulator-5556 shell pm list features | grep -F 'android.software.leanback' > /dev/null
"$py" "$src/scenario.py" tv
"$py" "$src/scenario.py" nearby
stop 5554
"$py" "$src/scenario.py" rotation
boot phone81 5554 "imagefile:$D/camera.png"
pair_rc=0;frames_rc=0
"$py" "$src/scenario.py" pair || pair_rc=$?
"$py" "$src/scenario.py" frames || frames_rc=$?
stop 5554;stop 5556
cp "$D/identity.json" files81-evidence/identity.json
test "$pair_rc" -eq 0 && test "$frames_rc" -eq 0 || { echo "Observed failure: paired=$pair_rc frames=$frames_rc";exit 1; }
printf 'PASS: signed in-place phone, tablet, TV + one native scan, Android sharesheet bytes and restarts.\n' >> files81-evidence/scope.txt
