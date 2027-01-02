/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.MediaClock
import dev.glassworks.engine.vitro.cards.MediaControlCardView as Player
import dev.glassworks.engine.vitro.cards.MediaSlider
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.mediaControlLabel
import dev.glassworks.engine.vitro.cards.mediaVolumeLabel
import dev.glassworks.engine.vitro.cards.mediaNumber
import dev.glassworks.engine.vitro.cards.mediaTime
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.cards.pickerNames
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PictureSlot
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * ha-bar-media-player for the player the page was opened for: what it plays, its controls and where it is, its volume, and
 * its name, which opens Home Assistant's page to pick another. [narrow] is the page's own narrow layout, 870 px or less.
 */
@SuppressLint("ViewConstructor")
internal class MediaPlayerBar(
    ctx: VitroCardContext, private val player: String, private val modern: Boolean, private val pick: () -> Unit,
) : PlacedGroup(ctx, mirrors = true) {
    private val theme = ctx.theme
    private val surface = Paint().apply { color = theme.cardBackgroundColor }
    private val line = Paint().apply { color = theme.dividerColor }
    private var state: EntityState? = null
    private var narrow = false
    private var art: Bitmap? = null
    private var artUrl: String? = null

    /** The address [art] came from: a request that was given up isn't one. */
    private var artOf: String? = null
    private val artSlot = PictureSlot()
    private val popup = HaDropdownPopup()

    /** The volume slider while it's open. */
    private var level: MediaSlider? = null

    /** Something was sent to play. The bar is empty until the player's state changes, then until [EXPECTED_MS] at most. */
    var expects = false
        private set
    private var spins = false
    private val spin = Runnable { spins = true; state?.let(::bind) }
    private val arrive = Runnable(::arrived)

    private val info = put(FrameLayout(context).apply {
        applyHaRipple(this, 0f, theme.dark)
        setOnClickListener { ctx.openMoreInfo(player) }
    })
    private val picture = put(ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    })
    private val title = put(words(theme.primaryTextColor))
    private val secondary = put(words(theme.secondaryTextColor))
    private val buttons = List(MOST) { put(iconButton()) }
    private var shown = 0
    private val spinner = put(HaSpinner(ctx, SPINNER))
    private val now = put(mediaText(ctx, PageSize.M, theme.secondaryTextColor))
    private val total = put(mediaText(ctx, PageSize.M, theme.secondaryTextColor))
    private val clock: MediaClock = MediaClock(ctx) { value ->
        val place = if (state?.mediaNumber("media_position") == null) "" else mediaTime(value.toInt().coerceAtLeast(0))
        if (now.text.toString() != place) {
            val width = now.text.length
            now.setLine(ctx, place, ctx.pageSize(PageSize.M), LINE)
            if (width != place.length) requestLayout()
        }
        slider.bind(duration().toInt(), value.roundToInt())
    }
    private val slider: MediaSlider = put(MediaSlider(ctx, volume = false) {
        clock.seek(it)
        call("media_seek", "seek_position", it)
    })
    private val volume = put(iconButton().apply {
        face("mdi:volume-high", mediaVolumeLabel(), 24f)
        setOnClickListener { showVolume() }
    })
    private val chosen = put(PickedPlayer(ctx).apply { setOnClickListener { pick() } })

    init {
        setWillNotDraw(false)
        VitroAccess.notAControl(this)
        VitroAccess.role(info, A11yRole.BUTTON, name = {
            listOf(chosen.contentDescription, title.text, secondary.text).filterNot { it.isNullOrEmpty() }.joinToString(", ")
        })
    }

    private fun words(ink: Int): TextView = cssText(ctx, ctx.pageSize(PageSize.M), ink, ctx.pageWeight(PageWeight.NORMAL)).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        (this as? GeckoCutText)?.pageParagraph = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun iconButton() = FrameLayout(context).apply {
        addView(MdiIconView(context), FrameLayout.LayoutParams(0, 0, Gravity.CENTER))
        applyHaRipple(this, 999f, theme.dark)
        visibility = GONE
    }

    private fun FrameLayout.face(icon: String, name: String, size: Float) {
        val glyph = getChildAt(0) as MdiIconView
        glyph.setIcon(icon, theme.primaryTextColor)
        glyph.layoutParams = FrameLayout.LayoutParams(ctx.px(size), ctx.px(size), Gravity.CENTER)
        VitroAccess.role(this, A11yRole.BUTTON, name)
    }

    private fun duration() = state?.mediaNumber("media_duration") ?: 0.0

    /** The page's width decides, sidebar included. */
    fun fit(narrow: Boolean) {
        if (this.narrow == narrow) return
        this.narrow = narrow
        popup.dismiss()
        state?.let(::bind)
    }

    /** 57 px and, over them, the 11 the page keeps clear for the slider on a phone. */
    fun high() = if (narrow) NARROW + CLEAR else WIDE

    /** `showResolvingNewMediaPicked`: empty at once, and a spinner when it takes a while. */
    fun expect(spinDelay: Long = SPIN_MS, arriveDelay: Long = EXPECTED_MS) {
        arrived()
        expects = true
        if (spinDelay <= 0L) spins = true else ctx.main.postDelayed(spin, spinDelay)
        ctx.main.postDelayed(arrive, arriveDelay)
        state?.let(::bind)
    }

    /** The player is back in its bar: it changed, Home Assistant refused, or nothing was heard for too long. */
    fun arrived() {
        ctx.main.removeCallbacks(spin)
        ctx.main.removeCallbacks(arrive)
        spins = false
        if (!expects) return
        expects = false
        for (part in listOf(info, title, secondary, chosen)) part.visibility = VISIBLE
        picture.visibility = if (art == null) GONE else VISIBLE
        state?.let(::bind)
    }

    private fun empty() {
        clock.stop()
        slider.cancelEdit()
        popup.dismiss()
        for (i in 0 until childCount) getChildAt(i).visibility = GONE
        spinner.visibility = if (spins) VISIBLE else GONE
        requestLayout()
    }

    fun bind(s: EntityState) {
        val changed = s !== state
        state = s
        if (expects) return if (changed) arrived() else empty()
        val media = Player.cleanupMediaTitle(listOf("media_title", "media_content_id").firstNotNullOfOrNull { (s.attributes[it] as? String)?.ifEmpty { null } })
        val about = Player.mediaDescription(s)
        val nothing = if (s.state != "playing" && s.state != "on") HaText.ui("ui.card.media_player.nothing_playing") else ""
        val right = pageRtl(this)
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M) * MARQUEE)
        title.setLine(ctx, media ?: about.ifEmpty { nothing }, ctx.pageSize(PageSize.M) * MARQUEE, MARQUEE, right)
        secondary.setLine(ctx, if (media != null) about else "", ctx.pageSize(PageSize.M), LINE, right)
        loadArt(Player.imageOf(s))
        val waits = s.state == "buffering"
        spinner.visibility = if (waits) VISIBLE else GONE
        val controls = if (waits) emptyList() else if (narrow) single(s) else
            Player.removeSecondaryStop(s, Player.mediaControls(s, extended = true, since202612 = modern)).orEmpty()
        shown = controls.size
        buttons.forEachIndexed { i, view ->
            val control = controls.getOrNull(i)
            view.visibility = if (control == null) GONE else VISIBLE
            if (control == null) return@forEachIndexed
            view.face(control.icon, mediaControlLabel(control.action).ifEmpty { HaText.ui("ui.card.media_player.${control.action}") }, if (narrow) 30f else 24f)
            view.setOnClickListener { act(control.action) }
        }
        for (part in listOf(now, total)) part.visibility = if (narrow || waits) GONE else VISIBLE
        slider.visibility = if (waits) GONE else VISIBLE
        slider.isEnabled = Player.featuresOf(s) and Player.SEEK != 0
        slider.alpha = if (slider.isEnabled) 1f else .5f
        // Its track runs in the page's direction. The slider's own is left to right.
        slider.scaleX = if (right) -1f else 1f
        if (!slider.isEnabled) slider.cancelEdit()
        total.setLine(ctx, s.mediaNumber("media_duration")?.let { mediaTime(it.toInt()) }.orEmpty(), ctx.pageSize(PageSize.M), LINE)
        if (waits) clock.stop() else clock.bind(s, duration())
        volume.visibility = if (!narrow && Player.featuresOf(s) and VOLUME_SET != 0) VISIBLE else GONE
        if (volume.visibility == GONE) popup.dismiss()
        bindLevel()
        chosen.bind(player, s)
        requestLayout()
    }

    /** A narrow bar has one button. */
    private fun single(s: EntityState): List<Player.Control> {
        val f = Player.featuresOf(s)
        fun has(bit: Int) = f and bit != 0
        val control = when (s.state) {
            "playing" -> if (has(Player.PAUSE)) Player.Control("mdi:pause", "media_pause") else if (has(Player.STOP)) Player.Control("mdi:stop", "media_stop") else null
            "paused", "idle" -> if (has(Player.PLAY)) Player.Control("mdi:play", "media_play") else null
            "on" -> if (has(Player.PLAY) || has(Player.PAUSE)) Player.Control("mdi:play-pause", "media_play") else null
            else -> null
        }
        return listOfNotNull(control)
    }

    private fun loadArt(url: String?) {
        if (url == artUrl) return
        artUrl = url
        if (url == null) {
            artSlot.clear()
            artOf = null
            return showArt(null)
        }
        ctx.loadImage(url, this, fullColor = true, slot = artSlot) { got ->
            if (artUrl != url) return@loadImage
            artOf = if (got == null) null else url
            showArt(got)
        }
    }

    private fun showArt(got: Bitmap?) {
        art = got
        picture.setImageBitmap(got)
        picture.visibility = if (got == null || expects) GONE else VISIBLE
        requestLayout()
    }

    private fun act(action: String) {
        val attrs = ctx.store[player]?.attributes ?: return
        when (action) {
            "shuffle_set" -> call(action, "shuffle", attrs["shuffle"] != true)
            "repeat_set" -> call(action, "repeat", when (attrs["repeat"]) {
                "all" -> "one"
                "off" -> "all"
                else -> "off"
            })
            else -> call(action)
        }
    }

    private fun call(action: String, key: String? = null, value: Any? = null) {
        val data = JSONObject().put("entity_id", player)
        if (key != null) data.put(key, value)
        ctx.callService("media_player", action, data, null)
    }

    private fun showVolume() {
        if (popup.isOpen) return
        popup.options(volume, theme, emptyList<Pair<Int, String>>(), null, HaDropdown.Placement.Above, closed = { level = null }) {}
        if (!popup.isOpen) return
        val slider = MediaSlider(ctx, volume = true) { call("volume_set", "volume_level", it / 100.0) }
        level = slider
        bindLevel()
        // 220 px wide, its border and 15 px of padding round a track whose ends the thumb reaches past.
        popup.replaceOptions(LinearLayout(context).apply {
            setPadding(ctx.px(16f - THUMB), 0, ctx.px(16f - THUMB), 0)
            addView(slider, LinearLayout.LayoutParams(ctx.px(VOLUME + 2 * THUMB), ctx.px(36f)))
        })
    }

    private fun bindLevel() {
        level?.bind(100, ((state?.mediaNumber("volume_level") ?: 0.0).coerceIn(0.0, 1.0) * 100).roundToInt())
    }

    fun stop() {
        arrived()
        clock.stop()
        slider.cancelEdit()
        popup.dismiss()
        artSlot.clear()
        artUrl = artOf
    }

    override fun arrange(width: Float): Float {
        val top = (if (narrow) CLEAR else 0f) + 1
        val high = high() - top
        if (expects) {
            if (spinner.visibility == VISIBLE) place(spinner, (width - SPINNER) / 2, top + (high - SPINNER) / 2, SPINNER, SPINNER)
            return high()
        }
        val pickWide = wide(chosen)
        val controlsLeft: Float
        val controlsWide: Float
        val infoWide: Float
        if (narrow) {
            controlsWide = if (spinner.visibility == VISIBLE) (width - 16 - pickWide - 8) / 2 else 48f
            infoWide = width - 16 - controlsWide - pickWide - 8
            controlsLeft = infoWide + 16
            place(chosen, controlsLeft + controlsWide, top + (high - 40) / 2, pickWide, 40f)
        } else {
            // Three flex items share what's left of the gap and of the last one's 16 px sides, 1 to 2 to 1.
            val part = (width - 16 - 32) / 4
            val volumeWide = if (volume.visibility == VISIBLE) 56f else 0f
            // From 2026.12 the name may be narrower than its button, which then runs past its place.
            val last = if (modern) part else maxOf(part, volumeWide + pickWide)
            infoWide = (width - 48 - last) / 3
            controlsWide = infoWide * 2
            controlsLeft = infoWide + 16
            val left = maxOf(width - 16 - last + volumeWide, width - 16 - pickWide)
            place(chosen, left, top + (high - 40) / 2, pickWide, 40f)
            place(volume, left - 56, top + (high - 48) / 2, 48f, 48f)
        }
        placeInfo(infoWide, top, high)
        if (spinner.visibility == VISIBLE) place(spinner, controlsLeft + (controlsWide - SPINNER) / 2, top + (high - SPINNER) / 2, SPINNER, SPINNER)
        else placeControls(width, controlsLeft, controlsWide, top, high)
        return high()
    }

    private fun placeInfo(width: Float, top: Float, high: Float) {
        place(info, 0f, top, width, high)
        val drawn = art?.let { minOf(high * it.width / it.height, width) } ?: 0f
        place(picture, 0f, top, drawn, high)
        val start = drawn + if (narrow) 8 else 16
        val first = ctx.pageCssPx(PageSize.M) * MARQUEE * MARQUEE
        val second = ctx.pageCssPx(PageSize.M) * LINE
        val y = top + (high - first - 4 - second) / 2
        place(title, start, y, width - start, first)
        place(secondary, start, y + first + 4, width - start, second)
    }

    /** `direction: ltr` in any language, so what the mirror turns is turned back here. */
    private fun placeControls(width: Float, left: Float, room: Float, top: Float, high: Float) {
        val turned = pageRtl(this) && layoutDirection != LAYOUT_DIRECTION_RTL
        fun put(view: View, x: Float, y: Float, w: Float, h: Float) = place(view, if (turned) 2 * left + room - x - w else x, y, w, h)
        if (narrow) {
            buttons[0].let { put(it, left, top + (high - 48) / 2, 48f, 48f) }
            // `top: -6px` from inside the border, over the page.
            return place(slider, -THUMB, top - 6 + 2 - TOUCH / 2, width + 2 * THUMB, TOUCH)
        }
        val time = ctx.pageCssPx(PageSize.M) * LINE
        val y = top + (high - 52 - time) / 2
        // The buttons are words on a line, a space apart.
        val row = shown * 48 + (shown - 1).coerceAtLeast(0) * SPACE
        for (i in 0 until shown) put(buttons[i], left + (room - row) / 2 + i * (48 + SPACE), y, 48f, 48f)
        val nowWide = wide(now)
        put(now, left, y + 52, nowWide, time)
        // The track is as wide as the whole row by itself, and pushes the length past it.
        val track = left + nowWide + 12
        put(slider, track - THUMB, y + 52 + (time - TOUCH) / 2, room + 2 * THUMB, TOUCH)
        put(total, track + room + 12, y + 52, wide(total), time)
    }

    override fun onDraw(canvas: Canvas) {
        val top = if (narrow) at(CLEAR).toFloat() else 0f
        canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), surface)
        canvas.drawRect(0f, top, width.toFloat(), top + ctx.dp.toInt().coerceAtLeast(1), line)
    }

    companion object {
        const val WIDE = 100f
        const val NARROW = 57f
        const val CLEAR = 11f
        private const val MOST = 10
        const val SPIN_MS = 500L
        const val EXPECTED_MS = 2000L
        private const val SPINNER = 48f
        private const val VOLUME = 188f
        private const val VOLUME_SET = 4
        private const val LINE = 1.6f
        private const val MARQUEE = 1.2f
        private const val THUMB = 8f
        private const val TOUCH = 32f
        /** A 14 px space in Home Assistant's font. */
        private const val SPACE = 3.47f
    }
}

