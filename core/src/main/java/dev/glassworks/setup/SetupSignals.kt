/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.auth.SignInServer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Live Home Assistant ↔ panel signals for the setup screen, fed by the ESPHome device (PanelDevice)
 * from API connection threads. Listeners run on the main thread.
 */
object SetupSignals {
    /** A client whose Hello said "Home Assistant" connected in this process (also HA's discovery probe). */
    @Volatile var haHello = false
        private set

    /** Home Assistant subscribed to the panel's states in this process: it has added the panel. */
    @Volatile var haSubscribed = false
        private set

    /** What the phone that scanned the panel's sign-in code did last, [at] a moment since boot. One per event: the same again is new. */
    class PhoneSignIn(val did: SignInServer.Phone, val at: Long)

    /** Null while no phone has opened the code, and once the panel is signed in. */
    @Volatile var phone: PhoneSignIn? = null
        private set

    /** [did] null: the panel is signed in, however that came. Any thread. */
    fun onPhone(did: SignInServer.Phone?) {
        if (did == null && phone == null) return
        phone = did?.let { PhoneSignIn(it, SystemClock.elapsedRealtime()) }
        notifyChanged()
    }

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun onHaHello() {
        if (haHello) return
        haHello = true
        notifyChanged()
    }

    fun onHaSubscribed() {
        haHello = true
        if (haSubscribed) return
        haSubscribed = true
        notifyChanged()
    }

    /** Something else the setup screen shows changed: the setup hotspot (#460). Any thread. */
    fun changed() = notifyChanged()

    private fun notifyChanged() {
        main.post { listeners.forEach { runCatching { it() } } }
    }
}
