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
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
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

private val T = Catalog("pocket")

/**
 * Glassworks Pocket's settings, one short page ([PocketMenu] shows it in the side menu): which dashboard opens, what draws
 * it, and the two ways out, a wall panel and signing out. Each asks once more in place, since both end what's on screen.
 * It's in the dashboard's own colors ([OverlayLook]), as the sidebar beside it is.
 */
@SuppressLint("ViewConstructor")
internal class PocketSettings(context: Context, private val now: Now, look: OverlayLook, private val actions: Actions) : LinearLayout(context) {

    /** What it shows, as it opens. */
    class Now(
        /** Home Assistant's host, as someone would type it. */
        val home: String,
        /** The dashboard that opens, one of [DashboardOptions.pickerOptions]. */
        val dashboard: (List<Dashboard>) -> String,
        val vitro: Boolean,
        val version: String,
        /** The Home Assistant app is on the phone, and this wasn't opened beside a row for it. */
        val homeAssistantApp: Boolean,
    )

    interface Actions {
        fun back()
        fun openWith(option: String)
        fun drawWithVitro(on: Boolean)
        fun openHomeAssistantApp()
        fun useAsWallPanel()
        fun signOut()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private val press = OverlayLook.withAlpha(c.tx, 0.12f)
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(14), px(4), px(14), px(20)) }
    private lateinit var opensWith: Row
    private var choices: View? = null
    private val heard: (List<Dashboard>) -> Unit = { post { showDashboard(it) } }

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

        group {
            opensWith = Row(T("pocket.opensWith"), sign = Sign.DOWN) { toggleChoices() }
            addView(opensWith)
            line()
            addView(Row(T("pocket.connectedTo")).apply { value = now.home })
        }
        group {
            addView(drawnBy())
        }
        if (now.homeAssistantApp) group { addView(Row(T("pocket.haApp"), sign = Sign.OUT) { actions.openHomeAssistantApp() }) }
        group {
            ask(T("pocket.wall"), c.tx, T("pocket.wall.body"), T("pocket.wall.yes")) { actions.useAsWallPanel() }
            line()
            ask(T("pocket.signOut"), look.glassRose, T("pocket.signOut.body"), T("pocket.signOut")) { actions.signOut() }
        }
        body.addView(ui.text(12.5f, c.mu).apply {
            text = T("pocket.name") + "\n" + T("pocket.version", "version" to now.version)
            gravity = Gravity.CENTER
            setLineSpacing(px(3).toFloat(), 1f)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(6) })
        showDashboard(Dashboards.latest.orEmpty())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Dashboards.addListener(heard)
        Dashboards.latest?.let(::showDashboard)
    }

    override fun onDetachedFromWindow() {
        Dashboards.removeListener(heard)
        super.onDetachedFromWindow()
    }

    // ---- which dashboard opens

    private fun named(option: String) = when (option) {
        DashboardOptions.DEFAULT -> T("pocket.opensWith.default")
        DashboardOptions.CUSTOM -> T("pocket.opensWith.other")
        else -> option
    }

    private fun showDashboard(list: List<Dashboard>) {
        opensWith.value = named(now.dashboard(list))
        if (choices != null) { closeChoices(); openChoices(list) }
    }

    private fun toggleChoices() {
        moving()
        if (choices == null) openChoices(Dashboards.latest.orEmpty()) else closeChoices()
    }

    private fun closeChoices() {
        choices?.let { (it.parent as LinearLayout).removeView(it) }
        choices = null
        opensWith.turned = false
    }

    private fun openChoices(list: List<Dashboard>) {
        val current = now.dashboard(list)
        val box = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(8), 0, px(8), px(8)) }
        for (option in DashboardOptions.pickerOptions(list, current)) {
            val chosen = option == current
            box.addView(ui.text(15f, if (chosen) c.tx else c.mu, if (chosen) Inter.MEDIUM else Inter.REGULAR).apply {
                text = named(option)
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                minHeight = px(44)
                setPadding(px(12), 0, px(12), 0)
                isSelected = chosen
                isFocusable = true
                background = ripple(if (chosen) ui.surface(12f, OverlayLook.withAlpha(c.a, 0.16f), Color.TRANSPARENT) else null, 12f)
                setOnClickListener { if (chosen) toggleChoices() else actions.openWith(option) }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val into = opensWith.parent as LinearLayout
        into.addView(box, into.indexOfChild(opensWith) + 1, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        choices = box
        opensWith.turned = true
    }

    // ---- what draws it

    private fun drawnBy() = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(px(16), px(13), px(16), px(14))
        addView(ui.text(15f).apply { text = T("pocket.drawnBy") })
        val choice = LinearLayout(context).apply {
            background = ui.surface(12f, c.s2, Color.TRANSPARENT)
            setPadding(px(3), px(3), px(3), px(3))
            for ((label, vitro) in listOf(T("pocket.drawnBy.vitro") to true, T("pocket.drawnBy.browser") to false)) {
                val chosen = vitro == now.vitro
                addView(ui.text(14f, if (chosen) c.bg else c.mu, Inter.MEDIUM).apply {
                    text = label
                    gravity = Gravity.CENTER
                    minHeight = px(42)
                    isSelected = chosen
                    isFocusable = true
                    background = ripple(if (chosen) ui.surface(10f, c.tx, Color.TRANSPARENT) else null, 10f)
                    setOnClickListener { if (!chosen) actions.drawWithVitro(vitro) }
                }, LayoutParams(0, WRAP_CONTENT, 1f))
            }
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
        fun show(on: Boolean) { moving(); more.visibility = if (on) View.VISIBLE else View.GONE; row.turned = on }
        row = Row(label, ink, Sign.DOWN) { show(more.visibility != View.VISIBLE) }
        more.addView(ui.text(13.5f, c.mu).apply { text = why; setLineSpacing(px(3).toFloat(), 1f) })
        more.addView(LinearLayout(context).apply {
            fun button(v: TextView, act: () -> Unit) = v.apply {
                textSize = 14f
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                setPadding(px(10), px(12), px(10), px(12))
                setOnClickListener { act() }
            }
            addView(button(ui.ghost(T("pocket.notNow"))) { show(false) }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(8) })
            addView(button(ui.primary(yes)) { act() }, LayoutParams(0, WRAP_CONTENT, 1f))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14) })
        addView(row)
        addView(more)
    }

    private fun moving() {
        if (Motion.animatorsOn(context) && isLaidOut) TransitionManager.beginDelayedTransition(body, AutoTransition().setDuration(180).setOrdering(AutoTransition.ORDERING_TOGETHER))
    }

    private fun ripple(under: GradientDrawable?, radius: Float) =
        RippleDrawable(android.content.res.ColorStateList.valueOf(press), under, ui.surface(radius, Color.WHITE, Color.TRANSPARENT))

    /** Its words, what it's set to, and a sign for what a tap does. Without [act] it only tells. */
    private inner class Row(label: String, ink: Int = c.tx, sign: Int? = null, act: (() -> Unit)? = null) : LinearLayout(context) {
        private val says = ui.text(14f, c.mu).apply { gravity = Gravity.END; setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE }
        private val mark = sign?.let { Sign(context, it, c.mu) }

        var value: String = ""
            set(v) { field = v; says.text = v; says.visibility = if (v.isEmpty()) View.GONE else View.VISIBLE }

        /** What it opens is open under it. */
        var turned = false
            set(v) { field = v; mark?.animate()?.rotation(if (v) 180f else 0f)?.setDuration(180)?.start() }

        init {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(52)
            setPadding(px(16), px(8), px(if (sign == null) 16 else 12), px(8))
            // The words keep their own width: what it's set to shortens.
            addView(ui.text(15f, ink).apply { text = label }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(FrameLayout(context).apply { addView(says, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL)) }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(14) })
            if (mark != null) addView(mark, LayoutParams(px(20), px(20)).apply { marginStart = px(6) })
            if (act != null) {
                isFocusable = true
                background = ripple(null, 0f)
                setOnClickListener { act() }
                accessibilityDelegate = object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.Button"
                    }
                }
            }
        }
    }

    /** One stroked sign on a 24-unit grid. Pointing back follows the reading direction. */
    private class Sign(context: Context, private val sign: Int, private val ink: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = ink }
        private val path = Path().apply {
            when (sign) {
                BACK -> { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) }
                DOWN -> { moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f) }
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
        }
    }
}
