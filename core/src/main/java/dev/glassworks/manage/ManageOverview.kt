/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.settingsText
import dev.glassworks.settings.statusDetail
import dev.glassworks.settings.statusWord
import dev.glassworks.theme.Themes
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.Look
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Overview's body (Uplight, #4449): the panel hangs over its lamp, high when everything works and low when something
 * doesn't, and then what to fix comes first. Its panes are below, each with its switch. The markup is overview.html's.
 */
internal class ManageOverview(private val s: PanelStatus, private val update: PanelUpdate?, private val screen: Screen = Screen.DRAWN, private val csrf: String = "") {

    /** What hangs over the lamp. It's always the drawing first. */
    enum class Screen {
        /** Only the drawing: the Remote page says who may see the screen. */
        DRAWN,
        /** The drawing, and where to allow Remote control. */
        NOT_ALLOWED,
        /** The drawing, and a tap shows the panel's screen as it changes ([ManageRemote], overview.js). */
        LIVE,
    }

    /** What needs a look: its page, where that's known, is the page's one white button. */
    private class Trouble(val headline: String, val title: String, val detail: String, val href: String?)

    private val troubles: List<Trouble> = s.tiles.filter { it.tone == Tile.Tone.PROBLEM }.map { t ->
        Trouble(t.trouble ?: manageText("manage.overview.look", "name" to t.label), "${t.label} · ${t.value}", t.detail, t.href)
    } + s.panes.filter { it.state.kind == PaneState.Kind.PROBLEM || blocked(it) }.map { p ->
        Trouble(manageText("manage.overview.look", "name" to p.title), p.title, p.state.statusDetail.ifEmpty { p.state.statusWord.orEmpty() }, "/" + p.id)
    }

    val headline: String get() = when (troubles.size) {
        // A pane that's on without the hardware for it isn't one to fix, but not everything works either.
        0 -> if (s.panes.any { isOn(it) && it.state.kind == PaneState.Kind.CANT_RUN }) settingsText("settings.overview.running") else manageText("manage.overview.fine")
        1 -> troubles.single().headline
        else -> manageText("manage.panels.needLook", "n" to troubles.size, "count" to troubles.size)
    }

    private fun section(p: PaneRow) = s.sections.firstOrNull { it.id == p.sectionId }
    private fun isOn(p: PaneRow) = section(p)?.master?.let { runCatching(it.value).getOrDefault(false) } == true
    private fun lacksHardware(p: PaneRow) = section(p)?.let { runCatching(it.unavailable).getOrNull() } != null

    /**
     * On, but stopped by something that can be put right: Bluetooth or location is off, a permission is missing. Its status says
     * it can't run ([SettingsSection.status]); what the panel doesn't have is the section's own [SettingsSection.unavailable].
     */
    private fun blocked(p: PaneRow) = p.state.kind == PaneState.Kind.CANT_RUN && isOn(p) && !lacksHardware(p)

    /** How high the lamp stands, 0 to 1. */
    private val height get() = if (troubles.isEmpty()) "1" else ".3"

    /**
     * [chip]: the legacy build's, after the version. [buttons] and [more]: the actions, as forms, and those under More.
     * [switch]: a pane's on/off as a form, or "".
     */
    fun html(chip: String, buttons: String, more: String, switch: (PaneRow, SettingsItem.Switch) -> String): String {
        val head = OVERVIEW.fill(
            "head", "title" to headline, "dot_html" to if (troubles.isEmpty()) dot("ok") else "", "legacy" to if (chip.isEmpty()) "" else " lgm",
            "line" to manageText("manage.overview.uptime", "version" to s.version, "duration" to ManagePages.duration(s.uptimeMs)), "chip_html" to chip,
            "buttons_html" to buttons + OVERVIEW.fill("more", "label" to manageText("manage.overview.more"), "items_html" to more),
        )
        val (w, h) = fit(s.aspect)
        val wall = OVERVIEW.fill(
            "wall", "lamp_html" to """<div class="lamp" style="--h:$height"></div>""", "width" to w.toString(), "height" to h.toString(),
            "mark_html" to PageShell.mark(if (troubles.isEmpty()) Look.DONE else Look.START, "dm"), "facts_html" to (s.tiles.map(::fact) + listOfNotNull(updateReady())).joinToString(""),
            "under_html" to under(),
        )
        // One white button a page: the first problem's that has a page to open.
        val main = troubles.firstOrNull { it.href != null }
        return head + troubles.joinToString("") { alert(it, main = it === main) } + wall + panes(switch)
    }

    /** The line under the drawing. Without scripts the link to Remote is the way to the screen, as for anyone who may only look once. */
    private fun under(): String = when (screen) {
        Screen.DRAWN -> OVERVIEW.fill("under", "about" to manageText("manage.overview.drawing"), "href" to ManageRemote.PATH, "label" to manageText("manage.overview.seeScreen"))
        Screen.NOT_ALLOWED -> OVERVIEW.fill("under", "about" to manageText("manage.overview.allow"), "href" to "/${ManagePages.SECURITY}", "label" to manageText("manage.overview.allowLink"))
        Screen.LIVE -> OVERVIEW.fill("live", "about" to manageText("manage.overview.drawing"), "href" to ManageRemote.PATH, "label" to manageText("manage.nav.remote"),
            "csrf" to csrf, "words" to overviewWords().toString())
    }

