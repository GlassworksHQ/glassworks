/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The states scripts may see. Read on a thread of [ScriptProcess]'s, so both must be safe there. */
interface ScriptHome {
    /** The state called [id] as the script sees it, JSON, or null when there is none. What it may not see is left out here. */
    fun state(id: String): ByteArray?

    /** Every id there is, in the home's order. */
    fun ids(): List<String>
}

/** Starts the process and lets go of it. [ScriptConnection] is the real one. */
interface ScriptLink {
    /** The process, started for this; null when it doesn't come. Waits, so never on the main thread. */
    fun open(): IBinder?

    /** Lets go of the process, which then ends. Nothing runs in it. */
    fun close()

    /** As [close], but the process stays for [ms] when nobody else has it: for who opens it next, and gets it at once. */
    fun keep(ms: Long) = close()

    /** Ends the process, whatever it does. Any thread. */
    fun kill()

    /** Somebody else uses the same process, and it has ended because of them since [open]. */
    val endedForAnother: Boolean get() = false

    /** Makes [call], which says null when the process is gone. [alone]: while nobody else who uses the process is in a call of theirs. */
    fun <T : Any> turn(alone: Boolean, call: () -> T?): T? = call()
}

/** What [ScriptProcess] allows. */
class ScriptLimits(
    /** Of processor time for a run. Plenty for a card's scripts where the processor is at its usual speed. */
    val runMs: Int = 50,
    /**
     * And for a unit that needed more once. It runs again by itself: in a process that has just started, or on a processor that has slowed down,
     * a script takes many times what it usually does, and would be over for good.
     */
    val slowMs: Int = 400,
    /** Most the engine holds. */
    val memory: Long = 16L shl 20,
    /**
     * A call that takes longer by the clock hangs, and the process is ended. Far more than it may take: a loop is found by [stuckMs], and the
     * first runs of a new process take seconds on a slow panel that's busy with its page.
     */
    val hangMs: Long = 15_000,
    /** A run that has had this much processor time beyond its own is in a loop inside the engine, where nothing can end it but the process. */
    val stuckMs: Int = 500,
    /** How long the process stays with nothing left to run. */
    val idleMs: Long = 30_000,
    /**
     * So often in a row, within [lossWindowMs], the process doesn't come or isn't there long enough to run anything, and everything is given up.
     * The same if it ends so often within that time as it's given many changed states.
     * And so many bad ends within that time while one unit ran alone, and it is over, whatever it did in between.
     */
    val losses: Int = 6,
    val lossWindowMs: Long = 10 * 60_000,
)

/** One card's scripts, made by [ScriptProcess.unit]. [args] is asked just before each run, on [ScriptProcess]'s thread. */
class ScriptUnit internal constructor(
    internal val reader: Int,
    internal val space: String,
    internal val args: () -> ByteArray,
    internal val answered: (Answer) -> Unit,
) {
    /** It needed more than [ScriptLimits.runMs] once. */
    internal var slow = false

    /** How often the process ended while it ran alone in it, since it last ran well. */
    internal var crashes = 0

    /** It ran out of memory, maybe on what others left: once more, in an engine nobody has used. */
    internal var full = false

    /** How often it did so of late, and when the last time was. */
    internal var fulls = 0
    internal var fullAt = 0L

    /** When the process ended while it ran alone, and while it ran with others. */
    internal val aloneAt = ArrayList<Long>()
    internal val amongAt = ArrayList<Long>()
    internal val reads = HashSet<String>()

    /** The arguments the process numbered [givenTo] has of it. */
    internal var given: ByteArray? = null
    internal var givenTo = 0

    /** It has had an answer, in any process. */
    internal var ran = false
    @Volatile internal var over = false
    @Volatile internal var paused = false
}

/**
 * The app's side of [ScriptService]: runs scripts there, again when a state they read has changed, and replaces the
 * process when it stops, hangs or runs out of memory. One for the whole app.
 *
 * Who uses it brings a *space* ([space]: a script of the app's own that runs the others, native/src/engine.h) and adds
 * *units* to it ([unit]), a card each. Nothing here knows what a unit is. One runs the space's `run` with the arguments of that
 * moment, and hears what came of it on this class's own thread, one run after the other: a later answer is always a newer one.
 * After an ending that isn't OK or THREW it's over and never runs again. No call here waits, so all of them may come from the main
 * thread. With no unit there is no process.
 */
