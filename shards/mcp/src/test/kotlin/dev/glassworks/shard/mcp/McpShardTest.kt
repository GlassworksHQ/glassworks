/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import dev.glassworks.shard.Setting
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.testing.FakeShardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Lifecycle, settings, status, diagnostics, and i18n checks for [McpShard]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class McpShardTest {
    private lateinit var manage: FakeManageLoopback
    private lateinit var context: FakeShardContext
    private lateinit var shard: McpShard
    private var address: String? = null
    private var addressChanged: (() -> Unit)? = null

    @Before fun setUp() {
        manage = FakeManageLoopback()
        manage.start()
        context = FakeShardContext(RuntimeEnvironment.getApplication(), "mcp")
        val port = freePort()
        context.prefs.edit().putFloat(McpShard.KEY_PORT, port.toFloat()).commit()
        shard = McpShard(
            bindAddress = InetAddress.getLoopbackAddress(),
            managePort = manage.port,
            bridgeFactory = { p -> ManageApiClient(managePort = p, connectTimeoutMs = 1_000, readTimeoutMs = 1_000) },
            watchAddresses = { _, changed -> addressChanged = changed; { addressChanged = null } },
            lanAddress = { address },
        )
    }

    @After fun tearDown() {
        runCatching { shard.stop() }
        manage.stop()
    }

    @Test fun `start exposes settings status diagnostics and stop cuts listener and sessions immediately`() {
        shard.start(context)
        val port = shard.boundPort
        assertTrue("listening on chosen port", port > 0)
        assertEquals(ShardStatus.State.OK, context.status.current?.state)
        assertEquals("listening", context.diagnostics.current?.summary)
        assertEquals("true", context.diagnostics.current?.fields?.get("listening"))
        assertEquals("0", context.diagnostics.current?.fields?.get("active_sessions"))

        val items = context.settings.current
        assertTrue(items.any { it is Setting.Number && it.key == McpShard.KEY_PORT })
        assertFalse("nobody to disconnect", disconnect())
        assertTrue(items.any { it is Setting.Note && it.text.contains("mcp.securityHint") })

        // Open a real MCP session over loopback.
        val token = manage.enroll("LifecycleAgent", "mcp", setOf("diagnostics"))
        val sessionId = initializeOn(port, token)
        assertEquals("1", context.diagnostics.current?.fields?.get("active_sessions"))

        assertTrue(disconnect())

        // Pressing Disconnect all drops active sessions immediately.
        shard.onEvent(ShardEvent.ButtonPressed(McpShard.KEY_DISCONNECT))
        assertEquals("0", context.diagnostics.current?.fields?.get("active_sessions"))
        assertFalse(disconnect())
        assertTrue("the line says so", context.settings.current.any { it is Setting.Note && it.text == "mcp.sessions(count=0)" })
        assertEquals(404, pingStatusOn(port, token, sessionId))

        // Open a new session, then stop the shard: socket closes immediately and connections fail.
        initializeOn(port, token)
        shard.stop()
        assertEquals(-1, shard.boundPort)
        assertNull(context.status.current)
        assertNull(context.diagnostics.current)
        try {
            Socket(InetAddress.getLoopbackAddress(), port).close() // nosemgrep
            fail("expected listener to be closed immediately on stop()")
        } catch (_: IOException) {
            // Expected: listener is closed.
        }

        // A late SettingChanged event delivered after stop() must NOT rebind the listener.
        val latePort = freePort()
        context.prefs.edit().putFloat(McpShard.KEY_PORT, latePort.toFloat()).commit()
        shard.onEvent(ShardEvent.SettingChanged(McpShard.KEY_PORT))
        assertEquals(-1, shard.boundPort)
        assertNull(context.status.current)
        assertNull(context.diagnostics.current)
    }

    private fun disconnect() = context.settings.current.any { it is Setting.Button && it.key == McpShard.KEY_DISCONNECT }

    @Test fun `the address shown follows the panel's, and nothing is shown after the stop`() {
        fun shown() = context.settings.current.filterIsInstance<Setting.Note>().single { "mcp.endpoint" in it.text }.text
        shard.start(context)
        assertTrue("no network yet: its name", ".local:" in shown())
        address = "192.0.2.30"
        addressChanged!!()
        assertTrue(shown(), "http://192.0.2.30:" in shown())
        assertTrue("192.0.2.30" in shard.ownHosts())
        address = "192.0.2.31"
        addressChanged!!()
        assertTrue("it answers there at once", "192.0.2.31" in shard.ownHosts())
        assertFalse("192.0.2.30" in shard.ownHosts())
        assertTrue(shown(), "http://192.0.2.31:" in shown())
        val late = addressChanged!!
        shard.stop()
        assertNull("it stopped watching", addressChanged)
        late()
        assertNull(context.status.current)
    }

    @Test fun `changing port rebinds listener and reserved manage port reports problem`() {
        shard.start(context)
        val oldPort = shard.boundPort
        val token = manage.enroll("PortAgent", "mcp", setOf("diagnostics"))
        val session = initializeOn(oldPort, token)

        val newPort = freePort()
        assertNotEquals(oldPort, newPort)
        context.prefs.edit().putFloat(McpShard.KEY_PORT, newPort.toFloat()).commit()
        shard.onEvent(ShardEvent.SettingChanged(McpShard.KEY_PORT))

        assertEquals(newPort, shard.boundPort)
        assertEquals(ShardStatus.State.OK, context.status.current?.state)
        // Old session was dropped on rebind.
        assertEquals(404, pingStatusOn(newPort, token, session))

        // Setting port to Manage's own port refuses to bind and reports PROBLEM cleanly.
        context.prefs.edit().putFloat(McpShard.KEY_PORT, manage.port.toFloat()).commit()
        shard.onEvent(ShardEvent.SettingChanged(McpShard.KEY_PORT))
        assertEquals(-1, shard.boundPort)
        assertEquals(ShardStatus.State.PROBLEM, context.status.current?.state)
        assertEquals("port_reserved", context.diagnostics.current?.summary)
    }

    @Test fun `every English word key is used and every used key exists`() {
        val used = File("src/main/kotlin").walk()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { Regex("\"(mcp\\.[A-Za-z0-9.]+)\"").findAll(it.readText()).map { m -> m.groupValues[1] } }
            .toSet()
        val defined = JSONObject(File("src/main/shard/words/en.json").readText()).keys().asSequence().toSet()
        assertEquals(defined, used)
    }

    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort } // nosemgrep

    private fun initializeOn(port: Int, token: String): String {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", "initialize")
            .put("params", JSONObject().put("protocolVersion", "2025-06-18"))
            .toString()
        val (status, headers) = postRaw(port, token, null, body)
        assertEquals(200, status)
        return headers["mcp-session-id"]!!
    }

    private fun pingStatusOn(port: Int, token: String, sessionId: String): Int {
        val body = JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "ping").toString()
        return postRaw(port, token, sessionId, body).first
    }

    private fun postRaw(port: Int, token: String, sessionId: String?, body: String): Pair<Int, Map<String, String>> {
        val bytes = body.toByteArray(Charsets.UTF_8)
        Socket(InetAddress.getLoopbackAddress(), port).use { sock -> // nosemgrep
            sock.soTimeout = 3_000
            val req = buildString {
                append("POST /mcp HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Authorization: Bearer $token\r\n")
                if (sessionId != null) append("MCP-Session-Id: $sessionId\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                append("Connection: close\r\n\r\n")
            }
            val out = sock.getOutputStream()
            out.write(req.toByteArray(Charsets.ISO_8859_1))
            out.write(bytes)
            out.flush()
            val text = sock.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            val headerPart = text.substringBefore("\r\n\r\n")
            val lines = headerPart.split("\r\n")
            val status = lines[0].split(' ')[1].toInt()
            val headers = lines.drop(1).mapNotNull { line ->
                val c = line.indexOf(':')
                if (c > 0) line.substring(0, c).trim().lowercase() to line.substring(c + 1).trim() else null
            }.toMap()
            return status to headers
        }
    }
}
