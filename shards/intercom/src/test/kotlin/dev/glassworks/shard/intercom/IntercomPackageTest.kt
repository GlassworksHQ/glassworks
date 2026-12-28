/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Opens the package this build made, as a panel will. */
class IntercomPackageTest {
    private val file = File(System.getProperty("intercom.package") ?: "build/outputs/shard/intercom-1.1.0.gwp")

    @Test fun `the package opens, with baresip for each ABI and nothing else native`() {
        val shard = ShardPackage.open(file)
        val m = shard.manifest
        assertEquals("intercom", m.id)
        assertEquals("dev.glassworks.shard.intercom.IntercomShard", m.main)
        assertEquals(26, m.minSdk)
        assertEquals(listOf("camera", "microphone", "network", "speaker"), m.uses.sorted())
        assertEquals(listOf("de", "en", "es", "fr", "it", "nl", "pl", "pt-BR", "sv"), shard.languages.sorted())
        assertTrue(m.abis.toString(), m.abis.containsAll(listOf("arm64-v8a", "armeabi-v7a")))
        for (abi in m.abis) {
            val libs = shard.nativeLibraries(abi).map { it.path.substringAfterLast('/') }.sorted()
            assertEquals(abi, listOf("libbaresip.so", "libintercom.so", "libre.so"), libs)
        }
        // The S1 (armeabi-v7a, Android 10) and an Android 8 tablet (arm64) on SDK apiVersion 2 can install it.
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, sdkInt = 29, abi = "armeabi-v7a")))
        assertNull(shard.installableOn(ShardPanel(apiVersion = 2, sdkInt = 26, abi = "arm64-v8a")))
        // Older panels on SDK apiVersion 1 or an ABI without baresip can't.
        assertNotNull(shard.installableOn(ShardPanel(apiVersion = 1, sdkInt = 29, abi = "armeabi-v7a")))
        assertNotNull(shard.installableOn(ShardPanel(apiVersion = 2, sdkInt = 34, abi = "riscv64")))
    }
}
