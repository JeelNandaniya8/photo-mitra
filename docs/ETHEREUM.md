# Ethereum wallet identity

## Optional account proof · 6 December 2026

Open **Optional wallet verification** in the verified Android account profile. The version 2 EIP-712 request binds the intended EOA address to an installation-local random account binding and the public offline pairing-key fingerprint. The account's Firebase UID stays inside Photo Mitra. The private, no-backup record is scoped to that UID and accessed only through the current verified session. This is evidence of wallet control when signed. Signup, friend search, matching and sharing work independently.

Review the request in a compatible wallet, then import its response file or paste the signature and tap **Verify wallet signature**. The existing Android callback accepts only the nonce and signature and routes a matching response to its account or offline pairing screen for review. A fresh random nonce expires after 15 minutes according to the device clock and is consumed atomically on valid verification. The wallet address is fixed by the request. A different address requires explicit replacement confirmation, and the prior proof remains linked until verification of the replacement. Cancelling preserves that prior proof. Removing the link deletes its pending request and stored proof. Account deletion includes local wallet cleanup. On a replacement installation or device key, create a fresh proof after authenticating through the regular account flow.

The account proof remains local and is ineligible for the version 1 offline pairing certificate. Pairing certificates remain separate and optional. Wallet proof grants zero authentication, friendship, device trust, biometric consent or sharing privileges. Signing uses the fixed Sepolia domain and sends zero transactions. The local browser helper accepts both schemas. Exporting a request discloses the specific wallet, public device identifier and, for version 2, its random account binding to the chosen file destination or wallet.

API 36 with Firebase Auth Emulator and two fictional accounts verified valid and invalid signatures, expiry, replay, incorrect account/device binding, account switching, callback approval, replacement and local removal. The original offline proof and its cancellation UI passed targeted regression checks. The browser helper was exercised with a mock EIP-1193 provider. Release Kotlin compiled.

Native Connect Wallet is pending. Reown AppKit needs a founder-approved project with a public Project ID, Photo Mitra app metadata and an Android redirect. Review Reown's applicable terms and SDK license before adopting it. The file workflow requires no Reown configuration. Real wallet interoperability and physical-device validation are separate checks. [Reown Android setup](https://docs.reown.com/appkit/android/core/usage) · [Reown terms](https://reown.com/terms-of-service)

## Original device proof · 22 November 2026

Decision recorded 22 November 2026. The first Ethereum feature links an externally controlled wallet address to this device's public pairing-key identifier through an EIP-712 message. It is optional. Pairing, photo recognition and sharing remain usable independently.

A user enters a wallet address, exports the exact typed signing request, reviews it in an EIP-712 wallet tool and pastes the returned EOA signature. Photo Mitra verifies the expected signer locally against the saved request. The challenge contains a random one-time nonce, device identifier, fixed app domain/purpose, issuance and expiry. Successful verification atomically consumes the pending challenge. Preparing a new request replaces the old one.

The Sepolia chain ID is a domain restriction for this development proof. A signature does not deploy a contract or send a testnet transaction. This feature establishes control of an EOA at signing time. It does not establish a person's name, continued account control, liveness, developer authorship, security of their wallet or ownership of any pictured face.

The signature request includes the wallet address and public device identifier. Exporting it makes those values available to the selected wallet tool or file destination. Sharing a friend reply with its wallet checkbox selected links that address to the reference for that recipient. Raw photos, face embeddings, contact books and friend relationships are absent. Public-chain publication would make identity links visible, so this phase keeps the proof in private app storage. Removing the local proof cannot remove a previously exported file or signature.

## Friend pairing

When preparing a friend reply, a separate unchecked consent box offers to include the wallet proof. The certificate goes inside the recipient-encrypted payload, covered by the sender's P-256 device signature. The recipient reconstructs the fixed EIP-712 challenge and checks the wallet signature against exactly the public key signing that reference. Invalid certificates cannot fall back to an unsigned state.

Creating and initially accepting a wallet-backed reply requires the signed 15-minute request to be fresh. A previously accepted encrypted friend record revalidates its historical signature on reload, without asserting current wallet control. The wallet address appears before approval and alongside that friend's pending photos. Comparison codes remain part of in-person pairing. Existing v1 device-only files remain readable and display their lack of a wallet certificate.

Replacing a known wallet-backed friend with a device-only record fails closed. A different wallet requires a visible checkbox confirming the old-to-new change, and the store compares the previously approved address again inside its transaction. Removing the sender's local wallet proof stops its future inclusion, while previously delivered copies remain with their recipients. On-chain revocation is not implemented. Smart-contract accounts need a separate ERC-1271 verification path. This phase supports EOA signatures.

No mainnet deployment, real-fund transaction, paid node, token or Foundation affiliation is part of the feature. Source publication and a consented multi-wallet device evaluation remain further work.

## Design decision

