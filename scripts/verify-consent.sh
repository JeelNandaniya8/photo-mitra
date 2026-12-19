#!/bin/sh
# Fresh disposable emulators only. Never target an existing Firebase project.
set -eu
cd "$(dirname "$0")/.."
test "$(node -p 'process.versions.node.split(".")[0]')" = 22
test -d local-friend-network/node_modules
tools="$PWD/.tooling/firebase-local"
mkdir -p "$tools/config"
jar="${FIRESTORE_EMULATOR_BINARY_PATH:-$HOME/.cache/firebase/emulators/cloud-firestore-emulator-v1.22.0.jar}"
# firebase-tools v15.30.0 downloadableEmulatorInfo.json
hash=9b6498b7f62714d67f48f59b3818883cd682dbcd46b9f59511de81c97bb5166c
node -e 'const bytes = require("fs").readFileSync(process.argv[1]);
  require("assert").strictEqual(require("crypto").createHash("sha256").update(bytes).digest("hex"),process.argv[2])' "$jar" "$hash"
export FIRESTORE_EMULATOR_BINARY_PATH="$tools/firestore-1.22.0.jar"
if [ "$jar" != "$FIRESTORE_EMULATOR_BINARY_PATH" ]; then cp "$jar" "$FIRESTORE_EMULATOR_BINARY_PATH"; fi
export XDG_CONFIG_HOME="$tools/config" CI=true FIREBASE_CLI_DISABLE_UPDATE_CHECK=true
unset GOOGLE_APPLICATION_CREDENTIALS FIREBASE_TOKEN PM_LOCAL_ATTESTATION
test "$(firebase --version)" = 15.30.0
exec firebase emulators:exec --project demo-photo-mitra-auth --only auth,firestore,functions \
  --config firebase.friend-emulator.json \
  'node --test --test-name-pattern="fictional relay requires|metadata transaction rechecks|three authenticated accounts" local-friend-network/journey.test.js'
