#!/usr/bin/env bash
set -euo pipefail
role=$1
case "$role" in phone|tablet|tv) ;; *) exit 2;; esac
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
mkdir -p nexus-evidence
protected_code=$(PYTHONPATH=tools python3 -c 'from nexus_release_version import protected_identity; from pathlib import Path; print(protected_identity(Path("app/build.gradle.kts").read_text())[0])')
if [[ "$protected_code" == 76 ]]; then
  # The exact signed v76 candidate changes only wide layout + TV file
  # selection. Keep the three original role gates, real PNGs and manifests,
  # and run actual changed paths; do not re-transfer previously accepted
  # 290 MiB or repeat unrelated link/vault/Drive operations.
  python3 -m py_compile tools/transfer-tests/v76_accept.py
  if [[ "$role" == tv ]]; then
    : "${NEXUS_V76_STABLE_APK:?Missing exact published v69 baseline}"
    : "${NEXUS_V76_MANUAL_APK:?Missing exact previously delivered v75 baseline}"
    adb shell wm size 1920x1080; adb shell wm density 240
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard || true
    python3 tools/transfer-tests/v76_accept.py tv nexus-evidence/tv
  elif [[ "$role" == tablet ]]; then
    python3 tools/nexus-qa/avd_startup.py prepare landscape nexus-evidence/tablet-startup-diagnostics/before-install
    adb install -g -r "$apk"
    adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
    for orientation in landscape portrait; do
      python3 tools/nexus-qa/avd_startup.py launch "$orientation" "nexus-evidence/tablet-startup-diagnostics/tablet-$orientation"
      python3 tools/transfer-tests/v76_accept.py "tablet-$orientation" "nexus-evidence/tablet-$orientation"
    done
  else
    adb install -g -r "$apk"
    adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard || true
    adb shell wm size 1080x2400; adb shell wm density 420
    adb shell settings put system accelerometer_rotation 0
    adb shell settings put system user_rotation 0
    python3 tools/transfer-tests/v76_accept.py phone nexus-evidence/phone
  fi
  exit 0
fi
if [[ "$role" == tablet ]]; then
  python3 tools/nexus-qa/avd_startup.py prepare landscape nexus-evidence/tablet-startup-diagnostics/before-install
fi
if [[ "$role" == phone ]]; then
  protected_code=$(PYTHONPATH=tools python3 -c 'from nexus_release_version import protected_identity; from pathlib import Path; print(protected_identity(Path("app/build.gradle.kts").read_text())[0])')
  if [[ "$protected_code" == 70 ]]; then
    # Separate disposable debug fixture before installing ANY signed baseline.
    # This never uninstalls/clears the subsequent signed upgrade installation.
    : "${NEXUS_BATCH_TESTS_DIR:?Missing exact v70 instrumentation artifact}"
    : "${NEXUS_BATCH_TEST_ARTIFACT:?Missing digest-verified v70 test identity}"
    bash tools/nexus-qa/batch-device.sh "$NEXUS_BATCH_TESTS_DIR"
  fi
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
fi
adb install -g -r "$apk"
# Only emulator-owned synthetic fixtures; no Google identity or personal files.
if [[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') -ge 30 ]]; then
  adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
fi
if [[ "$role" != tablet ]]; then
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard || true
fi
for orientation in $(case "$role" in tablet) echo 'landscape portrait';; *) echo native;; esac); do
  case "$role:$orientation" in
    phone:*) layout=phone; adb shell wm size 1080x2400; adb shell wm density 420; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0;;
    tv:*) layout=tv; adb shell wm size 1920x1080; adb shell wm density 240;;
    tablet:landscape) layout=tablet-landscape;;
    tablet:portrait) layout=tablet-portrait;;
  esac
  if [[ "$role" == tablet ]]; then
    if ! python3 tools/nexus-qa/avd_startup.py launch "$orientation" "nexus-evidence/tablet-startup-diagnostics/$layout"; then
      failed=1
      echo "::error::Actual tablet startup failed for $layout; dependent routes not run, diagnostic evidence retained"
      continue
    fi
  else
    sleep 1
  fi
  python3 tools/nexus-qa/visual.py "$layout" "nexus-evidence/$layout" || failed=1
done
# Preserve ALL original published-stable direct acceptance above. On the exact
# vc69 release only, add a small phone check of the actual owner-installed vc68
# using the same disposable emulator after the original proof was recorded.
if [[ "$role" == phone && "${failed:-0}" == 0 ]]; then
  protected_code=$(PYTHONPATH=tools python3 -c 'from nexus_release_version import protected_identity; from pathlib import Path; print(protected_identity(Path("app/build.gradle.kts").read_text())[0])')
  if [[ "$protected_code" == 69 ]]; then
    bash tools/nexus-qa/manual_vc68_upgrade.sh || failed=1
  fi
fi
exit "${failed:-0}"
