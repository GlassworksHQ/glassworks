package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import dev.glassworks.platform.Platform
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where GeckoView cuts a one-line text with `text-overflow: ellipsis` (MPL-2.0 logic, ported; no code copied), so
 * Vitro's one-line texts keep the characters HA's page keeps. Android's ellipsis decides with float widths, a box of
 * whole px and a "…" whose width `Paint.measureText` rounds up (15 px for 14 px Roboto at 1.5, where Gecko reserves
 * 14.15), so it often keeps one character less than GeckoView, and sometimes shows whole a text GeckoView cuts.
 * #1379 (vitro-gecko-text-advances.md) has the measurements.
 *
 * Gecko works in app units, 60 a CSS px ([appUnitsPerDevPx] a device px). Files and lines at FIREFOX_159_0_RELEASE:
 *  - The font size FreeType gets is in 26.6 fixed point (gfxFT2FontBase.cpp:54-61, `FT_Set_Char_Size`), and each
 *    glyph's unhinted advance is rounded to an app unit (gfxHarfBuzzShaper.cpp:1700-1702). [advances] does the same
 *    with Android's own unhinted glyph widths.
 *  - `letter-spacing` resolves to whole app units once (nsTextFrame.cpp:1959-1973, `ResolveLetterSpacing`), and goes
 *    after each cluster (nsTextFrame.cpp:4118-4143, `GetSpacingInternal`: model 0, `layout.css.letter-spacing.model`'s
 *    default outside Nightly, StaticPrefList.yaml:11183-11189). [advances] adds it so, to glyphs measured without it.
 *  - A line is cut when it ends past the content box by a single app unit (TextOverflow.cpp:539-544,
 *    `lineRect.IEnd > contentArea.IEnd`; only a box that can scroll sideways gets a device px of slack, :529-537).
 *  - The "…" takes its shaped width (TextOverflow.cpp:954-980, `Marker::SetupString` with `MakeEllipsisTextRun`), in
 *    the block's font with no letter spacing.
 *  - A text keeps each cluster whose end is at or before the content edge less the marker (nsTextFrame.cpp:7634-7689,
 *    `MeasureCharClippedText`: `nextAdvance > maxAdvance` stops it).
 *  - When no character is left before the marker, Gecko drops the marker and clips the text at its box instead
 *    (TextOverflow.cpp:602-640, the `retryEmptyLine` pass): [CLIP].
 *  - With no `text-overflow` at all, nothing is cut: the box clips the whole line ([clipEdge], [GeckoCutText.clip]).
 *
 * docs/research/vitro-gecko-text-cut.md has the device run's cases this was checked on.
 *
 * Android still draws the glyphs where it places them; only the choice of what's kept follows Gecko.
 */
internal object GeckoTextCut {
    const val ELLIPSIS = "…"

    /** [keep]'s answer for a text that fits its box: no cut. */
    const val WHOLE = Int.MAX_VALUE

    /** [keep]'s answer for a box too narrow for one character and the "…": the text, clipped, with no marker. */
    const val CLIP = -1

    /** Gecko's app units per CSS px. */
    private const val APP_UNITS_PER_CSS_PX = 60

    /** App units per device px at [density] (nsDeviceContext: `NSToIntRound(AppUnitsPerCSSPixel() / scale)`). */
    fun appUnitsPerDevPx(density: Float): Int = max(1, (APP_UNITS_PER_CSS_PX / density).roundToInt())

    /** [px] (device px) in app units, the nearest, as a fractional CSS box lands in Gecko's layout. */
    fun toAppUnits(px: Float, au: Int): Long = Math.round(px.toDouble() * au)

