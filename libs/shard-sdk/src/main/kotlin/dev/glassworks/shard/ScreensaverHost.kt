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

/**
 * An image from [MediaPhotos.list].
 *
 * @property id Opaque handle valid only for the current listing.
 * @property title Display name supplied by Home Assistant or the image file name.
 */
public class MediaPhoto(public val id: String, public val title: String)

/**
 * Read-only media for screensavers. Core authenticates, browses and downloads from Home Assistant.
 * No sign-in, tokens or download URLs cross into the shard. Requires network in the manifest.
 * Both calls are for a worker thread while visible. Core allows twelve operations per minute per shard.
 */
public interface MediaPhotos {
    /**
     * Images directly inside [folderId], a media-source ID such as `media-source://media_source/local/Trips`.
     * Empty selects My media. A new listing replaces the previous one. An unavailable source returns an empty list.
     */
    public fun list(folderId: String): List<MediaPhoto>

    /**
     * Fetch one listed image by its [MediaPhoto.id]. The caller owns [destination]. Core caps each image
     * at 20 MiB. On false discard any partial output. Downsample the original to fit the screen before drawing.
     */
    public fun copy(id: String, destination: OutputStream): Boolean
}
