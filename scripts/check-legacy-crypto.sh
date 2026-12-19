#!/bin/sh
# Existing internal debug + androidTest builds on an isolated disposable AVD only.
set -eu
serial=${1:?specify emulator serial}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
device() { adb -s "$serial" "$@"; }
prop() { device shell getprop "$1" | tr -d '\r'; }
test "$(prop ro.kernel.qemu)" = 1
api=$(prop ro.build.version.sdk)
case "$api" in 29|30) ;; *) exit 2 ;; esac
test "$(prop ro.product.cpu.abi)" = arm64-v8a
test "$(device emu avd name | head -1 | tr -d '\r')" = "PM_BC187_$api"
pkg=org.jeelunbound.photofriends
classes="$pkg.auth.ReferenceFoundationTest#pinnedReceiverAndVaultIsolation"
classes="$classes,$pkg.EncryptedEnrollmentStoreTest#freshStoreRestoresConsentAndReplacementRotatesAndCleansTheKey"
classes="$classes,$pkg.pairing.PairedFriendStoreTest#approvedKeystoreReplySurvivesReopeningAndRemovalRejectsReplay"
classes="$classes,$pkg.ethereum.EthereumIdentityStoreTest#exactWalletSignatureSurvivesRestartAndChallengeIsConsumed"
result=$(device shell am instrument -w -r -e class "$classes" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r')
printf '%s\n' "$result" | grep -E 'keystore_api|key_protection|OK \(|FAILURES|Error|Exception'
printf '%s\n' "$result" | grep -q "^INSTRUMENTATION_STATUS: keystore_api=$api$"
test "$(printf '%s\n' "$result" | grep -c '^INSTRUMENTATION_STATUS_CODE: 0$')" = 4
printf '%s\n' "$result" | grep -q '^OK (4 tests)$'
