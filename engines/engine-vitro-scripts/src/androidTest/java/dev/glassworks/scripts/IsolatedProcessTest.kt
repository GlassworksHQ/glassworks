/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Calendar
import java.util.TimeZone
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
        // Somebody listens, and the app itself gets there, so a refusal is the process's own.
        val here = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0)
        try {
            Os.bind(here, InetAddress.getByName("127.0.0.1"), 0)
            Os.listen(here, 5)
            val port = (Os.getsockname(here) as InetSocketAddress).port
            assertEquals("the app's own", ReachService.DONE, ReachService.connected(port))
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
                "a socket" to process.ask(ReachService.CONNECT, { writeInt(port) }) { readString() },
            )
            Log.i(TAG, "reach $got")
            for ((what, outcome) in got) assertNotEquals(what, ReachService.DONE, outcome)
            // Android's own refusal: this process has no right to a socket of the internet's. Nothing was sent to be refused.
            assertTrue("a socket: ${got["a socket"]}", got["a socket"] in listOf("socket: EACCES", "socket: EPERM", "connect: EACCES", "connect: EPERM"))
        } finally { Os.close(here) }
    }

    @Test fun scriptsRunThereAndAgainWhenAStateChanges() {
        val s = start()
        s.add("a", "return states['light.a'].state + states['light.a'].attributes.name")
        s.add("zone", "return new Date(1790000000000).getTimezoneOffset() + 0")
        val zone = -TimeZone.getDefault().getOffset(1_790_000_000_000L) / 60_000
        assertEquals(mapOf("a" to "onLämp 💡", "zone" to "$zone"), next(2))
        home.states["light.a"] = "off"
        s.changed(listOf("light.a", "light.b"))
        assertEquals(mapOf("a" to "offLämp 💡"), next())
        assertNull(answers.poll(300, TimeUnit.MILLISECONDS))
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

    /** As a page's `Date`: the hour on the card is the device's, also once somebody sets another time zone while the process runs. */
    @Test fun anotherTimeZoneOfTheDeviceIsTheScriptsAtOnce() {
        val was = shell("getprop persist.sys.timezone")
        val script = "const d = new Date(1790000000000); states['light.a'].state; return [d.getTimezoneOffset(), d.getHours(), d.getMinutes()].join()"
        fun said(zone: String) = Calendar.getInstance(TimeZone.getTimeZone(zone)).run {
            timeInMillis = 1_790_000_000_000L
            "${-(get(Calendar.ZONE_OFFSET) + get(Calendar.DST_OFFSET)) / 60_000},${get(Calendar.HOUR_OF_DAY)},${get(Calendar.MINUTE)}"
        }
        val s = start()
        s.add("time", script)
        assertEquals(mapOf("time" to said(was)), next())
        try {
            for (zone in listOf("Asia/Kolkata", "America/New_York")) {
                shell("su 0 setprop persist.sys.timezone $zone")
                assumeTrue("only an emulator lets a test set the time zone", shell("getprop persist.sys.timezone") == zone)
                home.states["light.a"] = zone; s.changed(listOf("light.a"))
                assertEquals(mapOf("time" to said(zone)), next())
            }
            assertEquals("the same process", 1, s.starts)
        } finally { shell("su 0 setprop persist.sys.timezone $was") }
    }

    /** A loop of the engine's own, which never asks whether the time is up. */
    @Test fun scriptsThatHangInsideTheEngineAreOverAtOnceAndTheOthersGoOn() {
        val s = start(ScriptLimits())
        val from = SystemClock.elapsedRealtime()
        s.add("a", "return states['light.a'].state")
        s.add("join", "const a = []; a.length = 4294967295; return a.join('').length")
        s.add("reverse", "const a = []; a.length = 4294967295; a.reverse(); return 1")
        s.add("b", "return states['light.b'].state")
        val got = LinkedHashMap<String, String>()
        val at = ArrayList<Long>()
        repeat(4) { got += next(); at += SystemClock.elapsedRealtime() - from }
        Log.i(TAG, "two hangs: answers after $at ms, in the order ${got.keys}; ${s.starts} starts")
        assertEquals(mapOf("a" to "on", "join" to "CRASHED", "reverse" to "CRASHED", "b" to "off"), got)
        home.states["light.a"] = "x"; s.changed(listOf("light.a"))
        assertEquals(mapOf("a" to "x"), next())
        assertEquals(3, s.starts)
    }

    @Test fun anotherConnectionsEndLeavesThisOneAlone() {
        val other = ScriptConnection(app, ReachService::class.java)
        val s = start()
        s.add("a", "return states['light.a'].state")
        next()
        val pid = bound().ask(ReachService.WHO) { readInt(); readInt() }
        assertEquals("one process for both", pid, other.open()!!.ask(ReachService.WHO) { readInt(); readInt() })
        other.close()
        SystemClock.sleep(700)
        home.states["light.a"] = "x"; s.changed(listOf("light.a"))
        assertEquals(mapOf("a" to "x"), next())
        assertEquals(pid, bound().ask(ReachService.WHO) { readInt(); readInt() })
        assertEquals(1, s.starts)
    }

    /** A page that follows another at once, as after a new sign-in: it doesn't wait for a process, and finds nothing in the one there is. */
    @Test fun aPageAfterAnotherHasTheSameProcessWithNothingInIt() {
        val first = start()
        first.add("a", "return states['light.a'].state")
        next()
        val process = bound()
        val pid = process.ask(ReachService.WHO) { readInt(); readInt() }
        val engine = { process.ask(Wire.SPACE, { writeByteArray("x".toByteArray()); writeByteArray("".toByteArray()) }) { readInt() } }
        assertNotEquals("it has an engine", ScriptBinder.GONE, engine())
        first.close()
        SystemClock.sleep(300)
        assertEquals("its engine is gone, and it isn't", ScriptBinder.GONE, engine())
        val other = ScriptConnection(app, ReachService::class.java)
        val second = ScriptProcess(other, home, ScriptLimits(idleMs = 1_000)).also { it.space("test", TEST_SPACE) }
        val from = SystemClock.elapsedRealtime()
        second.add("b", "return states['light.b'].state")
        assertEquals(mapOf("b" to "off"), next())
        Log.i(TAG, "a page after another: an answer after ${SystemClock.elapsedRealtime() - from} ms")
        val its = bound(other)
        assertEquals(pid, its.ask(ReachService.WHO) { readInt(); readInt() })
        val gone = CountDownLatch(1)
        its.linkToDeath({ gone.countDown() }, 0)
        second.close()
        assertTrue("nobody needs it any more", gone.await(10, TimeUnit.SECONDS))
    }

    /** As after a full memory, or a while without a card: this page's engine is a new one, and the other's end is only the other's. */
    @Test fun openedAgainWhileAnotherStaysItOutlivesThatOne() {
        val other = ScriptConnection(app, ReachService::class.java)
        other.open()!!
        val first = link.open()!!
        val pid = first.ask(ReachService.WHO) { readInt(); readInt() }
        link.close()
        val again = link.open()!!
        assertEquals("the other one kept it", pid, again.ask(ReachService.WHO) { readInt(); readInt() })
        assertNotEquals("an engine of its own", first, again)
        other.close()
        SystemClock.sleep(700)
        assertEquals("still there without the other", pid, again.ask(ReachService.WHO) { readInt(); readInt() })
        link.close()
        val s = start()
        s.add("a", "return states['light.a'].state")
        assertEquals(mapOf("a" to "on"), next())
    }

    /** Cards that hang on one page, each of which ends the process, while another page's run on. */
    @Test fun badCardsOnOnePageAreNoFaultOfAnotherPages() {
        val s = start(ScriptLimits())
        val good = listOf("a", "b").map { n -> s.unit("test", { args("return '$n' + states['light.a'].state") }) { a -> answers.put(n to (a.text ?: a.ending.name)) } }
        next(2)
        val theirs = LinkedBlockingQueue<String>()
        val other = ScriptProcess(ScriptConnection(app, ReachService::class.java), home, ScriptLimits()).also { it.space("test", TEST_SPACE) }
        try {
            repeat(3) { other.unit("test", { args("const a = []; a.length = 4294967295 - $it; return a.join('').length") }) { a -> theirs.put(a.ending.name) } }
            var i = 0
            val end = SystemClock.elapsedRealtime() + 60_000
            while (theirs.size < 3 && SystemClock.elapsedRealtime() < end) {
                home.states["light.a"] = "${++i}"; s.changed(listOf("light.a"))
                assertEquals(mapOf("a" to "a$i", "b" to "b$i"), next(2))
            }
            Log.i(TAG, "three hangs on another page: $i changes meanwhile, ${s.starts} starts here")
            assertEquals(List(3) { "CRASHED" }, theirs.toList())
            for (unit in good) assertEquals(0, unit.aloneAt.size + unit.amongAt.size)
        } finally { other.close() }
    }

    @Test fun aHundredCards() {
        repeat(100) { home.states["sensor.s$it"] = "21.$it" }
        for (n in listOf(20, 100)) {
            val from = SystemClock.elapsedRealtime()
            val s = start()
            repeat(n) { s.add("c$it", "const v = states['sensor.s$it']; const o = [1, 2, 3].map((x) => x * 2).join(' '); return `${'$'}{Number(v.state).toFixed(1)} ${'$'}{o} ${'$'}{v.attributes.name} #$it`") }
            next(n)
            val first = SystemClock.elapsedRealtime() - from
            val (heap, pss) = bound().ask(ReachService.MEMORY) { readLong() to readLong() }
            val again = SystemClock.elapsedRealtime()
            repeat(n) { home.states["sensor.s$it"] = "22.$it" }
            s.changed(List(n) { "sensor.s$it" })
            next(n)
            Log.i(TAG, "$n cards: first answers after $first ms with the process's start, all again after ${SystemClock.elapsedRealtime() - again} ms; its native heap is $heap KB, all of it $pss KB")
            s.close()
            SystemClock.sleep(500)
        }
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
    private fun bound(link: ScriptConnection = this.link): IBinder = ScriptConnection::class.java.getDeclaredField("held").apply { isAccessible = true }.get(link)!!
        .let { held -> held.javaClass.getDeclaredMethod("getBinder").apply { isAccessible = true }.invoke(held) as IBinder }

    private companion object { const val TAG = "ScriptsTest" }
}
