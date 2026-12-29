# Version 1 architecture · production preparation

The opt-in production and local variants share AndroidFirebase, FirebaseSession, DeviceBinding, FirebaseSync and FirestoreRelay. Each variant supplies its own manifest, package-checked application and resolver. The default builds remain offline. Production preparation has disabled credentials. The [owner workflow](release/OWNER.md) describes separate activation, signing and deployment.

Only private one-to-one text is in Version 1. The existing AppContainer exposes PeerMessaging through verified PairingCoordinator instances. The APK can open verified conversations and queue encrypted text without a relay. A responder needs the initiator’s first authenticated message to activate its session. The [security model](SECURITY_MODEL.md) describes the transaction boundary.

Room v4 adds the delivery table to the SQLCipher database through an additive migration. Outgoing rows retain the exact encrypted envelope until service acceptance, permanent failure or retirement. Incoming rows store the digest needed to recognize redelivery. Conversation deletion cascades to the delivery queue. Room v5 retains exact receipt proofs across clear and removes them on delivery retirement. Chat status distinguishes pending, retry required, failed, accepted by service and authenticated recipient storage. Existing local-only messages retain their original state.

### Deferred delivery

InnerCircleApplication obtains its optional transportFactory from the build-specific application. The UI and worker share one vault-backed account. FirebaseSync reconciles signed account grants and passes each current mailbox to BackgroundSync through FirestoreRelay. The [adapter](firebase/README.md) uses finite inbox queries and version-conditional consumption. There is no runtime switch. SimulatedRelay remains test-only.

With a link, a committed UI send, foreground start or reconnect wakes unique connected one-time work. The started lifecycle observes verified routes and cancels subscriptions on stop or trust changes. Room lists verified pairings even before the responder has a local thread. The worker reopens through the same vault coordinator, checks onboarding, hardware, trust and current session, and processes a maximum of 16 incoming and 16 outgoing envelopes per pair per pass. It reuses the Stage 4 transaction, retry and receipt paths. A full progressing page or more due work requests a successor. A separately replaceable timer wakes the queue at the earliest future deadline, allowing immediate events in the meantime. Job interruption uses bounded exponential retry. Locked state leaves the queue in place for recovery on a later authorised event.

WorkManager stores generic job names and timing only. No periodic work, foreground service, explicit wake lock, exact alarm or exemption request. Startup is on demand. The OS controls execution timing. Without a trusted sender, incoming work waits for an eligible event such as reopening the app. The preview never reaches a live transport. See the [handover](PROJECT_HANDOVER.md) for tests and gates.

# Architecture update for 0.3.0

A ready AppContainer exposes a contact-scoped SignalEngine through PairingCoordinator. It implements the key, session, encryption, rotation and peer verification contracts. Session establishment takes the signed public bundle explicitly. The coordinator serializes trust checks and writes against the encrypted Room v3 schema. Contact Info handles public material and safety number comparison. Settings reads verified public information without bootstrapping a key. See the [security model](SECURITY_MODEL.md) for the binding and recovery rules.

MessageCryptoEngine operates on the local conversation ID and requires the paired peer to match. It does not create a delivery queue or write plaintext into conversation history. The offline sandbox retains its existing local-only behavior. No transport or notification capability was enabled.

# Architecture update for 0.2.0

The existing application container supplies a pairing coordinator only for a ready database. The connections view model uses it for manual and QR input. The coordinator serializes operations, verifies the anchored device identity and commits validated transitions in Room. Pending sessions never appear as contacts. Losing a pending screen discards unapproved input. The signed outbound token persists for each committed step.

The v1 SQL fixture is in `app/src/test/resources/stage1b.sql`. The exported v2 schema is in `app/schemas/`. The additive migration creates contacts, pending sessions, spent nonces, clock state and indexes. It leaves existing message and conversation rows in place. Peer history stays read-only during the offline stage. Settings reflects committed sandbox presence even when the DataStore switch write was interrupted.

## Historical foundation (0.1.0)

## 1. Architectural Principles

- **Native MVVM + Repository Pattern:** Unidirectional state flow (`StateFlow` + `collectAsStateWithLifecycle`) with strict separation between Compose UI, ViewModels, Domain models, Data/Persistence, Security, Networking, and Notifications.
- **Lightweight Constructor Injection (`AppContainer`):** Avoids reflection/code-generation overhead of heavy DI frameworks while enabling clean test substitution (`AppContainer.createForTesting`).
- **Fail-Closed Security Boundaries:** Every unimplemented security or networking module returns an explicit `FailedClosed` or `DisabledInStage1` result. Database encryption initialization fails closed into `VaultErrorScreen` without fallback or data wipe.
- **Off-Main-Thread Persistence:** All Room and DataStore I/O executes on `Dispatchers.IO`.

---

## 2. Layer Overview

