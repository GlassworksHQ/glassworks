// Glassworks for the Shelly Wall Display XL (frames/shelly-wall-display-xl): the core, the panes the panel's hardware
// runs (Assist with its timers, Sendspin, notifications, the Bluetooth proxy, diagnostics) and its own relay pane, as
// its own app. Its own applicationId (so it never installs over the S1 app or the generic app), signed with Glassworks'
// shared generic release key (GENERIC_KEYSTORE_* / generic-release-cert.sha256).
// The wiring is the generic app's (frames/generic-android/android), with the XL's frame instead of GenericAndroid.
plugins {
    id("com.android.application")
    id("glassworks.android")
}

// Release version: -PgenericVersion=1.2.3 / GENERIC_VERSION (release.yml build-apps) or -PshellyXlVersion / SHELLY_XL_VERSION.
// versionCode = major*10000 + minor*100 + patch, the rule the app compares releases with (update/AppVersion.kt).
val shellyXlVersion: String? = (
    (findProperty("genericVersion") as String?)
        ?: (findProperty("shellyXlVersion") as String?)
        ?: System.getenv("GENERIC_VERSION")
        ?: System.getenv("SHELLY_XL_VERSION")
)?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
val shellyXlVersionCode: Int? = shellyXlVersion?.let { v ->
    val m = Regex("""^(0|[1-9]\d{0,3})\.(0|[1-9]\d?)\.(0|[1-9]\d?)$""").matchEntire(v)
        ?: throw GradleException("Release version '$v' must be MAJOR.MINOR.PATCH with minor and patch below 100")
    val (major, minor, patch) = m.destructured
    major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
}

// A test build's commit (-Ps1TestBuild or S1_TEST_BUILD, as the other apps'), shown next to the version.
val testBuild: String = ((findProperty("s1TestBuild") as String?) ?: System.getenv("S1_TEST_BUILD")).orEmpty().trim()
    .also { if (!Regex("^[0-9a-f]{0,40}$").matches(it)) throw GradleException("S1_TEST_BUILD '$it' must be a commit hash") }

// The ABI this APK is built for (-Ps1Abi or S1_ABI; the root build.gradle.kts picks it for every module). The XL runs
// arm64-v8a (frames/shelly-wall-display-xl/design/frame.json).
val s1Abi: String by rootProject.extra

// Release signing, from the environment only, with Glassworks' generic release key (release.yml build-apps: GENERIC_*).
// Nothing set: an unsigned release APK. Partly set, or GENERIC_REQUIRE_RELEASE_SIGNING=true without a key: fails.
val signingEnv = listOf("GENERIC_KEYSTORE_FILE", "GENERIC_KEYSTORE_PASSWORD", "GENERIC_KEY_ALIAS", "GENERIC_KEY_PASSWORD")
    .associateWith { System.getenv(it)?.takeIf(String::isNotEmpty) }
val haveReleaseKey = signingEnv.values.all { it != null }

