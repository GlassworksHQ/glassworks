/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.cards.MediaControlCardView as Player
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** A folder or item as its player names it. Both go back to Home Assistant exactly as they came. */
internal data class MediaId(val type: String, val id: String)

/**
 * ha-panel-media-browser's address: the player, then one segment of `type,id` for each folder on the way. What this can't
 * read (this device as the player, a search, a text to speech page, manual entry) is Home Assistant's page, before anything is asked.
 */
internal data class MediaRoute(val player: String, val folders: List<MediaId> = emptyList()) {
    val parent: MediaRoute? get() = if (folders.isEmpty()) null else copy(folders = folders.dropLast(1))

    fun child(id: MediaId) = copy(folders = folders + id)

    /** `createMediaPanelUrl`. */
    val path: String get() = folders.joinToString("", "$ROOT$player") { "/" + encode("${it.type},${it.id}") }

    companion object {
        private const val ROOT = "/media-browser/"
        private const val TTS = "media-source://tts/"
        private const val MANUAL = "__MANUAL_ENTRY__"

        fun parse(url: String): MediaRoute? = runCatching {
            val uri = URI(url)
            val path = uri.rawPath?.takeIf { it.startsWith(ROOT) && uri.rawQuery == null && uri.rawFragment == null } ?: return null
            // Split before decoding: a content id has slashes of its own, and commas after the first.
            val parts = path.substring(ROOT.length).split('/')
            val player = decode(parts[0]) ?: return null
            if (!player.startsWith("media_player.") || !HaDashboardClient.isValidEntityId(player)) return null
            MediaRoute(player, parts.drop(1).map { part ->
                val text = decode(part) ?: return null
                val comma = text.indexOf(',')
                if (comma < 0) return null
                MediaId(text.substring(0, comma), text.substring(comma + 1)).takeIf(::ours) ?: return null
            })
        }.getOrNull()

        /** Not text to speech or manual entry, which have a page of their own in Home Assistant. */
        fun ours(id: MediaId) = !id.id.startsWith(TTS) && !id.id.startsWith(MANUAL)

        /** decodeURIComponent: a plus is a plus, and bytes that aren't UTF-8 are no address. */
        private fun decode(part: String): String? = URLDecoder.decode(part.replace("+", "%2B"), "UTF-8")
            .takeUnless { '\uFFFD' in it && !part.contains("%EF%BF%BD", ignoreCase = true) }

        /** encodeURIComponent. */
        private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
            .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")
    }
}

/** Whether Home Assistant lets [this] player be browsed. An unavailable one lists no features, and its page says so. */
internal fun EntityState.canBrowse() = state == "unavailable" || Player.featuresOf(this) and Player.BROWSE_MEDIA != 0

/** A media card's own Browse button. Only a page opened from it is Vitro's to draw, and only for that player. */
internal fun VitroCardContext.browseMedia(player: String) {
    session.browsedPlayer = player
    navigate(MediaRoute(player).path)
}

/** Shows [route]'s folder over this view, in the panel that shows its player when there is one. */
internal fun VitroView.showMediaPanel(route: MediaRoute, frontend: (String) -> Unit): Boolean {
    val ctx = cardContext(headerTheme(), viewIndex = -1) ?: return false
    if (ctx.store[route.player]?.canBrowse() != true) return false
    if (HaText.ui("ui.components.media-browser.media-player-browser").isEmpty()) return false
    (nativePanel as? MediaPanelView)?.takeIf { it.player == route.player }?.let {
        it.open(route)
        return true
    }
    mountPanel(MediaPanelView(ctx, route, frontend))
    return true
}
