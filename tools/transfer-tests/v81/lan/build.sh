#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true && test "${RUNNER_ENVIRONMENT:-}" = github-hosted
src="$(cd "$(dirname "$0")" && pwd)"
d="$(mktemp -d "${RUNNER_TEMP:?}/files-lan-fixture.XXXXXX")"; dst="${1:?}"
mkdir -p "$d/classes" "$d/dex"
sdk="$(find "$ANDROID_HOME/platforms" -name android.jar | sort -V | tail -1)"
bt="$(dirname "$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -1)")"
"$bt/aapt2" link -I "$sdk" --manifest "$src/AndroidManifest.xml" -o "$d/empty.apk"
javac -source 8 -target 8 -classpath "$sdk" -d "$d/classes" "$src/Probe.java" "$src/TopologyProbe.java"
jar cf "$d/classes.jar" -C "$d/classes" .
"$bt/d8" --lib "$sdk" --min-api 30 --output "$d/dex" "$d/classes.jar"
(cd "$d/dex" && zip -q "$d/empty.apk" classes.dex)
"$bt/zipalign" -f 4 "$d/empty.apk" "$d/aligned.apk"
keytool -genkeypair -keystore "$d/ephemeral.p12" -storepass android -keypass android -alias fixture -keyalg RSA -keysize 2048 -validity 1 -dname CN=Disposable-LAN-Fixture -noprompt >/dev/null 2>&1
"$bt/apksigner" sign --ks "$d/ephemeral.p12" --ks-pass pass:android --out "$dst" "$d/aligned.apk"
