/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.guardedRunnable

/**
 * HA's `clock` card (digital style), built from the same DOM and styles as `hui-clock-card` and
 * `hui-clock-card-digital`: `clock_size`, `time_format`, `time_zone`, `show_seconds`, `no_background` and `title`,
 * the `--ha-clock-card-digital-font-size-*` variables, and card-mod's `"."` sheet (the card, `.time-wrapper`) and
 * `"hui-clock-card-digital$"` sheet (`.clock-container`, `.time-parts`, `.time-part`). The styles go through the
 * Markdown engine's cascade, so card-mod rules apply the way they do in the browser.
 */
class ClockCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val raw = config.raw
    private val size = raw.optString("clock_size", "").takeIf { it == "medium" || it == "large" }
    private val noBackground = raw.optBoolean("no_background", false)
    private val showSeconds = raw.optBoolean("show_seconds", false)
    /** The user's locale with the card's `time_format` over it (`clock-date-format.ts`'s first step). */
    private val locale: FrontendLocale = HaLocale.current.let { l ->
        raw.truthyText("time_format")?.let { l.copy(timeFormat = it) } ?: l
    }
    private val use12h = HaFormat.useAmPm(locale)
    /** HA's digits: `Intl.DateTimeFormat(language, {hour, minute, second, hourCycle})`'s parts. */
    private val timeParts = HaIntl.of(locale.language).dateFormat(if (use12h) "timeSeconds.h12" else "timeSeconds.h23")
        ?: HaIntl.of("en").dateFormat(if (use12h) "timeSeconds.h12" else "timeSeconds.h23")!!
    private val hourField = timeParts.tokens.filterIsInstance<HaIntl.DateTemplate.Token.Field>().firstOrNull { it.name.lowercase() in setOf("h", "hh") }?.name ?: "H"
    private val wrapper = FlexColumn(ctx.context)
    private lateinit var hourView: TextView
    private lateinit var minuteView: TextView
    private var secondView: TextView? = null
    private var ampmView: TextView? = null

    /** HA's `date_format`: a preset, or the parts of the date line ([ClockDate]); null when the card shows no date. */
    private val dateFormat: ClockDate? = ClockDate.of(raw.opt("date_format"))
    private val dateLines = ArrayList<DateLine>()
    private var appliedZone: String? = null
    /**
     * The zone the date line is written in. Declared before `init`, which renders and sets it: a property initialized
     * after `init` would overwrite it with the device's zone, and later ticks (same [appliedZone]) never fix it.
     */
    private var dateZone: TimeZone = HaLocale.timeZone(locale)
    private var running = false
    private var cardCss: String? = null

    /** The resolved horizontal placement of the digits, for tests: [Gravity.START], center or [Gravity.END]. */
    internal var horizontalGravity: Int = Gravity.CENTER_HORIZONTAL
        private set

    /** The digits' font size in CSS px and weight, for tests. */
    internal var digitsPx: Float = 0f
        private set
    internal var digitsWeight: Int = 0
        private set

    /**
     * The tick's new digits lay out this card again, not the dashboard: the card keeps its size as the time changes
     * ([LocalRelayout]). Null while CardSurface's constructor runs.
     */
    private var local: LocalRelayout? = LocalRelayout(this)

    override fun requestLayout() {
        if (local?.take() != true) super.requestLayout()
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        local?.onMeasure(widthMeasureSpec, heightMeasureSpec)
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    private val tick = object : Runnable {
        override fun run() {
            // Attached but hidden (a cached tab behind another, the screen off) or culled: no ticking; resuming catches up.
            if (!running || !isShown || paused) return
            renderNow()
            ctx.main.postDelayed(this, if (showSeconds) 1_000L else 5_000L)
        }
    }

    /** Only the digits and the date change here. */
    private fun renderNow() {
        val l = local
        if (l != null) l.run { render(Date(VitroClock.now())) } else render(Date(VitroClock.now()))
    }

    init {
        // hui-clock-card's ha-card has no `overflow: hidden`, and `.clock-container` centers the digits with
        // `justify-content: center`: a large clock in a narrow column spills past both edges of the card and shows there
        // (hui-clock-card.ts's styles, hui-clock-card-digital.ts's `.clock-container`).
        contentSpills = true
        addView(wrapper, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        cardCss = ThemeResolver.cardModStyleString(raw.optJSONObject("card_mod"))?.takeIf { "{{" !in it && "{%" !in it }
        build()
    }

    // card-mod padding on ha-card adds to the wrapper's padding, as in the browser.
    override fun clearDefaultInnerPadding() = Unit

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        dropBackground()
        if (activeCardCss != cardCss) {
            cardCss = activeCardCss
            build()
        }
    }

    // HA's `.no-background` (a class) outranks card-mod's `ha-card { background: … }`.
    private fun dropBackground() {
        if (noBackground) {
            dropSurface()
            elevation = 0f
        }
    }

    private fun build() {
        dropBackground()
        wrapper.removeAllViews()
        val vars = ctx.theme.vars
        val sizeClass = size?.let { " size-$it" } ?: ""
        // The card's shadow root: ha-card > .time-wrapper > hui-clock-card-digital.
        val card = MdNode("ha-card", if (noBackground) mapOf("class" to "no-background") else emptyMap())
        val timeWrapper = card.add(MdNode("div", mapOf("class" to "time-wrapper$sizeClass")))
        val title = raw.optString("title", "").takeIf { raw.has("title") }?.let { timeWrapper.add(MdNode("div", mapOf("class" to "time-title"))) }
        val digital = timeWrapper.add(MdNode("hui-clock-card-digital"))
        val cardSheet = MdSheet.parse(cardCss)
        MdCascade.apply(card, MarkdownRenderer(ctx).defaultRootStyle(), listOf(HOST to 1, cardSheet to 2, CARD_STYLES to 3), vars)
        // The digital clock's own shadow root.
        val shadow = MdNode("shadow-root")
        val container = shadow.add(MdNode("div", mapOf("class" to "clock-container")))
        val parts = container.add(MdNode("div", mapOf("class" to "time-parts$sizeClass")))
        val hour = parts.add(MdNode("div", mapOf("class" to "time-part hour")))
        val minute = parts.add(MdNode("div", mapOf("class" to "time-part minute")))
        val second = if (showSeconds) parts.add(MdNode("div", mapOf("class" to "time-part second"))) else null
        val ampm = if (use12h) parts.add(MdNode("div", mapOf("class" to "time-part am-pm"))) else null
        // `.date-container > .date > .date-line` per line, when the card shows a date.
        val date = dateFormat?.let {
            shadow.add(MdNode("div", mapOf("class" to "date-container"))).add(MdNode("div", mapOf("class" to "date$sizeClass")))
        }
        val digitalSheet = MdSheet.parse(ThemeResolver.cardModSheet(raw.optJSONObject("card_mod"), "hui-clock-card-digital$"))
        MdCascade.apply(shadow, digital.style!!, listOf(digitalSheet to 2, DIGITAL_STYLES to 3), vars)

        val dp = ctx.dp
        val ws = timeWrapper.style!!
        wrapper.setPadding((ws.padding[3] * dp).roundToInt(), (ws.padding[0] * dp).roundToInt(), (ws.padding[1] * dp).roundToInt(), (ws.padding[2] * dp).roundToInt())
        val cross = flexGravity(ws.alignItems ?: "center", horizontal = true)
        // `.time-wrapper { height: calc(100% - 12px) }`, `- 32px` for medium and large: HA keeps it even when
        // card-mod changes the padding, so the digits center in that box.
        wrapper.heightInset = ((if (size != null) 32f else 12f) * dp).roundToInt()
        wrapper.justify = flexGravity(ws.justifyContent ?: "center", horizontal = false)
        wrapper.align = cross
        clipChildren = false
        val rowGap = ((if (size != null) 12f else 6f) * dp).roundToInt()

        title?.let { t ->
            // A title left empty in YAML (JSON null) is an empty `.time-title`, as Lit draws a null (#1659).
            val text = if (raw.isNull("title")) "" else raw.optString("title")
            wrapper.gap = rowGap
            if (text.isEmpty()) {
                // An empty `.time-title` is an empty div: no line box, so no height, but still a flex item that takes
                // the row gap (parity case s-clock-title-empty, #1044).
                wrapper.addView(View(ctx.context))
            } else {
                val tv = MarkdownRenderer.cssLine(ctx.context, dp, text, t.style!!)
                tv.gravity = Gravity.CENTER_HORIZONTAL
                wrapper.addView(tv)
            }
        }

        // .clock-container is a full-width flex row; its justify-content places the digits.
        val cs = container.style!!
        // Kept here: LinearLayout.getGravity is API 24, and the legacy build runs on Android 6 (api23 check).
        val justify = flexGravity(cs.justifyContent ?: "normal", horizontal = true)
        val row = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            gravity = justify
        }
        horizontalGravity = when {
            cross == Gravity.START && (cs.justifyContent == null || cs.justifyContent in START_KEYWORDS) -> Gravity.START
            cs.justifyContent in END_KEYWORDS -> Gravity.END
            cs.justifyContent in START_KEYWORDS -> Gravity.START
            else -> Gravity.CENTER_HORIZONTAL
        }
        val ps = parts.style!!
        digitsPx = ps.fontSize
        digitsWeight = ps.fontWeight
        // The relative mask keeps START and END as they are: the plain one made them LEFT and RIGHT.
        val partsView = ClockParts(ctx.context, ps.alignItems ?: "center", justify and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        hourView = MarkdownRenderer.cssLine(ctx.context, dp, "", hour.style!!)
        val colon = MarkdownRenderer.cssLine(ctx.context, dp, ":", hour.style!!)
        // The digits' line box as GeckoView lays it out: with a numeric `line-height` the column is laid out in fractions
        // of a px, and each part's baseline drawn on the px GeckoView draws it on ([FlexColumn.layoutInFractions]).
        val digitsStyle = hour.style!!
        partsView.digitsLine = GeckoLine.of(hourView, digitsStyle, dp)
        minuteView = MarkdownRenderer.cssLine(ctx.context, dp, "", minute.style!!)
        // `.hour:after { content: ":"; margin: 0 2px }`, between the hour and the minute.
        val digits = DigitsRow(ctx.context, 2f * dp).apply {
            addView(hourView)
            addView(colon)
            addView(minuteView)
        }
        partsView.addView(digits)
        secondView = second?.let { n -> MarkdownRenderer.cssLine(ctx.context, dp, "", n.style!!).also { partsView.addSide(it, n.style!!, top = true) } }
        ampmView = ampm?.let { n -> MarkdownRenderer.cssLine(ctx.context, dp, "", n.style!!).also { partsView.addSide(it, n.style!!, top = false) } }
        row.addView(partsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        dateLines.clear()
        // hui-clock-card-digital: the clock container, then the date container under it.
        val block = DigitalBlock(ctx.context, row, partsView)
        if (date != null) {
            val ds = date.style!!
            val top = (date.parent!!.style!!.margin[0].takeIf { !it.isNaN() } ?: 0f) * dp
            repeat(dateFormat!!.lineCount) {
                val text = MarkdownRenderer.cssLine(ctx.context, dp, "", ds)
                val line = DateLine(ctx.context, text, GeckoLine.of(text, ds, dp))
                line.setWaiting(paused)
                dateLines += line
                block.addDate(line, top)
            }
        }
        wrapper.block = if (digitsStyle.lineHeight < 0f) null else block
        wrapper.addView(block)
        appliedZone = null
        render(Date(VitroClock.now()))
    }

    /** A flex `justify-content` / `align-items` keyword as gravity on one axis. */
    private fun flexGravity(v: String, horizontal: Boolean): Int = when (v) {
        in START_KEYWORDS -> if (horizontal) Gravity.START else Gravity.TOP
        in END_KEYWORDS -> if (horizontal) Gravity.END else Gravity.BOTTOM
        "center" -> if (horizontal) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        else -> if (horizontal) Gravity.START else Gravity.TOP
    }

    /**
     * HA's clock `time_zone`: a zone name, `local` (the panel's), `server` (HA's); with none, the user's own choice of
     * the panel's or HA's zone (`resolveTimeZone`).
     */
    private fun applyZone() {
        val configured = raw.truthyText("time_zone")?.trim().orEmpty()
        val server = runCatching { ctx.haConfig().optString("time_zone", "") }.getOrDefault("").trim()
        val tzId = when (configured) {
            "" -> if (locale.timeZone == "server") server else ""
            "server" -> server
            "local" -> ""
            else -> configured
        }
        // `local` follows the panel's zone, which may change while the card stays up: key it by that zone's id.
        val local = if (tzId.isEmpty()) HaLocale.deviceTimeZone() else null
        val key = local?.let { "local:" + it.id } ?: tzId
        if (key == appliedZone) return
        appliedZone = key
        val zone = local ?: TimeZone.getTimeZone(tzId)
        dateZone = zone
    }

    private fun TextView.setLine(t: String) {
        // Most ticks change only the seconds: the other lines keep their text and spans, with nothing allocated.
        if (TextUtils.equals(text, t)) return
        val old = text as? Spanned
        val span = old?.getSpans(0, old.length, CssLineBoxSpan::class.java)?.firstOrNull()
        val sb = SpannableStringBuilder(t)
        if (span != null) sb.setSpan(span, 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        if (sb.toString() != text?.toString()) text = sb
    }

    private fun render(now: Date) {
        applyZone()
        hourView.setLine(timeParts.field(hourField, now.time, dateZone))
        minuteView.setLine(timeParts.field("mm", now.time, dateZone))
        secondView?.setLine(timeParts.field("ss", now.time, dateZone))
        ampmView?.setLine(timeParts.field("a", now.time, dateZone))
        dateFormat?.let { f ->
            val lines = f.format(now, locale.language, dateZone).split('\n')
            dateLines.forEachIndexed { i, line -> line.text.setLine(lines.getOrElse(i) { "" }) }
        }
    }

    /** The date text after the clock's last render (tests). */
    internal val renderedDate: String get() = dateLines.joinToString("\n") { it.text.text.toString() }

    /**
     * One line of the date: `.date { overflow: hidden; white-space: nowrap; text-align: center }` around HA's
     * `ha-marquee-text` (`speed="10" pause-duration="1500"`). A line that fits is centered. A longer one starts at the
     * box's start (an inline box too long for its line is start-aligned) and scrolls as the marquee does: left at
     * 10 CSS px a second until its end meets the box's end, a 1.5 s pause, back to the start, a pause, and again.
     * In whole px (a `normal` digits line) the box is the font's normal line height, the line box at its bottom.
     *
     * Laid out in fractions ([fraction]), the line is GeckoView's. `.marquee-text` is an inline-block with
     * `vertical-align: middle` (frontend 20261125.1, `ha-marquee-text`'s styles) in a `line-height: 1.1` line: the block is
     * one [line] tall, its middle half the rounded x-height over the line's baseline, and the line box spans it and the
     * line's strut. For 24 px Roboto at 1.5x that is max(32.3, 9.5 + 19.8) over the baseline and max(7.3, 19.8 - 9.5)
     * under it: 42.6 px, with the text's baseline 35.3 px under its top. HA's dump says the same (clock-date: the column
     * centered at 27.30, the date's text box at 111.40, #1347).
     */
    private class DateLine(context: Context, val text: TextView, line: GeckoLine) : ViewGroup(context), HoldsStill {
        private val dp = context.resources.displayMetrics.density

        /** The line box's height as GeckoView lays it out, device px, unrounded. */
        val geckoHeight: Float

        /** How far under the line box's top GeckoView puts the text's baseline, device px, unrounded. */
        private val geckoBaseline: Float

        /**
         * Where GeckoView's line box starts under this view's top (0 to 1 px), set by [DigitalBlock] before it lays this
         * out; null lays the line out in whole px.
         */
        var fraction: Float? = null

        /** What the text's whole-px x leaves of where GeckoView centers it: a translation the marquee's scroll adds to. */
        private var baseX = 0f

        /** How far the text has moved left, in device px (the marquee's `-_position`), and where it's heading. */
        private var offset = 0f
        private var maxOffset = 0
        private var leftward = true
        private var lastFrame = 0L
        private var pausedUntil = 0L

        /** The marquee held at its start ([holdStill]): no frame moves it, and none is asked for. */
        private var held = false

        private val frame = guardedRunnable("frame") { step() }

        init {
            addView(text)
            // The text isn't cut at its own view: a glyph that reaches past its advance (the hook of French "jeudi"'s "j",
            // 2 px left of the text's start at 1.5x) draws as GeckoView draws it, and only the line's `overflow: hidden`
            // cuts ([syncClip]). Three things cut it at the text's own box, and the hook was missing at w324 and w672
            // (`locale-fr-clock`, #1347): this view's clipChildren, the text's own clip across (CssLineText.clipsInline),
            // and `.date { opacity: 0.8 }` on the text: Android draws a view with alpha through a layer of its own bounds
            // (HWUI's, or saveLayerAlpha in software), which drops whatever a glyph draws past them. The opacity is the
            // `.date` box's in HA, this view, whose bounds are the line's cut anyway.
            clipChildren = false
            (text as? CssLineText)?.clipsInline = false
            alpha = text.alpha
            text.alpha = 1f
            // The date's own font's x-height (Inter's in the glass theme, not Roboto's), rounded as GeckoView rounds it.
            val xHeight = Math.round(GeckoMiddleIcon.xHeight(text.paint)).toFloat()
            val blockAbove = xHeight / 2f + line.height / 2f
            val above = max(line.above, blockAbove)
            val below = max(line.height - line.above, line.height / 2f - xHeight / 2f)
            geckoHeight = above + below
            geckoBaseline = above - blockAbove + line.above
        }

        /**
         * True while its card waits ([CardSurface.paused]: culled, its view hidden, the screen off): no frames, as a
         * hidden page's `requestAnimationFrame` runs none; resumed, it carries on from where it was.
         */
        private var waiting = false

        fun setWaiting(waiting: Boolean) {
            if (this.waiting == waiting) return
            this.waiting = waiting
            followShown()
        }

        /** Whether the scroll's next frame is asked for (tests). */
        internal var framePosted = false
            private set

        private fun postFrame() {
            framePosted = true
            postOnAnimationDelayed(frame, FRAME_DELAY_MS)
        }

        private fun followShown() {
            removeCallbacks(frame)
            framePosted = false
            lastFrame = 0L
            if (!held && !waiting && isAttachedToWindow && isShown && maxOffset > 0) postFrame()
        }

        /** HA's `_animate`: one frame of the scroll, at the marquee's 10 px a second, pausing at either end. */
        private fun step() {
            framePosted = false
            // Hidden (a cached tab behind another) or waiting: no frames; shown again, it carries on from where it was.
            if (held || waiting || !isAttachedToWindow || !isShown || maxOffset <= 0) return
            val now = android.os.SystemClock.uptimeMillis()
            if (now < pausedUntil) {
                lastFrame = 0L
                postFrame()
                return
            }
            val dt = if (lastFrame == 0L) 1f / 60f else ((now - lastFrame) / 1000f).coerceAtMost(0.1f)
            lastFrame = now
            val px = SPEED * dp * dt
            var reachedEnd = false
            if (leftward) {
                offset += px
                if (offset >= maxOffset) { offset = maxOffset.toFloat(); leftward = false; reachedEnd = true }
            } else {
                offset -= px
                if (offset <= 0f) { offset = 0f; leftward = true; reachedEnd = true }
            }
            text.translationX = baseX - offset
            if (reachedEnd) pausedUntil = now + PAUSE_MS
            postFrame()
        }

        /** HA's `_setupAnimation`: back to the start, and scrolling when the text is wider than its box. */
        private fun restart() {
            removeCallbacks(frame)
            framePosted = false
            offset = 0f
            leftward = true
            lastFrame = 0L
            pausedUntil = 0L
            text.translationX = baseX
            if (!held && !waiting && isAttachedToWindow && maxOffset > 0) postFrame()
        }

        /**
         * HA's marquee scrolls by `requestAnimationFrame`, which the device parity run's web probe stops at its start
         * (`freeze`, `lib/devicepage.mjs`): the text back at the box's start, and kept there.
         */
        override fun holdStill() {
            held = true
            restart()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            restart()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(frame)
            framePosted = false
            super.onDetachedFromWindow()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            followShown()
        }

        /**
         * `overflow: hidden`: the line is cut at the box (clipChildren only cuts a child at its own bounds); in fractions,
         * at GeckoView's line box, its edges on the nearest device px. As the view's clip bounds, so what reads the
         * view's clips (the device parity dump's `SlotClip`) sees the cut the screen shows: drawn inside the canvas, a
         * date too wide for a 150 px card read whole there ("jeudi 12 novembre 2026" against HA's "jeudi 12 nov").
         */
        private fun syncClip() {
            val f = fraction
            val want = if (f == null) android.graphics.Rect(0, 0, width, height) else android.graphics.Rect(0, Math.round(f), width, Math.round(f + geckoHeight))
            if (want != clipBounds) clipBounds = want
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            text.measure(unspecified, unspecified)
            val fm = text.paint.fontMetrics
            val normal = kotlin.math.ceil(fm.descent - fm.ascent).toInt()
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), max(normal, text.measuredHeight))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val max = placeText()
            // The marquee measures again when its text changes (once a minute at most, the date's own pace).
            if (max != maxOffset || changed) {
                maxOffset = max
                restart()
            }
        }

        /**
         * Lays the text out in this line: in whole px, centered by a floored half and at the box's bottom; in fractions,
         * centered at GeckoView's width ([geckoWidthOf]) and on the device px GeckoView draws its baseline on. A line
         * too long for the box starts at its start. Returns how far the marquee scrolls it.
         */
        fun placeText(): Int {
            syncClip()
            val w = width
            val tw = text.measuredWidth
            val f = fraction
            val gw = if (f != null) geckoWidthOf(text) else tw.toFloat()
            val fits = gw <= w
            val x: Int
            if (f != null && fits) {
                val xf = (w - gw) / 2f
                x = floor(xf).toInt()
                baseX = xf - x
            } else {
                x = if (fits) (w - tw) / 2 else 0
                baseX = 0f
            }
            val y = if (f != null) geckoSnap(f + geckoBaseline, dp) - text.baseline else height - text.measuredHeight
            text.layout(x, y, x + tw, y + text.measuredHeight)
            text.translationX = baseX - offset
            return if (fits) 0 else (tw - w).coerceAtLeast(0)
        }

        private companion object {
            /** `speed="10"`: CSS px a second. */
            const val SPEED = 10f

            /** `pause-duration="1500"`. */
            const val PAUSE_MS = 1500L

            /**
             * Each frame asks for the next with a short delay: still one step per frame on a 60 Hz panel, and never a
             * frame already due, so code that runs the main looper until it's idle (a screenshot's settle) finishes.
             */
            const val FRAME_DELAY_MS = 10L
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        tick.run()
    }

    override fun onDetachedFromWindow() {
        running = false
        ctx.main.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    /** Hidden: the timer stops. Shown again: the current time at once, then the timer. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!running) return
        ctx.main.removeCallbacks(tick)
        if (isShown) tick.run()
    }

    /**
     * Waiting ([paused]: not drawn, scrolled far away ([dev.glassworks.engine.vitro.ui.ViewportCull]), its view hidden, HA's
     * frontend in front or the screen off): the timer stops; drawn again, the current time at once, before it draws.
     */
    override fun onPausedChanged(paused: Boolean) {
        // The date's scroll (a date wider than its box) stops and resumes with the card.
        dateLines.forEach { it.setWaiting(paused) }
        if (!running) return
        ctx.main.removeCallbacks(tick)
        if (paused) return
        // The current time at once, also while the window's decor is still invisible (the activity starting again):
        // the timer runs once it's shown ([onVisibilityChanged]).
        renderNow()
        if (isShown) ctx.main.postDelayed(tick, if (showSeconds) 1_000L else 5_000L)
    }

    internal val renderedTime: String get() = "${hourView.text}:${minuteView.text}"
    internal val renderedAmPm: String get() = ampmView?.text?.toString().orEmpty()

    /** Re-renders [now] (tests). */
    internal fun renderAt(now: Date) = render(now)

    /**
     * `.time-wrapper`: a flex column whose children (title, `.clock-container` at full width) are placed by
     * `justify-content` and may overflow the card evenly, as in the browser, instead of being clipped.
     */
    private class FlexColumn(context: Context) : ViewGroup(context) {
        var justify = Gravity.CENTER_VERTICAL
        var align = Gravity.CENTER_HORIZONTAL
        var gap = 0

        /** `height: calc(100% - Npx)`: the content box is the card's height less this, whatever the padding. */
        var heightInset = 0

        init { clipChildren = false; clipToPadding = false }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val inner = (w - paddingLeft - paddingRight).coerceAtLeast(0)
            var total = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                total += c.measuredHeight + if (i > 0) gap else 0
            }
            val own = total + paddingTop + paddingBottom
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else own
            setMeasuredDimension(w, h)
        }

        /**
         * The digital clock, the last child, when it is laid out as GeckoView lays it out ([DigitalBlock.geckoHeight]):
         * null when the digits' line is `normal`.
         */
        var block: DigitalBlock? = null

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val blk = block
            if (blk != null && childCount > 0 && getChildAt(childCount - 1) === blk) {
                layoutInFractions(blk, b - t)
                return
            }
            var total = 0
            for (i in 0 until childCount) total += getChildAt(i).measuredHeight + if (i > 0) gap else 0
            val space = (b - t) - heightInset - total
            var y = paddingTop + when (justify) {
                Gravity.TOP -> 0
                Gravity.BOTTOM -> space
                else -> space / 2
            }
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.layout(paddingLeft, y, paddingLeft + c.measuredWidth, y + c.measuredHeight)
                y += c.measuredHeight + gap
            }
        }

        /**
         * GeckoView lays the column out in fractions of a px (a 0.8 line on 64 px Roboto at 1.5x is 76.8 device px, not
         * 77) and draws each text's baseline on the nearest device px, once: the free space is shared unrounded, and
         * the digital clock, the last item, is as tall as GeckoView makes it ([DigitalBlock.geckoHeight]: the digits'
         * line, and under it the date's margin and lines) and starts where the shares put it, its fraction of a px handed
         * to it ([DigitalBlock.fraction]) to place its baselines with. Android's whole-px half of the free space put the
         * digits a px high (w150/clock, 1.5x: 51 + 71 = 122 against HA's 51.6 + 71.4 = 123), and a column that took the
         * digits' line alone for the clock left out its date: `clock-date` drew its time and date 24 px under HA's (#1347).
         */
        private fun layoutInFractions(block: DigitalBlock, height: Int) {
            val last = childCount - 1
            var total = 0f
            for (i in 0..last) total += (if (i == last) block.geckoHeight else getChildAt(i).measuredHeight.toFloat()) + if (i > 0) gap else 0
            val space = height - heightInset - total
            var y = paddingTop + when (justify) {
                Gravity.TOP -> 0f
                Gravity.BOTTOM -> space
                else -> space / 2f
            }
            for (i in 0..last) {
                val c = getChildAt(i)
                if (i == last) {
                    val top = floor(y).toInt()
                    block.fraction = y - top
                    c.layout(paddingLeft, top, paddingLeft + c.measuredWidth, top + c.measuredHeight)
                    // Again when only the fraction moved: a layout that keeps a view's bounds doesn't reach its onLayout.
                    block.place()
                } else {
                    val top = Math.round(y)
                    c.layout(paddingLeft, top, paddingLeft + c.measuredWidth, top + c.measuredHeight)
                }
                y += (if (i == last) block.geckoHeight else c.measuredHeight.toFloat()) + gap
            }
        }
    }

    /**
     * `hui-clock-card-digital`: `.clock-container` ([row], with the grid of [parts] in it) and, when the card shows a
     * date, `.date-container` (its `margin-top`) with a [DateLine] per line. In whole px ([fraction] null) they stack
     * as a vertical LinearLayout would; with a [fraction] from [FlexColumn.layoutInFractions] they stack as GeckoView
     * stacks them, unrounded, and each text is drawn on the device px GeckoView draws its baseline on.
     */
    private class DigitalBlock(context: Context, private val row: View, private val parts: ClockParts) : ViewGroup(context) {
        private val lines = ArrayList<DateLine>()
        private var dateTop = 0f

        /** Where GeckoView's block starts under this view's top (0 to 1 px); null lays it out in whole px. */
        var fraction: Float? = null

        /** The block's height as GeckoView lays it out, device px, unrounded. */
        val geckoHeight: Float
            get() {
                var h = parts.geckoHeight
                if (lines.isNotEmpty()) h += dateTop
                for (l in lines) h += l.geckoHeight
                return h
            }

        init {
            clipChildren = false
            addView(row)
        }

        /** A date line, under the clock container and the lines before it; [marginTop] is `.date-container`'s, device px. */
        fun addDate(line: DateLine, marginTop: Float) {
            dateTop = marginTop
            lines += line
            addView(line)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val exact = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            row.measure(exact, unspecified)
            var h = row.measuredHeight
            if (lines.isNotEmpty()) h += dateTop.roundToInt()
            for (l in lines) {
                l.measure(exact, unspecified)
                h += l.measuredHeight
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

        /** Lays the clock container and the date lines out (also when only [fraction] changed). */
        fun place() {
            val w = width
            val f = fraction
            parts.fraction = f
            row.layout(0, 0, w, row.measuredHeight)
            parts.place()
            if (f == null) {
                var y = row.measuredHeight + if (lines.isNotEmpty()) dateTop.roundToInt() else 0
                for (line in lines) {
                    line.fraction = null
                    line.layout(0, y, w, y + line.measuredHeight)
                    line.placeText()
                    y += line.measuredHeight
                }
            } else {
                var y = f + parts.geckoHeight + dateTop
                for (line in lines) {
                    val top = floor(y).toInt()
                    line.fraction = y - top
                    line.layout(0, top, w, top + line.measuredHeight)
                    line.placeText()
                    y += line.geckoHeight
                }
            }
        }
    }

    /** A one-line text's CSS line box as GeckoView lays it out, device px: its [height], and its baseline [above] under its top. */
    private class GeckoLine(val height: Float, val above: Float) {
        companion object {
            /**
             * [tv]'s line in style [s]: a numeric `line-height` with the face's ascent and descent rounded out and the
             * leading split unrounded ([CssLineBoxSpan.geckoAbove]), or GeckoView's `normal` ([CssLineBoxSpan.normalLine]).
             */
            fun of(tv: TextView, s: MdStyle, dp: Float): GeckoLine {
                val fm = tv.paint.fontMetrics
                if (s.lineHeight < 0f) {
                    val n = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize, tv.typeface)
                    return GeckoLine(n[0], n[1])
                }
                val lh = s.lineHeightPx(dp, 0f)
                return GeckoLine(lh, CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, lh))
            }
        }
    }

    /**
     * `.hour` with its `:` (`::after`, `margin: 0 2px`) and `.minute`, side by side where GeckoView puts them: each at
     * its text's width in app units ([GeckoTextCut.advances]), the colon's margins unrounded, each part drawn at its
     * fractional x (a whole-px layout and the fraction as a translation). Android's whole-px TextViews made `10`, `:`
     * and `AM` 41, 10 and 24 device px at 1.5x where GeckoView has 40.9, 9.55 and 23.1: a medium clock's minutes sat a
     * px right of HA's at w150, and a small clock's group came out 1.5 px wider, centered 1.3 px left (#1347).
     */
    private class DigitsRow(context: Context, private val colonMargin: Float) : ViewGroup(context) {
        /** The row's width as GeckoView lays it out, device px: what [ClockParts] puts the side parts after. */
        var geckoWidth = 0f
            private set
        private var widths = FloatArray(0)

        // `line-height: 0.8`: the digits paint above and below their line boxes, so nothing up the tree clips.
        init { clipChildren = false }

        // The parts all start at the row's top: the hour's baseline is the row's.
        override fun getBaseline(): Int = getChildAt(0)?.baseline ?: -1

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            if (widths.size != childCount) widths = FloatArray(childCount)
            var h = 0
            var w = 0f
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(unspecified, unspecified)
                h = max(h, c.measuredHeight)
                widths[i] = geckoWidthOf(c)
                w += widths[i] + if (i == 1) 2f * colonMargin else 0f
            }
            geckoWidth = w
            setMeasuredDimension(ceil(w).toInt(), h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var x = 0f
            for (i in 0 until childCount) {
                if (i == 1) x += colonMargin
                placeAt(getChildAt(i), x, 0f)
                x += widths[i] + if (i == 1) colonMargin else 0f
            }
        }
    }

    /**
     * `.time-parts`: a grid of "hour minute second" over "hour minute am-pm". The digits span both rows; the
     * second sits in the top row and AM/PM in the bottom one, each aligned in its row by `align-self` (else the
     * grid's `align-items`), with its `margin-left`. Its columns are GeckoView's ([DigitsRow]), and the grid sits in
     * `.clock-container` where its `justify-content` ([justify]) puts it, unrounded: a centered grid wider than the card
     * overflows both edges by the same fraction of a px.
     *
     * Down, given a [fraction] ([DigitalBlock]), the rows are GeckoView's too: each part's line box ([GeckoLine]) placed
     * in its area unrounded, and its baseline drawn on the device px GeckoView draws it on ([geckoSnap]). Whole-px rows
     * and Blink's rounded line spans put AM/PM a px under its digits' baseline in a small clock, where GeckoView has
     * both on one row, and a px over HA's in a medium or large one (#1347).
     */
    private class ClockParts(context: Context, private val alignItems: String, private val justify: Int) : ViewGroup(context) {
        private class Side(val view: View, val marginLeft: Float, val align: String, val top: Boolean, val line: GeckoLine)
        private val sides = ArrayList<Side>()

        fun addSide(view: TextView, s: MdStyle, top: Boolean) {
            val dp = resources.displayMetrics.density
            sides += Side(view, (s.margin[3].takeIf { !it.isNaN() } ?: 0f) * dp, s.alignSelf ?: alignItems, top, GeckoLine.of(view, s, dp))
            addView(view)
        }

        /** The digits' line box ([GeckoLine]), for the rows in fractions. */
        var digitsLine: GeckoLine? = null

        /** Where GeckoView's grid starts under this view's top (0 to 1 px), set by [DigitalBlock]; null: whole px. */
        var fraction: Float? = null

        /** The grid's height as GeckoView lays it out, device px, unrounded. */
        var geckoHeight = 0f
            private set

        private var rowTop = 0
        private var rowBottom = 0
        private var rowTopF = 0f
        private var geckoWidth = 0f

        init { clipChildren = false }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val digits = getChildAt(0)
            digits.measure(unspecified, unspecified)
            var sideW = 0f
            var topH = 0
            var bottomH = 0
            for (s in sides) {
                s.view.measure(unspecified, unspecified)
                sideW = max(sideW, geckoWidthOf(s.view) + s.marginLeft)
                if (s.top) topH = max(topH, s.view.measuredHeight) else bottomH = max(bottomH, s.view.measuredHeight)
            }
            val h = max(digits.measuredHeight, topH + bottomH)
            // The digits span both rows: what they need beyond the rows' own content goes to the rows, as the grid does
            // it. A row with nothing in it (no seconds, or no AM/PM) has no limit and takes it all, so a lone AM/PM
            // sits at the bottom (HA's DOM); with both rows filled it is shared.
            val extra = (h - topH - bottomH).coerceAtLeast(0)
            val hasTop = sides.any { it.top }
            val hasBottom = sides.any { !it.top }
            rowTop = topH + when {
                hasBottom && !hasTop -> extra
                hasTop && !hasBottom -> 0
                else -> extra / 2
            }
            rowBottom = h - rowTop
            // The same rows in GeckoView's line boxes, unrounded.
            var topF = 0f
            var bottomF = 0f
            for (s in sides) if (s.top) topF = max(topF, s.line.height) else bottomF = max(bottomF, s.line.height)
            val hF = max(digitsLine?.height ?: digits.measuredHeight.toFloat(), topF + bottomF)
            val extraF = (hF - topF - bottomF).coerceAtLeast(0f)
            rowTopF = topF + when {
                hasBottom && !hasTop -> extraF
                hasTop && !hasBottom -> 0f
                else -> extraF / 2f
            }
            geckoHeight = hF
            geckoWidth = digitsWidth(digits) + sideW
            setMeasuredDimension(ceil(geckoWidth).toInt(), h)
        }

        private fun digitsWidth(digits: View): Float = (digits as? DigitsRow)?.geckoWidth ?: digits.measuredWidth.toFloat()

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = place()

        /** Lays the parts out (also when only [fraction] changed, which doesn't reach [onLayout]). */
        fun place() {
            val digits = getChildAt(0) ?: return
            val h = height
            // Where the container's `justify-content` puts the grid, unrounded, less where Android's whole px put it.
            // START and END follow the container's direction, as its LinearLayout places the grid: in a right-to-left
            // dashboard START is the right edge.
            val shift = (parent as? View)?.let { p ->
                val inner = p.width - p.paddingLeft - p.paddingRight
                p.paddingLeft + when (Gravity.getAbsoluteGravity(justify, p.layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK) {
                    Gravity.CENTER_HORIZONTAL -> (inner - geckoWidth) / 2f
                    Gravity.RIGHT -> inner - geckoWidth
                    else -> 0f
                } - left
            } ?: 0f
            val digitsW = digitsWidth(digits)
            val f = fraction
            val dl = digitsLine
            if (f != null && dl != null) {
                val density = resources.displayMetrics.density
                val dy = alignedOffset(alignItems, geckoHeight, dl.height)
                placeAt(digits, shift, (geckoSnap(f + dy + dl.above, density) - digits.baseline).toFloat())
                for (s in sides) {
                    val areaTop = if (s.top) 0f else rowTopF
                    val areaH = if (s.top) rowTopF else geckoHeight - rowTopF
                    val y = areaTop + alignedOffset(s.align, areaH, s.line.height)
                    placeAt(s.view, shift + digitsW + s.marginLeft, (geckoSnap(f + y + s.line.above, density) - s.view.baseline).toFloat())
                }
                return
            }
            val dy = alignedOffset(alignItems, h, digits.measuredHeight)
            placeAt(digits, shift, dy.toFloat())
            for (s in sides) {
                val areaTop = if (s.top) 0 else rowTop
                val areaH = if (s.top) rowTop else rowBottom
                val y = areaTop + alignedOffset(s.align, areaH, s.view.measuredHeight)
                placeAt(s.view, shift + digitsW + s.marginLeft, y.toFloat())
            }
        }

        private fun alignedOffset(align: String, area: Int, size: Int): Int = when (align) {
            in START_KEYWORDS -> 0
            in END_KEYWORDS -> area - size
            "stretch", "normal" -> 0
            else -> (area - size) / 2
        }

        private fun alignedOffset(align: String, area: Float, size: Float): Float = when (align) {
            in START_KEYWORDS -> 0f
            in END_KEYWORDS -> area - size
            "stretch", "normal" -> 0f
            else -> (area - size) / 2f
        }
    }

    private companion object {
        /** A one-line text view's width as GeckoView lays its text out, device px ([GeckoTextCut.advances]). */
        fun geckoWidthOf(v: View): Float {
            val tv = v as? TextView ?: return v.measuredWidth.toFloat()
            val text = tv.text
            if (text.isNullOrEmpty()) return 0f
            val au = GeckoTextCut.appUnitsPerDevPx(tv.resources.displayMetrics.density)
            // Kept by text and font ([GeckoTextCut.cachedAdvances]): a tick measures the same 60 minutes again and again.
            return GeckoTextCut.cachedAdvances(text, tv.paint, au).sum() / au.toFloat()
        }

        /**
         * The device px GeckoView draws a baseline [v] device px down on: the nearest, a half up (gfxRect::Round in
         * nsLayoutUtils::GetSnappedBaselineY). Taken in app units first, as GeckoView lays out in them, so a float's
         * 114.49999 is the 114.5 it stands for (HA's medium clock's digits, drawn on 115).
         */
        fun geckoSnap(v: Float, density: Float): Int {
            val au = GeckoTextCut.appUnitsPerDevPx(density)
            return Math.floorDiv(Math.round(v * au) + au / 2, au)
        }

        /** Lays [c] out at its measured size from the whole px at or left of ([x], [y]), moved right the fraction left. */
        fun placeAt(c: View, x: Float, y: Float) {
            val ix = floor(x).toInt()
            val iy = y.toInt()
            c.layout(ix, iy, ix + c.measuredWidth, iy + c.measuredHeight)
            val fx = x - ix
            if (c.translationX != fx) c.translationX = fx
        }

        val START_KEYWORDS = setOf("start", "flex-start", "self-start", "left", "baseline", "first baseline")
        val END_KEYWORDS = setOf("end", "flex-end", "self-end", "right", "last baseline")

        val HOST = MdSheet.parse("ha-card { color: var(--primary-text-color); display: block }")

        /** `hui-clock-card`'s styles. */
        val CARD_STYLES = MdSheet.parse(
            """
            .no-background { background: none; border: none }
            .time-wrapper { display: flex; align-items: center; justify-content: center; padding: 6px 8px }
            .time-wrapper.size-medium, .time-wrapper.size-large { padding: 16px }
            .time-title { color: var(--primary-text-color); font-size: var(--ha-font-size-m); font-weight: var(--ha-font-weight-normal); line-height: var(--ha-line-height-condensed); text-align: center }
            .time-wrapper.size-medium .time-title { font-size: var(--ha-font-size-l) }
            .time-wrapper.size-large .time-title { font-size: var(--ha-font-size-2xl) }
            hui-clock-card-digital { display: block }
            """.trimIndent(),
        )

        /** `hui-clock-card-digital`'s styles. */
        val DIGITAL_STYLES = MdSheet.parse(
            """
            .clock-container { display: flex; justify-content: center }
            .time-parts { align-items: center; font-size: var(--ha-clock-card-digital-font-size-small, var(--ha-font-size-2xl)); font-weight: var(--ha-font-weight-medium); line-height: 0.8 }
            .time-parts.size-medium { font-size: var(--ha-clock-card-digital-font-size-medium, calc(48px * var(--ha-font-size-scale))) }
            .time-parts.size-large { font-size: var(--ha-clock-card-digital-font-size-large, calc(64px * var(--ha-font-size-scale))) }
            .time-parts.size-medium .time-part.second, .time-parts.size-medium .time-part.am-pm { font-size: var(--ha-font-size-l); margin-left: 6px }
            .time-parts.size-large .time-part.second, .time-parts.size-large .time-part.am-pm { font-size: var(--ha-font-size-2xl); margin-left: 8px }
            .time-parts .time-part.second { line-height: 0.9; opacity: 0.4 }
            .time-parts .time-part.am-pm { line-height: 0.9; opacity: 0.6 }
            .time-parts .time-part.second, .time-parts .time-part.am-pm { font-size: var(--ha-font-size-xs); margin-left: 4px }
            .date-container { margin-top: var(--ha-space-1) }
            .date { text-align: center; opacity: 0.8; font-size: var(--ha-font-size-s); line-height: 1.1 }
            .date.size-medium { font-size: var(--ha-font-size-l) }
            .date.size-large { font-size: var(--ha-font-size-2xl) }
            """.trimIndent(),
        )
    }
}

