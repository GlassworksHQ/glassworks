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
        // -jvm-default=no-compatibility: a member added to Shard later, with a body, reaches a shard compiled against
        // this SDK as an interface default method. Without it (DISABLE), the body lives only in DefaultImpls, which an
        // old shard's class never calls: the panel would get AbstractMethodError.
        for (name in listOf("entities", "onEvent")) {
            val m = Shard::class.java.methods.single { it.name == name }
            assertTrue("$name is a default method", m.isDefault)
        }
        val start = Shard::class.java.methods.single { it.name == "start" }
        assertTrue("start has no body", !start.isDefault)
        // ShardContext's objectId has one too.
        assertTrue(ShardContext::class.java.methods.single { it.name == "objectId" }.isDefault)
    }

    @Test fun `test hosts can inherit a dark theme without an Android context`() {
        val getter = ShardContext::class.java.getMethod("getTheme")
        assertTrue(getter.isDefault)
        val host = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(ShardContext::class.java),
        ) { _, method, _ -> error("Unexpected host call: $method") } as ShardContext
        val theme = TestHostTheme(host)
        assertEquals(0xff0a0b0f.toInt(), theme.surface)
        assertEquals(0xfff4f4f5.toInt(), theme.textPrimary)
    }

    @Test fun `no DefaultImpls and no compatibility bridges, which Android 10 would verify at every start`() {
        // The SDK's compiled interfaces, as the jar and the panel's APK carry them (docs/research/art-start-path.md).
        val interfaces = listOf(Shard::class.java, ShardContext::class.java, Claim::class.java, OverlayHost::class.java,
            Overlay::class.java, ShardTheme::class.java, SettingsHost::class.java, Words::class.java)
        for (i in interfaces) {
            try {
                Class.forName("${i.name}\$DefaultImpls", false, i.classLoader)
                fail("${i.simpleName} has DefaultImpls: the SDK isn't built with -jvm-default=no-compatibility")
            } catch (_: ClassNotFoundException) {
            }
            val bridges = i.declaredMethods.filter { it.name.startsWith("access$") && it.name.endsWith("\$jd") }.map { it.name }
            assertEquals("${i.simpleName}'s compatibility bridges", emptyList<String>(), bridges)
        }
        // Every member of Shard with a body is a default method on the interface itself.
        val defaulted = Shard::class.java.declaredMethods.filter { it.isDefault }.map { it.name }.toSet()
        assertEquals(setOf("entities", "onEvent"), defaulted)
    }

    @Test fun `the original overlay constructors still link and keep Close`() {
        val old = OverlayOptions::class.java.getConstructor(
            Long::class.javaObjectType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            Function0::class.java,
        )
        val dismissed = {}
        assertTrue(!old.newInstance(1_000L, false, true, dismissed).ownDismiss)
        // Kotlin calls this signature when a shard omits any of the original arguments.
        val defaults = OverlayOptions::class.java.declaredConstructors.single { it.isSynthetic && it.parameterCount == 6 }
        val options = defaults.newInstance(1_000L, false, false, null, 14, null) as OverlayOptions
        assertTrue(!options.ownDismiss)
        options.onDismissed()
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
