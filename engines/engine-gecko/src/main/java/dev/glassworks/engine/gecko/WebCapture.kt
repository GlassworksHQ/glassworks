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
import java.util.WeakHashMap

/** One Gecko page, on the main thread. Reopening the page to requests never revives an ended track. */
internal class WebCapture(
    private val main: Handler,
    private val hasHelper: () -> Boolean,
    private val send: (Long) -> Int,
    private val failed: () -> Unit,
) {
    enum class Cover { SAVER, SCREEN, ACTIVITY, INACTIVE, PANEL }

    private val covers = mutableSetOf<Cover>()
    private var granted = false

    /** A cover can come and go while Android is still asking. */
    private val prompts = mutableSetOf<Prompt>()
    class Prompt

    fun beginPrompt(prompt: Prompt) { prompts += prompt }
    fun finishPrompt(prompt: Prompt) = prompts.remove(prompt) && allowed

    val allowed get() = covers.isEmpty() && pending == null

    private class Stop(val id: Long) {
        var repliesDue = 0
        var retried = false
    }
    private var sequence = 0L
    private var pending: Stop? = null

    /** A reply or timeout from the previous document must never reload the new one. */
    fun newDocument() {
        pending = null
        granted = false
        prompts.clear()
    }

    fun stop() {
        if (pending != null) return
        val stop = Stop(++sequence)
        pending = stop
        stop.repliesDue = send(stop.id)
        main.postDelayed({ if (pending === stop && !stop.retried) retry(stop) }, 750)
    }

    private fun retry(stop: Stop) {
        // The first request may still be starting the event page. Either attempt can confirm the stop.
        stop.retried = true
        stop.repliesDue += send(stop.id)
        main.postDelayed({ if (pending === stop) giveUp() }, 5_000)
    }

    fun answered(id: Long, stopped: Boolean) {
        val stop = pending ?: return
        if (id != stop.id) return
        if (stopped) {
            pending = null
        } else if (--stop.repliesDue == 0) {
            if (stop.retried) giveUp() else retry(stop)
        }
    }

    private fun giveUp() {
        pending = null
        failed()
    }

    fun cover(reason: Cover, hidden: Boolean) {
        if (!hidden) {
            covers.remove(reason)
        } else if (covers.add(reason) && covers.size == 1) {
            // Gecko's revoke also cancels getUserMedia while it waits for Android to enumerate devices.
            // Once granted, a lost port must still trigger the reload fallback.
            if (granted || (prompts.isNotEmpty() && hasHelper())) stop()
            prompts.clear()
            granted = false
        }
    }

    fun grant() { granted = true }
}

/**
 * Android can take over a second to report the display off to views during the lock animation.
 * The activity pauses as sleep begins. A permission dialog pauses it too, with the screen still on.
 */
internal class CaptureVisibility(private val changed: (Activity, Boolean) -> Unit) : Application.ActivityLifecycleCallbacks {
    // The runtime can outlive all its sessions, including a release and a new load during sign-out.
    private val hidden = WeakHashMap<Activity, Boolean>()

    fun isHidden(activity: Activity) = hidden[activity] == true

    private fun update(activity: Activity, covered: Boolean) {
        hidden[activity] = covered
        changed(activity, covered)
    }

    override fun onActivityPaused(activity: Activity) {
        val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) update(activity, true)
    }

    override fun onActivityStopped(activity: Activity) = update(activity, true)
    override fun onActivityResumed(activity: Activity) = update(activity, false)
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
