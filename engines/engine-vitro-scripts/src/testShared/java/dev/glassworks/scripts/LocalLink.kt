/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** [ScriptService]'s process without a process: the real engine behind a binder that can stop, hang or never come. [onRun]: before each call that runs scripts. */
internal class LocalLink(private val onRun: () -> Unit = {}) : ScriptLink {
    val opened = AtomicInteger()

    /** How many cards' scripts ran. */
    val runs = AtomicInteger()
    val threads: MutableSet<Thread> = java.util.Collections.synchronizedSet(HashSet())
    @Volatile var comes = true
    @Volatile private var gone = CountDownLatch(1)

    override fun open(): IBinder? {
        threads += Thread.currentThread()
        opened.incrementAndGet()
        if (!comes) return null
        val mine = CountDownLatch(1)
        gone = mine
        return object : ScriptBinder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                threads += Thread.currentThread()
                if (mine.count == 0L) throw DeadObjectException()
                if (code == Wire.RUN) {
                    val at = data.dataPosition()
                    runs.addAndGet(data.readInt())
                    data.setDataPosition(at)
                    onRun()
                }
                if (mine.count == 0L) throw DeadObjectException()
                return super.onTransact(code, data, reply, flags)
            }
        }
    }

    /** As the system or the app ends the process: nobody is told. */
    override fun kill() = gone.countDown()

    /** Until somebody ends the process. */
    fun hang() = gone.await()
    override fun close() = kill()
}
