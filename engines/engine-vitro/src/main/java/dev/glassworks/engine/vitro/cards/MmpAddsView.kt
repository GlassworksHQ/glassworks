/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Color
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The card's colors as they are now: over cover art they're the art's ([over]). */
internal class MmpColors(val text: Int, val accent: Int, val button: Int, val over: Boolean) {
    /** `--mmp-active-color`: the accent, or half white over cover art. */
    val active: Int = if (over) Color.argb(0x80, 255, 255, 255) else accent
}

/**
 * What mini-media-player 1.16.12 puts under its controls (main.ts:194-206): the shortcuts' buttons and their list
 * (shortcuts.js), the text field (tts.js) and the speaker list (groupList.ts), one under the other, each as wide as this
 * view. Heights are the page's, in CSS px ([heightCss]); [unit] is the card's `--mmp-unit` and [font] its text size.
 * [now] is the player and its group as Home Assistant has them at a tap, which can be later than the last draw. [send]
 * makes a call: every tap is one, and nothing changes here before Home Assistant says so.
 */
@SuppressLint("ViewConstructor")
internal class MmpAddsView(
    private val ctx: VitroCardContext, private val c: MmpConfig, private val unit: Float, private val font: Float,
    private val now: () -> Pair<MmpPlayer, MmpGroup>?, private val send: (MmpCall) -> Unit,
) : ViewGroup(ctx.context) {
    private val buttons = c.shortcuts?.buttons.orEmpty().map { item -> MmpButton(ctx, unit, font, raised = true).apply { show(item, c.shortcuts!!) } }
    private val list = c.shortcuts?.list?.let { MmpDropdownButton(ctx, unit, font) }
    private val menu = HaDropdownPopup()
    private val field = c.tts?.let { HaInputField(ctx, draft = true) }
    private val say = c.tts?.let { MmpButton(ctx, unit, font, raised = false) }
    private val title = if (!c.hasGroupList) null else label(500)
    private val rows = c.speakers.map { (id, name) -> Row(id, name) }
    private val leave = if (!c.hasGroupList) null else groupButton("leave") { it.leave() }
    private val ungroup = if (!c.hasGroupList) null else groupButton("ungroup") { it.ungroup() }
    private val groupAll = if (!c.hasGroupList) null else groupButton("group_all") { g -> g.groupAll(c.speakers.map { it.first }) }

    /** Whether the speaker list is open (`speaker_group.expanded` as the card starts). */
    var groupOpen: Boolean = c.groupExpanded
        private set
    private val line = laidOut(font * 1.6f)

    /** The text field's `margin-top`: none as the second of the card's parts (`.mmp-player__adds > *:nth-child(2)`). */
    private var fieldTop = 8f

    /** `hide_when_off`, and the player is off, unavailable or idle. */
    private var hidden = false

    /** [css] as the page lays it out: in 60ths of a px, which adds up over the rows of a list. */
    private fun laidOut(css: Float): Float = (css * 60f).roundToInt() / 60f

    private fun label(weight: Int): TextView = mmpText(ctx, font, weight)

    /** One listed speaker (groupItem.ts, checkbox.ts): a tap anywhere on the row is one on its switch. */
    private inner class Row(val id: String, val name: String) {
        val switch = HaSwitchView(ctx, full = true).apply { isClickable = false; VitroAccess.notAControl(this) }
        val text = label(400).apply { transformationMethod = PageParagraph }

        /** Where its exact middle is, device px from its top: what's in it goes to the device px nearest its exact place. */
        var centreY = 0f
            set(v) { if (field != v) { field = v; view.forceLayout() } }

        /** How far right of its whole px the side its switch is at is, device px. */
        var restX = 0f
            set(v) { if (field != v) { field = v; view.forceLayout() } }
        val view = object : ViewGroup(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                switch.measure(exactly(px(SWITCH_W)), exactly(px(SWITCH_H)))
                text.measure(MeasureSpec.makeMeasureSpec(ceil(room(text, w / ctx.dp - SWITCH_W - font) * ctx.dp).toInt(), MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
                setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                val w = r - l
                val rtl = pageRtl(this)
                val sw = switch.measuredWidth
                val sx = if (rtl) w - sw else 0
                val exact = centreY - SWITCH_H / 2f * ctx.dp
                val sy = nearest(exact)
                switch.layout(sx, sy, sx + sw, sy + switch.measuredHeight)
                switch.placedAt(restX, exact - sy)
                // `span { margin-left: 1em }` is on its left on every page: a right-to-left name touches its switch.
                val tx = if (rtl) sx - text.measuredWidth else sw + px(font)
                val ty = (centreY - text.lineCount * line * ctx.dp / 2f).roundToInt()
                text.layout(tx, ty, tx + text.measuredWidth, ty + text.measuredHeight)
            }
        }.apply {
            isClickable = true
            addView(switch)
            addView(text)
            onTap { now()?.second?.toggle(this@Row.id)?.let(send) }
        }

        fun height(width: Float): Float = max(SWITCH_H, lines(text, width - SWITCH_W - font) * line) + 2f * laidOut(0.6f * font)
    }

    private fun groupButton(key: String, call: (MmpGroup) -> MmpCall?) = MmpButton(ctx, unit, font, raised = true).apply {
        show(mmpLabel(key).uppercase(Locale.forLanguageTag(HaLocale.current.language)), wraps = true)
        contentDescription = mmpLabel(key)
        onTap { now()?.second?.let(call)?.let(send) }
    }

    init {
        clipChildren = false
        clipToPadding = false
        buttons.forEachIndexed { i, b ->
            val item = c.shortcuts!!.buttons[i]
            b.onTap { now()?.first?.takeIf(::shows)?.let { send(item.call(it.id)) } }
        }
        list?.let { VitroAccess.role(it, A11yRole.BUTTON) }
        list?.onTap { openList() }
        say?.show(mmpLabel("send"), wraps = false)
        say?.onTap { sayIt() }
        field?.bind("", "", name = mmpLabel("tts"), disabled = false, hint = mmpLabel("tts") + "...")
        title?.text = mmpLabel("speaker_management").uppercase(Locale.forLanguageTag(HaLocale.current.language))
        title?.setCssLetterSpacing(0.1f)
        // A browser puts a letter's spacing after it, Android half before it.
        title?.translationX = (if (pageRtl(this)) 0.05f else -0.05f) * font * ctx.dp
        title?.let { lineBox(ctx, it, font / ctx.theme.fontScale, 1.6f, cumulative = true, gecko = true) }
        for (v in buttons + listOfNotNull(list, field, say, title) + rows.map { it.view } + listOfNotNull(leave, ungroup, groupAll)) addView(v)
    }

    fun toggleGroup() { groupOpen = !groupOpen }

    /** A tap on what's still there: a press goes on in a view that's hidden under the finger, and the page has removed it. */
    private fun View.onTap(run: () -> Unit) = setGuardedClickListener { if (isShown) run() }

    /** Whether [p] has the shortcuts shown (`hide_when_off`, shortcuts.js:25-27). */
    private fun shows(p: MmpPlayer): Boolean = c.shortcuts?.hideWhenOff != true || p.isActive

    /** The list's picks (dropdown.js): the current one again sends nothing. */
    private fun openList() {
        val items = c.shortcuts?.list ?: return
        fun current() = now()?.first?.let(::selected).let { at -> items.firstOrNull { it.isAt(at) } }
        if (now()?.first?.let(::shows) != true) return
        menu.options(list!!, ctx.theme, items.map { it to it.name.orEmpty() }, current(), HaDropdown.Placement.MiniSource(unit), icon = { it.icon }) { pick ->
            // The current one as it is at the pick (dropdown.js:29-31): the player can have moved on since the menu opened.
            if (pick !== current()) now()?.first?.takeIf(::shows)?.let { send(pick.call(it.id)) }
        }
    }

    /** `shortcuts.attribute`'s value on the player. */
    private fun selected(p: MmpPlayer): Any? = c.shortcuts?.attribute?.let(p::attribute)

    /** Send: the text goes out once and leaves the field. An empty one isn't sent. */
    private fun sayIt() {
        val tts = c.tts ?: return
        val said = field?.typedText.orEmpty()
        val p = now()?.first
        if (said.isBlank() || p == null) return
        field?.clear()
        send(tts.call(said, p.id, p.group))
    }

    /**
     * What the card shows for [p] and the group [g] manages, in [colors]; [underControls]: with the volume and media controls
     * over it.
     */
    fun bind(p: MmpPlayer, g: MmpGroup, colors: MmpColors, underControls: Boolean) {
        fieldTop = if (underControls) 8f else 0f
        visibility = VISIBLE
        val shortcuts = c.shortcuts?.takeIf { shows(p) }
        val current = selected(p)
        buttons.forEachIndexed { i, b ->
            b.visibility = if (shortcuts != null) VISIBLE else GONE
            b.colors(colors, active = c.shortcuts!!.buttons[i].isAt(current))
        }
        list?.let {
            it.visibility = if (shortcuts != null) VISIBLE else GONE
            val said = MmpPlayer.jsString(current)?.ifEmpty { null } ?: c.shortcuts!!.label
            it.show(said, colors.text)
            it.contentDescription = said
        }
        hidden = shortcuts == null
        if (hidden) menu.dismiss()
        say?.colors(colors, active = false)
        if (colors.over) field?.colors(Color.argb(26, 255, 255, 255), colors.accent) else field?.colors(null, null)

        val open = groupOpen && c.hasGroupList
        title?.visibility = if (open) VISIBLE else GONE
        title?.setTextColor(colors.text)
        for (r in rows) {
            r.view.visibility = if (open) VISIBLE else GONE
            if (!open) continue
            val on = g.has(r.id)
            val can = g.canToggle(r.id)
            r.switch.setOn(on)
            r.switch.isEnabled = can
            // Off, it still takes the touch: it never reaches the card.
            r.view.isEnabled = can
            r.text.setTextColor(colors.text)
            r.text.alpha = if (can) 1f else 0.65f
            val said = mmpSpeakerName(ctx, r.name, r.id == g.master, font)
            if (r.text.text.toString() != said.toString()) {
                r.text.text = said
                lineBox(ctx, r.text, font / ctx.theme.fontScale, 1.6f, cumulative = true, gecko = true)
            }
            VitroAccess.role(r.view, A11yRole.SWITCH, said.toString()) { on }
        }
        fun button(b: MmpButton?, shown: Boolean, enabled: Boolean) {
            b?.visibility = if (open && shown) VISIBLE else GONE
            b?.colors(colors, active = false)
            b?.isEnabled = enabled
            b?.alpha = if (enabled) 1f else 0.25f
        }
        button(leave, shown = true, enabled = g.isGrouped)
        button(ungroup, shown = g.isGrouped && g.isMaster, enabled = true)
        button(groupAll, shown = true, enabled = g.isMaster)
        requestLayout()
    }

    // ---- layout: each part's box in CSS px in a [w] wide column, from the top.

    /** A text's width in [width]: a browser breaks between words alone, so its longest one runs on past a narrower box. */
    private fun room(tv: TextView, width: Float): Float {
        val t = tv.text
        var longest = 0f
        var from = 0
        for (i in 0..t.length) if (i == t.length || t[i] == ' ') { longest = max(longest, Layout.getDesiredWidth(t, from, i, tv.paint)); from = i + 1 }
        return max(width, longest / ctx.dp)
    }

    private fun lines(tv: TextView, width: Float): Int {
        val room = room(tv, width) * ctx.dp
        if (Layout.getDesiredWidth(tv.text, tv.paint) <= room) return 1
        return android.text.StaticLayout.Builder.obtain(tv.text, 0, tv.text.length, tv.paint, ceil(room).toInt().coerceAtLeast(1))
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build().lineCount
    }

    /** How far past its sides something of it runs in the width last laid out: words, and the field with its button. */
    var spills = false
        private set

    private fun boxes(w: Float, out: ((View, MmpBox) -> Unit)?): Float {
        spills = false
        val rtl = pageRtl(this)
        fun put(v: View, x: Float, y: Float, width: Float, h: Float, flip: Boolean = true) =
            out?.invoke(v, MmpBox(if (rtl && flip) w - x - width else x, y, width, h))
        var y = 0f
        val shown = buttons.filter { it.visibility != GONE }
        if (c.shortcuts?.hasButtons == true && (buttons.isEmpty() || shown.isNotEmpty()) && !hidden) {
            y += 8f
            val s = c.shortcuts
            for (row in shown.chunked(s.columns)) {
                val h = max(s.height, row.maxOf { it.contentHeight() })
                val each = w / row.size
                row.forEachIndexed { i, b -> b.cssWidth = each - 8f; put(b, i * each + 4f, y + 4f, each - 8f, h) }
                y += h + 8f
            }
        }
        val listed = list?.takeIf { it.visibility != GONE }?.let { put(it, 0f, y + 2f, w, unit - 4f); y += unit } != null
        if (field != null && say != null) {
            // `:host { margin: 8px 4px 0 }`, the input's own `margin-right: 8px` (on its right on every page), Send at 30 px.
            // The field isn't narrower than its `<input>` and its sides, so in a narrow card Send gives way, down to its padding.
            val full = say.textWidth() + 16f + 0.8f * font
            // The list button's `margin: 2px 0` and the field's own collapse into the larger one.
            val top = if (listed) max(fieldTop - 2f, 0f) else fieldTop
            val iw = max(w - 8f - 8f - full, FIELD_MIN_W)
            val sw = min(full, max(w - 8f - 8f - iw, 0.8f * font))
            if (iw + sw > w - 16f + 0.5f) spills = true
            put(field, if (rtl) w - 4f - 8f - iw else 4f, y + top, iw, FIELD_H, flip = false)
            put(say, 4f + iw + 8f, y + top + (FIELD_H - SAY_H) / 2f, sw, SAY_H)
            y += top + FIELD_H
        }
        if (title != null && title.visibility != GONE) {
            // `.mmp-group-list { margin-left: 8px }`, its buttons' `margin: 8px 8px 0 0`: on those sides on every page too.
            val x = if (rtl) 0f else 8f
            val inner = w - 8f
            val left = if (rtl) 8f else x
            val th = lines(title, inner) * line
            // A px more than its longest word, which the box's rounding could take a part of.
            val tw = room(title, inner).let { if (it > inner) it + 1f else it }
            if (tw > inner) spills = true
            put(title, if (rtl) left + inner - tw else left, y + 8f, tw, th, flip = false)
            y += 12f + th
            for (r in rows) {
                val h = r.height(inner)
                if (room(r.text, 0f) > inner - SWITCH_W - font) spills = true
                put(r.view, left, y, inner, h, flip = false)
                y += h
            }
            val row = listOfNotNull(leave, ungroup, groupAll).filter { it.visibility != GONE }
            val each = min(inner / 2f, (inner - 8f * row.size) / row.size)
            val h = max(0.8f * unit, row.maxOf { lines(it.label, each - 16f) } * line)
            row.forEachIndexed { i, b ->
                val at = i * (each + 8f)
                put(b, if (rtl) left + inner - at - each - 8f else left + at, y + 8f, each, h, flip = false)
            }
            y += 8f + h + 8f
        }
        return y
    }

    /** How tall it is, CSS px, in [width]. */
    fun heightCss(width: Float): Float = boxes(width, null)

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
    private fun px(css: Float) = (css * ctx.dp).roundToInt()

    /** Its exact place in the card, CSS px: its parts go to the device px nearest theirs, as the page's do. */
    private var originX = 0f
    private var originY = 0f

    fun placedAt(x: Float, y: Float) {
        if (originX == x && originY == y) return
        originX = x
        originY = y
        forceLayout()
    }

    /** The device px nearest [px]; a half goes up, also one the sums before it left a hair short. */
    private fun nearest(px: Float): Int = (px + 0.01f).roundToInt()

    private fun x(css: Float) = px(originX + css) - px(originX)
    private fun y(css: Float) = px(originY + css) - px(originY)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = boxes(w / ctx.dp) { v, b ->
            val top = y(b.y)
            val middle = (originY + b.y + b.h / 2f) * ctx.dp - px(originY) - top
            when (v) {
                is MmpButton -> { v.centreY = middle; v.centreX = (originX + v.contentMiddle(b, pageRtl(this))) * ctx.dp - px(originX) - x(b.x) }
                is MmpDropdownButton -> v.centreY = middle
                else -> rows.firstOrNull { it.view === v }?.let {
                    val side = if (pageRtl(this)) b.right else b.x
                    it.centreY = middle
                    it.restX = (originX + side) * ctx.dp - px(originX) - x(side)
                }
            }
            v.measure(exactly(x(b.right) - x(b.x)), exactly(y(b.bottom) - top))
        }
        setMeasuredDimension(w, px(h))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        boxes((r - l) / ctx.dp) { v, box -> v.layout(x(box.x), y(box.y), x(box.right), y(box.bottom)) }
    }

    /**
     * An unsent text goes with the card, as Home Assistant's page drops it with its view: another view of the dashboard,
     * a condition, Home Assistant's own page or another screen in the dashboard's place. The screen turning off hides
     * the window's root alone, and a card scrolled away isn't hidden: it stays then. Off the window, the field drops it itself.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE && changedView !== rootView) field?.clear()
    }

    /** The card goes, or fails: no menu of its stays open. */
    fun dismiss() = menu.dismiss()

    private companion object {
        /** `ha-switch`: 48 by 24 px. */
        const val SWITCH_W = 48f
        const val SWITCH_H = 24f
        /** `ha-input`: 56 px and the 8 px it keeps under itself. */
        const val FIELD_H = 64f
        /** Its `<input>`'s own 172 px in GeckoView, and 16 px at both sides. */
        const val FIELD_MIN_W = 204f
        const val SAY_H = 30f
    }
}
