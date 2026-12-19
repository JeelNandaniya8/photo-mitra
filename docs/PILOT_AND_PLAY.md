# Founder decisions and Android distribution worksheet

## Staging acceptance

Follow the [deployment and rollback runbook](PRODUCTION_PILOT.md) in order. No access or rollout is implied. Use separate projects, no cross-environment account reuse. Require budget owner, incident and deletion owner, support URL, approved retention periods and region before hosting. Validate email templates and recovery without contacting real users. The optional private verifier requires separate approval after metadata staging.

| Test with isolated invited A, B and excluded C | Required observation before proceeding |
|---|---|
| First launch with all flags off, wrong project, missing App Check, wrong Android registration, unverified or revoked session | No admission, account disclosure or mutation. Check database state and redacted failure metrics. |
| Verify email, profile save, competing normalized username claims, exact search, opt-out and quota exhaustion | One owner, no prefix enumeration, anonymous reads denied, rate limit enforced with safe retry. |
| Request, concurrent accept/retry and block from B | Single revision transition, no invalid peer access. Reopen after account switch and confirm scope. |
| Start deletion after old login, reauthenticate, interrupt worker then restart | Require fresh auth. Immediate denial after admission. Complete cleanup once, verify username and relationships, Auth identity and local keys. Preserve unrelated accounts. |
| Invoke private endpoints anonymously, with wrong audience and with unrelated service accounts | Deny without mutation. Test expected caller only. Check effective inherited access. No client IAM bypass. |
| Test approved refresh on staging, malformed data, missed schedule, revocation and replacement | Monitor success and alert absence. Deny stale/blocked policy. No production pins or references. Repeat disable and rollback with cleanup still running. |
| Reconcile actual reads, Auth requests, notifications, latency and logs | No sensitive application logging. Demonstrate operator receives alert. Stop on unsafe admission or unexplained spend. |

## Controlled pilot proposal

First run metadata-only staging with fictional accounts. After separate approval, invite only a few consenting adults on supported Android 10+ devices for email, exact username search, friendship, block, withdrawal and deletion. Keep SMS, remote contacts, wallet transport and biometric exchange off. No face evaluation or photo access is needed for metadata validation. Provide the [notice and withdrawal protocol](PRIVACY_EVALUATION.md) and a working support route before signup. Ask for voluntary written feedback without names, photos, credentials or raw logs. Collect operator-owned aggregate failures and costs only. End the pilot at the agreed date and verify cleanup.

Proceed only if every approved journey succeeds, participants can explain access choices, withdrawals work within agreed deadlines, all alerts reach a human and costs stay inside the agreed budget. Stop immediately on unauthorized data, unclear consent, broken deletion, security incident, unresolved delivery confusion or budget breach. Disable affected admissions, preserve minimal incident evidence, notify the responsible reviewer and assess legal notification duties. A later biometric pilot separately needs opaque HPKE, eligible attested hardware, approved phones, current authority, independent reviews, evaluation evidence, receipt and lease controls and explicit founder authorization. Android 10/11 cannot qualify for this hardware-only path.

## Play submission preparation

- Confirm ownership, name clearance and developer identity for org.jeelunbound.photofriends. Current internal version code 1 and name 0.1-internal. Assign increasing codes and reviewed version names per upload. Never upload .authlocal or .staging. Decide Play App Signing, separate offline upload key, restricted signers, recovery owner and certificate rotation before registering production fingerprints. No signing keys generated.
- Source min 29, target/compile 37. [Play target policy](https://support.google.com/googleplay/android-developer/answer/11926878) lists API 36 for phone submissions from August 2026. Check again at submission. Validate every shipped ABI, 16 KiB alignment including ZIP and runtime native loads, cold starts, split installation, low memory, offline upgrade and backup exclusion in a separately authorized release build.
- Verify account type, developer contact, device checks, applicable [closed testing](https://support.google.com/googleplay/android-developer/answer/14151465) for newer personal accounts (12 testers opted in continuously for 14 days), content rating, ads declaration, audience, app access instructions and reviewer test accounts. The pilot does not automatically satisfy Play testing.
- [Photo access declaration](https://support.google.com/googleplay/android-developer/answer/16558241) must demonstrate that repeat local discovery across permitted images is core, why single import is insufficient and how users restrict access. Prefer scoped selection where possible. READ_EXTERNAL_STORAGE through API 32, READ_MEDIA_IMAGES from 33 and selected visual access on 34+. No video or contacts in release. INTERNET and ACCESS_NETWORK_STATE support authenticated operations. Review merged SDK READ_GSERVICES and signature-only internal receiver permission. Verify Android Photo Picker URI grants independently from MediaStore changes.
- [Data Safety](https://support.google.com/googleplay/android-developer/answer/10787469) draft for metadata pilot: review email, user ID, profile name/username, relationships, auth/device identifiers, App Check and diagnostic metadata, purposes of account management, security and app operation. Distinguish required versus optional and processors from sharing. Confirm transport encryption, deletion, retention, any SDK telemetry and IP handling against actual final traffic. Gallery comparison stays local. User-directed shares and optional encrypted pairing exports require separate disclosure and assessment. Reassess sensitive data, attestation and relay before any feature change. No blanket zero-collection claim.
- Require public privacy notice, in-app link, support address, in-app deletion and an accessible outside-app [account deletion URL](https://support.google.com/googleplay/android-developer/answer/13327111) naming the app and describing retention. Founder must supply tested URLs and a monitored contact. Obtain qualified privacy and age review.
- Follow [asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151). Prepare a 512×512 store icon and 1,024×500 JPEG or 24-bit PNG feature graphic without alpha. Capture at least two representative actual phone screens with fictional media, including People, review, Undo and privacy settings. Verify captions, contrast, ABI and dimensions. No credential screens or identifiable people. Exclude disabled features from marketing.

### Listing copy for review

**Title** Photo Mitra

**Short description** Find photos of friends on your phone and choose which ones to share.

**Full description** After a trip, it can take a while to pick out everyone’s photos. Pair with a friend by exchanging files and checking a code together. With their permission, Photo Mitra looks through the photos you allow on your phone. Review suggestions for each friend and check uncertain matches separately. Choose the pictures you want and open Android’s share menu. You decide which app and recipient to use. Undo puts photos back on your pending list. It cannot recall copies another app has received.

**Internal release note** Review photos by friend, check uncertain suggestions manually and share the reviewed versions through Android. Matching may miss faces or suggest the wrong person. Large scans stop after 20,000 listed rows. Connected exchange remains unavailable.

If a release incident occurs, halt staged rollout, disable the affected hosted admissions, keep deletion available, assess disclosure obligations and ship a reviewed higher-code correction. A server rollback cannot revoke installed builds or recipient copies.
