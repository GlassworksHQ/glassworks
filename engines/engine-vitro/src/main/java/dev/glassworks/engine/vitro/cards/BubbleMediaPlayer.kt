/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.BubbleMedia
import dev.glassworks.engine.vitro.model.BubbleSlider
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.windowWidthDp
import kotlin.math.floor
import kotlin.math.max
import org.json.JSONObject

/**
 * What a Bubble media player (3.4.3, cards/media-player) adds to the parts every Bubble card has ([BubbleCardView]): the
 * title and its second line, the cover, the buttons at the end and the volume slider over it all. [BubbleMedia] says what
 * shows and what each control sends.
 */
internal class BubbleMediaPlayer(
    private val ctx: VitroCardContext, private val raw: JSONObject, private val entity: String, private val palette: BubbleColors,
    private val large: Boolean,
    /** Sub-buttons along the bottom: the buttons and the slider start 7 px down (`.fixed-top`). */
    private val pinned: Boolean,
    private val showIcon: Boolean, private val rowHeight: Float,
) {
    private val dp = ctx.dp
    private fun dpx(v: Float) = floor(v * dp + 0.5f).toInt()

    /** `.bubble-media-info-container`: two 14 px lines with 2 px over and under each, where the name otherwise is. */
    private val scrolls = raw.optBoolean("scrolling_effect", true)
    private val title = line(600)
    private val artist = line(400)
    private fun line(weight: Int) = BubbleTextLine(ctx, BubbleLook.TextLook(12f, weight, 1f, ctx.theme.primaryTextColor, 0f, null), scrolls, lineHeight = 14f, spills = false)
    val info = object : LinearLayout(ctx.context) {
        /** As tall as its lines, on a lower card too: it stands in the middle, and the card cuts it. */
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        for (l in listOf(title, artist)) addView(l, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dpx(2f); bottomMargin = dpx(2f) })
        visibility = View.GONE
    }

    /** What the icon's circle shows over the icon, and what is blurred behind the card (`cover_background`). */
    val iconCover: CoverFade? = if (showIcon) CoverFade(ctx.context, 1f) else null
    val background: CoverFade? = if (raw.optBoolean("cover_background", false)) CoverFade(ctx.context, 0.5f) else null

    private val buttonRadius = palette.mediaButtonRadius(rowHeight) * dp
    private var media = BubbleMedia(raw, null)

    private inner class Button(val size: Float, name: () -> CharSequence?, act: () -> Unit) : FrameLayout(ctx.context) {
        val icon = MdiIconView(ctx.context)

        init {
            addView(icon, LayoutParams(dpx(20f), dpx(20f), Gravity.CENTER))
            clipToOutline = true
            paint(palette.mediaButtonBackground())
            setGuardedClickListener { act() }
            applyHaRipple(this, buttonRadius, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, name = name)
        }

        fun paint(color: Int) { background = GradientDrawable().apply { cornerRadius = buttonRadius; setColor(color) } }
    }

    private fun send(service: String, more: JSONObject.() -> Unit = {}) =
        ctx.callService("media_player", service, JSONObject().put("entity_id", entity).apply(more), null)

    private val power = Button(36f, { mediaControlLabel(media.powerService) }) { send(media.powerService) }
    private val previous = Button(36f, { mediaControlLabel("media_previous_track") }) { send("media_previous_track") }
    private val next = Button(36f, { mediaControlLabel("media_next_track") }) { send("media_next_track") }
    private val volume = Button(36f, { HaText.ui("ui.card.media_player.volume") }) { openSlider() }
    private val play = Button(if (large) 42f else 36f, { mediaControlLabel(media.play.service.let { if (it != "media_play_pause") it else if (media.play.icon == "mdi:play") "media_play" else "media_pause" }) }) { send(media.play.service) }
        .apply { paint(palette.accentColor()) }

    /** In Bubble's order. */
    internal val buttons: Map<String, View> = linkedMapOf("power" to power, "previous" to previous, "next" to next, "volume" to volume, "play" to play)

    /** What an open slider hides beside the buttons: the icon and the name, and the sub-buttons at the end. */
    private var rest: () -> List<View> = { emptyList() }

    /** The volume slider, made when it's first opened: most never are. */
    internal var slider: VolumeSlider? = null
        private set
    private var row: Row? = null
    private var state: EntityState? = null

    private fun openSlider() {
        val s = slider ?: VolumeSlider().also { slider = it; row?.addView(it); it.render(state) }
        s.open()
    }

    /** The width the buttons take at the card's end, CSS px: 8 px between them and after them, 0 with none. */
    fun taken(): Float = shown().let { b -> if (b.isEmpty()) 0f else b.sumOf { it.size.toDouble() }.toFloat() + 8f * b.size }
    private fun shown() = buttons.values.filter { it.visibility != View.GONE }.map { it as Button }

    /**
     * Everything but the background: [inner] (the icon, the name and the sub-buttons, which leave [taken] free) with the
     * buttons over its end, after [before] CSS px of sub-buttons.
     */
    fun around(inner: View, before: () -> Float, rest: () -> List<View>): ViewGroup {
        this.rest = rest
        return Row(inner, before).also { row = it }
    }

    /** What the row keeps for the icon and the margins, CSS px; along with sub-buttons at the bottom nothing (`.fixed-top .bubble-content-container { overflow: hidden }`). */
    val least: Float = if (pinned) 0f else if (!showIcon) 32f else if (large) 76f else 70f

    private inner class Row(private val inner: View, private val before: () -> Float) : ViewGroup(ctx.context) {
        init {
            addView(inner)
            buttons.values.forEach(::addView)
        }

        /** The [taken] that [inner] was last measured with. */
        private var room = -1f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            // A button came or went: the name and the sub-buttons have another width to share, in boxes of the same size,
            // which Android wouldn't measure again.
            if (room != taken()) {
                room = taken()
                inner.forceLayout()
                (inner as? ViewGroup)?.let { for (i in 0 until it.childCount) it.getChildAt(i).forceLayout() }
            }
            inner.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            for (b in shown()) dpx(b.size).let { b.measure(MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY)) }
            slider?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            fun place(v: View, x: Int, y: Int) { val at = if (rtl) width - x - v.measuredWidth else x; v.layout(at, y, at + v.measuredWidth, y + v.measuredHeight) }
            place(inner, 0, 0)
            // The name gives way first; the rest stays, and the buttons run out of the card.
            var x = max(width / dp - taken(), least + before())
            // `.fixed-top .bubble-buttons-container { margin-top: 7px; height: 42px }`, else in the middle.
            val top = if (pinned) 7f else (height / dp - 42f) / 2
            for (button in shown()) {
                place(button, dpx(x), dpx(top + (42f - button.size) / 2))
                x += button.size + 8f
            }
            slider?.let { place(it, 0, 0) }
        }

        override fun shouldDelayChildPressedState(): Boolean = false
    }

    /**
     * `.bubble-volume-slider-wrapper`: the volume from edge to edge, with mute before it and a cross after it, while the
     * rest of the card is see-through. A touch anywhere else closes it.
     */
    @SuppressLint("ViewConstructor")
    internal inner class VolumeSlider : ViewGroup(ctx.context) {
        private val side = if (large) 42f else 38f
        private val end = if (large) 42f else 36f
        private val mute = Button(end, { HaText.ui(if (media.muted) "ui.card.media_player.media_volume_unmute" else "ui.card.media_player.media_volume_mute") }) {
            // On a tap: Bubble mutes as a finger comes down, a scroll's too.
            send("volume_mute") { put("is_volume_muted", media.muteTo) }
        }
        private val close = Button(end, { HaText.ui("ui.common.close") }) { this@VolumeSlider.close() }.apply { icon.setIcon("mdi:close", ctx.theme.primaryTextColor) }

        /** Bubble gives this slider its own ways: a press moves it at once, and it sends when the finger lifts, whatever the card says. */
        private val options = JSONObject(raw.toString()).apply { put("tap_to_slide", true); remove("slider_live_update") }
        private val giveUp: Runnable = guardedRunnable("volume") { track.giveUp() }
        internal val track: BubbleSliderFrame = BubbleSliderFrame(ctx, options, BubbleSlider(options, entity, celsius = true), palette, palette.mediaRadius(rowHeight) * dp, label = { HaText.ui("ui.card.media_player.volume") }, steady = true) { call ->
            // Refused, or not answered in a while: back to what Home Assistant has.
            removeCallbacks(giveUp)
            postDelayed(giveUp, ANSWER_MS)
            ctx.callServiceThen(call.domain, call.service, call.data.put("entity_id", entity), null) { accepted -> if (!accepted) ctx.main.post(giveUp) } // the answer comes on the socket's thread
        }.apply {
            background = GradientDrawable().apply { cornerRadius = palette.mediaRadius(rowHeight) * dp; setColor(palette.mediaSliderBackground()) }
            clipToOutline = true
        }
        init {
            addView(mute); addView(track); addView(close)
            visibility = GONE
        }

        val isOpen: Boolean get() = visibility == VISIBLE

        fun open() {
            if (isOpen) return close()
            visibility = VISIBLE
            hideRest()
            watchTouches()
        }

        fun close() {
            if (!isOpen) return
            visibility = GONE
            showRest()
            Attention.forget(this)
        }

        /** What it hides, and whether TalkBack read each. */
        private val hidden = LinkedHashMap<View, Int>()

        private fun hideRest() {
            for (v in rest() + buttons.values) {
                hidden[v] = v.importantForAccessibility
                v.alpha = 0f
                v.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }

        private fun showRest() {
            for ((v, read) in hidden) { v.alpha = 1f; v.importantForAccessibility = read }
            hidden.clear()
        }

        // ---- a touch outside it

        private var inside = false

        /** [Attention] tells of each finger that comes down on the dashboard, before the view under it gets it. */
        private fun watchTouches(): Unit = Attention.onTouch(this) {
            inside = false
            post { if (isOpen) if (inside) watchTouches() else close() }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            // The 8 px round it are the card's: outside.
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) inside = (0 until childCount).any { getChildAt(it).let { c -> ev.x.toInt() in c.left until c.right && ev.y.toInt() in c.top until c.bottom } } || between(ev)
            return false
        }

        private fun between(ev: MotionEvent) = ev.x.toInt() in minOf(mute.left, close.left) until maxOf(mute.right, close.right) && ev.y.toInt() in track.top until track.bottom

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = inside // the 8 px between its parts; past them it's the card's

        override fun onDetachedFromWindow() {
            removeCallbacks(giveUp)
            close()
            super.onDetachedFromWindow()
        }

        fun render(s: EntityState?) {
            mute.icon.setIcon(if (media.muted) "mdi:volume-off" else "mdi:volume-high", ctx.theme.primaryTextColor)
            track.render(s)
            if (!media.showsVolume) close()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec))
            for (b in listOf(mute, close)) dpx(end).let { b.measure(MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY)) }
            val room = (w - dpx(8f) * 2 - dpx(end) * 2 - dpx(8f) * 2).coerceAtLeast(0)
            track.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dpx(side), MeasureSpec.EXACTLY))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            val top = if (pinned) 7f else (height / dp - side) / 2
            fun place(v: View, x: Int, y: Float) { val at = if (rtl) width - x - v.measuredWidth else x; v.layout(at, dpx(y), at + v.measuredWidth, dpx(y) + v.measuredHeight) }
            place(mute, dpx(8f), top + (side - end) / 2)
            place(track, dpx(8f) + mute.measuredWidth + dpx(8f), top)
            place(close, width - dpx(8f) - close.measuredWidth, top + (side - end) / 2)
        }
    }

    // ---- the state

    /** Renders [s]. [name]: the column with the card's name and state, which makes way for the title. */
    fun render(s: EntityState?, name: View) {
        state = s
        media = BubbleMedia(raw, s)
        title.setLine(media.title)
        artist.setLine(media.description)
        // A title that says nothing keeps its margins (`.bubble-title` stays a flex item; the artist's line is taken out).
        info.setPadding(0, if (media.title.isEmpty()) dpx(4f) else 0, 0, 0)
        show(info, media.showsMedia)
        show(name, !media.showsMedia)
        // `@media (max-width: 250px)` and the like: the page's width, not the card's.
        val page = ctx.windowWidthDp()
        val visible = mapOf(
            "power" to media.showsPower, "previous" to (media.showsPrevious && page > 250), "next" to (media.showsNext && page > 206),
            "volume" to (media.showsVolume && page > 160), "play" to media.showsPlay,
        )
        for ((id, v) in buttons) show(v, media.showsButtons && visible[id] == true)
        // All in the text's color: Bubble gives power the accent color and play its own, but the row sets
        // `--icon-primary-color`, which Home Assistant's icons take first (ha-svg-icon: `fill: var(--icon-primary-color, currentcolor)`).
        val text = ctx.theme.primaryTextColor
        power.icon.setIcon("mdi:power", text)
        previous.icon.setIcon("mdi:skip-previous", text)
        next.icon.setIcon("mdi:skip-next", text)
        volume.icon.setIcon("mdi:volume-high", text)
        play.icon.setIcon(media.play.icon, text)
        slider?.render(s)
        cover?.render(s, media)
    }

    /** Set once the card is there to load for. */
    var cover: BubbleMediaCover? = null

    /** A layout only where something comes or goes. */
    private fun show(v: View, shown: Boolean) { (if (shown) View.VISIBLE else View.GONE).let { if (v.visibility != it) v.visibility = it } }

    companion object {
        /** How long the slider stays where the finger left it without a word from Home Assistant. */
        const val ANSWER_MS = 5_000L
    }
}
