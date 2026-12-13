/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.view.View

/**
 * Overlays: views a shard shows over the dashboard, such as a call screen or a doorbell camera. The panel implements
 * it. An overlay stays below voice, timers and the setup screens, and the panel decides where it sits and how it
 * looks around your view. Call on the main thread.
 */
public interface OverlayHost {
    /**
     * Shows [view] over the dashboard. With [wakeScreen] the panel's screen turns on for it; without, it appears the
     * next time the screen is on. [onDismissed] runs on the main thread when it goes, whoever dismissed it (you, the
     * owner, or the panel when the shard stops).
     */
    public fun show(view: View, wakeScreen: Boolean, onDismissed: () -> Unit): Overlay
}

/** One overlay [OverlayHost.show] put up. Main thread. */
public interface Overlay {
    /** Whether it's still up. */
    public val isShowing: Boolean

    /** Replaces its view with [view]. Does nothing once it's dismissed. */
    public fun update(view: View)

    /** Takes it down. Does nothing once it's dismissed. */
    public fun dismiss()
}
