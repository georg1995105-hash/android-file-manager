#!/usr/bin/env bash
# Topology-only mode proves actual WiFi TAP behavior without a Files APK.
# Full mode remains the previous signed acceptance, gated on that same topology.
# Canonical official phone35 and TV30 profiles, ADB identity before guest boot.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-}" = github-hosted
MODE="${1:-signed-remaining}"
case "$MODE" in signed-remaining|topology-only|phone-wifi-signed) ;; *) exit 2;; esac
if test "$MODE" = topology-only;then export F81_TOPOLOGY_ONLY=1;else export F81_TOPOLOGY_ONLY=0;fi
D="$RUNNER_TEMP/files81"; export ANDROID_AVD_HOME="$D/lan-avds"
export ANDROID_TMP="$D/netsim-tmp"
src=tools/transfer-tests/v81
mkdir -p "$D" "$ANDROID_AVD_HOME" "$ANDROID_TMP" files81-evidence
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
if test "$MODE" != topology-only;then
 test -r "$D/baseline.apk" && test -r "$D/candidate.apk" && test -r "$D/identity.json"
fi
source "$src/lan/host-l2.sh"
OWN_EMULATORS=0
cleanup(){
 local rc=$?
 trap - EXIT
 if test "$OWN_EMULATORS" = 1;then
  for s in emulator-5554 emulator-5556; do adb -s "$s" emu kill >/dev/null 2>&1 || :; done
 fi
 l2_cleanup
 F81_FINAL_RC="$rc" F81_MODE="$MODE" python3 - <<'PY'
import os,json,pathlib
out=pathlib.Path('files81-evidence')
def load(name):
 p=out/name
 try:return json.loads(p.read_text())
 except Exception:return {}
a=load('lan-topology-preflight.json');b=load('lan-topology-initial.json');c=load('lan-topology-peer-probe.json')
d=load('lan-topology-camera.json');e=load('lan-topology-camera-peer-probe.json')
fallback={}
for phase in ('mixed','phone-pair-tap','phone-pair-ethernet','phone-pair-shared-wifi'):
 t=load('lan-topology-'+phase+'.json');p=load('lan-topology-'+phase+'-peer-probe.json')
 if t or p:fallback[phase]={'distinctTopology':t.get('verified') is True,'bilateralSocketAndNsd':p.get('bilateralProof') is True}
r={'mode':os.environ['F81_MODE'],'exit':int(os.environ['F81_FINAL_RC']),
   'hostReady':a.get('ready') is True,'initialDistinctRealWlan':b.get('verified') is True,
   'initialBilateralSocketAndNsd':c.get('bilateralProof') is True,
   'cameraHostTopologyVerified':d.get('verified') if d else None,
   'cameraBilateralSocketAndNsd':e.get('bilateralProof') if e else None,
   'productAcceptanceRun':os.environ['F81_MODE'] in ('signed-remaining','phone-wifi-signed'),
   'alternateProfilesNotCanonicalTvWifiProof':fallback,
   'fallbackPlan':load('lan-topology-fallback-plan.json'),
   'twoPhoneWifiAddressPreflight':load('lan-topology-phone-wifi.json').get('verified') is True,
   'twoPhoneWifiBilateralIdentityAndNsdProof':load('lan-topology-phone-wifi-peer-probe.json').get('bilateralProof') is True,
   'twoPhoneWifiCameraAddressPreflight':load('lan-topology-phone-wifi-camera.json').get('verified'),
   'twoPhoneWifiSignedStatus':load('phone-wifi-signed-status.json')}
(out/'lan-topology-summary.json').write_text(json.dumps(r,indent=2))
PY
 exit "$rc"
}
trap cleanup EXIT
# Host capability and installed DHCP implementation must exist before SDK image work.
l2_preflight
test -r /dev/kvm && test -w /dev/kvm
# Match the existing signed lane; no tablet or baseline UI/history replay.
phone='system-images;android-35;google_apis;x86_64'; tv='system-images;android-30;android-tv;x86'
sdkmanager --install emulator platform-tools "$phone"
if test "$MODE" != phone-wifi-signed;then python3 "$src/check_tv_image.py";fi
# All system libraries come from the already exercised GitHub-hosted signed-UI runner setup.
# Android Emulator keeps private Qt/device libraries in its own SDK; include them for ldd only.
emu_root="$ANDROID_HOME/emulator"
qemu="$emu_root/qemu/linux-x86_64/qemu-system-x86_64"
test -x "$qemu"
sdk_dirs="$(find "$emu_root/lib64" -type f -name '*.so*' -printf '%h\n' | sort -u | paste -sd:)"
test -n "$sdk_dirs"
missing="$(env LD_LIBRARY_PATH="$sdk_dirs${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" ldd "$qemu" | awk '/=> not found/{print $1}')"
if test -n "$missing"; then printf 'Missing Android Emulator runtime libraries: %s\n' "$missing";exit 127;fi
emulator -version >/dev/null
ver="$(emulator -version | sed -nE 's/.*[Ee]mulator version ([0-9]+\.[0-9]+(\.[0-9]+)?).*/\1/p' | head -1)"
test -n "$ver" && test "$(printf '%s\n' 36.5 "$ver" | sort -V | head -1)" = 36.5
adb start-server >/dev/null
test -s "$HOME/.android/adbkey.pub"
# Never target another already-running guest.
! adb devices | grep -Eq '^emulator-(5554|5556)[[:space:]]'
! adb devices | grep -Eq '^[^[:space:]]+[[:space:]]+(device|unauthorized|offline)$'
OWN_EMULATORS=1
# Exactly one owned local L2 backend, with no external link.
l2_setup
# The separate companion carries no Files APK or production signing material.
bash "$src/lan/build.sh" "$D/lan-fixture.apk"
if test "$MODE" != topology-only;then bash "$src/fixture/build.sh" "$D/fixture.apk";fi
create(){ echo no | avdmanager create avd --force -n "$1" -k "$2" -d "$3"; printf '\ndisk.dataPartition.size=2600M\n' >> "$ANDROID_AVD_HOME/$1.avd/config.ini"; }
boot(){
 local name="$1" port="$2" cam="${3:-none}" s="emulator-$2" tap backend="${4:-wifi-tap}"
 if test "$port" = 5554;then tap="$TAP_P";elif test "$port" = 5556;then tap="$TAP_T";else return 1;fi
 local -a network
 case "$backend" in
  wifi-tap) network=(-feature VirtioWifi,-WiFiPacketStream -wifi-tap "$tap");;
  ethernet) network=(-feature -WiFiPacketStream -net-tap "$tap");;
  shared-wifi) network=(-feature WiFiPacketStream);;
  *) return 1;;
 esac
 emulator "@$name" -port "$port" "${network[@]}" -accel on -cores 2 -memory 2048 -no-window -gpu swiftshader -noaudio -no-snapshot -no-boot-anim -camera-back "$cam" -camera-front none >"$D/$name.log" 2>&1 &
 local pid=$! duration=330
 if test "$MODE" = topology-only || test "$MODE" = phone-wifi-signed;then duration=160;fi
 local end=$((SECONDS+duration))
 printf '%s\n' "$pid" >"$D/owned-emu-$port.pid" 
 while test $SECONDS -lt "$end"; do
  if ! kill -0 "$pid" 2>/dev/null;then echo "Owned guest $name exited before boot";return 1;fi
  if test "$(adb -s "$s" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1; then
   if test "$backend" != ethernet;then adb -s "$s" shell svc wifi enable >/dev/null 2>&1 || :;fi
   for key in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb -s "$s" shell settings put global "$key" 0 >/dev/null 2>&1 || :
   done
   printf 'Official guest %s booted using SDK ADB identity\n' "$name"
   return 0
  fi
  sleep 2
 done
 echo "Boot timeout for disposable $name"
 kill -TERM "$pid" 2>/dev/null || :
 return 1
}
stop(){
 local port="$1" target="emulator-$1" pid
 adb -s "$target" emu kill >/dev/null 2>&1 || :
 for i in $(seq 1 12);do if ! adb devices | grep -q "^$target[[:space:]]";then sleep 1;return 0;fi;sleep 1;done
 # Only an emulator child whose process ID we created in this fresh local runner.
 if test -s "$D/owned-emu-$port.pid";then
  pid="$(cat "$D/owned-emu-$port.pid")"
  if [[ "$pid" =~ ^[0-9]+$ ]] && test "$(ps -o ppid= -p "$pid" | tr -d ' ')" = "$$";then
   kill -TERM "$pid" 2>/dev/null || :
  fi
 fi
 for i in $(seq 1 12);do if ! adb devices | grep -q "^$target[[:space:]]";then sleep 1;return 0;fi;sleep 1;done
 return 1
}
# New narrow signed lane: only two actual API35 phone userdata/AVD profiles.
# Never enter the TV/layout/baseline receive replay below.
if test "$MODE" = phone-wifi-signed;then
 export FILES81_EMULATOR_VERSION="$ver"
 py=/usr/bin/python3
 # Both APK files have been verified by the existing immutable artifact gate.
 # Prior signed geometry/same-install/baseline-byte proof must be imported;
 # this lane will not fabricate or re-run those earlier observations.
 "$py" - <<'PYPRIOR'