    /**
     * Where Gecko clips a line in a [box] device px wide box with `overflow: hidden` and no marker, in device px: the
     * box in whole app units, as its frames hold it. Gecko makes such a box a scroll container and clips what's in
     * it at the scroll port, the box inside its border (ScrollContainerFrame.cpp:566-577 `GetScrollPortMargin`,
     * :847-853 `SetScrollPort`, :4063-4065 and :4121-4125, `ClipContainingBlockDescendants` with that rect), and
     * a block whose `text-overflow` is `clip`, the initial value, gets no marker (TextOverflow.cpp:839-850,
     * `CanHaveOverflowMarkers`, and :809-814: `text-overflow` is a reset property, read off the block itself, so an
     * ellipsis on a flex container or a parent block never reaches the text's own block). The whole line is laid out
     * and drawn; the clip cuts it, through a glyph if it falls there.
     */
    fun clipEdge(box: Float, density: Float): Float {
        val au = appUnitsPerDevPx(density)
        return toAppUnits(box, au).toFloat() / au
    }

    /** The size FreeType sets for [px] (device px): 26.6 fixed point, `floor(px * 64 + 0.5) / 64`. */
    fun freetypeSize(px: Float): Float = (floor(px * 64.0 + 0.5) / 64.0).toFloat()

    /**
     * [text]'s advances in app units, one per char (0 for a char inside a cluster), as Gecko measures them with
     * [paint]'s font: at the 26.6 size, each glyph's advance rounded to an app unit, and [paint]'s letter spacing,
     * rounded to an app unit once, after each cluster ([letterSpacing]). Android spreads the spacing in float px over
     * each glyph (half before, half after) and rounds nothing: HA's card header's `-0.012em` at 24 px is -17 app units
     * a character in Gecko, -17.28 in Android's sum.
     */
    fun advances(text: CharSequence, paint: Paint, au: Int): IntArray {
        val n = text.length
        if (n == 0) return IntArray(0)
        // The glyphs alone: the spacing is added as Gecko adds it, below.
        val p = measuring(paint).apply { letterSpacing = 0f }
        val w = FloatArray(n)
        p.getTextWidths(text, 0, n, w)
        val spacing = letterSpacing(paint, au)
        return IntArray(n) {
            val glyph = floor(au * w[it].toDouble() / MEASURE_SCALE + 0.5).toInt()
            if (w[it] != 0f) glyph + spacing else glyph
        }
    }

    /**
     * [paint]'s letter spacing in app units, as Gecko resolves a computed `letter-spacing` (`NSToCoordRound`): the em
     * of the font size (not the 26.6 size FreeType draws at), rounded once.
     */
    fun letterSpacing(paint: Paint, au: Int): Int = floor(paint.letterSpacing.toDouble() * paint.textSize * au + 0.5).toInt()

    /**
     * The "…" in app units: shaped in [paint]'s font at the 26.6 size, with no letter spacing. Shaped once per font,
     * size, features and density ([MeasureKey]): every row of a card asks for the same one at every layout.
     */
    fun markerWidth(paint: Paint, au: Int): Int {
        val key = MeasureKey.of(paint, au, ELLIPSIS)
        synchronized(markers) { markers[key] }?.let { return it }
        val p = measuring(paint).apply { letterSpacing = 0f }
        val w = FloatArray(1)
        p.getTextWidths(ELLIPSIS, 0, 1, w)
        val width = floor(au * w[0].toDouble() / MEASURE_SCALE + 0.5).toInt()
        synchronized(markers) { markers[key] = width }
        return width
    }

    /** [markerWidth]'s answers, by what decides them. A dashboard has a handful of fonts and sizes. */
    private val markers = lru<MeasureKey, Int>(64)

    /**
     * [advances], kept for the last few hundred texts and paints asked: for a text that comes back again and again in
     * the same font, as a clock's digits do at every tick (00 to 59, the hours, "AM"). The same answer as [advances],
     * as an array of its own (the caller may change it).
     */
    fun cachedAdvances(text: CharSequence, paint: Paint, au: Int): IntArray {
        val key = MeasureKey.of(paint, au, text.toString())
        synchronized(advanceCache) { advanceCache[key] }?.let { return it.copyOf() }
        val adv = advances(text, paint, au)
        synchronized(advanceCache) { advanceCache[key] = adv.copyOf() }
        return adv
    }

