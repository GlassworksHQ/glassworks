/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.view.View

/**
 * How the panel presents an overlay.
 *
 * @property timeoutMs Positive duration in milliseconds, capped at five minutes. Required unless urgent.
 * @property urgent A call or doorbell can interrupt Do not disturb and may omit the timeout.
 * @property wakeScreen Wake the screen when this overlay appears.
 * @property ownDismiss Hide Close on custom views that offer their own [Overlay.dismiss] action. Back still works.
 * @property onDismissed The latest callback runs once on the main thread, including on refusal, replacement and stop.
 */
public class OverlayOptions(
    public val timeoutMs: Long? = null,
    public val urgent: Boolean = false,
    public val wakeScreen: Boolean = false,
    public val ownDismiss: Boolean = false,
    public val onDismissed: () -> Unit = {},
) {
    /** Keeps the original constructor and its Kotlin default arguments for compiled shards. */
    public constructor(
        timeoutMs: Long? = null,
        urgent: Boolean = false,
        wakeScreen: Boolean = false,
        onDismissed: () -> Unit = {},
    ) : this(timeoutMs, urgent, wakeScreen, false, onDismissed)

    init {
        require(timeoutMs?.let { it > 0 } ?: urgent) { "Give a positive timeout in milliseconds or mark the overlay urgent" }
    }
}

/**
 * Call on the main thread. Supply your own view, or let the panel draw text. The panel owns placement,
 * the shard name, close control and timing. A new overlay replaces this shard's previous one. A refusal
 * (rate limit or no screen) returns a dismissed handle.
 */
public interface OverlayHost {
    /** Shows [view] above the dashboard and below voice, timers and setup. */
    public fun show(view: View, options: OverlayOptions): Overlay

    /** Shows a title and message in the panel's style. Always includes Close. */
    public fun showText(title: String, message: String, options: OverlayOptions): Overlay
}

/** One overlay. Main thread. */
public interface Overlay {
    /** Whether the panel is showing it now. False while waiting for Do not disturb to end. */
    public val isShowing: Boolean

    /** Replaces content and options without extending a running deadline. Does nothing after dismissal. */
    public fun update(view: View, options: OverlayOptions)

    /** Takes it down. Does nothing once it's dismissed. */
    public fun dismiss()
}
