/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The hello shard as built against each released SDK, kept in `released-sdk/` (the design's compatibility check,
 * docs/design/shards/README.md, "The SDK"). Each must still open and check out with today's format, and be installable
 * on a panel with today's apiVersion: a change to the format or the SDK that breaks a shard already out there fails
 * here.
 *
 * Add one with each SDK release: build `shards/hello` against it, signed with a throwaway key that is deleted
 * afterwards (only its public half is in the package), and save it as `hello-<shard version>-sdk-<sdk version>.gwp`.
 * The first, `hello-1.0.0-sdk-0.1.0.gwp`, is SDK 0.1.0, apiVersion 1.
 *
 * This checks the package. Loading each fixture's dex on a panel and starting it comes with the panel's shard loader
 * (step 3 of the plan), whose tests will load every file in this folder.
 */
class ReleasedSdkFixturesTest {
    private val fixtures: List<File> =
        File(javaClass.getResource("released-sdk")!!.toURI()).listFiles { f -> f.name.endsWith(".gwp") }!!.sortedBy { it.name }

    @Test fun `there is a fixture for the first SDK`() {
        assertTrue(fixtures.map { it.name }.toString(), fixtures.any { it.name == "hello-1.0.0-sdk-0.1.0.gwp" })
    }

    @Test fun `every released SDK's hello shard still opens and installs on a current panel`() {
        val panel = ShardPanel(apiVersion = ShardManifest.API_VERSION, appVersion = "1.2.0", sdkInt = 26, abi = "armeabi-v7a")
        for (f in fixtures) {
            val shard = ShardPackage.open(f)
            assertEquals(f.name, "hello", shard.manifest.id)
            assertEquals(f.name, "dev.glassworks.shard.hello.HelloShard", shard.manifest.main)
            assertTrue(f.name, shard.manifest.apiVersion <= ShardManifest.API_VERSION)
            assertNull(f.name, shard.installableOn(panel))
        }
    }
}
