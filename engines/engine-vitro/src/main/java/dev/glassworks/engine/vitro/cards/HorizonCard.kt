/* SPDX-License-Identifier: MIT
 * Adapted from rejuvenate/lovelace-horizon-card v1.5.3 for Vitro's native Android views.
 * Copyright (c) 2021 AitorDB, (c) 2023 rejuvenate/lovelace-horizon-card.
 * See THIRD-PARTY-NOTICES.md and LICENSES/MIT-horizon-card.txt. */

package dev.glassworks.engine.vitro.cards

import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

internal object HorizonCardSpec : CardSpec(
    type = "custom:horizon-card",
    build = {
        val sky = HorizonSky.from(ctx.haConfig())
        if (sky == null) island() else OwnHeightSlot.of(ctx, card, HorizonCardView(ctx, sky, card.raw.opt("language") as? String))
    },
    masonry = MasonrySize.Static { 6 },
    gridMinimums = { HaGridSize(6, null) },
)

internal class HorizonCardView(ctx: VitroCardContext, private val sky: HorizonSky, language: String?) : CardSurface(ctx), ExactHeight {
    private val locale = HaLocale.current.let { it.copy(language = language ?: it.language) }
    private val displayZone = if (locale.timeZone == "local") HaLocale.timeZone(locale) else sky.zone
    private val em = ctx.scaledSp(ctx.pageSize(PageSize.M)) * ctx.dp
    private val labels = words.optJSONArray(locale.language) ?: words.optJSONArray(locale.language.substringBefore('-')) ?: words.getJSONArray("en")
    private val header = Fields(ctx, em * 1.2f, listOf(labels.getString(0), labels.getString(1)), sky.flip)
    private val footer = Fields(ctx, em, (2..4).map { labels.getString(it) }, sky.flip)
    internal val graphView = HorizonGraph(ctx.context, ctx.theme.dark, sky.flip)
    private var track: HorizonTrack? = null
    private var attached = false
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

    private fun onScreen(): Boolean = attached && !paused && isShown && windowVisibility == VISIBLE && failure == null

    internal fun update(): Boolean {
        val now = ctx.now()
        val day = sky.day(now)
        val path = track?.takeIf { it.day === day } ?: HorizonTrack(day, sky.flip, sky.zone).also {
            track = it
            fun time(ms: Long?): String {
                if (ms == null) return "-"
                val formatted = HaFormat.formatTime(ms, locale, tz = displayZone)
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
            graphView.releaseCache()
            return
        }
        update()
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
        stopTimer(releaseCache = true)
        super.onDetachedFromWindow()
    }

    override fun onCardFailed() { stopTimer(releaseCache = true) }
    override fun onPausedChanged(paused: Boolean) { if (paused) stopTimer(releaseCache = true) else if (attached) refresh() }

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
        val inner = (width - paddingLeft - paddingRight - em).coerceAtLeast(0f)
        val span = MeasureSpec.makeMeasureSpec(inner.roundToInt(), MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        header.measure(span, free)
        footer.measure(span, free)
        val chart = inner * 150 / 550
        graphView.measure(span, MeasureSpec.makeMeasureSpec(chart.roundToInt(), MeasureSpec.EXACTLY))
        // Half-em padding and 1em margins. The header and footer rows each reclaim .3em.
        graphTop = paddingTop + 2.2f * em + header.exact
        footerTop = graphTop + chart + em
        exactHeightPx = footerTop + footer.exact + 1.2f * em + paddingBottom
        setMeasuredDimension(width, resolveSize(exactHeightPx.roundToInt(), heightMeasureSpec))
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = paddingLeft + (em / 2).roundToInt()
        fun place(child: View, start: Float) {
            val y = start.roundToInt()
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
        place(header, paddingTop + 1.5f * em)
        place(graphView, graphTop)
        place(footer, footerTop)
    }

    private companion object {
        val words by lazy {
            val input = requireNotNull(HorizonCardView::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/horizon/labels.json"))
            JSONObject(input.bufferedReader().use { it.readText() })
        }
    }
}

/** A flex row with space-around. Names may wrap at spaces, but the time keeps its minimum width. */
private class Fields(ctx: VitroCardContext, em: Float, labels: List<String>, private val flip: Boolean) : ViewGroup(ctx.context) {
    private val nameHeight = (ctx.cssVarLine("ha-line-height-normal", em / ctx.dp) ?: (em / ctx.dp * 1.6f)) * ctx.dp
    private val timeHeight = em * 1.2f * 1.1f
    private val columns = IntArray(labels.size)
    private val minimum = IntArray(labels.size)
    var exact = 0f
        private set

    init {
        fun label(size: Float, color: Int) = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            cssTypeface = VitroFonts.typeface(context, ctx.pageWeight(PageWeight.NORMAL), size / ctx.dp)
            setTextColor(color)
            includeFontPadding = false
            gravity = Gravity.CENTER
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
            value.text = if (digits == null) text else SpannableString(text).apply {
                if (digits.first > 0) setSpan(RelativeSizeSpan(.7f), 0, digits.first, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (digits.last < text.lastIndex) setSpan(RelativeSizeSpan(.7f), digits.last + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        for (i in columns.indices) {
            val name = getChildAt(i * 2) as TextView
            val time = getChildAt(i * 2 + 1) as TextView
            val text = name.text.toString()
            val timeWidth = android.text.Layout.getDesiredWidth(time.text, time.paint)
            minimum[i] = ceil(maxOf(timeWidth, text.split(' ').maxOf { name.paint.measureText(it) })).toInt()
            columns[i] = ceil(maxOf(timeWidth, name.paint.measureText(text))).toInt()
        }
        // Flex shrink freezes each item at its min-content size.
        while (columns.sum() > width) {
            val widest = columns.indices.maxByOrNull { columns[it] - minimum[it] } ?: break
            if (columns[widest] <= minimum[widest]) break
            columns[widest]--
        }
        exact = 0f
        for (i in columns.indices) {
            val name = getChildAt(i * 2) as TextView
            val time = getChildAt(i * 2 + 1) as TextView
            val w = MeasureSpec.makeMeasureSpec(columns[i], MeasureSpec.EXACTLY)
            name.measure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val height = nameHeight * name.lineCount
            name.measure(w, MeasureSpec.makeMeasureSpec(height.roundToInt(), MeasureSpec.EXACTLY))
            time.measure(w, MeasureSpec.makeMeasureSpec(timeHeight.roundToInt(), MeasureSpec.EXACTLY))
            exact = maxOf(exact, height + timeHeight)
        }
        setMeasuredDimension(width, exact.roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val remaining = width - columns.sum()
        val space = maxOf(0, remaining).toFloat() / columns.size
        var x = if (remaining < 0) remaining / 2f else space / 2
        for (i in columns.indices) {
            val j = if (flip != pageRtl(this)) columns.lastIndex - i else i
            val name = getChildAt(2 * j)
            val time = getChildAt(2 * j + 1)
            val left = x.roundToInt()
            val right = left + columns[j]
            name.layout(left, 0, right, name.measuredHeight)
            time.layout(left, name.bottom, right, name.bottom + time.measuredHeight)
            x += columns[j] + space
        }
    }

    private companion object {
        val clock = Regex("[0-9]{1,2}[:.][0-9]{2}")
    }
}