/** The bar's picker button: the player's icon, its name over where it is, and a chevron. */
internal class PickedPlayer(ctx: VitroCardContext) : PlacedGroup(ctx, mirrors = true) {
    private val ink = ctx.theme.color("ha-color-on-primary-loud")
    private val icon = put(MdiIconView(context))
    private val name = put(line(PageSize.M, ink))
    private val where = put(line(PageSize.S, CardSurface.withAlpha(ink, .7f)))
    private val arrow = put(MdiIconView(context).apply { setIcon("mdi:chevron-down", ink) })

    init {
        background = GradientDrawable().apply {
            cornerRadius = 999f * ctx.dp
            setColor(ctx.theme.color("ha-color-fill-primary-loud-resting"))
        }
        applyHaRipple(this, 999f, ctx.theme.dark)
    }

    private fun line(size: PageSize, color: Int) = mediaText(ctx, size, color, PageWeight.MEDIUM).apply { (this as? GeckoCutText)?.pageParagraph = true }

    fun bind(player: String, s: EntityState) {
        val (primary, secondary) = pickerNames(player, s)
        icon.setIcon(MdiIcons.resolveIconName(null, s), ink)
        name.setLine(ctx, primary, ctx.pageSize(PageSize.M), 1f, pageRtl(this))
        where.setLine(ctx, secondary, ctx.pageSize(PageSize.S), 1f, pageRtl(this))
        where.visibility = if (secondary.isEmpty()) GONE else VISIBLE
        VitroAccess.role(this, A11yRole.BUTTON, listOf(primary, secondary).filter { it.isNotEmpty() }.joinToString(", "))
    }

    private fun label() = maxOf(wide(name), if (where.visibility == VISIBLE) wide(where) else 0f).coerceAtMost(120f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        else super.onMeasure(MeasureSpec.makeMeasureSpec(at(label() + 74), MeasureSpec.EXACTLY), heightMeasureSpec)

    override fun arrange(width: Float): Float {
        val label = label()
        val first = ctx.pageCssPx(PageSize.M)
        val second = if (where.visibility == VISIBLE) ctx.pageCssPx(PageSize.S) + 4 else 0f
        val top = (40 - first - second) / 2
        place(icon, 9f, 8f, 24f, 24f)
        place(name, 37f, top, label, first)
        place(where, 37f, top + first + 4, label, (second - 4).coerceAtLeast(0f))
        place(arrow, 37 + label + 4, 8f, 24f, 24f)
        return 40f
    }
}
