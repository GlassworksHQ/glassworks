/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import android.content.Context
import android.content.res.Configuration
import dev.glassworks.KioskPrefs
import org.json.JSONArray
import org.json.JSONObject

/** The screen the dashboard opens on, in the CSS px of its page, and whether it's in dark mode: Home Assistant follows that unless the person chose. */
class HomeScreen(val width: Int = 0, val height: Int = 0, val night: Boolean = true) {
    companion object {
        /** [zoom]: a page zoom of the panel's own ([KioskPrefs.zoom]), 0 for none. */
        fun of(context: Context, zoom: Float = 0f): HomeScreen {
            val m = context.resources.displayMetrics
            val scale = if (zoom > 0f) zoom else m.density
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            return HomeScreen((m.widthPixels / scale).toInt(), (m.heightPixels / scale).toInt(), night)
        }
    }
}

/** What [read] makes of something a home wrote itself, or null: no theme and no dashboard takes the others along. */
internal inline fun <T> orNull(read: () -> T): T? = try { read() } catch (_: Exception) { null } catch (_: StackOverflowError) { null }

/**
 * The dashboards [user] has in a Home Assistant, for setup's pictures of them: which one it opens by itself, its colors, and
 * what each looks like. On a connection somebody else holds: [ask] answers a message with its result, or null. No states.
 */
internal class HomeDashboards(private val user: JSONObject, private val panels: JSONObject, private val screen: HomeScreen, private val ask: (JSONObject) -> Any?) {
    val userId = (user.opt("id") as? String)?.takeIf { it.isNotBlank() }
    private val viewer = Viewer(userId, screen.width, screen.height)

    /** The panel at [path], when it's there for them. */
    private fun panel(path: String) = panels.optJSONObject(path)?.takeIf { user.optBoolean("is_admin") || !it.optBoolean("require_admin") }

    /** The dashboard at [path], when it's one of cards that they may see. */
    fun lovelace(path: String): JSONObject? = panel(path)?.takeIf { it.optString("component_name") == "lovelace" }

    /** Someone made the Overview theirs. Before that, Home Assistant opens its Home in its place. */
    val overviewIsOwn get() = lovelace(OVERVIEW)?.optJSONObject("config") != null

    /**
     * What Home Assistant's bare address opens (its frontend's getDefaultPanel): the person's own choice, else the system's,
     * where there is such a panel for them, else its Home. One from before 2026 has no Home, and opens the Overview.
     */
    val default: String by lazy {
        val chosen = listOf("user", "system").firstNotNullOfOrNull { (data(it, "core")?.opt("default_panel") as? String)?.takeIf(String::isNotBlank) }
        val own = if (panels.has(HOME)) HOME else OVERVIEW
        chosen?.takeIf { panel(it) != null && (it != OVERVIEW || overviewIsOwn) } ?: own
    }

    /** "" for the Home and the Overview, whose names are words of Home Assistant's translations. One without a title goes by its [path]. */
    fun title(path: String): String {
        val panel = panel(path)?.takeIf { path != OVERVIEW && path != HOME } ?: return ""
        val title = (panel.opt("title") as? String).orEmpty().trim()
        // A page of Home Assistant's own, as "energy", has the key of its translation there.
        val key = panel.optString("component_name") !in setOf("lovelace", "custom", "iframe") && KEY.matches(title)
        return (if (key) DashboardOutline.named(title) else title.ifEmpty { path }).take(60)
    }

    fun look(): HomeLook {
        val themes = ask("frontend/get_themes") as? JSONObject
        val own = data("user", "theme")
        return orNull { HomeLook.of(themes, own, screen.night) } ?: HomeLook.of(null, null, screen.night)
    }

    fun config(path: String): JSONObject? =
        ask(JSONObject().put("type", "lovelace/config").put("url_path", if (path == OVERVIEW) JSONObject.NULL else path)) as? JSONObject

    fun outline(config: JSONObject?): DashboardOutline = orNull { DashboardOutline.of(config, viewer) } ?: DashboardOutline.STAND_IN

    /** The one at [path]: Home by its rooms, one of cards by its [config], and anything else by nothing. */
    fun outline(path: String, config: JSONObject? = if (lovelace(path) != null) config(path) else null): DashboardOutline = when {
        lovelace(path) != null -> outline(config)
        path == HOME && panel(path) != null ->
            DashboardOutline.ofRooms(ask("config/area_registry/list") as? JSONArray, ask("config/floor_registry/list") as? JSONArray) ?: DashboardOutline.STAND_IN
        else -> DashboardOutline.STAND_IN
    }

    private fun ask(type: String) = ask(JSONObject().put("type", type))
    private fun data(scope: String, key: String) =
        (ask(JSONObject().put("type", "frontend/get_" + scope + "_data").put("key", key)) as? JSONObject)?.optJSONObject("value")

    companion object {
        /** Home Assistant's own dashboards: the Home it makes up, which opens where nobody chose another, and the Overview. */
        const val HOME = "home"
        const val OVERVIEW = "lovelace"
        private val KEY = Regex("[a-z_]+")
    }
}
