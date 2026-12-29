#!/usr/bin/env bash
# Exact signed-APK remaining acceptance; invoked after prior evidence import/artifacts.py/setup.
# Canonical official phone35 and TV30 profiles, ADB identity before guest boot.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-}" = github-hosted
D="$RUNNER_TEMP/files81"; export ANDROID_AVD_HOME="$D/lan-avds"
# The standard emulator launches its own netsimd. All boots share its ordinary
# temporary namespace; do not start a daemon or create a substitute network.
export ANDROID_TMP="$D/netsim-tmp"
src=tools/transfer-tests/v81
mkdir -p "$D" "$ANDROID_AVD_HOME" "$ANDROID_TMP" files81-evidence
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
test -r "$D/baseline.apk" && test -r "$D/candidate.apk" && test -r "$D/identity.json"
test -r /dev/kvm && test -w /dev/kvm
# Match the existing signed lane; no tablet or baseline UI/history replay.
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
bash "$src/fixture/build.sh" "$D/fixture.apk"
create(){ echo no | avdmanager create avd --force -n "$1" -k "$2" -d "$3"; printf '\ndisk.dataPartition.size=2600M\n' >> "$ANDROID_AVD_HOME/$1.avd/config.ini"; }
boot(){
 local name="$1" port="$2" cam="${3:-none}" s="emulator-$2"
 emulator "@$name" -port "$port" -feature WiFiPacketStream -accel on -cores 2 -memory 2048 -no-window -gpu swiftshader -noaudio -no-snapshot -no-boot-anim -camera-back "$cam" -camera-front none >"$D/$name.log" 2>&1 &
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
stop(){
 adb -s "emulator-$1" emu kill >/dev/null
 for i in $(seq 1 60);do if ! adb devices | grep -q "^emulator-$1[[:space:]]";then sleep 1;return;fi;sleep 1;done
 return 1
}
create lan-phone "$phone" pixel_7
create lan-tv "$tv" tv_1080p
# First complete boot establishes the single shared SDK-started netsimd.
boot lan-phone 5554 none
for i in $(seq 1 15);do
 ps -eo pid=,comm= | awk '$2=="netsimd" || $2=="netsim"{print $1}' >"$D/first-netsim.pid"
 if test "$(wc -l <"$D/first-netsim.pid")" = 1;then break;fi
 sleep 1
done
# Second guest joins the same namespace after the first guest and daemon settle.
boot lan-tv 5556 none
adb -s emulator-5556 shell pm list features | grep -F 'android.software.leanback' >/dev/null
export FILES81_EMULATOR_VERSION="$ver"
py=/usr/bin/python3
"$py" "$src/lan_topology.py" initial || { echo 'Shared topology is not established; stop before app installs.';exit 2; }
# The two normal APKs are installed and updated in these same guests.
diag_rc=0
"$py" "$src/lan_diag.py" || diag_rc=$?
# Native stages must see the exact in-place candidate on both guests.
# Continue independent checks after a missed discovery, but never if the
# installation was not verified or there is no distinct initial topology.
"$py" - <<'PY2'
import json,pathlib
p=pathlib.Path('files81-evidence/lan-diag.json')
r=json.loads(p.read_text())
for role in ('phone','tv'):
 old=r['phases']['0.13.32'][role]['install']; new=r['phases']['0.13.33'][role]['install']
 assert old['vc']==80 and new['vc']==81 and old['uid']==new['uid'] and old['first']==new['first']
PY2
for s in emulator-5554 emulator-5556; do
 adb -s "$s" install "$D/fixture.apk" | grep -F Success >/dev/null
done
# Stop and uninstall only the independent observation fixture before real
# product discovery. Keep the separately named, ordinary share/VPN fixture.
for s in emulator-5554 emulator-5556; do
 adb -s "$s" shell am force-stop test.files81.lan
 adb -s "$s" uninstall test.files81.lan | grep -F Success >/dev/null
done
near_rc=0;rotation_rc=0;camera_rc=0;pair_rc=0;frames_rc=0
"$py" "$src/scenario.py" nearby || near_rc=$?
# Preserve the two installed candidates; reboot only the phone's emulator,
# with the official imagefile camera and exactly the same WiFiPacketStream.
stop 5554
"$py" "$src/scenario.py" rotation || rotation_rc=$?
if test "$rotation_rc" = 0 && test -s "$D/camera.png";then
 boot lan-phone 5554 "imagefile:$D/camera.png" || camera_rc=$?
 if test "$camera_rc" = 0;then "$py" "$src/lan_topology.py" camera || camera_rc=$?;fi
 if test "$camera_rc" = 0;then
  "$py" "$src/scenario.py" pair || pair_rc=$?
 else pair_rc=125
 fi
else pair_rc=125;camera_rc=125
fi
# Frame verification is independent of scan/transfer success.
if test -s "$D/private-rotation.mp4" && test -s "$D/rotation-index.json";then
 "$py" "$src/scenario.py" frames || frames_rc=$?
else frames_rc=125
fi
printf '{"diagnostic":%s,"nearby":%s,"rotationCapture":%s,"cameraTopology":%s,"pairTransfer":%s,"frames":%s}\n' "$diag_rc" "$near_rc" "$rotation_rc" "$camera_rc" "$pair_rc" "$frames_rc" > files81-evidence/lan-remaining-status.json
cp "$D/identity.json" files81-evidence/identity.json
printf 'Current lane only: two official emulator guests, exact signed .32 -> .33, native Nearby/QR/transfer/VPN/frames where independently observed. No physical device or arbitrary VPN/lockdown acceptance. Prior baseline/layout/tablet evidence belongs to run 52605553235, only if verified by the prior-evidence importer.\n' >> files81-evidence/scope.txt
if test "$diag_rc" = 0 && test "$near_rc" = 0 && test "$rotation_rc" = 0 && test "$camera_rc" = 0 && test "$pair_rc" = 0 && test "$frames_rc" = 0;then
 # A canonical combined summary is valid only after the independent importer
 # supplied the exact prior run's evidence; the provenance verifier checks hashes.
 "$py" - <<'PY3'
import json,pathlib
out=pathlib.Path('files81-evidence')
a=json.loads((out/'artifacts.json').read_text())
assert a['schema']==1 and a['prior_device_phase'] and a['current_phase']
rows=[json.loads(line) for line in (out/'checks.jsonl').read_text().splitlines() if line.strip()]
assert sum(bool(row.get('origin')) for row in rows)>=13
PY3
 printf 'PASS: current signed phone/TV LAN, native scan, Android sharesheet bytes and restarts, QR frame gate.\nCombined evidence: prior run 52605553235 supplied the verified baseline bytes and phone/tablet/TV geometry + same-install gates; this run supplied the outstanding LAN/QR/send/restart/VPN/frame gates.\nPASS: signed in-place phone, tablet, TV + one native scan, Android sharesheet bytes and restarts.\n' >> files81-evidence/scope.txt
else
 echo 'One or more current gates failed; see retained evidence.';exit 2
fi