class ScriptProcess(private val link: ScriptLink, private val home: ScriptHome, private val limits: ScriptLimits = ScriptLimits()) {
    private val thread: ScheduledExecutorService = timer("scripts")
    private val watch: ScheduledExecutorService = timer("scripts-watch", 2)
    private val spaces = LinkedHashMap<String, ByteArray>()

    /** Everything below: on [thread] only. */
    private var process: IBinder? = null
    private val units = LinkedHashSet<ScriptUnit>()
    private val waiting = LinkedHashSet<ScriptUnit>()
    private val readers = HashMap<String, MutableSet<ScriptUnit>>()
    private val changed = LinkedHashSet<String>()

    /** What [changed] was told since [thread] last looked, and whether somebody reads it for sure. */
    private val told = LinkedHashMap<String, Boolean>()

    /** States the process has an old version of: they go over before its next run, and not while nobody sees one. */
    private val stale = LinkedHashSet<String>()

    /** When the process didn't come, or ended before it ran anything, since something last ran. */
    private val losses = ArrayDeque<Long>()

    /** Ran in a call the process stopped in, or out of time: each runs by itself next, which tells whose fault it is. */
    private val suspects = HashSet<ScriptUnit>()

    /** When it ended as it was given many changed states. Nobody runs then, and the next one may run well each time: that would go on without end. */
    private val putsAt = ArrayDeque<Long>()
    private var nextReader = 1

    /** Whether anything ran in this process. */
    private var used = false
    private var idleSince = 0

    /** What the process has been given, and has to hear of again: written by [thread] or, in a call of its, the one the process asks on. */
    private val given: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var allGiven = false

    /** What it asked for in the call under way. */
    private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Those of it there are none of. */
    private val none: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What a unit has read, in any process. */
    private val watched: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var calling = false

    /** Units are being made ready or run. */
    @Volatile private var running = false

    /** What each unit of the call under way may take, by its place. */
    @Volatile private var allowed: List<Int> = emptyList()

    /** The place in the call under way of the unit that hangs, or -1. */
    @Volatile private var hung = -1

    /** In the call under way, the process has asked for every state and doesn't have them all yet. */
    @Volatile private var handing = false

    /** The call under way took longer than any may. */
    @Volatile private var late = false
    @Volatile private var closed = false

    /** How many processes it has started, for tests. */
    @Volatile var starts = 0
        private set

    /** Adds the space [name], whose script is [source]. Before the first unit of it. */
    fun space(name: String, source: ByteArray) = on {
        spaces[name] = source
        letGo() // the next process has it
    }

    /** A new unit of [space], which runs now and whenever a state it has read changes. */
    fun unit(space: String, args: () -> ByteArray, answered: (Answer) -> Unit): ScriptUnit =
        ScriptUnit(synchronized(this) { nextReader++ }, space, args, answered).also(::again)

    /** Runs [unit] once more: its arguments are others now. */
    fun again(unit: ScriptUnit) = on {
        if (unit.over) return@on
        // With no unit, nobody said what changed: what the process holds may be old.
        if (units.isEmpty() && process != null) if (allGiven) letGo() else changed += given
        units += unit
        waiting += unit
        work()
    }

    /** Nobody sees [unit]: a run it's due waits until somebody does. */
    fun pause(unit: ScriptUnit, paused: Boolean) {
        if (unit.paused == paused) return
        unit.paused = paused
        if (!paused) on { work() }
    }

    /** [unit] is gone: nothing of it runs, and nothing more is answered. */
    fun remove(unit: ScriptUnit) {
        unit.over = true
        on { drop(unit); idle() }
    }

    /** These states are new, changed or gone. Cheap for those no script has read. Nobody has to call it while there's no unit. */
    fun changed(ids: Collection<String>) {
        // A unit under way may have been made ready for a state the process only asks for later: what's read is known once it's through.
        val later = running
        val some = ids.associateWith(::known).filterValues { later || it }
        if (some.isEmpty()) return
        // All that changes while something runs is one change after it.
        synchronized(told) { val waits = told.isNotEmpty(); for ((id, sure) in some) if (sure || id !in told) told[id] = sure; if (waits) return }
        on {
            val now = synchronized(told) { told.toMap().also { told.clear() } }
            changed += now.filter { (id, sure) -> sure || known(id) }.keys
            work()
        }
    }

