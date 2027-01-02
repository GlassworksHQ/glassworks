/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * One choice on setup's screens (#1878): an icon, a name and a line on glass, lit in [SetupLight] while it's [on]. A
 * [wide] one takes the whole row and has room for a badge by its name, a word at its end and a view under its line. Main
 * thread.
 */
class ChoiceTile(context: Context, icon: LineIcon, private val wide: Boolean, private val role: Role) : LinearLayout(context) {
    /** What it is to someone who can't see it: on or off, one of several, or something to press. */
    enum class Role { SWITCH, ONE_OF, BUTTON }

    private val g = Glass(context)
    private val image = ImageView(context).apply { setImageDrawable(icon.drawable(Glass.TX)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    val name = g.text(if (wide) 17f else 16f, Glass.TX, 600).silent()
    val line = g.text(if (wide) 14.5f else 13.5f, LINE).apply { setLineSpacing(0f, 1.1f); breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED }.silent()

    /** A word in a pill beside the name of a [wide] one: "Recommended", or "Beta". */
    val badge = g.text(12.5f, BADGE, 600).apply { setPadding(g.px(9f), g.px(2f), g.px(9f), g.px(3f)); visibility = View.GONE }.silent()

    /** The word at the end of a [wide] tile: what a tap does, or that it's done. */
    val word = g.text(15f, Glass.TX, 600).silent().apply { visibility = View.GONE }
    private val words = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(FlowRow(context, g.px(9f), g.px(3f)).apply { addView(name); addView(badge) })
        addView(line, LayoutParams(-1, -2).apply { topMargin = g.px(1f) })
    }
    private val glass = LitGlass(g.dp, RADIUS)

    var on = false
        set(v) {
            val was = field
            field = v
            isSelected = v
            glass.lit(v, moves = v != was && isShown && isAttachedToWindow && Motion.animatorsOn(context))
        }

    var onTap: (() -> Unit)? = null

    /** What's picked in the view under its line ([under]), said with its own words. */
    var also: String? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = glass
        room(tight = false)
        val s = g.px(ICON)
        addView(image, LayoutParams(s, s).apply { marginEnd = g.px(if (wide) 14f else 12f) })
        addView(words, LayoutParams(0, -2, 1f))
        addView(word, LayoutParams(-2, -2).apply { marginStart = g.px(10f) })
        isFocusable = true
        setOnClickListener { onTap?.invoke() }
    }

    /** Nine to a screen are a little lower ([tight]), and wide ones with more to come under their line. */
    fun room(tight: Boolean) {
        minimumHeight = g.px(if (wide) (if (tight) 54f else 76f) else if (tight) 56f else 62f)
        val v = g.px(if (wide) (if (tight) 8f else 12f) else if (tight) 6f else 9f)
        // Where setup's words are drawn smaller, the line's own edge would cut the tails of its letters.
        val tails = if (wide && tight) g.px(3f) else 0
        line.setPadding(0, 0, 0, tails)
        setPadding(g.px(if (wide) 16f else 14f), v, g.px(if (wide) 16f else 12f), v - tails)
    }

    private fun <T : View> T.silent() = apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** [badge]: how a choice is ("Recommended"), [quiet] when that's no advice ("Beta"). [word]: what a tap does. */
    fun say(name: String, line: String?, word: String? = null, badge: String? = null, quiet: Boolean = false) {
        if (this.name.text.toString() != name) this.name.text = name
        if (this.line.text.toString() != line.orEmpty()) this.line.text = line.orEmpty()
        this.line.visibility = if (line.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (this.badge.text.toString() != badge.orEmpty()) this.badge.text = badge.orEmpty()
        this.badge.visibility = if (badge.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (this.badge.background == null || quiet != quietBadge) { quietBadge = quiet; this.badge.background = if (quiet) g.surface(99f, Color.TRANSPARENT, 0x40FFFFFF) else g.surface(99f, 0x1FFFFFFF, Color.TRANSPARENT) }
        if (this.word.text.toString() != word.orEmpty()) { this.word.text = word.orEmpty(); fits() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        room = MeasureSpec.getSize(widthMeasureSpec)
        fits()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Whether its line would fit on one in a tile [width] pixels wide, with letters [sp] large. */
    fun oneLine(width: Int, sp: Float): Boolean {
        val p = android.text.TextPaint(line.paint).apply { textSize = sp * resources.displayMetrics.scaledDensity }
        return p.measureText(line.text.toString()) <= width - paddingLeft - paddingRight - g.px(ICON + if (wide) 14f else 12f)
    }

    /** Whether no word of its name is longer than a tile [width] pixels wide has room for: Android would break it anywhere. */
    fun wordsFit(width: Int): Boolean =
        name.text.split(' ').maxOf { name.paint.measureText(it) } <= width - paddingLeft - paddingRight - g.px(ICON + if (wide) 14f else 12f)

    fun lineSize(sp: Float) { if (line.textSize != sp * resources.displayMetrics.scaledDensity) line.textSize = sp }

    private var quietBadge = false
    private var room = 0

    /** The word at the end goes where it would cut one of the others in two: a phone with large letters. The light says it. */
    private fun fits() {
        val beside = room - paddingLeft - paddingRight - g.px(ICON + if (wide) 14f else 12f) - g.px(10f) - word.paint.measureText(word.text.toString())
        val longest = listOf(name, line, badge).maxOf { t -> t.text.split(' ', '\n').maxOf { t.paint.measureText(it) } }
        val shows = word.text.isNotEmpty() && (room == 0 || longest <= beside)
        if ((word.visibility == View.VISIBLE) != shows) word.visibility = if (shows) View.VISIBLE else View.GONE
    }

    /** A view of its own under the line, or none, [gap] below it. */
    fun under(view: View?, gap: Float = 10f) {
        if (view === words.getChildAt(2)) return // there already: taken out and put back, it loses the keys' and TalkBack's focus
        while (words.childCount > 2) words.removeViewAt(2)
        if (view != null) words.addView(view, LayoutParams(-1, -2).apply { topMargin = g.px(gap) })
    }

    /** Made before somebody's home had its colors, and shown after: it takes them as it comes. */
    override fun onAttachedToWindow() { super.onAttachedToWindow(); relight() }

    /** Draws it in the light there is now ([SetupLight.now]). */
    fun relight() = glass.relight()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = (listOf(name, badge, line, word).map { it.text } + also.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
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

    private companion object {
        const val RADIUS = 18f
        const val ICON = 24f
        val LINE = 0xFFCBCCD5.toInt()
        val BADGE = 0xFFF4F4F5.toInt()
    }
}
