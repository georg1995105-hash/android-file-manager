#!/usr/bin/env bash
set -euo pipefail
pkg=io.personal.filemanager
testpkg=io.personal.filemanager.test
dir="$RUNNER_TEMP/transfer-v71"
out=transfer-v71-evidence
mkdir -p "$out"
cp "$dir/identity.json" "$out/"
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 35 ]]
printf 'device=disposable Android 35 AVD; model=%s\n' "$(adb shell getprop ro.product.model | tr -d '\r')" > "$out/device.txt"
adb shell wm size 1080x2340
adb shell wm density 420
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
# Separate debug fixture before installing ANY signed baseline.
packages=$(adb shell pm list packages | tr -d '\r')
if grep -Eq '^package:io\.personal\.filemanager(\.test)?$' <<< "$packages"; then
 echo "Refuse a nonempty disposable AVD" >&2; exit 2
fi
bash tools/check_debug_signatures.sh "$dir/app-universal-debug.apk" "$dir/app-debug-androidTest.apk"
adb install -g "$dir/app-universal-debug.apk"
adb install -g "$dir/app-debug-androidTest.apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell am instrument -w -r -e class io.personal.filemanager.TransferV71ScenarioTest,io.personal.filemanager.TransferV71UiTest "$testpkg/androidx.test.runner.AndroidJUnitRunner" | tee "$out/focused-instrumentation.txt"
grep -Fq 'OK (2 tests)' "$out/focused-instrumentation.txt"
! grep -Fq 'FAILURES!!!' "$out/focused-instrumentation.txt"
# Debug fixture uninstall only. Signed baseline then remains the same installation.
adb uninstall "$testpkg"
adb uninstall "$pkg"
adb install -g "$dir/old.apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell dumpsys package "$pkg" > "$out/old-package.txt"
adb shell pm list packages -U "$pkg" > "$out/old-uid.txt"
python3 tools/transfer-v71-qa/upgrade.py before "$out"
adb install -g -r "$dir/new.apk"
adb shell dumpsys package "$pkg" > "$out/new-package.txt"
adb shell pm list packages -U "$pkg" > "$out/new-uid.txt"
python3 tools/transfer-v71-qa/upgrade.py after "$out"
echo 'V71_FOCUSED_PASS: real trusted transfer URI results and QR/source UI; same signed installation + saved data and setting.' | tee "$out/result.txt"
