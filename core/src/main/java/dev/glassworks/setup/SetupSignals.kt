/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.PanelApproval
import java.util.concurrent.CopyOnWriteArrayList

/** Going back to a finished step closes the invitation but keeps any removal warning for the return. */
internal enum class ApprovalStep { CODE, STEPS, AWAY, END }

/**
 * Live Home Assistant ↔ panel signals for the setup screen, fed by the ESPHome device (PanelDevice)
 * from API connection threads. Listeners run on the main thread.
 */
object SetupSignals {
    /** An opaque marker keeps a late detach from closing the next activity's invitation. */
    private var owner: Any? = null
    @Volatile internal var invitation: PanelApproval.Window? = null
        private set

    /** Back ends permission to add. The result of a tap already accepted still belongs to this setup. */
    private var closed: PanelApproval.Window? = null
    private var removal: String? = null

    @Synchronized internal fun differentEntry(marker: Any) = removal.takeIf { owner === marker }

    @Synchronized internal fun screen(marker: Any, step: ApprovalStep) {
        if (owner !== marker && step != ApprovalStep.CODE) return
        when (step) {
            ApprovalStep.CODE -> {
                if (owner === marker && invitation?.atSteps == false) return
                if (owner !== marker) removal = null
                owner = marker
                closed = null
                invitation = PanelApproval.Window(::notice)
            }
            ApprovalStep.STEPS -> invitation?.atSteps = true
            ApprovalStep.AWAY -> invitation?.let {
                closed = it
                invitation = null
            }
            ApprovalStep.END -> forgetApproval()
        }
    }

    /** The add finishes on a worker. A result from a closed invitation mustn't reach the next setup. */
    @Synchronized private fun notice(window: PanelApproval.Window) {
        if (window !== invitation && window !== closed) return
        removal = (window.notice as? PanelApproval.Notice.Different)?.entry
        changed()
    }

    private fun forgetApproval() {
        owner = null
        invitation = null
        closed = null
        removal = null
    }

    /** A client whose Hello said "Home Assistant" connected in this process (also HA's discovery probe). */
    @Volatile var haHello = false
        private set

    /** Home Assistant subscribed to the panel's states in this process: it has added the panel. */
    @Volatile var haSubscribed = false
        private set

    /** What the phone that scanned the panel's sign-in code did last, [at] a moment since boot. One per event: the same again is new. */
    class PhoneSignIn(val did: SignInServer.Phone, val at: Long)

    /**
     * Goes with the sign-in code on the panel's screen (`/signin?<this>`), so the screen follows the phone that scanned this
     * very code and nobody else's visit to the page. **It decides only what the screen says, never who may sign in:** anybody
     * on the network can sign in without it, and it's no secret. Six letters, so that the code keeps its size.
     */
    @Volatile var code: String = newCode()
        private set

    private fun newCode(): String = java.security.SecureRandom().let { r -> String(CharArray(6) { LETTERS[r.nextInt(LETTERS.length)] }) }
    private const val LETTERS = "abcdefghijkmnpqrstuvwxyz23456789"

    /** The code leads to another home now. */
    @Synchronized fun otherHome() { forgetApproval(); phone = null; code = newCode() }

    /** The Home Assistant that had the panel doesn't any more: what comes next is another one's. */
    fun placeEnded() { haHello = false; haSubscribed = false; notifyChanged() }

    /** Called every so often: a phone that opened the page and never came back has run out by itself. */
    fun tick() { phone?.let { if (it.did == SignInServer.Phone.OPENED && SystemClock.elapsedRealtime() - it.at >= SetupTimes.PHONE_MS) onPhone(SignInServer.Phone.RAN_OUT) } }

    /** Null while no phone has opened the code, and once the panel is signed in. */
    @Volatile var phone: PhoneSignIn? = null
        private set

    /** [did] null: the panel is signed in, however that came. Any thread. */
    fun onPhone(did: SignInServer.Phone?) {
        if (did == null && phone == null) return
        // A new one only when a new code comes: whoever is still at it with the one on the screen is followed to the end.
        if (did != SignInServer.Phone.OPENED) code = newCode()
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