    private fun known(id: String) = allGiven || EVERY in watched || id in given || id in watched || id in asked

    /**
     * The end, for good, and nobody hears of anything any more. The process forgets all it was given as soon as the call under way is over.
     * Empty, it stays as long as after the last unit: a page that follows would wait seconds for a new one.
     */
    fun close() {
        closed = true
        on {
            val empty = call(Wire.CLOSE, { }) { readInt() == 1 } == true
            letGo(keep = empty)
            units.toList().forEach { it.over = true; drop(it) }
            spaces.clear()
            watch.shutdownNow()
            thread.shutdownNow() // what was to come after the last unit too, which would keep the thread as long
        }
    }

    private fun on(what: () -> Unit) = try { thread.execute(what) } catch (_: RejectedExecutionException) { }

    private fun drop(unit: ScriptUnit) {
        units -= unit; waiting -= unit; suspects -= unit
        for (id in unit.reads) readers[id]?.let { it -= unit; if (it.isEmpty()) { readers -= id; watched -= id } }
        unit.reads.clear()
        // The last one too: the process may stay for the next page.
        if (process != null && !closed) call(Wire.FORGET, { writeInt(unit.reader); writeByteArray(unit.space.toByteArray()) }) { }
    }

    /** No units: the process may stay a while, for the next page. */
    private fun idle() {
        if (units.isNotEmpty() || process == null) return
        val since = ++idleSince
        thread.schedule({ if (since == idleSince && units.isEmpty()) letGo() }, limits.idleMs, TimeUnit.MILLISECONDS)
    }

    /** What has changed goes over, and every unit that waits or read some of it runs, many in one call. */
    private fun work() {
        if (changed.isNotEmpty()) {
            // One nobody has read is new to a unit that went through them all.
            for (id in changed) {
                readers[id]?.let { waiting += it }
                // One that went through them all names none of them, whoever else does.
                readers[EVERY]?.let { waiting += it }
                // A process that isn't there asks for what it needs by itself.
                if (process != null && (allGiven || id in given)) stale += id
            }
            changed.clear()
        }
        while (!closed) {
            var due = waiting.filterNot { it.paused }
            if (due.isEmpty()) return
            // Every state goes over for those that go through them all, which takes a while: nobody else waits for that.
            if (!allGiven) due = due.filterNot { EVERY in it.reads }.ifEmpty { due }
            val alone = due.firstOrNull { it in suspects }
            if (alone?.full == true && used) letGo()
            if (!up()) return if (closed) Unit else giveUp()
            val states = ArrayList<Pair<ByteArray, ByteArray?>>()
            if (stale.isNotEmpty()) {
                val ids = stale.toList()
                // A few go along with the run. Many have messages of their own.
                if (ids.size <= ALONG) ids.mapTo(states) { it.toByteArray() to stateOf(it) }
                if (states.isEmpty() || states.sumOf { (id, json) -> id.size + (json?.size ?: 0) } > Wire.MESSAGE / 4) {
                    states.clear()
                    stale.clear()
                    if (!put(ids)) { lost(emptyList(), put = true); continue }
                }
            }
            // First words come a few at a time, so a page of many cards isn't empty until the last one has run.
            val group = alone?.let(::listOf) ?: due.take(FIRST).takeIf { first -> first.any { !it.ran } } ?: due.take(TOGETHER)
            running = true
            try { if (run(group, states)) stale.clear() } finally { running = false }
        }
    }

    private class Ran(val answers: List<Answer>, val spent: Boolean)

