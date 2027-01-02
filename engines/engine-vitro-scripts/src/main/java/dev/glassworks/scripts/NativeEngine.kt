/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

/** How one run of a script ended. */
enum class Ending {
    /** It has an answer. */
    OK,

    /** The space itself threw, which only a mistake of ours does. */
    THREW,

    /** It asked for something only a browser's page has. */
    LEFT,

    /** Over its time, the second time too ([ScriptLimits.slowMs]). */
    TIME,

    /** Over the engine's memory, in an engine of its own. */
    MEMORY,

    /** It hung, or the process stopped with it, twice. */
    CRASHED,
}

/**
 * What a run gave. [text]: for [Ending.OK] the answer; for [Ending.LEFT] what it asked for, one of our own words. [reads]: the
 * ids this unit read for the first time. [missing]: those of all it has read that the home had none for.
 */
class Answer(val ending: Ending, val text: String?, val reads: List<String> = emptyList(), val missing: Set<String> = emptySet())

/** Where the engine asks for the states a script reads ([NativeEngine]). Called on the thread of the call under way. */
internal interface EngineHome {
    /** The state called [id] as JSON, or null when there is none. */
    fun state(id: ByteArray): ByteArray?

    /** Gives the engine every state ([NativeEngine.put]), in the home's order. False when it can't. */
    fun all(): Boolean
}

/** One engine (native/src/engine.h), one call at a time. Only [ScriptService]'s process makes one, and the unit tests. */
internal class NativeEngine(memory: Long, home: (NativeEngine) -> EngineHome) {
    private var at = nativeOpen(memory, home(this), SANDBOX)

    /** It ran out of memory once, or a script's work would go on in the next: nothing may run in it any more. */
    var spent = false
        private set

    init { check(at != 0L) } // it has no memory to start with

    fun space(name: ByteArray, source: ByteArray): Boolean = nativeSpace(open(), name, source, SPACE_MS)

    fun put(id: ByteArray, json: ByteArray?): Boolean = nativePut(open(), id, json).also { if (!it) spent = true }

    /** [args] null: those of [reader]'s last call. */
    fun call(space: ByteArray, method: ByteArray, reader: Int, args: ByteArray?, ms: Int, out: Array<ByteArray?>): Int {
        val status = nativeCall(open(), space, method, reader, args, ms, out)
        if (status and SPENT != 0) spent = true
        return status and SPENT.inv()
    }

    fun forget(reader: Int) = nativeForget(open(), reader)
    val bytes: Long get() = nativeBytes(open())

    /** Processor time, in ms, the run under way has had: 0 when none is, or it waits for the home. The one call for another thread. */
    val busy: Int get() = synchronized(closing) { if (at != 0L) nativeBusy(at) else 0 }
    private val closing = Any()

    fun close() = synchronized(closing) {
        if (at != 0L) nativeClose(at)
        at = 0L
    }

    private fun open(): Long = at.also { check(it != 0L) }

    internal companion object {
        private const val SPENT = 8
        private const val SPACE_MS = 1_000

        init {
            // The unit tests' own build of it, for this computer.
            System.getProperty("glassworks.scripts.library")?.let(System::load) ?: System.loadLibrary("scripts")
        }

        private val SANDBOX: ByteArray by lazy { NativeEngine::class.java.getResourceAsStream("sandbox.js")!!.use { it.readBytes() } }

        @JvmStatic private external fun nativeOpen(memory: Long, home: EngineHome, sandbox: ByteArray): Long
        @JvmStatic private external fun nativeClose(at: Long)
        @JvmStatic private external fun nativeSpace(at: Long, name: ByteArray, source: ByteArray, ms: Int): Boolean
        @JvmStatic private external fun nativePut(at: Long, id: ByteArray, json: ByteArray?): Boolean
        @JvmStatic private external fun nativeCall(at: Long, space: ByteArray, method: ByteArray, reader: Int, args: ByteArray?, ms: Int, out: Array<ByteArray?>): Int
        @JvmStatic private external fun nativeForget(at: Long, reader: Int)
        @JvmStatic private external fun nativeBusy(at: Long): Int
        @JvmStatic private external fun nativeBytes(at: Long): Long
    }
}
