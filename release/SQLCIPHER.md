# SQLCipher for Android 4.10.0 · source and native options

**29 December 2026 · preparation notes for the two application ABIs.** The application consumes the published `net.zetetic:sqlcipher-android:4.10.0` AAR with SHA-256 `cc60b1a40d023bec06a1e56740db7172d2516668570140cd9de00ca90f84cd9f`. These instructions describe a modifiable route through its public sources. They have not been executed or confirmed as the publisher's exact procedure. No changes to the dependency, application database or upstream source archives accompany these notes.

Verify the following inputs under `upstream/` against `sources.tsv` and [sources.lock](sources.lock). Use a separate clean directory for each tree. Retain licences, copyright notices and the original build scripts.

| Archive | Upstream commit | Relevant inputs |
|---|---|---|
| sqlcipher-4.10.0.tar.gz | [d41a25f](https://github.com/sqlcipher/sqlcipher/tree/d41a25f448ba08ce24c0a599cf322046bdaa135a) | SQLite 3.50.4 with SQLCipher changes, configure, main.mk, tool, src, ext and manifest |
| sqlcipher-android-4.10.0.tar.gz | [a5e2661](https://github.com/sqlcipher/sqlcipher-android/tree/a5e26619f6244bab719206f75810841ecc0450ad) | Wrapper, Gradle files, Java, JNI, Android.mk and Application.mk |
| openssl-3.0.17.tar.gz | [4d7dfa2](https://github.com/openssl/openssl/tree/4d7dfa23be028f11e0f9189a7512a872c05938fa) | NOTES-ANDROID.md, Configure, Configurations/15-android.conf, sources and headers |

## Preparing comparison inputs

Use a Linux host with a C compiler, make, Tcl, Perl, JDK 17 and the Android project's SDK 34 and NDK 25.2.9519653. Use fresh writable extracts. In the snippets, set `ANDROID_TREE` to the absolute path of the Android library checkout, `ANDROID_HOME` to the SDK and `jni` to `$ANDROID_TREE/sqlcipher/src/main/jni/sqlcipher`. Start with no inherited build flags. Do not invoke signing, publishing or device tasks.

1. In the SQLCipher core checkout, use the supplied generators. The host produces C and header files. The Android makefile subsequently selects the target options and static provider.

```sh
./configure --with-tempstore=yes --enable-fts4 --enable-fts5 --enable-rtree --enable-session \
  CFLAGS="-DSQLITE_HAS_CODEC -DSQLITE_EXTRA_INIT=sqlcipher_extra_init -DSQLITE_EXTRA_SHUTDOWN=sqlcipher_extra_shutdown" \
  LDFLAGS="-lcrypto"
make sqlite3.c
cp sqlite3.c sqlite3.h "$jni/"
```

The host example assumes a host development libcrypto for configure checks. `main.mk` builds `ctime.c`, `sqlite3.h` and `sqlite3.c` using `tool/mkctimec.tcl`, `tool/mksqlite3h.tcl` and `tool/mksqlite3c.tcl`. The last script includes the SQLCipher core, OpenSSL adapter and SQLite snapshot implementation. Keep the SQLCipher tree intact. Generating from bare SQLite would lose the codec.

2. Use two separate fresh OpenSSL trees. Run the following once per tree with `abi=arm64-v8a` and `target=android-arm64`, then `abi=x86_64` and `target=android64-x86_64`. The latter target is a compatibility alias in `Configurations/15-android.conf`. The observed platform, API level, file-offset and fortify settings inform this reconstruction. Static-only generation is a local choice. The published build may have produced other outputs.

```sh
export ANDROID_NDK_ROOT="$ANDROID_HOME/ndk/25.2.9519653"
export PATH="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
./Configure "$target" no-shared -fPIC -D_FORTIFY_SOURCE=2 -D__ANDROID_API__=21 -D_FILE_OFFSET_BITS=64
make build_libs
mkdir -p "$jni/android-libs/$abi"
cp libcrypto.a "$jni/android-libs/$abi/"
cp -R include "$jni/android-libs/$abi/"
```

3. In a scratch Android checkout keep both ABI-specific sets of generated headers. In `$jni/Android.mk`, change only the final include directory on the `LOCAL_C_INCLUDES` line to `$(LOCAL_PATH)/android-libs/$(TARGET_ARCH_ABI)/include/`. The upstream library path already selects `$(TARGET_ARCH_ABI)/libcrypto.a`. In the same file, preserve **all** default flags on lines 7–16 and add the following line immediately after their `endif` and before the module build. Leave the optional override unset. Setting the override to just the extra definition could drop the codec and initialisation options.

```make
LOCAL_CFLAGS += -DSQLITE_ENABLE_SNAPSHOT
```

4. Limit this comparison to the two application ABIs by adding `ndk { abiFilters 'arm64-v8a', 'x86_64' }` inside `android.defaultConfig` of `sqlcipher/build.gradle`. Keep the static C++ runtime and 16 KiB linker settings. From the Android checkout the library task is `./gradlew -PsqlcipherAndroidVersion=4.10.0 :sqlcipher:assembleRelease`. For a derivative, use the resulting AAR in place of the Maven dependency and preserve its AndroidX SQLite dependency and notices. Mark and date any edits made to copies. No publisher keys or service accounts are needed.

## What the evidence establishes

Both AAR libraries contain the same 56 ordered SQLite option entries. The single extra reported feature beyond the observed Android defaults, core definitions, aliases and compiler selection is `ENABLE_SNAPSHOT`. The [SQLite option](https://www.sqlite.org/compile.html#enable_snapshot) enables five APIs. Both libraries export all five. The tagged implementations are guarded by this macro in `src/main.c` and `src/wal.c`. The definition above supplies a concrete way to select them. The tag's `tool/mkctimec.tcl` does not report every compiler flag. For example, absence of the FTS4 Unicode61, STAT3 and JSON1 names from that table says nothing about whether the Android makefile passed them.

Compare the generated headers, compile options, exported snapshot APIs, platform strings, OpenSSL settings, ABI selection and alignment before using this route to assess correspondence. The recorded SQLCipher source ID ends in `alt1` as expected when the modified SQLCipher inputs differ from SQLite's Fossil manifest. This match cannot identify all source edits. The actual override mechanism, exact amalgamation bytes and complete OpenSSL configuration remain unverified. Determine whether any additional source changes, configuration or controlling scripts are necessary for the supplied object code before relying on this set.
