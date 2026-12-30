import java.net.URI

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

// Both network builds are opt-in and mutually exclusive. No runtime selector.
val localTransport = providers.gradleProperty("firebaseLocal").orNull == "true"
check(!providers.gradleProperty("firebaseProduction").isPresent) { "Use tools/release" }
val productionMode = providers.gradleProperty("productionMode").orNull
check(productionMode == null || (!localTransport && productionMode in listOf("prepare", "candidate", "activate")))
// Code 11 is a historical disabled fixture. Never recreate it from successor sources.
check(!providers.gradleProperty("productionUpdateProof").isPresent)
val productionCode = 14
val productionName = "1.0.3"
// Public source index. Bind the exact version page only by reviewed source change.
// Never accept a build flag, a user-supplied URL or an access token.
val sourceIndex = "https://github.com/SaveshTewari/inner-circle"
if (sourceIndex.isNotEmpty()) {
  val page = URI(sourceIndex)
  check(page.scheme == "https" && page.host != null && page.rawAuthority == page.host &&
      page.rawQuery == null && page.rawFragment == null && page.normalize() == page &&
      page.rawPath.matches(Regex("/[A-Za-z0-9._~/-]+"))) { "Expected a fixed HTTPS source page" }
}
check(productionMode != "activate" || sourceIndex.isNotEmpty()) {
  "Offline custody. Peer delivery requires an approved free source index."
}
val candidate = productionMode == "candidate"
val client = if (candidate || productionMode == "activate") {
  val input = file(requireNotNull(System.getenv("IC_CLIENT_FILE"))).canonicalFile
  check(!input.toPath().startsWith(rootDir.canonicalFile.toPath()) && input.isFile && input.length() <= 256)
  val lines = input.readLines()
  check(lines.size == 2 && lines[0].matches(Regex("project=[a-z][a-z0-9-]{4,28}[a-z0-9]")) &&
      !lines[0].startsWith("project=demo-") && lines[1].matches(Regex("apiKey=AIza[A-Za-z0-9_-]{35}")))
  val projectId = lines[0].substringAfter('=')
  val expectedProjectId = providers.gradleProperty("IC_EXPECTED_PROJECT_ID").orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: System.getenv("IC_EXPECTED_PROJECT_ID")?.trim()?.takeIf { it.isNotEmpty() }
  check(!expectedProjectId.isNullOrBlank() && projectId == expectedProjectId) {
    "Unapproved production project: set IC_EXPECTED_PROJECT_ID to match IC_CLIENT_FILE"
  }
  if (candidate) {
    check(System.getenv("IC_ACTIVATE_PROJECT") == null) { "Candidate must remain locked" }
  } else {
    check(System.getenv("IC_ACTIVATE_PROJECT") == projectId) { "Separate project activation required" }
  }
  projectId to lines[1].substringAfter('=')
} else "DISABLED" to "DISABLED"

val verifyStage1bVault = providers.gradleProperty("verifyStage1bVault")
  .map { it == "true" }
  .orElse(false)

val configuredAppId = providers.gradleProperty("IC_APP_ID").orNull?.trim()?.takeIf { it.isNotEmpty() }
  ?: System.getenv("IC_APP_ID")?.trim()?.takeIf { it.isNotEmpty() }
  ?: "com.innercircle.app"
