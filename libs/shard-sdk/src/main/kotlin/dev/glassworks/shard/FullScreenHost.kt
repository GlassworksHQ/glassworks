/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.view.View

/**
 * The whole screen, for a shard that has something to show for a while ([ShardContext.fullScreen]), such as what's playing.
 * It covers the dashboard and the screensaver, and takes touches. Everything of the panel's stays above it: voice, timers,
 * notifications, setup, the settings menu, and shards' overlays.
 *
 * It isn't a screensaver: it never waits for the panel to be idle, and it doesn't keep the screen awake
 * ([PanelControls.wakeScreen] does). When it goes, the panel is back where the time since the last touch says it should be:
 * the dashboard, or the owner's screensaver.
 *
 * Main thread. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface FullScreenHost {
    /**
     * Whether the shard's screen is up, also while something of the panel's covers it, or while the panel has no activity
     * to show it in yet.
     */
    public val isShowing: Boolean

    /**
     * Shows [screen], in place of this shard's earlier one. False, and nothing changes, when another shard's is up, the
     * shard stopped, or it asked too often: six a minute. Give people a way to close it: a button that calls [close]. Back
     * closes it too.
     */
    public fun show(screen: FullScreen): Boolean

    /** Takes it down. Does nothing when none is up. */
    public fun close()
}

/**
 * What a shard shows full screen ([FullScreenHost.show]). The panel calls it on the main thread. Later SDKs may add members
 * here, each with a default body, so one built against this SDK keeps working.
 */
public interface FullScreen {
    /**
     * A fresh view that fills the screen, made with the supplied activity [context]. Asked for again if Android makes the
     * panel's activity again while the screen is up, after an [onHidden] for the earlier view.
     */
    public fun create(context: Context): View

    /**
     * The view left the screen, for any reason. Cancel its work and drop references to it and its context here. Not called
     * when no view was up, as when the shard closes it before the panel's activity is there: ask [FullScreenHost.isShowing].
     */
    public fun onHidden() {}

    /** A person closed it with Back, after [onHidden]. Don't bring it straight back. */
    public fun onDismissed() {}
}
