#!/bin/sh
# Run in an isolated checkout with Node 22, JDK 17 and the SDK. No distribution task.
set -eu
test "$(node -p 'process.versions.node.split(".")[0]')" = 22
python3 scripts/source_preflight.py
python3 -B scripts/sbom/test_check.py
if [ "${1:-}" = "--install-locked" ]; then
  npm ci --engine-strict --prefix local-friend-network --ignore-scripts --no-audit --no-fund
fi
test -d local-friend-network/node_modules
./gradlew --dependency-verification strict :core:test :device-attestation:test :device-attestation:installDist \
  :androidApp:compileReleaseKotlin :androidApp:processReleaseMainManifest :androidApp:lintDebug
PM_ATTESTATION_FIXTURE_CP=$(./gradlew --dependency-verification strict -q :device-attestation:attestationFixtureClasspath | sed -n 's/^FIXTURE_CP=//p')
test -n "$PM_ATTESTATION_FIXTURE_CP"
export PM_ATTESTATION_FIXTURE_CP
node --test hosting/*.test.mjs local-friend-network/runtime-policy.test.js
python3 -B scripts/release_checks.py
sh -n hosting/build.sh
sh -n hosting/smoke.sh
sh -n hosting/container-probe.sh
node --check hosting/container-probe.mjs
node --check hosting/drain-probe.mjs
# Optional hosted-boundary integration only against already-running local emulators.
if [ "${PM_LOOPBACK_INTEGRATION:-}" = 1 ]; then
  FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 FIRESTORE_EMULATOR_HOST=127.0.0.1:8080 \
    node --test --test-skip-pattern='synthetic relay checkpoint fixture' local-friend-network/journey.test.js
fi