    /** Runs [due], after the process took [states]. False when nothing went over. */
    private fun run(due: List<ScriptUnit>, states: List<Pair<ByteArray, ByteArray?>>): Boolean {
        val batch = ArrayList<ScriptUnit>()
        val args = ArrayList<ByteArray>()
        var size = 0
        var slowMs = 0L
        for (unit in due) {
            val a = runCatching(unit.args).getOrNull()
            if (a == null || a.size > Wire.MESSAGE) { waiting -= unit; answered(unit, Answer(Ending.LEFT, if (a == null) "arguments" else "size")); continue }
            val more = if (has(unit, a)) 0 else a.size
            if (size + more > Wire.MESSAGE) break // the next call's
            // All of them together mustn't look like a hang.
            if (unit.slow) slowMs += limits.slowMs
            if (batch.isNotEmpty() && slowMs > limits.hangMs / 2) break
            size += more
            batch += unit
            args += a
        }
        if (batch.isEmpty()) return false
        waiting -= batch.toSet()
        allowed = batch.map { if (it.slow) limits.slowMs else limits.runMs }
        val fresh = !used
        used = true
        // Only who has to show that it isn't to blame keeps the other pages waiting.
        val alone = batch.size == 1 && batch[0] in suspects
        val ran = call(Wire.RUN, alone = alone, write = {
            writeInt(batch.size)
            for ((i, unit) in batch.withIndex()) {
                writeInt(unit.reader)
                writeByteArray(unit.space.toByteArray()); writeByteArray(args[i].takeUnless { has(unit, it) })
                writeInt(allowed[i])
            }
            write(states)
        }) {
            val spent = readInt() != 0
            val count = readInt()
            // The process stops early when its engine is spent or the answers fill a message: the rest runs in the next call.
            if (count !in 1..batch.size) null else Ran(List(count) {
                val status = readInt()
                val text = createByteArray()?.toString(Charsets.UTF_8)
                Answer(Ending.entries[status], text, createByteArray()?.toString(Charsets.UTF_8)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty())
            }, spent)
        }
        if (ran == null) { lost(batch, alone); return true }
        losses.clear()
        waiting += batch.drop(ran.answers.size)
        for (i in ran.answers.indices) batch[i].let { it.given = args[i]; it.givenTo = starts; it.ran = true }
        for ((unit, answer) in batch.zip(ran.answers)) {
            // It was there when the process ended again and again, though never alone: others may go wrong with it, so it stays by itself a while.
            if (unit.amongAt.isEmpty() || recent(unit.amongAt).size < AMONG) suspects -= unit
            if (answer.ending == Ending.MEMORY && ran.spent && !(fresh && batch.size == 1) && mayHaveItsOwn(unit)) {
                unit.full = true
                suspects += unit
                waiting += unit
                continue
            }
            unit.crashes = 0
            // Of one that runs again too: the process says it only the first time.
            for (id in answer.reads) if (unit.reads.add(id)) { watched += id; readers.getOrPut(id) { LinkedHashSet() } += unit }
            if (answer.ending == Ending.TIME && !unit.slow) {
                unit.slow = true
                suspects += unit
                waiting += unit
                continue
            }
            unit.full = false
            answered(unit, if (none.isEmpty()) answer else Answer(answer.ending, answer.text, answer.reads, unit.reads.filterTo(HashSet()) { it in none }))
        }
        asked.clear()
        none.clear()
        if (ran.spent) letGo(kill = true)
        return true
    }

    /** Whether the process has [args] of [unit] from an earlier run. */
    private fun has(unit: ScriptUnit, args: ByteArray) = unit.givenTo == starts && (unit.given === args || unit.given.contentEquals(args))

    private fun Parcel.write(states: List<Pair<ByteArray, ByteArray?>>) {
        writeInt(states.size)
        for ((id, json) in states) { writeByteArray(id); writeByteArray(json) }
    }

    /** Each new engine makes all units wait, so one that needs it again and again is over. That's its own doing, and no loss of everyone's. */
    private fun mayHaveItsOwn(unit: ScriptUnit): Boolean {
        val now = System.nanoTime() / 1_000_000
        if (now - unit.fullAt > limits.lossWindowMs) unit.fulls = 0
        unit.fullAt = now
        return ++unit.fulls < MOST_FULL
    }

    private fun answered(unit: ScriptUnit, answer: Answer) {
        if (unit.over || closed) return
        val many = unit.reads.size > MOST_READS
        val told = if (many && answer.ending == Ending.OK) Answer(Ending.LEFT, "size") else answer
        if (told.ending != Ending.OK && told.ending != Ending.THREW) end(unit)
        // What its owner throws is its owner's: nobody else waits for it.
        if (runCatching { unit.answered(told) }.isFailure) end(unit)
    }

    private fun end(unit: ScriptUnit) { unit.over = true; drop(unit) }