The need-blockchain check supports a hybrid design with a narrow portable identity proof. The photo search and share intent already work on phones. An off-chain standard signature adds an independently checkable Ethereum account binding without publishing biometric information or requiring transaction fees. The need for a shared on-chain revocation registry remains unproven.

Ethics/trust review permits an optional local development proof with visible purpose, expiry, signer and exported data. The UI must never call a locally imported signature a public-chain registration or proof of a human identity. The user controls export, signature submission and local removal.

Verified primary references on 22 November 2026 follow.

- [EIP-712](https://eips.ethereum.org/EIPS/eip-712) defines typed structured data hashing/signing and leaves replay protection to the application.
- [Web3j message signing](https://docs.web3j.io/4.12.3/advanced/message_signing/) describes signature recovery. The implementation uses the typed-data hash.
- [Ethereum networks](https://ethereum.org/developers/docs/networks/) distinguishes development/test networks from mainnet.

## Implementation and verification

The integration uses Web3j crypto 4.12.3 with Java 17 compatibility. Blob-transaction native dependencies are excluded. Android packaging merges dependency licence/disclaimer resources. Core tests include the official Ethereum Mail digest vector, real disposable EOA signatures, wrong wallets, changed nonce/device/time, expiry and noncanonical signatures. Native store tests exercise restart, one-time consumption, replacement and local removal. The exact packaged checkpoint and results are in [verification summary](verification-summary.json). Actual mobile-wallet signing and smart-contract wallets remain unverified.

Wallet proof pairing uses the existing signature primitive. The nonce belongs to the initial device binding; this public binding certificate can accompany more than one recipient-encrypted reply during its validity, after separate consent each time. Each reply still has its own one-time recipient invitation and device signature. This certificate does not authorize funds or arbitrary reference access.


## Wallet return flow source

At the founder's request, automated and runtime testing is deferred for these newer changes. The source was compiled with assembleDebug only. The current internal APK includes this untested development code. The earlier 125-test pairing checkpoint is historical.

A wallet tool can return a JSON file containing exactly two public string fields, nonce and signature. The nonce is the current request's message.nonce, and the signature is the 65-byte EOA EIP-712 signature. The file import is capped at 2048 bytes. Import and export request provider cancellation and stream closure after 30 seconds or when the Activity is destroyed. Cancellation runs off the UI thread and is bound to the particular transfer; enforcement also depends on the document provider honoring cancellation/closure. A matching pending request must still exist.

The callback endpoint is photomitra://wallet-signature/callback with nonce and signature query parameters. The endpoint accepts no transactions, replacement typed data, redirects, arbitrary intents or keys. It checks the URI shape, query fields and bounds. Ethereum identity checks the saved nonce and shows the returned signature for the user to approve. Verification and nonce consumption use the same locked store operation. The callback alone does not create a verified wallet record.

Direct wallet connection remains incomplete. The official Reown Android integration requires a Project ID and app metadata. The reviewed SDK has community licence conditions. No provider account, licence acceptance, SDK installation, paid service or live connection was created by this source work. Provider selection/configuration and real wallet validation remain pending.

## Request lifecycle checkpoint — 23 November 2026

The screen now rechecks a pending request on resume and while visible, with no background timer after leaving it. Expiry or a clock change before issuance clears the displayed signature/request and returns to preparing a new request. The store rejects requests outside both time boundaries. Manual verification captures the displayed nonce and passes it into the same locked verification operation, just like an imported response. Export rechecks that its displayed request is still the current one before writing. Incoming callback extras are consumed once even when stale, so they cannot be reapplied on a later refresh.

This lifecycle source is compile-only development work. Tests, lint, screenshots and a live-wallet round trip remain deferred at the founder's request. Before accepting it as verified, cover expiry while visible/backgrounded, clock rollback, stale callback after request replacement, nonce replacement between display and Verify, provider read/write stalls, cancellation during opening/reading/writing and rotation during transfer. Earlier test counts do not validate these changes.

Provider setup reached the Reown dashboard sign-in page. The founder must sign in or supply the intended public Project ID before its project configuration can continue. No unrelated provider project, private credential or invented public site/icon is used.

References reviewed for this change: [Android ContentResolver cancellation](https://developer.android.com/reference/android/content/ContentResolver), [OWASP deep-link input validation](https://mas.owasp.org/MASTG/best-practices/MASTG-BEST-0071/). These support the API/input handling approach; they are not evidence of runtime behavior in this build.

## Local browser signing helper

The optional [local wallet helper](../tools/wallet-signer/README.md) implements the other side of the existing file flow: open Android's typed-data export, choose a browser-injected EOA wallet, review/consent, request `eth_signTypedData_v4`, then download the two-field response for Android import. Its loopback-only static server has no upload or RPC endpoint. Domain/types/purpose/expiry and selected account are restricted before a signing request. No remote library or provider account was added. JavaScript/Python syntax checks passed; runtime, screenshots and a real wallet round trip remain untested. This is a developer helper, not native Connect Wallet or an on-chain integration.