import json,pathlib
out=pathlib.Path('files81-evidence')
a=json.loads((out/'artifacts.json').read_text())
assert a['schema']==1 and a['prior_device_phase'] and a['current_phase']
rows=[json.loads(line) for line in (out/'checks.jsonl').read_text().splitlines() if line.strip()]
assert sum(bool(row.get('origin')) for row in rows)>=13
PYPRIOR
 test -f "$src/scenario-phone-pair.py"
 test ! -e "$D/camera.png" && test ! -e "$D/phone-qr-index.json" && test ! -e "$D/private-rotation.mp4"
 # Use two separate ordinary phone profiles and retain their actual Android Build.MODEL.
 profile2=pixel_7
 avdmanager list device >"$D/phone-devices"
 if grep -Fq '"pixel_6"' "$D/phone-devices";then profile2=pixel_6;fi
 create lan-phone "$phone" pixel_7
 create lan-phone2 "$phone" "$profile2"
 rc_boot1=0;rc_boot2=0
 boot lan-phone 5554 none wifi-tap || rc_boot1=$?
 boot lan-phone2 5556 none wifi-tap || rc_boot2=$?
 rc_topology=0
 "$py" "$src/lan_topology.py" phone-wifi || rc_topology=$?
 if test "$rc_boot1" != 0 || test "$rc_boot2" != 0 || test "$rc_topology" != 0;then
  echo 'Two phone WLAN address preflight unconfirmed; no Files installed.';exit 2
 fi
 # Only the independent companion package is present, in both ordinary guest UIDs.
 # Its proof independently matches Android Network, distinct addresses, two
 # private random fixture identity hashes and four cross-observed challenge hashes.
 for s in emulator-5554 emulator-5556;do
  adb -s "$s" install "$D/lan-fixture.apk" >/dev/null 2>&1 || :
 done
 "$py" "$src/lan_topology_peer.py" phone-wifi || { echo 'Bilateral phone NSD/socket identity proof incomplete; no Files installed.';exit 2; }
 "$py" - <<'PYGATE'