    /**
     * The process stopped or hung while [batch] ran, or before anything did. The one it hung with is over. A stop may be the system's doing,
     * which ends it for its memory and has nothing to do with who runs. So each that was there runs by itself next, and one it then stops with
     * twice is over. While every state goes over, which is the longest a process is ever busy, that takes more. Nobody is over for what
     * happened while they didn't run.
     */
    private fun lost(batch: List<ScriptUnit>, alone: Boolean = false, put: Boolean = false) {
        if (!late && hung < 0 && link.endedForAnother) { letGo(); waiting += batch; return }
        val now = System.nanoTime()
        if (alone) batch[0].let { if (!handing) it.crashes++; recent(it.aloneAt) += now }
        val bad = batch.getOrNull(hung) ?: batch.singleOrNull()?.takeIf { late || it.crashes >= ALONE || it.aloneAt.size >= limits.losses }
        hung = -1
        late = false
        letGo(kill = true)
        waiting += batch
        if (bad != null) {
            for (unit in units) unit.amongAt -= bad.amongAt.toSet()
            waiting -= bad
            return answered(bad, Answer(Ending.CRASHED, null))
        }
        suspects += batch
        if (put) putsAt += now else if (batch.isEmpty()) losses += now else if (!alone) batch.forEach { recent(it.amongAt) += now }
    }

    /** [times] without those that are too long ago to count. */
    private fun <T : MutableCollection<Long>> recent(times: T): T = times.apply { val now = System.nanoTime(); removeAll { now - it > limits.lossWindowMs * 1_000_000 } }

    /** The process doesn't come, or doesn't take the states: nothing runs scripts here any more. */
    private fun giveUp() {
        letGo()
        waiting.clear()
        for (unit in units.toList()) answered(unit, Answer(Ending.CRASHED, null))
    }

    /** A process that is ready: the one there is, or a new one with every space. */
    private fun up(): Boolean {
        while (process?.isBinderAlive != true) {
            if (process != null) letGo()
            if (recent(losses).size >= limits.losses || recent(putsAt).size >= limits.losses) return false
            process = link.open()?.also { new -> runCatching { new.linkToDeath(noted, 0) } }
            starts++
            if (closed) return false // [close] comes next, and keeps it for who wants it now
            if (process == null || !start()) lost(emptyList())
        }
        return true
    }

    /** Nothing to do then: but only a process that somebody listens for is known to be gone ([IBinder.isBinderAlive]). */
    private val noted = IBinder.DeathRecipient { }

    private fun start(): Boolean =
        call(Wire.OPEN, { writeStrongBinder(Asked()); writeLong(limits.memory) }) { readInt() == 1 } == true &&
            spaces.all { (name, source) -> call(Wire.SPACE, { writeByteArray(name.toByteArray()); writeByteArray(source) }) { readInt() == 1 } == true }

    private fun letGo(kill: Boolean = false, keep: Boolean = false) {
        if (process == null) return
        process = null
        used = false
        given.clear()
        asked.clear()
        none.clear()
        stale.clear()
        allGiven = false
        if (kill) link.kill() else if (keep) link.keep(limits.idleMs) else link.close()
    }

    private fun put(ids: List<String>): Boolean {
        var i = 0
        while (i < ids.size) {
            val part = ArrayList<Pair<ByteArray, ByteArray?>>()
            var size = 0
            while (i < ids.size && size < Wire.MESSAGE) {
                val json = stateOf(ids[i])
                part += ids[i].toByteArray() to json
                size += (json?.size ?: 0) + ids[i].length
                i++
            }
            if (call(Wire.PUT, { write(part) }) { readInt() == 1 } != true) return false
        }
        return true
    }

    /** A state too long for one message is one no script gets: read, it sends the script to a browser. */
    private fun stateOf(id: String): ByteArray? = runCatching { home.state(id) }.getOrDefault(TOO_LONG)?.let { if (it.size > Wire.MESSAGE) TOO_LONG else it }

    /** One call, and its answer; null when the process is gone or hung, which [ScriptLink.close] then ended. */
    private fun <T : Any> call(code: Int, write: Parcel.() -> Unit, alone: Boolean = false, read: Parcel.() -> T?): T? =
        process?.let { at -> link.turn(alone) { callNow(at, code, write, read) } }

