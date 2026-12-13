/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import dev.glassworks.VitroSentinel
import dev.glassworks.platform.PlatformApi
import org.junit.Assert.assertEquals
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
        pid++
        now += 10_000
        wall += 10_000
    }

    @Test fun `a Java crash in one shard's code turns only that shard off`() {
        val s = sentinel()
        assertEquals(setOf("a", "b"), s.start(setOf("a", "b")))
        s.track(emptyMap())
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
    }

    @Test fun `onCrash records the shard whose loader runs the crashing code, before the process ends`() {
        val s = sentinel()
        s.start(setOf("a"))
        s.track(emptyMap())
        // With an owner function that knows the class.
        val field = ShardSentinel::class.java.getDeclaredField("owners").apply { isAccessible = true }
        field.set(s, { name: String -> if (name == "com.example.a.Main") "a" else null })
        s.onCrash(IllegalStateException("x").apply { stackTrace = arrayOf(StackTraceElement("com.example.a.Main", "f", "M.kt", 2)) })
        assertEquals("a", prefs.getString("crashed", null))
    }

    @Test fun `a native crash whose tombstone names one shard turns only that one off`() {
        sentinel().start(setOf("a", "b"))
        tombstones[pid] = "backtrace:\n  #00 pc 0001 /data/user/0/dev.glassworks.s1/files/shards/a/1.0.0-ab12/lib/arm64-v8a/libsip.so".toByteArray()
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(setOf("b"), sentinel().start(setOf("a", "b")))
        assertEquals(listOf("a"), turnedOff)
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

    @Test fun `a tombstone that names two shards names none`() {
        val t = "/files/shards/a/1/lib/x/liba.so /files/shards/b/1/lib/x/libb.so".toByteArray()
        assertEquals(setOf("a", "b"), ShardSentinel.shardsNamedIn(t, setOf("a", "b", "c")))
        sentinel().start(setOf("a", "b"))
        tombstones[pid] = t
        nextProcess(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals("unattributed: a strike, nothing off yet", setOf("a", "b"), sentinel().start(setOf("a", "b")))
        assertEquals(emptyList<String>(), turnedOff)
    }
}
