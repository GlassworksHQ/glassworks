/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import kotlin.math.ceil

private val T = Catalog("pocket")

/**
 * Glassworks Pocket's settings, one short page ([PocketMenu] shows it in the side menu): which home is open and the others,
 * which dashboard it opens with, what draws it, and the ways out: a wall panel, signing out, removing the home. Each of
 * those asks once more in place, since they end what's on screen.
 * It's in the dashboard's own colors ([OverlayLook]), as the sidebar beside it is.
 */
@SuppressLint("ViewConstructor")
internal class PocketSettings(context: Context, private val now: Now, look: OverlayLook, private val actions: Actions) : LinearLayout(context) {

    /** What it shows, as it opens. */
    class Now(
        /** The home that's open, and all of them ([Homes]): asked again as one changes. */
        val home: () -> Home,
        val homes: () -> List<Home>,
        /** The dashboard that opens, one of [DashboardOptions.pickerOptions]. */
        val dashboard: (List<Dashboard>) -> String,
        val vitro: Boolean,
        val version: String,
        /** The Home Assistant app is on the phone, and this wasn't opened beside a row for it. */
        val homeAssistantApp: Boolean,
        /** Another home is signed in, and opens when someone signs out of this one. */
        val anotherOpens: Boolean,
        /** The app's own updates, null where Google Play has them. */
        val updates: PocketUpdating? = null,
    )

