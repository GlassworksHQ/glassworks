/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** How ha-media-player-browse shows a class of media (`MediaClassBrowserSettings`, data/media-player.ts). */
internal enum class MediaClass(val key: String, val icon: String, val portrait: Boolean = false, val grid: Boolean = true, val images: Boolean = true) {
    ALBUM("album", "mdi:album", images = false),
    APP("app", "mdi:application"),
    ARTIST("artist", "mdi:account-music"),
    CHANNEL("channel", "mdi:television-classic", portrait = true),
    COMPOSER("composer", "mdi:account-music-outline"),
    CONTRIBUTING_ARTIST("contributing_artist", "mdi:account-music"),
    DIRECTORY("directory", "mdi:folder"),
    EPISODE("episode", "mdi:television-classic", portrait = true),
    GAME("game", "mdi:gamepad-variant", portrait = true, images = false),
    GENRE("genre", "mdi:drama-masks"),
    IMAGE("image", "mdi:image"),
    MOVIE("movie", "mdi:movie", portrait = true),
    MUSIC("music", "mdi:music", grid = false),
    PLAYLIST("playlist", "mdi:playlist-music"),
    PODCAST("podcast", "mdi:podcast", images = false),
    SEASON("season", "mdi:television-classic", portrait = true),
    TRACK("track", "mdi:file-music", grid = false, images = false),
    TV_SHOW("tv_show", "mdi:television-classic", portrait = true, images = false),
    URL("url", "mdi:web", grid = false, images = false),
    VIDEO("video", "mdi:video");

    companion object {
        private val byKey = values().associateBy { it.key }

        /** An integration may send a class the frontend doesn't know. It's a directory from 2027.1, where older pages broke. */
        fun of(key: String?): MediaClass = byKey[key] ?: DIRECTORY
    }
}

/** What a folder and each thing in it have in common. */
internal class MediaItem(
    val title: String, val mediaClass: String, val childClass: String?, val id: MediaId,
    val canPlay: Boolean, val canExpand: Boolean, val canSearch: Boolean, val thumbnail: String?,
) {
    val icon: String get() = MediaClass.of(if (mediaClass == "directory") childClass ?: mediaClass else mediaClass).icon

    /** Its folded title, to filter by: made when somebody types. */
    val folded: String by lazy(LazyThreadSafetyMode.NONE) { fold(title) }

    companion object {
        /** ha-media-player-browse's `normalizeForFilter`: "stefan" finds "Ștefan". */
        fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).filterNot { it in '\u0300'..'\u036F' }.lowercase(Locale.ROOT).trim()

        fun of(o: JSONObject, words: HashMap<String, String> = HashMap()): MediaItem {
            fun text(key: String) = if (o.isNull(key)) "" else o.optString(key)
            // Thousands of songs share a few classes and types.
            fun shared(key: String) = text(key).let { words.getOrPut(it) { it } }
            return MediaItem(
                text("title"), shared("media_class"), shared("children_media_class").ifEmpty { null },
                MediaId(shared("media_content_type"), text("media_content_id")),
                o.optBoolean("can_play"), o.optBoolean("can_expand"), o.optBoolean("can_search"), text("thumbnail").ifEmpty { null },
            )
        }
    }
}

/** One `media_player/browse_media` answer, with only what the page shows. The answer itself isn't kept. [classes]: a search can be narrowed to some. */
internal class MediaFolder(val item: MediaItem, val children: List<MediaItem>, val notShown: Int, val classes: Boolean = false) {
    val look = MediaClass.of(item.childClass)

    companion object {
        /** More than any folder a panel can scroll. Home Assistant's page shows those. */
        const val MOST = 5_000

        /** Null for an answer that isn't a folder, or is too large to keep. */
        fun of(answer: JSONObject?): MediaFolder? {
            if (answer == null || !answer.has("media_class")) return null
            val list = answer.optJSONArray("children")
            val count = list?.length() ?: 0
            if (count > MOST) return null
            val words = HashMap<String, String>()
            val children = (0 until count).mapNotNull { i -> list?.optJSONObject(i)?.let { MediaItem.of(it, words) } }
            return MediaFolder(MediaItem.of(answer, words), children, answer.optInt("not_shown"), (answer.optJSONArray("search_media_classes")?.length() ?: 0) > 0)
        }
    }
}

/** ha-panel-media-browser's three layouts, as its page storage has them. */
internal enum class MediaLayout(val key: String, val icon: String) {
    AUTO("auto", "alpha-a-box-outline"), GRID("grid", "grid"), LIST("list", "list-box-outline");

    fun grid(folder: MediaFolder) = this == GRID || this == AUTO && folder.look.grid

    companion object {
        const val STORED = "mediaBrowserPreferredLayout"
        fun of(stored: String?): MediaLayout = values().firstOrNull { it.key == stored?.trim('"') } ?: AUTO
    }
}
