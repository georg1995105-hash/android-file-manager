#!/usr/bin/env bash
set -euo pipefail
out=transfer-v72-evidence
mkdir -p "$out"; pkg=io.personal.filemanager; runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 35 ]]
if adb shell pm list packages | tr -d '\r' | grep -Fxq "package:$pkg"; then echo "Refuse nonempty test AVD";exit 2;fi
trap 'rc=$?; if [[ $rc -ne 0 ]];then adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp" >"$out/focus.txt" || true; adb shell logcat -d -t 800 AndroidRuntime:E TestRunner:E "*:S" >"$out/crash.txt" || true; fi' EXIT
one(){ local -a v;mapfile -t v < <(find "$1" -name "$2" -type f); [[ ${#v[@]} == 1 ]] || { printf 'Expected one %s under %s, got %s\n' "$2" "$1" "${#v[@]}" >&2;return 1; }; printf '%s\n' "${v[0]}"; }
olddebug=$(one qa/old-debug 'app-universal-debug.apk')
newdebug=$(one qa/new 'app-universal-debug.apk')
instr=$(one qa/new 'app-debug-androidTest.apk')
old=$(one qa/old-signed '*.apk')
newsigned=$(find qa/new -type f -name '*.apk' ! -name 'app-universal-debug.apk' ! -name 'app-debug-androidTest.apk')
[[ -f "$newsigned" ]] # A single real signed candidate, no guesswork.
bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
cert=d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7
[[ $(sha256sum "$old" | cut -d' ' -f1) == 3813797784d233677658f5505066863281b69e6bba7f1e0c6feeab3d16e28182 ]]
python3 - "$old" "$newsigned" "$out" <<'PY'
import os,pathlib,sys,json,hashlib
old,new,out=map(pathlib.Path,sys.argv[1:])
def meta(f,src,v):return {"source":src,"version":v,"sha256":hashlib.sha256(f.read_bytes()).hexdigest()}
(out/"identity.json").write_text(json.dumps({"old":meta(old,"28babb7b2459c969cf93e526ca1d61759c6d38c4",71),"new":meta(new,os.environ["GITHUB_SHA"],72)},indent=2))
PY
cert_ok(){
  local path="$1"; local -a unique
  grep -Fxq 'Number of signers: 1' "$path" || return 1
  mapfile -t unique < <(sed -nE 's/^(Signer #1|V[1-4](\.[0-9]+)? Signer:) certificate SHA-256 digest: ([0-9a-fA-F]{64})$/\3/p' "$path" | tr '[:upper:]' '[:lower:]' | sort -u)
  [[ ${#unique[@]} == 1 && "${unique[0]}" == "$cert" ]]
}
for pair in "71:$old" "72:$newsigned";do
  code=${pair%%:*};file=${pair#*:};"$bt/apksigner" verify --verbose --print-certs "$file" >"$out/sign-$code.txt"
  cert_ok "$out/sign-$code.txt"
  "$bt/aapt2" dump badging "$file" >"$out/pkg-$code.txt"
  grep -Fq "package: name='$pkg' versionCode='$code'" "$out/pkg-$code.txt"
  sha256sum "$file" >>"$out/apk-sha256.txt"
done
bash tools/check_debug_signatures.sh "$olddebug" "$newdebug" "$instr"
adb shell wm size 1080x2340;adb shell wm density 420
adb install -g "$olddebug";adb install -g "$instr"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
runprobe(){ local mode=$1; adb shell am instrument -w -r -e mode "$mode" -e class io.personal.filemanager.TransferReconnectV72Test "$runner" | tee "$out/$mode.txt";grep -Fq 'OK (1 test)' "$out/$mode.txt";grep -Fq "metrics=mode=$mode " "$out/$mode.txt"; }
runprobe v71
adb install -g -r "$newdebug"
runprobe v72
adb shell am instrument -w -r -e class io.personal.filemanager.TransferReconnectV72UiTest "$runner" | tee "$out/ui.txt"
grep -Fq 'OK (1 test)' "$out/ui.txt"
grep -Fq 'metrics=ui_online_ms=' "$out/ui.txt"
# Remove only the two disposable debug fixtures; signed baseline -> candidate is in-place.
adb uninstall "$pkg.test";adb uninstall "$pkg"
adb install -g "$old";adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell dumpsys package "$pkg" >"$out/old-package.txt";adb shell pm list packages -U "$pkg" >"$out/old-uid.txt"
python3 tools/transfer-v72/upgrade_ui.py before "$out"
adb install -g -r "$newsigned"
adb shell dumpsys package "$pkg" >"$out/new-package.txt";adb shell pm list packages -U "$pkg" >"$out/new-uid.txt"
python3 tools/transfer-v72/upgrade_ui.py after "$out"
cmp "$out/old-uid.txt" "$out/new-uid.txt"
echo V72_TRUSTED_RECONNECT_PASS | tee "$out/result.txt"
