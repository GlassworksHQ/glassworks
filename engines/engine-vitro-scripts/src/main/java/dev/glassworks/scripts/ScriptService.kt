/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel

/**
 * The engine in a process of its own that Android gives no rights (`isolatedProcess`): a user id of its own, none of the
 * app's files or permissions, no network. It holds no token and no connection, and can only answer [ScriptProcess].
 *
 * Glassworks' app classes do nothing when a process starts, so this one runs none of the app.
 */
open class ScriptService : Service() {
    /** The tests' own also tries what the process can reach. */
    internal open fun binder() = ScriptBinder()

    private val bound = HashMap<String?, ScriptBinder>()

    /** An engine for each [ScriptConnection], whose intents differ. */
    override fun onBind(intent: Intent): IBinder = binder().also { bound[intent.action] = it }

    /** Nobody is left: nothing may outlive that, least of all a script that hangs. While another connection is there, its engine goes on. */
    override fun onUnbind(intent: Intent): Boolean {
        val gone = bound.remove(intent.action)
        if (bound.isEmpty()) android.os.Process.killProcess(android.os.Process.myPid()) else gone?.let { Thread(it::close, "scripts-close").start() }
        return false
    }
}

/** The calls [ScriptProcess] makes, and the two it takes back while one is under way. */
internal object Wire {
    const val OPEN = IBinder.FIRST_CALL_TRANSACTION
    const val SPACE = OPEN + 1
    const val PUT = OPEN + 2
    const val RUN = OPEN + 3
    const val FORGET = OPEN + 4

    /** What the process is busy with, asked while a call is under way: the place of the unit in [RUN]'s list, or -1, and [NativeEngine.busy]. */
    const val NOW = OPEN + 5

    /** The end of the process, whatever it does. Nobody waits for it. */
    const val END = OPEN + 6

    /** The engine goes with all it was given; the process stays. */
    const val CLOSE = OPEN + 7

    /** Back to the app: one state, and a part of all of them. */
    const val STATE = OPEN
    const val PART = OPEN + 1

    /** What one message carries, well under Android's 1 MB for everything a process has under way. */
    const val MESSAGE = 200_000
}

internal open class ScriptBinder : Binder() {
    @Volatile private var engine: NativeEngine? = null
    private var home: IBinder? = null
    @Volatile private var running = -1

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == Wire.END) { end(); return true }
        if (code !in Wire.OPEN..Wire.NOW && code != Wire.CLOSE || reply == null) return super.onTransact(code, data, reply, flags)
        if (code == Wire.NOW) { now(reply); return true } // not in turn: a script may hang in the call that is
        synchronized(this) { answer(code, data, reply) }
        return true
    }

    internal open fun end() = android.os.Process.killProcess(android.os.Process.myPid())

    private fun now(reply: Parcel) {
        val at = running
        val busy = engine?.busy ?: 0
        reply.writeInt(if (at == running) at else -1)
        reply.writeInt(busy)
    }

    fun close() = synchronized(this) { engine?.close(); engine = null; home = null }

    private fun answer(code: Int, data: Parcel, reply: Parcel) {
        if (code == Wire.CLOSE) { close(); return reply.writeInt(1) }
        if (code == Wire.OPEN) {
            home = data.readStrongBinder()
            val memory = data.readLong()
            engine?.close()
            engine = null
            engine = runCatching { NativeEngine(memory) { App(it) } }.getOrNull()
            reply.writeInt(if (engine != null) 1 else 0)
            return
        }
        // None, or spent: the app starts a new process.
        val e = engine?.takeUnless { it.spent }
        if (e == null) { reply.writeInt(GONE); return reply.writeInt(0) }
        when (code) {
            Wire.SPACE -> {
                val name = data.createByteArray()
                val source = data.createByteArray()
                reply.writeInt(if (name != null && source != null && e.space(name, source)) 1 else 0)
            }
            Wire.PUT -> {
                put(e, data)
                reply.writeInt(if (e.spent) GONE else 1)
            }
            Wire.RUN -> run(e, data, reply)
            Wire.FORGET -> {
                val reader = data.readInt()
                // The space may keep something for it too.
                e.call(data.createByteArray()!!, FORGET, reader, NOTHING, FORGET_MS, arrayOfNulls(2))
                e.forget(reader)
                reply.writeInt(1)
            }
        }
    }

    private fun put(e: NativeEngine, data: Parcel) = repeat(data.readInt()) { data.createByteArray()?.let { id -> e.put(id, data.createByteArray()) } }

    private class Turn(val reader: Int, val space: ByteArray, val args: ByteArray?, val ms: Int)

    /** The units, and then the states that have changed, which they see. */
    private fun run(e: NativeEngine, data: Parcel, reply: Parcel) {
        val units = List(data.readInt()) { Turn(data.readInt(), data.createByteArray()!!, data.createByteArray(), data.readInt()) }
        put(e, data)
        val done = ArrayList<Pair<Int, Array<ByteArray?>>>()
        var size = 0
        for ((place, unit) in units.withIndex()) {
            if (e.spent || size > Wire.MESSAGE) break // the app asks again for those without an answer
            val out = arrayOfNulls<ByteArray>(2)
            running = place
            done += e.call(unit.space, RUN, unit.reader, unit.args, unit.ms, out) to out
            running = -1
            size += out.sumOf { it?.size ?: 0 }
        }
        reply.writeInt(if (e.spent) 1 else 0)
        reply.writeInt(done.size)
        for ((status, out) in done) { reply.writeInt(status); out.forEach(reply::writeByteArray) }
    }

    /** The states, asked of the app in the middle of a call. */
    private inner class App(private val engine: NativeEngine) : EngineHome {
        override fun state(id: ByteArray): ByteArray? = ask(Wire.STATE, { writeByteArray(id) }) { createByteArray() }

        override fun all(): Boolean {
            var from = 0
            while (from >= 0) from = ask(Wire.PART, { writeInt(from) }) {
                val next = readInt()
                repeat(readInt()) { engine.put(createByteArray()!!, createByteArray()) }
                next
            }
            return from == ALL_GIVEN
        }

        private fun <T> ask(code: Int, write: Parcel.() -> Unit, read: Parcel.() -> T): T {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.write()
                home!!.transact(code, data, reply, 0)
                return reply.read()
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    internal companion object {
        const val GONE = -1
        private const val FORGET_MS = 50
        private val RUN = "run".toByteArray()
        private val FORGET = "forget".toByteArray()
        private val NOTHING = "null".toByteArray()

        /** [Wire.PART]'s next place once there is none, and where it can't give them. */
        const val ALL_GIVEN = -1
        const val CANNOT = -2
    }
}
