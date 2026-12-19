# Photo Mitra build evidence

The 3 December 2026 internal APK includes wallet callback/import and request lifecycle changes, foreground gallery refresh, native scan progress, updated native sharing and RAM-only reuse of foreground match decisions. `:androidApp:assembleDebug` and APK signature verification passed. Tests, lint, screenshots and device runtime checks are deferred at the founder’s request. The exported checksum is in [verification summary](verification-summary.json).

The remaining evidence on this page is historical.

## Verified native build

The complete normal Gradle run passed **77 core tests, 9 Android JVM tests and 39 emulator tests**, with debug assembly and strict lint successful. It used the isolated PhotoFriends_UI Android 16/API36 arm64 AVD. No physical phone or real-user face dataset was used.

Verified components:

- Photo-first native gallery, five explicitly labelled licensed sample images, actual MediaStore thumbnails, full-screen preview and independent gallery scroll restoration.
- Detector-only Find faces, with exact-URI revalidation before/after inference, Activity epoch guards and bitmap release ordered after native use.
- Actual OpenCV YuNet/SFace inference against generated fictional portraits. Repeatable features are a wiring smoke test, not face accuracy, identity or liveness evidence. Single-face enrollment rejects group images before extracting identity features.
- Optional local self-reference consent, separate Save, encrypted storage and Delete. Save/Delete are ordered across Activity recreation; photo analysis cannot block storage deletion. No portrait or URI is persisted by local face setup.
- Enrollment codec bounds, owner binding, rotating Keystore keys, atomic-file read-back, corrupt/truncated ciphertext rejection, missing-key failure, cross-owner rejection, concurrency and deletion of file variants/owner keys.
- Owner/recipient/photo-revision sharing history, durable handoff ordering, rollback and undo. Native chooser tests use synthetic JPEGs and temporary read grants; they do not prove WhatsApp delivery.
- Offline pairing uses a signed, recipient-encrypted reference file, comparison codes and a single-use invitation. Tests exercised separate Android Keystore identities, replay rejection, replacement and removal on one emulator.
- Real gallery scan and friend screen tested with fictional photos inserted through MediaStore. An individual portrait and group matched; the other subject alone stayed out. The test changed selection, recreated the Activity, invoked the Android chooser, returned with one photo still pending, added a new photo, reopened the app and used Undo. A second test rejected a stale approved-friend version and an image replaced under the same URI. The encrypted ledger agreed with the displayed states.
- The current foreground scan covers the newest 150 permitted photos and supports up to 100 selections per handoff. Background indexing, older-photo pagination, identity/liveness testing, delivery in a third-party chat and accuracy on consenting real users are unverified.

## Signup source transition

The user narrowed signup to **email and phone only**. New native screens/gateway are in source. Firebase Auth25 requires Kotlin2.4 metadata; the documented higher-KGP classpath override selects2.4.21 while retaining AGP9.2 and Gradle9.4.1. The build, strict lint and default-configuration email/phone device tests passed. Provider setup and delivery are deferred.

The account provider is not configured by default. Firebase initialization is disabled until explicit public client configuration is present; real phone authentication needs an additional opt-in. No cloud project, account, verification email, real SMS or paid resource was created by this checkpoint. The new source includes network permission for authentication; older statements that the current source has no network permission are superseded. See [signup limits/setup](SIGNUP.md).

The cached compiler fallback passed **71 pure tests** after the signup validators were added. It uses the previously cached Kotlin2.2 compiler; this does not type-check Firebase Android sources or package an APK. Its Android mode fails explicitly because it lacks the new Gradle-resolved classpath.

Official toolchain references: [AGP higher-KGP override](https://developer.android.com/build/releases/agp-9-0-0-release-notes#runtime-dependency-kgp), [Kotlin compatibility](https://kotlinlang.org/docs/gradle-configure-project.html).

## Runtime/model records

SDK/model source commit, byte counts, checksums and declared licences are in [third-party records](third-party/README.md). The selected SDK's arm64 native libraries have16KB ELF segment alignment; the checkpoint APK also passed `zipalign -c -P 16 -v 4`. A physical16KB-page device has not been tested. Declared model licences do not independently resolve training provenance questions or establish legal clearance.

## Visual and preview evidence

The photo-first screenshots are under `docs/screenshots/redesign-*`; detector captures use only the fictional test portraits. The initially named large-text-landscape face capture was found to be portrait, so its filename alone is not landscape evidence. The capture workflow now checks dimensions and explicitly requests the test Activity's orientation before accepting a landscape image.

The localhost browser viewer shows actual emulator frames and is read-only. Its earlier root/status/frame, unknown-route, Host/origin and cross-site checks passed; server code is unchanged. The expanded live friend grid was opened and visually observed in the in-app browser. Screenshots use clearly labelled fictional portraits. It is a development viewer, not a web recreation of the app.

The friend grid uses the original photo aspect ratio in each tile so a group photo is not cropped to one person. Dark protection behind the system controls preserves legibility in either theme. After this visual-only change, debug build, strict lint and the three actual viewer device checks passed again. In landscape, the Send action stays in a fixed sidebar dock while large titles can scroll. Screenshot capture waits for both real thumbnails and Send after configuration changes, and temporarily fixes the isolated emulator to user rotation.

Bounded security and trust review traced pairing input bounds/signatures, the one-time invitation, recipient-only encryption, on-phone Keystore storage, exact photo content/revision rechecks and the current friend approval version through Send. Matching workers stop at permission loss or a changed reference. The UI can remove a friend and undo local sharing intent. Exported pairing files remain where the user saved them. Pairing files require the two participants to compare codes. The internal threshold is a test operating point and needs calibration before broad use.

Remaining release evidence includes real-provider signup/delivery/recovery/deletion, camera enrollment, consented accuracy/false-match evaluation, TalkBack interaction, physical-device performance, account-backed friend discovery, two-physical-device pairing, load tests and production privacy/security review. No one-lakh-user capacity or sponsorship outcome is established.

## Ethereum identity checkpoint

Seven EIP-712 tests, including the canonical official Ethereum Mail digest, passed. Three new Android checks exercised a correct synthetic EOA signature, wrong/replaced requests, replay rejection, restart persistence and the real wallet screen/cancellation. The complete 118-test build passed strict lint. Local signature testing uses disposable in-memory keys. Real wallet app signing, contract wallets and any on-chain deployment are unverified. [Design and boundaries](ETHEREUM.md).

## Wallet-backed friend references

The complete 125-test checkpoint passed with the wallet certificate encrypted inside the device-signed pairing reply. Five new core tests cover the exact-device binding, malformed certificates, freshness, historical reload and legacy files. Two new Android tests exercise the real Keystore/store and the native file-picker-to-approval flow. Changed-wallet confirmation and remembered-wallet downgrade rejection also passed. The native approval/consent test passed again after adding the explicit default-off checkbox assertion. Actual screenshots are wallet-pairing-approval.png and wallet-pairing-consent.png. All wallets, keys and face vectors in these tests are disposable synthetic fixtures.