import json,pathlib
p=pathlib.Path('files81-evidence')
t=json.loads((p/'lan-topology-phone-wifi.json').read_text())
r=json.loads((p/'lan-topology-phone-wifi-peer-probe.json').read_text())
assert t['verified'] and t['distinctIPv4'] and t['guestMacAccessAttempted'] is False
assert set(t['profiles'])=={'phone1','phone2'} and all(x['api']==35 and x['interface']=='wlan0' for x in t['profiles'].values())
assert r['bilateralProof'] and r['distinctGuestIdentityHashesVerified'] and r['crossPeerIdentityAndNonceEchoVerified'] and r['distinctChallengeHashesVerified']
PYGATE
 # No Files APK has been installed by this runner. The product scenario
 # now performs only exact signed candidate install and native ordinary UI.
 pre_rc=0;camera_rc=125;pair_rc=125;frames_rc=125
 "$py" "$src/scenario-phone-pair.py" pre-camera || pre_rc=$?
 # If an independent nearby leg failed but the real QR frame is ready,
 # continue independent pair/frames; final status still preserves all failures.
 if test -s "$D/camera.png" && test -s "$D/phone-qr-index.json";then
  camera_rc=0
  stop 5554 || camera_rc=$?
  if test "$camera_rc" = 0;then boot lan-phone 5554 "imagefile:$D/camera.png" wifi-tap || camera_rc=$?;fi
  if test "$camera_rc" = 0;then "$py" "$src/lan_topology.py" phone-wifi-camera || camera_rc=$?;fi
  # The same phone1 userdata must survive; phone2 QR UI is untouched.
  # The native scenario checks same candidate UID/firstInstall and the exact still-displayed QR.
  if test "$camera_rc" = 0;then
   pair_rc=0
   "$py" "$src/scenario-phone-pair.py" pair || pair_rc=$?
  fi
 fi
 if test -s "$D/private-rotation.mp4" && test -s "$D/phone-qr-index.json";then
  frames_rc=0
  "$py" "$src/scenario-phone-pair.py" frames || frames_rc=$?
 fi
 printf '{"topology":0,"preCamera":%s,"cameraTopology":%s,"pairTransfer":%s,"frames":%s}\n' \
  "$pre_rc" "$camera_rc" "$pair_rc" "$frames_rc" > files81-evidence/phone-wifi-signed-status.json
 cp "$D/identity.json" files81-evidence/identity.json
 printf 'Current run: two official phone API35 guests on an isolated Wi-Fi TAP LAN, exact signed .33 candidate. Prior run 52605553235 independently supplied signed .32/.33 install, phone/tablet/TV geometry and baseline bytes via verified provenance. Current run did not test a TV transfer, physical devices, commercial VPN or Android lockdown.\n' >> files81-evidence/scope.txt
 if test "$pre_rc" = 0 && test "$camera_rc" = 0 && test "$pair_rc" = 0 && test "$frames_rc" = 0;then
  printf 'PASS: signed candidate two-phone Wi-Fi native pairing, Android sharesheet bytes and restarts, bounded VPN and QR frame gates. Not a TV transfer acceptance.\n' >> files81-evidence/scope.txt
  exit 0
 fi
 echo 'One or more current two-phone product gates failed; retain exact separate evidence.'
 exit 2
