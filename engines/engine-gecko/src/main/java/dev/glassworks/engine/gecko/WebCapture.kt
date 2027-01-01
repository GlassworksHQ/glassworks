/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.PowerManager

/** One Gecko page, on the main thread. Waking and a touch on the page are separate events. */
internal class WebCapture(
    private val main: Handler,
    private val send: (Long) -> Unit,
    private val failed: () -> Unit,
) {
    enum class Cover { SAVER, BLACKOUT, SCREEN, ACTIVITY, INACTIVE, PANEL }

    private val covers = mutableSetOf<Cover>()
    private var needsTouch = false
    private var granted = false

    /** An Android prompt can outlive a whole sleep, wake and tap. */
    var generation = 0L
        private set

    val allowed get() = !needsTouch && pending == null

    private var sequence = 0L
    private var pending: Long? = null
    private var retry = false

    /** A reply or timeout from the previous document must never reload the new one. */
    fun newDocument() {
        pending = null
        granted = false
        generation++
    }

    fun stop() {
        if (pending == null) sendStop(retrying = false)
    }

    private fun sendStop(retrying: Boolean) {
        val id = ++sequence
        pending = id
        retry = retrying
        send(id)
        // A disconnected port or a stalled frame may never reply. Give a cold event page time to start.
        main.postDelayed({ answered(id, false) }, 750)
    }

    fun answered(id: Long, stopped: Boolean) {
        if (id != pending) return
        pending = null
        if (stopped) return
        if (!retry) return sendStop(retrying = true)
        needsTouch = true
        failed()
    }

    fun cover(reason: Cover, hidden: Boolean) {
        if (!hidden) {
            covers.remove(reason)
        } else if (covers.add(reason) && covers.size == 1) {
            needsTouch = true
            generation++
            if (granted) stop()
            granted = false
        }
    }

    fun touch() {
        if (covers.isEmpty()) needsTouch = false
    }

    fun grant() { granted = true }
}

/**
 * Android can take over a second to report the display off to views during the lock animation.
 * The activity pauses as sleep begins. A permission dialog pauses it too, with the screen still on.
 */
internal class CaptureVisibility(private val hidden: (Activity, Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityPaused(activity: Activity) {
        val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) hidden(activity, true)
    }

    override fun onActivityStopped(activity: Activity) = hidden(activity, true)
    override fun onActivityResumed(activity: Activity) = hidden(activity, false)
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
