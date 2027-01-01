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

    /** Ends the process, whatever it does. Any thread. */
    fun close()
}

/** What [ScriptProcess] allows. */
class ScriptLimits(
    /** Of processor time for a run that doesn't name its own. */
    val runMs: Int = 50,
    /** Most the engine holds. */
    val memory: Long = 16L shl 20,
    /** A call that takes longer by the clock hangs, and the process is ended. Far more than a run may take: the panel may be busy. */
    val hangMs: Long = 4_000,
    /** How long the process stays with nothing left to run. */
    val idleMs: Long = 30_000,
    /** So many bad ends within [lossWindowMs], the process's own faults and the system's, and everything is given up. */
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
    internal var crashes = 0
    internal val reads = HashSet<String>()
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
    private val watch: ScheduledExecutorService = timer("scripts-watch")
    private val spaces = LinkedHashMap<String, ByteArray>()

    /** Everything below: on [thread] only. */
    private var process: IBinder? = null
    private val units = LinkedHashSet<ScriptUnit>()
    private val waiting = LinkedHashSet<ScriptUnit>()
    private val readers = HashMap<String, MutableSet<ScriptUnit>>()
    private val changed = LinkedHashSet<String>()
    private val losses = ArrayDeque<Long>()

    /** Ran in a call the process stopped in: each runs by itself next, which tells whose fault it is. */
    private val suspects = HashSet<ScriptUnit>()
    private var nextReader = 1
    private var idleSince = 0

    /** What the process has been given, and has to hear of again: written by [thread] or, in a call of its, the one the process asks on. */
    private val given: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var allGiven = false

    /** What a unit has read, in any process. */
    private val watched: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var calling = false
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
        val every = allGiven || EVERY in watched
        val known = ids.filter { every || it in given || it in watched }
        if (known.isNotEmpty()) on { changed += known; work() }
    }

    /** Another home, or the end: everything is forgotten, and the process ends. It can be used again. */
    fun clear() = on { units.toList().forEach { it.over = true; drop(it) }; letGo(); losses.clear() }

    /** The end, for good. */
    fun close() {
        on { units.toList().forEach { it.over = true; drop(it) }; letGo(); closed = true; thread.shutdown(); watch.shutdownNow() }
    }

    private fun on(what: () -> Unit) = try { thread.execute(what) } catch (_: RejectedExecutionException) { }

    private fun drop(unit: ScriptUnit) {
        units -= unit; waiting -= unit; suspects -= unit
        for (id in unit.reads) readers[id]?.let { it -= unit; if (it.isEmpty()) { readers -= id; watched -= id } }
        unit.reads.clear()
        if (process != null && units.isNotEmpty()) call(Wire.FORGET, { writeInt(unit.reader); writeByteArray(unit.space.toByteArray()) }) { }
    }

    /** No units: the process may stay a while, for the next page. */
    private fun idle() {
        if (units.isNotEmpty() || process == null) return
        val since = ++idleSince
        thread.schedule({ if (since == idleSince && units.isEmpty()) letGo() }, limits.idleMs, TimeUnit.MILLISECONDS)
    }

    /** What has changed goes over first, then every unit that waits or read some of it runs, several in a call. */
    private fun work() {
        if (changed.isNotEmpty()) {
            // One nobody has read is new to a unit that went through them all.
            for (id in changed) (readers[id] ?: readers[EVERY])?.let { waiting += it }
            // A process that isn't there asks for what it needs by itself.
            if (process != null && !put(changed.filter { allGiven || it in given })) lost(emptyList())
            changed.clear()
        }
        while (true) {
            val due = waiting.filterNot { it.paused }
            if (due.isEmpty()) return
            if (!up()) return giveUp()
            val next = due.firstOrNull { it in suspects }?.let(::listOf) ?: due.take(TOGETHER)
            waiting -= next.toSet()
            run(next)
        }
    }

    private class Ran(val answers: List<Answer>, val spent: Boolean)

    private fun run(batch: List<ScriptUnit>) {
        val ran = call(Wire.RUN, {
            writeInt(batch.size)
            for (unit in batch) {
                writeInt(unit.reader)
                writeByteArray(unit.space.toByteArray()); writeByteArray(unit.args())
                writeInt(limits.runMs)
            }
        }) {
            val spent = readInt() != 0
            Ran(List(readInt()) {
                val status = readInt()
                val text = createByteArray()?.toString(Charsets.UTF_8)
                Answer(Ending.entries[status], text, createByteArray()?.toString(Charsets.UTF_8)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty())
            }, spent)
        } ?: return lost(batch)
        // The process stops early when its engine is spent or the answers fill a message: the rest runs in the next call.
        if (ran.answers.isEmpty() || ran.answers.size > batch.size) return lost(batch)
        waiting += batch.drop(ran.answers.size)
        for ((unit, answer) in batch.zip(ran.answers)) {
            unit.crashes = 0
            suspects -= unit
            for (id in answer.reads) if (unit.reads.add(id)) { watched += id; readers.getOrPut(id) { LinkedHashSet() } += unit }
            answered(unit, answer)
        }
        if (ran.spent) letGo()
    }

    private fun answered(unit: ScriptUnit, answer: Answer) {
        if (unit.over) return
        if (answer.ending != Ending.OK && answer.ending != Ending.THREW) { unit.over = true; drop(unit) }
        unit.answered(answer)
    }

    /** The process stopped or hung while [batch] ran. Once may be the system's doing; twice, the second time alone, is the script's. */
    private fun lost(batch: List<ScriptUnit>) {
        letGo()
        losses += System.nanoTime() / 1_000_000
        suspects += batch
        for (unit in batch) {
            if (++unit.crashes >= 2 && batch.size == 1) answered(unit, Answer(Ending.CRASHED, null)) else waiting += unit
        }
    }

    /** The process doesn't come, or keeps stopping: nothing runs scripts here any more. */
    private fun giveUp() {
        letGo()
        waiting.clear()
        for (unit in units.toList()) answered(unit, Answer(Ending.CRASHED, null))
    }

    /** A process that is ready: the one there is, or a new one with every space. */
    private fun up(): Boolean {
        while (process?.isBinderAlive != true) {
            if (process != null) letGo()
            while (losses.isNotEmpty() && System.nanoTime() / 1_000_000 - losses.first() > limits.lossWindowMs) losses.removeFirst()
            if (losses.size >= limits.losses) return false
            process = link.open()?.also { new -> runCatching { new.linkToDeath(noted, 0) } }
            starts++
            if (process == null || !start()) lost(emptyList())
        }
        return true
    }

    /** Nothing to do then: but only a process that somebody listens for is known to be gone ([IBinder.isBinderAlive]). */
    private val noted = IBinder.DeathRecipient { }

    private fun start(): Boolean =
        call(Wire.OPEN, { writeStrongBinder(Asked()); writeLong(limits.memory) }) { readInt() == 1 } == true &&
            spaces.all { (name, source) -> call(Wire.SPACE, { writeByteArray(name.toByteArray()); writeByteArray(source) }) { readInt() == 1 } == true }

    private fun letGo() {
        if (process == null) return
        process = null
        given.clear()
        allGiven = false
        link.close()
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
            if (call(Wire.PUT, { writeInt(part.size); for ((id, json) in part) { writeByteArray(id); writeByteArray(json) } }) { readInt() == 1 } != true) return false
        }
        return true
    }

    /** A state too long for one message is one no script gets: read, it sends the script to a browser. */
    private fun stateOf(id: String): ByteArray? = home.state(id)?.let { if (it.size > Wire.MESSAGE) TOO_LONG else it }

    /** One call, and its answer; null when the process is gone or hung, which [ScriptLink.close] then ended. */
    private fun <T : Any> call(code: Int, write: Parcel.() -> Unit, read: Parcel.() -> T?): T? {
        val at = process ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val hang = watch.schedule({ link.close() }, limits.hangMs, TimeUnit.MILLISECONDS)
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
                    given += id // before it's read: a change from here on goes over
                    reply.writeByteArray(stateOf(id))
                }
                Wire.PART -> part(data.readInt(), reply)
                else -> return false
            }
            return true
        }

        private var ids: List<String> = emptyList()

        private fun part(from: Int, reply: Parcel) {
            if (from == 0) { allGiven = true; ids = home.ids() }
            if (from !in 0..ids.size) { reply.writeInt(ScriptBinder.CANNOT); return reply.writeInt(0) }
            val part = ArrayList<Pair<ByteArray, ByteArray>>()
            var size = 0
            var i = from
            while (i < ids.size && size < Wire.MESSAGE) {
                stateOf(ids[i])?.let { part += ids[i].toByteArray() to it; size += it.size + ids[i].length }
                i++
            }
            reply.writeInt(if (i < ids.size) i else ScriptBinder.ALL_GIVEN)
            reply.writeInt(part.size)
            for ((id, json) in part) { reply.writeByteArray(id); reply.writeByteArray(json) }
        }
    }

    companion object {
        /** In [Answer.reads]: the unit went through every state there is. */
        const val EVERY = "*"

        /** Units in one call: one trip costs about as much as running a card's scripts. */
        private const val TOGETHER = 16

        /** Every part of it is withheld. */
        private val TOO_LONG = """{"attributes":{},"withheld":{"state":["entity_id","state","attributes","last_changed","last_updated","context"]}}""".toByteArray()

        /** One thread, which ends when it has had nothing to do for a while. */
        private fun timer(name: String): ScheduledExecutorService =
            ScheduledThreadPoolExecutor(1) { Thread(it, name).apply { isDaemon = true } }.apply {
                setKeepAliveTime(10, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
                removeOnCancelPolicy = true
            }
    }
}
