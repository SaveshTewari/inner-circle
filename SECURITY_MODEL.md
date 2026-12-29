# Version 1 security boundary · production preparation

**26 December 2026 · Configured candidate.** The [LOCKED build](release/CANDIDATE.md) contains the provisioned public client but omits INTERNET and rejects endpoint access. The server denies all clients. The mailbox permissions below describe the isolated and proposed future deployment.

**24 December 2026 · Isolated transport amendment.** See [Firebase transport](firebase/README.md) for device-signed, generation-bound UID claims, wrapped token custody, two-party grants, server rules and revocation. Project UIDs can link pair relationships. Firebase learns metadata. It receives no message plaintext, device keys or safety comparison. A stolen bearer session can expose ciphertext and permit denial of service. Only verified local Signal processing can authenticate a message or receipt. Remote revocation awaits a connected pass. The [owner amendment](release/INDEPENDENT.md) supersedes earlier external review requirements for family V1. No human certification was obtained. Physical checks and separate exposure authority remain mandatory.

Version 1 covers one-to-one text only. Historical group discussions below have no bearing on Version 1 acceptance. Offline builds exclude INTERNET. The isolated emulator permits HTTP only on numeric loopback. The separate production build uses HTTPS, a fixed project and system roots. Disabled builds use invalid public inputs and reject all requests before connection. The new owner signing key is external to Gradle, distinct from every on-device vault, authentication and peer identity key. Signing cannot activate the transport or unlock an existing vault. No OS push or live activation. Separate approval is required for provisioning and activation as detailed in the [handover](PROJECT_HANDOVER.md).

- Local access requires the existing vault and verified device binding. Delivery additionally checks the signed pairing, matching non-sandbox thread, current Signal generation and recorded safety-number comparison. The inviter sends first. Missing state, unavailable hardware, revocation, tampering and invalid context fail closed. Local revocation, explicit rotation and session destruction retire the affected queue in the same transaction. They cannot recall data already handed off.
- The routing identifier is the shared signed pairing transcript digest. The two sides use pair-local role identifiers. This avoids disclosing a stable cross-pair device ID in the envelope. A route and role do not confer access. A live deployment still needs authenticated service membership, strict rules and review of metadata exposure.
- Signal encrypts a frame containing a random UUID, millisecond timestamp, text or storage-receipt tag, and UTF-8 body or referenced UUID. The recipient checks the duplicated public ID and timestamp against the decrypted frame. The suite, version, route, peer and direction are checked locally. The transport sees only routing, direction, version, time, ID and Base64 of the one-byte Signal type plus ciphertext. Receipts do not report reading. No message or key is passed to the notification formatter.
- The receiver commits ratchet progress, history, replay digest and encrypted receipt atomically before consuming the relay item. Exact redelivery is safe to consume without another notification or history entry. A changed duplicate is rejected. Message history, pending ciphertext, retry deadlines, receipts and replay state use the existing vault. The relay has no access to this database. Local clear retires the queue. Authenticated receipt replay proofs survive until delivery retirement. Simulation never sets the remote-transmission flag.
- Android notifications follow authenticated storage of new text only. No push registration or admin credentials. The OS receives a fixed title and body, secret visibility, local-only delivery and an immutable explicit intent to the inbox with no data or extras. Legacy sender-only preferences are ignored. Failed preference reads, denial and blocked channels suppress alerts. Notification display is best effort. A process interruption after storage can lose an alert without losing the message. Android and the user control channel behaviour. Timing and the app name remain observable.
- MainActivity applies FLAG_SECURE before rendering to request OS protection against screenshots and insecure displays. Physical verification remains open. No biometric lock is claimed. AndroidX WorkManager adds boot, network-state and power-management permissions, with no INTERNET or foreground service. Recheck merged manifests in every live or signed variant.
- The published Stage 3 library and licensing record below remains applicable. The independent AI-assisted local assessment covered framing, ordering, replay, queue and receipt lifecycle. Physical and live evidence remains separate.

# Security model for the 0.3.0 offline preview

## Library decision

