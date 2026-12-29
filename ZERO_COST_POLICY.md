# Zero-Cost Policy Compliance — Inner Circle (Stage 1B, v0.1.0)

**24 December 2026 · Production preparation.** The [current handover](PROJECT_HANDOVER.md) and [owner sequence](release/OWNER.md) supersede earlier activation and sequencing notes below. R0 remains binding. The independent assignment and physical procedure are prepared and deferred. Only the local emulator and the separate opt-in production variant include INTERNET. The owner completed [permanent signing](release/SIGNED.md) for fresh installs and future updates. Disabled production cannot connect. The original installation remains protected and migration is unresolved. The [26 December Spark configuration](release/SPARK.md) denies all Firestore client access. No billing, activation or distribution. Groups remain deferred.

## 26 December 2026 · Locked Spark provisioning

The approved Spark scope permits a single free Standard Native database in the operator-selected region, a dedicated Android registration, Firestore rules denying all client access, the payload index exemption and anonymous Firebase Authentication. Review usage weekly while locked and daily during rollout. Warn at 50% and pause at 80%. No billing linkage, Blaze, paid fallback or production activation. The earlier sequencing restrictions below are historical.

## Historical records

**Status:** **R0.** Local takeover uses existing ADB and JDK plus official project-local build tools. No billing, infrastructure or runtime networking was added.

---

## 1. Non-Negotiable Constraints

1. **Zero Recurring Operating Costs:** Inner Circle must never require paid servers, subscriptions, paid APIs, SMS gateways, or commercial library licences.
2. **No Billing Accounts:** Never attach a credit card or upgrade Firebase from the free Spark plan to the Blaze plan.
3. **No Monetization Surrogates:** Never introduce advertising SDKs, analytics, crash-reporting trackers, or user telemetry.
4. **No Generative AI:** Zero LLM SDKs, zero cloud AI API calls, and zero on-device generative AI runtimes.

---

## 2. Stage 1 / 1A / 1B Compliance Audit

| Check | Stage 1B Verification Result |
| :--- | :--- |
| **Paid APIs or Subscriptions** | None. Zero external API calls exist. |
| **Cloud Infrastructure Provisioned** | None. Firebase is not provisioned; `firebase-bom`, `firebase-ai`, `firebase-firestore`, `firebase-auth`, and `firebase-appcheck` remain commented out in `app/build.gradle.kts`. |
| **Database Encryption Library Licence** | `net.zetetic:sqlcipher-android:4.10.0` **Community Edition** (open-source BSD 3-Clause licence — R0 cost). Commercial SQLCipher Enterprise editions are not used. |
| **Dependencies Added in Stage 1B** | **Zero** new third-party dependencies added. 100% open-source AndroidX / Kotlin / JUnit / Robolectric libraries under Apache 2.0 / MIT / EPL licences. |
| **AI / Telemetry / Analytics / Ads** | Zero AI, analytics, crash-reporting, or advertising libraries included. |
| **Network & Hardware Permissions** | Zero `INTERNET`, `CAMERA`, `CONTACTS`, `LOCATION`, or storage permissions in both Debug and Release merged manifests. |
| **Physical-Device Verification Path** | Physical Android test-device sideloading & local Wi-Fi Wireless ADB diagnostics (zero paid tools, zero rooting, zero cloud infrastructure). |
| **Production Signing / Publication** | None. Debug keystore preserved untouched; no production keys generated; app not published. |

---

## 3. Stage 4 evaluation and remaining guardrails

Offline implementation and simulation were authorised on 23 December 2026. R0 remains binding. The [transport evaluation](PROJECT_HANDOVER.md) records the published restrictions and separate owner decisions. No provider dependency, service, billing or permission was added.

- **Stage 4 (Messaging Relay):** Transport selection and provisioning require separate approval. Firebase Spark remains an unapproved candidate. Any later transport must meet the R0 and privacy requirements without a billing account.
- **Stage 5 (Push Notifications):** Automated push delivery must be verified to operate strictly at zero cost without billing accounts or embedded service-account keys in the Android app. If zero-cost push cannot be verified safely, background pull/local sync will be documented instead of introducing paid infrastructure or insecure workarounds.

## 24 December 2026 · Owner amendment for Version 1

The owner selected Firebase Spark, Cloud Firestore Standard and anonymous Firebase Authentication for private one-to-one transport. Provider implementation and host verification may precede formal physical and independent acceptance. This supersedes the earlier selection and sequencing language only. All formal gates stand. No live project, INTERNET permission, billing account, Blaze, paid fallback, deployment, distribution, independent review or group work is authorised by this change. Keep preview data isolated. Use finite event-driven pulls and private local notifications. See [the implementation record](firebase/README.md) for quotas and setup gates.
