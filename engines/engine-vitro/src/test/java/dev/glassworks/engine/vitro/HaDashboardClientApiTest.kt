/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import com.sun.net.httpserver.HttpServer
import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.BubbleModules
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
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
 * and return types; synthetic members (default-argument bridges, lambdas) are left out. The list can't see which
 * constructor parameters have defaults, nor their values: [theConstructorDefaultsStay] holds those.
 */
class HaDashboardClientApiTest {
    @Test
    fun theFacadeKeepsItsPublicAndInternalMembers() {
        val actual = surface()
        val file = File(RepoFiles.root, SNAPSHOT)
        val expected = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        if (actual == expected) return
        // The list as it is now, for a deliberate change: written only when it differs, to copy over the snapshot.
        val now = File.createTempFile("HaDashboardClient", ".api").apply { writeText(actual.joinToString("\n", postfix = "\n")) }
        val added = actual - expected.toSet()
        val removed = expected - actual.toSet()
        assertEquals(
            "HaDashboardClient's surface changed (added: $added, removed: $removed). If that is meant, update $SNAPSHOT " +
                "from $now (keep its header comment).",
            expected,
            actual,
        )
    }

    /**
     * The constructor's defaults, which the snapshot can't see. That each parameter below has one is checked by the
     * compiler (the client is built with the required ones alone); their values are read back from the client and its
     * transport. The two function defaults are checked by what they do: `connect` opens a real WebSocket upgrade to
     * `/api/websocket` (connectLongLived), and `fileProbe` answers as BubbleModules.probe does.
     */
    @Test
    fun theConstructorDefaultsStay() {
        val c = HaDashboardClient(
            haBase = "http://192.0.2.10:8123",
            tokenProvider = { _, done -> done(HaToken.SignedOut("not signed in")) },
            store = EntityStore(),
            listener = object : HaDashboardClient.Listener {},
        )
        try {
            val transport = field(c, "transport")!!
            assertEquals(HaDashboardClient.AUTH_TIMEOUT_MS, field(transport, "authTimeoutMs"))
            assertEquals(HaDashboardClient.TOKEN_WAIT_MS, field(transport, "tokenWaitMs"))
            assertEquals(HaDashboardClient.KEEP_ALIVE_MS, field(transport, "keepAliveMs"))
            assertEquals(HaDashboardClient.PONG_TIMEOUT_MS, field(transport, "pongTimeoutMs"))
            assertNull("no scheduler: the client's own timer", field(transport, "scheduler"))
            assertSame(HaDashboardClient.CONFIG_RETRY_MS, field(c, "configRetryMs"))
            // The values the defaults stand for.
            assertEquals(20_000L, HaDashboardClient.AUTH_TIMEOUT_MS)
            assertEquals(45_000L, HaDashboardClient.TOKEN_WAIT_MS)
            assertEquals(30_000L, HaDashboardClient.KEEP_ALIVE_MS)
            assertEquals(10_000L, HaDashboardClient.PONG_TIMEOUT_MS)
            assertEquals(20_000, HaDashboardClient.UPGRADE_TIMEOUT_MS)
            assertArrayEquals(longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L), HaDashboardClient.CONFIG_RETRY_MS)

            @Suppress("UNCHECKED_CAST")
            val connect = field(transport, "connect") as (String) -> HaSocket
            @Suppress("UNCHECKED_CAST")
            val fileProbe = field(c, "fileProbe") as (String) -> BubbleModules.FileProbe?
            withLocalServer { base, requests ->
                // A real WebSocket upgrade over TCP; the server refuses it, so the connect fails.
                try {
                    connect(base.replace("http://", "ws://") + "/api/websocket").close()
                    fail("the upgrade was refused, but connect returned a socket")
                } catch (_: IOException) {
                }
                val upgrade = requests.single { it.first == "/api/websocket" }
                assertEquals("websocket", upgrade.second?.lowercase())
                // The legacy Bubble file, read as BubbleModules.probe reads it.
                val probed = fileProbe("$base/local/file.yaml")
                assertEquals(BubbleModules.FileProbe(200, "modules:"), probed)
                assertEquals(BubbleModules.probe("$base/local/file.yaml"), probed)
            }
        } finally {
            c.close()
        }
    }

    /** A local HTTP server: `/api/websocket` refused (400), anything else a YAML body; [block] gets its base URL and each request's path and Upgrade header. */
    private fun withLocalServer(block: (base: String, requests: List<Pair<String, String?>>) -> Unit) {
        val requests = CopyOnWriteArrayList<Pair<String, String?>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += ex.requestURI.path to ex.requestHeaders.getFirst("Upgrade")
            val body = if (ex.requestURI.path == "/api/websocket") ByteArray(0) else "modules:\n  x: {}\n".toByteArray()
            ex.sendResponseHeaders(if (body.isEmpty()) 400 else 200, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
            ex.close()
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}", requests)
        } finally {
            server.stop(0)
        }
    }

    private fun field(o: Any, name: String): Any? = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)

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
