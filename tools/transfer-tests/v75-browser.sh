#!/usr/bin/env bash
set -euo pipefail
mkdir -p browser-v75-proof
scratch=$(mktemp -d)
pid=""
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
  if [[ -f "$scratch/browser.png" ]]; then cp "$scratch/browser.png" browser-v75-proof/; fi
  rm -rf "$scratch"
}
trap cleanup EXIT
mkdir "$scratch/classes"
"$JAVA_HOME/bin/javac" --release 17 -d "$scratch/classes" app/src/main/java/io/personal/filemanager/data/transfer/*.java tools/transfer-tests/*.java
"$JAVA_HOME/bin/keytool" -genkeypair -alias fixture -keyalg RSA -keysize 2048 -validity 1 -keystore "$scratch/tls.p12" -storetype PKCS12 -storepass fixture-only -keypass fixture-only -dname CN=localhost
"$JAVA_HOME/bin/java" -cp "$scratch/classes" io.personal.filemanager.data.transfer.BrowserFixtureServer "$scratch" "$PWD/app/src/main/assets/transfer" > browser-v75-proof/server.log 2>&1 &
pid=$!
for i in $(seq 1 30);do [[ -s "$scratch/port" ]]&&break;sleep 1;done
test -s "$scratch/port"
export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
npm install --prefix "$scratch/node" --no-save --no-audit --no-fund playwright
export NODE_PATH="$scratch/node/node_modules"
export CHROMIUM="$(command -v google-chrome || command -v chromium || true)"
if [[ -z "$CHROMIUM" ]];then
  "$scratch/node/node_modules/.bin/playwright" install chromium
fi
node tools/transfer-tests/browser-check.js "$scratch" 2>&1 | tee browser-v75-proof/browser.log