    private val advanceCache = lru<MeasureKey, IntArray>(256)

    private fun <K, V> lru(max: Int): LinkedHashMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > max
    }

    /**
     * Whether [keep] answers [WHOLE] for a text Android measures [width] device px wide ([chars] chars, drawn with
     * [paint] at [density]) in a [box] px wide box, known without measuring the text as Gecko does: true only where
     * Gecko's sum can't reach past the box. False says nothing; [keep] then decides.
     *
     * Gecko's line is `Σ round(au · gᵢ)` app units ([advances]), each gᵢ a glyph's unhinted advance at the 26.6 size.
     * [paint] is linear and unhinted ([CSS_TEXT_FLAGS]; else no answer), so Android's own advance aᵢ is the same
     * outline's at its size, give or take the fixed point it comes in: gᵢ ≤ r · (aᵢ + [SLACK_PX_PER_CHAR]), r the
     * larger of 1 and the 26.6 size over the smallest size Android may have measured at (exact, or truncated to 1/64). Each rounding adds
     * at most half an app unit, and the box, held to its nearest app unit, loses at most half of one. With no letter
     * spacing (else no answer) nothing else is added. So the line fits when
     * `au · r · (width + n · slack) + n / 2 + 1 ≤ au · box − 1/2`, an app unit spared for float error. [width] may be
     * rounded up (a BoringLayout's width is): that only spares more.
     */
    fun surelyFits(width: Float, chars: Int, paint: Paint, box: Float, density: Float): Boolean {
        if (chars <= 0 || paint.letterSpacing != 0f || paint.textSize <= 0f) return false
        if (paint.flags and Paint.LINEAR_TEXT_FLAG == 0 || paint.hinting != Paint.HINTING_OFF) return false
        val au = appUnitsPerDevPx(density).toDouble()
        // Android may measure at the exact size, the 26.6 size or the size truncated to 1/64: the smallest of these sets r.
        val truncated = floor(paint.textSize * 64.0) / 64.0
        if (truncated <= 0.0) return false
        val r = max(1.0, freetypeSize(paint.textSize).toDouble() / minOf(paint.textSize.toDouble(), truncated))
        val most = au * r * (width + chars * SLACK_PX_PER_CHAR) + chars * 0.5 + 1.0
        return most <= au * box - 0.5
    }

    /**
     * What a glyph's advance as Android reports it may fall short of its outline's, px: FreeType's advances come in
     * 26.6 fixed point (1/64 px) and Android's are truncated to 1/256 px (#1379); twice the coarser, for margin.
     */
    private const val SLACK_PX_PER_CHAR = 1.0 / 32

    /**
     * How much of [text] GeckoView shows on one line [box] device px wide, drawn with [paint] at [density]: [WHOLE]
     * when it fits, [CLIP] when not one visible character fits before the "…", else how many chars stay before it.
     */
    fun keep(text: CharSequence, paint: Paint, box: Float, density: Float): Int {
        val au = appUnitsPerDevPx(density)
        val adv = advances(text, paint, au)
        return keep(text, adv, toAppUnits(box, au), markerWidth(paint, au))
    }

    /** [keep] on advances already in app units ([adv], one per char of [text]), the box and the marker too. */
    fun keep(text: CharSequence, adv: IntArray, box: Long, marker: Int): Int {
        var total = 0L
        for (a in adv) total += a
        if (total <= box) return WHOLE
        return keepBefore(text, adv, box - marker)
    }

    /**
     * The chars a `-webkit-line-clamp` ellipsis keeps on its line: those that end before [box] less the [marker], even
     * when the whole line fits the box, since the clamp puts its "…" after the line's last character whatever its
     * width (TextOverflow.cpp's block ellipsis, `mBlockEllipsisLine`). It never answers [CLIP] or [WHOLE]: a line with
     * no room for a character is the "…" alone (0).
     */
    fun keepForClamp(text: CharSequence, adv: IntArray, box: Long, marker: Int): Int {
        val kept = keepBefore(text, adv, box - marker)
        return if (kept == CLIP) 0 else kept
    }

    /** The chars of [text] whose clusters end at or before [limit] app units, or [CLIP] when none shows ink. */
    private fun keepBefore(text: CharSequence, adv: IntArray, limit: Long): Int {
        var end = 0
        var x = 0L
        var visible = false
        while (end < text.length) {
            // A cluster: the char with its advance and every char after it the shaper gave none (a surrogate's low
            // half, a combining mark), as GetClusterLength walks clusters.
            var next = end + 1
            while (next < text.length && adv[next] == 0 && !Character.isWhitespace(text[next])) next++
            var w = 0L
            for (i in end until next) w += adv[i]
            if (x + w > limit) break
            x += w
            for (i in end until next) if (!Character.isWhitespace(text[i])) visible = true
            end = next
        }
        return if (visible) end else CLIP
    }

    /**
     * [paint] at [MEASURE_SCALE] times the 26.6 size: Android's glyph widths come truncated to 1/256 px, which moves an
     * advance across half an app unit now and then (#1379: 222 of 280 strings exact on Android's widths), and an
     * unhinted advance scales with the size, so measuring larger and dividing gives the font's own advance.
     */
    private fun measuring(paint: Paint): TextPaint = scratch.get()!!.apply {
        // A copy of [paint] in a paint this thread keeps for it: a TextPaint copied for every text and every "…" made
        // and freed a native paint each time.
        set(paint)
        textSize = freetypeSize(paint.textSize) * MEASURE_SCALE
        // The ligatures stay as the text draws them: off under any letter spacing ([cssFontFeatures]), with or
        // without the spacing on this copy. With none, the text's own settings as they are.
        if (paint.letterSpacing != 0f) fontFeatureSettings = cssFontFeatures(paint.fontFeatureSettings, paint.letterSpacing)
    }

    private const val MEASURE_SCALE = 32f

    /** [measuring]'s paint, one a thread (the main thread, in practice). */
    private val scratch = object : ThreadLocal<TextPaint>() {
        override fun initialValue() = TextPaint()
    }

    /**
     * Everything about a paint that moves its glyphs' advances, with the density's app units and the text: what
     * [markerWidth] and [cachedAdvances] keep their answers by. Colors, shaders and the like don't count.
     */
    private data class MeasureKey(
        val text: String, val typeface: Typeface?, val textSize: Float, val letterSpacing: Float, val features: String?,
        val scaleX: Float, val flags: Int, val hinting: Int, val locales: String, val variations: String?,
        val wordSpacing: Float, val au: Int,
    ) {
        companion object {
            fun of(p: Paint, au: Int, text: String) = MeasureKey(
                text, p.typeface, p.textSize, p.letterSpacing, p.fontFeatureSettings, p.textScaleX, p.flags, p.hinting,
                if (Platform.hasLocaleList) Api24.locales(p) else p.textLocale.toString(),
                if (Platform.hasPaintFontVariations) Api26.variations(p) else null,
                if (Platform.hasPaintWordSpacing) Api29.wordSpacing(p) else 0f,
                au,
            )
        }
    }

    // Newer calls in objects of their own: Android 6's verifier never meets them in this class.
    private object Api24 {
        @android.annotation.TargetApi(24)
        fun locales(p: Paint): String = p.textLocales.toLanguageTags()
    }

    private object Api26 {
        @android.annotation.TargetApi(26)
        fun variations(p: Paint): String? = p.fontVariationSettings
    }

    private object Api29 {
        @android.annotation.TargetApi(29)
        fun wordSpacing(p: Paint): Float = p.wordSpacing
    }
}
