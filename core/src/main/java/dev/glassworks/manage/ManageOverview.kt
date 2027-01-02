/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.theme.Themes
import dev.glassworks.ui.PaneIcon
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.Look
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The Overview's body (Uplight, #4449): the panel hangs over its lamp, high when everything works and low when something
 * doesn't, and then what to fix comes first. Its panes are below, each with its switch. The markup is overview-page.html's
 * (not overview.html, which AGP's default resource excludes strip from APKs as a Javadoc file).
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

    private val health = PanelHealth(s)
    private val troubles get() = health.troubles

    /**
     * [chip]: the legacy build's, after the version. [buttons] and [more]: the actions, as forms, and those under More.
     * [switch]: a pane's on/off as a form, or "".
     */
    fun html(chip: String, buttons: String, more: String, switch: (PaneRow, SettingsItem.Switch) -> String): String {
        val head = OVERVIEW.fill(
            "head", "title" to health.headline, "dot_html" to if (health.allFine) dot("ok") else "", "legacy" to if (chip.isEmpty()) "" else " lgm",
            "line" to manageText("manage.overview.uptime", "version" to s.version, "duration" to ManagePages.duration(s.uptimeMs)), "chip_html" to chip,
            "buttons_html" to buttons + OVERVIEW.fill("more", "label" to manageText("manage.overview.more"), "items_html" to more),
        )
        val (w, h) = fit(s.aspect)
        val wall = OVERVIEW.fill(
            "wall", "lamp_html" to """<div class="lamp" style="--h:${if (health.fine) "1" else ".3"}"></div>""", "width" to w.toString(), "height" to h.toString(),
            "mark_html" to PageShell.mark(if (health.fine) Look.DONE else Look.START, "dm"), "facts_html" to (s.tiles.map(::fact) + listOfNotNull(updateReady())).joinToString(""),
            "under_html" to under(),
        )
        // One white button a page: the first problem's that has a page to open.
        val main = troubles.firstOrNull { it.href != null }
        return head + troubles.joinToString("") { alert(it, main = it === main) } + health.toAdd?.let(::add).orEmpty() + wall + panes(switch)
    }

    /** The line under the drawing. Without scripts the link to Remote is the way to the screen, as for anyone who may only look once. */
    private fun under(): String = when (screen) {
        Screen.DRAWN -> OVERVIEW.fill("under", "about" to manageText("manage.overview.drawing"), "href" to ManageRemote.PATH, "label" to manageText("manage.overview.seeScreen"))
        Screen.NOT_ALLOWED -> OVERVIEW.fill("under", "about" to manageText("manage.overview.allow"), "href" to "/${ManagePages.SECURITY}", "label" to manageText("manage.overview.allowLink"))
        Screen.LIVE -> OVERVIEW.fill("live", "about" to manageText("manage.overview.drawing"), "href" to ManageRemote.PATH, "label" to manageText("manage.nav.remote"),
            "csrf" to csrf, "words" to overviewWords().toString())
    }

    private fun alert(t: PanelHealth.Trouble, main: Boolean): String {
        val open = t.href?.let { OVERVIEW.fill("link", "style" to if (main) " primary" else "", "href" to it, "label" to manageText("manage.overview.openSettings")) }.orEmpty()
        return OVERVIEW.fill(
            "alert", "title" to t.title, "detail_html" to if (t.detail.isEmpty()) "" else OVERVIEW.fill("line", "text" to t.detail),
            "buttons_html" to OVERVIEW.fill("link", "style" to "", "href" to "/log?level=warning", "label" to manageText("manage.overview.seeLog")) + open,
        )
    }

    /** Not in Home Assistant yet: where it's added, and the way there. */
    private fun add(t: PanelHealth.Trouble) = OVERVIEW.fill(
        "add", "title" to t.title, "detail_html" to OVERVIEW.fill("line", "text" to t.detail),
        "buttons_html" to t.href?.let { OVERVIEW.fill("link", "style" to " primary", "href" to it, "label" to manageText("manage.oauth.ha.open")) }.orEmpty(),
    )

    private fun fact(t: Tile): String {
        // All fine needs no dot of its own: the headline has it.
        val dot = when (t.tone) { Tile.Tone.PROBLEM -> dot("bad"); Tile.Tone.WORKING -> dot("work"); else -> "" }
        return if (t.href == null) OVERVIEW.fill("fact", "label" to t.label, "dot_html" to dot, "value" to t.value, "detail" to t.detail)
        else OVERVIEW.fill("factlink", "href" to t.href, "label" to t.label, "dot_html" to dot, "value" to t.value, "detail" to t.detail)
    }

    /** An update on its way in, or a newer version the panel knows of: that it's up to date it can't know for sure, so nothing says so. */
    private fun updateReady(): String? {
        val value = when {
            update == null -> return null
            update.installing -> manageText("manage.panels.updating")
            else -> manageText("manage.panels.updateReady", "version" to (update.version ?: return null))
        }
        return OVERVIEW.fill("fact", "label" to manageText("manage.overview.updateLabel"), "dot_html" to if (update.installing) dot("work") else "", "value" to value, "detail" to "")
    }

    private fun panes(switch: (PaneRow, SettingsItem.Switch) -> String): String {
        if (s.panes.isEmpty()) return ""
        val tiles = s.panes.joinToString("") { p ->
            val kind = p.state.kind
            val stopped = PanelHealth.stopped(s, p)
            val master = PanelHealth.switchOf(s, p)
            OVERVIEW.fill(
                "pane", "state" to when (kind) { PaneState.Kind.RUNNING, PaneState.Kind.PROBLEM -> "on"; PaneState.Kind.CANT_RUN -> if (stopped) "on" else "no"; else -> "off" },
                "icon" to PaneIcon.of(p.id).d, "switch_html" to master?.let { switch(p, it) }.orEmpty(), "href" to "/" + p.id, "name" to p.title,
                "dot_html" to if (kind == PaneState.Kind.PROBLEM || stopped) dot("bad") else "", "detail" to PanelHealth.line(p.state, master),
            )
        }
        return OVERVIEW.fill("panes", "title" to manageText("manage.nav.panes"), "summary" to panesSummary(s.panes), "panes_html" to tiles)
    }

    private fun dot(tone: String) = """<i class="dot $tone"></i>"""

    companion object {
        private val OVERVIEW = Fragments("/dev/glassworks/manage/overview-page.html")

        /** The form field that says a switch was on [page], to come back to. */
        fun from(page: String): String = OVERVIEW.fill("from", "name" to ManagePages.FROM, "page" to page)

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
            return ":root{${night(theme.dark.a, theme.dark.b)}}@media (prefers-color-scheme:light){:root{${day(theme.light.a, theme.light.b)}}}\n"
        }

        /** Two lights as variables, `--a` and on, each name with [prefix] in front. A theme's own ground is for the panel: the page's is night. */
        fun night(a: Int, b: Int, prefix: String = "") = vars(Themes.Palette(a, b, Themes.GLASSWORKS.dark.ground), prefix)

        /** The same by day. */
        fun day(a: Int, b: Int, prefix: String = "") = vars(Themes.Palette(a, b, Themes.GLASSWORKS.light.ground), prefix)

        private fun vars(p: Themes.Palette, x: String): String {
            fun rgb(c: Int) = "${c shr 16 and 255},${c shr 8 and 255},${c and 255}"
            val a = p.readable(p.a)
            val b = p.readable(p.b)
            return "--${x}a:${rgb(a)};--${x}b:${rgb(b)};--${x}pa:${rgb(Themes.mix(a, WHITE, PALE))};--${x}pb:${rgb(Themes.mix(b, WHITE, PALE))}"
        }

        private const val WHITE = 0xffffffff.toInt()
        private const val PALE = 0.6f
    }
}
