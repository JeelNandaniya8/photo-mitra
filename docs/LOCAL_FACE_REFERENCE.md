# Local face-reference preview

This checkpoint adds a local reference, separate from verified-account enrollment and the offline friend exchange. It must never be migrated into an account or sent to a friend automatically. A selected portrait and a face template do not prove identity or liveness.

The screen explains the local purpose before processing. Agree and choose allows transient analysis of one selected portrait; saving is a separate action. Declining or cancelling creates no reference. Only one detected face is accepted. Raw portraits and source URIs are not persisted by this feature. The stored reference includes a versioned consent receipt and model identifier, encrypted in Android Keystore-backed private no-backup storage. Delete removes ciphertext variants and owner-scoped keys; errors remain visible. Delete invalidates pending work before storage removal so a late result cannot restore the reference.

## Bounded ethics and trust check

| Choice | Evidence/constraint | Verdict |
| --- | --- | --- |
| Local reference | Explicit processing consent, separate Save, no network permission | Accept for internal preview; not verified-account enrollment |
| Portrait selection | OS picker selects one image; no contact book or broad-library request | Accept; platform grants only the selected resource |
| Recognition language | No identity, liveness, anonymity or accuracy claim | Required |
| Exit/deletion | Cancel, back and local Delete; no penalty or consent coercion | Required and tested |
| Future friend use | Current consent is local only; authenticated recipient exchange remains unimplemented | Separate future consent and authorization required |

The Kant, Regret and Newspaper checks favor a clear optional local preview over silently collecting or exporting a template. The trust claims are limited to observable permissions, storage and delete behavior. They are not a security certification. Physical-device behavior, user comprehension and real-user model evaluation remain untested.

Android references: [photo picker](https://developer.android.com/training/data-storage/shared/photo-picker), [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files). Source-selected file grants are temporary here; no persistable URI permission is taken.
