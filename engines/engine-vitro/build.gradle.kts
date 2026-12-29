/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import java.net.URI
import java.util.zip.CRC32

// Vitro: experimental native Android Lovelace rendering engine for Glassworks.
// Runs directly on Android 6+ (minSdk 23, including the lululemon Studio Mirror) with zero GeckoView
// dependency of its own; an optional fallback Engine handles non-dashboard pages and unknown custom cards.
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    namespace = "dev.glassworks.engine.vitro"
    defaultConfig {
        minSdk = 23
        // The device parity run (src/androidTest, DeviceParityRun): tools/vitro-parity/device.mjs drives it on an
        // emulator, through `am instrument`. A plain connectedAndroidTest skips it (no `control` argument).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // What an app that shrinks has to keep: the package name VitroSentinel reads, MdStyle's fields (consumer-rules.pro).
        consumerProguardFiles("consumer-rules.pro")
    }
    // Robolectric reads the bundled icon catalog (src/main/assets/vitro-mdi.tsv.gz) through context.assets.
    testOptions { unitTests.isIncludeAndroidResources = true }
}

// What the device parity run decides on the emulator and a unit test checks on the computer (ScreenReadiness): one
// source folder in both source sets. Through the DSL's CommonExtension, as build-logic reaches them.
extensions.getByType(com.android.build.api.dsl.CommonExtension::class.java).sourceSets.apply {
    for (set in listOf("androidTest", "test")) getByName(set).kotlin.srcDir("src/deviceParity/java")
}

/**
 * The device parity run's emulator ABI (-PvitroDeviceAbi): x86_64 (CI's emulators, the default) or arm64-v8a (an
 * Apple Silicon Mac). Its test APK draws HA's frontend in the Gecko engine panels run, with GeckoView built for that ABI
 * at the version engine-gecko names, as the engine contract's test does (engines/conformance).
 */
val deviceAbi: String = (findProperty("vitroDeviceAbi") as String?)?.trim().orEmpty().ifEmpty { "x86_64" }
    .also { if (it !in listOf("x86_64", "arm64-v8a", "armeabi-v7a", "x86")) throw GradleException("vitroDeviceAbi '$it' is not an Android ABI") }

configurations.matching { "AndroidTest" in it.name || it.name.startsWith("androidTest") }.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.mozilla.geckoview" && requested.name.startsWith("geckoview-") && requested.name != "geckoview-$deviceAbi") {
            useTarget("${requested.group}:geckoview-$deviceAbi:${requested.version}")
            because("the device parity run draws on a $deviceAbi emulator")
        }
    }
}

