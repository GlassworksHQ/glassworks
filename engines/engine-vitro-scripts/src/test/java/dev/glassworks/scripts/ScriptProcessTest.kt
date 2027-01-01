/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** [ScriptProcess] with the real engine behind a stand-in for the process that can stop, hang or never come. IsolatedProcessTest has the real one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ScriptProcessTest {
    /** A process in this one. [onRun] is asked before each run with its arguments, and may throw. */
    private class Link(private val onRun: (String) -> Unit = {}) : ScriptLink {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        @Volatile var comes = true
        @Volatile private var gone = CountDownLatch(1)

        override fun open(): IBinder? {
            opened.incrementAndGet()
            if (!comes) return null
            val mine = CountDownLatch(1)
            gone = mine
            return object : ScriptBinder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (mine.count == 0L) throw DeadObjectException()
                    if (code == Wire.RUN) {
                        val at = data.dataPosition()
                        repeat(data.readInt()) {
                            data.readInt(); data.createByteArray()
                            onRun(data.createByteArray()!!.decodeToString())
                            data.readInt()
                        }
                        data.setDataPosition(at)
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
        }

        /** As the system ends the process: nobody is told. */
        fun kill() = gone.countDown()
        fun hang(): Nothing { gone.await(); throw DeadObjectException() }
        override fun close() { closed.incrementAndGet(); kill() }
    }

    private val home = TestHome(mapOf("light.a" to "on", "light.b" to "off", "light.c" to "on"))
    private val answers = LinkedBlockingQueue<Pair<String, Answer>>()
    private lateinit var scripts: ScriptProcess

    private fun start(link: ScriptLink, limits: ScriptLimits = ScriptLimits(hangMs = 300, idleMs = 100)) {
        scripts = ScriptProcess(link, home, limits).apply { space("test", TEST_SPACE) }
    }

    @After fun close() = scripts.close()

    private fun add(name: String, script: () -> String) = scripts.unit("test", { args(script()) }) { answers.put(name to it) }
    private fun add(name: String, script: String) = add(name) { script }

    private fun next(n: Int = 1) = List(n) { answers.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("no answer") }.associate { it.first to (it.second.text ?: it.second.ending.name) }
    private fun assertQuiet() = assertNull(answers.poll(250, TimeUnit.MILLISECONDS))
    private fun change(id: String, state: String) { home.states[id] = state; scripts.changed(listOf(id)) }

    @Test fun `only the units that read a changed state run again`() {
        val link = Link()
        start(link)
        add("a", "return states['light.a'].state"); add("b", "return states['light.b'].state"); add("both", "return states['light.a'].state + states['light.b'].state")
        assertEquals(mapOf("a" to "on", "b" to "off", "both" to "onoff"), next(3))
        change("light.a", "dim")
        assertEquals(mapOf("a" to "dim", "both" to "dimoff"), next(2))
        change("light.c", "off")
        assertQuiet()
        assertEquals(1, link.opened.get())
    }

    @Test fun `a state that wasn't there yet runs its readers when it comes, and when it goes`() {
        start(Link())
        add("x", "const s = states['light.new']; return s ? s.state : 'none'")
        assertEquals(mapOf("x" to "none"), next())
        change("light.new", "on")
        assertEquals(mapOf("x" to "on"), next())
        home.states -= "light.new"; scripts.changed(listOf("light.new"))
        assertEquals(mapOf("x" to "none"), next())
    }

    @Test fun `a unit that reads every state hears of each, one that is new too`() {
        val link = Link()
        start(link)
        add("all", "return Object.values(states).map((s) => s.state).join()")
        assertEquals(mapOf("all" to "on,off,on"), next())
        change("light.b", "x")
        assertEquals(mapOf("all" to "on,x,on"), next())
        home.states["light.d"] = "y"
        scripts.changed(listOf("light.d"))
        assertEquals(mapOf("all" to "on,x,on,y"), next())
        link.kill()
        home.states["light.e"] = "z"
        scripts.changed(listOf("light.e"))
        assertEquals("in a new process too", mapOf("all" to "on,x,on,y,z"), next())
    }

    @Test fun `thousands of states go over in parts`() {
        repeat(6_000) { home.states["sensor.s$it"] = "x".repeat(40) }
        start(Link(), ScriptLimits(runMs = 2_000, hangMs = 20_000))
        add("all", "return Object.keys(states).length + ' ' + Object.keys(states)[6002]")
        assertEquals(mapOf("all" to "6003 sensor.s5999"), next())
    }

    @Test fun `a later answer is always a newer one, and none comes after the unit is gone`() {
        start(Link())
        val asked = AtomicInteger()
        val u = add("u") { "return ${asked.incrementAndGet()}" }
        repeat(50) { scripts.again(u) }
        val got = ArrayList<Int>()
        do got += answers.poll(10, TimeUnit.SECONDS)!!.second.text!!.toInt() while (got.last() < 51)
        assertEquals(got.sorted().distinct(), got)
        scripts.remove(u)
        scripts.again(u)
        assertQuiet()
    }

    @Test fun `a unit nobody sees runs once when somebody does`() {
        start(Link())
        val u = add("u", "return states['light.a'].state")
        next()
        scripts.pause(u, true)
        change("light.a", "1"); change("light.a", "2")
        assertQuiet()
        scripts.pause(u, false)
        assertEquals(mapOf("u" to "2"), next())
        assertQuiet()
        scripts.pause(u, true); scripts.pause(u, false)
        assertQuiet()
    }

    @Test fun `without a unit there is no process, and it goes a while after the last one`() {
        val link = Link()
        start(link)
        scripts.changed(listOf("light.a"))
        assertQuiet()
        assertEquals(0, link.opened.get())
        val u = add("u", "return 1")
        next()
        assertEquals(1, link.opened.get())
        scripts.remove(u)
        val until = System.nanoTime() + 5_000_000_000
        while (link.closed.get() == 0 && System.nanoTime() < until) Thread.sleep(10)
        assertEquals(1, link.closed.get())
    }

    @Test fun `a unit that comes after none starts with the states of now`() {
        val link = Link()
        start(link, ScriptLimits(idleMs = 20_000))
        for (script in listOf("return states['light.a'].state", "return Object.values(states)[0].state")) {
            val u = add("u", script)
            next()
            scripts.remove(u)
            home.states["light.a"] = "changed" // told to nobody
            add("v", script)
            assertEquals(script, mapOf("v" to "changed"), next())
            home.states["light.a"] = "on"
            scripts.clear()
        }
    }

    @Test fun `a process that was killed is replaced by the next change, and nothing is missed`() {
        val link = Link()
        start(link)
        add("a", "return states['light.a'].state"); add("b", "return states['light.b'].state")
        next(2)
        link.kill()
        change("light.a", "1")
        assertEquals(mapOf("a" to "1"), next())
        assertEquals(2, link.opened.get())
        // b never ran in this process, which was never given its state.
        change("light.b", "2")
        assertEquals(mapOf("b" to "2"), next())
        assertEquals(2, link.opened.get())
    }

    @Test fun `a script that stops the process twice is over, and the others go on`() {
        lateinit var link: Link
        link = Link { if ("crash" in it) { link.kill(); throw DeadObjectException() } }
        start(link)
        add("a", "return states['light.a'].state"); add("bad", "return 'crash'"); add("b", "return states['light.b'].state")
        val got = next(3)
        assertEquals(mapOf("a" to "on", "bad" to "CRASHED", "b" to "off"), got)
        change("light.a", "x")
        assertEquals(mapOf("a" to "x"), next())
        assertQuiet()
    }

    @Test fun `a script that hangs the process is ended with it`() {
        lateinit var link: Link
        link = Link { if ("hang" in it) link.hang() }
        start(link)
        add("bad", "return 'hang'"); add("a", "return states['light.a'].state")
        assertEquals(mapOf("bad" to "CRASHED", "a" to "on"), next(2))
    }

    @Test fun `a script that takes the memory is over, and the others run in a new process`() {
        val link = Link()
        start(link, ScriptLimits(runMs = 5_000, hangMs = 20_000))
        add("a", "return states['light.a'].state"); add("bad", "const a = []; for (;;) a.push('x'.repeat(1000) + a.length)"); add("b", "return states['light.b'].state")
        assertEquals(mapOf("a" to "on", "bad" to "MEMORY", "b" to "off"), next(3))
        assertEquals(2, link.opened.get())
        change("light.a", "x")
        assertEquals(mapOf("a" to "x"), next())
    }

    @Test fun `a process that never comes ends every unit, and is tried again once that is a while ago`() {
        val link = Link().apply { comes = false }
        start(link, ScriptLimits(losses = 3, lossWindowMs = 400))
        add("a", "return 1"); add("b", "return 2")
        val got = next(2)
        assertEquals(mapOf("a" to "CRASHED", "b" to "CRASHED"), got)
        assertEquals(3, link.opened.get())
        link.comes = true
        Thread.sleep(450)
        add("c", "return 3")
        assertEquals(mapOf("c" to "3"), next())
    }

    @Test fun `the process may ask for states only while it is called`() {
        var asked: IBinder? = null
        start(object : ScriptLink {
            override fun open() = object : ScriptBinder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == Wire.OPEN) { asked = data.readStrongBinder(); data.setDataPosition(0) }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            override fun close() = Unit
        })
        add("a", "return states['light.a'].state")
        next()
        home.asked.clear()
        Thread.sleep(50)
        val data = Parcel.obtain().apply { writeByteArray("light.b".toByteArray()); setDataPosition(0) }
        val reply = Parcel.obtain()
        assertTrue(asked is Binder)
        assertEquals(false, asked!!.transact(Wire.STATE, data, reply, 0))
        assertEquals(emptySet<String>(), home.asked)
    }
}