fi
create lan-phone "$phone" pixel_7
create lan-tv "$tv" tv_1080p
# Both guests use distinct SDK virtio-wifi TAP backends on the already prepared bridge.
boot_phone_rc=0;boot_tv_rc=0
boot lan-phone 5554 none || boot_phone_rc=$?
boot lan-tv 5556 none || boot_tv_rc=$?
export FILES81_EMULATOR_VERSION="$ver"
py=/usr/bin/python3
# One per-phase diagnostic, preserving each guest even if its sibling lacks WLAN.
probe_phase(){
 local phase="$1" s
 "$py" "$src/lan_topology.py" "$phase" || return 2
 for s in emulator-5554 emulator-5556;do
  if ! adb -s "$s" shell pm list packages test.files81.lan | grep -Fxq 'package:test.files81.lan';then
   adb -s "$s" install "$D/lan-fixture.apk" >/dev/null 2>&1 || :
  fi
 done
 "$py" "$src/lan_topology_peer.py" "$phase"
}
primary_rc=0
probe_phase initial || primary_rc=$?
if test "$primary_rc" != 0 && test "$MODE" = topology-only;then
 # A bounded, evidence-selected alternate. No app, no new VM/service; no fallback is TV-WLAN proof.
 net_tap_help="$(emulator -help-all 2>&1 || true)"
 net_tap_ok=false
 if grep -Eq -- '-net-tap( |<)' <<< "$net_tap_help";then net_tap_ok=true;else
  net_tap_help="$(emulator -help-net-tap 2>&1 || true)"
  if grep -Eiq 'TAP interface|tap network|net-tap' <<< "$net_tap_help" && ! grep -Eiq 'unknown|invalid option|no help' <<< "$net_tap_help";then net_tap_ok=true;fi
 fi
 "$py" - "$net_tap_ok" "$boot_phone_rc" "$boot_tv_rc" <<'PYPLAN'