    private fun alert(t: Trouble, main: Boolean): String {
        val open = t.href?.let { OVERVIEW.fill("link", "style" to if (main) " primary" else "", "href" to it, "label" to manageText("manage.overview.openSettings")) }.orEmpty()
        return OVERVIEW.fill(
            "alert", "title" to t.title, "detail_html" to if (t.detail.isEmpty()) "" else OVERVIEW.fill("line", "text" to t.detail),
            "buttons_html" to OVERVIEW.fill("link", "style" to "", "href" to "/log?level=warning", "label" to manageText("manage.overview.seeLog")) + open,
        )
    }

    private fun fact(t: Tile): String {
        // All fine needs no dot of its own: the headline has it.
        val dot = when (t.tone) { Tile.Tone.PROBLEM -> dot("bad"); Tile.Tone.WORKING -> dot("work"); else -> "" }
        return if (t.href == null) OVERVIEW.fill("fact", "label" to t.label, "dot_html" to dot, "value" to t.value, "detail" to t.detail)
        else OVERVIEW.fill("factlink", "href" to t.href, "label" to t.label, "dot_html" to dot, "value" to t.value, "detail" to t.detail)
    }

    /** A newer version, when the panel knows of one: that it's up to date it can't know for sure, so nothing says so. */
    private fun updateReady(): String? = update?.version?.let {
        OVERVIEW.fill("fact", "label" to manageText("manage.overview.updateLabel"), "dot_html" to "", "value" to manageText("manage.panels.updateReady", "version" to it), "detail" to "")
    }

    private fun panes(switch: (PaneRow, SettingsItem.Switch) -> String): String {
        if (s.panes.isEmpty()) return ""
        val tiles = s.panes.joinToString("") { p ->
            val kind = p.state.kind
            val stopped = blocked(p)
            val master = section(p)?.master?.takeIf { kind != PaneState.Kind.CANT_RUN || stopped }
            OVERVIEW.fill(
                "pane", "state" to when (kind) { PaneState.Kind.RUNNING, PaneState.Kind.PROBLEM -> "on"; PaneState.Kind.CANT_RUN -> if (stopped) "on" else "no"; else -> "off" },
                "icon_html" to icon(p.id), "switch_html" to master?.let { switch(p, it) }.orEmpty(), "href" to "/" + p.id, "name" to p.title,
                "dot_html" to if (kind == PaneState.Kind.PROBLEM || stopped) dot("bad") else "", "detail" to said(p.state, master),
            )
        }
        return OVERVIEW.fill("panes", "title" to manageText("manage.nav.panes"), "summary" to panesSummary(s.panes), "panes_html" to tiles)
    }

    /** A pane's line: its status, after the pane's own word (Playing) or, without a switch to say it, whether it runs. */
    private fun said(state: PaneState, master: SettingsItem.Switch?): String {
        val word = state.statusWord.orEmpty()
        val detail = state.statusDetail
        return when (state.kind) {
            PaneState.Kind.OFF -> word
            PaneState.Kind.CANT_RUN -> detail.ifEmpty { word }
            else -> {
                // "On" with the switch's own line says no more than the switch does.
                val own = state.chip != null && detail != master?.detail
                listOf(if (own || master == null) word else "", detail).filter { it.isNotEmpty() }.joinToString(" · ")
            }
        }
    }

    private fun dot(tone: String) = """<i class="dot $tone"></i>"""

    companion object {
        private val OVERVIEW = Fragments("/dev/glassworks/manage/overview.html")
        private val ICONS = Fragments("/dev/glassworks/manage/icons.html")
        private const val PANE = "pane"

        /** The form field that says a switch was on [page], to come back to. */
        fun from(page: String): String = OVERVIEW.fill("from", "name" to ManagePages.FROM, "page" to page)

        private fun icon(id: String): String = id.replace("-", "").takeIf(ICONS::has).let { ICONS.fill(it ?: PANE) }

        /** The largest the drawing gets, in px: a wide panel fills the width, an upright one the height. */
        private const val WIDEST = 376f
        private const val TALLEST = 210f

        /** The drawing's width and height for a panel [aspect] times as wide as it is high. */
        fun fit(aspect: Float): Pair<Int, Int> {
            val a = aspect.takeIf { it > 0f && it.isFinite() } ?: PanelStatus.WIDE
            val w = min(WIDEST, TALLEST * a)
            return w.roundToInt() to (w / a).roundToInt()
        }

        /** [theme]'s two lights as the lamp and the switches draw them (lamp.css): bright on night, its deeper ones by day. */
        fun lights(theme: Themes.Theme): String {
            fun rgb(c: Int) = "${c shr 16 and 255},${c shr 8 and 255},${c and 255}"
            fun vars(p: Themes.Palette): String {
                val a = p.readable(p.a)
                val b = p.readable(p.b)
                return "--a:${rgb(a)};--b:${rgb(b)};--pa:${rgb(Themes.mix(a, WHITE, PALE))};--pb:${rgb(Themes.mix(b, WHITE, PALE))}"
            }
            // A theme's own ground is for the panel: the page's is night or day.
            val night = Themes.Palette(theme.dark.a, theme.dark.b, Themes.GLASSWORKS.dark.ground)
            val day = Themes.Palette(theme.light.a, theme.light.b, Themes.GLASSWORKS.light.ground)
            return ":root{${vars(night)}}@media (prefers-color-scheme:light){:root{${vars(day)}}}\n"
        }

        private const val WHITE = 0xffffffff.toInt()
        private const val PALE = 0.6f
    }
}