dependencies {
    api(project(":glassworks-core"))
    implementation(project(":sendspin")) // WsClient for HA WebSocket data plane
    // Live cameras: HA's HLS stream on ExoPlayer (the version core already ships).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    // SVG pictures by URL (#1804): AndroidSVG draws the ones that use only what it draws as a browser does.
    implementation("com.caverock:androidsvg-aar:1.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
    // DashboardTextUnitsTest distinguishes TextView's SP setter from Paint's pixel setter.
    testImplementation("org.ow2.asm:asm:9.10.1")
    // The HLS player's tests run ExoPlayer on fake renderers and a fake MediaSource.
    testImplementation("androidx.media3:media3-test-utils:1.11.1")
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.11.1")

    // The device parity run (DeviceParityRun): HA's frontend in the Gecko engine panels run, next to Vitro.
    androidTestImplementation(project(":engine-gecko"))
    androidTestImplementation(project(":ha-webrtc"))
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")
}

// The parity harness (#793, src/test/parity, VitroParityHarnessTest): its corpus and Home Assistant's reference
// renders are test inputs, and -PvitroParity* options reach the test (tools/vitro-parity/README.md).
tasks.withType<Test>().configureEach {
    // The browser locale HA's frontend would see (HaLocale's "system" and its language before the profile answers):
    // the same on every machine, so a test's English is English.
    systemProperty("user.language", "en")
    systemProperty("user.country", "US")
    // CI's app-tests shards (pr.yml): the engine-vitro shard leaves out the classes engine-vitro-parity runs with --tests.
    (findProperty("vitroTestsExclude") as String?)?.split(',')?.forEach { filter.excludeTestsMatching(it) }
    // CI's app-tests shards (pr.yml): split the remaining test classes across n runners by CRC-32 of the top-level
    // class name (keeping nested classes with their outer class). IslandEndToEndTest is pinned to shard 0 so only
    // shard 0 needs Playwright, Chromium, and community cards.
    (findProperty("vitroTestsShard") as String?)?.takeIf { it.isNotBlank() }?.let { raw ->
        val parts = raw.split('/').map { it.trim().toIntOrNull() ?: error("vitroTestsShard '$raw' must be i/n with 0 <= i < n") }
        require(parts.size == 2 && parts[1] >= 1 && parts[0] in 0 until parts[1]) {
            "vitroTestsShard '$raw' must be i/n with 0 <= i < n"
        }
        val (index, total) = parts
        inputs.property("vitroTestsShard", "$index/$total")
        exclude { element ->
            if (element.isDirectory || !element.path.endsWith(".class")) return@exclude false
            val name = element.path.replace('/', '.').removeSuffix(".class").substringBefore('$')
            val shard = when {
                name.endsWith(".IslandEndToEndTest") -> 0
                // All three fuzz classes hash to 1 of 2. Moving the first (145 s of the 272 s gap)
                // balances the two runners without changing the partition for other shard counts.
                total == 2 && name.endsWith(".HostileConfigFuzz1Test") -> 0
                else -> (CRC32().apply { update(name.toByteArray(Charsets.UTF_8)) }.value % total).toInt()
            }
            shard != index
        }
    }
    // The parity harness and the TalkBack walk in shards, a class each (ParityShards.kt), only for a run that asks for
    // them: they draw the cases of the whole tests again. The property is an input by the classes it lets in.
    if (findProperty("vitroParityShards") != "true") exclude("**/VitroParityHarnessShard*", "**/VitroA11yCorpusShard*")
    // A unit test never reaches the network: HTTP and HTTPS to any host but this computer go to a closed port on
    // loopback and fail at once. FakeHaServer.BASE (192.0.2.10, a documentation address) or a card's CDN would
    // otherwise hold an image-pool thread for its whole timeout, and the load would land in a later test (D28).
    // Robolectric's own jar download (build-logic's robolectric.dependency.repo.url) stays direct.
    val robolectricRepo = (systemProperties["robolectric.dependency.repo.url"] as String?)?.let { URI(it).host }
    systemProperty("http.proxyHost", "127.0.0.1")
    systemProperty("http.proxyPort", "9")
    systemProperty("https.proxyHost", "127.0.0.1")
    systemProperty("https.proxyPort", "9")
    systemProperty("http.nonProxyHosts", listOfNotNull("localhost", "127.*", "[::1]", robolectricRepo, "repo1.maven.org").joinToString("|"))
    inputs.dir("src/test/parity").withPropertyName("vitroParity").withPathSensitivity(PathSensitivity.RELATIVE)
    // The island page's scripts under node (IslandHassContractTest, island-hass.test.mjs), HA's types it's held to, and
    // the island end to end (IslandEndToEndTest, island-e2e.mjs): the pinned cards and the browser it drives.
    inputs.dir("src/test/js").withPropertyName("vitroIslandJs").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/test/ha-frontend").withPropertyName("vitroHaTypes").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootProject.file("tools/vitro-parity/cards.json"), rootProject.file("tools/vitro-parity/lib/browser.mjs"),
        rootProject.file("tools/vitro-parity/frontend_pin.py"))
        .withPropertyName("vitroIslandE2eTools").withPathSensitivity(PathSensitivity.RELATIVE)
    // The font read via RepoFiles (:engine-vitro skips the global readsRepoFiles in glassworks.android
    // so unrelated docs/frame/pane edits never invalidate its Gradle build cache).
    inputs.file(rootProject.file("core/src/main/res/font/inter.ttf"))
        .withPropertyName("vitroRepoFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    // The REST history URLs the harness and the capture both read alike (ParityHarnessSelfTest, lib.test.mjs).
    inputs.file(rootProject.file("tools/vitro-parity/test/rest-history-urls.json")).withPropertyName("vitroRestHistoryUrls")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The Playwright pin the end to end drives Chromium with (npm ci builds node_modules from these).
    inputs.files(rootProject.file("tools/vitro-parity/package.json"), rootProject.file("tools/vitro-parity/package-lock.json"))
        .withPropertyName("vitroIslandE2ePackages").withPathSensitivity(PathSensitivity.RELATIVE)
    // The end to end runs only with GW_VITRO_ISLAND_E2E=1 (CI's app-tests): a run with it is never one without it.
    inputs.property("vitroIslandE2e", System.getenv("GW_VITRO_ISLAND_E2E") ?: "")
    // ClarityStatsTest holds Vitro's Clarity harness to the web harness's cases.
    inputs.file(rootProject.file("tools/perf/test/stats-cases.json")).withPropertyName("clarityStatsCases")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // DeviceActionDialogReportTest reads the device runner's source (androidTest, not a unit test input otherwise): a
    // change to how it waits for a capture's frame runs that test again (#2806).
    inputs.file("src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt").withPropertyName("vitroDeviceRunner")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    val options = mapOf(
        "vitroParityOut" to "vitro.parity.out",
        "vitroParityLocal" to "vitro.parity.local",
        "vitroParityCollect" to "vitro.parity.collect",
        "vitroParityUpdateBaseline" to "vitro.parity.updateBaseline",
        "vitroParityCases" to "vitro.parity.cases",
        // Cases a run leaves out (globs): CI's app-tests leaves the generated ones to vitro-parity-generated.
        "vitroParitySkip" to "vitro.parity.skip",
        // Draw `islands: true` cases' islands on a desk (ParityIslands), as GW_VITRO_ISLAND_E2E=1 does on CI.
        "vitroParityIslands" to "vitro.parity.islands",
        "vitroParityFrames" to "vitro.parity.frames",
        // The device parity run's comparison (DeviceParityReportTest): tools/vitro-parity/device.mjs's --out, where the
        // report goes, and whether to rewrite its known list (device-known.json) from the run.
        "vitroDeviceParity" to "vitro.device.dir",
        "vitroDeviceParityReport" to "vitro.device.report",
        "vitroDeviceKnownUpdate" to "vitro.device.updateKnown",
        // Drop the known list's stale checks (passed by a clear margin) and nothing else; a pull request's own cases
        // (affected.py), where a stale check fails the run.
        "vitroDeviceKnownPrune" to "vitro.device.pruneKnown",
        "vitroDeviceAffected" to "vitro.device.affected",
        // Where the strict compat rule routes each corpus case (ParityRoutesDumpTest), for tools/vitro-parity/sweep.py.
        "vitroParityRoutes" to "vitro.parity.routes",
        // The fuzzer's corpus (tools/vitro-parity/fuzz.py): each case goes where the compat rule sends it.
        "vitroParityRouteAuto" to "vitro.parity.routeAuto",
        // The *Mockups renders for a PR's screenshots (ClimateRangeMockups): PNGs into this directory.
        "vitroMockupDir" to "vitro.mockupDir",
        // An island page for tools/vitro-parity/island-probe.mjs (IslandPageDumpTest): the case file it draws.
        "vitroIslandCase" to "vitro.islandCase",
        // The entity store's size for a whole dashboard (DashboardStoreMeasure): its input files and report directory.
        "vitroStoreMeasure" to "vitro.storeMeasure",
        // HeavyViewMeasure: Clarity's heavy view, its views per card and what culling leaves drawn.
        "vitroHeavyMeasure" to "vitro.heavyMeasure",
    )
    for ((prop, sys) in options) {
        (project.findProperty(prop) as String?)?.let {
            systemProperty(sys, it)
            // A run with options (another corpus, collect mode) is never UP-TO-DATE. A selection of cases isn't
            // such an option: its value is an input already, so a run with the same selection may come from the cache.
            if (prop !in setOf("vitroParitySkip", "vitroParityCases")) outputs.upToDateWhen { false }
        }
    }
    // The local-dashboard check (CompatCheckerLocalDashboardsTest) reads VITRO_PARITY_DIR's *-new.json files: the
    // variable and those files are inputs, so setting it or editing one runs the check again. Unset (CI), nothing.
    System.getenv("VITRO_PARITY_DIR")?.takeIf { it.isNotBlank() }?.let { d ->
        inputs.property("vitroParityDir", d)
        val dir = file(d)
        if (dir.isDirectory) {
            inputs.files(fileTree(dir) { include("*-new.json") }).withPropertyName("vitroParityDashboards")
                .withPathSensitivity(PathSensitivity.RELATIVE)
        }
    }
    // A failure's whole message reaches CI's log, which keeps no test reports: the device parity comparison lists the
    // cards it couldn't compare there, and a timed-out wait says what happened instead (HaDashboardClientTest's
    // reconnect waits print the connections' timeline and the client's threads, #1132). Gradle's default prints only
    // the exception's class and line.
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // Native graphics renders every case at three panel sizes: give it room.
    maxHeapSize = "2g"
    // :engine-vitro runs in its own CI shard with 270+ test files; use up to 3 parallel forks on a 4-core / 16 GB runner.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
}