    private fun <T : Any> callNow(at: IBinder, code: Int, write: Parcel.() -> Unit, read: Parcel.() -> T?): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        hung = -1
        late = false
        handing = false
        val hang = watch.schedule({ late = true; link.kill() }, limits.hangMs, TimeUnit.MILLISECONDS)
        val look = if (code == Wire.RUN) watch.scheduleWithFixedDelay({ look(at) }, limits.stuckMs.toLong(), LOOK_MS, TimeUnit.MILLISECONDS) else null
        calling = true
        try {
            data.write()
            if (!at.transact(code, data, reply, 0)) return null
            return reply.read()
        } catch (_: DeadObjectException) {
            return null
        } catch (_: RuntimeException) {
            return null // what it sent can't be read: it isn't ours any more
        } catch (_: android.os.RemoteException) {
            return null
        } finally {
            calling = false
            hang.cancel(false)
            look?.cancel(false)
            data.recycle()
            reply.recycle()
        }
    }

    /** Whether the unit that runs now is past any end: then the process is ended for it, long before [ScriptLimits.hangMs]. */
    private fun look(at: IBinder) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            if (!at.transact(Wire.NOW, data, reply, 0)) return
            val place = reply.readInt()
            if (place < 0 || reply.readInt() <= (allowed.getOrNull(place) ?: limits.slowMs) + limits.stuckMs || !calling) return
            hung = place
            link.kill()
        } catch (_: android.os.RemoteException) {
        } catch (_: RuntimeException) {
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** What the process may ask, and only during a call: the states [home] gives every script. */
    private inner class Asked : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (reply == null || !calling) return false
            when (code) {
                Wire.STATE -> {
                    val id = data.createByteArray()?.toString(Charsets.UTF_8) ?: return false
                    // Before it's read: a change from here on goes over, or runs the unit again. Of those there aren't any only until the call is over.
                    asked += id
                    val json = stateOf(id)
                    if (json != null) given += id else none += id
                    reply.writeByteArray(json)
                }
                Wire.PART -> part(data.readInt(), reply)
                else -> return false
            }
            return true
        }

        private var ids: List<String> = emptyList()

        private fun part(from: Int, reply: Parcel) {
            if (from == 0) { allGiven = true; handing = true; ids = home.ids() }
            if (from !in 0..ids.size) { reply.writeInt(ScriptBinder.CANNOT); return reply.writeInt(0) }
            val part = ArrayList<Pair<ByteArray, ByteArray>>()
            var size = 0
            var i = from
            while (i < ids.size && size < Wire.MESSAGE) {
                stateOf(ids[i])?.let { part += ids[i].toByteArray() to it; size += it.size + ids[i].length }
                i++
            }
            // It has taken in what it was given once it asks for more: so it also asks after the last part.
            if (from == ids.size) handing = false
            reply.writeInt(if (from < ids.size) i else ScriptBinder.ALL_GIVEN)
            reply.writeInt(part.size)
            for ((id, json) in part) { reply.writeByteArray(id); reply.writeByteArray(json) }
        }
    }

    companion object {
        /** In [Answer.reads]: the unit went through every state there is. */
        const val EVERY = "*"

        /** Units in one call: the way there and back costs about as much as running ten cards' scripts. */
        private const val TOGETHER = 128

        /** And while some of them have never run. */
        private const val FIRST = 16

        /** States that go along with a run. */
        private const val ALONG = 32

        /** The process stops with a unit alone so often, one time after the other, and it's the unit's doing. */
        private const val ALONE = 2

        /** And with the same units among others so often within a while, and they go on by themselves. */
        private const val AMONG = 3

        /** The time a unit needs an engine of its own for its memory that it's over. */
        private const val MOST_FULL = 3

        /** Different states one unit has read, over all its runs. One that goes through them all counts as one. */
        private const val MOST_READS = 2_000

        /** Between two looks at a run that takes long. */
        private const val LOOK_MS = 250L

        /** Every part of it is withheld. */
        private val TOO_LONG = """{"attributes":{},"withheld":{"state":["entity_id","state","attributes","last_changed","last_updated","context"]}}""".toByteArray()

        /** Threads that end when they have had nothing to do for a while. */
        internal fun timer(name: String, threads: Int = 1): ScheduledExecutorService =
            ScheduledThreadPoolExecutor(threads) { Thread(it, name).apply { isDaemon = true } }.apply {
                setKeepAliveTime(10, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
                removeOnCancelPolicy = true
            }
    }
}
