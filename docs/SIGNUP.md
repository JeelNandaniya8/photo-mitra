# Email and phone signup

Scope clarified by Jeel on 21 November 2026: email and phone only. Google/Gmail social login and Apple sign-in are excluded.

The native screen supports email account creation, email sign-in, verification email/resend/check, phone-code request/confirmation, recovery of an in-memory received challenge after rotation, session restoration, sign-out and email password reset. Phone users sign in again using a new provider OTP. Input fields do not save credentials in Activity state. The UI cannot report success without a verified provider session; an unverified email stays on the verification screen. These UI checks do not replace backend token verification and ownership checks.

## Current connection boundary

No dedicated Firebase app configuration has been supplied. Default fields are blank and both live authentication flags are false. The gateway fails closed before initializing Firebase or making authentication requests. Form previews disable credential input and submit; they create no account and send no email/SMS. This is not evidence that real email delivery, phone verification, account recovery or account deletion works.

Copy `auth.local.properties.example` to the ignored `auth.local.properties` and use only the public Android client configuration for a dedicated Photo Mitra project. Never reuse the unrelated parent app's project or put server credentials in the APK. The required public fields are project ID, Android application ID and API key; the Android package is `org.jeelunbound.photofriends`. Register the actual signing-certificate fingerprints, enable email/password verification, restrict the API key, configure verification and reset templates, enable email enumeration protection and set the password policy. Set `PHOTO_MITRA_LIVE_AUTH_ENABLED=true` only after configuration is complete.

Phone authentication has an additional explicit opt-in flag. Keep it false until the founder approves billing and SMS region/abuse controls are configured. Firebase requires a billing-linked project for real verification SMS; charges are per SMS. No billing account, paid resource or real SMS was enabled by this work. Client cooldowns are convenience controls, not server abuse protection.

## Local Auth Emulator

Use only the isolated Android emulator, fictional `.invalid` emails and fictional `+1 202-555-01xx` numbers. No Firebase credentials or cloud project are required. The Auth emulator generates links and codes without sending messages. [Firebase Auth Emulator documentation](https://firebase.google.com/docs/emulator-suite/connect_auth)

```sh
firebase emulators:start --only auth --project demo-photo-mitra-auth --config firebase.auth-emulator.json
adb -s emulator-5580 reverse tcp:9099 tcp:9099
PHOTO_MITRA_LIVE_AUTH_ENABLED=false ./gradlew :androidApp:assembleDebug :androidApp:assembleDebugAndroidTest -PphotoMitraAuthEmulator=true
```

The opt-in build uses package `org.jeelunbound.photofriends.authlocal` and internal outputs under `androidApp/build/auth-local`. Its Firebase SDK uses a separate app and only the Auth Emulator at device loopback. The release and regular debug manifests have no emulator network override. Keep the regular preview paused during manual verification. Remove the reverse tunnel when finished.

Run `LocalAuthJourneyTest#emailProfilesAndEnrollment`, force-stop the demo package, then run `#restartAndDelete` and `#phoneOtp` with the same synthetic `authRunId`. Remove the reverse tunnel before `#disconnectedAuthenticationFailsClosed` and restore it for `#reconnectedAuthenticationWorks`. The age-boundary cases advance injected application clocks. Firebase CLI 15.38.1 consumes phone codes on successful use and does not simulate time-based SMS expiry.

## Data and exit

Configured Firebase handles email/password or phone verification and its SDK session. It receives the account details required for those requests. Phone numbers are sent/stored by Google for abuse prevention. These disclosures appear before Send code. The auth gateway receives no photo, contact book or face reference. Auth SDK diagnostics/errors are mapped to generic UI outcomes rather than logged.

Firebase owns standard session persistence; this project adds no custom token/password store. Sign-out invalidates the local SDK session and in-memory phone challenge. It does not delete the account or immediately revoke every previously issued backend token. The Firebase UID is the provider account identifier. Display names, contact details, local device keys and offline friend records remain separate. The account's optional profile photo is selected independently with Android's document picker. Only the device keeps the URI and read grant. Photos are not published or synchronized. The account's encrypted enrollment uses a separate UID-scoped owner and the existing consent and single-face checks. The offline reference is not migrated.

`AccountDeletionGateway` defines unavailable, reauthentication, pending and completed states. A live service must verify a fresh owner session, accept idempotent deletion requests, revoke sessions and relationship/reference grants, and remove account-owned remote data. A client then cleans up only that account's local enrollment and photo grant. Existing offline pairings and sharing history are separate. The demo-only deletion calls the Firebase SDK after a fresh-token check and account-scoped local cleanup. An unavailable network prevents the preflight. A failed local cleanup prevents the provider delete. If the provider result is uncertain after cleanup, the UI reports the partial result. Coordinated production deletion remains unavailable.

People → Options → Friend network preview is available in internal debug builds. The fictional accounts and contact fixtures live in memory. The preview uses exact sample usernames and needs no Android contacts permission. Separate, directional reference grants are tied to a reference revision. The preview neither exchanges embeddings nor participates in the gallery matcher.

The current connected design and production deletion gates are in [connected architecture](CONNECTED_ARCHITECTURE.md).

## Verification before public use

- Verify a real email signup, delivery, verified-session refresh, login, logout and restoration using the dedicated project.
- Verify phone delivery/expiry/resend/cancellation, Play Integrity/reCAPTCHA and activity recreation without disabling app verification. Use Firebase's documented fictional test numbers before any real SMS.
- Backend endpoints must validate current Firebase ID tokens and require the correct owner for every protected read/mutation. There is no authenticated friend service yet.
- Verify password recovery end to end, implement coordinated deletion and establish a retention policy before public release. Validate remote relationship ownership and design a privacy-preserving contact discovery protocol before reading real contacts. Keep Android permission optional and preserve manual search on denial.

Official references: [email/password](https://firebase.google.com/docs/auth/android/password-auth), [phone authentication and number use](https://firebase.google.com/docs/auth/android/phone-auth), [SMS billing requirement](https://firebase.google.com/docs/auth/faq-and-troubleshooting), [pricing](https://firebase.google.com/pricing).

Bounded ethics/trust review: local previews remain accessible without creating an account; provider transfer is explained before submission; missing service configuration cannot collect credentials or invent success; sign-out and explicit phone cancellation remain reachable. Real delivery, account deletion, recovery and server authorization are release gates.
