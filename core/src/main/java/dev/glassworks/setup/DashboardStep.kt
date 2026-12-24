/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.widget.LinearLayout
import dev.glassworks.core.R
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.ui.ChoiceTile

private val T = Catalog("onboarding")

data class DashboardChoices(
    val engine: String,
    val dashboards: List<String>,
    val dashboard: String,
    /** Opening view by picker label. Missing means unchecked, -1 means HA, otherwise the number of browser cards. */
    val compatibility: Map<String, Int>,
)

class DashboardStep(
    private val choices: () -> DashboardChoices?,
    private val answered: () -> Boolean,
    private val markAnswered: () -> Unit,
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

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen {
        /** What draws the dashboard is asked first, then which one opens. */
        private var picking = false
        private var preview = host.preview
        private var last: DashboardChoices? = null
        private var engine: String? = null
        private var dashboard: String? = null
        private var problem: String? = null
        private var carousel: Pair<List<String>, DashboardCarousel>? = null

        private val browser = tile(R.drawable.setup_browser, DisplayEngine.BROWSER)
        private val vitro = tile(R.drawable.setup_vitro, DisplayEngine.VITRO)
        private val modes = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(browser, LinearLayout.LayoutParams(-1, -2))
            addView(vitro, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * resources.displayMetrics.density).toInt() })
        }

        private fun tile(icon: Int, mode: DisplayEngine) = ChoiceTile(context, icon, wide = true, ChoiceTile.Role.ONE_OF).apply {
            onTap = { engine = mode.wire; problem = null; host.redraw() }
        }

        override fun tick(current: Boolean) {
            if (current && choices() != last) host.redraw()
        }

        override fun bind(card: SetupCard, entered: Boolean) {
            val options = choices()
            if (entered || last == null || preview != host.preview) {
                preview = host.preview
                engine = null
                dashboard = null
                picking = false
                problem = null
            }
            last = options
            if (options == null) {
                card.title(title)
                card.body(T("onboarding.dashboard.unavailable"))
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
            if (!picking) {
                card.title(T("onboarding.dashboard.mode"))
                card.body(null)
                browser.say(T("onboarding.dashboard.browser"), T("onboarding.dashboard.browser_detail"))
                vitro.say(T("onboarding.dashboard.vitro"), T("onboarding.dashboard.vitro_detail"), T("onboarding.dashboard.beta"))
                browser.on = mode == DisplayEngine.BROWSER.wire
                vitro.on = mode == DisplayEngine.VITRO.wire
                card.content(modes)
                card.primary(T("onboarding.continue")) {
                    picking = true
                    host.redraw()
                }
                return
            }

            val names = options.dashboards.ifEmpty { listOf(options.dashboard) }
            val row = carousel?.takeIf { it.first == names }?.second
                ?: DashboardCarousel(context, names) { dashboard = it; problem = null; host.redraw() }.also { carousel = names to it }
            row.show(selected)
            card.title(T("onboarding.dashboard.title"))
            card.body(null)
            card.content(row)
            val note = compatibility(options.copy(engine = mode, dashboard = selected), selected)
            if (problem != null) card.status(problem, SetupCard.Tone.ROSE) else card.status(note, SetupCard.Tone.MUTED)
            card.secondary(if (mode == DisplayEngine.VITRO.wire) T("onboarding.dashboard.back_vitro") else T("onboarding.dashboard.back_browser")) {
                picking = false
                problem = null
                host.redraw()
            }
            // Home Assistant's own default and a custom address have no name to open by.
            val named = selected != DashboardOptions.DEFAULT && selected != DashboardOptions.CUSTOM
            card.primary(if (named) T("onboarding.dashboard.open", "name" to selected) else T("onboarding.dashboard.open_default")) {
                if (host.preview) {
                    host.next()
                    return@primary
                }
                val now = choices()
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
private fun compatibility(choices: DashboardChoices, label: String): String {
    val count = choices.compatibility[label]
    return when {
        choices.engine == DisplayEngine.BROWSER.wire -> T("onboarding.dashboard.browser_view")
        count == null -> if (label == DashboardOptions.DEFAULT) T("onboarding.dashboard.default_view") else T("onboarding.dashboard.unknown_view")
        count < 0 -> T("onboarding.dashboard.frontend_view")
        count == 0 -> T("onboarding.dashboard.native_view")
        else -> T("onboarding.dashboard.mixed_view", "count" to count)
    }
}
