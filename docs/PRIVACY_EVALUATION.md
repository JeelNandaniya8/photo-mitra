# Privacy and recognition evaluation · draft for review

## Notice for participants

You choose which pictures Android lets Photo Mitra read. Matching happens on your phone. Your gallery originals are never sent to a Photo Mitra server. If you choose Send, Android can give another app a temporary copy of the selected version, including its location or other embedded metadata. That app can keep the copy. Undo restores your local pending list. It cannot recall photos or verify delivery.

Creating a face reference is optional. Choose your own portrait only. The app processes it on your device and saves a mathematical description after confirmation. It can be sensitive even without the portrait. Enrollment does not make it your public profile image. Suggestions can be wrong. Review them before sharing. No public face search, background surveillance or automatic sending.

**Enrollment choice.** “Create my face reference on this phone for local matching. I can remove it later.”

**Separate device choice.** “Allow [friend]’s verified phone [comparison code] to use my encrypted face reference to look for me in photos that phone can access. This does not allow the reverse direction. I have checked the code with my friend.” Offer a clear decline and separate withdrawal. Show the actual device and comparison before confirmation. Replace the device only after a new comparison and approval.

Offline pairing can export an encrypted file. Future connected exchange is disabled. A connected service would manage your verified email account, profile, relationships, device checks and separate permissions. Withdrawal blocks new authorized remote access. An offline device may still use a reference until its current authorization expires. Files already copied cannot be recovered remotely. Removing an offline friend and deleting an online account are separate actions.

Before collecting data, name the operator, processors, support and grievance contacts, hosting locations, applicable lawful grounds, exact retention times, access/correction/erasure process and working deletion URL. Offer a readable notice in participants’ languages. No public policy or legal approval is implied.

## Photo Finder

Choose only an album you have permission to search and people who agreed to this use. The app cannot independently prove who gave permission. A guest agrees in person before choosing their portrait. Cancel to withdraw from the search. Leaving the app can end a guest session. A document provider may use the network or cache opened originals. No direct Google Drive authorization is enabled.

Finder compares faces locally, including faces of other people in group photos. No permanent index is built from album images. Save adds only selected originals to Pictures/Photo Mitra. Share temporarily stages the reviewed originals for another app. They may include location and other metadata. Recipients can keep copies. Neither cancellation nor withdrawal guarantees recall. [Session limits, cleanup and provider review](PHOTO_FINDER.md) must be included in pilot consent and deletion exercises.

## Inventory and deletion

