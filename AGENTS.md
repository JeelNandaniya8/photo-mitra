# Photo Mitra engineering instructions

Work exclusively in the Photo Mitra child project. Preserve Saanvero and unrelated projects.

- Product owner: Jeel Unbound. The name Photo Mitra is provisional; domain and trademark clearance remain unverified.
- Native Android only for current development. Do not schedule iOS development, Swift tests, CryptoKit interoperability or iOS-specific requirements. No hybrid mobile framework.
- Kotlin, strict input validation and small independently testable modules.
- The historical product specification is ../../output/photo-sharing/APP_PLAN.md. Follow [connected architecture](docs/CONNECTED_ARCHITECTURE.md) for all connected architecture decisions.
- Public-source intent is approved. Choose and apply a compatible licence before publication; do not publish private parent-project code.
- Never log photos, biometric vectors, contact books, credentials or encryption keys.
- Keep originals, enrollment portraits, recognition, embeddings, authorized reference copies, gallery scans, queues, match caches, history and share handoffs on-device. Move gallery photos only through explicit native sharing.
- Reuse Firebase Auth and prefer Firestore for minimal metadata and temporary recipient-device-encrypted relay ciphertext. Use on-demand serverless functions for security-sensitive authority only. Keep adapters replaceable. No dedicated production servers, cloud inference or public/permanent reference storage.
- Connected matching requires local enrollment, an accepted friendship, separate directional consent, independently verified pinned device keys, a current reference revision and fresh authorization. Keep offline encrypted pairing independent. Ethereum remains optional for ordinary photo sharing.
- Cap pilot relay retention at seven days and offline authorization at 24 hours. Deny expired relay access before physical cleanup. Require fresh approval for new or replaced devices. Review the encryption and reference protocol before enabling transfer. Use synthetic data and local Firebase emulators. Email first. Paid SMS, billing and production deployment require founder approval.
- Shared means the user invoked our Send flow, not verified delivery by WhatsApp or another app. Support undo.
- Record actual device/model tests separately. Do not claim one-lakh-user capacity without measured load evidence.
- Do not create paid resources or purchase tokens without founder approval.

## Development workflow

- Follow the product strategist's checkpoint instructions. On Continue, resume the next unfinished priority within the authorized checkpoint. Use `docs/OFFLINE_PROGRESS.md` as the single concise progress record and consult existing evidence as needed. Reuse completed work and never regenerate the handover unless requested.
- Inspect only relevant files and sections. Reuse existing context, documentation, architecture and components. Exclude generated files, dependencies, binaries and irrelevant build artifacts from routine context. Filter large outputs and logs before reading them.
- Prefer targeted patches, batch related operations and use the minimum sufficient investigation. Avoid unnecessary skills, subagents, external research, repeated planning, redundant tool calls and broad audits. Keep routine replies concise.
- Preserve functionality, privacy, security, accuracy, accessibility, performance, UI/UX and maintainability when reducing usage.
- Run targeted tests for changes and comprehensive tests at meaningful milestones. Respect an explicit testing pause. Report only checks actually performed.
- Generate or export a distributable APK only at the founder's explicit request. Keep the existing export unchanged otherwise, including after code changes or Continue. Use internal incremental debug builds only when needed for compilation, tests or native preview. Avoid unnecessary full builds, APK signature verification and checksums.
- Pause the preview watcher with `.preview-build-paused` before manual build or device work. Resume it after the manual work. Preview builds use the internal debug APK.
