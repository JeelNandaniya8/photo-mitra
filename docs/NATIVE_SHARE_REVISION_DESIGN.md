# Native share: keep the reviewed photo revision

## Observed boundary

PeopleInbox.send revalidates the selected PhotoRevision and passes a read-only MediaStore URI to AndroidShareHandoff. MediaStore is live: a receiving app may read the URI after the chooser opens. The current checks prove rejection of changes before Send, not immutability after the handoff. Android's temporary URI grant authorizes access; it does not freeze data or prove delivery.

## Release-safety design

Prefer an explicit one-time, app-private cache snapshot per selected revision with a narrow non-exported FileProvider, over passing a live URI or serving it through a pipe. Stage on the disk executor only after explicit Send, and use a fresh private per-batch directory with opaque names. Stream the actual bytes once into the proposed snapshot while computing SHA-256; compare that hash with the exact reviewed MatchedGalleryPhoto.sha256, validate metadata and live gallery scope before and after the copy, and discard the entire batch on any ambiguity, change or revoke. Do not separate digest verification from the copy. Do not decode, recompress, alter EXIF, upload or include paths in diagnostics. Use the existing per-image limit, plus a tested aggregate byte/batch quota and free-space reserve. No fallback to a live URI when staging fails.

Keep staging before the fresh connected sharing preflight, with the existing account/session/screen/permission and freshness checks immediately before launch; the local share ledger must roll back or remain untouched when the chooser cannot launch. Grant read-only access for only that completed batch through ClipData; never grant write, prefix or persistable access. Do not share other cache directories. No backup, no gallery insertion, no account-crossed lookup.

Do not delete on chooser return: another app may open the URI asynchronously. Before launch, clean partial or failed batches immediately; after launch, keep a documented short grace period with byte limits and sweep expired batches on startup and later handoffs. Review delayed-reader compatibility, disk eviction, and cleanup on account logout/deletion explicitly. If a strict URI expiry is a requirement, plain FileProvider plus opportunistic cleanup is insufficient; specify expiration at open via provider policy, and do not claim that already opened or copied bytes can be recalled. Do not silently change the existing Undo semantics: it changes the local handoff ledger only.

## Acceptance checks using fictional photos

1. Edit the original under the same URI after the chooser launches. A receiving test activity with only the transient grant must receive the exact reviewed bytes; repeat for delayed open and a multi-photo batch.
2. Mutation or deletion while staging rejects the full handoff, no history change and no leftover partial file. Check account switch/revoked permission prior to launch, quota/free-space failure, and chooser-launch failure.
3. Verify the receiver cannot write or browse neighboring files; after documented expiry/cleanup a new open fails. Include cleanup across process recreation and privacy claims that accurately describe temporary device-local copies.
4. Inspect preview and the authorized unchanged-photo Share/Undo path. Observe without asserting successful third-party receipt. Do not use real photos.

## Implementation and remaining checks

- The Send worker copies and hashes each selected photo in the same pass. Staging rejects the entire batch on a mismatch and never forwards the original URI. Staging precedes the ledger write and connected live preflight. Only the still-pending snapshots receive grants.
- The app-private cache is limited to 16 MiB per photo, 64 MiB per batch, eight retained batches and 128 MiB total with a 32 MiB free-space reserve. The provider permits new reads for up to ten minutes in the same boot, subject to Android's own grant lifetime and cache eviction. It serves exact item URIs with read-only grants. [Android URI grant rules](https://developer.android.com/guide/topics/manifest/grant-uri-permission-element)
- Snapshots contain the original bytes, including embedded metadata, and have no separate app-layer encryption. They are outside backup. Failed staging and launch attempt immediate cleanup. Startup and later staging sweep expired or interrupted batches. Connected batches require the same verified account when opened and are queued for cleanup on logout or deletion. There is no elapsed-time guarantee for physical deletion while the app is inactive. An opened descriptor or a copy held by another app cannot be revoked by Undo, permission withdrawal or cache cleanup.
- API 29, 30 and 36 instrumentation passed delayed single and multi-photo reads across UIDs using the captured chooser payload, including changed originals, grant restrictions, bad staging and simulated expiry. The separate real chooser regression passed reselection or retry, Back and Undo. Actual elapsed expiry and disk pressure remain unverified.
