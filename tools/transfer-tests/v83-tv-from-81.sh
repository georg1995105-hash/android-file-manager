#!/usr/bin/env bash
# Test exact signed candidate from dist, BEFORE publishing it.
set -Eeuo pipefail
trap 'echo "TV upgrade failed at line $LINENO" >&2' ERR
PKG=io.personal.filemanager
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
cp previous-signed/RELEASE_IDENTITY.json "$TMP/old.json"
readarray -t old < <(python3 - "$TMP/old.json" <<'PY'
import json,re,sys
r=json.load(open(sys.argv[1]))[0]
assert r['package']=='io.personal.filemanager' and r['signature_verified'] and not r['debuggable']
assert re.fullmatch(r'personal-file-manager-[0-9A-Za-z.]+-release-vc\d+-universal\.apk',r['file'])
assert re.fullmatch(r'[a-f0-9]{64}',r['sha256'])
print(r['file']);print(r['sha256']);print(r['version_code'])
PY
)
readarray -t new < <(python3 - <<'PY'
import json,re
r=json.load(open('dist/RELEASE_IDENTITY.json'))[0]
assert r['package']=='io.personal.filemanager' and r['signature_verified'] and not r['debuggable']
assert re.fullmatch(r'personal-file-manager-[0-9A-Za-z.]+-release-vc\d+-universal\.apk',r['file'])
print(r['file']);print(r['sha256']);print(r['version_code'])
PY
)
test "${new[2]}" -gt "${old[2]}"
test "${old[2]}" = 81 && test "${new[2]}" = 83 || exit 1
cp "$PREVIOUS_APK" "$TMP/old.apk"
echo "Verifying signed v81 -> v83 using pinned archives"
printf '%s  %s\n' "${old[1]}" "$TMP/old.apk" | sha256sum -c -
printf '%s  %s\n' "${new[1]}" "dist/${new[0]}" | sha256sum -c -
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30
python3 - "$TMP/old.apk" "dist/${new[0]}" <<'PY'
from pathlib import Path
import sys
from tools.release_signing import build_tools, inspect, pinned_certificate
expected = pinned_certificate("tools/release-signing.sha256")
tools = build_tools()
for arg, code in zip(sys.argv[1:], (81, 83), strict=True):
    print(f"Verifying TV APK {code} using {tools.name} on API 30", flush=True)
    metadata = inspect(Path(arg), expected, tools)
    if metadata["version_code"] != code:
        raise ValueError(f"Unexpected version for TV APK {code}")
    print(f"Verified package, pinned signature, alignment and version {code}", flush=True)
PY
adb install -r "$TMP/old.apk"
oldInfo=$(adb shell dumpsys package "$PKG")
grep -q "versionCode=${old[2]} " <<<"$oldInfo"
uidOld=$(adb shell pm list packages -U "$PKG" | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -1)
test -n "$uidOld"
adb shell am start -W -n "$PKG/.MainActivity"
adb shell am force-stop "$PKG"
adb install -r "dist/${new[0]}"
newInfo=$(adb shell dumpsys package "$PKG")
grep -q "versionCode=${new[2]} " <<<"$newInfo"
uidNew=$(adb shell pm list packages -U "$PKG" | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -1)
test "$uidOld" = "$uidNew"
adb shell am start -W -n "$PKG/.MainActivity"
for attempt in {1..15}; do
  adb shell dumpsys activity activities > ota-activity.txt
  if grep -Eq 'mResumedActivity:.*io\.personal\.filemanager/\.MainActivity|topResumedActivity=ActivityRecord.*io\.personal\.filemanager/\.MainActivity|ResumedActivity: ActivityRecord.*io\.personal\.filemanager/\.MainActivity' ota-activity.txt; then break; fi
  sleep 1
done
grep -Eq 'mResumedActivity:.*io\.personal\.filemanager/\.MainActivity|topResumedActivity=ActivityRecord.*io\.personal\.filemanager/\.MainActivity|ResumedActivity: ActivityRecord.*io\.personal\.filemanager/\.MainActivity' ota-activity.txt
sleep 2
adb exec-out screencap -p > ota-screen.png
python3 tools/transfer-tests/verify-inline-pairing.py tv "$TMP/transfer-proof"
echo "PASS: verified signed candidate, upgraded vc${old[2]} -> vc${new[2]} without uninstall, same UID"