```
┌─────────────────────────────────────────────────────────────────────────┐
│                    UI & NAVIGATION (Jetpack Compose)                    │
│  MainActivity ─► InnerCircleAppRoot ─► VaultErrorScreen (if failed)     │
│                                     └─► InnerCircleNavHost              │
│     • OnboardingScreen        • ConversationListScreen                  │
│     • ConversationScreen      • ConnectionsScreen (Stage 2 Preview)     │
│     • SettingsScreen          • OpenSourceLicencesScreen                │
└──────────────────────┬──────────────────────────────────────────────────┘
                       │ StateFlow / User Actions
┌──────────────────────▼──────────────────────────────────────────────────┐
│                         VIEWMODEL & DOMAIN                              │
│  OnboardingVM │ ConversationListVM │ ConversationVM │ ConnectionsVM     │
│  SettingsVM   │ Models: UserProfile, Conversation, Message, AppSettings │
└──────────────┬────────────────────────┬────────────────────┬────────────┘
               │                        │                    │
┌──────────────▼──────────┐ ┌───────────▼────────────┐ ┌─────▼────────────┐
│    DATA & PERSISTENCE   │ │    SECURITY LAYER      │ │ FUTURE STAGE 4/5 │
│  UserProfileRepository  │ │  AndroidKeyStore       │ │  EncryptedTrans- │
│  ConversationRepository │ │   MasterKeyProvider    │ │   port (Disabled)│
│  SettingsRepository     │ │  FileSecretBlobStore   │ │  OfflineOutbox   │
│  InnerCircleDatabase    │ │  DatabasePassphrase-   │ │  RetryPolicy     │
│   (Room + SQLCipher CE) │ │   Vault (Fail-Closed)  │ │  SyncCoordinator │
│  PreferencesDataStore   │ │  LocalIdentityManager  │ │  Notification-   │
│   (Non-sensitive only)  │ │  Stage1FailClosedSuite │ │   Bridge         │
└─────────────────────────┘ └────────────────────────┘ └──────────────────┘
```

---

## 3. Encrypted Local Persistence Design

### Separation of Sensitive vs. Non-Sensitive Storage
- **Non-Sensitive (`PreferencesDataStore`):** Display name, onboarding completion boolean, theme mode (`SYSTEM`, `DARK`, `LIGHT`, `AMOLED_DARK`), Stage 5 notification preference toggles, and debug-only sandbox toggle. Never stores keys, passphrases, or message content.
- **Wrapped Cryptographic Blobs (`FileSecretBlobStore` in `Context.noBackupFilesDir`):**
  - `ic_db_passphrase_v1.bin`: 256-bit SQLCipher passphrase encrypted with Android Keystore AES-256-GCM (`inner_circle_db_master_key_v1`).
  - `ic_local_identity_v1.bin`: 256-bit local device identifier encrypted with Android Keystore AES-256-GCM (`inner_circle_identity_master_key_v1`).
- **Encrypted Structured Database (`InnerCircleDatabase` via `EncryptedDatabaseProvider`):**
  - Uses `net.zetetic:sqlcipher-android:4.10.0` (`SupportOpenHelperFactory`).
  - Eagerly runs `PRAGMA cipher_version;` upon opening to prove SQLCipher is active and decryption succeeded.
  - Refuses `fallbackToDestructiveMigration()` and refuses creating a fresh key when `inner_circle_vault_v1.db` already exists on disk.
  - Requires a nonempty primary file when onboarding, a verified local identity, or database artifacts establish prior initialization. Startup stops before Room opens if that primary is missing, empty, or nonregular.

### Room Schema (Version 1)
- **`conversations` table:** `id` (PK), `contactDisplayName`, `contactInitials`, `peerIdentityId` (nullable), `isSandbox` (indexed), `lastMessagePreview`, `lastMessageTimestampEpochMillis` (indexed), `unreadCount`, `createdAtEpochMillis`.
- **`messages` table:** `id` (PK), `conversationId` (FK -> `conversations.id` `ON DELETE CASCADE`, composite index `(conversationId, timestampEpochMillis)`), `body`, `isOutgoing`, `timestampEpochMillis`, `deliveryState` (`LOCAL_ONLY`, `PENDING`, `SENT_TO_SERVICE`, `FAILED`, `RETRY_REQUIRED`), `isTransmittedRemotely`.

---

## 4. Build-Gated Local Testing Sandbox

- Controlled by `BuildConfig.ENABLE_LOCAL_SANDBOX` (`true` in `debug`, `false` in `release`).
- Default preference is `false` so first launch always shows the clean empty state.
- Tagged with `isSandbox = true` in Room so toggling OFF deletes only sandbox threads (`DELETE FROM conversations WHERE isSandbox = 1`) without touching future production threads.
- Completely hidden from Settings UI and blocked inside `PreferencesDataStore` & `ConversationRepository` in release builds.

---

## 5. Future Extension Points

- **Stage 2:** Implement separate hardware-backed device authentication and four-message offline pairing after the Stage 1B physical gate. The Stage 1B vault remains usable independently of Stage 2 authentication. The intended upgrade retains schema v1 data through an encrypted Room migration and adds only opt-in camera access.
- **Stage 3:** Replace `CryptographicKeyManager`, `MessageCryptoEngine`, `SessionManager`, and `KeyRotationManager` with the selected audited E2EE implementation (Double Ratchet / MLS).
- **Stage 4:** A transport and infrastructure require a later decision and separate authorization. Firebase Spark remains a candidate. See the 0.4.0 offline implementation above.
- **Stage 5:** Implement `NotificationBridge` with private generic `"New message."` payloads and zero embedded admin/service-account secrets.
