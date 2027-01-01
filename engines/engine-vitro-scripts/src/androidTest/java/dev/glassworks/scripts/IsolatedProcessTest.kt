/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The real process, on a device: what it can't reach, and that the app gets over whatever ends it. */
@RunWith(AndroidJUnit4::class)
class IsolatedProcessTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val home = TestHome(mapOf("light.a" to "on", "light.b" to "off"))
    private val answers = LinkedBlockingQueue<Pair<String, String>>()
    private val link = ScriptConnection(app, ReachService::class.java)
    private var scripts: ScriptProcess? = null

    @After fun close() { scripts?.close(); link.close() }

    private fun start(limits: ScriptLimits = ScriptLimits(hangMs = 1_500)) = ScriptProcess(link, home, limits).also { it.space("test", TEST_SPACE); scripts = it }
    private fun ScriptProcess.add(name: String, script: String) = unit("test", { args(script) }) { a -> answers.put(name to (a.text ?: a.ending.name)) }
    private fun next(n: Int = 1) = List(n) { answers.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("no answer") }.toMap()

    private fun <T> IBinder.ask(code: Int, write: Parcel.() -> Unit = {}, read: Parcel.() -> T): T {
        val data = Parcel.obtain().apply(write)
        val reply = Parcel.obtain()
        try { transact(code, data, reply, 0); return reply.read() } finally { data.recycle(); reply.recycle() }
    }

    @Test fun theProcessHasNoFilesOfTheAppsAndNoNetwork() {
        val mine = File(app.filesDir, "secret").apply { writeText("x") }
        val external = File(app.getExternalFilesDir(null), "secret").apply { writeText("x") }
        // The server answers here, so a refusal there is the process's own.
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            Socket("127.0.0.1", server.localPort).close()
            FileInputStream(mine).close()
            val process = link.open()!!
            val (uid, pid) = process.ask(ReachService.WHO) { readInt() to readInt() }
            assertNotEquals(Process.myUid(), uid)
            assertNotEquals(Process.myPid(), pid)
            val got = linkedMapOf(
                "the app's file" to process.ask(ReachService.READ, { writeString(mine.path) }) { readString() },
                "the app's storage" to process.ask(ReachService.READ, { writeString(external.path) }) { readString() },
                "a new file" to process.ask(ReachService.WRITE, { writeString(File(app.filesDir, "new").path) }) { readString() },
                "a file of its own" to process.ask(ReachService.WRITE, { writeString("/data/local/tmp/scripts-test") }) { readString() },
                "a socket" to process.ask(ReachService.CONNECT, { writeInt(server.localPort) }) { readString() },
            )
            Log.i(TAG, "reach $got")
            for ((what, outcome) in got) assertNotEquals(what, ReachService.DONE, outcome)
        }
    }

    @Test fun scriptsRunThereAndAgainWhenAStateChanges() {
        val s = start()
        s.add("a", "return states['light.a'].state + states['light.a'].attributes.name")
        s.add("zone", "return new Date(1790000000000).getTimezoneOffset() + 0")
        val zone = -java.util.TimeZone.getDefault().getOffset(1_790_000_000_000L) / 60_000
        assertEquals(mapOf("a" to "onLämp 💡", "zone" to "$zone"), next(2))
        home.states["light.a"] = "off"
        s.changed(listOf("light.a", "light.b"))
        assertEquals(mapOf("a" to "offLämp 💡"), next())
        assertNull(answers.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test fun aScriptThatHangsInsideTheEngineIsEndedAndTheOthersGoOn() {
        val s = start()
        s.add("before", "return states['light.a'].state")
        next()
        bound().ask(ReachService.HANG) { }
        val from = SystemClock.elapsedRealtime()
        s.add("caught in it", "return states['light.b'].state")
        assertEquals(mapOf("caught in it" to "off"), next())
        Log.i(TAG, "a hang: an answer after ${SystemClock.elapsedRealtime() - from} ms, of which 1,500 to call it one; ${s.starts} starts")
        assertEquals(2, s.starts)
        home.states["light.a"] = "x"; s.changed(listOf("light.a"))
        assertEquals(mapOf("before" to "x"), next())
    }

    @Test fun aKilledProcessIsReplaced() {
        val s = start()
        s.add("a", "return states['light.a'].state")
        next()
        val process = bound()
        val pid = process.ask(ReachService.WHO) { readInt(); readInt() }
        runCatching { process.ask(ReachService.DIE) { } }
        val from = SystemClock.elapsedRealtime()
        home.states["light.a"] = "x"; s.changed(listOf("light.a"))
        assertEquals(mapOf("a" to "x"), next())
        Log.i(TAG, "a kill: an answer after ${SystemClock.elapsedRealtime() - from} ms")
        assertNotEquals(pid, bound().ask(ReachService.WHO) { readInt(); readInt() })
    }

    @Test fun fullMemoryAndEndlessLoopsAreOver() {
        val s = start(ScriptLimits(runMs = 400, hangMs = 20_000))
        s.add("loop", "for (;;);")
        s.add("memory", "const a = []; for (;;) a.push('x'.repeat(100000) + a.length)")
        s.add("a", "return states['light.a'].state")
        assertEquals(mapOf("loop" to "TIME", "memory" to "MEMORY", "a" to "on"), next(3))
    }

    @Test fun aHomeOfThousandsGoesOverInParts() {
        repeat(5_000) { home.states["sensor.s$it"] = "x".repeat(40) }
        val s = start(ScriptLimits(runMs = 3_000, hangMs = 30_000))
        s.add("all", "return Object.values(states).length")
        val from = SystemClock.elapsedRealtime()
        assertEquals(mapOf("all" to "5002"), next())
        Log.i(TAG, "5,002 states: ${SystemClock.elapsedRealtime() - from} ms")
    }

    @Test fun lettingGoEndsTheProcess() {
        val process = link.open()!!
        val pid = process.ask(ReachService.WHO) { readInt(); readInt() }
        assertTrue(pid > 0)
        val gone = CountDownLatch(1)
        process.linkToDeath({ gone.countDown() }, 0)
        val from = SystemClock.elapsedRealtime()
        link.close()
        assertTrue("it's still there", gone.await(10, TimeUnit.SECONDS))
        Log.i(TAG, "let go: ended after ${SystemClock.elapsedRealtime() - from} ms")
    }

    /** The process the scripts run in now. */
    private fun bound(): IBinder = ScriptConnection::class.java.getDeclaredField("held").apply { isAccessible = true }.get(link)!!
        .let { held -> held.javaClass.getDeclaredMethod("getBinder").apply { isAccessible = true }.invoke(held) as IBinder }

    private companion object { const val TAG = "ScriptsTest" }
}
