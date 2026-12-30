/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.view.View

/**
 * How the panel presents an overlay.
 *
 * Its constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end, in a new
 * constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).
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
    init {
        require(timeoutMs?.let { it > 0 } ?: urgent) { "Give a positive timeout in milliseconds or mark the overlay urgent" }
    }
}

/**
 * Call on the main thread. Supply your own view, or let the panel draw text. The panel owns placement,
 * the shard name, close control and timing. A new overlay replaces this shard's previous one. A refusal
 * (rate limit or no screen) returns a dismissed handle.
 * Ordinary views and all text messages sit at the top right, clear of timers, live activities and
 * notifications when space allows. Allow 324 dp of content in a 360 dp card, less on narrow screens.
 * Up to 520 dp in both dimensions the card fills the width with 12 dp margins and 14 dp inner padding.
 * Prefer a flexible width and wrapping text. Tall content scrolls. A wider fixed-width child
 * in the Android view hierarchy makes the card scroll sideways. Handle overflow inside Compose
 * yourself because the host sees only the Compose root. Urgent custom views use the full screen.
 * The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface OverlayHost {
    /** Shows [view] above the dashboard and below voice, timers and setup. */
    public fun show(view: View, options: OverlayOptions): Overlay

    /** Shows a title and message in the panel's style. Always includes a close control on touch panels. */
    public fun showText(title: String, message: String, options: OverlayOptions): Overlay
}

/** One overlay. Main thread. */
public interface Overlay {
    /** Whether the panel is showing it now. False while waiting for Do not disturb to end or for room on the screen. */
    public val isShowing: Boolean

    /** Replaces content and options without extending a running deadline. Does nothing after dismissal. */
    public fun update(view: View, options: OverlayOptions)

    /** Takes it down. Does nothing once it's dismissed. */
    public fun dismiss()
}
