# Inner Circle

**Communication without social obligation.**

Inner Circle is a strictly private, invitation-only native Android messaging application designed exclusively for calm, lightweight text communication between close friends and family members — without requiring a SIM card, telephone number, email address, contacts access, or social media account.

- **Version 1** Production source targets 1.0.3 (14). Private one-to-one text only.
- **Delivery** Activated builds start a visible sync service when the app opens. Checks run every 5 seconds while resumed or for two minutes after a message. Idle checks run every 20 seconds per active peer, increasing to 45 seconds per peer after 30 minutes. A polling budget limits sustained use. Android power management can delay checks. WorkManager provides a 15-minute fallback.
- **Alerts** Lock screens show a generic message notice. Sound, vibration and banners depend on device settings.
- **Licence & source** Covered under the **GNU Affero General Public License, version 3 only** (AGPLv3) with matching source and build instructions in [source and notices](release/SOURCE.md) and [transport and limits](firebase/README.md). Production transport remains opt-in and disabled by default; separate operator configuration and activation are required.
- **Platform:** Native Android (Kotlin, Jetpack Compose, Material 3)
- **Compatibility:** Android 7.0+ (`minSdk = 24`, targeting Android 8.0+ / API 26–36, 16 KiB alignment in the arm64-v8a and x86_64 preview)
- **Operating Cost:** Strictly $0 (zero paid APIs, zero billing accounts, zero telemetry, zero AI runtimes)

---

## Offline preview capabilities

- **Private alerts and sync** Settings stores alert and sound preferences. Android permission is requested on demand. A generic alert opens the inbox. The candidate has no relay, so it leaves queued messages in its own vault and schedules no network work. Host tests attach simulated links and exercise WorkManager, encrypted receipt delivery and notification handling.

- **Minimal First-Launch Onboarding:** Single display-name field, zero personal data collection, and cryptographically random 256-bit local device identity generation wrapped with Android Keystore AES-256-GCM.
- **Calm Material 3 Interface:** System default, Dark, Light, and true-black AMOLED Dark modes; pure Android system typography; muted teal accent; custom interlocking-circle adaptive launcher icon.
- **Encrypted Local Persistence:** Room SQLite backed by maintained `net.zetetic:sqlcipher-android:4.10.0` Community Edition (BSD-3-Clause) with Android Keystore AES-256-GCM passphrase wrapping and strict fail-closed error handling.
- **Local Messaging Interface:** Minimalist conversation list with clean empty state, individual thread screen with date separators, multiline composer, sensitive clipboard copy (`EXTRA_IS_SENSITIVE`), local message deletion with confirmation, and explicit distinction between locally stored messages and remote transmissions.
- **Build-Gated Local Testing Sandbox:** Disabled by default, isolated via `isSandbox = true`, opt-in in debug Settings only, and compiled out (`ENABLE_LOCAL_SANDBOX = false`) in release builds.
- **Offline pairing** uses signed, expiring codes via QR or manual transfer. Add Connection requires verified hardware keys. Both people must compare all eight fingerprint groups through a trusted channel. Pairing remains experimental pending physical verification.
- **Offline encryption** uses libsignal 0.110.0. Contact Info supports signed public key exchange and comparison of the safety number also shown in Settings. Message encryption and decryption are exercised through independent local instances. After the safety number comparison, Open conversation lets the inviter queue encrypted text. The preview keeps it on the device. Recipient delivery, encrypted receipts, reconnects and private notification formatting are exercised with simulated links in host tests. No live transport or push.

---

## Building and Running

### Prerequisites
- JDK 21 for the Android 16 Robolectric suite. Gradle 9.3.1 and AGP 9.1.1 can build with JDK 17. Application bytecode still targets Java 11.
- Android SDK Platform 36.1 and Build Tools 36.0.0, with `ANDROID_HOME` pointing to the SDK.

### Project-local builds

With a prepared local toolchain under `.local-toolchain/`, run `./host-build --offline :app:testDebugUnitTest :app:lintDebug :app:assemblePairingPreview`. The preview uses a separate package suffix, a debug certificate, and release minification settings. Never uninstall or clear an existing installation to install a preview.

### Standard Gradle commands
```bash
# Build debug APK (uses standard Android debug signing unless DEBUG_KEYSTORE_* env vars are set)
bash gradlew :app:assembleDebug

# Run all local JVM and Robolectric unit & Compose UI tests
bash gradlew :app:testDebugUnitTest

# Verify release compilation, R8 minification, resource shrinking, and vital lint
# Keep any release signing credentials outside the repository and pass via env vars only when signing.
bash gradlew :app:minifyReleaseWithR8 :app:lintVitalRelease
```

Set `IC_APP_ID` (defaults to `com.innercircle.app`) to override the application ID, and set `IC_EXPECTED_PROJECT_ID` together with an external `IC_CLIENT_FILE` for candidate or activated production builds.

---

## Documentation Suite

| Document | Purpose |
| :--- | :--- |
| [`ARCHITECTURE.md`](./ARCHITECTURE.md) | Layer separation, MVVM data flow, encrypted Room schema, and extension points |
| [`SECURITY_MODEL.md`](./SECURITY_MODEL.md) | Implemented vs. unverified vs. planned controls, fail-closed vault design, Signal Protocol vs. MLS evaluation |
| [`DEVELOPMENT_ROADMAP.md`](./DEVELOPMENT_ROADMAP.md) | Nine-stage roadmap with strict stage gates |
| [`ZERO_COST_POLICY.md`](./ZERO_COST_POLICY.md) | Non-negotiable zero-cost, zero-telemetry, zero-AI compliance audit |
| [`release/SOURCE.md`](./release/SOURCE.md) | Combined-work AGPLv3 licence, source index, provenance, and build instructions |
| [`release/SQLCIPHER.md`](./release/SQLCIPHER.md) | SQLCipher 4.10.0 native source build inputs and configuration |
| [`firebase/README.md`](./firebase/README.md) | Local emulator setup, Firestore rules, and Spark quota limits |