Use the [pilot inventory](PRODUCTION_PILOT.md#data-inventory-and-draft-privacy-notice) for account and abuse limits. The following distinctions govern review.

| Data | Purpose and access | Retention and withdrawal |
|---|---|---|
| Gallery and avatar URIs | Android grants, local display and comparison. Picker grants differ from MediaStore scope | Recheck readable content. Revoking one grant may leave another. Original belongs to its source. |
| Local enrollment, installed reference, model and revision | Account-scoped encrypted storage. Enrollment and per-device consent separate. Offline records independent | Replace or withdraw locally. Discard obsolete matches. Require eligible key, current relationship and grant for each connected copy. No automatic remote erasure guarantee. |
| Decisions, thumbnails, selections and history | In-memory scan decisions up to 4,096. Private per-recipient handoff ledger | Invalidate stale selections on scope, account or reference change. Preserve legitimate history and unrelated offline records. Undo affects ledger only. |
| Share staging | Private cache, scoped read grant, original bytes without extra app encryption | New reads up to ten minutes. Cleanup after failures and on later sweeps. Eviction can occur earlier. Open descriptors can outlive expiry. See [snapshot limits](NATIVE_SHARE_REVISION_DESIGN.md). |
| Auth and relationship metadata | Verified account and approved server identities. Deny direct client database access | Deny immediately on accepted deletion. Bounded worker removes profile, username, memberships, edges, pins, device records, grants, challenges, budgets and associated relay records. Retry interrupted cleanup. Revoke sessions and delete Auth identity. Verify account-scoped local cleanup and key removal separately. |
| Attestation | Private verifier handles transient chains. Store evidence serials, approved root identifiers, levels, epoch, policy and expiry for trust checks | Reservations five minutes. Evidence deadline is an access limit. Approve purge of inactive device evidence, tombstones, completed jobs, platform logs and backups before staging. |
| Reference relay and receipts | Recipient-device ciphertext only, no plaintext server reference. Encrypted local recovery and delivery identifiers | At most seven days of relay access. Durable installation before ACK. ACK removes ciphertext. Expiry denies before eventual physical deletion. Jobs carry routing metadata, never keys. Offline authorization ≤24 hours, bounded by evidence. Revalidate before Send. |
| Optional wallet and contacts | Local wallet signature proof. User-exported file exposes address and public binding. Contact suggestions confined to isolated debug fixtures | Disconnect locally. Outside copies remain. Release requests no contact access. No remote directory. |

Review account deletion with recent authentication within five minutes. Test denial at tombstone, partial cleanup with deferred retry, re-entry after interruption, Auth deletion, absent local keys, preserved unrelated user and offline record. Do not present admission or logical expiry as physical erasure. Reconcile platform retention and incident response with processors.

### India and platform review

The [DPDP commencement notification](https://www.meity.gov.in/static/uploads/2025/11/c56ceae6c383460ca69577428d36828b.pdf) phases commencement, including an 18-month period for many substantive provisions. Check the [Act](https://www.indiacode.nic.in/bitstream/123456789/22037/1/a2023-22.pdf) and [Rules](https://www.meity.gov.in/static/uploads/2025/11/53450e6e5dc0bfa85ebd78686cadad39.pdf) again for the pilot date. Have Indian counsel review current IT/SPDI biometric obligations during transition, scope of personal use versus provider processing, group-photo bystanders, purpose-specific consent, equivalent withdrawal, retention exceptions, grievance deadlines, breach notifications, processors, cross-border transfers and security safeguards. Review under-18 treatment, verifiable guardian consent and restrictions on tracking before any youth use. Propose adults only for initial evaluation. Avoid collecting ID documents as a default. Play disclosures and legal review are separate gates.

## Proposed recognition protocol

No collection is authorized. After ethics, privacy and founder approval, recruit consenting adults privately. Explain voluntary participation, no penalty for leaving, local-only processing, intended recipient, possible misidentification, how to stop, and who responds to complaints. Require consent from everyone in a group frame. For evaluation disable sharing, use isolated devices and numbered trials, keep the name-to-code link separately with the coordinator. Delete originals created for the trial, references and working copies on withdrawal or end of session. Agree a written deadline for aggregate retention and explain when anonymous aggregate results can no longer be removed individually.

1. Freeze model hashes, preprocessing, app version, thresholds and ambiguity margin. Split participants by identity into development and held-out evaluation sets. Use separate enrollment and probe sessions and avoid adjacent near-duplicates. Randomize order. Ground truth comes from consenting participants and a second reviewer, blinded to scores.
2. Balance present and absent friends. Stratify by camera, distance, resolution, orientation, low light, motion blur, occlusion, groups, similar appearances, weak enrollment and one versus several eligible friends. Report failed enrollment and detector misses separately. Never collect inferred demographics.
3. For each photo and eligible friend label truth and outcome (suggested, uncertain, absent). Count TP/FP/FN/TN for automatic suggestions. Count uncertain separately and as unsuggested in automatic recall. Precision = TP/(TP+FP), recall = TP/(TP+FN), FAR = FP/(FP+TN), FRR = FN/(TP+FN). Report uncertain share, wrong-recipient photos, per-person and group outcomes, denominators and missing observations.
4. Pre-register tolerances with the reviewer. Proposed discussion target is an upper 95% bound below 1% for false suggestions on negative trials, with precision and recall floors agreed before seeing results. Zero errors in 300 independent negatives gives approximately a 1% upper bound, repeated images of one person are not independent. Plan participant-cluster confidence intervals and adequate power for strata. Pause on any cross-recipient disclosure or consent breach. Report inconclusive strata and do not tune against the holdout. No accuracy result exists yet.
