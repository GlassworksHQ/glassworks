/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Socket

/** [ScriptService] with calls that try, from inside its process, what a script that broke out of the engine would. */
class ReachService : ScriptService() {
    override fun binder() = object : ScriptBinder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                WHO -> { reply!!.writeInt(Process.myUid()); reply.writeInt(Process.myPid()) }
                READ -> reply!!.writeString(tried { FileInputStream(data.readString()!!).use { it.read() } })
                WRITE -> reply!!.writeString(tried { File(data.readString()!!).writeText("x") })
                CONNECT -> reply!!.writeString(tried { Socket().use { it.connect(InetSocketAddress("127.0.0.1", data.readInt()), 2_000) } })
                // Its whole size needs a service this process can't reach on Android 8.
                MEMORY -> { reply!!.writeLong(android.os.Debug.getNativeHeapAllocatedSize() / 1024); reply.writeLong(if (android.os.Build.VERSION.SDK_INT >= 29) android.os.Debug.getPss() else 0) }
                DIE -> Process.killProcess(Process.myPid())
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }
    }

    private fun tried(what: () -> Unit): String = try { what(); DONE } catch (e: Exception) { e.javaClass.simpleName }

    companion object {
        const val WHO = IBinder.FIRST_CALL_TRANSACTION + 100
        const val READ = WHO + 1
        const val WRITE = WHO + 2
        const val CONNECT = WHO + 3
        const val DIE = WHO + 4
        const val MEMORY = WHO + 5
        const val DONE = "done"
    }
}
