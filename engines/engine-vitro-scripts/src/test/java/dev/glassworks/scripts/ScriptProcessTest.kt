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
        /** Of each message that runs scripts. */
        val sizes: MutableList<Int> = java.util.Collections.synchronizedList(ArrayList())

        /** Messages with states, with a run or on their own. */
        val puts = AtomicInteger()

        /** Messages to run or with states. */
        val messages = AtomicInteger()

        /** What the process says it's busy with, when it isn't asked for real. */
        @Volatile var now: Pair<Int, Int>? = null
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        @Volatile var comes = true

        /** The process ends whenever states have a message of their own. */
        @Volatile var endsOnPut = false

        /** How long the process takes to start, as on a panel that has to unpack the whole app for it. */
        @Volatile var startMs = 0L
        @Volatile private var gone = CountDownLatch(1)

        override fun open(): IBinder? {
            opened.incrementAndGet()
            val mine = CountDownLatch(1)
            gone = mine
            Thread.sleep(startMs)
            if (!comes) return null
            val kept = HashMap<Int, ByteArray>()
            return object : ScriptBinder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (mine.count == 0L) throw DeadObjectException()
                    if (code == Wire.PUT || code == Wire.RUN) messages.incrementAndGet()
                    if (code == Wire.PUT) puts.incrementAndGet()
                    if (code == Wire.PUT && endsOnPut) { stop(); throw DeadObjectException() }
                    val busy = now
                    if (code == Wire.NOW && busy != null) { reply!!.writeInt(busy.first); reply.writeInt(busy.second); return true }
                    if (code == Wire.RUN) {
                        sizes += data.dataSize()
                        var place = 0
                        val at = data.dataPosition()
                        repeat(data.readInt()) {
                            val reader = data.readInt(); data.createByteArray()
                            at(place++)
                            onRun((data.createByteArray()?.also { a -> kept[reader] = a } ?: kept.getValue(reader)).decodeToString())
                            data.readInt()
                        }
                        if (data.readInt() > 0) puts.incrementAndGet()
                        data.setDataPosition(at)
                    }
                    val known = super.onTransact(code, data, reply, flags)
                    if (mine.count == 0L && code != Wire.NOW) throw DeadObjectException() // it ended in the middle of this
                    return known
                }
            }
        }

        /** As the system ends the process: nobody is told. */
        fun stop() = gone.countDown()
        fun hang(): Nothing { gone.await(); throw DeadObjectException() }
        override fun close() { closed.incrementAndGet(); gone.countDown() }
        override fun kill() = close()

        /** The place of the unit whose turn it is. */
        @Volatile var place = 0
        private fun at(place: Int) { this.place = place }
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
        link.stop()
        home.states["light.e"] = "z"
        scripts.changed(listOf("light.e"))
        assertEquals("in a new process too", mapOf("all" to "on,x,on,y,z"), next())
    }

    @Test fun `a unit that reads every state hears of one another unit names`() {
        start(Link())
        home.states["light.b"] = "off"; home.states["light.c"] = "off"
        add("count", "return Object.values(states).filter((s) => s.state === 'on').length")
        add("one", "return states['light.a'].state")
        assertEquals(mapOf("count" to "1", "one" to "on"), next(2))
        change("light.a", "off")
        assertEquals(mapOf("count" to "0", "one" to "off"), next(2))
        change("light.c", "on")
        assertEquals("one nobody names", mapOf("count" to "1"), next())
        assertQuiet()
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
        for (script in listOf("return states['light.a'].state", "return Object.values(states)[0].state")) {
            start(Link(), ScriptLimits(idleMs = 20_000))
            val u = add("u", script)
            next()
            scripts.remove(u)
            home.states["light.a"] = "changed" // told to nobody
            add("v", script)
            assertEquals(script, mapOf("v" to "changed"), next())
            home.states["light.a"] = "on"
            scripts.close()
        }
    }

    private inline fun await(what: () -> String, seconds: Int = 5, done: () -> Boolean) {
        val until = System.nanoTime() + seconds * 1_000_000_000L
        while (!done()) { if (System.nanoTime() > until) throw AssertionError(what()); Thread.sleep(5) }
    }
    private fun threads() = Thread.getAllStackTraces().keys.count { it.name.startsWith("scripts") }

    /** A thread ends by itself after 10 seconds with nothing to do, and after the last unit there's something to do for 30. */
    @Test fun `ten pages that came and went leave no thread behind`() {
        await({ "those of other tests" }, 45) { threads() == 0 }
        repeat(10) {
            start(Link(), ScriptLimits())
            val unit = add("a", "return states['light.a'].state")
            next()
            if (it % 2 == 0) scripts.remove(unit) // as its cards go, or not
            scripts.close()
        }
        await({ "${threads()} threads" }) { threads() == 0 }
    }

    /** Keeps the process it has, as a page does that another may follow. */
    private class Kept(private val real: Link) : ScriptLink by real {
        @Volatile var at: IBinder? = null
        @Volatile var keptFor = -1L
        override fun open() = real.open().also { at = it }
        override fun keep(ms: Long) { keptFor = ms }
    }

    @Test fun `the process of a page that has gone knows nothing any more, and stays for the next`() {
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val real = Link { if ("again" in it) { inside.countDown(); goOn.await(10, TimeUnit.SECONDS) } }
        val link = Kept(real)
        start(link, ScriptLimits(idleMs = 20_000))
        add("a", "return states['light.a'].state")
        next()
        val engine = ScriptBinder::class.java.getDeclaredField("engine").apply { isAccessible = true }
        assertTrue(engine.get(link.at) != null)
        add("b", "return 'again' + states['light.b'].state")
        inside.await(10, TimeUnit.SECONDS)
        scripts.close() // in the middle of a run
        goOn.countDown()
        await({ "it has to be told" }) { link.keptFor >= 0 }
        assertEquals("the engine, and every state in it", null, engine.get(link.at))
        assertEquals("as long as after the last card", 20_000L, link.keptFor)
        assertEquals("nobody ended it", 0, real.closed.get())
        change("light.a", "x")
        assertQuiet()
    }

    @Test fun `a page that goes before its process has come leaves that to the next`() {
        val real = Link().apply { startMs = 300 }
        val link = Kept(real)
        start(link, ScriptLimits(idleMs = 20_000))
        add("a", "return states['light.a'].state")
        await({ "nobody asked" }) { real.opened.get() == 1 }
        scripts.close()
        await({ "it isn't kept" }) { link.keptFor >= 0 }
        assertEquals(1 to 0, real.opened.get() to real.closed.get())
        assertQuiet()
    }

    @Test fun `a page that goes when its process has ended holds on to none`() {
        val real = Link()
        val link = Kept(real)
        start(link, ScriptLimits(idleMs = 20_000))
        add("a", "return states['light.a'].state")
        next()
        real.stop()
        scripts.close()
        await({ "it isn't let go of" }) { real.closed.get() > 0 }
        assertEquals(-1L, link.keptFor)
    }

    @Test fun `a process that was killed is replaced by the next change, and nothing is missed`() {
        val link = Link()
        start(link)
        add("a", "return states['light.a'].state"); add("b", "return states['light.b'].state")
        next(2)
        link.stop()
        change("light.a", "1")
        assertEquals(mapOf("a" to "1"), next())
        assertEquals(2, link.opened.get())
        // b never ran in this process, which was never given its state.
        change("light.b", "2")
        assertEquals(mapOf("b" to "2"), next())
        assertEquals(2, link.opened.get())
    }

    /** Android may end it for its memory, and a process that takes seconds to start is ended in the middle of its first runs again. */
    @Test fun `a process that's ended from outside again and again is no script's fault, and each gets its answer`() {
        lateinit var link: Link
        val ends = AtomicInteger()
        link = Link { if (ends.get() > 0) { ends.decrementAndGet(); link.stop(); throw DeadObjectException() } }
        link.startMs = 150
        start(link)
        val units = listOf("a", "b", "c")
        units.forEach { add(it, "return states['light.$it'].state") }
        next(3)
        // While all three run together, and then while the first of them runs alone.
        ends.set(2)
        units.forEach { home.states["light.$it"] = "1" }
        scripts.changed(units.map { "light.$it" })
        assertEquals(units.associateWith { "1" }, next(3))
        units.forEach { home.states["light.$it"] = "2" }
        scripts.changed(units.map { "light.$it" })
        assertEquals("they all go on", units.associateWith { "2" }, next(3))
    }

    /** [link]'s process, where a card that goes through every state is there beside two that don't, and the next [ends] are ended as it's given them. */
    private fun withHandover(link: Link, ends: AtomicInteger) {
        val all = object : ScriptHome by home {
            override fun ids(): List<String> {
                if (ends.get() == 0) return home.ids()
                ends.decrementAndGet()
                link.stop()
                error("the process that asked is gone")
            }
        }
        scripts = ScriptProcess(link, all, ScriptLimits(hangMs = 2_000, idleMs = 100)).apply { space("test", TEST_SPACE) }
        add("count", "return Object.keys(states).length + states['light.a'].state")
        listOf("b", "c").forEach { add(it, "return states['light.a'].state + states['light.$it'].state") }
        assertEquals(mapOf("count" to "3on", "b" to "onoff", "c" to "onon"), next(3))
    }

    /**
     * As on a Shelly XL: a new process is given every state there is for the one card that goes through them, which takes longer than
     * everything else. Ended in the middle of that, it's no fault of the card's. And nobody waits for it but the card.
     */
    @Test fun `a process that's ended as it's given every state shuts nobody out`() {
        val link = Link()
        val ends = AtomicInteger()
        withHandover(link, ends)
        link.stop()
        ends.set(3) // with the one before, four in a row
        change("light.a", "1")
        val order = List(3) { answers.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("no answer") }
        assertEquals(mapOf("count" to "31", "b" to "1off", "c" to "1on"), order.associate { it.first to (it.second.text ?: it.second.ending.name) })
        assertEquals("the others don't wait for it", "count", order.last().first)
        change("light.a", "2")
        assertEquals(mapOf("count" to "32", "b" to "2off", "c" to "2on"), next(3))
    }

    @Test fun `a card whose process ends every time it's given the states is over, and the others go on`() {
        val link = Link()
        val ends = AtomicInteger()
        withHandover(link, ends)
        link.stop()
        ends.set(Int.MAX_VALUE)
        change("light.a", "1")
        assertEquals(mapOf("count" to "CRASHED", "b" to "1off", "c" to "1on"), next(3))
        change("light.a", "2")
        assertEquals(mapOf("b" to "2off", "c" to "2on"), next(2))
    }

    /** No other change has to come for it: the one that found the process gone waits for the next, however long that takes. */
    @Test fun `a slow start keeps nobody from the newest words`() {
        val link = Link()
        start(link)
        val units = (1..20).map { "u$it" }
        units.forEach { add(it, "return states['light.a'].state") }
        next(20)
        link.stop()
        link.startMs = 1_500
        change("light.a", "1")
        Thread.sleep(200)
        link.stop() // in the middle of its start
        change("light.a", "2")
        val got = HashMap<String, String>()
        while (got.values.count { it == "2" } < 20) got += next()
        assertEquals(units.associateWith { "2" }, got)
        // Who ran with the newest state before its change was told runs once more, and says the same.
        while (true) assertEquals("2", (answers.poll(250, TimeUnit.MILLISECONDS) ?: break).second.text)
    }

    @Test fun `a script that stops the process twice is over, and the others go on`() {
        lateinit var link: Link
        link = Link { if ("crash" in it) { link.stop(); throw DeadObjectException() } }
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

    @Test fun `one that hangs is over at once, whoever else was in the call, and the others wait no longer than that`() {
        lateinit var link: Link
        link = Link { if ("hang" in it) { link.now = link.place to 60_000; link.hang() } }
        start(link, ScriptLimits(hangMs = 60_000, stuckMs = 100))
        add("a", "return states['light.a'].state"); add("bad", "return 'hang'"); add("b", "return states['light.b'].state")
        assertEquals(mapOf("bad" to "CRASHED", "a" to "on", "b" to "off"), next(3))
        assertEquals("it never ran again", 2, link.opened.get())
    }

    @Test fun `one that takes long while the process is well is left alone`() {
        val link = Link { if ("slow" in it) Thread.sleep(700) }
        start(link, ScriptLimits(hangMs = 20_000, stuckMs = 50))
        add("slow", "return 'slow'")
        assertEquals(mapOf("slow" to "slow"), next())
        assertEquals(1, link.opened.get())
    }

    @Test fun `a change for a hundred units is one message, and what the process has stays there`() {
        val link = Link()
        start(link)
        val units = (1..100).map { "u$it" }
        units.forEach { add(it, "return '$it' + states['light.a'].state /* ${"x".repeat(300)} */") }
        next(100)
        assertQuiet()
        link.messages.set(0); link.sizes.clear()
        change("light.a", "1")
        assertEquals(units.associateWith { it + "1" }, next(100))
        assertEquals("the state and all of them", 1, link.messages.get())
        assertTrue("their scripts didn't go over again: ${link.sizes}", link.sizes.single() < 100 * 100)
        // A new process has nothing of it.
        link.stop()
        change("light.a", "2")
        assertEquals(units.associateWith { it + "2" }, next(100))
        assertTrue("${link.sizes}", link.sizes.sum() > 100 * 300)
    }

    /** It's found as each that was there runs by itself, and only it is over. */
    @Test fun `one bad unit among a hundred takes nobody with it`() {
        lateinit var link: Link
        val bad = AtomicInteger()
        link = Link { if ("turns" in it && bad.get() == 1) { link.stop(); throw DeadObjectException() } }
        start(link)
        val good = (1..99).map { "u$it" }
        good.take(60).forEach { add(it, "return '$it' + states['light.a'].state") }
        add("bad", "return 'turns' + states['light.a'].state")
        good.drop(60).forEach { add(it, "return '$it' + states['light.a'].state") }
        next(100)
        bad.set(1)
        change("light.a", "1")
        assertEquals(good.associateWith { it + "1" } + ("bad" to "CRASHED"), next(100))
        link.messages.set(0)
        change("light.a", "2")
        assertEquals(good.associateWith { it + "2" }, next(99))
        assertEquals("together again", 1, link.messages.get())
        assertQuiet()
    }

    /** One template on many cards: with the same change each of them stops the process from then on. */
    private fun turnBad(bad: Int) {
        lateinit var link: Link
        val turned = AtomicInteger()
        link = Link { if ("turns" in it && turned.get() == 1) { link.stop(); throw DeadObjectException() } }
        start(link, ScriptLimits(hangMs = 2_000, idleMs = 20_000))
        repeat(bad) { add("bad$it", "return 'turns$it' + states['light.a'].state") }
        add("good", "return states['light.a'].state")
        next(bad + 1)
        val before = link.opened.get()
        turned.set(1)
        change("light.a", "1")
        assertEquals((0 until bad).associate { "bad$it" to "CRASHED" } + ("good" to "1"), next(bad + 1))
        assertEquals("after the one with all of them, and after each bad one's two but the last, when nobody waits any more", 2 * bad, link.opened.get() - before)
        change("light.a", "2")
        assertEquals("the good one goes on", mapOf("good" to "2"), next())
    }

    @Test fun `two cards that turn bad at once take nobody with them`() = turnBad(2)
    @Test fun `eight cards that turn bad at once take nobody with them`() = turnBad(8)

    @Test fun `two cards whose process ends every time they're given the states take nobody with them`() {
        val link = Link()
        val ends = AtomicInteger()
        withHandover(link, ends)
        add("count2", "return Object.values(states).length + states['light.a'].state")
        assertEquals(mapOf("count2" to "3on"), next())
        link.stop()
        ends.set(Int.MAX_VALUE)
        change("light.a", "1")
        assertEquals(mapOf("count" to "CRASHED", "count2" to "CRASHED", "b" to "1off", "c" to "1on"), next(4))
        change("light.a", "2")
        assertEquals(mapOf("b" to "2off", "c" to "2on"), next(2))
    }

    /** As on a panel with little memory. What happened to others, or to all of them together, adds up against nobody. */
    @Test fun `twelve ends from outside within ten minutes shut nobody out`() {
        lateinit var link: Link
        val during = java.util.concurrent.atomic.AtomicReference("nobody")
        link = Link { if (during.get() in it) { during.set("nobody"); link.stop(); throw DeadObjectException() } }
        start(link)
        val units = listOf("a", "b", "c")
        units.forEach { add(it, "return '$it' + states['light.a'].state") }
        next(3)
        for (i in 1..12) {
            during.set("'${units[i % 3]}'") // while one or another of them has its turn
            change("light.a", "$i")
            assertEquals(units.associateWith { "$it$i" }, next(3))
        }
        // It went wrong with all of them there, again and again, so for a while each runs by itself.
        link.messages.set(0)
        change("light.a", "x")
        assertEquals(units.associateWith { it + "x" }, next(3))
        assertEquals(3, link.messages.get())
    }

    @Test fun `one that stops the process every other time is over in the end, and nobody else`() {
        lateinit var link: Link
        val runs = AtomicInteger()
        link = Link { if ("odd" in it && runs.incrementAndGet() % 2 == 0) { link.stop(); throw DeadObjectException() } }
        start(link)
        add("bad", "return 'odd' + states['light.a'].state"); add("good", "return states['light.a'].state")
        next(2)
        var last = emptyMap<String, String>()
        for (i in 1..40) {
            change("light.a", "$i")
            last = next(2)
            assertEquals("$i", last["good"])
            if (last["bad"] == "CRASHED") break
        }
        assertEquals("CRASHED", last["bad"])
        change("light.a", "x")
        assertEquals(mapOf("good" to "x"), next())
    }

    /** All limits a tenth of the real ones, but for the count: 128 cards that had 50 ms once too few, and take about 150 of their 400. */
    @Test fun `many slow cards in one trip are no hang`() {
        val link = Link()
        start(link, ScriptLimits(runMs = 5, slowMs = 40, hangMs = 1_500, idleMs = 20_000))
        val units = (1..128).map { "u$it" }
        units.forEach { add(it, "const t = Date.now(); while (Date.now() - t < 15); return states['light.a'].state") }
        next(128)
        val before = link.opened.get()
        change("light.a", "1")
        assertEquals(units.associateWith { "1" }, next(128))
        assertEquals("no process was ended", before, link.opened.get())
    }

    /** A page with one such card, left and opened again within the 30 s the process stays. */
    @Test fun `the process forgets the last card of a page too`() {
        val link = Link()
        start(link, ScriptLimits(hangMs = 20_000, idleMs = 60_000))
        repeat(600) {
            val unit = add("u", "return 1 /*${"x".repeat(60_000)}*/")
            assertEquals(mapOf("u" to "1"), next())
            scripts.remove(unit)
        }
        assertEquals(1, link.opened.get())
    }

    /** As with the real process: each page has an engine of its own in the one process there is, and its end is everybody's. */
    private class House {
        private val shared = SharedProcess()
        @Volatile private var gone = CountDownLatch(1)
        fun stop() = gone.countDown()

        inner class Room(private val onRun: (String, CountDownLatch) -> Unit) : ScriptLink {
            @Volatile private var user: SharedProcess.User? = null
            @Volatile var now: Pair<Int, Int>? = null
            override val endedForAnother get() = user?.endedForAnother == true
            override fun <T : Any> turn(alone: Boolean, call: () -> T?): T? = shared.turn(user, alone, call)
            override fun close() { user?.let(shared::leave) }
            override fun kill() { shared.endsFor(user); stop(); close() }
            override fun open(): IBinder {
                close()
                user = shared.join()
                val mine = synchronized(shared) { if (gone.count == 0L) gone = CountDownLatch(1); gone }
                val kept = HashMap<Int, ByteArray>()
                return object : ScriptBinder() {
                    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        if (mine.count == 0L) throw DeadObjectException()
                        val busy = now
                        if (code == Wire.NOW && busy != null) { reply!!.writeInt(busy.first); reply.writeInt(busy.second); return true }
                        if (code == Wire.RUN) {
                            val at = data.dataPosition()
                            repeat(data.readInt()) {
                                val reader = data.readInt(); data.createByteArray()
                                onRun((data.createByteArray()?.also { a -> kept[reader] = a } ?: kept.getValue(reader)).decodeToString(), mine)
                                data.readInt()
                            }
                            data.setDataPosition(at)
                        }
                        if (mine.count == 0L) throw DeadObjectException()
                        return super.onTransact(code, data, reply, flags).also { if (mine.count == 0L && code != Wire.NOW) throw DeadObjectException() }
                    }
                }
            }
        }
    }

    @Test fun `the end of the process for one page is no fault of another page's`() {
        val house = House()
        val waits = AtomicInteger()
        val turn = AtomicInteger()
        lateinit var bad: House.Room
        bad = house.Room { args, gone -> if (turn.get() > 0 && "hang${turn.get()} " in args) { bad.now = turn.get() - 1 to 60_000; gone.await(); bad.now = null; throw DeadObjectException() } }
        start(house.Room { _, gone -> if (waits.get() > 0) { waits.decrementAndGet(); gone.await(10, TimeUnit.SECONDS) } }, ScriptLimits(hangMs = 20_000, idleMs = 20_000))
        val good = listOf("a", "b").map { add(it, "return '$it' + states['light.a'].state") }
        next(2)
        val other = ScriptProcess(bad, home, ScriptLimits(hangMs = 20_000, stuckMs = 100)).apply { space("test", TEST_SPACE) }
        val theirs = LinkedBlockingQueue<Answer>()
        fun told() = theirs.poll(10, TimeUnit.SECONDS)?.ending
        try {
            val units = (1..4).map { n -> other.unit("test", { args("return 'hang$n ' + states['light.b'].state") }) { theirs.put(it) }.also { assertEquals(Ending.OK, told()) } }
            for (i in 4 downTo 2) { // each in a call with those before it: alone, it would wait for this page's
                waits.set(1)
                change("light.a", "$i") // this page is in the middle of a run until the process ends
                while (waits.get() == 1) Thread.sleep(2)
                turn.set(i)
                home.states["light.b"] = "$i"; other.changed(listOf("light.b"))
                assertEquals((1..i).map { if (it < i) Ending.OK else Ending.CRASHED }, List(i) { told() }.sortedBy { it?.ordinal })
                assertEquals(mapOf("a" to "a$i", "b" to "b$i"), next(2))
            }
            assertEquals(listOf(false, true, true, true), units.map { it.over })
            for (unit in good) assertEquals("nothing of it counts", 0, unit.crashes + unit.aloneAt.size + unit.amongAt.size)
        } finally { other.close() }
    }

    /** Each stops it twice while it's alone in it. The other page finds it gone, or sees it end before it has started. */
    @Test fun `bad cards on one page cost another page's nothing but time`() {
        val house = House()
        start(house.Room { _, _ -> }, ScriptLimits(hangMs = 20_000, idleMs = 20_000))
        val good = add("good", "return states['light.a'].state")
        next()
        val other = ScriptProcess(house.Room { args, _ -> if ("bad" in args) { house.stop(); throw DeadObjectException() } }, home, ScriptLimits(hangMs = 20_000)).apply { space("test", TEST_SPACE) }
        val theirs = LinkedBlockingQueue<Answer>()
        try {
            repeat(12) { i -> other.unit("test", { args("return 'bad$i'") }) { theirs.put(it) } }
            var i = 0
            while (theirs.size < 12 && i < 20_000) { change("light.a", "${++i}"); assertEquals(mapOf("good" to "$i"), next()) }
            assertEquals(List(12) { Ending.CRASHED }, theirs.map { it.ending })
            assertEquals("it never stopped it alone", 0 to 0, good.crashes to good.aloneAt.size)
        } finally { other.close() }
    }

    /** A card that goes through every state takes a while on a slow panel. */
    @Test fun `one that runs by chance alone keeps no other page waiting`() {
        val house = House()
        val held = CountDownLatch(1)
        val inside = CountDownLatch(1)
        start(house.Room { _, _ -> inside.countDown(); held.await(10, TimeUnit.SECONDS) }, ScriptLimits(hangMs = 20_000))
        add("slow", "return 1")
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        val other = ScriptProcess(house.Room { _, _ -> }, home, ScriptLimits(hangMs = 20_000)).apply { space("test", TEST_SPACE) }
        val theirs = LinkedBlockingQueue<Answer>()
        try {
            other.unit("test", { args("return 'there'") }) { theirs.put(it) }
            assertEquals("there", theirs.poll(5, TimeUnit.SECONDS)?.text)
        } finally { held.countDown(); other.close() }
        assertEquals(mapOf("slow" to "1"), next())
    }

    @Test fun `a process that ends each time it's given many changed states isn't started without end`() {
        repeat(40) { home.states["sensor.s$it"] = "0" }
        val link = Link()
        start(link, ScriptLimits(hangMs = 20_000))
        add("sum", "let n = 0; for (let i = 0; i < 40; i++) n += Number(states['sensor.s' + i].state); return n")
        next()
        link.endsOnPut = true
        val got = ArrayList<String?>()
        for (i in 1..20) {
            repeat(40) { home.states["sensor.s$it"] = "$i" }
            scripts.changed((0 until 40).map { "sensor.s$it" })
            got += answers.poll(2, TimeUnit.SECONDS)?.second?.let { it.text ?: it.ending.name } ?: break
        }
        assertEquals((1..5).map { "${it * 40}" } + "CRASHED", got)
        assertEquals(6, link.opened.get())
    }

    @Test fun `new arguments go over, and the ones after them are kept too`() {
        val link = Link()
        start(link)
        var script = "return 1"
        val unit = add("a") { script }
        next()
        script = "return states['light.a'].state"
        scripts.again(unit)
        assertEquals(mapOf("a" to "on"), next())
        change("light.a", "x")
        assertEquals(mapOf("a" to "x"), next())
    }

    /** Many states at once, such as after a while nobody looked, have messages of their own. */
    @Test fun `many changed states go over before the run`() {
        repeat(200) { home.states["sensor.s$it"] = "0" }
        val link = Link()
        start(link)
        add("sum", "let n = 0; for (let i = 0; i < 200; i++) n += Number(states['sensor.s' + i].state); return n")
        assertEquals(mapOf("sum" to "0"), next())
        repeat(200) { home.states["sensor.s$it"] = "1" }
        scripts.changed((0 until 200).map { "sensor.s$it" })
        assertEquals(mapOf("sum" to "200"), next())
    }

    /** A processor that has slowed down, or a process that has just started: the same script takes many times as long once. */
    @Test fun `a script that runs out of time once gets more, and one that never ends is over`() {
        val work = "let n = 0; for (let i = 0; i < 400000; i++) n += i % 7; return states['light.a'].state + (n > 0)"
        val link = Link()
        start(link, ScriptLimits(runMs = 2, slowMs = 3_000, hangMs = 20_000))
        add("heavy", work); add("light", "return states['light.b'].state")
        assertEquals(mapOf("heavy" to "ontrue", "light" to "off"), next(2))
        change("light.a", "1")
        assertEquals("and goes on with every change", mapOf("heavy" to "1true"), next())
        assertEquals(1, link.opened.get())
        scripts.close()
        start(Link(), ScriptLimits(runMs = 5, slowMs = 50, hangMs = 20_000))
        add("endless", "for (;;);"); add("light", "return states['light.b'].state")
        assertEquals(mapOf("endless" to "TIME", "light" to "off"), next(2))
    }

    /** The process says once what a script read, also in the run that wasn't enough. */
    @Test fun `a script that runs out of time after it read a state still follows that`() {
        start(Link(), ScriptLimits(runMs = 2, slowMs = 3_000, hangMs = 20_000))
        add("heavy", "const s = states['light.a'].state; let n = 0; for (let i = 0; i < 400000; i++) n += i % 7; return s + (n > 0)")
        assertEquals(mapOf("heavy" to "ontrue"), next())
        change("light.a", "1")
        assertEquals(mapOf("heavy" to "1true"), next())
    }

    /** Its arguments are of the old state then, and the card would be drawn for that. */
    @Test fun `a state that changes before the process asked for it runs its reader again`() {
        val held = CountDownLatch(1)
        val ran = CountDownLatch(1)
        start(Link { ran.countDown(); held.await(10, TimeUnit.SECONDS) }, ScriptLimits(hangMs = 20_000))
        add("a") { "return '${home.states["light.a"]} ' + states['light.a'].state" }
        ran.await(10, TimeUnit.SECONDS)
        change("light.a", "dim")
        change("light.b", "nobody's")
        held.countDown()
        assertEquals(mapOf("a" to "on dim"), next())
        assertEquals(mapOf("a" to "dim dim"), next())
        assertQuiet()
    }

    @Test fun `however much changes during a run is one run after it`() {
        val hold = java.util.concurrent.atomic.AtomicReference<CountDownLatch?>()
        val link = Link { hold.get()?.await(10, TimeUnit.SECONDS) }
        start(link, ScriptLimits(hangMs = 20_000))
        add("a", "return states['light.a'].state")
        next()
        hold.set(CountDownLatch(1))
        link.messages.set(0)
        change("light.a", "0")
        while (link.messages.get() == 0) Thread.sleep(2)
        for (i in 1..50) change("light.a", "$i")
        hold.getAndSet(null)!!.countDown()
        next()
        assertEquals(mapOf("a" to "50"), next())
        assertQuiet()
        assertEquals(2, link.messages.get())
    }

    @Test fun `any number of bad scripts ends only themselves`() {
        lateinit var link: Link
        link = Link { if ("crash" in it) { link.stop(); throw DeadObjectException() } }
        start(link)
        repeat(9) { add("bad$it", "return 'crash$it'") }
        add("a", "return states['light.a'].state")
        assertEquals((0..8).associate { "bad$it" to "CRASHED" } + ("a" to "on"), next(10))
        change("light.a", "x")
        assertEquals(mapOf("a" to "x"), next())
    }

    @Test fun `one that had no memory left runs again alone before it's given up`() {
        repeat(12) { home.states["sensor.s$it"] = "x".repeat(90_000) }
        val link = Link()
        start(link, ScriptLimits(runMs = 2_000, hangMs = 20_000, memory = 2_000_000))
        add("all", "return Object.values(states).length"); add("b", "return ('y'.repeat(900000) + 1).length")
        assertEquals(mapOf("all" to "15", "b" to "900001"), next(2))
        assertEquals(2, link.opened.get())
        add("bad", "return ('y'.repeat(3000000) + 1).length")
        assertEquals(mapOf("bad" to "MEMORY"), next())
    }

    @Test fun `one that needs a new engine for itself again and again is over, and nobody else`() {
        repeat(12) { home.states["sensor.s$it"] = "x".repeat(90_000) }
        val link = Link()
        start(link, ScriptLimits(runMs = 2_000, hangMs = 20_000, memory = 2_000_000))
        add("good", "return states['light.a'].state")
        add("reader", "let n = 0; for (let i = 0; i < 12; i++) n += states['sensor.s' + i].state.length; return n")
        add("hungry", "return states['light.b'].state + ('y'.repeat(900000) + 1).length")
        val last = HashMap<String, String>(next(3))
        for (i in 1..12) {
            for (id in listOf("light.a", "light.b")) { home.states[id] = "$i" }
            home.states["sensor.s0"] = "$i".padEnd(90_000, 'x')
            scripts.changed(listOf("light.a", "light.b", "sensor.s0"))
            while (true) { val (who, got) = answers.poll(400, TimeUnit.MILLISECONDS) ?: break; last[who] = got.text ?: got.ending.name }
        }
        assertEquals(mapOf("good" to "12", "reader" to "1080000", "hungry" to "MEMORY"), last)
        assertTrue("${link.opened}", link.opened.get() <= 6)
    }

    @Test fun `one whose arguments can't be made, or whose owner throws, is over, and nobody else`() {
        start(Link())
        add("a", "return states['light.a'].state")
        add("bad") { throw IllegalStateException("no") }
        scripts.unit("test", { args("return states['light.a'].state") }) { throw IllegalStateException("no") }
        assertEquals(mapOf("a" to "on", "bad" to "arguments"), next(2))
        for (i in 1..5) { change("light.a", "$i"); assertEquals(mapOf("a" to "$i"), next()) }
    }

    @Test fun `ids a script makes up aren't kept here either, and one it reads runs it when it comes`() {
        start(Link())
        add("u", "for (let i = 0; i < 200; i++) ('a.' + Math.random()) in states; return states['light.a'].state + typeof states['light.late']")
        assertEquals(mapOf("u" to "onundefined"), next())
        for (i in 1..5) { change("light.a", "$i"); next() }
        for (field in listOf("given", "asked", "none", "watched")) {
            val set = ScriptProcess::class.java.getDeclaredField(field).apply { isAccessible = true }.get(scripts) as Set<*>
            await({ "$field: ${set.size}" }) { set.size <= 2 } // what the last call asked for goes just after its answer
        }
        change("light.late", "here")
        assertEquals(mapOf("u" to "5object"), next())
    }

    /** Before the script's first run, in the middle of it, between its answer and the next look: the last word is always the newest state's. */
    @Test fun `a state that comes at any moment around a run is never missed`() {
        start(Link(), ScriptLimits(hangMs = 20_000, idleMs = 20_000))
        val last = java.util.concurrent.ConcurrentHashMap<String, String>()
        val moment = java.util.Random(1)
        repeat(400) { i ->
            val id = "light.new$i"
            scripts.unit("test", { args("const s = states['$id']; return s ? s.state : 'none'") }) { last[id] = it.text ?: it.ending.name }
            for (state in listOf("1", "2")) {
                val from = System.nanoTime()
                val wait = moment.nextInt(1_500_000)
                while (System.nanoTime() - from < wait) Thread.onSpinWait()
                change(id, state)
            }
        }
        await({ "missed: ${last.filterValues { it != "2" }}" }, 20) { last.size == 400 && last.values.all { it == "2" } }
    }

    @Test fun `long arguments go over in several messages, and those of one unit that fill more than one need a browser`() {
        val link = Link()
        start(link, ScriptLimits(runMs = 2_000, hangMs = 20_000))
        val long = "/*${"x".repeat(90_000)}*/"
        repeat(10) { add("u$it", "return $it $long") }
        add("longest", "return 1 /*${"x".repeat(250_000)}*/")
        assertEquals((0..9).associate { "u$it" to "$it" } + ("longest" to "size"), next(11))
        assertTrue("${link.sizes}", link.sizes.max() < 500_000)
    }

    @Test fun `an answer that isn't the process's own is no answer`() {
        val calls = AtomicInteger()
        start(object : ScriptLink {
            override fun open() = object : ScriptBinder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code != Wire.RUN) return super.onTransact(code, data, reply, flags)
                    calls.incrementAndGet()
                    reply!!.writeInt(0); reply.writeInt(Int.MAX_VALUE)
                    return true
                }
            }
            override fun close() = Unit
            override fun kill() = Unit
        })
        add("a", "return 1")
        assertEquals(mapOf("a" to "CRASHED"), next())
        assertEquals("once as any other, and twice alone", 3, calls.get())
    }

    @Test fun `while nobody sees a unit no state goes over, and then the newest does`() {
        val link = Link()
        start(link)
        val a = add("a", "return states['light.a'].state"); val b = add("b", "return states['light.b'].state")
        next(2)
        scripts.pause(a, true); scripts.pause(b, true)
        for (i in 1..20) change("light.a", "$i")
        assertQuiet()
        assertEquals(0, link.puts.get())
        scripts.pause(a, false); scripts.pause(b, false)
        assertEquals(mapOf("a" to "20"), next())
        assertEquals(1, link.puts.get())
    }

    @Test fun `a script that takes the memory is over, and the others run in a new process`() {
        val link = Link()
        start(link, ScriptLimits(runMs = 5_000, hangMs = 20_000))
        add("a", "return states['light.a'].state"); add("bad", "const a = []; for (;;) a.push('x'.repeat(1000) + a.length)"); add("b", "return states['light.b'].state")
        assertEquals(mapOf("a" to "on", "bad" to "MEMORY", "b" to "off"), next(3))
        assertEquals("the first, one for it alone, and one for the others", 3, link.opened.get())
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
            override fun kill() = Unit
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
