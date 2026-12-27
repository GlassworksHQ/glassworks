/* SPDX-License-Identifier: MIT
 * Adapted from rejuvenate/lovelace-horizon-card v1.5.3 for Vitro's native Android views.
 * Copyright (c) 2021 AitorDB, (c) 2023 rejuvenate/lovelace-horizon-card.
 * See THIRD-PARTY-NOTICES.md and LICENSES/MIT-horizon-card.txt. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Paint
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.roundToInt

internal object HorizonCardSpec : CardSpec(
    type = "custom:horizon-card",
    build = {
        val sky = HorizonSky.from(ctx.haConfig())
        val themeOverrides = ctx.theme.vars.keys.any { it.startsWith("hc-") } ||
            ctx.theme.cardMod.customProperties.keys.any { it.startsWith("--hc-") || it.startsWith("hc-") } ||
            ctx.cardVars.keys.any { it.startsWith("--hc-") || it.startsWith("hc-") }
        if (sky == null || themeOverrides) island()
        else {
            val build = this
            OwnHeightSlot.of(ctx, card, HorizonCardView(ctx, sky, card.raw.opt("language") as? String) { build.island() })
        }
    },
    masonry = MasonrySize.Static { 6 },
    gridMinimums = { HaGridSize(6, null) },
)

internal class HorizonCardView(
    ctx: VitroCardContext,
    private var sky: HorizonSky,
    language: String?,
    private val makeIsland: (() -> View)? = null,
) : CardSurface(ctx), ExactHeight {
    private val locale = HaLocale.current.let { it.copy(language = language ?: it.language) }
    private val em = ctx.scaledSp(ctx.pageSize(PageSize.M)) * ctx.dp
    private val labels = words.optJSONArray(locale.language) ?: words.optJSONArray(locale.language.substringBefore('-')) ?: words.getJSONArray("en")
    private val header = Fields(ctx, em * 1.2f, listOf(labels.getString(0), labels.getString(1)), sky.flip)
    private val footer = Fields(ctx, em, (2..4).map { labels.getString(it) }, sky.flip)
    internal val graphView = HorizonGraph(ctx.context, ctx.theme.dark, sky.flip)
    private var track: HorizonTrack? = null
    private var formattedDay: SolarDay? = null
    private var formattedZoneKey: String? = null
    private var attached = false
    private var fellBack = false
    private var configWatch: (() -> Unit)? = null
    internal var timerPending = false
        private set
    private val tick = Runnable {
        timerPending = false
        refresh()
    }

    init {
        addView(header)
        addView(graphView)
        addView(footer)
        update()
        // Invalidate on Home Assistant sun.sun updates; CardSurface pauses subscriptions in cached views.
        observe("sun.sun") { if (onScreen()) update() }
    }

    private fun onScreen(): Boolean = attached && !paused && !fellBack && isShown && windowVisibility == VISIBLE && failure == null

    /** Upstream I18N.ts:73-88: for `language`/`system`, 12-hour only when the formatted string contains ASCII AM/PM. */
    private fun use12h(): Boolean = when (locale.timeFormat) {
        "language", "system" -> {
            val tag = if (locale.timeFormat == "system") HaFormat.systemTag() else locale.language
            val data = HaIntl.of(tag)
            if (!data.amPm) false else {
                val sample = data.dateFormat("miniGraphTime.h12")?.format(0L, TimeZone.getTimeZone("UTC")).orEmpty()
                "AM" in sample || "PM" in sample
            }
        }
        else -> locale.timeFormat == "12"
    }

    private fun watchLocation() {
        if (configWatch != null) return
        configWatch = ctx.watchConfig { ctx.main.post { if (onScreen()) update() } }
    }

    private fun unwatchLocation() {
        configWatch?.invoke()
        configWatch = null
    }

    private fun fallbackToIsland() {
        if (fellBack) return
        fellBack = true
        stopTimer(releaseCache = true)
        unwatchLocation()
        val slot: View = (parent as? OwnHeightSlot) ?: this
        val host = slot.parent as? ViewGroup
        val idx = host?.indexOfChild(slot) ?: -1
        if (makeIsland != null && host != null && idx >= 0) {
            val lp = slot.layoutParams
            val replacement = makeIsland.invoke()
            host.removeViewAt(idx)
            if (lp != null) host.addView(replacement, idx, lp) else host.addView(replacement, idx)
        } else {
            fail("update", IllegalStateException("Home Assistant location is not configured"))
        }
    }

    internal fun update(): Boolean {
        if (fellBack || failure != null) return false
        val current = HorizonSky.from(ctx.haConfig())
        if (current == null) {
            fallbackToIsland()
            return false
        }
        if (!current.sameLocation(sky)) {
            val flipped = current.flip != sky.flip
            sky = current
            track = null
            formattedDay = null
            formattedZoneKey = null
            if (flipped) {
                header.flip = current.flip
                footer.flip = current.flip
                graphView.setFlip(current.flip)
                header.requestLayout()
                footer.requestLayout()
            }
        }
        val now = ctx.now()
        val day = sky.day(now)
        val deviceZone = HaLocale.deviceTimeZone()
        val winter = sky.winterDarkness(now, deviceZone)
        val path = track?.takeIf { it.day === day && (day.rise != null || it.winterDarkness == winter) }
            ?: HorizonTrack(day, sky.flip, winter).also { track = it }
        val zone = if (locale.timeZone == "local") deviceZone else sky.zone
        val zoneKey = "${zone.id}:${zone.getOffset(now)}"
        if (formattedDay !== day || formattedZoneKey != zoneKey) {
            formattedDay = day
            formattedZoneKey = zoneKey
            val fmtKey = if (use12h()) "miniGraphTime.h12" else "miniGraphTime.h23"
            val template = HaIntl.of(locale.language).dateFormat(fmtKey) ?: HaIntl.of("en").dateFormat(fmtKey)
            fun time(ms: Long?): String {
                if (ms == null) return "-"
                val formatted = template?.format(ms, zone).orEmpty()
                return if (locale.language == "bg") formatted.replace(" ч.", "") else formatted
            }
            header.times(listOf(time(day.rise), time(day.set)))
            footer.times(listOf(time(day.dawn), time(day.noon), time(day.dusk)))
        }
        return graphView.update(path, now, sky.position(now))
    }

    private fun stopTimer(releaseCache: Boolean) {
        ctx.main.removeCallbacks(tick)
        timerPending = false
        if (releaseCache) graphView.releaseCache()
    }

    private fun refresh() {
        stopTimer(releaseCache = false)
        if (!onScreen()) {
            unwatchLocation()
            graphView.releaseCache()
            return
        }
        watchLocation()
        update()
        if (fellBack || failure != null) return
        timerPending = true
        ctx.main.postDelayed(tick, 20_000)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        refresh()
    }

    override fun onDetachedFromWindow() {
        attached = false
        unwatchLocation()
        stopTimer(releaseCache = true)
        super.onDetachedFromWindow()
    }

    override fun onCardFailed() {
        unwatchLocation()
        stopTimer(releaseCache = true)
    }

    override fun onPausedChanged(paused: Boolean) {
        if (paused) {
            unwatchLocation()
            stopTimer(releaseCache = true)
        } else if (attached) {
            refresh()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (attached) refresh()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (attached) refresh()
    }

    override var exactHeightPx: Float = Float.NaN
        private set
    private var graphTop = 0f
    private var footerTop = 0f

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val contentWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val inset = (em / 2).roundToInt()
        val inner = (width - paddingLeft - paddingRight - em).coerceAtLeast(0f)
        val rowSpan = MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY)
        val graphSpan = MeasureSpec.makeMeasureSpec(inner.roundToInt(), MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        header.insetPx = inset
        footer.insetPx = inset
        header.measure(rowSpan, free)
        footer.measure(rowSpan, free)
        val chart = inner * 150 / 550
        graphView.measure(graphSpan, MeasureSpec.makeMeasureSpec(chart.roundToInt(), MeasureSpec.EXACTLY))
        // Half-em padding and 1em margins. The header and footer rows each reclaim .3em.
        // <svg> is inline inside .horizon-card-graph, so standards-mode line layout adds a 1em baseline strut below it.
        header.originY = paddingTop + 1.5f * em
        graphTop = paddingTop + 2.2f * em + header.exact
        footerTop = graphTop + chart + footer.inlineStrut + em
        footer.originY = footerTop
        exactHeightPx = footerTop + footer.exact + 1.2f * em + paddingBottom
        setMeasuredDimension(width, resolveSize(exactHeightPx.roundToInt(), heightMeasureSpec))
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = paddingLeft + (em / 2).roundToInt()
        fun place(child: View, startX: Int, startY: Float) {
            val y = startY.roundToInt()
            child.layout(startX, y, startX + child.measuredWidth, y + child.measuredHeight)
        }
        place(header, paddingLeft, paddingTop + 1.5f * em)
        place(graphView, x, graphTop)
        place(footer, paddingLeft, footerTop)
    }

    private companion object {
        val words by lazy {
            val input = requireNotNull(HorizonCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/horizon/labels.json"))
            JSONObject(input.bufferedReader().use { it.readText() })
        }
    }
}