Selected [Signal's libsignal 0.110.0](https://github.com/signalapp/libsignal/releases/tag/v0.110.0) for offline one-to-one encryption. Its [JVM and Android bindings](https://github.com/signalapp/libsignal/tree/v0.110.0) share a Rust implementation and provide PQXDH, ratcheting sessions and numeric fingerprints. Signal describes [formal analysis of PQXDH](https://signal.org/docs/specifications/pqxdh/) and the conditions for [ratchet recovery](https://signal.org/docs/specifications/doubleratchet/). These results do not audit this specific build or its application binding. Signal does not support third-party use and the API can change. Both binaries are version and hash pinned.

[OpenMLS](https://github.com/openmls/openmls) offers MIT licensing, RFC 9420 and a published [SRLabs audit and remediation record](https://blog.phoenixrd.com/openmls-independent-security-audit/). It would require integrating an Android bridge, storage provider and epoch commit ordering. No such bridge or Rust toolchain was present. There is no measured OpenMLS APK size or alignment result here. Signal fits the current one-to-one scope without a delivery service or group ordering mechanism. Its Android JNI footprint is significant. After removing debug symbols, the two 64-bit binaries total 31,523,312 bytes. Their load segments support 16 KiB alignment. Signal's 32-bit binaries use 4 KiB alignment and are excluded from the isolated preview. See the handover for measured APK size. No transport has been selected or assessed for deployment.

[AGPLv3](https://github.com/signalapp/libsignal/blob/v0.110.0/LICENSE) section 2 permits private use without conveying copies. The offline owner build costs R0. The licence is bundled in assets alongside upstream acknowledgements. Before conveying any copy, resolve the combined work's licensing, notices, corresponding source and applicable installation information obligations with the owner. No distribution rights decision or independent legal sign-off is implied. No distribution, service, billing account or runtime network access was enabled.

## Pairing and key lifecycle

- The Stage 2 inviter initiates the Signal session after M4. The M3-approved responder can prepare its signed bundle while waiting. A fresh, separate Signal identity and registration are scoped to each pairing. The non-exportable P-256 device key signs public key material only. The local vault and signing keys are never used as message keys.
- In Add Connection → Contact Info both sides can copy their signed public material, exchange it offline and verify the other person's material. No message transfer is provided. The export contains public identifiers and keys and may persist on the clipboard. Both screens show the shared pairing fingerprint. After import they also show libsignal's version 2, 5,200-iteration safety number over both device IDs and Signal identities. The comparison action records only the exact number recomputed for the current pair. Stage 2 consent and signatures authenticate the binding independently of this additional comparison.
- For review, the signed public record consists of UTF-8 `inner-circle:signal:v1` and NUL, sender and recipient device digests and M4 transcript digest (32 bytes each), big-endian generation and registration (four bytes each) and 33-byte Signal identity. The responder adds EC one-time and signed public prekeys (33 bytes each), signed prekey signature (64), serialized Kyber public key (1,569) and signature (64). Device ID 1 denotes the single device per address. The generation is the prekey ID. The final DER ECDSA/SHA-256 signature covers the whole preceding record. The UI uses URL-safe Base64. Only authenticated public material enters libsignal. The paired signing identity, transcript, direction, generation and previously accepted remote identity must match. There is no trust on first use of an incoming message.
- Message payload version 1 carries the serialized libsignal ciphertext, expected sending device ID and a single libsignal message-type byte. The engine checks the suite, version, peer and local non-sandbox conversation. Signal authenticates and decrypts the message. The responder consumes one-time keys on first successful decryption. Retransmission and out-of-order handling use the library ratchet. No custom cipher, KDF or message authentication scheme is used.
- Room v3 adds only `signal_state`. The encrypted contact hook records the local public binding, remote pin and state indicators. A transaction reads verified trust and reconstructs a disposable library store from the encrypted row. It saves changed state before returning an output. Errors abort the transaction and return a generic rejection. Cancellation propagates. Revoking the paired device removes the local Signal row in the same transaction. Explicit destruction leaves a tombstone. Missing or corrupt established keys never trigger automatic identity regeneration. A valid database reopens existing sessions. Irrecoverable loss requires revocation and fresh pairing where available. Loss of the hardware anchor retains the existing fail-closed policy.
- The library advances sending and receiving chains and incorporates fresh secrets during two-way traffic. Explicit rekey replaces session state and prekeys on each side, retaining pinned identities. Both peers must advance to the same generation and exchange fresh signed records. Earlier pending ciphertext becomes unreadable. A compromised long-term identity requires revocation and a newly trusted identity. Recovery assumes the compromise has stopped. It cannot protect a continuously controlled device, retained plaintext, copied vault snapshots or previously extracted keys. Logical deletion makes no forensic erasure guarantee for flash, WAL, native or managed memory.
- Local simulations do not establish production security. Physical hardware, migration, native runtime, backup, memory and reboot evidence and external review of the pairing protocol, identity binding, session lifecycle and application integration remain outstanding. All transport remains disabled.

---

# Security model for the 0.2.0 offline preview

Stage 2 adds optional camera access. QR decoding uses the in-memory camera luminance plane. Manual codes use the same parser. The app has no internet permission. Names, public keys, timing and session identifiers in the signed codes are visible to whoever obtains a code. Share codes privately. Clipboard sensitivity flags offer no guarantee that copied text is erased.

The SQLCipher database and local identity use their existing keys. A separate Android Keystore P-256 key signs pairing messages. The app checks key backing locally, compares the public-key digest against a separately wrapped v2 anchor, and signs and verifies a fresh challenge. This does not provide remote hardware attestation. Pairing failures leave an independently valid local vault accessible. No established identity recovery or trust transfer is implemented.

The four steps follow [the approved plan](implementation_plan%284%29.md). Signatures have a two-byte big-endian length after the unsigned body. Transcript hashes omit signatures. The peer ID is the lower-case hex digest under the device-id domain. The replay ledger records SHA-256 nonce commitments under the nonce domain in the encrypted database. Clock observations and expiry commit separately from each operation. A rollback exceeding five minutes blocks pairing. Smaller rollbacks use the persisted maximum. Offline clocks and restored filesystem snapshots cannot provide a trusted external time source.

The inviter has no contact until acknowledgement. The invitee cannot know whether the acknowledgement arrived. Both compare the same 128-bit fingerprint before granting trust. The six-digit session check alone is insufficient. Local revocation cannot inform a remote device. Pairing and vault encryption provide no message transport or E2EE. Independent review and physical testing are outstanding.

## Historical Stage 1B model

During local takeover, the preserved APK’s signature and absence of sensitive and network permissions were independently verified. Two read-only specialists reviewed the existing vault and regression coverage. Real-device Keystore and SQLCipher fault behavior and full identity continuity remain open pending the [isolated checks](./STAGE1B_PHYSICAL_DEVICE_VERIFICATION.md#7-isolated-verification-during-local-takeover). The owner deferred phone checks for source engineering on 19 December 2026.

Vault startup reads onboarding state directly from DataStore. A read failure blocks the vault. A completed onboarding flag, a successfully unwrapped local identity, or existing database artifacts require a usable primary database before Room opens. An orphan sidecar or empty primary therefore cannot be replaced by an empty vault, even with a valid wrapped passphrase. An empty or unreadable wrapped secret is retained and fails closed. The identity creation path checks persisted onboarding before it can provision a key.

> **Critical Transparency Statement:**  
> Inner Circle **v0.1.0 (Stage 1 / Stage 1A / Stage 1B) does NOT implement End-to-End Encryption (E2EE) or remote network messaging**. Do not market, distribute, or rely upon Stage 1 as an end-to-end encrypted messenger.

---

## 1. Control Classification Matrix

### A. Implemented & Verified in Code / Automated Tests (Stage 1 + 1A + 1B)
1. **Zero Network & Hardware Permissions:** Final merged Debug and Release manifests declare zero `INTERNET`, `CAMERA`, `CONTACTS`, `LOCATION`, or storage permissions. Unintended network transmission is prevented at the Android OS level.
2. **Backup & Device-Transfer Exclusion:** `android:allowBackup="false"` plus explicit exclusions of `root`, `file`, `database`, `sharedpref`, and `external` domains in both `backup_rules.xml` (API 24–30) and `data_extraction_rules.xml` (`<cloud-backup>` and `<device-transfer>`, API 31+).
3. **Versioned AES-256-GCM Secret Wrapping with AAD Binding & Controlled v1 → v2 Migration (`MasterKeyProvider`):**
   - **Format v2 (Stage 1A+):** `['I','C'(2B)] || [ver=2(1B)] || [ivLen=12(1B)] || [iv(12B)] || [AES-256-GCM ciphertext + 128-bit tag]` with Associated Authenticated Data (AAD) = `"inner-circle:v2:<keyAlias>"`.
   - **Keystore Nonce Generation:** Production encryption invokes `Cipher.init(ENCRYPT_MODE, secretKey)` without a caller-supplied IV, relying on Android Keystore's CSPRNG 96-bit GCM nonce enforced via `setRandomizedEncryptionRequired(true)`.
   - **Cross-Alias Swap Prevention:** Unwrapping a Format v2 blob under a different Keystore alias fails closed via AES-GCM tag authentication (`VAULT_CORRUPTED_KEY`).
   - **Controlled Authenticated v1 → v2 Migration:** Existing Stage 1 Format v1 blobs are authenticated and decrypted first via AES-GCM, validated for strict 64-character lowercase ASCII hex structure, re-wrapped into Format v2 (AAD-bound) with a fresh 96-bit nonce, and atomically replaced on disk. Corrupted blobs remain untouched and fail closed; interrupted migration writes preserve the original valid v1 blob and recover on retry.
4. **Non-Destructive SQLCipher Failure Handling (`FailClosedSqlCipherOpenHelperFactory` — Stage 1B DEF-01):**
   - Replaces SQLCipher 4.10.0's `SupportOpenHelperFactory`, whose internal `SupportHelper` passes `errorHandler = null` to `SQLiteOpenHelper`, causing `SQLiteDatabase` to substitute `DefaultDatabaseErrorHandler` and silently delete existing database files on `SQLiteDatabaseCorruptException` (including wrong-key / `SQLITE_NOTADB` errors).
   - Installs `FailClosedDatabaseErrorHandler`, which strictly rethrows `SQLiteDatabaseCorruptException` without deleting `.db`, `-wal`, `-shm`, or `-journal` files, causing `SQLiteDatabase.open()` to close native handles and abort fail-closed.
   - Pins `minimumSupportedVersion = 0` so SQLCipher's obsolete-version deletion path in `SQLiteOpenHelper.getDatabaseLocked()` cannot delete existing user data.
   - Never enables `fallbackToDestructiveMigration()` and never falls back to plaintext Android SQLite.
5. **Defensive Passphrase Ownership & Best-Effort Zeroization (`FailClosedSqlCipherOpenHelperFactory` & `EncryptedDatabaseProvider` — Stage 1B DEF-03):**
   - `FailClosedSqlCipherOpenHelperFactory` copies the caller's passphrase defensively; `EncryptedDatabaseProvider.openEncryptedDatabase()` always zeros its caller-owned `ByteArray` in `finally` (on both success and failure).
   - `factory.create(configuration)` transfers an isolated copy to `FailClosedSqlCipherOpenHelper`, immediately zeros the factory buffer, and rejects duplicate `create()` calls. If initialization fails before `create()`, `finally` invokes `factory.clearPassphrase()`.
   - `FailClosedSqlCipherOpenHelper` keeps its owned passphrase populated while the database is open (required by SQLCipher's `SQLiteDatabaseConfiguration` for WAL connection-pool readers/writers), zeros it inside `close()` (including failed open cleanup), and rejects subsequent `writableDatabase`/`readableDatabase` calls after closure rather than attempting decryption with all-zero bytes.
   - Legitimate database reopening acquires the passphrase fresh from `DatabasePassphraseVault` via `EncryptedDatabaseProvider.openEncryptedDatabase()`.
   - **Memory-Zeroization Limitations (Documented Honestly):** In managed JVM/ART runtimes and native C/SQLCipher allocations, `ByteArray.fill(0)` is strictly **best-effort**. It narrows exposure windows for application-managed buffers, but cannot guarantee elimination of historical copies created by JVM garbage-collector compaction, stack frames, or SQLCipher native heap internals.
6. **Conservative Multi-Artifact Existing-Database Detection (`EncryptedDatabaseProvider` — Stage 1B DEF-07):**
   - Checks `.db`, `-wal`, `-shm`, and `-journal` artifacts (`it.exists()`). If ANY database or journal/WAL sidecar artifact exists while `ic_db_passphrase_v1.bin` is absent, startup fails closed (`VAULT_MISSING_KEY_EXISTING_DB`) without generating replacement keys or deleting orphaned files.
7. **Hardened Atomic Secret File Replacement (`FileSecretBlobStore`):**
   - Unique temporary file + owner-only permissions + `FileOutputStream.fd.sync()` + atomic replacement (`Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)` on API 26+, POSIX `renameTo` on API 24–25 without pre-deleting target). Path traversal is strictly rejected.
   - **Platform Limitation:** Java/Android standard APIs do not expose parent-directory `fsync(dirFd)` without custom JNI.
8. **Concurrency-Safe Async Vault Bootstrap & Transactional Persistence (Stage 1A + 1B DEF-02 & DEF-05):**
   - `VaultBootstrapCoordinator` serializes startup and retry off the main UI thread under a `Mutex`, resolves initial settings/onboarding/identity state off the UI thread, and validates cross-store consistency (`VAULT_MISSING_IDENTITY_AFTER_ONBOARDING`, `VAULT_CORRUPTED_KEY`, `VAULT_MISSING_KEY_EXISTING_DB`).
   - Multi-step Room mutations (`sendLocalMessage`, `deleteLocalMessage`, `clearAllLocalConversations`, `setLocalSandboxActive`) execute atomically via `RoomDatabase.withTransaction`. Conflicting sandbox toggle and clear operations are serialized with `Mutex` in hierarchical lock order (`SettingsRepository.sandboxToggleMutex` → `ConversationRepository.sandboxAndClearMutex`), preserving `CancellationException` and sanitizing unexpected DB errors to user-safe messages.
9. **Sensitive Clipboard Protection:** Copied message text attaches `ClipDescription.EXTRA_IS_SENSITIVE = true` (API 33+) and `"android.content.extra.IS_SENSITIVE" = true` (API 24–32).
10. **Data Hygiene, Input Validation & Build-Gated Sandbox:** Parameterized Room queries, bounded lengths, zero `android.util.Log`/`println` calls in `app/src/main/`, `BuildConfig.ENABLE_LOCAL_SANDBOX = false` verified in Release `BuildConfig.java`, and fail-closed Stage 2–4 stubs.

### B. Observed in Physical-Device Testing (Android 13 Test Device, 13 December 2026) & Remaining Hardware Verification Gaps
1. **SQLCipher Encrypted Room Database at Rest (`net.zetetic:sqlcipher-android:4.10.0` Community Edition):** Configured with 16 KB ELF + APK ZIP aligned native libraries (`PT_LOAD p_align = 0x4000` and `zipalign -c -P 16 4` verified across all ABIs) and Android Keystore AES-256-GCM passphrase wrapping.
   - **Physical Android 13 Test-Device Diagnostic Observations (13 December 2026):**
     - Active native SQLCipher engine reported as `4.10.0` community on hardware.
     - Checksum-verified Wireless ADB extraction of `inner_circle_vault_v1.db`, `-wal`, and `-shm` confirmed standard `sqlite3` rejected the database as not being a database and found no plaintext canary (`CANARY_STAGE1B_TEST_4291`) in DB, WAL, SHM, DataStore preferences, or available runtime logs.
     - Both wrapped secret blobs (`ic_db_passphrase_v1.bin` and `ic_local_identity_v1.bin`) displayed Format v2 header `4943020c`, with owner-only read/write permissions on DB and secret files; both force-stop reopen persistence and **general full-device OS reboot persistence PASSED** (app reopened cleanly with existing messages intact, original display name unchanged, AMOLED Dark appearance unchanged, and existing settings unchanged).
     - **Explicit Scope Caveat:** These targeted checks confirm behavior during the observed test session and **do not** constitute comprehensive cryptographic proof or proof of zero plaintext leakage under every runtime, GC, memory, or side-channel condition.
   - **Remaining Physical-Device & Security Verification Limitations:**
     - Real-device wrong-key and database-corruption fault injection (live `VaultErrorScreen` non-destructive preservation on hardware).
     - Explicit cryptographic local identity fingerprint (`localIdentityId`) before/after comparison across a full OS reboot (general full-reboot app/message/display-name/AMOLED-Dark/settings persistence **PASSED**, while explicit `localIdentityId` fingerprint comparison was not separately recorded and remains outstanding).
     - Independent hardware-backed Keystore attestation check (`KeyInfo` TEE/StrongBox verification on device).
     - Sustained memory/leak soak testing (deferred to Stage 8) and independent external security code review.
     - End-to-end encryption and remote messaging (not implemented until Stages 3–4).
   - See `STAGE1B_PHYSICAL_DEVICE_VERIFICATION.md` and `TEST_REPORT.md` Section 5 for full details.

### C. Planned for Future Stages (Not Implemented)
- **Stage 2:** Asymmetric device identity keypairs, expiring single-use anti-replay invitation codes, explicit mutual approval, QR out-of-band verification.
- **Stage 3:** Audited End-to-End Encryption (forward secrecy + post-compromise security), safety numbers / identity fingerprints, key rotation and revocation.
- **Stage 4:** Encrypted envelope transport over Firebase Spark plan with strict Firestore security rules, minimal metadata, and offline queue retries.
- **Stage 5+:** Private push notifications (generic `"New message."` payload, zero embedded admin credentials), optional biometric/PIN app lock and `FLAG_SECURE`.

---

## 2. Limitations of Local Database Encryption

Local SQLCipher + Android Keystore encryption protects message history against casual offline filesystem extraction (e.g., lost/powered-off device without hardware unlock, unprivileged backup extraction). It explicitly **does NOT**:
- Establish end-to-end encryption between peers.
- Defend against a rooted/compromised device with an active attacker while the device is unlocked and the app is open.
- Prevent OS memory inspection while decrypted pages or SQLCipher connection-pool passphrases reside in JVM/ART or native memory.
- Prevent shoulder-surfing, screenshots, or malicious accessibility services (screen-capture controls such as `FLAG_SECURE` and biometric app lock are planned for a future stage).
- Replace verified cryptographic peer authentication.

---

## 3. Side-by-Side E2EE Protocol Evaluation (For Stage 3 Decision)

Inner Circle's Stage 1 `MessageCryptoEngine` and `SessionManager` interfaces remain protocol-agnostic so Stage 3 can evaluate maintained, audited open-source implementations without locking into obsolete libraries or custom cryptography:

| Criterion | Modern Signal Protocol (`libsignal` — X3DH / PQXDH + Double Ratchet) | Messaging Layer Security (MLS — RFC 9420, e.g., OpenMLS) |
| :--- | :--- | :--- |
| **Standardization & Audit History** | Gold standard for asynchronous 1:1 messaging; extensively formally verified and audited across billions of endpoints; modern `libsignal` adds PQXDH post-quantum handshake resistance. | IETF standard (RFC 9420, published 2023); formal proofs (TreeKEM); modern Rust implementations (OpenMLS) undergoing ongoing audits. |
| **1:1 Asynchronous Messaging** | Purpose-built for offline/asynchronous pairwise delivery with one-time pre-keys and minimal server state. | Supported via 2-member MLS groups, though requires a Delivery Service (DS) to order handshake/Commit messages consistently. |
| **Version 2 only (historical comparison)** | Small family groups (3–15 people) work well with pairwise fan-out or Sender Keys, with simple serverless Spark-plan Firestore ordering. | Native O(log N) TreeKEM group scaling with strong group forward secrecy and post-compromise security, but adds Commit ordering complexity on a free serverless backend. |
| **Forward Secrecy & Post-Compromise Security (PCS)** | Per-message symmetric ratchet + DH ratchet per round-trip (strong PCS for 1:1). | Per-epoch TreeKEM PCS and per-message secret tree forward secrecy for both 1:1 and groups. |
| **Android Compatibility & Dependency Size** | Maintained Rust-core JNI (`libsignal-android`) or audited JVM/Rust bindings; must audit licence (AGPLv3 on official `libsignal`) and 16 KB page alignment. | OpenMLS (MIT) via UniFFI/JNI to Android; permissive MIT licence avoids AGPLv3 copyleft obligations; adds Rust `.so` (~1.5–3 MB per ABI). |
| **Key Risk / Licensing Watchpoint** | Official `libsignal` is **AGPLv3** — must evaluate licensing compatibility before adoption; avoid unmaintained Java forks (`libsignal-protocol-java` is deprecated/obsolete). | Requires careful serverless Delivery Service ordering rules in Firestore (transaction-serialized epoch commits) to prevent split-brain group state. |

### Preliminary Architectural Recommendation for Stage 3
- **Do NOT adopt deprecated legacy libraries** (e.g., archived `org.whispersystems:signal-protocol-android`).
- During Stage 3 kickoff, conduct a dedicated spike comparing **OpenMLS (MIT, RFC 9420)** vs. **maintained `libsignal` (AGPLv3)** against licensing compatibility, Firestore Spark-plan transaction ordering, and 16 KB JNI alignment.
- Whichever maintained, audited library is selected in Stage 3 MUST pass independent test vectors, replay/tamper tests, and physical-device key-storage verification before Stage 4 network transmission is enabled.
