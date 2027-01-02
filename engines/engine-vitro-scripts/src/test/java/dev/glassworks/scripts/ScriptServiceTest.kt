/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

/** When the process ends, and when nobody holds it any more. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ScriptServiceTest {
    private val name = ComponentName("dev.glassworks", "ScriptService")

    /** A system that only notes who is bound. */
    private class System(base: Context) : ContextWrapper(base) {
        val bound = ArrayList<ServiceConnection>()
        val asked = ArrayList<Pair<String?, Int>>()
        class Process : Binder() { @Volatile var lives = true; override fun pingBinder() = lives }
        val process = Process()
        @Volatile var letGoAt = -1L
        @Volatile var letGoBy: Thread? = null
        override fun getApplicationContext(): Context = this
        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            bound += conn
            asked += service.action to flags
            conn.onServiceConnected(ComponentName("dev.glassworks", "ScriptService"), process)
            return true
        }
        /** From Android 10 on: its word comes on a thread of the caller's choice. */
        override fun bindService(service: Intent, flags: Int, executor: java.util.concurrent.Executor, conn: ServiceConnection): Boolean {
            var done = false
            executor.execute { done = bindService(service, conn, flags) }
            assertTrue("it doesn't wait for another thread", done)
            direct++
            return true
        }
        var direct = 0
        override fun unbindService(conn: ServiceConnection) { letGoBy = Thread.currentThread(); check(bound.remove(conn)) { "it isn't bound" }; letGoAt = android.os.SystemClock.uptimeMillis() }
    }

    @Test fun `the process stays while another connection uses it`() {
        val service = Robolectric.buildService(ScriptService::class.java).create().get()
        val (one, two) = listOf(Intent("one"), Intent("two"))
        service.onBind(one); service.onBind(two)
        service.onUnbind(one)
        assertFalse("the other's engine went with it", ShadowProcess.wasKilled(Process.myPid()))
        service.onUnbind(two)
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test @Config(sdk = [26, 34]) fun `a process that's gone is let go of, or Android starts an empty one`() {
        val system = System(RuntimeEnvironment.getApplication())
        val connection = ScriptConnection(system)
        assertNotNull(connection.open())
        system.bound.single().onServiceDisconnected(name)
        val end = java.lang.System.nanoTime() + 5_000_000_000
        while (system.bound.isNotEmpty() && java.lang.System.nanoTime() < end) Thread.sleep(2)
        assertEquals(0, system.bound.size)
        connection.close()
        assertNotNull(connection.open())
        connection.kill()
        assertEquals(0, system.bound.size)
        assertEquals("each time by another name, or Android gives the old engine back", 2, system.asked.map { it.first }.distinct().size)
        for ((_, flags) in system.asked) assertEquals("started for it, and as important as the app", Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT, flags)
        assertEquals("the main thread may be busy with the page", if (android.os.Build.VERSION.SDK_INT >= 29) 2 else 0, system.direct)
    }

    private fun await(done: () -> Boolean) {
        val end = java.lang.System.nanoTime() + 5_000_000_000
        while (!done() && java.lang.System.nanoTime() < end) Thread.sleep(2)
        assertTrue(done())
    }

    /** It takes seconds to start on a panel. */
    @Test fun `a page that has gone holds the process until the next one has it, and for a while at most`() {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val base = System(RuntimeEnvironment.getApplication())
        val system = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun bindService(service: Intent, flags: Int, executor: java.util.concurrent.Executor, conn: ServiceConnection) = base.bindService(service, flags, executor, conn).also { order += "asked" }
            override fun unbindService(conn: ServiceConnection) { base.unbindService(conn); order += "let go" }
        }
        val (one, two, three, four) = List(4) { ScriptConnection(system) }
        one.open(); one.keep(60_000)
        two.open()
        assertEquals(listOf("asked", "asked", "let go"), order.toList())
        // Two pages that go: one of them is enough.
        three.open()
        order.clear()
        two.keep(60_000); three.keep(60_000)
        assertEquals(listOf("let go"), order.toList())
        assertEquals(1, base.bound.size)
        four.open()
        assertEquals("only the page that's there", 1, base.bound.size)
        four.keep(50)
        await { base.bound.isEmpty() }
    }

    /** Android starts none while somebody holds the old one. */
    @Test fun `a process that ends while a page that has gone holds it is let go of`() {
        val system = System(RuntimeEnvironment.getApplication())
        val (gone, here) = List(2) { ScriptConnection(system) }
        gone.open()
        here.open()
        gone.keep(60_000)
        here.kill()
        assertEquals(0, system.bound.size)
        here.open()
        assertEquals(1, system.bound.size)
        here.close()
    }

    /** Android 8 that's told before it has noticed the end itself starts no process for anybody any more. */
    @Test fun `of a process that has ended it lets go a moment later, and never on the main thread`() {
        val system = System(RuntimeEnvironment.getApplication())
        val connection = ScriptConnection(system)
        connection.open()
        system.process.lives = false
        val from = android.os.SystemClock.uptimeMillis() // Robolectric's clock: a wait only moves it on
        system.bound.single().onServiceDisconnected(name)
        val end = java.lang.System.nanoTime() + 5_000_000_000
        while (system.letGoAt < 0 && java.lang.System.nanoTime() < end) Thread.sleep(2)
        assertEquals(0, system.bound.size)
        assertTrue("${system.letGoAt - from} ms", system.letGoAt - from >= 250)
        assertFalse("another thread waits for that", system.letGoBy === Thread.currentThread())
    }

    @Test fun `when the process ends for one page, the other has let go of it before anybody asks for the next`() {
        val system = System(RuntimeEnvironment.getApplication())
        val (one, two) = List(2) { ScriptConnection(system) }
        one.open(); two.open()
        assertEquals(2, system.bound.size)
        one.kill()
        assertEquals(0, system.bound.size)
        assertTrue(two.endedForAnother)
        assertFalse(one.endedForAnother)
        two.open()
        assertFalse("and begins anew", two.endedForAnother)
        two.close()
    }

    /** Android 8 and 10 end a process that's just starting when the last one's connection is let go of after the next was asked for. */
    @Test fun `the next process is asked for once the last is let go of, whoever does that`() {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val slow = java.util.concurrent.CountDownLatch(1)
        val inside = java.util.concurrent.CountDownLatch(1)
        val base = System(RuntimeEnvironment.getApplication())
        val system = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun bindService(service: Intent, flags: Int, executor: java.util.concurrent.Executor, conn: ServiceConnection) = base.bindService(service, flags, executor, conn).also { order += "asked" }
            override fun unbindService(conn: ServiceConnection) { inside.countDown(); slow.await(5, java.util.concurrent.TimeUnit.SECONDS); base.unbindService(conn); order += "let go" }
        }
        val connection = ScriptConnection(system)
        connection.open()
        val first = base.bound.single()
        val android = Thread { first.onServiceDisconnected(name) }.apply { start() }
        inside.await()
        val engine = Thread { connection.open() }.apply { start() }
        Thread.sleep(200)
        slow.countDown()
        android.join(); engine.join()
        assertEquals(listOf("asked", "let go", "asked"), order.toList())
    }
}