/** A flex row with space-around. Names and times wrap at spaces; overflowing rows align to flex-start. */
private class Fields(ctx: VitroCardContext, em: Float, labels: List<String>, var flip: Boolean) : ViewGroup(ctx.context) {
    private val nameHeight = (ctx.cssVarLine("ha-line-height-normal", em / ctx.dp) ?: (em / ctx.dp * 1.6f)) * ctx.dp
    private val timeHeight = em * 1.2f * 1.1f
    private val columns = IntArray(labels.size)
    private val minimum = IntArray(labels.size)
    private val spill = CardSpill(this)
    var insetPx = 0
    var originY = 0f
    var exact = 0f
        private set

    /** Descent plus half-leading of a 1em line box (the baseline strut beneath an inline <svg>). */
    val inlineStrut: Float
        get() = (getChildAt(0) as TextView).paint.fontMetrics.let { fm ->
            (nameHeight + fm.ascent + fm.descent) / 2f
        }

    init {
        clipChildren = false
        clipToPadding = false
        fun label(size: Float, color: Int) = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            cssTypeface = VitroFonts.typeface(context, ctx.pageWeight(PageWeight.NORMAL), size / ctx.dp)
            setTextColor(color)
            includeFontPadding = false
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
        }
        for (s in labels) {
            val name = label(em, ctx.theme.secondaryTextColor)
            name.text = s
            name.setLineSpacing(nameHeight - name.paint.fontSpacing, 1f)
            addView(name)
            addView(label(em * 1.2f, ctx.theme.primaryTextColor))
        }
    }

    fun times(texts: List<String>) {
        for ((i, text) in texts.withIndex()) {
            val value = getChildAt(2 * i + 1) as TextView
            if (value.text.toString() == text) continue
            val digits = clock.find(text)?.range
            value.text = if (digits == null || (digits.first == 0 && digits.last == text.lastIndex)) text else SpannableString(text).apply {
                if (digits.first > 0) setSpan(RelativeSizeSpan(.7f), 0, digits.first, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (digits.last < text.lastIndex) setSpan(RelativeSizeSpan(.7f), digits.last + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val fm = value.paint.fontMetricsInt
                setSpan(StrutSpan(fm.ascent, fm.descent), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }
    }

    private fun minWordWidth(tv: TextView): Float {
        val s = tv.text
        var best = 0f
        var start = 0
        for (idx in 0..s.length) {
            if (idx == s.length || s[idx] == ' ') {
                if (idx > start) best = maxOf(best, Layout.getDesiredWidth(s, start, idx, tv.paint))
                start = idx + 1
            }
        }
        return best
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = MeasureSpec.getSize(widthMeasureSpec)
        val width = (totalWidth - 2 * insetPx).coerceAtLeast(0)
        for (i in columns.indices) {
            val name = getChildAt(i * 2) as TextView
            val time = getChildAt(i * 2 + 1) as TextView
            val timeWidth = Layout.getDesiredWidth(time.text, time.paint)
            val nameWidth = Layout.getDesiredWidth(name.text, name.paint)
            minimum[i] = ceil(maxOf(minWordWidth(time), minWordWidth(name))).toInt()
            columns[i] = ceil(maxOf(timeWidth, nameWidth)).toInt()
        }
        // CSS Flexbox shrink: proportional to each item's max-content base, clamped at its min-content width.
        val base = columns.copyOf()
        val frozen = BooleanArray(columns.size)
        while (columns.sum() > width) {
            val deficit = columns.sum() - width
            var weight = 0L
            for (i in columns.indices) if (!frozen[i]) weight += base[i]
            if (weight == 0L) break
            var frozeAny = false
            var shrunk = 0
            for (i in columns.indices) {
                if (frozen[i]) continue
                val cut = ((deficit.toLong() * base[i]) / weight).toInt().coerceAtLeast(1)
                val next = (columns[i] - cut).coerceAtLeast(minimum[i])
                shrunk += columns[i] - next
                columns[i] = next
                if (next == minimum[i]) {
                    frozen[i] = true
                    frozeAny = true
                }
            }
            if (shrunk == 0) break
            if (!frozeAny && columns.sum() > width) {
                for (i in columns.indices.sortedByDescending { base[it] }) {
                    if (columns.sum() <= width) break
                    if (!frozen[i] && columns[i] > minimum[i]) columns[i]--
                }
            }
        }
        if (columns.sum() > totalWidth - insetPx) spill.spill() else spill.unspill()
        exact = 0f
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in columns.indices) {
            val name = getChildAt(i * 2) as TextView
            val time = getChildAt(i * 2 + 1) as TextView
            val w = MeasureSpec.makeMeasureSpec(columns[i], MeasureSpec.EXACTLY)
            name.measure(w, free)
            name.gravity = if (name.lineCount > 1) Gravity.START or Gravity.TOP else Gravity.CENTER_HORIZONTAL or Gravity.TOP
            val height = nameHeight * name.lineCount
            name.measure(w, free)
            // A 0.7em AM/PM span inherits the parent's 1.1em line-height length, expanding the line box below the baseline.
            val secondaryExtra = if (time.text is Spanned) {
                time.paint.fontMetrics.let { fm -> (-0.15f * (fm.ascent + fm.descent)).coerceAtLeast(0f) }
            } else 0f
            val timeLineH = timeHeight + secondaryExtra
            time.setLineSpacing(timeLineH - time.paint.fontSpacing, 1f)
            time.measure(w, free)
            val lines = time.lineCount.coerceAtLeast(1)
            exact = maxOf(exact, height + timeLineH * lines)
        }
        setMeasuredDimension(totalWidth, exact.roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val innerWidth = (width - 2 * insetPx).coerceAtLeast(0)
        val remaining = innerWidth - columns.sum()
        val space = maxOf(0, remaining).toFloat() / columns.size
        val rtl = pageRtl(this)
        var x = insetPx + when {
            remaining >= 0 -> space / 2
            rtl -> remaining.toFloat()
            else -> 0f
        }
        for (i in columns.indices) {
            val j = if (flip != rtl) columns.lastIndex - i else i
            val name = getChildAt(2 * j) as TextView
            val time = getChildAt(2 * j + 1) as TextView
            val left = x.roundToInt()
            val right = left + columns[j]
            // Snap each first-line baseline to Gecko's exact CSS line-box baseline (handles negative half-leading at 1.1em).
            val nfm = name.paint.fontMetrics
            val nameAbove = CssLineBoxSpan.geckoAbove(-nfm.ascent, nfm.descent, name.textSize, nameHeight, name.typeface)
            val nameTop = (originY + nameAbove).roundToInt() - top - name.baseline
            name.layout(left, nameTop, right, nameTop + name.measuredHeight)
            val tfm = time.paint.fontMetrics
            val timeAbove = CssLineBoxSpan.geckoAbove(-tfm.ascent, tfm.descent, time.textSize, timeHeight, time.typeface)
            val timeTop = (originY + nameHeight * name.lineCount + timeAbove).roundToInt() - top - time.baseline
            time.layout(left, timeTop, right, timeTop + time.measuredHeight)
            x += columns[j] + space
        }
    }

    private class StrutSpan(private val ascent: Int, private val descent: Int) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            if (fm.ascent > ascent) fm.ascent = ascent
            if (fm.top > ascent) fm.top = ascent
            if (fm.descent < descent) fm.descent = descent
            if (fm.bottom < descent) fm.bottom = descent
        }
    }

    private companion object {
        val clock = Regex("[0-9]{1,2}[:.][0-9]{2}")
    }
}
