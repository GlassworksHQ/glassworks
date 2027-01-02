/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dev.glassworks.VitroSentinel
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.platform.PlatformApi
import dev.glassworks.screen.ScreenPolicy
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The shard sentinel, each path: a crash traced to one shard, a native crash named by its tombstone, and the rest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardSentinelTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("sentinel-test", Context.MODE_PRIVATE)
    private val turnedOff = ArrayList<String>()
    private var now = 1_000L
    private var wall = 1_700_000_000_000L
    private var boot: String? = "count:7"
    private var pid = 100
    private val exits = HashMap<Int, PlatformApi.ProcessExit>()
    private val tombstones = HashMap<Int, ByteArray>()
    private var updated = 0L

    private fun sentinel() = ShardSentinel(
        prefs, turnOff = { turnedOff += it }, clock = { now }, wallClock = { wall }, boot = { boot }, pid = { pid },
        exitOf = { exits[it] }, tombstoneOf = { tombstones[it] }, updatedAt = { updated },
    )

    /** The next process: a new pid, a little later. */
    private fun nextProcess(exit: Int? = null) {
        exit?.let { exits[pid] = PlatformApi.ProcessExit(it, null, wall + 1_000) }
        ShardSentinel.events = ShardSentinel.Events()
        pid++
        now += 10_000
        wall += 10_000
    }

    private val previous = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun firstProcess() {
        ShardSentinel.events = ShardSentinel.Events()
    }

    @After fun restoreHandler() {
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }

    /** As in both hosts, with the browser engine (no Vitro sentinel). */
    private fun launch(ids: Set<String> = setOf("a")) {
        val s = sentinel()
        assertEquals(ids, s.start(ids))
        s.install(Handler(Looper.getMainLooper()))
    }

    private fun end(reason: Int) = nextProcess(reason.takeIf { RuntimeEnvironment.getApiLevel() >= 30 })

    @Test @Config(sdk = [27, 29, 30, 34])
    fun tenOwnRestartsNeverPauseShards() {
        for (reason in listOf(ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_SIGNALED)) {
            repeat(10) {
                launch()
                VitroSentinel.restarting()
                end(reason)
            }
            launch()
            assertEquals(0, prefs.getInt("strikes", 0))
            prefs.edit().clear().commit()
        }
    }

    @Test @Config(sdk = [27, 29, 30, 34])
    fun turningOnTwoShardsOneAfterTheOther() {
        val enabled = mutableSetOf("a")
        for (id in listOf("b", "c")) {
            launch(enabled.toSet())
            enabled.add(id)
            VitroSentinel.restarting()
            end(ApplicationExitInfo.REASON_SIGNALED)
        }
        launch(enabled)
        assertTrue(turnedOff.isEmpty())
    }

    @Test @Config(sdk = [27, 29, 30, 34])
    fun appUpdateThenOurOwnRestartLeavesNoStrike() {
        launch()
        end(ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        updated = wall
        launch()
        VitroSentinel.restarting()
        end(ApplicationExitInfo.REASON_SIGNALED)
        launch()
        assertEquals(0, prefs.getInt("strikes", 0))
    }

    @Test @Config(sdk = [27, 29, 30, 34])
    fun tenDeliberateRestartsFromSetupNeverPauseShards() {
        repeat(10) {
            launch()
            VitroSentinel.setupShown()
            VitroSentinel.restarting()
            end(ApplicationExitInfo.REASON_SIGNALED)
        }
        launch()
    }

    @Test @Config(sdk = [27, 29])
    fun fiveUnexplainedEndsDuringSetupPauseShards() {
        repeat(5) {
            launch()
            VitroSentinel.setupShown()
            nextProcess()
        }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_START, sentinel().paused)
    }

    @Test fun aReportedNativeCrashAndAnAnrDuringSetupPauseShards() {
        for (reason in listOf(ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)) {
            VitroSentinel.setupShown() // the setup screen can precede the service
            launch()
            nextProcess(reason)
        }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_ANR, sentinel().paused)
    }

    @Test @Config(sdk = [27, 29, 30, 34])
    fun twoForceStopsAfterDrawingThePage() {
        repeat(2) {
            launch()
            VitroSentinel.pageDrawn()
            end(ApplicationExitInfo.REASON_USER_REQUESTED)
        }
        launch()
    }

    private fun unknownEndsPauseOnLast(vararg drawn: Boolean) {
        for (pageDrawn in drawn) {
            launch()
            if (pageDrawn) VitroSentinel.pageDrawn()
            nextProcess()
        }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_START, sentinel().paused)
    }

    @Test @Config(sdk = [27, 29])
    fun earlyThenDrawnThenEarlyPauses() = unknownEndsPauseOnLast(false, true, false)

    @Test @Config(sdk = [27, 29])
    fun drawnThenEarlyThenDrawnThenEarlyPauses() = unknownEndsPauseOnLast(true, false, true, false)

    @Test fun fiveDrawnEndsPause() = unknownEndsPauseOnLast(true, true, true, true, true)

    @Test fun anEarlyEndCountsTowardFiveToo() = unknownEndsPauseOnLast(false, true, true, true, true)

    @Test fun theFifthEndCanBeTheFirstEarlyOne() = unknownEndsPauseOnLast(true, true, true, true, false)

    @Test @Config(sdk = [27, 29, 30, 34])
    fun setupBetweenTwoFailedStartsDoesNotEraseTheFirst() {
        launch()
        nextProcess()
        launch()
        VitroSentinel.setupShown()
        nextProcess()
        unknownEndsPauseOnLast(false)
    }

    @Test @Config(sdk = [27, 29, 30, 34])
    fun ourRestartBetweenTwoFailedStartsDoesNotEraseTheFirst() {
        launch()
        nextProcess()
        launch()
        VitroSentinel.restarting()
        end(ApplicationExitInfo.REASON_EXIT_SELF)
        unknownEndsPauseOnLast(false)
    }

    @Test fun setupUpForTheWindowClearsBothCounts() {
        launch()
        nextProcess()
        repeat(3) { launch(); VitroSentinel.pageDrawn(); nextProcess() }
        launch()
        VitroSentinel.setupShown()
        now += VitroSentinel.WINDOW_MS
        VitroSentinel.checkStable()
        nextProcess()
        launch()
        nextProcess()
        launch()
        VitroSentinel.pageDrawn()
        nextProcess()
        launch()
    }

    @Test fun aKnownSystemStopDuringSetupStillClearsTheCount() {
        launch()
        nextProcess()
        launch()
        VitroSentinel.setupShown()
        nextProcess(ApplicationExitInfo.REASON_USER_REQUESTED)
        launch()
        nextProcess()
        launch()
    }

    @Test fun aFailedSaveKeepsTheNoticeAndRetriesOnlyTheShardThatFailed() {
        val ids = setOf("a", "b")
        val tried = mutableListOf<String>()
        prefs.edit().putString("paused", "start").putString("off.a", "start").putString("off.b", "start").commit()
        sentinel().recoverOnce(ids) { tried.add(it); it == "a" }
        assertNull(sentinel().offBecause("a"))
        assertEquals("start", sentinel().offBecause("b"))
        assertEquals("start", sentinel().paused)
        // A new unexplained pause of a must stick, however long saving b takes.
        prefs.edit().putString("off.a", "start").commit()
        sentinel().recoverOnce(ids) { tried.add(it); true }
        assertEquals(listOf("a", "b", "b"), tried)
        assertEquals("start", sentinel().offBecause("a"))
        assertNull(sentinel().offBecause("b"))
        assertEquals("start", sentinel().paused)
        sentinel().recoverOnce(ids) { error("already recovered") }
    }

    @Test fun aRetryThatSavesTheLastSwitchClearsThePauseNotice() {
        prefs.edit().putString("paused", "start").putString("off.a", "start").commit()
        sentinel().recoverOnce(setOf("a")) { false }
        assertEquals("start", sentinel().paused)
        sentinel().recoverOnce(setOf("a")) { true }
        assertNull(sentinel().offBecause("a"))
        assertNull(sentinel().paused)
    }

    @Test fun twoUnknownEndsBeforeDrawingStillPauseTheShards() {
        repeat(2) { launch(); nextProcess() }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_START, sentinel().paused)
    }

    @Test fun aBoundedTestHoldEvenWithoutADashboardDoesNotCount() {
        val app = RuntimeEnvironment.getApplication()
        Settings.Global.putString(app.contentResolver, "boot_count", "7")
        fun screen() = ScreenPolicy(null, null, Application::class.java, { error("unused") }, "test", "test")
        launch()
        screen().applyTestHoldExtra(app, Intent().putExtra("test_hold", true).putExtra("test_hold_s", 30))
        repeat(6) {
            nextProcess()
            // A new screen policy resumes the same bounded hold, before the service loads the shards.
            val next = screen()
            next.applyTestHoldExtra(app, Intent().putExtra("test_dashboard", ""))
            assertTrue(next.testHeld)
            launch()
        }
        screen().testHold(app, 0)
        nextProcess()
        launch()
        assertEquals(0, prefs.getInt("strikes", 0))
        nextProcess()
        launch()
        nextProcess()
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
    }

    @Test @Config(sdk = [27, 29])
    fun twoUnexplainedEndsWithSetupShownBeforeTheServiceLoadsShardsDoNotPauseThem() {
        repeat(2) {
            VitroSentinel.setupShown()
            launch()
            nextProcess()
        }
        launch()
    }

    @Test fun evenAfterSetupACrashTracedToAShardTurnsItOff() {
        VitroSentinel.setupShown()
        launch(setOf("a", "b"))
        tombstones[pid] = tombstone(1, mapOf(1 to listOf(shardLib("a"))))
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(setOf("b"), sentinel().start(setOf("a", "b")))
        assertEquals(listOf("a"), turnedOff)
    }

    @Test fun clockJumpForwardInsideWindowStillCountsAndOutsideWindowClearsStrikes() {
        // 1) NTP jump forward inside the 60 s window must not mark a crashing start as stable.
        wall = 100_000L
        updated = 1_780_000_000_000L
        repeat(2) {
            launch()
            wall += 1_780_000_000_000L
            nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_NATIVE, sentinel().paused)

        // 2) Healthy start past the window across an NTP jump clears strikes.
        prefs.edit().clear().commit()
        wall = 100_000L
        launch()
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        launch()
        wall += 1_780_000_000_000L
        exits[pid] = PlatformApi.ProcessExit(ApplicationExitInfo.REASON_CRASH_NATIVE, null, wall + VitroSentinel.WINDOW_MS + 5_000L)
        now += VitroSentinel.WINDOW_MS + 10_000L
        wall += VitroSentinel.WINDOW_MS + 10_000L
        nextProcess()
        assertEquals(setOf("a"), sentinel().start(setOf("a")))
        assertEquals(0, prefs.getInt("strikes", 0))
    }

    @Test fun clockJumpBackwardStillMatchesLowMemoryAndShardTombstone() {
        // LOW_MEMORY across a backward clock jump is recognized and not counted.
        launch()
        wall -= 3_600_000L
        nextProcess(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertEquals(setOf("a"), sentinel().start(setOf("a")))
        assertEquals(0, prefs.getInt("strikes", 0))

        // Native crash across a backward clock jump still matches the exit and attributes the shard.
        launch(setOf("a", "b"))
        wall -= 3_600_000L
        tombstones[pid] = tombstone(1, mapOf(1 to listOf(shardLib("a"))))
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(setOf("b"), sentinel().start(setOf("a", "b")))
        assertEquals(listOf("a"), turnedOff)
    }

    @Test fun aShardJavaCrashDoesNotChargeVitroSentinel() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
        val kiosk = dev.glassworks.KioskPrefs(app).apply { vitroEnabled = true }
        val main = Handler(Looper.getMainLooper())
        try {
            repeat(2) {
                Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
                val vitro = VitroSentinel(kiosk, clock = { now }, wallClock = { wall }, boot = { boot }, pid = { pid }, exitOf = { exits[it] }, updatedAt = { updated })
                assertTrue(vitro.start())
                vitro.install(main, watchFreezes = false)
                VitroSentinel.watchForTest(vitro)

                val s = sentinel()
                s.trackPackage("com.example.b.", "b")
                s.start(setOf("a", "b"))
                s.install(main)

                val shardError = RuntimeException("boom").apply {
                    stackTrace = arrayOf(StackTraceElement("com.example.b.Doorbell", "ring", "D.kt", 1))
                }
                Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), shardError)
                nextProcess(ApplicationExitInfo.REASON_CRASH)
                assertEquals("shard b blamed", setOf("a"), sentinel().start(setOf("a", "b")))
                nextProcess()
            }
            val after = VitroSentinel(kiosk, clock = { now }, wallClock = { wall }, boot = { boot }, pid = { pid }, exitOf = { exits[it] }, updatedAt = { updated })
            assertTrue("Vitro stays enabled after shard crashes", after.start())
            assertTrue("Vitro stays enabled after shard crashes", kiosk.vitroEnabled)
            assertEquals("no Vitro strikes from shard crashes", 0, kiosk.vitroCrashStrikes)
        } finally {
            VitroSentinel.watchForTest(null)
        }
    }

    @Test fun aKnownLateExitBreaksAStreakEvenIfTheStabilityCallbackWasDelayed() {
        repeat(2) {
            launch()
            exits[pid] = PlatformApi.ProcessExit(ApplicationExitInfo.REASON_CRASH_NATIVE, null, wall + VitroSentinel.WINDOW_MS + 1)
            now += VitroSentinel.WINDOW_MS
            wall += VitroSentinel.WINDOW_MS
            nextProcess()
        }
        launch()
    }

    @Test fun aFrameRebootCanResetUptimeBeforeAndroidReportsTheBootCount() {
        boot = null
        now = 90_000
        launch()
        nextProcess()
        now = 5_000
        launch()
        nextProcess()
        launch()
    }

    @Test fun packageReplacementAndExitZeroAreStopsButAnUnexplainedSignalStillCounts() {
        for (reason in listOf(ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_EXIT_SELF)) {
            launch()
            nextProcess(reason)
        }
        repeat(2) {
            launch()
            nextProcess(ApplicationExitInfo.REASON_SIGNALED)
        }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
    }

    @Test fun aWrongWallClockAtBootDoesNotHideARealCrashLoop() {
        updated = wall + 86_400_000
        repeat(2) { launch(); nextProcess() }
        assertEquals(emptySet<String>(), sentinel().start(setOf("a")))
    }

    @Test fun `a Java crash in one shard's code turns only that shard off`() {
        val s = sentinel()
        assertEquals(setOf("a", "b"), s.start(setOf("a", "b")))
        // The handler runs before the app dies.
        val error = RuntimeException("boom").apply { stackTrace = arrayOf(StackTraceElement("com.example.b.Doorbell", "ring", "D.kt", 1)) }
        val traced = ShardSentinel.shardIn(error) { if (it.startsWith("com.example.b.")) "b" else null }
        assertEquals("b", traced)
        // As onCrash would, with the owner found.
        prefs.edit().putString("crashed", "b").commit()
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        assertEquals(setOf("a"), sentinel().start(setOf("a", "b")))
        assertEquals(listOf("b"), turnedOff)
        assertNull(sentinel().paused)
        assertEquals("b's row says why it's off", ShardSentinel.PAUSE_CRASH, sentinel().offBecause("b"))
        assertNull(sentinel().offBecause("a"))
    }

    @Test fun `onCrash records the shard whose loader runs the crashing code, before the process ends`() {
        val s = sentinel()
        s.start(setOf("a"))
        // With an owner function that knows the class.
        val field = ShardSentinel::class.java.getDeclaredField("owners").apply { isAccessible = true }
        field.set(s, { name: String -> if (name == "com.example.a.Main") "a" else null })
        val crash = IllegalStateException("x").apply { stackTrace = arrayOf(StackTraceElement("com.example.a.Main", "f", "M.kt", 2)) }
        assertTrue(s.onCrash(crash))
        assertEquals("a", prefs.getString("crashed", null))
    }

    /** Not saved, the shard isn't off at the next start: then the crash has to count against Vitro, or nothing ends the loop. */
    @Test fun `a shard's crash that can't be saved isn't taken for one`() {
        val full = object : android.content.SharedPreferences by prefs {
            override fun edit() = object : android.content.SharedPreferences.Editor by prefs.edit() {
                override fun putString(key: String?, value: String?) = this
                override fun commit() = false
            }
        }
        val s = ShardSentinel(full, turnOff = { turnedOff += it }, clock = { now }, wallClock = { wall }, boot = { boot }, pid = { pid },
            exitOf = { null }, tombstoneOf = { null }, updatedAt = { updated })
        ShardSentinel::class.java.getDeclaredField("owners").apply { isAccessible = true }.set(s, { _: String -> "a" })
        assertFalse(s.onCrash(IllegalStateException("x").apply { stackTrace = arrayOf(StackTraceElement("com.example.a.Main", "f", "M.kt", 2)) }))
    }

    /** A tombstone as Android 12 writes one (tombstone.proto): the crashing [tid], its threads' backtraces, the maps. */
    private fun tombstone(tid: Int, threads: Map<Int, List<String>>, mapped: List<String> = emptyList()): ByteArray {
        val w = ProtoWriter().uint32(6, tid)
        for ((id, files) in threads) {
            val thread = ProtoWriter().uint32(1, id)
            for (f in files) thread.message(4, ProtoWriter().uint32(1, 16).string(6, f))
            w.message(16, ProtoWriter().uint32(1, id).message(2, thread))
        }
        for (m in mapped) w.message(17, ProtoWriter().string(5, m))
        return w.toByteArray()
    }

    private fun shardLib(id: String) = "/data/user/0/dev.glassworks.s1/files/shards/$id/1.0.0-ab12/lib/arm64-v8a/lib$id.so"

    @Test fun `a native crash in one shard's library turns only that one off`() {
        sentinel().start(setOf("a", "b"))
        // b is loaded too, and has a thread of its own: neither makes it the culprit.
        tombstones[pid] = tombstone(
            tid = 42,
            threads = mapOf(7 to listOf(shardLib("b")), 42 to listOf("/apex/com.android.runtime/lib64/bionic/libc.so", shardLib("a"))),
            mapped = listOf(shardLib("a"), shardLib("b")),
        )
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(setOf("b"), sentinel().start(setOf("a", "b")))
        assertEquals(listOf("a"), turnedOff)
        assertEquals(ShardSentinel.PAUSE_NATIVE, sentinel().offBecause("a"))
    }

    @Test fun `a shard library that's only loaded, or only in another thread, isn't blamed`() {
        sentinel().start(setOf("a"))
        tombstones[pid] = tombstone(tid = 42, threads = mapOf(7 to listOf(shardLib("a")), 42 to listOf("/system/lib64/libwebrtc.so")), mapped = listOf(shardLib("a")))
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals("a strike, not a's", setOf("a"), sentinel().start(setOf("a")))
        assertEquals(emptyList<String>(), turnedOff)
        assertNull(ShardSentinel.shardNamedIn("not a protobuf".toByteArray(), setOf("a")))
    }

    @Test fun `the topmost shard frame of the crashing thread is the one blamed`() {
        // a's library calls into b's, which crashes: b is where it happened.
        val t = tombstone(tid = 9, threads = mapOf(9 to listOf("/system/lib64/libc.so", shardLib("b"), shardLib("a"))))
        assertEquals("b", ShardSentinel.shardNamedIn(t, setOf("a", "b")))
    }

    @Test fun `crashes no shard can be named for count against every shard, and the second turns them all off`() {
        sentinel().start(setOf("a", "b"))
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE) // no tombstone: below Android 12, or none kept
        assertEquals("one strike turns nothing off", setOf("a", "b"), sentinel().start(setOf("a", "b")))
        assertEquals(emptyList<String>(), turnedOff)
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        assertEquals(emptySet<String>(), sentinel().start(setOf("a", "b")))
        assertEquals(setOf("a", "b"), turnedOff.toSet())
        assertEquals(ShardSentinel.PAUSE_CRASH, sentinel().paused)
        assertEquals(ShardSentinel.PAUSE_CRASH, sentinel().offBecause("a"))
        // Turned back on one at a time: the notice stays until the last is.
        sentinel().forget("a")
        assertNull(sentinel().offBecause("a"))
        assertEquals(ShardSentinel.PAUSE_CRASH, sentinel().paused)
        sentinel().forget("b")
        assertNull(sentinel().paused)
    }

    @Test fun `the pause notice stays at the next start while a shard it paused is still off`() {
        sentinel().start(setOf("a", "b"))
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        sentinel().start(setOf("a", "b"))
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        sentinel().start(setOf("a", "b"))
        assertEquals(ShardSentinel.PAUSE_CRASH, sentinel().paused)
        // a is turned back on; b stays off. The next start runs a, and the notice still speaks for b.
        sentinel().forget("a")
        nextProcess()
        assertEquals(setOf("a"), sentinel().start(setOf("a")))
        assertEquals(ShardSentinel.PAUSE_CRASH, sentinel().paused)
        sentinel().forget("b")
        assertNull(sentinel().paused)
    }

    @Test fun `a start that stays up through the window clears the strikes`() {
        sentinel().start(setOf("a"))
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        val s = sentinel()
        s.start(setOf("a"))
        now += VitroSentinel.WINDOW_MS
        s.onStable()
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        // The crash after a stable start doesn't count, and the strike before it was cleared.
        assertEquals(setOf("a"), sentinel().start(setOf("a")))
        nextProcess(ApplicationExitInfo.REASON_CRASH)
        assertEquals("one strike again, not two", setOf("a"), sentinel().start(setOf("a")))
        assertEquals(emptyList<String>(), turnedOff)
    }

    @Test fun `a reboot, an update, low memory or a stop never count`() {
        for (case in listOf("reboot", "update", "memory", "stopped")) {
            prefs.edit().clear().commit()
            sentinel().start(setOf("a"))
            when (case) {
                "reboot" -> { nextProcess(); boot = "count:8" }
                "update" -> { nextProcess(); updated = wall }
                "memory" -> nextProcess(ApplicationExitInfo.REASON_LOW_MEMORY)
                "stopped" -> nextProcess(ApplicationExitInfo.REASON_USER_REQUESTED)
            }
            sentinel().start(setOf("a"))
            nextProcess(ApplicationExitInfo.REASON_CRASH)
            assertEquals("$case: only one strike, so nothing off", setOf("a"), sentinel().start(setOf("a")))
            assertEquals(case, emptyList<String>(), turnedOff)
        }
    }

    @Test fun `the same process starting twice isn't a crash`() {
        val s = sentinel()
        s.start(setOf("a"))
        assertEquals(setOf("a"), s.start(setOf("a")))
        assertEquals(emptyList<String>(), turnedOff)
    }
}
