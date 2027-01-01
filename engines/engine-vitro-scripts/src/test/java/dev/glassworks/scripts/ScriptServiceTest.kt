/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

/** When the process ends, and when nobody holds it any more. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ScriptServiceTest {
    private val name = ComponentName("dev.glassworks", "ScriptService")

    /** A system that only notes who is bound. */
    private class System(base: Context) : ContextWrapper(base) {
        val bound = ArrayList<ServiceConnection>()
        override fun getApplicationContext(): Context = this
        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            bound += conn
            conn.onServiceConnected(ComponentName("dev.glassworks", "ScriptService"), Binder())
            return true
        }
        override fun unbindService(conn: ServiceConnection) { check(bound.remove(conn)) { "it isn't bound" } }
    }

    @Test fun `the process stays while another connection uses it`() {
        val service = Robolectric.buildService(ScriptService::class.java).create().get()
        val (one, two) = listOf(Intent("one"), Intent("two"))
        service.onBind(one); service.onBind(two)
        service.onUnbind(one)
        assertFalse("the other's engine went with it", ShadowProcess.wasKilled(Process.myPid()))
        service.onUnbind(two)
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test fun `a process that's gone is let go of, or Android starts an empty one`() {
        val system = System(RuntimeEnvironment.getApplication())
        val connection = ScriptConnection(system)
        assertNotNull(connection.open())
        system.bound.single().onServiceDisconnected(name)
        assertEquals(0, system.bound.size)
        connection.close()
        assertNotNull(connection.open())
        connection.kill()
        assertEquals(0, system.bound.size)
    }
}
