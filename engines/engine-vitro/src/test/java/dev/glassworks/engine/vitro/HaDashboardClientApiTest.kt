/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * [HaDashboardClient]'s public and internal surface, member by member, against the list checked in next to this test
 * ([SNAPSHOT]): the client is the facade the engine, its islands and its cards build on, and the parts behind it
 * (its WebSocket transport, `HaWsTransport`) move without it changing. A change to the facade fails here until the
 * list says the same, so it is a decision in the diff, never a side effect of a refactor.
 *
 * Read with Java reflection, so a Kotlin `internal` member's module suffix (`heldCount$engine_vitro_debug`) is cut
 * off: the same list holds for every build variant. Each line is a member's kind, owner, name, and generic parameter
 * and return types; synthetic members (default-argument bridges, lambdas) are left out.
 */
class HaDashboardClientApiTest {
    @Test
    fun theFacadeKeepsItsPublicAndInternalMembers() {
        val actual = surface()
        val file = File(RepoFiles.root, SNAPSHOT)
        val expected = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        // The list as it is now, for a deliberate change: copy it over the snapshot.
        File("build/api").apply { mkdirs() }.resolve("HaDashboardClient.api").writeText(actual.joinToString("\n", postfix = "\n"))
        val added = actual - expected.toSet()
        val removed = expected - actual.toSet()
        assertEquals(
            "HaDashboardClient's surface changed (added: $added, removed: $removed). If that is meant, update $SNAPSHOT " +
                "from engines/engine-vitro/build/api/HaDashboardClient.api.",
            expected,
            actual,
        )
    }

    private fun surface(): List<String> {
        val classes = listOf(
            HaDashboardClient::class.java,
            HaDashboardClient.Companion::class.java,
            HaDashboardClient.Listener::class.java,
        )
        return classes.flatMap { c ->
            val owner = c.name.substringAfterLast('.')
            c.declaredConstructors.filter(::visible).map { "constructor $owner(${params(it)})" } +
                c.declaredMethods.filter(::visible).map { "method $owner.${name(it.name)}(${params(it)}): ${it.genericReturnType.typeName}" } +
                c.declaredFields.filter(::visible).map { "field $owner.${name(it.name)}: ${it.genericType.typeName}" }
        }.sorted()
    }

    private fun visible(m: Any): Boolean {
        val (mods, synthetic) = when (m) {
            is Method -> m.modifiers to (m.isSynthetic || m.isBridge)
            is Constructor<*> -> m.modifiers to m.isSynthetic
            is Field -> m.modifiers to m.isSynthetic
            else -> error("unexpected member $m")
        }
        return !synthetic && (Modifier.isPublic(mods) || Modifier.isProtected(mods))
    }

    private fun params(m: Method) = m.genericParameterTypes.joinToString { it.typeName }

    private fun params(c: Constructor<*>) = c.genericParameterTypes.joinToString { it.typeName }

    /** A Kotlin `internal` member's JVM name without its module suffix. */
    private fun name(jvm: String) = jvm.substringBefore('$')

    private companion object {
        const val SNAPSHOT = "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/data/HaDashboardClient.api"
    }
}