import json,pathlib,sys
o=pathlib.Path('files81-evidence');p=o/'lan-topology-initial.json'
try:a=json.loads(p.read_text())
except Exception:a={}
x=a.get('selectedIPv4',{});g=a.get('guests',{});m=a.get('actualMacObserved',{})
phone_ok=bool(x.get('phone') and m.get('phone') and g.get('phone',{}).get('api')==35)
tv_wifi_ok=bool(x.get('tv') and m.get('tv'))
ether=bool(g.get('phone',{}).get('interfaces',{}).get('eth0',{}).get('present'))
tap_supported=sys.argv[1]=='true'
choice='phone-pair-tap' if phone_ok else ('phone-pair-ethernet' if ether and tap_supported else 'phone-pair-shared-wifi')
plan={'initialBootCodes':{'phone':int(sys.argv[2]),'tv':int(sys.argv[3])},
      'phoneWlanLeaseObserved':phone_ok,'tvWlanLeaseObserved':tv_wifi_ok,
      'phoneEthInterfaceObserved':ether,'sdkEthernetTapHelpObserved':tap_supported,
      'tryMixed':bool(phone_ok and not tv_wifi_ok and tap_supported and int(sys.argv[3])==0),
      'phonePairPhase':choice,'canonicalTvWifiUnproven':True}
(o/'lan-topology-fallback-plan.json').write_text(json.dumps(plan,indent=2))
PYPLAN
 mixed="$("$py" -c 'import json;print(str(json.load(open("files81-evidence/lan-topology-fallback-plan.json"))["tryMixed"]).lower())')"
 if test "$mixed" = true;then
  if stop 5556;then
   boot lan-tv 5556 none ethernet || :
   probe_phase mixed || :
  fi
 fi
 choice="$("$py" -c 'import json;print(json.load(open("files81-evidence/lan-topology-fallback-plan.json"))["phonePairPhase"])')"
 # Separate pair of actual phone35 system images. Never rename a TV result as phone or vice versa.
 if stop 5556;then
  create lan-phone2 "$phone" pixel_7
  case "$choice" in
   phone-pair-tap)
    boot lan-phone2 5556 none wifi-tap || :
    probe_phase "$choice" || :
    ;;
   phone-pair-ethernet)
    if stop 5554;then
     boot lan-phone 5554 none ethernet || :
     boot lan-phone2 5556 none ethernet || :
     probe_phase "$choice" || :
    fi
    ;;
   phone-pair-shared-wifi)
    if stop 5554;then
     export ANDROID_TMP="$D/netsim-fresh-phonepair";mkdir -p "$ANDROID_TMP"
     boot lan-phone 5554 none shared-wifi || :
     boot lan-phone2 5556 none shared-wifi || :
     probe_phase "$choice" || :
    fi
    ;;
  esac
 fi
 echo 'Canonical phone35/TV30 WLAN unconfirmed. Alternate evidence, if any, is separate.'
 exit 2
fi
test "$primary_rc" = 0 && test "$boot_phone_rc" = 0 && test "$boot_tv_rc" = 0 || { echo 'No canonical phone/TV proof; stop before Files.';exit 2; }
if test "$MODE" = topology-only;then
 # Optional bounded camera-backend reboot proof, not a QR/Files acceptance.
 if test "${FILES81_TOPOLOGY_CAMERA_REBOOT:-false}" = true;then
  "$py" - <<'PYIMG'
# Private neutral test frame solely to exercise official imagefile-camera boot.
import struct,zlib,os,pathlib
w,h=640,480
def chunk(t,b):return struct.pack('>I',len(b))+t+b+struct.pack('>I',zlib.crc32(t+b)&0xffffffff)
raw=(b'\0'+b'\x80'*w*3)*h
p=pathlib.Path(os.environ['RUNNER_TEMP'])/'files81'/'topology-neutral.png'
p.write_bytes(b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+chunk(b'IDAT',zlib.compress(raw))+chunk(b'IEND',b''))
PYIMG
  stop 5554
  boot lan-phone 5554 "imagefile:$D/topology-neutral.png"
  "$py" "$src/lan_topology.py" camera
  "$py" "$src/lan_topology_peer.py" camera
 fi
 echo 'Only the two disposable independent Wi-Fi guests were tested; no Files APK or release evidence.'
 exit 0
fi
# Full lane's existing install routine requires pristine app/fixture package names.
for s in emulator-5554 emulator-5556;do adb -s "$s" uninstall test.files81.lan | grep -F Success >/dev/null;done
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
# with the official imagefile camera and exactly the same owned WiFi TAP.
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
