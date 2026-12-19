# Add a public P-256 agreement hook for HPKE recipients

Local draft for review before submission.

Android apps can generate P-256 agreement keys in Android Keystore on API 31 and later. JCA `KeyAgreement` can derive an ECDH result using the private-key handle. HPKE interoperability requires using that handle while retaining the existing RFC 9180 suite and encoding.

The six-argument HPKE constructor accepts a `KEM`. In 1.87, `KEM.Decap` has package visibility, and a subclass in an application package cannot override it. Built-in P-256 DHKEM expects a BC private key backed by a scalar. [KEM source](https://github.com/bcgit/bc-java/blob/r1rv87/core/src/main/java/org/bouncycastle/crypto/hpke/KEM.java#L33-L57)

Could BC expose a supported recipient API that accepts the corresponding P-256 public key and an agreement callback backed by an opaque key? BC would validate the encapsulated point before calling the callback and retain DHKEM context construction, extract-and-expand, HPKE key scheduling and AEAD. The callback would perform only the following operation. The key handle represents a generic test key generated in Android Keystore.

```java
KeyAgreement agreement = KeyAgreement.getInstance("ECDH", "AndroidKeyStore");
agreement.init(recipientKeyHandle);
agreement.doPhase(validatedP256EphemeralPublicKey, true);
return agreement.generateSecret();
```

The API should specify ownership and erasure of the returned ECDH buffer, reject invalid points or a result of the wrong length, and propagate key deletion or provider failures without retrying through a software key.

Acceptance tests should cover RFC 9180 Appendix A.3.1, interoperability with the existing Base-mode sender using P-256/HKDF-SHA256/AES-128-GCM, 65-byte uncompressed encapsulation, nonempty info and AAD, and rejection of wrong keys, altered ciphertext and malformed points. Use a separate Android API 31+ synthetic test with an actual non-exportable key and a deleted-alias case. [RFC 9180](https://www.rfc-editor.org/rfc/rfc9180.html#appendix-A.3.1)

## Local follow-up · 18 December 2026

Draft remains unsent. The [Android HPKE entry point](https://developer.android.com/reference/android/crypto/hpke/Hpke) accepts a PrivateKey, but the [KEM documentation](https://developer.android.com/reference/android/crypto/hpke/KemParameterSpec) specifies only X25519 as implemented. The P-256 constant alone cannot establish support for a Keystore recipient. [BC upstream KEM](https://github.com/bcgit/bc-java/blob/main/core/src/main/java/org/bouncycastle/crypto/hpke/KEM.java) still has package-private Decap. [OpenSSL HPKE](https://docs.openssl.org/3.5/man3/OSSL_HPKE_CTX_new/) takes an EVP_PKEY. No supported Android Keystore bridge for this receiver was identified. A custom provider bridge would add a separate trusted component.

Reopen on a documented opaque P-256 recipient API with peer-point validation, bound recipient public key, unchanged RFC 9180 suite and no scalar export. Then run the existing vector suite with the provider and an independent sender against a fresh emulator key. Check wrong recipient, changed AAD, deletion and no fallback. Physical assurance remains separate.