    interface Actions {
        fun back()
        fun openWith(option: String)
        fun drawWithVitro(on: Boolean)
        fun openHomeAssistantApp()
        fun useAsWallPanel()
        fun signOut()
        fun openHome(id: String)
        fun addHome()
        fun addresses()
        fun removeHome()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private val press = OverlayLook.withAlpha(c.tx, 0.12f)
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(14), px(4), px(14), px(20)) }
    private lateinit var home: Row
    private lateinit var opensWith: Row
    private val homes = Choices({ home }, T("pocket.homes.swipe").takeUnless { TalkBack.explores(context) }) {
        val open = now.home().id
        val names = now.homes().names()
        now.homes().map { h -> Choice(names.getValue(h.id), h.host, h.id == open) { actions.openHome(h.id) } }
    }
    private val dashboards = Choices({ opensWith }) {
        val list = Dashboards.latest.orEmpty()
        val current = now.dashboard(list)
        dashboardChoices(list, current).map { (option, title) ->
            Choice(title, "", option == current) { actions.openWith(option) }
        }
    }
    private val heard: (List<Dashboard>) -> Unit = { post(::showDashboard) }
    private val homesChanged: () -> Unit = { post(::showHome) }

    init {
        orientation = VERTICAL
        setBackgroundColor(c.bg)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(6), px(14), px(6))
            addView(Sign(context, Sign.BACK, c.tx).apply {
                contentDescription = T("pocket.back")
                isFocusable = true
                background = ripple(null, 24f)
                setOnClickListener { actions.back() }
            }, LayoutParams(px(48), px(48)))
            addView(ui.text(20f, weight = Inter.MEDIUM).apply { text = T("pocket.glassworks"); letterSpacing = -0.02f }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(4) })
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(body) }, LayoutParams(MATCH_PARENT, 0, 1f))

        // First when there's one to get, else down by the version. It stays where it is while this is open.
        val updates = now.updates
        val card = updates?.card(context, look)
        if (card != null && updates.calls) group { addView(card) }
        group {
            home = if (now.homes().size > 1) Row("", sign = Sign.DOWN, wide = true) { homes.toggle() } else Row("", wide = true)
            addView(home)
            line()
            addView(Row(T("pocket.addresses.title"), sign = Sign.OUT) { actions.addresses() })
            line()
            addView(Row(T("pocket.homes.add"), sign = Sign.ADD) { actions.addHome() })
        }
        group {
            opensWith = Row(T("pocket.opensWith"), sign = Sign.DOWN) { dashboards.toggle() }
            addView(opensWith)
        }
        group {
            addView(drawnBy())
        }
        if (now.homeAssistantApp) group { addView(Row(T("pocket.haApp"), sign = Sign.OUT) { actions.openHomeAssistantApp() }) }
        group {
            ask(T("pocket.wall"), c.tx, T("pocket.wall.body"), T("pocket.wall.yes")) { actions.useAsWallPanel() }
            line()
            ask(T("pocket.signOut"), look.glassRose, if (now.anotherOpens) T("pocket.signOut.body.another") else T("pocket.signOut.body"), T("pocket.signOut")) { actions.signOut() }
            line()
            ask(T("pocket.homes.remove"), look.glassRose, T("pocket.homes.remove.body"), T("pocket.homes.remove.yes")) { actions.removeHome() }
        }
        if (card != null && card.parent == null) group { addView(card) }
        body.addView(ui.text(12.5f, c.mu).apply {
            text = T("pocket.name") + "\n" + T("pocket.version", "version" to now.version)
            gravity = Gravity.CENTER
            setLineSpacing(px(3).toFloat(), 1f)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6) })
        showHome()
        showDashboard()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Dashboards.addListener(heard)
        Homes.addListener(homesChanged)
        showHome()
        showDashboard()
    }

    override fun onDetachedFromWindow() {
        Dashboards.removeListener(heard)
        Homes.removeListener(homesChanged)
        super.onDetachedFromWindow()
    }

    // ---- which home is open, and which dashboard it opens with

    private fun showHome() {
        val open = now.home()
        home.name = now.homes().names()[open.id] ?: open.title
        home.under = if (home.name == open.host) "" else open.host
        homes.refresh()
    }

    private fun dashboardChoices(list: List<Dashboard>, current: String) =
        DashboardOptions.pickerChoices(list, current, T("pocket.opensWith.default"), T("pocket.opensWith.other"))

    private fun showDashboard() {
        val list = Dashboards.latest.orEmpty()
        val current = now.dashboard(list)
        opensWith.value = dashboardChoices(list, current).firstOrNull { it.first == current }?.second ?: current
        dashboards.refresh()
    }

    /** One of [Choices]: its words, smaller ones under them or "", and what picking it does. */
    private class Choice(val words: String, val under: String, val chosen: Boolean, val pick: () -> Unit)

    /** What can be picked instead of what [row] says, in a list that opens under it, and under that a [hint]. */
    private inner class Choices(private val row: () -> Row, private val hint: String? = null, private val all: () -> List<Choice>) {
        private var box: View? = null

        fun toggle() { moving(); if (box == null) { open(); box?.let(::inView) } else close() }

        fun refresh() { if (box != null) { close(); open() } }

        private fun close() {
            box?.let { (it.parent as LinearLayout).removeView(it) }
            box = null
            row().turned = false
        }

        private fun open() {
            val list = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(8), 0, px(8), px(8)) }
            for (choice in all()) list.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(44)
                setPadding(px(12), px(6), px(12), px(6))
                // All of it: what tells two apart may come last.
                addView(ui.text(15f, if (choice.chosen) c.tx else c.mu, if (choice.chosen) Inter.MEDIUM else Inter.REGULAR).apply { text = choice.words })
                if (choice.under.isNotEmpty() && choice.under != choice.words) addView(line(12.5f, choice.under, c.mu))
                isSelected = choice.chosen
                isFocusable = true
                saysButton()
                background = ripple(if (choice.chosen) ui.surface(12f, OverlayLook.withAlpha(c.a, 0.16f), Color.TRANSPARENT) else null, 12f)
                setOnClickListener { if (choice.chosen) toggle() else choice.pick() }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            hint?.let { list.addView(ui.text(12.5f, c.mu).apply { text = it; setLineSpacing(px(2).toFloat(), 1f); setPadding(px(12), px(8), px(12), px(4)) }) }
            val into = row().parent as LinearLayout
            into.addView(list, into.indexOfChild(row()) + 1, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            box = list
            row().turned = true
        }
    }

    private fun line(sp: Float, words: String, ink: Int, weight: Int = Inter.REGULAR) = ui.text(sp, ink, weight).apply {
        text = words
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }

    // ---- what draws it

    private fun drawnBy() = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(px(16), px(13), px(16), px(14))
        addView(ui.text(15f).apply { text = T("pocket.drawnBy") })
        fun engine(label: String, vitro: Boolean) = vitro.let { it == now.vitro }.let { chosen ->
            ui.text(14f, if (chosen) c.bg else c.mu, Inter.MEDIUM).apply {
                text = label
                gravity = Gravity.CENTER
                minHeight = px(TAP_DP)
                setPadding(px(6), 0, px(6), 0)
                isSelected = chosen
                isFocusable = true
                background = ripple(if (chosen) ui.surface(10f, c.tx, Color.TRANSPARENT) else null, 10f)
                setOnClickListener { if (!chosen) actions.drawWithVitro(vitro) }
            }
        }
        val vitro = engine(T("pocket.drawnBy.vitro"), true)
        val choice = SideBySide(context, vitro, engine(T("pocket.drawnBy.browser"), false), main = vitro, gap = 0, shares = true).apply {
            background = ui.surface(12f, c.s2, Color.TRANSPARENT)
            setPadding(px(3), px(3), px(3), px(3))
        }
        addView(choice, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(11) })
        addView(ui.text(12.5f, c.mu).apply { text = T("pocket.drawnBy.note") }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(9) })
    }

    // ---- its pieces

    private fun group(fill: LinearLayout.() -> Unit) = body.addView(LinearLayout(context).apply {
        orientation = VERTICAL
        background = ui.surface(18f)
        clipToOutline = true
        fill()
    }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(12) })

    private fun LinearLayout.line() = addView(View(context).apply { setBackgroundColor(c.bd) }, LayoutParams(MATCH_PARENT, px(1).coerceAtLeast(1)))

    /** A row that says what it will do before it does: [why] and the button open under it. */
    private fun LinearLayout.ask(label: String, ink: Int, why: String, yes: String, act: () -> Unit) {
        val more = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            setPadding(px(16), 0, px(16), px(16))
        }
        lateinit var row: Row
        fun show(on: Boolean) { moving(); more.visibility = if (on) View.VISIBLE else View.GONE; row.turned = on; if (on) inView(more) }
        row = Row(label, ink, Sign.DOWN) { show(more.visibility != View.VISIBLE) }
        more.addView(ui.text(13.5f, c.mu).apply { text = why; setLineSpacing(px(3).toFloat(), 1f) })
        fun button(v: TextView, act: () -> Unit) = v.apply {
            textSize = 14f
            minHeight = px(TAP_DP)
            setPadding(px(10), px(12), px(10), px(12))
            setOnClickListener { act() }
        }
        val go = button(ui.primary(yes)) { act() }
        more.addView(SideBySide(context, button(ui.ghost(T("pocket.notNow"))) { show(false) }, go, main = go, gap = px(8)),
            LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14) })
        addView(row)
        addView(more)
    }

    /** What opened under a row comes up where its buttons can be seen; of one taller than the window, its first words. */
    private fun inView(opened: View) = opened.addOnLayoutChangeListener(object : OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
            v.removeOnLayoutChangeListener(this)
            post {
                val window = (body.parent as View).height
                if (v.isShown) v.requestRectangleOnScreen(Rect(0, 0, v.width, minOf(v.height, window)))
            }
        }
    })

    private fun moving() {
        if (Motion.animatorsOn(context) && isLaidOut) TransitionManager.beginDelayedTransition(body, AutoTransition().setDuration(180).setOrdering(AutoTransition.ORDERING_TOGETHER))
    }

    private fun ripple(under: GradientDrawable?, radius: Float) =
        RippleDrawable(android.content.res.ColorStateList.valueOf(press), under, ui.surface(radius, Color.WHITE, Color.TRANSPARENT))

    /** Its words, what it's set to, and a sign for what a tap does. Without [act] it only tells. [wide]: its words may be long, and it's set to nothing. */
    private inner class Row(label: String, ink: Int = c.tx, sign: Int? = null, wide: Boolean = false, act: (() -> Unit)? = null) : LinearLayout(context) {
        // Android ends no line after a hyphen, and would cut "Home-Assistant-App" anywhere: an invisible space lets it.
        private val words = if (wide) line(15f, label, ink) else ui.name(15f, ink).apply { text = label.replace("-", "-\u200B") }
        private val small = line(12.5f, "", c.mu).apply { visibility = View.GONE }
        private val says = ui.text(14f, c.mu).apply { gravity = Gravity.END; setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE }
        private val beside = FrameLayout(context).apply { addView(says, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL)); visibility = View.GONE }
        private val said = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(words)
            addView(small, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(3) })
        }
        private val mark = sign?.let { Sign(context, it, c.mu) }

        var value: String = ""
            set(v) { field = v; says.text = v; place(under = under.isNotEmpty()) }

        var name: String = label
            set(v) { field = v; words.text = v }

        /** Smaller words under its own. */
        var under: String = ""
            set(v) { field = v; small.text = v; small.visibility = if (v.isEmpty()) View.GONE else View.VISIBLE }

        /** What it opens is open under it. */
        var turned = false
            set(v) { field = v; mark?.animate()?.rotation(if (v) 180f else 0f)?.setDuration(180)?.start() }

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(52)
            setPadding(px(16), px(8), px(if (sign == null) 16 else 12), px(8))
            addView(said, LayoutParams(0, WRAP_CONTENT, 1f))
            if (!wide) addView(beside, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(14) })
            if (mark != null) addView(mark, LayoutParams(px(20), px(20)).apply { marginStart = px(6) })
            if (act != null) {
                isFocusable = true
                background = ripple(null, 0f)
                setOnClickListener { act() }
                saysButton()
            }
        }

        /** What it's set to is beside the words where all of it fits, else under them, where it shortens last. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (value.isNotEmpty()) {
                val taken = paddingLeft + paddingRight + px(14) + if (mark == null) 0 else px(26)
                val room = MeasureSpec.getSize(widthMeasureSpec) - taken - ceil(words.paint.measureText(name))
                place(under = room < says.paint.measureText(value) + 1)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private fun place(under: Boolean) {
            val seen = if (under || value.isEmpty()) View.GONE else View.VISIBLE
            if (beside.visibility != seen) {
                beside.visibility = seen
                said.layoutParams = if (seen == View.GONE) LayoutParams(0, WRAP_CONTENT, 1f) else LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            }
            val words = if (under) value else ""
            if (this.under != words) this.under = words
        }
    }

    private companion object {
        /** What a finger hits without aiming. */
        const val TAP_DP = 44
    }

    /** One stroked sign on a 24-unit grid. Pointing back follows the reading direction. */
    internal class Sign(context: Context, private val sign: Int, private val ink: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = ink }
        private val path = Path().apply {
            when (sign) {
                BACK -> { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) }
                ADD -> { moveTo(12f, 6f); lineTo(12f, 18f); moveTo(6f, 12f); lineTo(18f, 12f) }
                DOWN -> { moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f) }
                OPEN -> { addRoundRect(5f, 11f, 19f, 20f, 2f, 2f, Path.Direction.CW); moveTo(8f, 11f); lineTo(8f, 7f); arcTo(8f, 3f, 16f, 11f, 180f, 150f, false) }
                else -> { moveTo(8f, 16f); lineTo(16.5f, 7.5f); moveTo(9.5f, 7.5f); lineTo(16.5f, 7.5f); lineTo(16.5f, 14.5f) }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height, (24 * resources.displayMetrics.density).toInt()) / 24f
            canvas.save()
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(if (sign == BACK && layoutDirection == LAYOUT_DIRECTION_RTL) -size else size, size)
            canvas.translate(-12f, -12f)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        companion object {
            const val BACK = 0
            const val DOWN = 1
            const val OUT = 2
            const val ADD = 3

            /** An open lock. */
            const val OPEN = 4
        }
    }
}
