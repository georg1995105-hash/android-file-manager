#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 28
adb install -g "$OLD_APK"
adb shell dumpsys package "$pkg" > tv-zoom-proof/old-package.txt
grep -q 'versionCode=77' tv-zoom-proof/old-package.txt
adb shell am start -W -n "$pkg/.MainActivity" | tee tv-zoom-proof/old-start.txt
grep -q 'Status: ok' tv-zoom-proof/old-start.txt
# An untouched original in the application's existing receive path survives the update.
d='/sdcard/Download/Передача/qa78-signed-upgrade'
adb shell "mkdir -p '$d'; printf 'disposable exact signed upgrade fixture' > '$d/fixture.txt'"
adb shell "sha256sum '$d/fixture.txt'" > tv-zoom-proof/fixture-before.txt
adb shell am force-stop "$pkg"
adb install -r -g "$NEW_APK"
adb shell dumpsys package "$pkg" > tv-zoom-proof/new-package.txt
grep -q 'versionCode=78' tv-zoom-proof/new-package.txt
grep -m1 'userId=' tv-zoom-proof/old-package.txt > tv-zoom-proof/old-uid.txt
grep -m1 'userId=' tv-zoom-proof/new-package.txt > tv-zoom-proof/new-uid.txt
cmp tv-zoom-proof/old-uid.txt tv-zoom-proof/new-uid.txt
adb shell "sha256sum '$d/fixture.txt'" > tv-zoom-proof/fixture-after.txt
cmp tv-zoom-proof/fixture-before.txt tv-zoom-proof/fixture-after.txt
echo 'PASS exact signed .29 -> .30, same UID, media fixture unchanged' | tee tv-zoom-proof/overlay.txt
unset APK_PATH
python3 tools/transfer-tests/v78-final-signed-focus.py
