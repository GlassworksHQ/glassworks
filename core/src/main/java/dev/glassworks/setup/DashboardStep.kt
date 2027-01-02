/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.widget.LinearLayout
import dev.glassworks.dashboard.DashboardHome
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeDashboards
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon

private val T = Catalog("onboarding")
/** Pocket's setup has the words for Home Assistant's own dashboards. */
private val OWN = Catalog("pocket")

data class DashboardChoices(
    val engine: String,
    val dashboards: List<String>,
    val dashboard: String,
    /** Opening view by picker label. Missing means unchecked, -1 means HA, otherwise the number of browser cards. */
    val compatibility: Map<String, Int>,
    /** What an opening view looks like, by picker label, where the app has read it. */
    val outlines: Map<String, DashboardOutline> = emptyMap(),
    /** The home's colors, and which one it opens by itself, once Home Assistant said. */
    val home: DashboardHome? = null,
    /** Home Assistant's sidebar shows on this panel, where the screen has room for it. */
    val sidebar: Boolean = false,
)

class DashboardStep(
    private val choices: (Int?) -> DashboardChoices?,
    private val answered: () -> Boolean,
    private val markAnswered: () -> Unit,
    /** The first question's answer, kept until the second has one: a restart between them goes on with the second. */
    private val display: () -> String? = { null },
    private val keepDisplay: (String?) -> Unit = {},
    private val save: (dashboard: String, engine: String) -> String?,
) : SetupStep {
    override val id = "dashboard"
    override val title get() = T("onboarding.dashboard.step")
    override val reason get() = T("onboarding.dashboard.title")
    override fun done() = answered()

    override val ops = mapOf("answer" to SetupOp {
        markAnswered()
        null
    })

    override fun screen(context: Context, host: SetupHost): SetupScreen = Screen(context, host)

    companion object {
        /** The one setup recommends, while Vitro is a beta. */
        val RECOMMENDED = DisplayEngine.BROWSER
    }

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen, ScenesOfItsOwn {
        /** What draws the dashboard is asked first, then which one opens. */
        private var picking = false
        private var preview = host.preview
        private var last: DashboardChoices? = null
        private var engine: String? = null
        private var dashboard: String? = null
        private var problem: String? = null
        private var requested: Int? = null
        private val sketch = DashboardSketch(context)
        private val list = SetupList(context)

        private val browser = tile(LineIcon.BROWSER, DisplayEngine.BROWSER)
        private val vitro = tile(LineIcon.VITRO, DisplayEngine.VITRO)
        private val modes = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(browser, LinearLayout.LayoutParams(-1, -2))
            addView(vitro, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (9 * resources.displayMetrics.density).toInt() })
        }

        private fun tile(icon: LineIcon, mode: DisplayEngine) = ChoiceTile(context, icon, wide = true, ChoiceTile.Role.ONE_OF).apply {
            onTap = {
                if (!on) (host as? StageHost)?.sweep()
                engine = mode.wire
                problem = null
                host.redraw()
            }
        }

        /** The stack holds up a picture of [label]: a blank one until Home Assistant has said what's on it. */
        private fun hold(label: String) {
            val home = last?.home
            // The default has the name of the one that opens, where someone gave it one.
            val name = if (named(label)) label else home?.takeIf { label == DashboardOptions.DEFAULT }?.let(::titleOf) ?: HomeSearch.UNNAMED
            (host as? StageHost)?.hold(sketch.of(name, last?.outlines?.get(label), home?.look, last?.sidebar == true), label)
        }

        private fun titleOf(home: DashboardHome): String? = home.title.ifEmpty {
            when (home.path) {
                HomeDashboards.HOME -> OWN("pocket.setup.pick.home")
                HomeDashboards.OVERVIEW -> OWN("pocket.setup.pick.overview")
                else -> null
            }
        }

        /** Home Assistant's own default and a custom address have no name to open by. */
        private fun named(label: String) = label != DashboardOptions.DEFAULT && label != DashboardOptions.CUSTOM

        /** From the list back to the question before it. */
        override val canGoBack get() = picking

        override fun back() { if (!host.preview) keepDisplay(null); picking = false; problem = null; host.redraw() }

        override fun letGo() = sketch.letGo()

        override fun tick(current: Boolean) {
            if (current && choices(null) != last) host.redraw()
        }

        override fun bind(card: SetupCard, entered: Boolean) {
            val options = choices(requested)
            requested = null
            if (options != null && (entered || last?.dashboard != options.dashboard)) {
                // The saved dashboard can resolve after sign-in, well below the first screen.
                val index = options.dashboards.indexOf(options.dashboard)
                if (index >= dev.glassworks.dashboard.CompatibilityChecks.MAX_DASHBOARDS) choices(index)
            }
            if (entered || last == null || preview != host.preview) {
                preview = host.preview
                engine = display().takeIf { !preview }
                dashboard = null
                picking = engine != null
                problem = null
            }
            last = options
            if (options == null) {
                card.title(T("onboarding.dashboard.none.title"))
                card.body(T("onboarding.dashboard.none.body"))
                hold(DashboardOptions.DEFAULT)
                card.primary(T("onboarding.continue")) {
                    // Nothing to pick: Home Assistant's page signed itself in and the app has no sign-in to list with.
                    // Going on is the answer then, or setup asks for this step forever.
                    if (!host.preview) markAnswered()
                    host.next()
                }
                return
            }

            dashboard = dashboard?.takeIf { it in options.dashboards }
            val selected = dashboard ?: options.dashboard
            val mode = engine ?: options.engine
            val names = options.dashboards.ifEmpty { listOf(options.dashboard) }
            hold(selected)
            if (!picking) {
                card.title(T("onboarding.dashboard.mode"))
                card.body(null)
                browser.say(T("onboarding.dashboard.familiar"), T("onboarding.dashboard.familiar.detail"), badge = T("onboarding.dashboard.recommended").takeIf { RECOMMENDED == DisplayEngine.BROWSER })
                vitro.say(T("onboarding.dashboard.faster"), T("onboarding.dashboard.faster.detail"),
                    badge = if (RECOMMENDED == DisplayEngine.VITRO) T("onboarding.dashboard.recommended") else T("onboarding.dashboard.beta"), quiet = RECOMMENDED != DisplayEngine.VITRO)
                card.more(T("onboarding.dashboard.more"), listOf(
                    T("onboarding.dashboard.familiar") to T("onboarding.dashboard.more.browser"), T("onboarding.dashboard.faster") to T("onboarding.dashboard.more.vitro"),
                ))
                browser.on = mode == DisplayEngine.BROWSER.wire
                vitro.on = mode == DisplayEngine.VITRO.wire
                card.content(modes)
                card.primary(T("onboarding.continue")) {
                    engine = mode
                    if (!host.preview) keepDisplay(mode)
                    picking = true
                    host.redraw()
                }
                return
            }

            list.rows(names.mapIndexed { index, name ->
                SetupList.Row(if (named(name)) LineIcon.BROWSER else LineIcon.HOME, name, picked = name == selected) {
                    dashboard = name
                    problem = null
                    requested = index
                    host.redraw()
                }
            })
            card.title(T("onboarding.dashboard.title"))
            card.body(null)
            card.content(list)
            val note = compatibility(options.copy(engine = mode, dashboard = selected), selected)
            if (problem != null) card.status(problem, SetupCard.Tone.ROSE) else card.status(note, SetupCard.Tone.MUTED)
            card.primary(if (named(selected)) T("onboarding.dashboard.open", "name" to selected) else T("onboarding.dashboard.open_default")) {
                if (host.preview) {
                    host.next()
                    return@primary
                }
                val now = choices(null)
                if (now == null || (selected !in now.dashboards && selected != now.dashboard)) {
                    host.redraw()
                    return@primary
                }
                problem = save(selected, mode)
                if (problem == null) {
                    markAnswered()
                    host.next()
                } else host.redraw()
            }
        }
    }
}

/** The line under the dashboards: how [label] is drawn on this panel. */
private fun compatibility(choices: DashboardChoices, label: String): String? {
    val count = choices.compatibility[label]
    return when {
        choices.engine == DisplayEngine.BROWSER.wire -> null
        count == null -> if (label == DashboardOptions.DEFAULT) T("onboarding.dashboard.default_view") else T("onboarding.dashboard.unknown_view")
        count < 0 -> T("onboarding.dashboard.frontend_view")
        count == 0 -> null
        else -> T("onboarding.dashboard.mixed_view", "count" to count)
    }
}
