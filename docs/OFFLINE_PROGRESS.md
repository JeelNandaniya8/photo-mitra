# Verification resumed

Local freeze. See [final tracker](FINAL_COMPLETION_TRACKER.md) for the isolated build, SBOM and paused preview evidence. No Android behavior changes or repeat device suites in this pass.

21 November 2026. The earlier cached-compiler-only checkpoint is now superseded by normal Gradle and Android emulator verification. The automatic approval usage-limit blocker has cleared.

The source foundations now compiled and tested normally are:

- Independent device/sample gallery scroll positions, including Activity recreation.
- Owner-bound, immutable, bounded `PhotoMatchPlanner` decisions across approved references and per-recipient photo revisions.
- `GalleryIndexPlanner` page/complete-listing semantics, scope/model invalidation and stale-result checks. Atomic embedding persistence and Android change detection still need implementation.
- Synthetic index-to-match-to-share/undo integration tests.
- Pinned OpenCV Android/YuNet/SFace adapter, with native detection/features exercised against two generated fictional portraits. The actual viewer uses detector-only Find faces.

The complete normal run passed **46 core tests, 6 Android JVM tests and 14 emulator tests**, with debug assemble and strict lint successful. This is inference-wiring evidence, not real-user face accuracy, liveness, enrollment, friend services or public-launch readiness. Later lifecycle hardening and enrollment storage have separate verification before the next export; use `verification-summary.json` for the currently exported APK.

The offline checker remains a fallback. Use it only for compatible pure Kotlin checks. The Android path needs the full Gradle classpath.

`.preview-build-paused` remains present during manual build/device work. Resume the watcher only after checks, evidence and the exported APK agree. That earlier APK had no network permission. Later APKs include network access for optional signup.

## Signup source transition

Email/phone signup now adds the Firebase SDK and network permission, with provider configuration absent and real SMS explicitly disabled. Normal Android verification uses Kotlin 2.4.21. The cached Kotlin 2.2.10 fallback still checks compatible pure core/tests; its optional Android mode now fails clearly rather than claiming to verify a Firebase/BuildConfig classpath it does not have. See `SIGNUP.md` and the exported APK verification summary for actual stage/results.


## Current implementation checkpoint
The founder requested implementation without testing for now. New wallet response-file import and nonce-bound callback source compiled successfully. No unit/device/lint runs or screenshot checks were performed for this newer source. verification-summary.json distinguishes the current build-only APK from the last fully tested pairing checkpoint. Direct Connect Wallet remains dependent on provider setup and licence selection.


Foreground People refresh now observes MediaStore changes. Photo additions/edits schedule one debounced rescan. Active Send/Undo operations defer the refresh; leaving People unregisters the observer and cancels the delayed callback. Existing photo access and revision validation remain on the scan/handoff path. This source compiled with assembleDebug. No tests, lint or screenshots were run for this change, per the founder's instruction. The pending Connect Wallet question asks for a Reown Project ID or dashboard setup preference.

## 23 November 2026 — wallet lifecycle

Wallet pending requests now recheck expiry on resume/while visible, reject clock rollback before issuance, capture the displayed nonce for manual verification and discard incoming callback extras after one processing attempt. Export checks that its request is still current. Both wallet file directions request cancellation/closure after 30 seconds and on Activity destruction; cancellation runs outside the UI thread and remains provider-dependent. Source assembled with assembleDebug only. No tests, lint, screenshots or runtime checks were run.

Reown dashboard is at sign-in. The user was asked to log in in the open tab or provide the intended public Project ID. Direct wallet transport is still not implemented. Continue from provider configuration after login; SDK licence/app metadata also remain unresolved. See ETHEREUM.md for the bounded verification cases to run when testing is resumed.

## 23 November 2026 — local wallet helper source

Added `tools/wallet-signer/` plus `scripts/serve_wallet_signer.py` for the file-based external-wallet side: strict fixed typed-data validation, selected browser wallet, explicit consent, EIP-712 signing request and nonce/signature response download. The server is loopback-only with fixed routes, no uploads, no request logging, no remote page dependencies and restrictive security headers. It makes no transactions and requests no wallet secrets. EIP-6963 names remain self-reported; Android still performs signer verification. Provider timeout cannot dismiss the wallet prompt and locks the page until reload. Native Connect Wallet is still blocked on provider setup.

JavaScript syntax and Python AST parsing passed. No tests, browser/server execution, screenshots or wallet signing were performed. Android source/APK is unchanged in this helper checkpoint. Review the helper README for exact usage, limitations and deferred verification cases. Reown sign-in remains open for the founder.

## 23 November 2026 — native scan feedback

People and the friend-photo screen now consume real matcher progress. Counts come from the bounded MediaStore listing, including skipped attempts; reaching the listed count changes to checking results until final source/reference validation completes. Progress updates change only the label/bar, retaining the current screen and focus. Final scan information lists checked/skipped counts, the 150-photo boundary when truncated and uncertain photos withheld by the existing conservative policy. This is global scan information, not a calibrated confidence score or per-friend count of uncertain photos. Existing share/Undo messages are retained separately. Send and Undo now have their own loading text.

Foreground MediaStore changes still debounce, but now wait for an active scan as well as Send/Undo before requesting a fresh scan. This avoids repeatedly cancelling inference during a burst. Stale generation/cancellation guards and photo/reference revalidation remain in place; no matching threshold, storage, permission, network or sharing behavior changed.

assembleDebug passed for the source changes. No tests, lint, screenshots or runtime checks were run under the founder's testing pause. Deferred cases: empty listing, initial/partial/final progress, skipped/uncertain/truncated results, long names/large text/dark/landscape, switching friends during inference, repeated MediaStore changes during scan, stale callbacks after reload/dispose, permission/reference changes and Send/Undo selection retention. Use verification-summary.json for the exported APK checksum and exact evidence scope.

## 3 December 2026 — scan export and native sharing

Rebuilt and exported the scan checkpoint after the unused-string cleanup. The final internal APK also includes the next sharing update. One photo uses Android's single-image share action, while batches use its multiple-image action. Both paths use the existing image URI validation and temporary read grants. Send and Undo keep the grid and selection visible while the operation runs and disable conflicting actions. The friend screen explains how to restore photos after closing the chooser when the local ledger has an undoable share.

Both builds passed `:androidApp:assembleDebug`. The final APK signature and exported checksum were verified. Tests, lint, screenshots and device runtime checks remain deferred. When testing resumes, cover single and batch streams and grants, chooser cancellation and Undo, preview taps during Send, and large text and TalkBack on the friend screen. The preview marker remains because this Mac lacks the `PhotoFriends_UI` AVD and system image. Native Connect Wallet still needs Reown configuration.

