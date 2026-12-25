/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every interface the SDK has the panel implement has a fake here, and the fake implements every member itself,
 * defaults included: a member the SDK gains fails this until the fake has it, so an SDK update never reaches authors as
 * a fake that quietly falls back to a default. The SDK's interfaces come from its public API dump.
 */
class FakesCoverEveryMemberTest {
    /** The ones a shard implements itself, which need no fake. */
    private val implementedByShards = setOf("dev.glassworks.shard.Shard", "dev.glassworks.shard.Screensaver", "dev.glassworks.shard.CameraAnalyzer",
        "dev.glassworks.shard.FullScreen")

    private val interfaces: List<String> =
        File(System.getProperty("glassworks.sdkApiDump") ?: "../shard-sdk/api/shard-sdk.api").readLines()
            .mapNotNull { Regex("""^public abstract interface class ([\w/$]+)""").find(it)?.groupValues?.get(1) }
            .map { it.replace('/', '.') }
            .filter { it !in implementedByShards }

    private fun fakeFor(sdkInterface: String): Class<*>? = runCatching {
        Class.forName("dev.glassworks.shard.testing.Fake" + sdkInterface.substringAfterLast('.').substringAfterLast('$'))
    }.getOrNull()

    @Test fun `the dump lists the interfaces the panel implements`() {
        assertEquals(true, "dev.glassworks.shard.ShardContext" in interfaces)
        assertEquals(true, interfaces.size >= 10)
    }

    @Test fun `every SDK interface the panel implements has a fake that implements it`() {
        val missing = interfaces.filter { name -> fakeFor(name)?.let { Class.forName(name).isAssignableFrom(it) } != true }
        assertEquals("add a Fake<Name> implementing each of these", emptyList<String>(), missing)
    }

    @Test fun `every member of each SDK interface is implemented in its fake, defaults included`() {
        val missing = interfaces.flatMap { name ->
            val sdk = Class.forName(name)
            val fake = fakeFor(name) ?: return@flatMap emptyList()
            sdk.methods.filter { m ->
                runCatching { fake.getDeclaredMethod(m.name, *m.parameterTypes) }.isFailure
            }.map { "${fake.simpleName}.${it.name}(${it.parameterTypes.joinToString { p -> p.simpleName }})" }
        }
        assertEquals("implement these in the fakes", emptyList<String>(), missing)
    }
}
