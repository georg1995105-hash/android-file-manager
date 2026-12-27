#!/usr/bin/env bash
set -euo pipefail
PKG=io.personal.filemanager
mkdir -p tv-zoom-proof
adb install -g "$OLD_APK"
adb shell dumpsys package "$PKG" > tv-zoom-proof/old-package.txt
grep -q 'versionCode=76' tv-zoom-proof/old-package.txt
adb install -r -g "$NEW_APK"
adb shell dumpsys package "$PKG" > tv-zoom-proof/new-package.txt
grep -q 'versionCode=77' tv-zoom-proof/new-package.txt
grep -m1 'userId=' tv-zoom-proof/old-package.txt > tv-zoom-proof/old-uid.txt
grep -m1 'userId=' tv-zoom-proof/new-package.txt > tv-zoom-proof/new-uid.txt
cmp tv-zoom-proof/old-uid.txt tv-zoom-proof/new-uid.txt
echo 'PASS exact signed .28 -> .29 install without uninstall, same userId' | tee tv-zoom-proof/overlay.txt
unset APK_PATH
python3 tools/tv_v77_zoom_probe.py
