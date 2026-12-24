#!/usr/bin/env bash
set -euo pipefail
role=$1
case "$role" in phone|tablet|tv) ;; *) exit 2;; esac
pkg=io.personal.filemanager
apk="$RUNNER_TEMP/nexus-signed.apk"
printf '%s  %s\n' "$NEXUS_APK_SHA" "$apk" | sha256sum -c -
v=$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -1)
"$v" verify --print-certs "$apk" | grep -iq 'd282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7'
if [[ "$role" == phone ]]; then
  old="$RUNNER_TEMP/nexus-old-vc67.apk"
  oldsha=0aebc5bdc6ea3cc6a788d3e5d30188a432ebdb380b8712efebd52b9bcae15e1e
  base=https://raw.githubusercontent.com/georg1995105-hash/android-file-manager/64a47091388a61c05edb2920ee1692f06bf9a728
  # Versioned baseline stored in the repository's existing content-addressed APK channel.
  curl --proto '=https' -fsSL --retry 2 "$base/personal-file-manager-0.13.19-release-vc67-universal.apk" -o "$old"
  printf '%s  %s\n' "$oldsha" "$old" | sha256sum -c -
  c=$( "$v" verify --print-certs "$old" | awk '/^Signer #[0-9]+ certificate SHA-256 digest:/{print $NF}' )
  test "$c" = 'd282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7'
  badging=$( "$(dirname "$v")/aapt2" dump badging "$old" )
  echo "$badging" | grep -Eq "^package: name='io.personal.filemanager' versionCode='67' versionName='0.13.19'"
  ! grep -q '^application-debuggable' <<<"$badging"
  "$(dirname "$v")/zipalign" -c -P 16 4 "$old"
  adb install -g "$old"
  adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
  printf 'Nexus vc67 disposable, preserve these bytes.\n' > "$RUNNER_TEMP/nexus-vc67-fixture.txt"
  adb push "$RUNNER_TEMP/nexus-vc67-fixture.txt" /sdcard/Download/nexus-vc67-fixture.txt
  NEXUS_SOURCE_SHA=53a4422a051fcf27ed41d26ff31402e3f59d24c3 NEXUS_APK_SHA="$oldsha" \
    python3 tools/nexus-qa/visual.py phone nexus-evidence/phone-vc67-before --seed-vc67
fi
adb install -g -r "$apk"
# Only emulator-owned synthetic fixtures; no Google identity or personal files.
if [[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') -ge 30 ]]; then
  adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
fi
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard || true
mkdir -p nexus-evidence
for orientation in $(case "$role" in tablet) echo 'landscape portrait';; *) echo native;; esac); do
  case "$role:$orientation" in
    phone:*) layout=phone; adb shell wm size 1080x2400; adb shell wm density 420; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0;;
    tv:*) layout=tv; adb shell wm size 1920x1080; adb shell wm density 240;;
    tablet:landscape) layout=tablet-landscape; adb shell wm size 1000x1600; adb shell wm density 180; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1;;
    tablet:portrait) layout=tablet-portrait; adb shell wm size 1000x1600; adb shell wm density 180; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0;;
  esac
  sleep 1
  python3 tools/nexus-qa/visual.py "$layout" "nexus-evidence/$layout" || failed=1
done
exit "${failed:-0}"
