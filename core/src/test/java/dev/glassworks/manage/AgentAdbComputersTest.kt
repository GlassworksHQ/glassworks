/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.manage.NetworkAdb.Duration
import dev.glassworks.manage.NetworkAdb.Outcome
import dev.glassworks.manage.NetworkAdb.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections

/** Network ADB protocol and state parsing in [AgentAdbComputers]. */
class AgentAdbComputersTest {
    private val root = Files.createTempDirectory("agent-adb-net").toFile()
    private val pub = File(root, "pub").apply { mkdirs() }
    private val request = File(root, "files/adb/request")
    private val events = Collections.synchronizedList(ArrayList<String>())
    private var nowMs = 1_800_000_000_000L
    private var upSec = 100L
    private var netProp = "off"

    @Volatile private var answer: ((String, String?) -> String)? = { op, arg ->
        when (op) {
            "net-on" -> "ok enabled 5556 $arg"
            "net-off" -> "ok disabled"
            else -> "error unknown request"
        }
    }
    @Volatile private var running = true
    private val requests = Collections.synchronizedList(ArrayList<String>())
    private val agent = Thread {
        while (running) {
            if (request.isFile && answer != null) {
                val parts = request.readText().trim().split(' ', limit = 3)
                request.delete()
                val id = parts[0]
                val op = parts[1]
                val arg = parts.getOrNull(2)
                requests += if (arg != null) "$op $arg" else op
                File(pub, "adb-result").writeText("$id ${answer!!(op, arg)}\n")
            }
            Thread.sleep(5)
        }
    }.apply { isDaemon = true; start() }

    private val computers = AgentAdbComputers(
        pub = pub,
        request = request,
        notes = File(root, "manage/adb-notes.json"),
        event = { events += it },
        clock = { nowMs },
        answerMs = 2_000L,
        pollMs = 10L,
        authStatus = { "on" },
        agentStatus = { "ok" },
        netStatus = { netProp },
        uptimeSec = { upSec },
    )

    @After fun tearDown() {
        running = false
        agent.join(1_000)
        root.deleteRecursively()
    }

    @Test fun `state requires both this boot's network status prop and root-owned adb-net file`() {
        File(pub, "adb-net").writeText("on 5556 forever 0 0\n")
        netProp = ""
        assertEquals("stale file from previous boot or old agent must report Unsupported", State.Unsupported, computers.state())

        netProp = "off"
        File(pub, "adb-net").delete()
        assertEquals("missing file reports Unsupported", State.Unsupported, computers.state())

        File(pub, "adb-net").writeText("off 0 none 0 0\n")
        assertEquals(State.Off, computers.state())
    }

    @Test fun `state parses blocked, forever, and timed monotonic countdown`() {
        File(pub, "adb-net").writeText("blocked 0 none 0 0 ro.adb.secure is not 1\n")
        netProp = "blocked: ro.adb.secure is not 1"
        assertEquals(State.Blocked("ro.adb.secure is not 1"), computers.state())

        File(pub, "adb-net").writeText("on 5556 forever 0 0\n")
        netProp = "on 5556 forever"
        assertEquals(State.Active(5556, remainingSec = null, expiresEpochMs = null), computers.state())

        File(pub, "adb-net").writeText("on 5556 timed 1900 1800001800\n")
        netProp = "on 5556 until 1800001800"
        upSec = 400L
        assertEquals(State.Active(5556, remainingSec = 1500L, expiresEpochMs = 1_800_001_800_000L), computers.state())

        // Once monotonic uptime reaches deadline, state flips to Off immediately even before the next agent loop.
        upSec = 1900L
        assertEquals(State.Off, computers.state())
    }

    /** The agent leaves out a name it can't show and publishes the key alone (glassworks_agent_lib.sh, adb_line). */
    @Test fun `keys published without a name are listed and can ask`() {
        fun key(seed: Int) = java.util.Base64.getEncoder().encodeToString(
            kotlin.random.Random(seed).nextBytes(524).also { it[0] = 64; it[1] = 0; it[2] = 0; it[3] = 0 })
        val (a, b, c) = listOf(AdbKey.parse(key(1))!!, AdbKey.parse(key(2) + " ana@laptop")!!, AdbKey.parse(key(3))!!)
        File(pub, "adb-keys").writeText("installer ${a.fingerprint} ${a.base64}\nadded ${b.fingerprint} ${b.base64} ana@laptop\n")
        assertEquals(listOf(a to null, b to "ana@laptop"), computers.list().map { it.key to it.key.name })
        File(pub, "adb-asking").writeText("${nowMs / 1000} ${c.fingerprint} ${c.base64}\n")
        assertEquals(c, computers.asking())
    }

    @Test fun `enable sends exact seconds for all 5 durations and logs admin username and duration`() {
        for (d in Duration.entries) {
            assertEquals(Outcome.ENABLED, computers.enable(d, "Alex"))
            assertTrue(events.last().contains("Alex enabled Network ADB on port 5556 (${d.label})"))
        }
        assertEquals(
            listOf("net-on 1800", "net-on 3600", "net-on 28800", "net-on 86400", "net-on 0"),
            requests.toList(),
        )
    }

    @Test fun `disable sends net-off and logs admin username`() {
        assertEquals(Outcome.DISABLED, computers.disable("Alex"))
        assertEquals(listOf("net-off"), requests.toList())
        assertEquals("Alex disabled Network ADB", events.last())
    }

    @Test fun `agent refusals and timeouts map to explicit outcomes`() {
        answer = { _, _ -> "error insecure: ro.adb.secure is not 1" }
        assertEquals(Outcome.INSECURE, computers.enable(Duration.MIN_30, "Alex"))

        answer = { _, _ -> "error not a fingerprint" }
        assertEquals(Outcome.UNSUPPORTED, computers.enable(Duration.MIN_30, "Alex"))

        answer = { _, _ -> "error couldn't open network adb port" }
        assertEquals(Outcome.FAILED, computers.enable(Duration.MIN_30, "Alex"))

        answer = null
        val fast = AgentAdbComputers(
            pub = pub, request = request, notes = File(root, "notes2.json"), event = { events += it },
            answerMs = 80L, pollMs = 10L, netStatus = { "off" }, uptimeSec = { upSec },
        )
        assertEquals(Outcome.NO_ANSWER, fast.enable(Duration.HR_1, "Alex"))
        assertEquals(Outcome.NO_ANSWER, fast.disable("Alex"))
    }
}
