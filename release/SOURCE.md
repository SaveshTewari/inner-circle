# Inner Circle 1.0.3 (14) · source and notices

**Modified 30 December 2026.** Version 1.0.3 adds adaptive foreground polling and redacted lock-screen alerts for live production. WorkManager retains a 15-minute fallback schedule. It retains combined-work notices, a full local licence viewer and versioned source information. It also corrects the CameraX source selection and documents the [SQLCipher comparison inputs](SQLCIPHER.md). No successor binary or source package has been issued. Prior builds, disabled fixtures, signatures and owner procedures are historical references only.

## Application licence for family distribution

**Inner Circle V1 · Copyright © 2026 Inner Circle contributors.** The owner confirmed rights in the application, contributions, artwork and branding on 26 December 2026 and approved the combined work under the **GNU Affero General Public License, version 3 only**. Recipients may use, modify and redistribute the covered work under that licence. The software comes without warranty to the extent permitted by law, including no implied warranty of merchantability or fitness for a particular purpose. Retain all third-party terms and attributions. Include the [full licence](../app/src/main/assets/libsignal-AGPL-3.0.txt) with each release. See the [dated changes](#change-and-rights-record-for-review).

Supply the matching Source-candidate.zip, Source-supplement.zip and Source-addendum.zip alongside the exact APK, notices, full terms and build instructions at no extra charge. The first two ZIPs alone omit required material. The base archive includes upstream sources, including the MPL-covered hpke-rs and hpke-rs-crypto files under `crates/`. The supplement indexes attribution and additional sources. See [family delivery](RIGHTS.md). Service access is invitation-only. The owner has not authorised issue, publication or activation.

## Source availability

The bound public source index in `app/build.gradle.kts` is https://github.com/SaveshTewari/inner-circle. It provides a stable HTTPS page covering this version and every version in use, free independent source downloads for every recipient and interacting peer, and an explicit offer before peer use. Give the same directions beside the APK, including the separate GPLv2 library sources. Keep the source accessible independently of service membership. No owner or project credentials belong in a source page address.

For a future authorised, locked inspection use the candidate manifest without INTERNET. The source packaging tools generate the first two archives. Refresh the separate addendum for the actual revision and runtime graph, including AndroidX interfaces and resources, Emoji2, its Noto and FlatBuffers inputs, and the additional licence and attribution records. Keep the GPLv3 text, both supplemental MIT texts, desugaring headers and the notice crosswalk with the set. Replace all earlier version references and hashes before issue.

## Contents and provenance

The copy at `InnerCircle/release/SOURCE.md` inside the extracted application tree has local links to the other project files. Its companion `InnerCircle/release/SQLCIPHER.md` describes the native inputs.

Extract Source-candidate.zip and then InnerCircle-source.tar.gz. REVISION identifies the Git commit. The source export contains the application, schemas, tests, Gradle wrapper, build settings, installation and deployment scripts, Firebase rules and indexes. It excludes personal handovers, signing files, live project configuration, caches and device evidence. The release changes since the imported app include vault migrations, pairing, Signal, encrypted queues, notifications, Firebase transport and production packaging. Changes are dated in the project history. The upstream archives are preserved separately.

- Compare runtime-inputs.sha256 to the production dependency graph. It covers resolved runtime and desugaring inputs, including locally prepared Signal artifacts. The repacked ZIP timestamps may vary. Verify the original hashes and native contents separately. The source URLs and SHA-256 values are in sources.tsv and crates.lock. The archives include whole upstream projects and a conservative dependency closure. Inclusion does not imply every file ships.
- Signal Messenger LLC libsignal 0.110.0 uses AGPLv3. Upstream source is preserved with Cargo.lock and the Java, JNI and Rust build scripts. The binaries use the published Maven artifacts. The preparation script removes test JNI and non-Android runtimes, separates the Linux test library and strips native debug symbols. It makes no protocol-source edits. Keep the upstream acknowledgments and licence text in the APK and AAB.
- Include SQLCipher Android and SQLCipher 4.10.0, OpenSSL 3.0.17, Google desugar 2.1.5, the Maven source jars, Signal's locked Git and Rust sources, and all applicable notices. BoringSSL goes under boring-sys/deps/boringssl in the supplied boring tree. The Maven jars omit native sources. The archive adds the [CameraX](https://developer.android.com/jetpack/androidx/releases/camera), [graphics-path](https://developer.android.com/jetpack/androidx/releases/graphics) and [DataStore](https://developer.android.com/jetpack/androidx/releases/datastore) modules from their release commits, the CameraX libyuv build wrapper and libyuv revision `9b6c3f6d4a6ad950e0d35d71b5ece92f40cd66f8` for CameraX 1.5.0. Verify the exact pinned source archive and retain LICENSE, PATENTS and AUTHORS. Check the [SQLCipher notes](SQLCIPHER.md) and any unresolved native build inputs. The included R8 8.11.18 library_desugar tree declares JDK 11 configuration 2.1.5. Its BSD notice comes from config.jar. Verify exact correspondence in the clean build.
- NOTICES.txt collects embedded legal files including the R8 notice, SQLCipher terms, GPL with Classpath exception, Apache licence, AGPL and Signal acknowledgments. Preserve upstream notices in the source trees too. Confirm omissions, attribution, compatibility and any additional installation information against the [family delivery terms](RIGHTS.md) before conveyance.

## Historical private source supplement for code 10

Keep [Source-candidate.zip, NOTICES.txt and Source-supplement.zip](../build-outputs/owner-recovery/) together. The [source hashes](owner-source.sha256) and [signed release record](SIGNED.md) link this set to the disabled code 10 build. The candidate is unchanged. Its embedded owner instructions predate signing. Use the [current owner procedure](OWNER.md) only.

The supplemental ZIP adds six [pinned inputs](supplement.lock). DataStore 1.1.7's external protobuf source JAR contains only a manifest despite 523 runtime input classes. The [AndroidX build file](https://android.googlesource.com/platform/frameworks/support/+/420da5f291449f11801e378c6789a328a06ec6cb/datastore/datastore-preferences-external-protobuf/build.gradle) relocates `com.google.protobuf` to `androidx.datastore.preferences.protobuf`. Its [version catalog](https://android.googlesource.com/platform/frameworks/support/+/420da5f291449f11801e378c6789a328a06ec6cb/gradle/libs.versions.toml) selects protobuf-javalite 4.28.2. The supplement preserves the [protobuf v28.2 tree](https://github.com/protocolbuffers/protobuf/tree/v28.2), Java Lite source JAR, both AndroidX module trees including preferences.proto, buildSrc repackaging code and version catalog. Retain the protobuf BSD notice and libyuv licence and patent files.

- `runtime.tsv` links 111 archived runtime hashes to declared terms, POMs or upstream licences and source files. POM declarations include inherited terms. CameraX core reports both Apache and BSD terms.
- `cargo.tsv` indexes 567 registry archives by package, version and declared terms. Git dependencies remain in the candidate's upstream directory. This is a conservative dependency inventory. Some inputs are only used at build time or removed during shrinking.
- `notices.tsv` maps 1,028 upstream file paths to 354 distinct files under `texts/`. These include nested third-party notices, authors and patent files. Retain the original NOTICES.txt for embedded binary notices and Signal acknowledgments. Review the indexed files in context before selecting the recipient notices.
- `REVISION` matches the base source. `SHA256SUMS` covers the supplement's content. To regenerate offline with the prepared Gradle POM cache and Signal POMs, run `tools/source-supplement build-outputs/owner-recovery/Source-candidate.zip NEW_OUTPUT.zip`. To restore the extra input cache, copy the six files from `extra/` to `build-outputs/owner-prep/supplement-inputs/`. For a fresh download use supplement.lock, decode the Gitiles TEXT response from base64 before comparison, and require each recorded digest. Recreate this supplement against the actual final candidate before any release. The low-level tools/package-source command alone does not include it. The release wrapper invokes both packaging tools.

## Disabled build correspondence

On 26 December 2026 the local comparison used the [signed build record](SIGNED.md) and original [source hashes](owner-source.sha256). The candidate and supplement both name `6493d8d7614d116109155ac577f25e5c8750f347`. All 165 exported file contents match the Git blobs for the export paths. The external and embedded notices agree. The archive checks covered 120 upstream inputs, 567 Rust crates, six supplemental inputs and all 478 entries in the supplement checksum manifest.

All 111 runtime component hashes matched the resolved production input files and the supplement inventory. The [native inventory](owner-native.tsv) matches each of the 12 libraries byte for byte across the prepared AAR input, signed code 10 APK and AAB. This includes the previously stripped Signal libraries. For the R8 conversion input, the 29 configuration class files map by outer class name to 17 Java files in the included R8 source tree.

A fresh extraction of the archived source was built offline with the prepared JDK, SDK, Gradle and dependency cache. The archived preparation script verified and repacked the pinned inputs in isolation with umask 077. The build used no prior app outputs and no Gradle task cache.

```sh
tools/prepare-signal
./host-build --offline --no-build-cache --no-daemon -PproductionMode=prepare \
  :app:productionInputs :app:assembleProduction :app:bundleProduction
```

| Unsigned code 10 | Original SHA-256 | Rebuilt SHA-256 |
|---|---|---|
| APK | `66316567fe30b69e65c69650538866a0a36f48419bc33e019c406d9d5b3141bf` | Identical |
| AAB | `1f35efaf7c11b751765a17eeca7bd86f251ffc2d029a7ae27bd7f404c99d0de5` | `8d79d39ecfce8c740dc15e9514e78ad6685499511f773e78eb1cf58f752acbe5` |

All 405 APK entries and 411 of 412 bundle entries matched. Only `BUNDLE-METADATA/com.android.tools.build.libraries/dependencies.pb` differed. Its 64 changed bytes exactly match the two changed SHA-256 values for the repacked Signal JAR and AAR. All 927 JAR and nine AAR entries matched in content. The enclosing archives differed only in ZIP timestamps and four AAR JNI file modes (0664 originally, 0600 in the private rebuild). See the private [comparison](../build-outputs/spark-prep/comparison.txt) and [metadata check](../build-outputs/spark-prep/metadata.txt). No archive was patched or re-signed.

This is a same-host reconstruction from the exported application source with pinned binary dependencies. The AAB is not byte-identical. Upstream native build provenance, independent reproduction and licensing clearance remain open. Keep the original candidate and supplement unchanged. The subsequent provisioning helper and locked rules are in the [Spark checkpoint](SPARK.md#local-evidence-and-recovery), outside the original signed build. Include the approved deployment files and refreshed source supplement with any future activated release.

## Change and rights record for review

| Date in 2026 | Source and changes | Original review question (see owner decision above) |
|---|---|---|
| 13 December | Imported Stage 1B code, name, launcher artwork and resources at `77cfb05`. Vault safeguards followed. | Identify rights holders and confirm permission for the imported work, branding and assets. |
| 19 December | Pairing, local deletion and vault migration through `1e7390c`. | Confirm contributor rights and the combined work's licence. |
| 23 December | Signal integration, message queue, QR recovery, notifications and notices through `ac3ae1c`. | Review AGPLv3 compatibility, notices and native sources under the [family delivery terms](RIGHTS.md). |
| 24 December | Firebase adapter and rules, receipt correction, production packaging and disabled comparison build through `6493d8d`. Signed at `78b3e20`. | Confirm applicable installation information and source access for the exact delivered build. |
| 26 December | Locked configuration at `a0c6cac`, dedicated no-INTERNET manifest and endpoint guard, private packaging, monitoring and rollback preparation. | Approve the final release selection and access method. |
| 29 December | Successor based on corrected revision `1d4afb5`. Added notice entry points, offline AGPL text access, source status, production checks and corrected source mapping. | Verify the UI, actual source access and native correspondence for this version. |

The owner confirmed rights and selected AGPLv3 after the LOCKED build. Preserve earlier archives unchanged. Include this notice, applicable interactive notices, upstream terms and matching source with the actual release. No source endpoint has been published. Check release-specific source access and any applicable network offer under [AGPLv3 §§4–6 and 13](https://spdx.org/licenses/AGPL-3.0-only.html).

## Build and install

Use a clean Linux checkout, JDK 21, Android SDK platform 36.1, Build Tools 36.0.0, Gradle 9.3.1, Python 3.11+, curl, binutils and LLVM strip 20. Set JAVA_HOME, ANDROID_HOME and LLVM_STRIP. The wrapper can resolve public build dependencies. On the prepared host, host-build selects the project-local equivalents and uses cached dependencies.

```sh
tools/prepare-signal --fetch
./gradlew --no-configuration-cache --max-workers=1 -PproductionMode=prepare \
  :app:productionInputs :app:testProductionUnitTest --tests com.example.firebase.ProductionEndpointsTest \
  --tests com.example.LegalNoticesTest :app:assembleProduction :app:bundleProduction
```

Preparation yields disabled unsigned artifacts. Code 11 is a retired comparison fixture. For independent operation, use an independently controlled project, replace the project allowlist and associated test expectations, supply the matching client configuration outside the source tree and review the source offer for your modified version. Use your own signing credentials for a fresh installation on a clean compatible device. Android updates require a compatible signer, the same package and a higher version code. No right to use an existing service or access its credentials is included.

## Before any distribution

Confirm complete preferred source and build scripts including linked native components, modifications, any missing R8 conversion sources and notices, required permissions, and a clean reproduction. Reconcile any gaps before relying on this archive. Where applicable supply installation information and ensure network users can obtain the corresponding source. Provide recipients with the exact approved source alongside the binary at no extra charge, with licence, copyright, change and warranty notices. Record the matching binary and source hashes and access method. Keep private tests, mappings, credentials, project account records and personal files outside the distribution. No application release or source service has been published.
