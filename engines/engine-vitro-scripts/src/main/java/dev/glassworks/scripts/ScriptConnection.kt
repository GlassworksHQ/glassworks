/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.ComponentName
import android.content.Context
import android.content.Context.BIND_AUTO_CREATE
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** [ScriptService] in its own process. Letting go of it ends the process: nothing else holds an isolated one. */
class ScriptConnection(context: Context, private val service: Class<out ScriptService> = ScriptService::class.java) : ScriptLink {
    private val app = context.applicationContext

    /** Android gives the same binder to the same intent, and two users of one engine would close it on each other. */
    private val name = "engine ${made.incrementAndGet()}"
    private var held: Held? = null

    private class Held : ServiceConnection {
        val came = CountDownLatch(1)
        @Volatile var binder: IBinder? = null
        override fun onServiceConnected(name: ComponentName, service: IBinder) { binder = service; came.countDown() }
        override fun onServiceDisconnected(name: ComponentName) = Unit // the next call finds it gone
        override fun onNullBinding(name: ComponentName) = came.countDown()
        override fun onBindingDied(name: ComponentName) = came.countDown()
    }

    override fun open(): IBinder? {
        close()
        val mine = Held()
        synchronized(this) { held = mine }
        val bound = runCatching { app.bindService(Intent(app, service).setAction(name), mine, BIND_AUTO_CREATE) }.getOrDefault(false)
        if (bound) mine.came.await(START_MS, TimeUnit.MILLISECONDS)
        return mine.binder.also { if (it == null) close() }
    }

    override fun close() {
        val mine = synchronized(this) { held.also { held = null } } ?: return
        runCatching { app.unbindService(mine) }
    }

    private companion object {
        /** The main thread has to hear of it first, and may be busy with a page. */
        const val START_MS = 10_000L
        val made = AtomicInteger()
    }
}