check(configuredAppId.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+"))) {
  "Invalid IC_APP_ID"
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = configuredAppId
    minSdk = 24
    targetSdk = 36
    versionCode = 9
    versionName = "1.0.0-rc01"
    buildConfigField("boolean", "FIREBASE_ACTIVATED", "false")
    buildConfigField("String", "SOURCE_INDEX", "\"\"")

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    val releaseKeystorePath = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
    val releaseKeyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
    val releaseStorePassword = System.getenv("STORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val releaseKeyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    val releaseVars = listOf(releaseKeystorePath, releaseKeyAlias, releaseStorePassword, releaseKeyPassword)
    if (releaseVars.any { it != null }) {
      check(releaseVars.all { it != null }) {
        "Incomplete release signing configuration: set KEYSTORE_PATH, KEY_ALIAS, STORE_PASSWORD, and KEY_PASSWORD"
      }
      create("release") {
        storeFile = file(releaseKeystorePath!!)
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }

    val debugKeystorePath = System.getenv("DEBUG_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
    val debugKeyAlias = System.getenv("DEBUG_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    val debugStorePassword = System.getenv("DEBUG_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val debugKeyPassword = System.getenv("DEBUG_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    val debugVars = listOf(debugKeystorePath, debugKeyAlias, debugStorePassword, debugKeyPassword)
    if (debugVars.any { it != null }) {
      check(debugVars.all { it != null }) {
        "Incomplete debug signing configuration: set DEBUG_KEYSTORE_PATH, DEBUG_KEY_ALIAS, DEBUG_STORE_PASSWORD, and DEBUG_KEY_PASSWORD"
      }
      create("debugConfig") {
        storeFile = file(debugKeystorePath!!)
        storePassword = debugStorePassword
        keyAlias = debugKeyAlias
        keyPassword = debugKeyPassword
      }
    }
  }

  buildTypes {
    release {
      // Only the 64-bit Signal binaries pass the required 16 KiB ELF alignment.
      ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      buildConfigField("Boolean", "ENABLE_LOCAL_SANDBOX", "false")
      buildConfigField("String", "DEVELOPMENT_STAGE", "\"Version 1 — Offline candidate\"")
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.findByName("release")
    }
    debug {
      buildConfigField("Boolean", "ENABLE_LOCAL_SANDBOX", "true")
      buildConfigField("String", "DEVELOPMENT_STAGE", "\"Version 1 — Offline candidate\"")
      signingConfig = signingConfigs.findByName("debugConfig") ?: signingConfigs.getByName("debug")
    }
    create("pairingPreview") {
      initWith(getByName("release"))
      applicationIdSuffix = ".pairingpreview"
      // Signal publishes 16 KiB PT_LOAD alignment on its two 64-bit targets.
      ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
    }
    if (localTransport) {
      create("firebaseLocal") {
        initWith(getByName("pairingPreview"))
        applicationIdSuffix = ".firebaselocal"
        matchingFallbacks += "release"
        buildConfigField("String", "DEVELOPMENT_STAGE", "\"Version 1 — Local emulators only\"")
      }
    }
    if (productionMode != null) {
      create("production") {
        initWith(getByName("release"))
        signingConfig = null // Owner signing is external to Gradle, even when Firebase is disabled.
        matchingFallbacks += "release"
        buildConfigField("String", "DEVELOPMENT_STAGE", "\"Version 1\"")
        proguardFile("production-rules.pro")
        buildConfigField("boolean", "FIREBASE_ACTIVATED", (productionMode == "activate").toString())
        buildConfigField("String", "SOURCE_INDEX", "\"${sourceIndex}\"")
        buildConfigField("String", "FIREBASE_PROJECT", "\"${client.first}\"")
        buildConfigField("String", "FIREBASE_CLIENT_KEY", "\"${client.second}\"")
      }
    }
    if (verifyStage1bVault.get()) {
      create("vaultVerification") {
        initWith(getByName("debug"))
        applicationIdSuffix = ".vaultverification"
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += "debug"
      }
    }
  }
  if (verifyStage1bVault.get()) {
    testBuildType = "vaultVerification"
    sourceSets.getByName("androidTest").assets.srcDir("src/test/resources")
  }
  if (candidate) {
    sourceSets.getByName("production").manifest.srcFile("src/candidate/AndroidManifest.xml")
  }
  if (productionMode != null || localTransport) {
    sourceSets.getByName(if (localTransport) "firebaseLocal" else "production")
      .kotlin.srcDir("src/firebaseShared/java")
  }
  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  packaging {
    jniLibs {
      // Uncompressed aligned native libs required for Android 15+ 16 KB page-size compatibility
      useLegacyPackaging = false
    }
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        // Run common tests once under the offline manifest. Reuse their fixtures in local tests.
        if (it.name == "testFirebaseLocalUnitTest") it.filter.includeTestsMatching("com.example.firebase.*")
        it.systemProperty("maven.repo.local", rootProject.layout.projectDirectory.dir(".gradle/robolectric-maven").asFile.path)
        it.systemProperty(
          "robolectric.dependency.repo.url",
          "https://maven-central.storage-download.googleapis.com/maven2",
        )
        it.systemProperty("robolectric.dependency.repo.id", "maven-central-google-mirror")
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// No unused .env or google-services.json injection into any APK.
// Unused dependencies are commented out to enforce zero AI runtimes, zero unintended
// network stacks in Stage 1, and minimal APK size.
dependencies {
  val signal = rootProject.file(".local-toolchain/signal")
  implementation(files(signal.resolve("libsignal-client-0.110.0.jar"), signal.resolve("libsignal-android-0.110.0.aar")))
  testRuntimeOnly(files(signal.resolve("linux.jar")))
  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.zxing.core)
  implementation(libs.androidx.compose.material.icons.core)
  // implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation("androidx.work:work-runtime:2.10.1")
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.sqlite)
  val localSqlCipherAar = rootProject.file(".local-toolchain/sqlcipher/sqlcipher-android-4.10.0.aar")
  if (localSqlCipherAar.isFile) {
    implementation(files(localSqlCipherAar))
  } else {
    check(productionMode != "activate") {
      "Activated production builds require locally built .local-toolchain/sqlcipher/sqlcipher-android-4.10.0.aar"
    }
    implementation(libs.sqlcipher.android)
  }
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.firestore)
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation("androidx.work:work-testing:2.10.1")
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

androidComponents {
  onVariants(selector().withBuildType("production")) { variant ->
    variant.outputs.forEach {
      it.versionCode.set(productionCode)
      it.versionName.set(productionName)
    }
  }
  beforeVariants(selector().withBuildType("production")) {
    it.hostTests.getValue(com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE).enable = true
  }
  beforeVariants(selector().withBuildType("firebaseLocal")) {
    it.hostTests.getValue(com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE).enable = true
  }
}

if (productionMode != null) {
  tasks.register("productionInputs") {
    doLast {
      val report = layout.buildDirectory.file("outputs/production-inputs.tsv").get().asFile
      report.parentFile.mkdirs()
      report.printWriter().use { writer ->
        for (name in listOf("productionRuntimeClasspath", "coreLibraryDesugaring")) {
          configurations.getByName(name).incoming.artifacts.artifacts.forEach {
            writer.println("${it.id.componentIdentifier.displayName}\t${it.file.absolutePath}")
          }
        }
      }
    }
  }
}
