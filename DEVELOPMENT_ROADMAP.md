# Development Roadmap — Inner Circle

**26 December 2026 · Version 1 local development and acceptance closed.** [Handover and independent results](PROJECT_HANDOVER.md) supersede earlier status and sequencing. A1 closed. The owner chose a fresh install without migration. Preserve the original installation unless removal is explicitly approved. The owner [waived external specialist certification](release/INDEPENDENT.md) and authorised isolated D0–D7. [Source delivery, physical acceptance, backup and activation gates](release/OWNER.md#release-gates) remain open. R0, signed LOCKED build, deny-all Firestore, no billing or distribution. Groups deferred to Version 2.

## Historical records

**24 December 2026 · Android integration authority.** The owner authorises Android integration and controlled local Firebase emulator verification before consolidated acceptance. Only an isolated local test package may add INTERNET. Keep the offline preview without INTERNET. This supersedes earlier host-only restrictions. Preserve R0 and all independent, physical, cryptographic, security, licensing, signing and release gates. No independent acceptance now, live provisioning, production access, public exposure, billing, paid fallback, replacement production signer, distribution or Version 2.

**Android implementation · `d604b26`.** The opt-in firebaseLocal package wires the provider through vault bootstrap, explicit enrolment, signed Contact Info codes, verified Signal sessions, encrypted queue and receipt recovery, WorkManager and private alerts. The preview and release configuration remain offline. The consolidated host run passed 106/106 tests and the single Firestore rules run passed 54/54. [Owner setup and limits](firebase/README.md#owner-controlled-setup-after-acceptance) and [current handover](PROJECT_HANDOVER.md) govern the remaining gates. No Android runtime or live-service acceptance is implied.

**24 December 2026 · Owner amendment.** Spark, Standard Firestore and anonymous Auth are selected. Provider-specific work and local verification precede consolidated physical and independent acceptance. This supersedes earlier selection and sequencing instructions. Preserve R0, one-to-one scope, separate provisioning and activation authority, the offline APK and every formal acceptance gate. See the [transport record](firebase/README.md).

**Owner directive · 23 December 2026 · from d47630f.** Continue all achievable offline Version 1 work through Stages 5, 7, 8 and 9 in one session. Use targeted implementation checks and one final consolidated automated regression. Defer separate Stage 4 and subsequent independent acceptance, comprehensive security review and physical tests to consolidated acceptance. Preserve R0, original lineage and app data, all existing security and release gates and separate explicit approvals for provider selection, provisioning and live activation. Only reproducible in-scope defects justify corrections to accepted work. Stop after the isolated offline candidate and handover, before independent review or Version 2.

**Owner authorisation · 23 December 2026.** From original main `e974a18`, proceed with transport evaluation, offline implementation and simulated verification before consolidated device acceptance and independent external security review. This changes the sequence only. Retain every physical, cryptographic, security, licensing, signing and release gate. No provider selection, provisioning, billing, paid infrastructure, INTERNET permission or live exposure is authorised. R0 applies throughout.

**Binding Version 1 amendment.** Only secure private one-to-one messaging is in scope. Stage 6 group functionality in its entirety is deferred to Version 2 and excluded from Version 1 implementation and acceptance. This decision and the offline authorisation supersede contrary sequencing and scope in historical records below.

---

## Stage 1 — Native Android Application Foundation (`v0.1.0`, incl. Stage 1A & 1B) — **HARDENED BASELINE (PHYSICAL VERIFICATION PENDING)**
- Native Kotlin, Jetpack Compose, Material 3, MVVM architecture.
- Calm visual identity (System, Dark, Light, AMOLED Dark), system typography, custom interlocking-circle adaptive icon.
- Minimal single-field onboarding with 256-bit Keystore-wrapped (Format v2 AAD-bound) local device identity.
- SQLCipher Community Edition (`net.zetetic:sqlcipher-android:4.10.0`) encrypted Room database with custom fail-closed non-destructive `FailClosedSqlCipherOpenHelperFactory`, defensive passphrase zeroization, and conservative `.db`/`-wal`/`-shm`/`-journal` artifact preservation.
- Transactional Room writes, serialized sandbox concurrency, fixed conversation scroll & error feedback, off-main-thread startup bootstrap, sensitive clipboard copy, local deletion, and build-gated debug sandbox.
- Zero sensitive or networking permissions (`INTERNET` and `CAMERA` absent). AndroidX supplies a package-scoped signature permission for dynamic receivers. Cloud backup and device transfer are excluded.
- Fail-closed Stage 2–5 security, networking, and notification interfaces.
- Independently verified 46/46 baseline and 51/51 hardened JVM and Robolectric tests. Physical Android 13 test-device functional evidence is recorded separately.

**Historical gate, deferred by the owner on 19 December 2026.** Connect a physical Android test device over Wireless ADB and run the isolated native missing-wrapper, incorrect-passphrase, corruption and recovery checks plus the full identity comparison across an OS reboot. Resolve confirmed failures and record the observed results. The owner authorized source work while device checks remain pending.

---

## Stage 2 — Secure Device Identity and Invitation Pairing (`v0.2.0`)

**Current development preview.** See [the handover](PROJECT_HANDOVER.md) for host checks and remaining device and release gates.

- Use Android Keystore ECDSA P-256 authentication. Prefer StrongBox and require verified TEE backing otherwise. Disable pairing and authentication for software-only or unverifiable keys while keeping independently valid Stage 1B vault access. Preserve established identities and avoid transferring trust to replacement keys.
- Implement four signed offline messages for invitation, acceptance, final confirmation and acknowledgement. Bind the transcript, identities, public keys, roles, nonces and original expiration. Require explicit consent and out-of-band fingerprint comparison. Persist replay prevention and distinguish incomplete pairing from peer-confirmed completion. Use 15-minute invitations by default and an optional one-hour preset.
- Add a non-destructive SQLCipher-backed Room v1-to-v2 migration. Preserve the Stage 1B messages, conversations, settings, identity and keys. Store pairing sessions, transcript commitments, trust, revocation and replay and clock state transactionally.
- Use CameraX and pure-Java ZXing for offline QR, with manual code parity and camera permission requested on demand. Keep images in memory and preserve zero networking permissions, zero Play Services and R0.
- Revoke active trust, retain encrypted history read-only by default, offer explicit local history deletion and require fresh authenticated pairing to restore trust. Preserve the application ID, advance to version code 2 and verify hardware backing and end-to-end pairing on two real Android devices before formal Stage 3 acceptance.

---

**Owner authorisation · 23 December 2026.** Offline Stage 3 development and automated verification may proceed before consolidated physical acceptance and independent review. This changes sequencing only. All outstanding device checks, independent pairing and cryptographic review, signing and distribution requirements remain open. The Stage 4 offline authorisation above supersedes the original implementation hold. Formal acceptance requires the outstanding evidence.

## Stage 3 — End-to-End Encryption and Secure Key Management (`v0.3.0`)

**Locally verifiable scope complete · formal acceptance pending.** [Consolidated report](PROJECT_HANDOVER.md) covers libsignal 0.110.0, 75 passing host tests, the isolated 64-bit APK and remaining gates. Live transport remains locked.

- Finalize evaluation between maintained OpenMLS (RFC 9420) and maintained `libsignal` (X3DH/PQXDH + Double Ratchet) considering security audits, licensing, 16 KB page alignment, and APK size.
- Implement authenticated E2EE encryption/decryption, forward secrecy, post-compromise security, key rotation, and revocation.
- Implement out-of-band peer identity fingerprints / safety numbers in Settings & Contact Info.
- Pass dedicated cryptographic test vectors, tamper, replay, and key-recovery security tests before unlocking networking.

---

## Stage 4 — Real-Time Encrypted Internet Messaging (`v0.4.0`)

**Local scope complete. Live transport acceptance pending.** See the [consolidated handover](PROJECT_HANDOVER.md) for the test results and outstanding approvals.

- Firebase Spark selected. Keep the tested provider isolated from all APK variants pending separate approval.
- For a Firestore deployment, enforce strict least-privilege security rules (conversation membership checks, encrypted envelope schema validation, minimal metadata).
- Implement `EncryptedMessageTransport`, `OfflineOutboxQueue` with bounded exponential backoff, idempotent deduplication, and automatic Wi-Fi reconnection sync.
- Enforce free-tier read/write quota discipline.
- Local acceptance uses separate simulated endpoints for authenticated one-to-one send and receive, encrypted durable queues, acknowledgement and status, offline delivery, reconnection, retries, duplicates, ordering, restart, tampering, revocation and private notification handling. The Firebase emulators execute the local rules and provider tests. Real Wi-Fi, deployed rules, quota and live acceptance remain gated.

---

## Stage 5 — Background Notifications and Offline Synchronisation

**Offline implementation in 1.0.0-rc01.** Connected one-time WorkManager jobs, bounded queue recovery, verified incoming storage, generic local notifications, sound controls, permission handling and inbox navigation. The preview keeps the relay disabled. The R0 fallback uses event-driven sync. Trusted push, provider configuration, real wakeups and device acceptance are outstanding.
- Any future remote `NotificationBridge` requires zero-cost trusted push delivery (subject to free-tier verification; never embed Firebase Admin credentials in the client).
- Default strictly to generic private notifications (`"New message."`) with zero plaintext message leakage in push payloads.
- Battery-conscious WorkManager sync for pending outbox envelopes without polling or wake-lock abuse.

---

## Stage 6 — Deferred to Version 2

Group messaging and all related functionality are outside Version 1. Proceed from Stage 5 to Stage 7 for Version 1.

---

## Stage 7 — Comprehensive Security Audit (`v0.7.0`)
- Implemented generic-only alert and work metadata, on-demand notification permission and FLAG_SECURE. Independent consolidated checks remain open.
- Full threat-model review, dependency CVE audit, Firestore rules adversarial testing, static/dynamic analysis, memory & clipboard hygiene audit, and cryptographic protocol verification.

---

## Stage 8 — Performance, Battery and Resource Optimisation (`v0.8.0`)
- Host coverage includes bounded batches, continuation, idle writes, interruption, restart and listener cancellation. No new performance targets.
- Real-world profiling on budget Android 8.0–16 hardware (cold start, RAM ceiling, scroll jank, battery drain, network payload bytes, APK/AAB size audit).

---

## Stage 9 — Signed APK Distribution and Real-World Device Testing (`v1.0.0`)
- Isolated 64-bit offline candidate with release settings, version code 9, existing test certificate and bundled notices. See [release steps](PROJECT_HANDOVER.md). Production release is gated.
- Remove debug-only testing paths, verify `ENABLE_LOCAL_SANDBOX = false` in release, sign release AAB/APK with offline upload keystore, execute end-to-end Wi-Fi multi-device testing, and publish release checksums.
