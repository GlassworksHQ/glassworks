/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.platform.AppBuild
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** #263: a test build says so next to its version; a release shows only its version. */
class TestBuildLabelTest {
    private val repo = RepoFiles.root

    @Test fun aTestBuildSaysSo() = assertEquals("0.4.3 · test build 28c157d", AppBuild("0.4.3", 403, debug = false, testBuild = "28c157d").shown)

    @Test fun aReleaseIsItsVersion() = assertEquals("0.4.3", AppBuild("0.4.3", 403, debug = false).shown)

    /**
     * Every place that shows the app's version shows [AppBuild.shown], so a test build says so there too
     * (the Manage page, the settings' About). The raw versionName stays only where a version is compared or
     * sent as a protocol field: updates, HA's DeviceInfo and version entity, the camera's ONVIF identity, Sendspin, Improv,
     * user agents.
     * A merge that brings `build.versionName` (or `BuildConfig.VERSION_NAME`) into a page fails here.
     */
    @Test fun pagesShowTheLabelNotTheRawVersion() {
        // The S1 app and the Glassworks core both, in every module: a core page must not read the raw version either.
        val raw = setOf("dev/glassworks/s1/KioskApp.kt", "dev/glassworks/update/UpdateManager.kt", "dev/glassworks/device/PanelDevice.kt", "dev/glassworks/camera/CameraWiring.kt", "dev/glassworks/speaker/SendspinPane.kt", "dev/glassworks/provisioning/ImprovController.kt", "dev/glassworks/provisioning/ImprovSerialServer.kt", "dev/glassworks/provisioning/ImprovIdentity.kt", "dev/glassworks/radio/RadioPane.kt", "dev/glassworks/video/VideoWiring.kt") + // the video player's user agent
            "dev/glassworks/pane/Blueprints.kt" + // the release tag a blueprint's link points at (ReleaseLine.tag), not a label
            "dev/glassworks/shards/ShardHost.kt" + // the version a shard's minApp is compared with (#940), not a label
            "dev/glassworks/generic/GenericApp.kt" + // the generic app's KioskApp (#23)
            "dev/glassworks/shellyxl/ShellyXlApp.kt" +
            "dev/glassworks/shellyx1i/ShellyX1iApp.kt" +
            "dev/glassworks/shellyx2i/ShellyX2iApp.kt" +
            "dev/glassworks/nspanel120/NsPanelApp.kt" +
            "dev/glassworks/nspanelgen2/NsPanelGen2App.kt" +
            "dev/glassworks/dahuavth/DahuaVthApp.kt"
        val found = RepoFiles.sources(atLeast = 100, inModules = RepoFiles.appModules) { it.extension == "kt" }
            .filter { it.readText().let { s -> "BuildConfig.VERSION_NAME" in s || "build.versionName" in s } }.map(RepoFiles::packagePath).filter { it !in raw }
        assertTrue("show AppBuild.shown, not the raw versionName, in: $found", found.isEmpty())
    }

    /** The label comes from the build: test-build.yml passes the commit, release.yml passes none. */
    @Test fun onlyTestBuildsPassTheirCommit() {
        assertTrue(File(repo, ".github/workflows/test-build.yml").readText().contains("S1_TEST_BUILD: \${{ env.SHORT_SHA }}"))
        assertFalse(File(repo, ".github/workflows/release.yml").readText().contains("S1_TEST_BUILD"))
        assertTrue(File(RepoFiles.s1App, "build.gradle.kts").readText().contains("buildConfigField(\"String\", \"TEST_BUILD\""))
    }
}
