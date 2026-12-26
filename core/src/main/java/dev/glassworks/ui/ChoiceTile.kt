/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * One choice on setup's screens (#1878): an icon, a name and a line on glass, lit in [SetupLight] while it's [on]. A
 * [wide] one takes the whole row and has room for a word at its end and a view under its line. Main thread.
 */
class ChoiceTile(context: Context, icon: LineIcon, private val wide: Boolean, private val role: Role) : LinearLayout(context) {
    /** What it is to someone who can't see it: on or off, one of several, or something to press. */
    enum class Role { SWITCH, ONE_OF, BUTTON }

    private val g = Glass(context)
    private val picture = icon.drawable(Glass.MU)
    private val image = ImageView(context).apply { setImageDrawable(picture); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    val name = g.text(if (wide) 16f else 15f, Glass.TX, 600).silent()
    val line = g.text(if (wide) 13.5f else 13f, Glass.MU).apply { setLineSpacing(0f, 1.12f) }.silent()

    /** The word at the end of a [wide] tile: what a tap does, or that it's done. */
    val word = g.text(13.5f, WORD, 600).silent().apply { visibility = View.GONE }
    private val words = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(name)
        addView(line, LayoutParams(-1, -2).apply { topMargin = g.px(2f) })
    }
    private val glass = Pane(g.dp)

    var on = false
        set(v) { field = v; relight() }

    var onTap: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = glass
        minimumHeight = g.px(if (wide) 74f else 82f)
        val side = g.px(if (wide) 16f else 14f)
        setPadding(side, g.px(12f), side, g.px(12f))
        val s = g.px(if (wide) 24f else 22f)
        addView(image, LayoutParams(s, s).apply { marginEnd = g.px(if (wide) 13f else 11f) })
        addView(words, LayoutParams(0, -2, 1f))
        addView(word, LayoutParams(-2, -2).apply { marginStart = g.px(10f) })
        isFocusable = true
        setOnClickListener { onTap?.invoke() }
        relight()
    }

    private fun <T : View> T.silent() = apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun say(name: String, line: String?, word: String? = null) {
        if (this.name.text.toString() != name) this.name.text = name
        if (this.line.text.toString() != line.orEmpty()) this.line.text = line.orEmpty()
        this.line.visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (this.word.text.toString() != word.orEmpty()) { this.word.text = word.orEmpty(); fits() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        room = MeasureSpec.getSize(widthMeasureSpec)
        fits()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var room = 0

    /** The word at the end goes where it would cut one of the others in two: a phone with large letters. The light says it. */
    private fun fits() {
        val beside = room - paddingLeft - paddingRight - g.px(if (wide) 24f + 13f else 22f + 11f) - g.px(10f) - word.paint.measureText(word.text.toString())
        val longest = listOf(name, line).maxOf { t -> t.text.split(' ', '\n').maxOf { t.paint.measureText(it) } }
        val shows = word.text.isNotEmpty() && (room == 0 || longest <= beside)
        if ((word.visibility == View.VISIBLE) != shows) word.visibility = if (shows) View.VISIBLE else View.GONE
    }

    /** A view of its own under the line, or none, [gap] below it. */
    fun under(view: View?, gap: Float = 10f) {
        if (view === words.getChildAt(2)) return // there already: taken out and put back, it loses the keys' and TalkBack's focus
        while (words.childCount > 2) words.removeViewAt(2)
        if (view != null) words.addView(view, LayoutParams(-1, -2).apply { topMargin = g.px(gap) })
    }

    /** Draws it in the light there is now ([SetupLight.now]). */
    fun relight() {
        val a = SetupLight.now.a
        glass.lit(if (on) a else null)
        picture.color = if (on) a else Glass.MU
        word.setTextColor(if (on) a else WORD)
        isSelected = on
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.55f
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = listOf(name, line, word).filter { it.text.isNotEmpty() }.joinToString(", ") { it.text }
        info.className = when (role) {
            Role.SWITCH -> "android.widget.Switch"
            Role.ONE_OF -> "android.widget.RadioButton"
            Role.BUTTON -> "android.widget.Button"
        }
        if (role != Role.BUTTON) {
            info.isCheckable = true
            @Suppress("DEPRECATION") // its replacement is Android 16's
            info.isChecked = on
        }
    }

    /** The glass: a faint fill and a hairline, or the light's own over it. */
    private class Pane(private val dp: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        fun lit(light: Int?) {
            fill.color = if (light == null) FILL else SetupLight.fade(light, 0.17f)
            edge.color = if (light == null) EDGE else SetupLight.fade(light, 0.65f)
            edge.strokeWidth = if (light == null) dp else 1.5f * dp
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val r = RADIUS * dp
            canvas.drawRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), r, r, fill)
            val h = edge.strokeWidth / 2f
            canvas.drawRoundRect(b.left + h, b.top + h, b.right - h, b.bottom - h, r - h, r - h, edge)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private companion object {
        const val RADIUS = 18f
        const val FILL = 0x0CFFFFFF
        const val EDGE = 0x1FFFFFFF
        val WORD = 0xFFD4D4D8.toInt()
    }
}
