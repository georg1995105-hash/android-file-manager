#!/usr/bin/env bash
# Focused real TLS batch lifecycle on the already-allocated disposable Android 17 AVD.
set -euo pipefail
dir=$1
pkg=io.personal.filemanager
testpkg=io.personal.filemanager.test
mkdir -p nexus-evidence
[[ $(adb shell getprop ro.build.version.sdk | tr -d '\r') == 37 ]]
# Refuse to touch an existing installation. This fixture precedes the stable APK.
packages=$(adb shell pm list packages | tr -d '\r')
if grep -Eq '^package:io\.personal\.filemanager(\.test)?$' <<< "$packages"; then
  echo 'Refusing instrumentation on a nonempty application installation' >&2
  exit 2
fi
cleanup() {
  adb uninstall "$testpkg" >/dev/null 2>&1 || true
  adb uninstall "$pkg" >/dev/null 2>&1 || true
}
trap cleanup EXIT
bash tools/check_debug_signatures.sh "$dir/app-universal-debug.apk" "$dir/app-debug-androidTest.apk"
printf 'Exact source %s; companion artifact %s\n' "$NEXUS_SOURCE_SHA" "$NEXUS_BATCH_TEST_ARTIFACT" | tee nexus-evidence/transfer-batch-instrumentation.log
adb install -g "$dir/app-universal-debug.apk"
adb install -g "$dir/app-debug-androidTest.apk"
adb shell appops set --uid "$pkg" MANAGE_EXTERNAL_STORAGE allow
adb shell am instrument -w -r -e class io.personal.filemanager.TransferBatchLifecycleTest "$testpkg/androidx.test.runner.AndroidJUnitRunner" | tee -a nexus-evidence/transfer-batch-instrumentation.log
grep -Fq 'OK (2 tests)' nexus-evidence/transfer-batch-instrumentation.log
! grep -Fq 'FAILURES!!!' nexus-evidence/transfer-batch-instrumentation.log
cleanup
trap - EXIT
packages=$(adb shell pm list packages | tr -d '\r')
if grep -Eq '^package:io\.personal\.filemanager(\.test)?$' <<< "$packages"; then
  echo 'Disposable instrumentation packs were not removed; stop before signed baseline' >&2
  exit 2
fi
