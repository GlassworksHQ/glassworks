/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.frame

import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate (#641, docs/frame-agent.md#the-contract-test): a frame that declares an agent in its frame.json has a
 * `FrameAgentContract` driver, and a driver has a frame that declares one. Kiln's gate (#621) is the model.
 */
class FrameAgentGateTest {
    private val frames = RepoFiles.file("frames").listFiles { f -> File(f, "design/frame.json").isFile }.orEmpty().map { it.name }.sorted()

    private fun withAgent(): List<String> = frames.filter { id ->
        JSONObject(RepoFiles.file("frames/$id/design/frame.json").readText()).has("agent")
    }

    private val driver = Regex("""FrameAgentContract\("([a-z0-9.-]+)"\)""")

    /** The frame ids the contract drivers name, from every module's tests, with the file each is in. */
    private fun drivers(): List<Pair<String, String>> =
        RepoFiles.sources(atLeast = 50, sourceSet = "test") { it.extension == "kt" }
            .flatMap { f -> driver.findAll(f.readText()).map { it.groupValues[1] to RepoFiles.rel(f) } }

    @Test fun noAgentDeclaresNothingAndOffersNothing() {
        assertTrue(NoAgent.declared.isEmpty())
        assertNull(NoAgent.version())
        for (c in AgentCapability.entries) assertFalse("$c", NoAgent.offers(c))
        assertNull(NoAgent.appUpdates)
        assertNull(NoAgent.bluetoothAddress())
    }

    @Test fun frameBundleCapabilityMatchesSignedFrameRelease() {
        for (id in frames) {
            val json = JSONObject(RepoFiles.file("frames/$id/design/frame.json").readText())
            val caps = json.optJSONObject("agent")?.optJSONArray("capabilities")
                ?.let { a -> (0 until a.length()).map(a::getString).toSet() }
                .orEmpty()
            val hasCap = AgentCapability.FRAME_BUNDLE.id in caps
            val hasSigned = json.optJSONObject("release")?.optJSONObject("frame")?.optString("bundle") == "signed"
            assertEquals(
                "$id: agent.capabilities \"frame-bundle\" ($hasCap) must match release.frame.bundle == \"signed\" ($hasSigned)",
                hasCap,
                hasSigned,
            )
        }
    }

    @Test fun everyFullFrameWithAReleaseOverridesFrameRelease() {
        val frameImpl = Regex("""\bclass\s+\w+[\s\S]*?:\s*Frame\b""")
        val frameReleaseOverride = Regex("""\boverride\s+val\s+frameRelease\b""")
        for (id in frames) {
            val json = JSONObject(RepoFiles.file("frames/$id/design/frame.json").readText())
            if (json.optString("kind") != "full") continue
            val hasRelease = json.optJSONObject("release")?.optJSONObject("frame") != null
            val apps = json.optJSONObject("release")?.optJSONArray("app")
                ?.let { a -> (0 until a.length()).map(a::getString).toSet() }
                .orEmpty()
            // not RepoFiles.file, which fails on a missing path: a full frame may share :generic-android (checked by
            // DeviceFrameTest) or not have its own app yet
            val androidDir = File(RepoFiles.root, "frames/$id/android")
            if (!androidDir.isDirectory && "generic-android" in apps) continue
            val javaDir = File(androidDir, "src/main/java")
            val ktFiles = if (javaDir.isDirectory) {
                javaDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            } else {
                emptyList()
            }
            val frameClasses = ktFiles.filter { frameImpl.containsMatchIn(it.readText()) }
            val overrides = frameClasses.filter { frameReleaseOverride.containsMatchIn(it.readText()) }
            if (hasRelease) {
                assertTrue(
                    "$id declares release.frame in frame.json, so its Frame implementation under frames/$id/android must override frameRelease",
                    overrides.isNotEmpty(),
                )
            } else {
                assertTrue(
                    "$id overrides frameRelease in ${overrides.map { RepoFiles.rel(it) }} without declaring release.frame in frame.json",
                    overrides.isEmpty(),
                )
            }
        }
    }

}
