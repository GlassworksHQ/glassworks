/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** hui-picture-glance-card keeps its configured image when image_entity has no URL. */
internal fun glanceImage(s: EntityState?, image: String?, store: EntityStore): String? {
    when (s?.domain) {
        "image" -> PictureCardView.imageEntityProxyUrl(s.entityId, s)?.let { return it }
        "person" -> s.entityPicture?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    val id = MediaSourceResolver.imageEntityId(image) ?: return image
    return MediaSourceResolver.imageEntityUrl(id, store[id]) ?: image.takeUnless { store.isMissing(id) }
}

/** What hui-image shows with a `state_image`: [url], [listed] for the state or else the card's own image. */
internal class StateImage(val url: String?, val listed: Boolean)

/**
 * hui-image's choice with a `state_image` (hui-image.ts:236-243, frontend 20261125.5): the picture [images] lists for the
 * entity's state ("unavailable" without the entity), else [image]. Only the second gets the default gray while the
 * entity is off. Shared by picture-elements' image, picture-entity and picture-glance.
 */
internal fun stateImage(images: JSONObject, s: EntityState?, image: String?): StateImage {
    val listed = MediaSourceResolver.extractImageUrl(images.opt(s?.state ?: "unavailable"))
    return StateImage(listed ?: image, listed != null)
}

/**
 * The image a picture card hands to hui-image beside its `state_image`: the card's `image`, else for a picture-entity an
 * image entity's or a person's own picture (hui-picture-entity-card.ts:160-189).
 */
internal fun ownCardImage(type: String, s: EntityState?, image: String?): String? = image ?: s?.takeIf { type == "picture-entity" }?.let {
    when (it.domain) {
        "image" -> MediaSourceResolver.imageEntityUrl(it.entityId, it)
        "person" -> it.entityPicture
        else -> null
    }
}

/** Loads a picture card's `state_image` pictures at the size [sized] draws them at (#4500): the newest one asked for shows, and the last stays until it has loaded. */
internal class StateImageLoader(
    private val ctx: VitroCardContext,
    private val sized: SizedPicture,
    private val images: JSONObject,
    /** The card's own image, for a state [images] doesn't list. */
    private val own: (EntityState?) -> String?,
    /** The box for a picture that isn't there ([dev.glassworks.engine.vitro.ui.LoadedPicture.refused]). */
    private val broken: BrokenPicture? = null,
    /** Shows a picture, or none. */
    private val show: (Bitmap?) -> Unit,
) {
    private var request = 0
    private var loading: String? = null
    private var shown: String? = null

    /** The one [sized] was last asked for, there or not. */
    private var asked: String? = null

    fun update(s: EntityState?) {
        val url = resolved(stateImage(images, s, own(s)).url)
        if (url != null && url == loading) return
        val mine = ++request
        loading = null
        broken?.asked(url)
        if (url == null) {
            shown = null
            asked = null
            sized.clear()
            show(null)
        } else if (url != shown || url != asked) {
            // The one that shows is asked for again after another was: [sized] goes on with it, and with its sharper copy.
            loading = url
            asked = url
            val refused = {
                if (mine == request) {
                    // The one before is asked for again when its state is back.
                    shown = null
                    show(null)
                    broken?.show(url)
                }
            }
            sized.load(url, refused = refused) { bmp ->
                if (mine != request) return@load
                loading = null
                if (bmp != null) {
                    shown = url
                    show(bmp)
                }
            }
        }
    }

    /** A `media-source://image/…` picture is its entity's own, as it is now; none while HA has no such entity. */
    private fun resolved(url: String?): String? {
        val id = MediaSourceResolver.imageEntityId(url) ?: return url
        val s = ctx.store[id]
        return if (s != null) MediaSourceResolver.imageEntityUrl(id, s) else url.takeUnless { ctx.store.isMissing(id) }
    }
}

/** The last path segment of [url] ("kitchen.jpg"), decoded; null for a `data:` image, which has no file. */
internal fun pictureFileName(url: String?): String? {
    if (url == null || url.trimStart().startsWith("data:")) return null
    val name = url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
    return runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name).ifBlank { null }
}
