/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as LP
import android.widget.ScrollView
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter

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
        private val g = Glass(context)
        private val art = DashboardArt(g)
        private val width = context.resources.configuration.screenWidthDp
        private val height = context.resources.configuration.screenHeightDp
        private val large = width >= 1100 && height >= 760
        private val narrow = width < 600
        private var picking = false
        private var preview = host.preview
        private var last: DashboardChoices? = null
        private var engine: String? = null
        private var dashboard: String? = null
        private var problem: String? = null
        private var content: Content? = null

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
                content = null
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
            val names = options.dashboards.ifEmpty { listOf(options.dashboard) }
            val ui = content?.takeIf { it.names == names && it.language == T.language() }
                ?: Content(names).also { content = it }
            ui.update(options.copy(engine = mode, dashboard = selected))
            card.title(if (large || picking) T("onboarding.dashboard.title") else T("onboarding.dashboard.mode"))
            card.body(null)
            card.tightButtons()
            card.content(if (large || picking) ui.gallery else ui.modes)
            card.status(problem, SetupCard.Tone.ROSE)

            if (!large && !picking) {
                card.primary(T("onboarding.dashboard.choose")) {
                    picking = true
                    host.redraw()
                }
                return
            }
            if (!large) {
                val back = if (mode == DisplayEngine.VITRO.wire) T("onboarding.dashboard.back_vitro") else T("onboarding.dashboard.back_browser")
                card.secondary(back) {
                    picking = false
                    problem = null
                    host.redraw()
                }
            }
            card.primary(T("onboarding.continue")) {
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

        private fun px(dp: Int) = g.px(dp.toFloat())
        private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private fun name(label: String, size: Float = 17f) = g.text(size, Glass.TX, Inter.MEDIUM).apply { text = label }
        private fun note(label: String, size: Float = 14f) = g.text(size, Glass.MU).apply { text = label }

        private fun View.choose(action: () -> Unit) {
            isFocusable = true
            setOnClickListener {
                action()
                problem = null
                host.redraw()
            }
        }

        private fun View.select(on: Boolean) {
            if (background != null && isSelected == on) return
            isSelected = on
            background = if (on) g.surface(16f, 0x1938bdf8, Glass.SKY) else g.surface(16f)
        }

        private fun modeTile(vitro: Boolean): View {
            val icon = if (vitro) art.vitro() else art.browser()
            val heading = row().apply {
                addView(name(if (vitro) T("onboarding.dashboard.vitro") else T("onboarding.dashboard.browser"), if (large) 18f else 20f))
                if (vitro) addView(g.text(12f, Glass.SKY, Inter.MEDIUM).apply {
                    text = T("onboarding.dashboard.beta")
                    background = g.surface(6f, 0x2038bdf8, Color.TRANSPARENT)
                    val pad = px(if (large) 7 else 8)
                    setPadding(pad, px(2), pad, px(2))
                }, LP(-2, -2).apply { marginStart = px(if (large) 7 else 8) })
            }
            val tile = if (large) row().apply {
                minimumHeight = px(78)
                setPadding(px(16), px(8), px(16), px(8))
                addView(icon, LP(px(36), px(36)))
                addView(column().apply {
                    addView(heading)
                    addView(note(if (vitro) T("onboarding.dashboard.vitro_short") else T("onboarding.dashboard.browser_short")),
                        LP(-1, -2).apply { topMargin = px(4) })
                }, LP(0, -2, 1f).apply { marginStart = px(12) })
                addView(art.check(), LP(px(20), px(20)))
            } else column().apply {
                minimumHeight = px(162)
                setPadding(px(18), px(15), px(18), px(13))
                addView(row().apply {
                    addView(icon, LP(px(36), px(36)))
                    addView(View(context), LP(0, 1, 1f))
                    addView(art.check(), LP(px(20), px(20)))
                })
                addView(heading, LP(-1, -2).apply { topMargin = px(10) })
                addView(note(if (vitro) T("onboarding.dashboard.vitro_detail") else T("onboarding.dashboard.browser_detail"), 15f).apply {
                    setLineSpacing(0f, 1.12f)
                }, LP(-1, -2).apply { topMargin = px(6) })
            }
            tile.choose { engine = if (vitro) DisplayEngine.VITRO.wire else DisplayEngine.BROWSER.wire }
            return tile
        }

        private inner class DashboardTile(val label: String) {
            private val dot = g.dot(Glass.MU)
            private val status = note("", 13f)
            val view = column().apply {
                setPadding(px(1), px(1), px(1), px(10))
                addView(art.dashboard(), LP(-1, px(if (large) 96 else 56)))
                addView(row().apply {
                    setPadding(px(12), px(9), px(10), px(2))
                    addView(name(label), LP(0, -2, 1f))
                    addView(art.check(), LP(px(20), px(20)))
                })
                addView(row().apply {
                    setPadding(px(12), 0, px(10), 0)
                    addView(dot, LP(px(6), px(6)).apply { marginEnd = px(6) })
                    addView(status)
                })
                choose { dashboard = label }
            }

            fun update(selected: Boolean, result: Compatibility) {
                view.select(selected)
                dot.visibility = if (result.color == null) View.GONE else View.VISIBLE
                result.color?.let { (dot.background as GradientDrawable).setColor(it) }
                if (status.text != result.label) status.text = result.label
            }
        }

        private inner class Content(val names: List<String>) {
            val language = T.language()
            private val browser = modeTile(false)
            private val vitro = modeTile(true)
            val modes = (if (narrow) column() else row()).apply {
                addView(browser, if (narrow) LP(-1, -2) else LP(0, -1, 1f))
                addView(vitro, if (narrow) LP(-1, -2).apply { topMargin = px(14) } else LP(0, -1, 1f).apply { marginStart = px(14) })
            }
            private val tiles = names.map { DashboardTile(it) }
            private val detail = note("")
            private val columns = if (narrow) 1 else 3
            private val rows = column().apply {
                tiles.chunked(columns).forEachIndexed { i, group ->
                    addView(row().apply {
                        repeat(columns) { j ->
                            addView(group.getOrNull(j)?.view ?: View(context), LP(0, -1, 1f).apply {
                                if (j > 0) marginStart = px(10)
                            })
                        }
                    }, LP(-1, -2).apply { if (i > 0) topMargin = px(10) })
                }
            }
            private val grid = ScrollView(context).apply {
                isScrollbarFadingEnabled = false
                scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
                setPadding(0, 0, px(8), 0)
                addView(rows)
            }
            val gallery = column().apply {
                if (large) {
                    addView(modes, LP(-1, -2).apply { topMargin = px(8) })
                    addView(name(T("onboarding.dashboard.startup")), LP(-1, -2).apply {
                        topMargin = px(16)
                        bottomMargin = px(10)
                    })
                }
                addView(grid, LP(-1, if (narrow) -2 else px(if (large) 336 else (height - 331).coerceIn(130, 336))))
                addView(detail, LP(-1, -2).apply { topMargin = px(9) })
            }

            private var displayed: DashboardChoices? = null
            fun update(choices: DashboardChoices) {
                if (choices == displayed) return
                browser.select(choices.engine == DisplayEngine.BROWSER.wire)
                vitro.select(choices.engine == DisplayEngine.VITRO.wire)
                tiles.forEachIndexed { i, tile ->
                    val result = compatibility(choices, tile.label)
                    val selected = tile.label == choices.dashboard
                    tile.update(selected, result)
                    if (selected) {
                        if (detail.text != result.detail) detail.text = result.detail
                        if (displayed == null && i >= columns) grid.post { grid.scrollTo(0, rows.getChildAt(i / columns).top) }
                    }
                }
                displayed = choices
            }
        }
    }
}

private data class Compatibility(val label: String, val detail: String, val color: Int?)

private fun compatibility(choices: DashboardChoices, label: String): Compatibility {
    val count = choices.compatibility[label]
    return when {
        choices.engine == DisplayEngine.BROWSER.wire -> Compatibility(T("onboarding.dashboard.frontend"), T("onboarding.dashboard.browser_view"), null)
        count == null -> Compatibility(T("onboarding.dashboard.unchecked"), if (label == DashboardOptions.DEFAULT) T("onboarding.dashboard.default_view") else T("onboarding.dashboard.unknown_view"), Glass.MU)
        count < 0 -> Compatibility(T("onboarding.dashboard.frontend"), T("onboarding.dashboard.frontend_view"), Glass.MU)
        count == 0 -> Compatibility(T("onboarding.dashboard.native"), T("onboarding.dashboard.native_view"), Glass.GREEN)
        else -> Compatibility(
            T("onboarding.dashboard.cards", "count" to count),
            T("onboarding.dashboard.mixed_view", "count" to count),
            Glass.VIOLET,
        )
    }
}