/**
 * HA's clock `date_format` (`clock-date-format.ts`): a preset (`short`, `medium`, `long`, `full`: the locale's date
 * styles; `iso`: YYYY-MM-DD), or a list of parts. Value parts are the locale's field forms, separator parts are written
 * as they are (`separator-new-line` starts a line), and adjacent values get one space between them.
 */
internal class ClockDate private constructor(private val preset: String?, private val parts: List<String>) {
    /** How many lines the date has (one per `separator-new-line`, plus one). */
    val lineCount: Int get() = if (preset != null) 1 else parts.count { it == "separator-new-line" } + 1

    // Formatters for the last locale and zone, and the last minute's text: the clock ticks every few seconds and the
    // date only changes with the minute (HA formats it once per minute too).
    private var formatsFor: Pair<String, TimeZone>? = null
    private var formats: List<((Date) -> String)?> = emptyList()
    private var lastMinute = Long.MIN_VALUE
    private var last = ""

    /** The date line for [date] in [language]'s forms, in [zone]. */
    fun format(date: Date, language: String, zone: TimeZone): String {
        val locale = language
        val minute = date.time / 60_000L
        if (formatsFor == locale to zone && minute == lastMinute) return last
        if (formatsFor != locale to zone) {
            formatsFor = locale to zone
            formats = if (preset != null) listOf(presetFormat(preset, locale, zone)) else parts.map { p ->
                PATTERNS[p]?.let { name ->
                    val t = HaIntl.of(locale).dateFormat(name) ?: HaIntl.of("en").dateFormat(name)
                    t?.let { f -> { d: Date -> f.format(d.time, zone) } }
                }
            }
        }
        lastMinute = minute
        last = if (preset != null) formats[0]!!(date) else buildString {
            var lastWasValue = false
            parts.forEachIndexed { i, part ->
                val separator = SEPARATORS[part]
                if (separator != null) {
                    append(separator)
                    lastWasValue = false
                } else {
                    val value = formats[i]?.invoke(date).orEmpty()
                    if (value.isNotEmpty()) {
                        if (lastWasValue) append(' ')
                        append(value)
                        lastWasValue = true
                    }
                }
            }
        }
        return last
    }

