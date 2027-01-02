/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.view.View
import java.io.OutputStream

/**
 * Offers an idle screen. The owner chooses one provider on the panel or Manage. The panel and shard-sdk-testing
 * implement it; later SDKs may add members, abstract ones included.
 */
public interface ScreensaverHost {
    /**
     * Register [screensaver] once, during [Shard.start]. Core calls it on the main thread only when it's selected and
     * the panel is idle.
     */
    public fun register(screensaver: Screensaver)
}

/**
 * A shard's idle screen ([ScreensaverHost.register]). Core calls it on the main thread. Later SDKs may add members
 * here, each with a default body, so a screensaver built against this SDK keeps working.
 */
public fun interface Screensaver {
    /**
     * A fresh full-screen view for the idle screen, made with the supplied activity [context]. Read pictures through
     * [media]. Don't wake the display or keep it on. The first touch belongs to Core.
     */
    public fun create(context: Context, media: HomeAssistantMedia): View

    /**
     * The view left the screen, including when the shard stops. Cancel work and drop references to the view and its
     * context here.
     */
    public fun onHidden() {}
}

/**
 * An image from [HomeAssistantMedia.list].
 *
 * @property id Opaque handle valid only for the current listing.
 * @property title Display name supplied by Home Assistant or the image file name. Empty when neither is a plain name.
 */
public class HomeAssistantImage(public val id: String, public val title: String)

/**
 * Read-only access to Home Assistant's media, for screensavers. Core authenticates, browses and downloads from Home
 * Assistant. No sign-in, tokens or download URLs cross into the shard. Requires network in the manifest.
 * Both calls are for a worker thread while visible. Core allows twelve operations per minute per shard.
 * The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface HomeAssistantMedia {
    /**
     * Images directly inside [folderId], a media-source ID such as `media-source://media_source/local/Trips`.
     * Empty selects My media. A new listing replaces the previous one. An unavailable source returns an empty list.
     */
    public fun list(folderId: String): List<HomeAssistantImage>

    /**
     * Fetch one listed image by its [HomeAssistantImage.id]. The caller owns [destination]. Core caps each image
     * at 20 MiB. On false discard any partial output. Downsample the original to fit the screen before drawing.
     */
    public fun copy(id: String, destination: OutputStream): Boolean
}
