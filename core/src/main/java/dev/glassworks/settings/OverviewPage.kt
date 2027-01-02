/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.OverviewAction
import dev.glassworks.manage.PaneRow
import dev.glassworks.manage.PanelActions
import dev.glassworks.manage.PanelHealth
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.Tile
import dev.glassworks.manage.manageText
import dev.glassworks.manage.panesSummary
import dev.glassworks.pane.PaneState
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.PaneIcon
import dev.glassworks.ui.StackView
import dev.glassworks.ui.UplightStore
import dev.glassworks.ui.Wrap
import kotlin.math.roundToInt

/**
 * The menu's Overview in Uplight (#4449), composed as the Manage page's: the headline and its actions, what needs a look, the
 * glass stack over the lamp with the facts beside it, and each pane as a card with its switch. The lamp is high while everything
 * works and sinks when something doesn't. Everything is from the Manage page's own [PanelStatus] and [PanelActions]. Main thread.
 */
class OverviewPage(context: Context, lights: UplightStore? = null) : FrameLayout(context) {

    /**
     * How the page is laid out, all in dp: its padding, the stage's height, whether the facts stand beside the lamp ([beside]),
     * the cards to a row.
     */
    data class Shape(val side: Float, val top: Float, val stage: Float, val beside: Boolean, val columns: Int) {
        companion object {
            /** For a page [width] by a screen [height] high. [narrow]: it has the whole width, under a bar. */
            fun of(width: Float, height: Float, narrow: Boolean): Shape {
                val beside = !narrow && width >= BESIDE_DP
                val stage = if (beside) (252f + (height - 480f) * 0.35f).coerceIn(236f, 380f) else (height * 0.367f).coerceIn(206f, 470f)
                val side = if (narrow) 20f else if (height >= 600f) 36f else 28f
                return Shape(side, if (narrow) 4f else if (height >= 600f) 28f else 20f, stage, beside, ((width - 2 * side) / CARD_DP).toInt().coerceIn(2, 4))
            }
        }
    }

    var shape = Shape.of(756f, 480f, narrow = false)
        set(v) {
            if (field == v) return
            field = v
            drawn = null
            val s = last ?: return
            bind(s, actions ?: return)
        }

    var onPane: ((String) -> Unit)? = null

    /** A pane's switch was turned: its section, what it's to be, and the switch itself, to put back if it's refused. */
    var onSwitch: ((String, Boolean, Glass.Toggle) -> Unit)? = null

    /** Shows how to add the panel to Home Assistant: setup's own step. Null where there is none. */
    var onAdd: (() -> Unit)? = null
        set(v) { field = v; drawn = null }

    /** What the page ends with: what only the Manage page can do ([ManageOnlyCard]). */
    var foot: View? = null

    /** The page has a white button of its own: something needs a look, and this opens it. */
    var hasPrimary = false
        private set

    private val g = Glass(context, SETTINGS_COLORS)
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val page = LitPage(context, column, lights)
    private var actions: PanelActions? = null
    /** What the page was drawn from: drawn again when it changes. */
    private var drawn: List<Any?>? = null
    /** What the last action said: started, or why not. */
    private var answer: String? = null
    private var more = false
    private var last: PanelStatus? = null
    /** The uptime line and each fact's binder, to change in place. */
    private var meta: TextView? = null
    private val facts = ArrayList<(Tile) -> Unit>()

    init { addView(page, LayoutParams(-1, -2)) }