    /**
     * A preset (an older card's `date_format` string; HA 2026.11 reads only a list of parts): the date styles of the
     * user's language, or ISO.
     */
    private fun presetFormat(preset: String, language: String, zone: TimeZone): (Date) -> String {
        val f = if (preset == "iso") SimpleDateFormat("yyyy-MM-dd", Locale.ROOT) else {
            val style = when (preset) {
                "short" -> java.text.DateFormat.SHORT
                "medium" -> java.text.DateFormat.MEDIUM
                "long" -> java.text.DateFormat.LONG
                else -> java.text.DateFormat.FULL
            }
            java.text.DateFormat.getDateInstance(style, Locale.forLanguageTag(language))
        }
        f.timeZone = zone
        return { d -> f.format(d) }
    }

    companion object {
        private val PRESETS = setOf("short", "medium", "long", "full", "iso")
        /** Each part's own `Intl.DateTimeFormat` options, by the name of their captured template ([HaIntl]). */
        private val PATTERNS = mapOf(
            "weekday-short" to "weekdayShort", "weekday-long" to "weekday",
            "day-numeric" to "dayNumeric", "day-2-digit" to "day2",
            "month-short" to "monthShort", "month-long" to "month", "month-numeric" to "monthNumeric", "month-2-digit" to "month2",
            "year-2-digit" to "year2", "year-numeric" to "year",
        )
        private val SEPARATORS = mapOf(
            "separator-dash" to "-", "separator-slash" to "/", "separator-dot" to ".",
            "separator-comma" to ", ", "separator-new-line" to "\n",
        )

        /** The card's `date_format`, or null when it shows no date (none, an empty list, an unknown value). */
        fun of(value: Any?): ClockDate? = when (value) {
            is String -> if (value in PRESETS) ClockDate(value, emptyList()) else null
            is org.json.JSONArray -> (0 until value.length()).map { value.optString(it) }
                .filter { it in PATTERNS || it in SEPARATORS }
                .takeIf { it.isNotEmpty() }?.let { ClockDate(null, it) }
            else -> null
        }
    }
}

internal object ClockCardSpec : CardSpec(
    type = "clock",
    build = { ClockCardView(ctx, card) },
    masonry = MasonrySize.Static { if (raw.optString("clock_size") == "small") 1 else 2 },
    gridDefaults = {
        val size = raw.optString("clock_size", "small")
        if (raw.optString("clock_style") == "analog") {
            HaGridSize(6, when (size) { "medium" -> 3; "large" -> 4; else -> 2 })
        } else {
            HaGridSize(6, when (size) { "medium", "large" -> 2; else -> 1 })
        }
    },
    fullHeight = true,
)
