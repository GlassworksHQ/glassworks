/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import dev.glassworks.shard.format.ShardManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShardSdkTest {
    @Test fun `the SDK and the package format agree on the newest apiVersion`() {
        // A shard built against this SDK must be one the format (the plugin, the panel's loader) accepts.
        assertEquals(ShardManifest.API_VERSION, ShardSdk.API_VERSION)
    }

    @Test fun `Shard's bodies are real JVM default methods`() {
        // -jvm-default=enable: a member added to Shard later, with a body, reaches a shard compiled against this SDK as
        // an interface default method. Without it (DISABLE), the body lives only in DefaultImpls, which an old shard's
        // class never calls: the panel would get AbstractMethodError.
        for (name in listOf("entities", "onEvent")) {
            val m = Shard::class.java.methods.single { it.name == name }
            assertTrue("$name is a default method", m.isDefault)
        }
        val start = Shard::class.java.methods.single { it.name == "start" }
        assertTrue("start has no body", !start.isDefault)
        // ShardContext's objectId has one too.
        assertTrue(ShardContext::class.java.methods.single { it.name == "objectId" }.isDefault)
    }

    @Test fun `a setting key is an object id part`() {
        Setting.Switch("chime", "Chime", "", true, SettingEntity.NONE)
        for (bad in listOf("", "Chime", "1chime", "chime-volume", "a".repeat(33))) {
            try {
                Setting.Text(bad, "x", "", "", SettingEntity.NONE)
                fail("accepted $bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun `a choice's default is one of its options`() {
        val options = listOf(Setting.Option("a", "A"), Setting.Option("b", "B"))
        assertEquals("a", Setting.Choice("pick", "Pick", "", options, "a", SettingEntity.NONE).default)
        try {
            Setting.Choice("pick", "Pick", "", options, "c", SettingEntity.NONE)
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }
}
