/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioText
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.SetupLight

/**
 * "Use the built-in radio?" on the panel's setup (#1878): a tile for Zigbee and one for Thread, whichever this frame has
 * a role for, and one to leave it off. The lit one shows its roles where it has two. Main thread.
 */
class RadioChoiceTiles(context: Context, modes: Set<RadioMode>, private val onPick: (RadioMode) -> Unit) : LinearLayout(context) {
    private val g = Glass(context)

    var chosen: RadioMode = RadioMode.ZIGBEE_TCP
        set(v) { field = v; rebind() }

    /** The roles side by side, or one under the other where they don't fit: a phone with large letters. */
    private class Roles(context: Context) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var need = 0
            for (i in 0 until childCount) getChildAt(i).let { it.measure(any, any); need += it.measuredWidth }
            val beside = need + GAP * resources.displayMetrics.density * (childCount - 1) <= MeasureSpec.getSize(widthMeasureSpec)
            orientation = if (beside) HORIZONTAL else VERTICAL
            for (i in 1 until childCount) (getChildAt(i).layoutParams as LayoutParams).marginStart = if (beside) (GAP * resources.displayMetrics.density).toInt() else 0
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        private companion object { const val GAP = 8f }
    }

    private inner class Tech(icon: LineIcon, val name: String, val line: () -> String, val roles: List<Pair<RadioMode, () -> String>>) {
        val chips = roles.takeIf { it.size > 1 }.orEmpty().map { (mode, words) ->
            mode to TextView(context).apply {
                text = words()
                textSize = 13.5f
                typeface = Inter.typeface(context, Inter.MEDIUM, 13.5f)
                gravity = Gravity.CENTER
                minHeight = g.px(48f)
                isFocusable = true
                setOnClickListener { pick(mode) }
            }
        }
        private val row = chips.takeIf { it.isNotEmpty() }?.let { cs ->
            Roles(context).apply { cs.forEach { (_, v) -> addView(v, LayoutParams(-2, -2)) } }
        }
        val tile = ChoiceTile(context, icon, wide = true, ChoiceTile.Role.ONE_OF).apply {
            onTap = { if (roles.none { it.first == chosen }) pick(roles.first().first) }
        }

        fun bind() {
            val lit = roles.any { it.first == chosen }
            tile.say(name, line())
            tile.on = lit
            tile.under(row.takeIf { lit }, gap = 4f)
            chips.forEachIndexed { i, (mode, v) ->
                val words = roles[i].second()
                if (v.text.toString() != words) v.text = words
                val on = mode == chosen
                v.isSelected = on
                v.contentDescription = "$name, $words"
                v.setTextColor(if (on) Glass.BG else Glass.TX)
                // 36 high to look at, 48 to a finger.
                v.background = InsetDrawable(g.surface(999f, if (on) SetupLight.now.a else Glass.S1, if (on) 0 else Glass.BD), 0, g.px(6f), 0, g.px(6f))
                v.setPadding(g.px(14f), g.px(14f), g.px(14f), g.px(14f)) // a background brings its own
            }
        }
    }

    private var offered: Set<RadioMode>? = null
    private var techs = emptyList<Tech>()

    init {
        orientation = VERTICAL
        update(modes)
    }

    /** The frame may offer more once its agent runs, with the step already open. */
    fun update(modes: Set<RadioMode>) {
        if (modes == offered) return
        offered = modes
        removeAllViews()
        techs = listOf(
            Tech(LineIcon.ZIGBEE, RoleStyle.tileLines(RadioMode.ZIGBEE_TCP).first, { radioText("radio.setup.zigbee") },
                listOf(RadioMode.ZIGBEE_TCP to { radioText("radio.coordChip") }, RadioMode.ZIGBEE_ROUTER to { radioText("radio.repeatChip") }).filter { it.first in modes }),
            Tech(LineIcon.THREAD, RoleStyle.tileLines(RadioMode.THREAD).first, { if (chosen == RadioMode.THREAD_ROUTER) radioText("radio.setup.threadJoins") else radioText("radio.setup.thread") },
                listOf(RadioMode.THREAD to { radioText("radio.borderChip") }, RadioMode.THREAD_ROUTER to { radioText("radio.repeatChip") }).filter { it.first in modes }),
            Tech(LineIcon.OFF, radioText("radio.setup.off"), { radioText("radio.setup.off.detail") }, listOf(RadioMode.OFF to { "" })),
        ).filter { it.roles.isNotEmpty() }
        techs.forEachIndexed { i, t -> addView(t.tile, LayoutParams(-1, -2).apply { if (i > 0) topMargin = g.px(10f) }) }
        rebind()
    }

    /** Made anew in the panel's language now. */
    fun retranslate() { val m = offered ?: return; offered = null; update(m) }

    private fun pick(m: RadioMode) {
        if (!isEnabled) return
        chosen = m
        onPick(m)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        techs.forEach { it.tile.isEnabled = enabled }
    }

    private fun rebind() = techs.forEach { it.bind() }
}
