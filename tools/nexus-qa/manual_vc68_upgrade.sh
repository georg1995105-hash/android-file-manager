#!/usr/bin/env bash
# Additive exact manual vc68 -> final vc69 proof; original direct vc67 -> final acceptance is already recorded.
set -euo pipefail
pkg=io.personal.filemanager
old="$RUNNER_TEMP/nexus-owner-vc68.apk"
new="$RUNNER_TEMP/nexus-signed.apk"
out=nexus-evidence
[[ "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]
[[ "$NEXUS_MANUAL_VC68_SHA" == 1b6b35afdd8a929716294eb87072ded96ec40c05553d63ceb6f6d85424b999ba ]]
printf '%s  %s\n' "$NEXUS_MANUAL_VC68_SHA" "$old" | sha256sum -c -
printf '%s  %s\n' "$NEXUS_APK_SHA" "$new" | sha256sum -c -
# This can run only AFTER the unchanged full direct published-stable baseline acceptance.
python3 - <<'PY'
import os,json
from pathlib import Path
m=json.load(open("nexus-evidence/phone/manifest.json"))
assert m["sourceSha"]==os.environ["NEXUS_SOURCE_SHA"] and m["apkSha256"]==os.environ["NEXUS_APK_SHA"]
assert all(x["status"]=="pass" for x in m["checks"])
assert any(x["check"]=="verify_upgrade" and x["status"]=="pass" for x in m["checks"])
b=json.load(open("nexus-evidence/phone-vc67-before/manifest.json"))
assert b["apkSha256"]=="0aebc5bdc6ea3cc6a788d3e5d30188a432ebdb380b8712efebd52b9bcae15e1e"
assert any(x["check"]=="seed_vc67" and x["status"]=="pass" for x in b["checks"])
PY
old_dump() {
  adb shell dumpsys package "$pkg" | tr -d '\r'
}
first_install() {
  old_dump | awk '/firstInstallTime=/ && !seen { sub(/^[ ]*/,""); print; seen=1 }'
}
uid() {
  adb shell pm list packages -U "$pkg" | tr -d '\r' | sed -n 's/^package:io\.personal\.filemanager .*uid:\([0-9]*\).*/\1/p'
}
old_dump | grep 'versionCode=69 ' >/dev/null
# Only this clean, already-used QA emulator's synthetic application data after its
# original direct proof. A fresh exact vc68 installation is required; no downgrade
# or use of the owner's device/files. The additive upgrade itself is always install -r.
adb uninstall "$pkg"
adb install -g "$old"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
old_dump | grep 'versionCode=68 ' >/dev/null
before="$(first_install)";old_uid="$(uid)";test -n "$before";test -n "$old_uid"
printf 'Nexus manual vc68 retained-data fixture.\n' > "$RUNNER_TEMP/nexus-manual-vc68-fixture.txt"
adb push "$RUNNER_TEMP/nexus-manual-vc68-fixture.txt" /sdcard/Download/nexus-manual-vc68-fixture.txt
NEXUS_SOURCE_SHA=24d42e76adfb30c13ce3aa2ddb2327a385fcf322 NEXUS_APK_SHA="$NEXUS_MANUAL_VC68_SHA" \
 python3 tools/nexus-qa/manual_vc68_upgrade.py "$out/phone-manual-vc68-before" before
adb install -r -g "$new"
old_dump | grep 'versionCode=69 ' >/dev/null
after="$(first_install)";new_uid="$(uid)"
[[ "$before" == "$after" && "$old_uid" == "$new_uid" ]] || { echo "Manual vc68 upgrade did not retain the same install UID/time"; exit 1; }
adb shell appops get --uid "$pkg" MANAGE_EXTERNAL_STORAGE | grep allow > "$out/manual-vc68-appop-after.txt"
python3 tools/nexus-qa/manual_vc68_upgrade.py "$out/phone-manual-vc68-after" after
python3 - "$before" "$after" "$old_uid" "$new_uid" <<'PY'
import json,os,sys
from pathlib import Path
a=Path("nexus-evidence/phone-manual-vc68-before")
b=Path("nexus-evidence/phone-manual-vc68-after")
ma=json.load(open(a/"manifest.json"));mb=json.load(open(b/"manifest.json"))
assert ma["sourceSha"]=="24d42e76adfb30c13ce3aa2ddb2327a385fcf322" and ma["apkSha256"]==os.environ["NEXUS_MANUAL_VC68_SHA"]
assert mb["sourceSha"]==os.environ["NEXUS_SOURCE_SHA"] and mb["apkSha256"]==os.environ["NEXUS_APK_SHA"]
assert all(x["status"]=="pass" for m in (ma,mb) for x in m["checks"])
assert any(x["check"]=="seed" for x in ma["checks"]) and any(x["check"]=="verify" for x in mb["checks"])
proof={"previousCode":68,"nextCode":69,"oldSource":ma["sourceSha"],"oldApkSha256":ma["apkSha256"],"sourceSha":mb["sourceSha"],"apkSha256":mb["apkSha256"],"sameInstallTime":sys.argv[1]==sys.argv[2],"sameUid":sys.argv[3]==sys.argv[4],"retained":json.load(open(b/"manual68-retention.json"))}
Path("nexus-evidence/manual-vc68-upgrade-proof.json").write_text(json.dumps(proof,indent=2))
PY