    fun bind(s: PanelStatus, a: PanelActions) {
        actions = a
        last = s
        val health = PanelHealth(s)
        page.colors = LampLight.of(s.theme)
        page.level = health.level
        // Drawn anew only when what it's made of changes: a rebuild would cancel a tap in progress. The
        // uptime and the facts' readings change in place.
        val now = listOf(settingsText.language(), page.colors, health.headline, (health.troubles + listOfNotNull(health.toAdd)).map { listOf(it.title, it.detail, it.href) }, s.tiles.map { it.label to it.tone },
            s.panes.map { listOf(it.id, it.title, it.state, PanelHealth.switchOf(s, it)?.value()) }, answer, more, shape)
        if (now == drawn) {
            val m = meta(s)
            if (meta?.text?.toString() != m) meta?.text = m
            s.tiles.forEachIndexed { n, t -> facts.getOrNull(n)?.invoke(t) }
            return
        }
        drawn = now
        facts.clear()
        (foot?.parent as? ViewGroup)?.removeView(foot)
        column.removeAllViews()
        val side = g.px(shape.side)
        column.setPadding(side, g.px(shape.top), side, g.px(BOTTOM_DP))
        column.addView(head(s, health), LinearLayout.LayoutParams(-1, -2))
        answer?.let { column.addView(g.text(15f, Glass.MU).apply { text = it; setLineSpacing(0f, 1.2f) }, gap(10f)) }
        // One white button a page: the first problem's that has a page here.
        val main = health.main
        hasPrimary = main != null || health.toAdd != null && onAdd != null
        health.troubles.forEachIndexed { i, t -> column.addView(trouble(t, health.section(t), main = t === main), gap(if (i == 0) 14f else 8f)) }
        // The button shows where, step by step: said here too, it crowds a phone.
        health.toAdd?.let { t -> column.addView(card(t, Glass.AMBER, detail = if (onAdd == null) t.detail else "", button = onAdd?.let { how -> pill(manageText("manage.overview.addHow")) { how() }.apply { g.quiet(this, false) } }), gap(14f)) }
        val stage = stage(s, health)
        // The facts beside the lamp grow with the text size, and the stage with them.
        stage.minimumHeight = g.px(shape.stage)
        column.addView(stage, LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(if (health.allFine) 0f else 6f) })
        if (!shape.beside) column.addView(facts(s, 2), gap(if (shape.stage > 300f) 14f else 8f))
        page.stage = stage
        page.centre = if (shape.beside) 0.5f * (1 - FACTS_DP / (stageWidth()).coerceAtLeast(1f)) else 0.5f
        page.size = light(shape)
        if (s.panes.isNotEmpty()) {
            if (!shape.beside) column.addView(label(settingsText("settings.nav.panes"), panesSummary(s.panes)), gap(18f))
            column.addView(cards(s), gap(if (shape.beside) 14f else 10f))
        }
        foot?.let { column.addView(it, gap(GAP)) }
    }

    private fun gap(top: Float) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(top) }

    /** The column's own width, in dp, once it's laid out; the screen's until then. */
    private fun stageWidth(): Float = (if (width > 0) width else resources.displayMetrics.widthPixels) / g.dp - 2 * shape.side

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        if (w != oldW && shape.beside) page.centre = 0.5f * (1 - FACTS_DP / stageWidth().coerceAtLeast(1f))
    }

    /** Headline, status and the actions: beside them where there's room, else under them. */
    private fun head(s: PanelStatus, health: PanelHealth) = Beside(context, g.px(16f), g.px(12f)).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(g.heading(if (shape.beside) 35f else 30f).apply { text = health.headline; setLineSpacing(0f, 1.05f) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (health.allFine) addView(g.dot(Glass.GREEN), LinearLayout.LayoutParams(g.px(8f), g.px(8f)).apply { marginEnd = g.px(10f) })
                addView(g.text(15.5f, Glass.MU).apply { text = meta(s) }.also { meta = it }, LinearLayout.LayoutParams(0, -2, 1f))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = g.px(7f) })
        })
        addView(Wrap(context, g.px(8f), g.px(8f)).apply {
            // The first ones, and the rest once More is tapped. A page with something to fix keeps to one, so its lamp stays in view.
            val shown = if (more) OverviewAction.entries.size else if (health.fine) 2 else 1
            OverviewAction.entries.forEachIndexed { i, act -> if (i < shown) addView(pill(act.label) { run(act) }) }
            if (!more) addView(pill(manageText("manage.overview.more")) { more = true; rebind() })
        })
    }

    private fun pill(label: String, onClick: () -> Unit) = g.ghost(label).apply {
        textSize = 15f
        setPadding(g.px(17f), g.px(13f), g.px(17f), g.px(13f))
        setOnClickListener { onClick() }
    }

    private fun rebind() { last?.let { s -> actions?.let { bind(s, it) } } }

    /** Runs [act] and says what came of it, in the Manage page's words. */
    private fun run(act: OverviewAction) {
        val a = actions ?: return
        if (act == OverviewAction.UPDATE) return look(a)
        val why = runCatching { act.run(a) }.getOrElse { it.message ?: settingsText("settings.overview.failed") }
        say(why ?: act.started(a))
    }

    /** Looks for updates and says what came of it in the same line. Not over another action's words, nor in a menu opened since. */
    private fun look(a: PanelActions) {
        val checking = settingsText("settings.overview.checking")
        val asked = Any().also { looking = it }
        say(checking)
        fun end(words: String) { if (looking === asked && answer == checking) say(words) }
        val why = runCatching { a.checkForUpdates { words -> onMain.post { end(words) } } }.getOrElse { it.message ?: settingsText("settings.overview.failed") }
        if (why != null) end(why)
    }

    /** The check whose answer the line waits for. */
    private var looking: Any? = null
    private val onMain = Handler(Looper.getMainLooper())

    /** Says [words] under the headline until the menu opens again. */
    fun say(words: String) { answer = words; rebind() }

    /** The menu opened again: what an action said last time is over. */
    fun reset() { answer = null; more = false; looking = null }

    /** The menu closed: the light's picture isn't kept. */
    fun release() = page.release()

    /** What needs a look, on a card with the way to it: [section], its page. */
    private fun trouble(t: PanelHealth.Trouble, section: String?, main: Boolean) = card(t, Glass.ROSE, t.detail, section?.let { id ->
        pill(manageText("manage.overview.openSettings")) { onPane?.invoke(id) }.apply { if (main) g.quiet(this, false) }
    })

    private fun card(t: PanelHealth.Trouble, dot: Int, detail: String, button: View?) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = g.surface(CARD_R)
        setPadding(g.px(16f), g.px(10f), g.px(10f), g.px(10f))
        minimumHeight = g.px(56f)
        addView(g.dot(dot), LinearLayout.LayoutParams(g.px(8f), g.px(8f)).apply { marginEnd = g.px(13f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(g.text(16f, Glass.TX, Inter.MEDIUM).apply { text = t.title })
            if (detail.isNotEmpty()) addView(g.text(14f, Glass.MU).apply { text = detail; setLineSpacing(0f, 1.15f) }, gap(3f))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = g.px(12f) })
        button?.let(::addView)
    }

    /** The stack over the lamp, and the facts beside it where the page is wide. */
    private fun stage(s: PanelStatus, health: PanelHealth) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(FrameLayout(context).apply {
            val w = g.px(shape.stage * STACK)
            addView(StackView(context).apply {
                if (!health.fine) looks = List(3) { StackView.Look.OUTLINE }
                outlines = FINE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(w, (w * 0.94f).roundToInt(), Gravity.CENTER).apply { bottomMargin = g.px(shape.stage * 0.14f) })
        }, LinearLayout.LayoutParams(0, -1, 1f))
        if (shape.beside) addView(facts(s, 1), LinearLayout.LayoutParams(g.px(FACTS_DP), -2).apply { gravity = Gravity.CENTER_VERTICAL; bottomMargin = g.px(LitPage.FOOT_DP) })
    }

    private fun facts(s: PanelStatus, columns: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val rows = s.tiles.chunked(columns)
        rows.forEachIndexed { r, row ->
            if (r > 0) addView(View(context).apply { setBackgroundColor(Glass.BD) }, LinearLayout.LayoutParams(-1, g.px(1f).coerceAtLeast(1)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                repeat(columns) { c -> addView(if (c < row.size) fact(row[c]) else View(context), LinearLayout.LayoutParams(0, -2, 1f).apply { if (c > 0) marginStart = g.px(18f) }) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun fact(t: Tile) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        // A short glass has no height for three lines each: the detail goes on the label's.
        val short = shape.beside && shape.stage < 300f
        setPadding(0, g.px(if (short) 7f else 6f), 0, g.px(if (short) 7f else 6f))
        val label = g.text(13f, Glass.MU).apply { text = t.label; setSingleLine() }
        val value = g.name(16f, Glass.TX).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val detail = g.text(13f, Glass.MU).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; if (short) { gravity = Gravity.END; setPadding(0, 0, g.px(2f), 0) } }
        if (short) addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(label)
            addView(detail, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = g.px(10f) })
        }) else addView(label)
        // All fine needs no dot of its own: the headline has it.
        val color = when (t.tone) { Tile.Tone.PROBLEM -> Glass.ROSE; Tile.Tone.WORKING -> Glass.AMBER; else -> null }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            color?.let { addView(g.dot(it), LinearLayout.LayoutParams(g.px(8f), g.px(8f)).apply { marginEnd = g.px(8f) }) }
            addView(value, LinearLayout.LayoutParams(0, -2, 1f))
        }, gap(if (short) 3f else 2f))
        if (!short) addView(detail, gap(2f))
        val bind = { n: Tile ->
            if (value.text != n.value) value.text = n.value
            if (detail.text != n.detail) detail.text = n.detail
            detail.visibility = if (n.detail.isEmpty()) View.GONE else View.VISIBLE
            contentDescription = listOf("${n.label}: ${n.value}", n.detail).filter { it.isNotEmpty() }.joinToString(", ")
        }
        bind(t)
        facts += bind
    }

    private fun meta(s: PanelStatus) = settingsText("settings.overview.uptime", "version" to s.version, "duration" to ManagePages.duration(s.uptimeMs))

    private fun label(name: String, aside: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(g.label(name).apply { textSize = 12f; letterSpacing = 0.14f }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(g.text(14f, Glass.MU).apply { text = aside })
    }

    private fun cards(s: PanelStatus) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        s.panes.chunked(shape.columns).forEachIndexed { r, row ->
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                repeat(shape.columns) { c ->
                    addView(if (c < row.size) card(s, row[c]) else View(context), LinearLayout.LayoutParams(0, -1, 1f).apply { if (c > 0) marginStart = g.px(GAP) })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = g.px(GAP) })
        }
    }

    /** A pane: its icon and its switch, its name and what it's doing. The card opens its page. */
    private fun card(s: PanelStatus, p: PaneRow) = LinearLayout(context).apply {
        val card = this
        val kind = p.state.kind
        val stopped = PanelHealth.stopped(s, p)
        val on = kind == PaneState.Kind.RUNNING || kind == PaneState.Kind.PROBLEM || stopped
        val id = p.sectionId
        val master = PanelHealth.switchOf(s, p)
        orientation = LinearLayout.VERTICAL
        background = g.surface(CARD_R)
        setPadding(g.px(15f), g.px(13f), g.px(13f), g.px(14f))
        minimumHeight = g.px(CARD_MIN)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(PaneIcon.IconView(context, PaneIcon.of(p.id), if (on) SKY_INK else Glass.MU), LinearLayout.LayoutParams(g.px(23f), g.px(23f)).apply { topMargin = g.px(3f) })
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            if (master != null && id != null) {
                lateinit var t: Glass.Toggle
                t = Glass(context, SETTINGS_COLORS.lit(page.colors)).toggle(master.value(), p.title) { v -> onSwitch?.invoke(id, v, t) }
                t.reach(card)
                addView(t)
            }
        }, LinearLayout.LayoutParams(-1, g.px(30f)))
        // Under the icon, not up from the foot: the names in a row start at one height, however long their lines are.
        addView(g.name(18f, if (on || kind == PaneState.Kind.OFF) Glass.TX else Glass.MU, Inter.LIGHT).apply { text = p.title; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, gap(12f))
        val line = PanelHealth.line(p.state, master)
        if (line.isNotEmpty()) addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            if (kind == PaneState.Kind.PROBLEM || stopped) addView(g.dot(Glass.ROSE), LinearLayout.LayoutParams(g.px(7f), g.px(7f)).apply { marginEnd = g.px(8f); topMargin = g.px(5f) })
            addView(g.text(14f, Glass.MU).apply { text = line; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(0, -2, 1f))
        }, gap(4f))
        // Read as one, with what the pane is doing or why it can't.
        contentDescription = listOf(p.title, line).filter { it.isNotEmpty() }.joinToString(", ")
        if (id != null) { isClickable = true; isFocusable = true; setOnClickListener { onPane?.invoke(id) } }
    }

    companion object {
        /** A card's padding, the same on every side, and the gap between cards, in dp. */
        const val CARD_PAD = 16f
        const val GAP = 12f
        /** A row's least height, in dp: a finger's width on the S1. */
        const val ROW_MIN = 52f
        private const val CARD_R = 20f
        private const val CARD_MIN = 108f
        /** The least a card gets of a row, and how wide a page has the facts beside the lamp. */
        private const val CARD_DP = 225f
        private const val BESIDE_DP = 640f
        private const val FACTS_DP = 236f
        private const val BOTTOM_DP = 28f
        /** The stack's width, as a share of the stage's height. */
        private const val STACK = 0.54f
        /** The stack's outlines at this size: as fine as the slit under it. */
        internal const val FINE = 0.45f
        /** The brand's sky as ink on night ([dev.glassworks.brand.Tokens.NIGHT]'s inkSky): an icon that's on. */
        private val SKY_INK = dev.glassworks.brand.Tokens.NIGHT.inkSky.argb

        /** The lamp for [shape], in proportion to its stage. */
        internal fun light(shape: Shape): LitPage.Light =
            if (shape.beside) LitPage.Light(210f, shape.stage * 3.4f, shape.stage * 1.26f, 42f)
            else LitPage.Light((shape.stage * 0.6f).coerceIn(160f, 240f), (shape.stage * 2.4f).coerceAtLeast(620f), shape.stage * 0.98f, if (shape.stage > 300f) 38f else 28f)
    }
}

/** Two views side by side, the second at the end, or under the first where they don't both fit. */
internal class Beside(context: Context, private val gapX: Int, private val gapY: Int) : ViewGroup(context) {
    private var under = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val (a, b) = getChildAt(0) to getChildAt(1)
        b.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), free)
        a.measure(free, free)
        under = a.measuredWidth + gapX + b.measuredWidth > width
        a.measure(MeasureSpec.makeMeasureSpec(if (under) width else width - gapX - b.measuredWidth, MeasureSpec.EXACTLY), free)
        setMeasuredDimension(width, if (under) a.measuredHeight + gapY + b.measuredHeight else maxOf(a.measuredHeight, b.measuredHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val (first, second) = getChildAt(0) to getChildAt(1)
        first.layout(0, 0, first.measuredWidth, first.measuredHeight)
        val top = if (under) first.measuredHeight + gapY else (height - second.measuredHeight) / 2
        val left = if (under) 0 else width - second.measuredWidth
        second.layout(left, top, left + second.measuredWidth, top + second.measuredHeight)
    }
}
