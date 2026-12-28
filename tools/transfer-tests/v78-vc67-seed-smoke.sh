#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
failed=0
  old="$RUNNER_TEMP/nexus-old-vc67.apk"
  oldsha=0aebc5bdc6ea3cc6a788d3e5d30188a432ebdb380b8712efebd52b9bcae15e1e
  base=https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/64a47091388a61c05edb2920ee1692f06bf9a728
  # Versioned baseline stored in the repository's existing content-addressed APK channel.
  curl --proto '=https' -fsSL --retry 2 "$base/personal-file-manager-0.13.19-release-vc67-universal.apk" -o "$old"
  printf '%s  %s\n' "$oldsha" "$old" | sha256sum -c -
  python3 tools/nexus-qa/candidate.py --apk "$old" 67 0.13.19 "$oldsha"
  adb install -g "$old"
  adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
  printf 'Nexus vc67 disposable, preserve these bytes.\n' > "$RUNNER_TEMP/nexus-vc67-fixture.txt"
  adb push "$RUNNER_TEMP/nexus-vc67-fixture.txt" /sdcard/Download/nexus-vc67-fixture.txt
  NEXUS_SOURCE_SHA=53a4422a051fcf27ed41d26ff31402e3f59d24c3 NEXUS_APK_SHA="$oldsha" \
    python3 tools/nexus-qa/visual.py phone nexus-evidence/phone-vc67-before --seed-vc67 || failed=1
  # A failed transfer fixture may still be compared after upgrade, but a failed
  # saved-link/settings seed cannot prove persistence. Do not install candidate
  # before validating that actual vc67 seed succeeded and survived restart.
  python3 -c 'import hashlib,json,pathlib,sys
m=json.load(open(sys.argv[1]))
assert m["device"]=="phone-vc67-before" and m["apkSha256"]==sys.argv[2] and m["sourceSha"]=="53a4422a051fcf27ed41d26ff31402e3f59d24c3"
assert any(c["check"]=="seed_vc67" and c["status"]=="pass" for c in m["checks"]),"vc67 seed failed: upgrade cannot establish persistence"
rows=[x for x in m["screens"] if x["name"]=="vc67-seeded-link-persisted"]
assert len(rows)==1 and (pathlib.Path(sys.argv[1]).parent/rows[0]["file"]).is_file(),"missing saved-link persistence proof BEFORE upgrade"
assert hashlib.sha256((pathlib.Path(sys.argv[1]).parent/rows[0]["file"]).read_bytes()).hexdigest()==rows[0]["sha256"],"seed screenshot digest changed"' nexus-evidence/phone-vc67-before/manifest.json "$oldsha"
exit "$failed"