android {
    namespace = "dev.glassworks.shelly_xl"
    defaultConfig {
        // Never another app's id: this one has its own package and data (signed with Glassworks' shared generic release
        // key). The XL's update service installs only this id (frame-agent/glassworks_update.sh with frames/shelly-wall-display-xl/tools/root/glassworks_frame.sh).
        applicationId = "dev.glassworks.shelly_xl"
        // The XL runs Android 11 (API 30); 35 as the other apps, so Android 17 would update it without a tap (#277).
        targetSdk = 35
        versionCode = shellyXlVersionCode ?: 1
        versionName = shellyXlVersion ?: "0.1.0"
        buildConfigField("String", "TEST_BUILD", "\"$testBuild\"")
        ndk { abiFilters += listOf(s1Abi) }
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (haveReleaseKey) {
            create("release") {
                storeFile = file(signingEnv.getValue("GENERIC_KEYSTORE_FILE")!!)
                storePassword = signingEnv.getValue("GENERIC_KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("GENERIC_KEY_ALIAS")
                keyPassword = signingEnv.getValue("GENERIC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (haveReleaseKey) signingConfigs.getByName("release") else null
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    // The core, the Gecko engine, the panes the XL's hardware runs, and its own relay pane. No camera (the XL has
    // none), no radio (it has no Zigbee or Thread radio), nothing of the S1's.
    implementation(project(":glassworks-pane-api"))
    implementation(project(":glassworks-core"))
    implementation(project(":engine-gecko"))
    // Vitro (Settings → Labs), as in the generic app: it wraps GeckoView when it's on at the app's start.
    implementation(project(":engine-vitro"))
    // Vitro's cameras over WebRTC (libs/ha-webrtc on libwebrtc), registered when Vitro is on.
    implementation(project(":engine-vitro-webrtc"))
    implementation(project(":pane-assist"))
    implementation(project(":pane-timers"))
    implementation(project(":pane-sendspin"))
    implementation(project(":pane-notifications"))
    implementation(project(":pane-video"))
    implementation(project(":pane-bluetooth-proxy"))
    implementation(project(":pane-diagnostics"))
    implementation(project(":pane-xl-relay"))
    implementation(project(":esphome-api-android"))
    implementation(project(":improv"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
}

// The licences screen and the notices check, as the generic app's (frames/generic-android/android/build.gradle.kts).
// Open source licences screen: the repo's THIRD-PARTY-NOTICES.md, LICENSE and LICENSES/*.txt, copied into the APK as
// assets/licenses/ at build time. Local files only: no network, no plugin.
abstract class LicenceAssets : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val notices: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val projectLicence: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val texts: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:javax.inject.Inject abstract val fs: FileSystemOperations

    @TaskAction fun copy() {
        fs.sync {
            into(outputDir.dir("licenses"))
            from(notices)
            from(projectLicence)
            from(texts) { include("*.txt"); into("texts") }
        }
    }
}
val repoRoot = rootProject.layout.projectDirectory
val thirdPartyNotices = repoRoot.file("THIRD-PARTY-NOTICES.md")
val licenceAssets = tasks.register<LicenceAssets>("licenceAssets") {
    notices.set(thirdPartyNotices)
    projectLicence.set(repoRoot.file("LICENSE"))
    texts.set(repoRoot.dir("LICENSES"))
    outputDir.set(layout.buildDirectory.dir("generated/licence-assets"))
}
androidComponents {
    onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LicenceAssets::outputDir) }
}

// Every library in the release APK must be listed, with its version, in THIRD-PARTY-NOTICES.md (`group:name:version`).
val checkThirdPartyNotices by tasks.registering {
    val modules = apkModules(configurations.named("releaseRuntimeClasspath"))
    val noticesFile = thirdPartyNotices
    inputs.file(noticesFile)
    inputs.property("modules", modules)
    doLast {
        val text = noticesFile.asFile.readText()
        val missing = modules.get().filter { "`$it`" !in text }
        if (missing.isNotEmpty()) throw GradleException(
            "THIRD-PARTY-NOTICES.md does not list these APK libraries (add them, with licence and source):\n  " +
                missing.joinToString("\n  "))
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkThirdPartyNotices) }

val checkReleaseSigning by tasks.registering {
    val partial = signingEnv.filterValues { it == null }.keys.takeIf { it.size in 1..3 }
    val required = System.getenv("GENERIC_REQUIRE_RELEASE_SIGNING") == "true"
    val keyFile = signingEnv["GENERIC_KEYSTORE_FILE"]
    val keyFileMissing = keyFile != null && !file(keyFile).isFile
    doLast {
        if (partial != null) throw GradleException("release signing: missing ${partial.joinToString()} (see docs/releasing.md)")
        if (keyFileMissing) throw GradleException("release signing: GENERIC_KEYSTORE_FILE does not exist")
        if (required && keyFile == null) throw GradleException("release signing required (GENERIC_REQUIRE_RELEASE_SIGNING) but no GENERIC_KEYSTORE_* set")
        if (keyFile == null) logger.warn("release APK is UNSIGNED: set GENERIC_KEYSTORE_FILE, GENERIC_KEYSTORE_PASSWORD, GENERIC_KEY_ALIAS, GENERIC_KEY_PASSWORD to sign it")
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkReleaseSigning) }
