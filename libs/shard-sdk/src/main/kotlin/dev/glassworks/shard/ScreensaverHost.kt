/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.view.View
import java.io.OutputStream

/** Offers an idle screen. The owner chooses one provider on the panel or Manage. */
public interface ScreensaverHost {
    /**
     * Register once during [Shard.start]. Core calls [create] on the main thread only when selected
     * and idle. Return a fresh full-screen view using the supplied activity context. Do not wake
     * the display or keep it on. The first touch belongs to Core.
     *
     * Core calls [onHidden] on the main thread when the view leaves the screen, including on stop.
     * Cancel work and drop references to the view and its context there.
     */
    public fun register(create: (Context, MediaPhotos) -> View, onHidden: () -> Unit)
}

/** Read-only access to pictures in Home Assistant's My media while this screensaver is visible. */
public interface MediaPhotos {
    /**
     * Copy one photo from a folder relative to My media (empty for its root), wrapping [index] at
     * the end. Worker thread only. Requires the network declaration. On false discard any partial
     * output. The caller owns [destination]. No credentials or URLs cross into the shard.
     */
    public fun copy(folder: String, index: Int, destination: OutputStream): Boolean
}