References for the sharing path are [Android Sharesheet guidance](https://developer.android.com/develop/ui/compose/sharing/send) and [OWASP URI validation guidance](https://mas.owasp.org/MASTG/best-practices/MASTG-BEST-0057/).

## 3 December 2026 — foreground scan reuse

Foreground rescans read and hash the accessible photos again. Within the same People session, an exact photo revision can reuse its earlier match decision when the local owner, access scope, approved reference version and matching policy agree. An edited or newly listed photo goes through OpenCV. The current sharing ledger determines what appears pending, and suggested images are still revalidated before display and handoff.

The bounded cache holds only photo revision keys and match decisions in RAM. It stores no bitmaps or face vectors, is replaced by each successful scan and clears when the matcher closes. The 150-photo scan limit still applies. Storage review reference is [OWASP MASVS-STORAGE-1](https://mas.owasp.org/MASVS/controls/MASVS-STORAGE-1/).

`:androidApp:assembleDebug` passed. The refreshed APK signature and checksum were verified. Tests, lint, device runtime and screenshots remain deferred.

When testing resumes, use synthetic images to compare cold versus repeated scans, including same-URI byte replacement, adding or deleting a photo, limited-access changes, revoked or replaced references, cancelled scans and Undo. Record detector invocations and device timing before reporting a performance gain.

## 3 December 2026 — native preview restored

Started the project-local Android 16 ARM64 `PhotoFriends_UI` emulator and opened the bundled sample screen from the existing internal APK. The loopback viewer returned actual frames and went idle after frame requests stopped. The watcher is resumed and debounces source changes. Start, pause, resume and refresh commands are in the [README](../README.md#local-live-preview). The existing export was preserved. No Gradle build or tests were run and the automatic rebuild path was not exercised.

## 3 December 2026 — local native preview

Restored the isolated Android 16 ARM64 `PhotoFriends_UI` AVD under `.tooling` and launched the bundled sample screen from the existing internal APK. Confirmed native frames at `http://127.0.0.1:8765/`. The watcher debounces edits and runs only while the browser viewer requests frames. Start, pause, resume and refresh commands are in [Local live preview](../README.md#local-live-preview). The exported APK was left untouched. No Gradle build or test suite was run.

## 3 December 2026 — focused photo flow verification

- Passed 20 targeted core tests and six Android instrumentation tests on `PhotoFriends_UI` with fictional portraits. Verified automatic matching, add/edit/delete on rescan, selected-to-full permission and approved-reference cache invalidation, independent group-photo history, and exclusion of tied matches. Verified single and batch chooser payloads, chooser return, the encrypted pending history and Undo. Failed handoff rollback passed in core tests. Android also rejected an unrelated content provider before launch.
- One two-photo emulator run took 2,357 ms with two inference calls on the first scan and 299 ms with zero inference calls on repeat. The native model was already loaded to create fixture references. These timings describe this run only.
- Corrected test assertions, published the edited fixture before scanning, and waited for the friend row to settle before tapping it. No reproducible product defect remained in these checks. Added a test seam that counts calls while delegating to real OpenCV inference. Full suites, per-item permission revocation, third-party delivery and watcher-triggered rebuild were outside the completed verification. The exported APK was unchanged.

## 3 December 2026 — gallery and reference withdrawal

- Android Settings switched two shell-owned fictional photos from full to limited access, then removed one selection. Gallery showed one photo and the matcher returned only that row. Restoring full access restored both matches. Revoking full access while the preview was open stopped the app process. On restart, Gallery offered Choose photos and the matcher returned no access.
- The separate Android Photo Picker let Local face setup read one chosen URI while both gallery permissions were denied. The fictional group was rejected as a reference and nothing was saved. This flow retains no persistent URI grant. The system-selected MediaStore set and Picker URI access are separate. [Selected Photos Access](https://developer.android.com/about/versions/14/changes/partial-photo-video-access) and [Android Photo Picker](https://developer.android.com/training/data-storage/shared/photo-picker).
- Removing a paired friend during inference discarded the scan. An already-rendered Send action rejected both a removed friend and an unavailable image in separate tests, cleared stale suggestions on refresh and preserved encrypted sharing history. Two preview regressions were reproduced and fixed. The viewer now clears inaccessible media and checks that a linked friend reference is still approved. Both new preview checks and two existing viewer checks passed after the fix.
- The watcher compiled the real changes, then Android rejected the update signed under the isolated Android user home. Restarting the watcher with the existing debug signer let it incrementally build, install and launch the fix. The emulator and installed app data were preserved. The exported APK was left untouched.

## 3 December 2026 — reference freshness and progressive gallery discovery

- Verified a replacement reference with the same friend ID. The old preview and selection cleared, the new portrait matched, and encrypted sharing history stayed intact. A separately approved device key produced a separate friend ID and left the original reference and history intact.
- Gallery discovery prioritizes newly added photos, then newer modifications, using keyset queries with an 8-row opening batch and up to 32 rows per later batch. Verified suggestions appear while scanning continues. Stopping or leaving the screen cancels work. A live reference change restarts the inbox when idle. The UI reports the 20,000-row session limit and skipped photos explicitly.
- The scan deduplicates within its row budget and retains up to 4,096 match decisions in Activity-scoped RAM. Reuse requires matching owner, access scope, reference version, policy, model, source metadata and exact content hash. Suggested photos are rechecked before publication and on preview or Send. No new persistent index, biometric vectors or photo copies were added. Returning after cancellation may relist and rehash photos even when inference can be reused.
- Eleven focused core checks passed, including 513 distinct synthetic metadata entries with one repeated ID across pages. The focused Android checks passed with nine fictional images across three small pages, early results, a responsive main thread while inference was held, a permission change during scanning, cancellation and zero inference calls on the warm pass. The edit/add/delete cache regression and reference-replacement check passed. The device test caught Android appending structured sort direction to only the last column. Explicit descending order on both cursor keys fixed the skipped row. The watcher built and installed the fix. Exported APK untouched. Large on-device libraries and the 20,000-row limit were not measured.

## 3 December 2026 — conservative matching and manual photo review

- Kept YuNet, SFace and their existing confidence thresholds. Identity extraction skips off-image landmarks and collapsed eye coordinates. Ambiguous group photos remain outside automatic suggestions and appear once per relevant friend in manual review. A candidate must clear the existing confidence threshold and fall within the ambiguity margin. Each friend keeps independent sharing history.
- Friend detail separates uncertain photos from suggestions. An uncertain photo starts unchecked and must be selected individually. Selection and preview use existing access and revision checks. Switching views or correcting selections leaves the scan alone. Returning from full-screen preview refreshes gallery access as before. The sharing copy distinguishes an Android share-menu attempt from delivery and explains that Undo restores local pending status. Manual choices add no biometric data or model updates.
- Passed 18 focused core checks, six native matcher checks, and the isolated Android review journey covering preview, manual check/uncheck, chooser return, friend-scoped history and Undo. The preview watcher installed the internal build, and the exported APK was untouched. One fictional portrait remained suggested when made smaller or dimmer. Its cropped, softened and 30° in-plane rotations were withheld. These fixtures do not establish real-world recognition or the quality of previously saved references.

## 3 December 2026 — native design pass

- Reviewed the running app and refined the shared `PhotoDesign` system. The photo grid has more room, People prioritizes friend identity and pending counts, and connection stays visible while account and local setup actions sit under Options. Friend detail uses explicit Suggested and Uncertain tabs, a fixed Send area, and checkmarks aligned to the visible photo. The viewer keeps its dark backdrop and moves controls beside the image in landscape. Matched-photo, permission, sharing and Undo logic stayed in place.
- Captured actual emulator screens with the bundled sample gallery and three fictional friends in [design-pass screenshots](screenshots/design-pass). The focused design and share/Undo journeys passed. Checked portrait, landscape viewer, dark Photos at 160% text, permission-denied controls, and selected-tab accessibility state. Measured the checked targets at 52–60 dp and the checked text-role pairs at 5.51:1 or higher. TalkBack, physical-device coverage and real-user usability remain unverified.
- The preview watcher built the internal APK and the preview refresh relaunched it where needed. Restored emulator display settings, removed the synthetic MediaStore entries, resumed the watcher and preserved the exported APK.

## 3 December 2026 — focused native refinement

- Replaced editorial serif with weighted native sans-serif, tuned neutral light and dark palettes, and refined the People rows, connection action, gallery density, navigation and immersive viewer. Friend initials remain the fallback for current records, which have no authorized profile image field.
- Suggested and Uncertain tabs show counts. The share dock reports selected counts by tab and keeps the total in Send. Review selection uses the existing checked photos so users can preview or remove items across tabs before invoking Android sharing. Defaults for uncertain photos, access checks and Undo remain in place.
- The focused emulator run passed: the last sample thumbnail scrolled fully into view, Uncertain started unchecked, a Suggested photo was removed from a mixed-tab selection without clearing the Uncertain choice, and preview controls worked in portrait and landscape. Inspected the four actual [refinement screenshots](screenshots/design-refinement). Checked text-role contrast was at least 4.68:1 in light and 6.03:1 in dark. The watcher installed the internal build. Exported APK unchanged.

## 3 December 2026 — account and friend-network foundation

- Extended the existing Firebase account UI with email password reset, profile naming, a separately selected device-local avatar, and UID-scoped encrypted self-enrollment. Live Firebase now requires an explicit opt-in and a dedicated Android configuration. Coordinated deletion has a provider contract. Existing offline enrollment, pairing and sharing history stay separate.
- Added a debug-only People preview for fictional accounts, exact username lookup, synthetic contact access, requests, removal and blocking. Automatic matching policy requires enrollment and a separate directional grant for the current reference revision. The preview uses no contacts permission or biometric data and never feeds the gallery matcher.
- Internal debug build and 5 focused JVM tests passed. On PhotoFriends_UI, verified the disabled Firebase gateway, the account enrollment gate, synthetic contact denial with manual search, local face consent/save/withdrawal, and the offline match/share/Undo journey. The four UI checks with selector failures passed after correction. Restored the sample preview and removed the watcher pause marker. Live provider login, recovery, phone verification, account-bound profile/enrollment and remote deletion were not exercised. Production friend/contact discovery and reference exchange remain deferred. Exported APK size and modification time were unchanged.

## 3 December 2026 — isolated Firebase Auth lifecycle

- Added an opt-in internal Android package, demo project, loopback-only Auth Emulator and debug-only cleartext exception. Firebase CLI 15.38.1 ran Auth only. Release Kotlin compilation and merged manifest check passed. Live Firebase stayed disabled.
- On PhotoFriends_UI, Android SDK checks covered registration, generated verification link/resend/reload, duplicate and bad credentials, generated password reset link, new-password login and process-restart restoration. Two accounts kept separate IDs, names, picker avatars and encrypted enrollment scopes. Replacement rotated the Keystore key, withdrawal and stale-session cancellation passed.
- Local deletion rejected aged authentication, then removed the freshly authenticated account's enrollment and avatar link before deleting its provider identity. The other account and an offline reference fixture remained available. The deletion assertions completed before an unrelated test-thread error in the phone phase. The corrected phone check passed with real emulator-generated codes, a wrong code, and the app's five-minute expiry using an accelerated test clock. Carrier and provider-side time expiry are unverified.
- A disconnected ADB route rejected SDK login without restoring a session. Reconnecting restored login to the same account. Removed synthetic device fixtures and demo packages, stopped local Auth, and resumed the regular preview. The distributable APK size and modification time were unchanged.


## 3 December 2026 — connected architecture decision

- Recorded the founder-approved local-first serverless direction and a review-gated plan for connected friendship, directional consent and device-encrypted reference sync. The proposal specifies Firestore data, serverless authority, freshness, revocation, retention, cost drivers and implementation order. See [connected architecture](CONNECTED_ARCHITECTURE.md).
- Documentation only. No build, tests, deployment or biometric transfer.

## 4 December 2026 — authenticated local friend network

- Set configurable pilot limits of seven days for relay retention and 24 hours for future offline leases. First contact and device replacement require an independent safety-number comparison. The emulator implements signing-key proof and metadata only. HPKE/Keystore compatibility and encryption-key approval remain review gates.
- Auth, Firestore and Functions ran on loopback. Three synthetic accounts passed the authenticated backend journey covering username claims, lookup, concurrent/duplicate requests, acceptance, cancellation, removal, blocking, direct Firestore denial, device replacement and revocation, directional consent, reference versions and interrupted deletion retry.
- PhotoFriends_UI passed native request, force-stop restoration and account-switch acceptance, Android Keystore signing-key registration, and deletion retry with only the account enrollment removed. The existing synthetic offline match, share and Undo journey passed. Release compilation and manifest checks passed without a release APK. No relay or lease issuance, real data, production Firebase or billing.

## 4 December 2026 · Synthetic HPKE and device trust

- Implemented RFC 9180 Base P-256/HKDF-SHA256/AES-128-GCM, a bounded deterministic-CBOR COSE_Sign1 receiver, dual-key registration and rotation, independent safety numbers, encrypted local pins and replay receipts. See the v1 wire profile in `CONNECTED_ARCHITECTURE.md`.
- JVM: both focused tests passed. RFC A.3.1 encapsulation and sequence 0–2 ciphertexts matched byte-for-byte. Envelope checks covered wrong pin/key, addressing, stale metadata, time bounds, malformed sizes, tampering and replay.
- Android API 36 emulator ↔ macOS 27.0.1 CryptoKit: each side decrypted the other's fresh synthetic HPKE packet and rejected changed ciphertext, AAD and a wrong private key. Android also passed pin substitution, reopened replay ledger, account/epoch isolation, deletion/invalidation, independent safety-number comparison and an opaque ECDH capability probe. The Android SDK client completed dual-key registration against local Firebase.
- Focused Functions emulator scenario passed signing-only and wrong-answer denial, registration replay, old-key continuity, revoked pending proof, stale pin and recovery without restored approval. No new cloud service, relay, lease, export or biometric integration.
- API 29/30 runtime, native iOS, physical-device hardware backing and opaque-key HPKE remain unverified. Real exchange stays disabled. Trusted account-deletion retry worker remains pending.

## 4 December 2026 · Android-only synthetic relay and authorization

- Active roadmap is Android-only. Debug-only Firebase Functions now support the signed, device-scoped synthetic relay, idempotent delivery and ACK, offline leases, live preflight and bounded trusted maintenance. No matcher or connected photo handoff uses the fixture.
- API 36 Android emulator passed staged upload/retry, denial with expired relay metadata and ciphertext still present, durable receive/ACK/retry, scoped lease renewal and local purge after consent withdrawal. Injected clocks covered 24-hour expiry, wall rollback and boot change. A fresh adapter needed online authorization, and switching accounts invalidated the prior lease.
- Firebase emulator checks verified one ciphertext-only relay row, direct client denial, wrong signing key and account C fetch/ACK denial, plus blocked/removed relationships, stale reference and revoked device via fixture state changes. ACK removed ciphertext; bounded maintenance removed an unrelated expired fixture and completed an Auth-deletion job after a simulated interruption after provider deletion. Request quotas and the dual-key proof regression passed.
- Minimum SDK remains 29. Only API 36 system image was installed; API 29–30 and physical-device security remain unverified. Production scheduling/IAM, concurrent revocation testing and real exchange still require validation. Offline pairing and the exported APK were preserved.

## 5 December 2026 · Connected fictional photo discovery

- Debug-only foreground sync reuses signed device trust, directional consent, HPKE, encrypted install and scoped leases. Existing People, detail, viewer and Send/Undo surfaces use separate account/device queues and history. The connected scanner reads only instrumentation-allowlisted MediaStore items. Volume-specific observer coverage fixed foreground refresh for added and edited photos.
- A focused API 36 emulator journey passed with separate Firebase sessions and Keystore device keys. Native OpenCV derived fictional enrollment records. Both approved references synchronized asynchronously and were acknowledged. Existing group photos went to independent queues, unchanged scans used zero extra inferences, and one new and one edited photo each used one extra inference.
- Native preview, unchecked Uncertain review, live-preflight chooser and Undo passed. Replacement updated results. Revocation during inference, in an open viewer, between status and signed sharing preflight, and concurrently with fetch passed. Subsequent fetch was denied. An unrelated account could access neither the connected source nor relay status.
- Release Kotlin compiled with no fictional adapter, relay client or lease classes. Fixture images remain in instrumentation assets. Real exchange remains disabled and the export was preserved. API 29–30 runtime, two physical devices, independent security review, and production IAM/scheduling remain release gates.

## 5 December 2026 · Physical Android validation readiness

- ADB listed only the API 36 preview emulator. Installed images contained only API 36 ARM64; no approved physical pair or API 29–30 runtime was available. No tests, build, install or download ran. The exported APK was preserved.
- Added the approved-device procedure, existing registration/vault entry points and paired acceptance sequence to `CONNECTED_ARCHITECTURE.md`. The current full journey needs separate sender/receiver fixture entry points to run on two devices.
- Keep real biometric exchange disabled. Pending gates are physical-device key evidence, API 29–30 runtime, independent security review and production IAM, scheduling and cleanup review.

## 5 December 2026 · Optional contact discovery foundation

- Added opt-in, contact permission handling, an on-device Android E.164 normalizer and synthetic suggestions in connected People. The isolated adapter reads only its scoped fixture numbers, deduplicates profiles and supports account-scoped hiding. Exact username search and explicit friend requests remain separate.
- Three focused API 36 instrumentation checks passed using injected fictional numbers: international/local normalization, Android permission denial/grant, duplicates, hiding, block/discoverability filtering, username fallback, account switching and OS permission withdrawal. The scoped ContactsProvider query compiled and was not exercised. A loopback Firebase assertion confirmed explicit acceptance with zero reference grants or device pins.
- Release Kotlin and merged manifest checks confirm no fixture adapter or contacts permission. Exported APK preserved. Production matching and real SMS remain disabled. A reviewed private discovery protocol is pending. The physical, API 29–30, independent security and production IAM/scheduling gates remain pending.

## 5 December 2026 · Shared connected Android architecture

- Moved the connected coordinator, signed relay, receipt recovery and monotonic leases into shared Android code. The authenticated authority, session, payload policy and source-set gate are separate. Debug supplies the loopback provider and exact fictional payloads. Release has no connected provider and rejects every transfer.
- Three focused API 36 checks passed: an interrupted ACK resumed from the encrypted receipt using a new relay instance with zero additional fetches, the fictional connected journey rejected stale suggestions and isolated account data, and the offline chooser/Undo regression passed. Foreground retry is bounded and Send gets a fresh session endpoint for live preflight. Process termination was not exercised by the ACK fault-injection check.
- Release Kotlin and merged manifest checks passed. Compiled code showed the transfer gate returning false and no debug endpoint, emulator credentials, fictional adapter or contact fixture symbols. Manifest cleartext is off and contacts permission is absent. Exported APK preserved. Physical pair, API 29–30, physical key protection, independent security/privacy review, production IAM/authorization/scheduling/cleanup and consent/retention/deletion reviews remain mandatory.

## 6 December 2026 · Durable relay and foreground efficiency

- The isolated Auth build now uses network-constrained Android jobs for staged ciphertext uploads and committed ACK receipts. Jobs carry routing metadata only and recheck account, device, pin and exact scope. Transient retry delays are 30/90/270 seconds with a 15-minute cutoff. Job recovery never issues a lease or starts a gallery scan.
- API 36 verification covered ordinary `am kill` with a pending job, a broken loopback route followed by OS job dispatch and ACK recovery, upload recovery, interrupted download retry, account-switch cancellation, revocation, and a server-expiry fixture after restart. The background ACK path made no fetch and did not resurrect offline authorization. These checks used fictional fixtures and explicit test dispatch rather than real Doze timing.
- Foreground matching reuses a scratch buffer, allocates encoded storage on first eligible photo, and reads the listing's provider version once per volume per page. Exact byte and access checks remain. The existing 20,000-row cap, incomplete status and 4,096 RAM-only decisions remain. Connected discovery and nine-photo progressive responsiveness passed. The two-photo check measured 168 ms cold / two inferences and 19 ms repeat / zero, versus earlier 2,357 ms / 299 ms with the same inference counts. Separate runs are not a controlled speed comparison.
- Release Kotlin/manifest checks passed with transfer denied and the repair service absent. Exported APK preserved. Reboot, Android force-stop recovery, natural scheduler timing, large-library measurement, physical devices and battery impact remain unverified. Existing release gates remain mandatory.

## 6 December 2026 · Optional Android Ethereum account proof

- Added a local EIP-712 account/device wallet proof in the verified Android profile. Uses a random account binding and the existing public pairing-key fingerprint. The original optional offline pairing certificate remains separate. File import, paste and the bounded callback use the saved request. Replacement requires confirmation, cancellation preserves the current proof, and account deletion cleans up its wallet record.
- Four focused API 36 checks passed with disposable EOAs and two fictional Auth Emulator accounts. The extended account check also passed callback approval, invalid/expired/replayed signatures, wrong account/device binding, account switching, replacement and removal. Browser helper mock checks and release Kotlin compilation passed.
- Reown Project ID, approved app metadata/redirect and provider terms review are pending for native transport. Real wallets remain untested. Exported APK preserved. Physical-device, natural scheduling and production security gates remain pending.

## 6 December 2026 · Unified Android experience

- Added the adaptive Photo Mitra icon, a direct account entry, consistent native form/navigation styling, first-launch gallery guidance, and distinct suggested/uncertain People statuses. Settings group profile, face matching, optional wallet proof and privacy. Demo connections prioritize requests and required device setup. Review keeps its selection summary and native share handoff.
- On API 36, verified gallery denial, email/phone form navigation, fictional email sign-in, declining enrollment consent, accepting a fictional friend request, device-registration guidance, optional wallet entry and cancelling account deletion. Two focused UI checks passed for final-row scrolling, People navigation, cross-tab selection, unchecked uncertain photos, chooser return, Undo and the landscape viewer. Checked dark mode, 2× text and light/dark canvas contrast.
- Captured [14 native screenshots](screenshots/unified-android/) with sample or fictional data. The authentication image shows method selection. Credential entry retained Android capture protection. Release Kotlin compiled. The regular preview was refreshed with its matching debug signer and served a live frame. Exported APK preserved.
- Native Reown, real biometric exchange, remote contact discovery and real SMS stay gated. Existing physical-device, natural scheduling and production security gates remain pending.

## 6 December 2026 · Photo-sharing companion refinement

- Gave Welcome a brand-led explanation of choosing, reviewing and sharing photos. People places friends with photos to review first and shows separate suggested and uncertain counts. Review uses consistent tiles, keeps wide group photos visible and names the scope of selection controls. Account Settings groups compact actions and opens name editing on demand.
- Privacy copy distinguishes on-device matching, explicit photo copies through Android sharing, encrypted offline pairing and future connected reference sync. Connected consent and device verification are separate. Existing offline approval can last until expiry, and revocation and Undo cannot recall recipient copies.
- Verified API 36 screenshots with fictional fixtures, contextual permission copy, privacy text, a saved display-name edit, cross-tab controls, chooser return and Undo. Text on tinted surfaces measured at least 4.68:1 across themes. [Five native screenshots](screenshots/companion-refinement/). Credential capture protection and production gates remain in place. Exported APK preserved.

## 6 December 2026 · Controlled Firebase pilot preparation

- Added separate fail-closed development/staging/production configuration, deny-all client Rules and index templates. The optional release HTTPS client uses Play Integrity App Check, the approved Firebase project and the current verified account. Hosted verified-email metadata and deletion initiation reuse the existing authority. A separate private maintenance endpoint owns expired records and retryable deletion. Real device trust, reference relay and lease issuance stay emulator-only.
- Six runtime-policy tests and one focused local Auth/Firestore/Functions smoke passed on Node 22.23.2. The v2 local guard accepts the Firebase emulator's own synthetic Cloud Run metadata and still rejects hosted configuration. The smoke covered unauthenticated denial, default-deny rules, profile save/list, blocked hosted routes and repeatable Auth-only deletion. Two Android target tests passed. Release, default debug and isolated emulator Kotlin compiled. Staging manifest isolation and wrong-project rejection passed. No hosted integration, real attestation or IAM test ran.
- [Founder checklist, privacy draft and cost model](PRODUCTION_PILOT.md) records the local-first data contract, unset deployment flags, retention gaps and modeled Iowa costs by active usage. Exported APK preserved. No cloud deployment, billing, SMS or real biometric exchange. Next unblocked engineering work is the fictional two-device run once authorized hardware is available, or signed metadata-only staging after separate founder approval.

## 6 December 2026 · Friend queue and native handoff refinement

- The share dock exposes the total and review action whenever photos are selected. It shows the tab breakdown when some selections are elsewhere. Empty Suggested queues link directly to Uncertain, and Undo stays in the dock after a handoff. Existing counts, permission checks, unchecked uncertain defaults, and native handoff semantics are preserved.
- Two focused API 36 fictional-photo checks passed after dismissing an emulator System UI ANR. Verified final-row access, People navigation, cross-tab selection, unchecked Uncertain, the selection review target at least 48 dp high, chooser return and Undo. [Before](screenshots/companion-refinement/) · [Four updated native screenshots](screenshots/friend-queue/). Refreshed the localhost preview watcher. The exported APK was preserved.

## 6 December 2026 · Android share lifecycle reliability

- API 36 fictional fixture verified deliberate selection across activity recreation, rotation with the native chooser open, Back cancellation, one local chooser-open record and Undo restoring pending photos. The record conveys no delivery confirmation. Extended the existing focused test with emulator-only fixture keep/cleanup phases. No product code changes were needed.
- After Android allowed ordinary background am kill, the PID changed and relaunch returned to People without the unsent selection. With a fresh selection visible, revoked both Android gallery grants and relaunched. Photo access was offered and neither stale previews nor Send were available. Fixture cleanup confirmed no additional history entry and removed only its synthetic data. API 29–30, physical devices, and selected-photo changes while the original process stays alive were not tested here.
- Port 8765 responded with an idle status at inspection. The documented refresh reopened the existing internal sample build and the viewer served a 1080 × 2400 native frame. Resumed the watcher and preserved the exported APK. Next unblocked check is a selected-photo permission change with a surviving review process on API 36.

## 6 December 2026 · Same-process selected-photo withdrawal

- In Android Settings on PhotoFriends_UI (API 36), granted limited-only access to two shell-owned fictional photos. With both checked in friend review and the group photo open, deselected just the group in Android's editor. PID 3778 stayed the same on save and return, and limited access remained active.
- The open group preview reported inaccessible and disabled face tools. Review showed exactly one checked portrait and Send 1 photo. That portrait opened normally. The focused matcher test returned only its exact MediaStore ID, and the fixture's history check confirmed no handoff. No product fix was needed.
- Removed only the fictional fixture, restored the preview at 1080 × 2400, and preserved the exported APK. Next available check: edit a selected photo in place before Send and verify the old revision is rejected.

## 6 December 2026 · Selected photo revision integrity

- On API 36, Send rejected an in-place edit under the same MediaStore URI with no chooser or history change. The regression initially failed because the refreshed suggestion checked the new revision automatically. The open review now tracks seen revisions in memory and leaves a replacement unchecked until selected again.
- One focused fictional-photo instrumentation test passed after the fix. Previewing the replacement kept it unchecked. Selecting it explicitly opened the Android chooser for that unchanged revision. Back and Undo restored pending state. Deleting the selected item before Send then blocked handoff and left history at baseline.
- Restored the fixture's gallery grants and resumed the watcher, which installed the updated internal build. Preserved the exported APK. Next focused check: a mixed selection where one photo changes before Send, then retry with the still-valid selection.

## 6 December 2026 · Mixed selection before native Send

- One focused API 36 test passed with two distinct fictional MediaStore URIs. Editing one selected photo blocked the entire first handoff. The updated photo stayed unchecked, and selection review and preview retained only the unchanged photo. Retrying opened the chooser for that exact URI. Back left one local handoff entry, and Undo restored both pending photos and baseline history.
- Deleting the reselected item in the same fixture also blocked the entire Send. The other photo stayed selected and history stayed at baseline. The app passes a live MediaStore URI, so these checks cover edits or deletions before Send and do not guarantee the bytes a receiver may read after the chooser opens. No product fix was needed. Removed the fixture photos, restored permissions, resumed preview and preserved the exported APK.
- Next local release-readiness step: verify natural Android JobScheduler dispatch for a queued fictional relay acknowledgement after connectivity returns on API 36. Leave the process in the background, avoid forced job execution, and check ACK-only recovery and unchanged authorization expiry.

## 6 December 2026 · Natural relay ACK scheduling

- The existing fictional ACK fixture passed on API 36 with the app out of the foreground. With Wi-Fi and mobile data off, Android still reported job 6200 waiting with CONNECTIVITY unsatisfied after a 33-second hold. The queued delivery and ciphertext were unchanged. After restoring connectivity, JobScheduler logged a natural START and STOP, with completion observed within the first 2-second poll. No forced job or manual worker ran.
- The read-only local Firebase observer on Node 22.23.2 saw queued → acknowledged, ciphertext removed, one ACK challenge, one original fetch and zero lease challenges. The server delivery deadline and signed header expiry were identical before and after. No app or production policy changes. This run covers ordinary background dispatch on API 36. Reboot, force-stop, Doze and physical scheduling remain unverified.
- The scheduler check is independent of the open design item for native sharing. After the chooser opens, the live MediaStore URI may resolve to changed bytes when another app reads it. The previous checks covered changes before Send.

## 6 December 2026 · Background ACK through Android lifecycle transitions

- API 36 deep Doze was disabled on PhotoFriends_UI. Temporarily enabled it and used Android's forced idle mode. The queued ACK stayed waiting in IDLE through the initial delay. After exiting idle and waking the emulator, Android JobScheduler started and finished the job naturally, observed within four seconds. No forced job dispatch was used.
- After emulator reboot and Android force-stop, the non-persisted job was absent and the server delivery stayed queued. Reopening the signed-in Connections screen did not resume either delivery in the observed window. The debug connected catalog is supplied in memory by instrumentation, so normal relaunch does not restore that fixture binding. Two manual instrumentation probes exercised the existing repair path with each saved encrypted receipt and passed.
- Each completed case had one ACK, one original fetch, zero lease challenges, removed relay ciphertext and unchanged server delivery and signed-header expiry. The manual probes also confirmed offline authorization remained unavailable. No product or production policy changes. Restored emulator settings and the preview, and preserved the exported APK.
- Next local checkpoint: reinstall the existing fictional catalog on a fresh process through instrumentation and verify foreground reconciliation through the actual Connections screen, without calling the repair worker directly.

## 6 December 2026 · Foreground ACK verification boundary

- Fresh-process Connections recovery remains runtime-unverified. The existing ACK fixture stores a string payload, while the real Connections debug catalog requires an exact, account-scoped encoded fictional enrollment. Rebinding that catalog alone cannot validate the saved receipt. The previous temporary JDK 17/JRE 21, pinned Gradle 9.4.1 cache and local Firebase CLI were also unavailable. No manual repair was counted as foreground evidence.
- Code inspection confirms that foreground receive reuses the receipt for ACK, then requests a fresh online lease before making the reference available for matching. ACK does not extend delivery expiry, and a new lease is capped by the existing delivery and signed-header deadlines. Zero lease requests is the background ACK expectation. No runtime request counts were measured for this checkpoint.
- Checked release sources and cached compiled classes. The release inbox returns null, real transfer is denied, and the fictional catalog class is absent. No product code or export changes. Restarted the existing API 36 AVD and verified a 1080 × 2400 native frame in read-only preview mode.
- Next unblocked work: review designs for guarding photo integrity after Android's chooser opens, including recipient URI lifetime and on-device temporary storage. For a later foreground runtime check, stage an encoded fictional enrollment in the existing fixture and expect one fresh lease bounded by the original delivery deadline.

## 6 December 2026 · Temporary snapshots for native photo sharing

- Send now stages the exact reviewed bytes in the app-private cache on the disk worker, verifies SHA-256 and current gallery scope, and launches the chooser using exact read-only snapshot URIs. The live MediaStore fallback is removed. Gallery, friend, account and connected preflight checks remain before launch. Undo still affects only local handoff history.
- Added delayed single/multi-URI receiver and bad-staging/expiry checks with fictional images. Provider and test manifest structure checks passed, and AAPT2 compiled the changed string resource. Kotlin compilation and the new and existing Send/Undo emulator tests were blocked by missing Java and the uncached pinned Gradle distribution. The export was preserved.
- New reads are denied after the ten-minute same-boot window. Opened descriptors or recipient copies can outlast it. Cleanup is opportunistic after expiry. See [snapshot design and remaining checks](NATIVE_SHARE_REVISION_DESIGN.md). Next: run the focused receiver, staging and normal Send/Undo checks after restoring the documented local toolchain.

## 6 December 2026 · Snapshot build and API 36 verification

- Restored checksum-verified Temurin 17.0.21.1+2 and pinned Gradle 9.4.1 under an isolated temporary directory. Debug app and instrumentation APK compiled. Fixed Kotlin cursor type inference, the separate receiver's missing Kotlin runtime, and a UI selector race in the revoked-reference fixture.
- Seven distinct focused checks passed across the run and targeted retry. A separate test APK UID read the reviewed SHA-256 bytes for single and multiple photos after the originals changed. The test forwarded the captured chooser payload and confirmed write and neighboring URI access were denied. The real chooser check exercised mixed edit/delete rejection, valid retry, Back and Undo. Withdrawal of the approved reference blocked Send and preserved existing history.
- Also verified bad-batch cleanup, read denial after simulated expiry, subsequent cache sweep, aggregate quota rejection and rejection of unrelated providers. Actual ten-minute elapsed expiry, disk-pressure behavior and API 29–30 remain unverified. Restored the fixture permissions and preserved the existing export.

## 6 December 2026 · Fresh-process foreground ACK verified

- Two focused API 36 instrumentation phases passed using an encoded, account-scoped fictional enrollment. The first saved the encrypted receipt and left the delivery queued. After the staging PID exited, instrumentation restored the in-memory debug catalog and opened the real Connections activity. The foreground sync made the saved reference eligible. The fixture canceled its pending OS job before staging ended to isolate the foreground path.
- Local Firebase recorded one ACK, one original fetch, no re-download, and one online lease. The returned lease expiry exactly matched the deliberately shortened fixture deadline already in place before reopening. The delivery and signed-header deadlines stayed unchanged, and ACK removed the queued ciphertext.
- Restored local Firebase tooling in the temporary toolchain. Only debug and test fixture code changed. Background execution and release policy were preserved. Removed the fixture routes, stopped the local services, removed the preview pause marker, and preserved the existing APK.

## 6 December 2026 · Android 29–30 core photo compatibility

- Seven focused instrumentation checks passed on each of API 29 and API 30 using checksum-verified official ARM64 images in temporary AVDs. Reused the existing internal app and instrumentation builds. Verified legacy storage grant, gallery rendering and preview, stale-edit and deletion rejection, revised-photo reselection, real chooser and Undo, delayed single and multi-photo cross-UID reads, simulated expiry and cache sweep, and quota rejection.
- No compatibility code change was needed. Stopped and removed the temporary AVDs and images. PhotoFriends_UI kept its existing session and served a native frame. Exported APK preserved. Physical devices and connected authorization/key eligibility on API 29–30 remain separate release gates.

## 6 December 2026 · Photos in wide landscape

- Inspected the native Photos tab and viewer in light and dark using bundled sample photographs. At 200% text in wide landscape, only the top 27% of the first two thumbnails was visible before scrolling. Photos now uses the existing compact column sizing in wide landscape regardless of text scale. In the same viewport all five thumbnails became reachable in the first row, with about 83% of each thumbnail visible. Portrait sizing and viewer behavior were preserved.
- The API 36 internal build and one focused 200%-text test passed. The test checked accessible tile labels and minimum touch bounds, opened the fifth photo, and closed the viewer back to the same grid. [Native before, after and viewer frames](screenshots/photos-landscape-polish/). Restored emulator settings and checked the live preview frame. Exported APK preserved.
- Physical-device checks, TalkBack verification and connected authorization/key eligibility on API 29–30 remain open. Previous core sharing tests were not rerun.

## 6 December 2026 · Photos accessibility focus return

- TalkBack was not installed on PhotoFriends_UI. Android UiAutomation confirmed accessible names for the photo tile, Close preview and Find faces, and reproduced loss of accessibility focus on returning from the viewer.
- The Photos tab now remembers the accessibility-focused photo when opening it and restores focus after the refreshed grid lays out, provided the same photo is still listed. The API 36 baseline failed at focus return. After the fix, the focused test passed using Android accessibility actions to open the third sample photo, reach Find faces and Close preview, and return focus to the third photo.
- Restored the instrumentation accessibility flags. The emulator's accessibility services and touch exploration were off afterward. Native preview resumed and exported APK was preserved. TalkBack speech, swipe traversal, keyboard focus and physical-device behavior remain unverified.

## 8 December 2026 · Keyboard navigation in Photos

- Resumed direct local Android work without sending or starting a Codex run. An API 36 instrumentation regression reproduced keyboard focus falling off the reviewed photo when returning from the viewer. The Photos grid now restores keyboard and accessibility focus independently to the exact prior tile after layout, only while the gallery and requested tile are still current. Ordinary touch opens do not force keyboard focus.
- Headless read-only API 36 test emulator: the new keyboard regression and all six NativeUiTest cases passed with bundled samples. Updated two stale assertions to check the actual on-device privacy copy and count only the five rendered photo tiles, not the toolbar logo. The previous accessibility-focus regression, wide landscape and permission-explanation checks passed. This is not a TalkBack runtime or physical-device result.
- 86 core tests passed; internal debug app and test builds and release Kotlin compilation succeeded. No distributable APK, deployment, real photo or account data, or production flags were changed. Keep the existing preview pause marker unchanged.
- Next checkpoint: separate the fictional paired-device test setup into independent sender/receiver roles before verifying on two approved Android phones. Real reference transfer remains disabled.

## 14 December 2026 · Android 29–30 connected authorization gate

- On 11 December, three focused checks passed on each official ARM64 API 29 and 30 AVD using fictional accounts and local Firebase. Android Keystore signing and AES wrapping worked for the demo. Neither provider reported secure hardware for those keys. The Keystore ECDH operation was unavailable, and a deleted wrapping key failed closed without creating a replacement. The HPKE private key remains a wrapped software key.
- Live preflight passed with active consent. When the sender withdrew consent after the live challenge and before the signed proof, the server returned `PERMISSION_DENIED`. The client removed the saved reference and offline lease, and a new receive was denied. Only test fixtures changed. Physical-device key protection and attestation remain unverified, and release still blocks real reference transfer.
- Stopped the temporary AVDs and local Firebase. Restored read-only PhotoFriends_UI preview on 14 December and verified a 1080 × 2400 native frame. Preserved the existing build-watcher pause marker and exported APK.

## 14 December 2026 · Independent fictional sender and receiver

- Split the paired Android instrumentation fixture into explicit sender and receiver actions under one run ID. Each role uses its own account and Keystore, independently computes the safety number, and pins only after confirmation. The sender queues and revokes the fictional reference. The receiver checks one fetch and ACK across retry, live preflight, and receipt removal after revocation. The shared relay payload remains test-only.
- Local Firebase fixture seeding and the independent-device possession/substitution/recovery test passed. The physical validation commands passed shell syntax checks. The new Android role fixture has not been compiled or run. The temporary JDK and Gradle cache were empty, and automatic approval review rejected the official toolchain download pending explicit approval for the large download.
- PhotoFriends_UI still served a native frame. Exported APK and preview pause marker were preserved, and local Firebase was stopped. Next, build and run the role sequence on two isolated emulators after tooling is available. Physical phones still require separate approval.

## 14 December 2026 · Paired roles verified on two emulators

- Verified the official Temurin JDK 17.0.21.1+2 and pinned Gradle 9.4.1 downloads against SHA-256, then compiled the internal debug app and instrumentation APK. Ten role phases passed on two independent API 36 ARM64 AVDs, including separate registration and vault access, matching safety numbers and reciprocal pinning.
- Removed the receiver's local Firebase routes while the sender queued the fictional reference. Then removed the sender's routes while the receiver installed it and passed live preflight. The server recorded one fetch and one ACK across retry and removed queued ciphertext. After the sender revoked consent, receiver preflight was denied, its receipt was removed, and server fetch, ACK and lease counts stayed unchanged.
- No product or fixture fix was needed. Stopped and removed both temporary AVDs and stopped local Firebase. The preview pause marker and exported APK were preserved. Physical phones were not used, and hardware protection and attestation remain subject to the separately approved physical run.

## 14 December 2026 · Dedicated-phone test preparation

- The paired registration test now reports the Android Keystore security level of each role's actual signing and AES wrapping keys, with the legacy provider flag on API 29–30. It checks that neither key exposes encoded material. The test-only instrumentation APK compiled. No hardware or revocation result has been recorded for physical phones.
- Dedicated-phone testing is approved in principle. Installation and device checks are waiting for both approved ADB serials and their roles. Preserved the exported APK.

## 14 December 2026 · Production readiness without activation

- Added a dormant, fixed-size versioned SFace reference codec and an account-scoped source. Its opaque revision is derived from the authenticated random enrollment identifier, survives reload, rotates on replacement, and disappears after withdrawal. Existing encrypted enrollment files retain their format. Foreground decoding now uses the active wire profile, and durable upload/ACK jobs obtain their endpoint through the shared authority gateway. The candidate device prerequisite filter rejects older APIs, mismatched epochs/keys and the current wrapped software HPKE key. Release still supplies no connected reference source, and hosted routes still deny device, consent, relay, lease and connected preflight operations.
- Hosted metadata now checks live verified account identity before writing rate budgets. Deletion admission has its own fail-closed control, separate from metadata and maintenance for accepted jobs. Added a disabled operations worksheet for per-service IAM, authenticated private maintenance and founder-owned retention settings. No cloud resources, secrets, schedules, or paid services were created.
- Three targeted JVM tests and two new Node policy tests passed. API 36 verified account-scoped source behavior, encrypted revision replacement/withdrawal, fresh-process foreground decoding and natural ACK-only recovery through the shared gateway. Release Kotlin and the merged manifest passed checks for a hard-disabled transfer gate, no connected source, no fictional catalog, no relay job service and cleartext off. No prior API 29–30 or ten-phase suite was rerun. Restored the read-only native preview, preserved the existing watcher pause setting and kept the exported APK unchanged.
- Remaining implementation includes opaque-key-compatible HPKE, attestation and device eligibility verification, a reviewed hosted reference authority and release composition, and approved deletion/tombstone retention. Mandatory release gates include physical devices, independent security/privacy review, founder-approved staging and production configuration/IAM, budget and deployment approvals, and consented real-world recognition validation. Native wallet transport and private remote contact discovery remain optional and deferred.

## 14 December 2026 · Opaque ECDH and independent attestation

- API 36 PhotoFriends_UI passed the Android Keystore probe with fictional aliases. Private encodings were unavailable, ECDH agreed with the peer, other account/epoch aliases derived different secrets, and deletion blocked the old key without affecting the other aliases. Bouncy Castle 1.79 has no public opaque receiver hook. No HPKE, envelope or migration code changed. API 29–30 and physical-device checks were not repeated.
- Added a JVM-only Android attestation verifier and an ineligible classification for non-exportable keys without verified hardware backing. Four synthetic attestation tests and six focused core tests passed, including the RFC 9180 vector, malformed points, wrong recipient and envelope tampering. Internal APK and instrumentation compilation and release Kotlin checks passed. The release classpath excludes the verifier. Real transfer stays disabled.
- Restored the read-only native preview with a verified 1080 × 2400 frame. The watcher pause marker and exported APK were preserved. Next, evaluate a reviewed RFC 9180 provider with an opaque P-256 receiver interface. Trusted backend registration/storage/root configuration, physical hardware evidence and independent security review remain release prerequisites.

## 14 December 2026 · Opaque HPKE provider evaluation

- Released BC 1.85 and 1.87 source probes rejected an external `Decap` override in javac. BC 1.86 has the same access restriction. The public constructor alone cannot accept a supported Android Keystore adapter. Tink 1.24.0 and Conscrypt 2.10.0 lack a compatible opaque P-256 Base-mode receiver. Documented the precise blockers, license and dependency findings, and attested registration binding in Connected Architecture.
- Three existing RFC 9180/envelope JVM checks passed. The existing API 36 Keystore ECDH probe passed with fictional aliases, including non-exportability, deletion and account/epoch separation. Opaque HPKE decryption remains unimplemented. No app rebuild or dependency update. API 29–30, physical-device and independent review gates stay in place. Real transfer remains disabled.
- The read-only native preview returned a 1080 × 2400 frame. The pause marker and exported APK were preserved. Close the provider investigation here. Resume opaque HPKE only when a maintained, publicly usable P-256 agreement hook or independently reviewed integration is available.

## 14 December 2026 · Bouncy Castle 1.87 upgrade

- Verified the official BC JAR and POM signatures and the publisher's JAR SHA-256. A strict shared version and scoped Gradle checksum verification now cover the upgraded dependency. Core, standalone attestation, Android debug, instrumentation and release resolve one `bcprov-jdk18on:1.87`. Instrumentation now excludes web3j's separate 1.78.1 request. AGP's isolated 1.79 build dependencies were signature-verified and pinned without a tooling upgrade. The Android debug package retains the BC license notice.
- Passed 22 focused JVM tests for RFC 9180, signed envelopes, invalid inputs, synthetic attestation, EIP-712 and offline pairing. API 36 passed seven post-upgrade instrumentation checks. The two-phase `encryptedVaultSurvivesDependencyUpgrade` fixture seeded an encrypted vault record and HPKE envelope on 1.79, then read them after an in-place 1.87 debug upgrade without key recreation or app-data reset. The fixture also rejected cross-account access and replay, then removed its own data. Runtime checks covered signing, AES wrapping, encrypted history and offline wallet pairing.
- Release Kotlin, merged manifest and Android duplicate-class checks passed. API 29 and 30 were not rerun because their ARM64 images are no longer installed. The minimum SDK remains 29. Native preview returned a 1080 × 2400 frame. The existing watcher pause and exported APK were preserved. No production, wire, storage format, eligibility or consent changes.
- The [upstream feature-request draft](BC_OPAQUE_P256_FEATURE_REQUEST_DRAFT.md) is local and unpublished. Finish API 29–30 dependency compatibility on approved tooling when available. Opaque HPKE, trusted backend registration, independent security/privacy review and physical-device validation remain release gates. Real transfer stays disabled.

## 14 December 2026 · Trusted-server attestation authority

- The loopback Firebase demo now verifies both independently attested P-256 keys through the existing JVM verifier over a bounded local process pipe. Recent verified email authentication, one account/epoch reservation, separate five-minute nonces and existing ECDSA/HPKE possession proofs precede one atomic registration commit. The commit rechecks trust and reservation state, rejects concurrent replay and prevents legacy registration from downgrading an attested account.
- Added server-only synthetic root approval, a bounded Google status reader and transactional refresh with last-success timestamps. Only fixture status responses were used. Relay and Send preflight re-evaluate policy, root membership, certificate revocation and evidence expiry for both devices. Trust or evidence deadlines can shorten new leases. Explicit revoke, rotation and deletion continue to invalidate old scopes and require fresh peer consent.
- Node 22 with loopback Auth, Firestore and Functions passed the focused fictional registration journey. It covered wrong public key, missing possession, cross-account replay, expired reservation, concurrent commit, root removal, malformed and stale status, policy and evidence expiry, revocation before lease/Send, rotation, recovery and deletion admission. Lease and preflight used synthetic acknowledged delivery metadata. Four JVM verifier tests and eight Node runtime-policy tests passed. Android release Kotlin and manifest checks confirmed the transfer gate off, cleartext off and min SDK 29.
- Stopped the Firebase emulators. Read-only preview returned a 1080 × 2400 frame. Preserved the watcher pause and exported APK. Only API 36 was installed, so BC 1.87 API 29–30 runtime verification is still pending. No physical devices or hosted verification. Next, prepare a reviewed hosted trust/IAM and refresh composition. Opaque-key HPKE, physical hardware attestation and independent review stay mandatory release gates.

## 14 December 2026 · Prompt 27 private hosting

- Added disabled Cloud Run templates, private Node registration with bounded Java 17 verifier, separate OIDC refresh, versioned pinned policy, database-scoped IAM, alerts and founder rollout/rollback and cost addendum. Existing public operations remain unchanged. No live roots, forwarding or biometric exchange.
- Six focused Node 22.23.2 checks passed with Java 17.0.21.1, synthetic DER, mocked Auth/App Check, Firestore and status fetch, plus actual installDist JVM denial. Shell syntax passed. Docker engine available but base images uncached. No image build, managed IAM, real status, Scheduler, cost or deployment verification. Watcher pause and APK unchanged.
- Next, review base-image digests and smoke-test both Linux containers locally. Hosted staging needs separate approval. Opaque-key HPKE, physical hardware checks, post-upgrade API 29–30 compatibility and independent security/privacy review remain gates.

## 15 December 2026 · Local release-readiness pass

- [Tracker](FINAL_COMPLETION_TRACKER.md) and [handover](FINAL_PROJECT_HANDOVER.md) cover 28–48. Added private process startup/health/shutdown controls, empty production root allowlist, packaging exclusions, CI, publication and pilot drafts. Hardened malformed job recovery, reduced per-row ledger allocations, retained the scan cap and fixed resource/lint findings.
- 92 core, 11 Android JVM, four verifier JVM, 18 Node policy/plan/loopback plus three process checks passed. API 36 recorded 47 successful instrumentation executions including focused reruns. Fixed two fixture expectations, obsolete uncertain label and group manual review. Four synthetic inputs with three friends took 1,328/276 ms and 3/0 incremental inference calls. Release Kotlin and manifest passed. Standalone SDK debug lint returned zero issues with a cache warning. Gradle lint dependency uncached.
- Local Firebase stopped. PhotoFriends_UI settings restored, actual 1080×2400 viewer frame verified with automatic builds paused. APK unchanged by stat. No production activation. Next after explicit approval, build pinned Linux images and run hosting/smoke.sh. Legacy images, lint dependencies, TalkBack, opaque receiver, actual hardware, independent reviews, consent study, hosting, pilot and publication gates remain.

## 15 December 2026 · Level B local follow-up

- Both pinned Linux images passed isolated smoke, fictional enabled probes and graceful shutdown. Registration also drained a partial unauthenticated request. Hosted IAM remains untested.
- API 36 actual OpenCV on 49 entries including one corrupt file took 11,765 ms cold and 1,802 ms repeat (48/0 calls). 200% dark navigation assertions passed. Restored settings, read-only frame live with builds paused. APK stat unchanged.
- Legacy ARM64 archives and 13 lint artifacts verified. No ARM DBT licence acceptance. Legacy assertions compiled only. Gradle lint stopped at datastore-preferences-jvm 1.1.7. Next resolve the [lint dependency](RELEASE_REVIEW.md) and SDK terms before running the [remaining gates](FINAL_COMPLETION_TRACKER.md). TalkBack and production gates stay open.

## Level B · Gradle lint and runtime prerequisites

- Actual offline Gradle :androidApp:lintDebug passed in 18 s, zero issues across app and both test source sets. Additional transfer ledger 287,231 bytes. No app code or security policy changes.
- Rechecked the exact ARM DBT text against both Google catalogues. Pending personal acceptance before legacy BC 1.87 runs. The isolated Play environment has separate paths only. Official API 36 Play r7 image and TalkBack runtime remain unavailable. [Tracker](FINAL_COMPLETION_TRACKER.md) lists next actions. Default API 36 preview returned a 1080×2400 frame with builds paused. Export stat unchanged.

## Level B · Play ARM64 r7 archive verified

- Downloaded only the approved Google Play system image. Its 1,886,527,965 bytes and publisher SHA-1 matched the official catalogue. Existing API 29/30 archives retained. No ARM DBT acceptance record found. Next, confirm the founder’s SDK Manager acceptance before installing any of the three images. TalkBack presence, speech and legacy BC 1.87 runs are unverified. Default 1080×2400 preview live, watcher paused, export stat unchanged.

## ARM64 licence scope check

- Matching ARM64 guest and host, Hypervisor.Framework available. All three archived Google packages directly require the ARM DBT licence. Hold for §4.7 clarification. Distinct API 29/30 AOSP alternatives require the generic SDK licence and are absent locally. No system-image downloads or terms accepted. BC 1.87 legacy runtime and spoken TalkBack remain open. Paused preview returned a 1080×2400 frame.

## AOSP API 29–30 · BC 1.87 verification

- SDK parser confirmed existing standard licence acceptance. Both approved AOSP sizes and Google SHA-1 matched. Each isolated ARM64 AVD passed four crypto/storage/pairing/wallet checks and both 1.79 → 1.87 encrypted upgrade phases. Resolved a stale cached signer using the same isolated build identity. No app fix needed. No hardware claim. Connected eligibility denied.
- Both temporary AVDs stopped. Original paused preview returned 1080×2400 PNG, export stat unchanged. No ARM DBT image used. Level B still needs the [physical TalkBack checklist](FINAL_PROJECT_HANDOVER.md#physical-talkback-checklist) alongside the approved two-device runbook. Production gates remain open.

## 18 December 2026 · Independent release engineering

- Kept opaque HPKE blocked after the [provider review](BC_OPAQUE_P256_FEATURE_REQUEST_DRAFT.md). Added disabled registration forwarding and tightened account, device and grant checks. Two fictional Firebase journeys passed before final status alignment. Five grant states passed in a callable fixture afterward. A missing temporary Firebase CLI and JRE 21 block the [focused rerun](RELEASE_REVIEW.md#18-december-follow-up).
- Added pre-build source and notice checks plus [founder operations checklist](PRODUCTION_PILOT.md#founder-approval-and-configuration-checklist). No publication, deployment, new licence or live exchange. Device and TalkBack gates remain pending. Original paused viewer returned a 1080×2400 frame and export stat was unchanged.

## 18 December 2026 · Consent regression closed locally

- Restored JRE 21, Firebase CLI 15.30.0 and cached Firestore 1.22.0. Missing grant revision reproduced, then fixed from Android request through proof. [Three focused scenarios](RELEASE_REVIEW.md#18-december-follow-up) passed under Node 22 with the approved Firebase overrides. Local-only fixture startup now requires both exact loopback hosts.
- Kotlin 2.4.21 targeted compile and API 36 DEX proof check passed. Current modules loaded in both prior read-only Docker runtimes. Clean Docker rebuild needs the remaining npm cache. Next, restore the complete pinned Android and npm build caches before a fresh client integration and clean image checks. Keep Level B and external gates open. No APK export, deployment or preview setting change.

## 18 December 2026 · Durable build and installed integration

- [Local evidence](RELEASE_REVIEW.md#restored-integration-evidence) supersedes temporary cache blockers. Clean Docker builds and probes, strict offline Gradle build, two installed API 36 checks and three Firebase scenarios passed. Preview shows bundled samples with watcher paused. Historical export untouched.
- Keep .tooling/durable and .tooling/firebase-local. Next independent review needs trusted OpenCV signing provenance and reconciliation of the module mismatch. Keep physical, TalkBack, opaque HPKE, hosted and human review gates open. No scheduled work.

## Final local supply-chain review

- Standalone offline verification passed. Generated the [610-component inventory](third-party/runtime.cdx.json) with CI drift checks. OpenCV publishing sequence reviewed. Authenticated key and independent rights review still required. No new dependency download, export, deployment or scheduled work. Resume only with external evidence or a new approved scope.

## 19 December 2026 · Photo Finder

- Implemented foreground SAF folders, multi-pick and streaming ZIP, scoped people, progressive matching and explicit original exports. [Tracker](FINAL_COMPLETION_TRACKER.md#19-december-2026--photo-finder) records the API 36 synthetic UI runs, inference and metadata observations, focused tests and limits. Strict offline Gradle debug builds, release Kotlin compilation and debug lint passed. SBOM inputs unchanged.
- [Drive adapter](PHOTO_FINDER.md) verified with mocks only. Live access remains disabled pending policy eligibility, credentials and founder approval. No changes to release gates, historical export or viewer configuration.

## 19 December 2026 · Drive preparation

- [Finder follow-up](FINAL_COMPLETION_TRACKER.md#19-december-2026--finder-drive-follow-up) records the AOSP picker journeys, API 36 measurements and mock authorization checks. No Google account or live Drive verification. [Founder checklist](PHOTO_FINDER.md#drive-decision-and-founder-checklist--19-december-2026) remains gated on eligibility and approval.

## 20 December 2026 · Android album design freeze

- Shared lake-blue canvas, dark dock, two-print launcher mark, responsive gallery, swipe viewer, People review and Finder. [Before / after](screenshots/album/before-after.png) compares archived screens and the previous preview with synthetic runs. [Native frames](screenshots/album/contact-sheet.png) include isolated auth fixtures unavailable in the default app. [24 s demo](screenshots/album/photo-mitra.mp4) joins two Android recordings, skipping ZIP setup.
- API 36 final focused run passed 3/3. Verified sample preview, gallery, swipe and dismissal, selection and Undo. Fictional ZIP showed 7 suggestions from 54 items. Debug lint clean, release Kotlin and manifest checks passed. Single SwiftShader emulator without recording reported 81/226 janky frames, p50 34 ms and p95 109 ms. Smoothness on phones, spoken TalkBack and redesigned UI on legacy devices remain unverified.
- At founder request exported the latest signed internal debug build separately under exports/PhotoMitra-Latest-20Dec-ARM64.apk (.findercheck, API 29+). Verified v2 signature, installed on PhotoFriends_UI and viewed the sample frame. Original APK and paused watcher preserved. Live services and all existing release gates unchanged.

## Photo Finder · cross-filter review

- Selected shows originals in export order. Clearing a filtered view preserves choices outside it. Save and Share warn about hidden selections and offer review. Preview selection waits for validated bytes. Leaving the screen dismisses export confirmation.
- Added four Kotlin selection regression cases. Initial remote checks covered resource references and 10,000 transitions in a JavaScript model. GitHub Actions found a recursive adapter reference and a quantity string lint error. Corrected both. See the Android preview workflow for final build and test results. Device layout, accessibility and live Firebase remain unverified.

## Preview 4 · experience branch

- Gallery prioritizes visible thumbnails with two outstanding requests at most. Finder binds cache misses to individual cells. Friend scans refresh changed rows, and viewer gestures lock direction before release. Device access and reviewed-original checks remain in place.
- [Actions 52131070143](https://github.com/JeelNandaniya8/photo-mitra/actions/runs/52131070143) on `d98f6e842e30` passed preflight, strict Gradle verification, 92 core and 20 Android JVM tests (0 skipped), debug lint, release Kotlin and debug instrumentation compilation after a gesture indentation fix. The 60-tile test classifies 12 visible and 12 nearby tiles for one synthetic viewport. It does not measure decodes or frame times.
- The hosted runner had no Android system image. Native tests including Finder targets, first-use walkthrough, screenshots, recording, TalkBack and new frame timings remain unverified. The earlier SwiftShader 81/226 result has no per-frame trace to isolate causes. No release or APK export.

### Preview 4 · native verification

- On PhotoFriends_UI (API 36, SwiftShader), fixed MediaStore ordering with explicit descending date and ID, preserved wide groups, and avoided full gallery remeasurement on fixed-size drawable swaps. [CI on cafa350](https://github.com/JeelNandaniya8/photo-mitra/actions/runs/52133900771) passed. Native gallery, bundled sample and Finder target checks passed in focused runs.
- Captured 39 light/dark pairs including landscape and 200% text, plus a continuous 75.7 s tour. The separate completed fictional ZIP run found 7 matches in 54 images. The tour paused search to review and opened the two-image chooser. No recipient selected or delivery claimed.
- Without recording, two final scroll runs per build on the same 39 fixtures yielded 160/340 janky frames on Preview 3 and 135/392 on Preview 4. Mean post-scroll PSS was 94.5 vs 105.2 MiB. Four additional process-cold sample starts per build had medians of 754 vs 792 ms. Visible order changed with the date fix. Emulator variability prevents a general speed claim. Physical performance, TalkBack and production gates remain open.

### Preview 5 · local Android redesign from a2b866a

- Warm light/dark palette, adaptive mark, photographic onboarding, compact navigation, edge-to-edge gallery, separate uncertain queues, Finder source covers and responsive person selection. Real screen reviews led to stronger review tabs, smaller-screen fixes, immersive Finder bars and an accessible zoom/reset action. Six local fictional prints are preview artwork only. Confirm redistribution rights before publication.
- PhotoFriends_UI API 36, fictional data. Android JVM 20 passed, native UI 9 passed, then 3 focused gallery/focus checks and one narrow Finder check passed (includes reruns). Offline strict Gradle debug build, release Kotlin and debug lint passed. 320/640 dp widths, landscape, 200% type, long name, denied and empty limited access checked. ZIP search with five test identities showed 35 suggestions across 54 files. Separate friend chooser cancelled, Undo restored five pending photos. No external delivery.
- Two unrecorded scroll runs per build on 40 identical fixtures. Preview 4 → 5 jank 129/391 → 52/474, p95 65–69 → 44–48 ms, cold sample launch 991/532 → 412/546 ms, mean PSS 80.6 → 79.7 MiB. Small SwiftShader sample, not hardware evidence. Gallery count and recovery copy, Finder inset and narrow layouts were refined after timing.
- Local preview4/v5 evidence folder contains 92 captures, contact sheet, comparisons, an 88.97 s continuous demo and measurements. Demo opens a result during scanning. Completed scan is recorded separately. Live sign-in and protected credentials were not exercised. No change to release gates, including device, TalkBack, security, rights and consent review. No release export or external push.

### Preview 6 · Cinematic Glass · local branch from 4b524fa

- Native photo cover, theme and glass controls, swipeable bounded People deck with list alternative, Finder portrait selection and consent reset. Offline pairs have no portrait grant, so normal use shows initials. Only instrumented Preview 6 fixtures assign separate fictional display artwork. No face picking from strangers, live Drive or connected activation.
- PhotoFriends_UI API 36. NativeUiTest 9 passed, GalleryScrollStateTest 6 and FinderReviewTest 4 passed. Strict offline debug build, release Kotlin compile and lint. Visual passes corrected portrait framing, neighbour captions, header identity, scan alignment and wide Welcome. Native evidence under local preview4/v6. No reference image came through with the brief, so direct reference comparison remains open.
- Both themes, 200% text, landscape, small/wide layouts, empty states and long name. Verified carousel return, uncertain opt-in, cross-tab review, ZIP 54 checked / 28 matches with four fictional subjects, consent reset, save confirmation and chooser cancellation. Undo restored five pending. No third-party delivery tested. Physical devices, TalkBack, live account flows and independent release gates remain open.
- Same 48 gallery items, two unrecorded runs per build. Preview 5 to 6 scroll jank 60/462 to 58/466, p95 48/53 to 44/61 ms, cold sample median 787 to 450.5 ms and mean PSS 83.6 to 80.4 MiB. Tail regression on run two. Measurements and portrait videos precede final landscape crop adjustment.
