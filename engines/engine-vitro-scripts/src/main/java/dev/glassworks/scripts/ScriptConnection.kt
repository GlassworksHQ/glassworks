/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.ComponentName
import android.content.Context
import android.content.Context.BIND_AUTO_CREATE
import android.content.Context.BIND_IMPORTANT
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import dev.glassworks.platform.Platform
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** [ScriptService] in its own process, which ends when the last connection lets go of it: nothing else holds an isolated one. */
class ScriptConnection(context: Context, private val service: Class<out ScriptService> = ScriptService::class.java) : ScriptLink {
    private val app = context.applicationContext

    private var held: Held? = null
    @Volatile private var user: SharedProcess.User? = null

    private inner class Held : ServiceConnection {
        val came = CountDownLatch(1)
        val bound = AtomicBoolean(true)
        @Volatile var binder: IBinder? = null

        /** Its process was told to end. */
        @Volatile var ending = false
        override fun onServiceConnected(name: ComponentName, service: IBinder) { binder = service; came.countDown() }
        /** The process is gone, which the next call finds. Bound any longer, Android would start an empty one in its place. */
        override fun onServiceDisconnected(name: ComponentName) = Thread({ release(this) }, "scripts-gone").start()
        override fun onNullBinding(name: ComponentName) = came.countDown()
        override fun onBindingDied(name: ComponentName) { came.countDown(); release(this) }
    }

    /** Whoever held the process for this lets go only once it's here. */
    override fun open(): IBinder? {
        val last = kept.getAndSet(null)
        try { return bind() } finally { if (last !== this) last?.close() }
    }

    override fun keep(ms: Long) {
        kept.getAndSet(this)?.let { if (it !== this) it.close() }
        keeper.schedule({ if (kept.compareAndSet(this, null)) close() }, ms, TimeUnit.MILLISECONDS)
    }

    private fun bind(): IBinder? {
        close()
        val me = shared.join(SharedProcess.User(there = { synchronized(this) { held }?.binder?.pingBinder() }, letGo = { synchronized(this) { held }?.let(::release) }))
        user = me
        shared.letGoOfGone(me)
        val mine = Held()
        synchronized(this) { held = mine }
        // A name of its own each time: while another page keeps the service, Android gives the same intent its old binder again, whose engine is closed.
        val intent = Intent(app, service).setAction("engine ${made.incrementAndGet()}")
        // The main thread would only hear of it once the page is built.
        val bound = runCatching { Platform.bindService(app, intent, mine, FLAGS) }.getOrDefault(false)
        val inTime = !bound || mine.came.await(START_MS, TimeUnit.MILLISECONDS)
        mine.binder?.let { return it }
        close()
        if (!inTime) shared.nothingCame(me)
        SystemClock.sleep(ANEW_MS) // for all who let go of it now, before anybody asks again
        return null
    }

    override fun close() {
        synchronized(this) { held }?.let(::release)
        user?.let(shared::leave)
    }

    override val endedForAnother: Boolean get() = user?.endedForAnother == true
    override fun <T : Any> turn(alone: Boolean, call: () -> T?): T? = shared.turn(user, alone, call)

    override fun kill() {
        val mine = synchronized(this) { held } ?: return
        shared.endsFor(user)
        val nothing = Parcel.obtain()
        runCatching { mine.binder?.transact(Wire.END, nothing, null, IBinder.FLAG_ONEWAY) }
        nothing.recycle()
        mine.ending = true
        close()
    }

    /**
     * Whole before anybody asks for the next one: let go of after that, Android ends the new process as one nobody needs. And of one that has
     * ended only when Android has cleared it away: Android 8 loses count otherwise, and starts none any more for as long as the app runs.
     * Waits for that, so never on the main thread.
     */
    private fun release(mine: Held): Unit = synchronized(this) {
        if (mine.bound.get() && (mine.ending || mine.binder?.pingBinder() == false)) SystemClock.sleep(CLEARED_MS)
        if (held === mine) held = null
        if (mine.bound.compareAndSet(true, false)) runCatching { app.unbindService(mine) }
        mine.came.countDown()
    }

    private companion object {
        /** Before Android 10 the main thread has to hear of it first, and may be busy with a page. */
        const val START_MS = 10_000L
        const val ANEW_MS = 300L

        /** Android hears of a process's end a few milliseconds after the app, later on a busy panel, and starts another in its place after a second. */
        const val CLEARED_MS = 250L

        /** As important as the app that waits for it: on a busy device it starts in a third of the time, and scrolling is no worse for it. */
        const val FLAGS = BIND_AUTO_CREATE or BIND_IMPORTANT
        val made = AtomicInteger()

        /** The one that holds the process while no page has it: one is enough. */
        val kept = AtomicReference<ScriptConnection?>()
        val keeper = ScriptProcess.timer("scripts-kept")
        val shared = SharedProcess()
    }
}
