/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPanel
import dev.glassworks.shard.format.ShardRefusal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/** Opens the built `mcp-1.0.0.gwp` package and verifies its manifest, signature, assets, and dex isolation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpPackageTest {
    private val file = File(System.getProperty("mcp.package") ?: "build/outputs/shard/mcp-1.0.0.gwp")

    @Test fun `the package opens and checks out`() {
        val shard = ShardPackage.open(file)
        assertEquals("mcp", shard.manifest.id)
        assertEquals("1.0.0", shard.manifest.version)
        assertEquals("MCP Server", shard.manifest.name)
        assertEquals("Glassworks", shard.manifest.publisher)
        assertEquals("dev.glassworks.shard.mcp.McpShard", shard.manifest.main)
        assertEquals(2, shard.manifest.apiVersion)
        assertEquals(26, shard.manifest.minSdk)
        assertEquals(listOf("network"), shard.manifest.uses)
        assertEquals(emptyList<String>(), shard.manifest.abis)
        assertTrue("en" in shard.languages)

        // Pure Kotlin: installable on both 32-bit and 64-bit panels with SDK apiVersion 2+.
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")))
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, appVersion = "1.2.0", sdkInt = 35, abi = "arm64-v8a")))
        assertEquals(
            ShardRefusal.Kind.API_VERSION,
            shard.installableOn(ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 35, abi = "arm64-v8a"))?.kind,
        )
        assertEquals(shard.publisher, ShardPackage.open(file, expectedKey = shard.publisher).publisher)
    }

    @Test fun `the dex has the shard's classes and none of what the panel provides`() {
        val classes = ZipFile(file).use { z -> Dex.classes(z.getInputStream(z.getEntry("classes.dex")).readBytes()) }
        assertTrue(classes.toString(), "Ldev/glassworks/shard/mcp/McpShard;" in classes)
        val provided = classes.filter {
            it.startsWith("Lkotlin/") ||
                (it.startsWith("Ldev/glassworks/shard/") && !it.startsWith("Ldev/glassworks/shard/mcp/")) ||
                it.startsWith("Ldev/glassworks/esphome/")
        }
        assertEquals("the panel provides these", emptyList<String>(), provided)
    }

    @Test fun `the packaged tools json describes every tool`() {
        val json = ZipFile(file).use { z ->
            val entry = z.getEntry("assets/tools.json")
            assertTrue("assets/tools.json packaged", entry != null)
            JSONObject(z.getInputStream(entry).readBytes().toString(Charsets.UTF_8))
        }
        val expectedTools = listOf(
            McpTools.TOOL_PANEL_HEALTH,
            McpTools.TOOL_PANEL_CAPABILITIES,
            McpTools.TOOL_PANEL_DIAGNOSTICS,
            McpTools.TOOL_PANEL_LOGS,
            McpTools.TOOL_PANEL_SETTINGS,
            McpTools.TOOL_PREVIEW_SETTING,
            McpTools.TOOL_APPLY_SETTING,
            McpTools.TOOL_RUN_ACTION,
            McpTools.TOOL_IDENTIFY_PANEL,
            McpTools.TOOL_INSTALL_SHARD,
            McpTools.TOOL_CAPTURE_SCREEN,
        )
        for (tool in expectedTools) {
            assertTrue("description for $tool", json.optJSONObject(tool)?.optString("description").orEmpty().isNotBlank())
        }
    }
}

private object Dex {
    fun classes(dex: ByteArray): List<String> {
        fun u32(at: Int) = (dex[at].toInt() and 0xFF) or ((dex[at + 1].toInt() and 0xFF) shl 8) or
            ((dex[at + 2].toInt() and 0xFF) shl 16) or ((dex[at + 3].toInt() and 0xFF) shl 24)
        require(String(dex, 0, 4, Charsets.ISO_8859_1) == "dex\n") { "not a dex file" }
        val stringIds = u32(0x3C)
        val typeIds = u32(0x44)
        val classDefsSize = u32(0x60)
        val classDefs = u32(0x64)
        fun string(index: Int): String {
            var at = u32(stringIds + 4 * index)
            while (dex[at].toInt() and 0x80 != 0) at++
            at++
            val end = generateSequence(at) { it + 1 }.first { dex[it].toInt() == 0 }
            return String(dex, at, end - at, Charsets.UTF_8)
        }
        return List(classDefsSize) { n -> string(u32(typeIds + 4 * u32(classDefs + 32 * n))) }
    }
}
