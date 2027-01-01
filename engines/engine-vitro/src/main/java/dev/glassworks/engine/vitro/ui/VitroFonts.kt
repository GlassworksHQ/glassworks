/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.fonts.CssFontFaces
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import java.util.Locale

/**
 * The face text draws in, picked as a browser picks it from a CSS `font-family` list: the first family that's there.
 *
 * - A family a Lovelace `type: css` resource declares with `@font-face` is a web font ([WebFonts]). While it loads,
 *   the text draws in the next family of the list, and the view draws again once it arrives (`font-display: swap`).
 * - Inter is bundled. Roboto, Noto and the generic sans-serif families are the system's sans-serif (Roboto on
 *   Android), `serif` and `monospace` the system's serif and monospace.
 * - Any other family ("Google Sans") is skipped, as a browser skips a font it can't load.
 *
 * The list is the view theme's body font ([family], from `--ha-font-family-body`, else `--primary-font-family`, else
 * HA's own `Roboto, Noto, sans-serif`), unless the card sets its own `font-family` with card-mod: then the card's
 * views are built on a [VitroFontContext] that carries it, and every text inside the card (cards stacked in it too)
 * inherits it, as text inherits `font-family` from `ha-card` in the browser. One dashboard per process, so one body
 * font at a time. Main thread.
 */
object VitroFonts {
    enum class Face { INTER, SYSTEM, SERIF, MONOSPACE, CURSIVE }

    /** HA's default `--ha-font-family-body`. */
    const val HA_DEFAULT = "Roboto, Noto, sans-serif"

    private val SYSTEM_FAMILIES = setOf(
        "roboto", "noto", "noto sans", "sans-serif", "system-ui", "-apple-system", "blinkmacsystemfont",
        "arial", "helvetica", "helvetica neue", "segoe ui", "ui-sans-serif",
    )
    private val INTER_FAMILIES = setOf("inter", "inter var", "inter variable", "inter display")
    private val SERIF_FAMILIES = setOf("serif", "ui-serif", "noto serif", "droid serif")
    /** Not Courier: no Android has it, and GeckoView draws a name the device doesn't have in the page's own font (#3993). */
    private val MONO_FAMILIES = setOf("monospace", "ui-monospace", "droid sans mono")

    /** The view theme's body font list. Set from the view's theme before its cards are built. */
    var family: String = HA_DEFAULT

    /**
     * Whether Vitro draws the bundled Inter (`Platform.hasFontBuilder`, Android 10 / API 29 and up). Below Android 10,
     * native cards fall back to system Roboto, so web islands follow the same rule and omit the bundled `@font-face`:
     * an island and the native card beside it draw the same letters, with real weights (#1474).
     */
    internal val usesBundledInter: Boolean get() = Platform.hasFontBuilder

    /** The built-in face for one family name, or null when Vitro has none by that name. */
    fun builtIn(name: String): Face? {
        val n = name.trim().trim('"', '\'').trim().lowercase(Locale.ROOT)
        return when {
            n in INTER_FAMILIES -> Face.INTER
            n in SYSTEM_FAMILIES -> Face.SYSTEM
            n in SERIF_FAMILIES -> Face.SERIF
            n in MONO_FAMILIES -> Face.MONOSPACE
            else -> null
        }
    }

    private fun genericFace(name: String): Face =
        if (name.equals("cursive", ignoreCase = true)) Face.CURSIVE else Face.SYSTEM

    /** Whether [name], unquoted, is a CSS generic keyword. */
    private fun isGenericName(name: String) = CssFontFaces.familyList(name).firstOrNull()?.generic == true

    /** The built-in face a CSS `font-family` list draws in, web fonts aside: the first family Vitro has, else sans-serif. */
    fun faceFor(fontFamily: String?): Face {
        for (name in CssFontFaces.families(fontFamily?.takeIf { it.isNotBlank() } ?: HA_DEFAULT)) builtIn(name)?.let { return it }
        return Face.SYSTEM
    }

    /** [theme]'s body font list. */
    fun familyFor(theme: ResolvedTheme): String = declaredFamily(theme) ?: HA_DEFAULT

    /** The body font list [theme] sets itself, or null when it sets none (a theme of colors only). */
    fun declaredFamily(theme: ResolvedTheme): String? =
        theme.vars["ha-font-family-body"]?.takeIf { !CssVarCalls.contains(it) && it.isNotBlank() }
            ?: theme.vars["primary-font-family"]?.takeIf { !CssVarCalls.contains(it) && it.isNotBlank() }

    /** The built-in face [theme]'s body text draws in, web fonts aside. */
    fun faceFor(theme: ResolvedTheme): Face = faceFor(familyFor(theme))

    /** The font list in force for views built on [context]: a card's own (card-mod), else the theme's body font. */
    fun familyOf(context: Context): String {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is VitroFontContext) return c.fontFamily
            c = c.baseContext
        }
        return family
    }

    /**
     * Text of CSS [weight] at [sizeSp], from [fontFamily] (a CSS list), else the list in force for [context]: the
     * first family that's there, a web font that has arrived included.
     */
    fun typeface(context: Context, weight: Int, sizeSp: Float, italic: Boolean = false, fontFamily: String? = null): Typeface {
        val list = fontFamily?.takeIf { it.isNotBlank() } ?: familyOf(context)
        val families = familiesOf(list)
        // No stylesheet declares fonts: every lookup is Absent and starts nothing, so the list alone picks the face.
        if (!WebFonts.hasSheets) {
            val face = faceOfList[list] ?: builtInFace(families).also { remember(faceOfList, list, it) }
            return builtIn(context, face, weight, sizeSp, italic)
        }
        val fallback = families.firstOrNull { it.generic }
        val generic = when (fallback?.let { it.known ?: genericFace(it.name) }) {
            Face.SERIF -> "serif"
            Face.MONOSPACE -> "monospace"
            Face.CURSIVE -> "cursive"
            else -> "sans-serif"
        }
        for (f in families) {
            // A bare generic keyword (serif) is the platform's face, never a web font of that name; a quoted one
            // ("serif") is a family like any other, and a stylesheet may declare it.
            // A browser always has a font for a generic, so the list ends there: cursive is Android's own cursive
            // family, and the generics Android has nothing for (fantasy, emoji, math, ...) its sans-serif.
            if (f.generic) return builtIn(context, f.known ?: genericFace(f.name), weight, sizeSp, italic)
            when (val web = WebFonts.lookup(f.name, weight, italic, generic, sizeSp)) {
                is WebFonts.Lookup.Ready -> return web.typeface
                // A family Vitro has draws its own face while the sheets are read, in case one declares it too.
                WebFonts.Lookup.Loading -> {
                    loadingAskCount++
                    if (f.own != null) return builtIn(context, f.own, weight, sizeSp, italic)
                }
                WebFonts.Lookup.Absent -> if (f.own != null) return builtIn(context, f.own, weight, sizeSp, italic)
            }
        }
        return builtIn(context, Face.SYSTEM, weight, sizeSp, italic)
    }

    /** Count of `WebFonts.Lookup.Loading` answers on the main thread; lets views tell if only prepared views asked. */
    internal var loadingAskCount: Long = 0L
        private set

    /**
     * One family of a list, read once: its name, whether it's a bare generic keyword, the face Vitro has by that name,
     * and that face as the family's own (none for a quoted generic name, "serif", which is a family name only).
     */
    private class ListFamily(val name: String, val generic: Boolean, val known: Face?, val own: Face?)

    /** Each `font-family` list read so far, parsed once: every text view asks for one, and the lists are few. */
    private val parsedLists = java.util.concurrent.ConcurrentHashMap<String, List<ListFamily>>()

    /** The face each list draws in while no stylesheet declares fonts ([typeface]'s loop with every lookup Absent). */
    private val faceOfList = java.util.concurrent.ConcurrentHashMap<String, Face>()

    private fun familiesOf(list: String): List<ListFamily> = parsedLists[list] ?: CssFontFaces.familyList(list).map { (name, generic) ->
        val known = builtIn(name)
        ListFamily(name, generic, known, known?.takeUnless { isGenericName(name) })
    }.also { remember(parsedLists, list, it) }

    private fun builtInFace(families: List<ListFamily>): Face {
        for (f in families) {
            if (f.generic) return f.known ?: genericFace(f.name)
            if (f.own != null) return f.own
        }
        return Face.SYSTEM
    }

    /** Keeps [value] for [list], forgetting them all past a bound (card-mod templates can make lists without end). */
    private fun <V : Any> remember(map: java.util.concurrent.ConcurrentHashMap<String, V>, list: String, value: V) {
        if (map.size >= MAX_LISTS) map.clear()
        map[list] = value
    }

    private const val MAX_LISTS = 256
    private const val MAX_BUILT_IN = 128

    private val builtInCache = android.util.LruCache<String, Typeface>(MAX_BUILT_IN)

    private inline fun cachedBuiltIn(key: String, create: () -> Typeface): Typeface = synchronized(builtInCache) {
        builtInCache.get(key) ?: create().also { builtInCache.put(key, it) }
    }

    /**
     * The faces whose only optional ligatures are "fi" and "fl" (OptionalLigaturesTest scans them): Roboto at every
     * weight, serif, monospace (none at all) and Inter. Cursive and web fonts have others ("th", "ll", …), and keep
     * the CSS rule on every text ([optionalLigaturesMatter]).
     */
    private val fiFlFaces: MutableSet<Typeface> = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap()))

    /** [face] joins no pair but "fi" and "fl" through `liga` or `clig` (the default face is Roboto). */
    fun fiFlOnly(face: Typeface?): Boolean = face == null || face === Typeface.DEFAULT || face === Typeface.DEFAULT_BOLD || face in fiFlFaces

    private fun builtIn(context: Context, face: Face, weight: Int, sizeSp: Float, italic: Boolean): Typeface =
        builtInFace(context, face, weight, sizeSp, italic).also { if (face != Face.CURSIVE) fiFlFaces += it }

    private fun builtInFace(context: Context, face: Face, weight: Int, sizeSp: Float, italic: Boolean): Typeface {
        val w = weight.coerceIn(100, 900)
        val inter = face == Face.INTER && usesBundledInter
        if (!italic) {
            return when (face) {
                Face.INTER -> if (inter) Inter.typeface(context, w, sizeSp) else system(w)
                Face.SYSTEM -> system(w)
                Face.SERIF, Face.MONOSPACE, Face.CURSIVE -> generic(face, w, false)
            }
        }
        return when (face) {
            // Inter has no italic: slanted, at the weight it's drawn at.
            Face.INTER -> if (inter) {
                cachedBuiltIn("inter-i|$w|${Inter.opticalSize(sizeSp)}") { Typeface.create(Inter.typeface(context, w, sizeSp), Typeface.ITALIC) }
            } else {
                systemItalic(w)
            }
            Face.SYSTEM -> systemItalic(w)
            Face.SERIF, Face.MONOSPACE, Face.CURSIVE -> generic(face, w, true)
        }
    }

    private fun systemItalic(w: Int): Typeface {
        val bucket = systemFaceWeight(w)
        val bold = w >= 600
        return cachedBuiltIn("sys-i|$bucket|$bold") { Typeface.create(system(bucket), if (bold) Typeface.BOLD_ITALIC else Typeface.ITALIC) }
    }

    private fun generic(face: Face, w: Int, italic: Boolean): Typeface {
        val bold = w >= 600
        return cachedBuiltIn("$face|$bold|$italic") {
            val style = when {
                bold && italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            when (face) {
                Face.SERIF -> Typeface.create(Typeface.SERIF, style).also { dev.glassworks.engine.vitro.cards.CssLineBoxSpan.registerBuiltInFace(it, monospace = false) }
                // Android's fonts.xml has a "cursive" family on every version Glassworks runs on.
                Face.CURSIVE -> Typeface.create("cursive", style)
                else -> Typeface.create(Typeface.MONOSPACE, style).also { dev.glassworks.engine.vitro.cards.CssLineBoxSpan.registerBuiltInFace(it, monospace = true) }
            }
        }
    }

    private val systemCache = java.util.concurrent.ConcurrentHashMap<Int, Typeface>()

    /**
     * The Roboto face HA's page draws a CSS [weight] in ([systemFaceWeight]): thin, light, regular, medium, bold or
     * black (family names every API level has: Android's fonts.xml aliases `sans-serif-thin` and `sans-serif-black`
     * to Roboto at 100 and 900 since Lollipop).
     */
    fun system(weight: Int): Typeface {
        val bucket = systemFaceWeight(weight)
        return systemCache.getOrPut(bucket) {
            when (bucket) {
                100 -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
                300 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                400 -> Typeface.create("sans-serif", Typeface.NORMAL)
                500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                900 -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.BOLD)
            }.also { fiFlFaces += it }
        }
    }

    /**
     * Which of Roboto's faces a CSS [weight] draws in on HA's page. HA's frontend declares Roboto at 100, 300, 400,
     * 500, 700 and 900, each `local("Roboto <Face>")` before its own woff2 (frontend 20261125.1, the `@font-face` rules
     * in its app bundle), so a weight past bold isn't bold: CSS takes the nearest face above it (Fonts 4, §5.2), Roboto
     * Black, which a panel has as `/system/fonts/Roboto-Black.ttf`. A card_mod `font-weight: bold` around Markdown's
     * `**…**` (`bolder`: 900) drew 10.3% lighter in Vitro's bold than in HA's black (census device run). Below 300 it's
     * Roboto Thin the same way. Between them the buckets are Vitro's as before (whole hundreds are CSS's exactly).
     */
    fun systemFaceWeight(weight: Int): Int = when {
        weight < 300 -> 100
        weight <= 350 -> 300
        weight < 450 -> 400
        weight < 550 -> 500
        weight <= 700 -> 700
        else -> 900
    }
}

/**
 * The context a card with its own card-mod `font-family` builds its views on: every text inside it draws in
 * [fontFamily] ([VitroFonts.familyOf]). Anything else goes to the wrapped context.
 */
class VitroFontContext(base: Context, val fontFamily: String) : ContextWrapper(base)

/**
 * The paint flags every Vitro text draws with, so it's set as HA's page sets it in GeckoView on the panel: glyphs
 * scaled to the exact size and placed at their exact (unhinted, fractional) positions, with no hinting.
 *
 * Android's default is the opposite: hinted glyphs at whole-pixel positions, and text sizes in whole pixels for the
 * hinter. That's invisible at whole-pixel sizes but not at the S1's density of 1.5, where many CSS sizes land between
 * pixels: Bubble Card's 13 px name is 19.5 px, the button card's 12.6 px state 18.9 px. Hinted, they drew up to 10%
 * heavier and 4% narrower than HA's on the same Roboto files, and every glyph's stems fell on other pixels than
 * HA's. Gecko on Android never hints and positions glyphs by subpixel, and that's what these flags ask Skia for.
 * Minikin's linear metrics also keep CSS `letter-spacing` fractional ([setCssLetterSpacing]).
 */
const val CSS_TEXT_FLAGS = Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG

/** Both halves of the run must use the same face, including its fractional advances. */
internal class ElegantRun : MetricAffectingSpan() {
    override fun updateMeasureState(p: TextPaint) { p.isElegantTextHeight = true }
    override fun updateDrawState(p: TextPaint) { p.isElegantTextHeight = true }
}

// Arabic, Indic scripts, Thai, Lao, Myanmar and Khmer have UI variants in Android's fallback list.
private fun Char.needsElegantFace(): Boolean = when (code) {
    in 0x0600..0x06ff, in 0x0750..0x077f, in 0x0870..0x0eff, in 0x1000..0x109f,
    in 0x1780..0x17ff, in 0xa9e0..0xa9ff, in 0xaa60..0xaa7f, in 0xfb50..0xfdff, in 0xfe70..0xfefc -> true
    else -> false
}

internal fun CharSequence.needsElegantFace(start: Int = 0, end: Int = length): Boolean {
    for (i in start until end) if (this[i].needsElegantFace()) return true
    return false
}

/**
 * Android substitutes fixed metrics for an elegant run, even inside an Inter or web-font label. Use the
 * layout's original paint for the line box. A smaller unit fits in that box (#3188).
 * A taller inline run or an explicit CSS line height still sizes the line.
 */
private object PrimaryLineMetrics : LineHeightSpan.WithDensity {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) = Unit

    override fun chooseHeight(
        text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt, paint: TextPaint,
    ) {
        if (text !is Spanned || text.getSpans(start, end, ElegantRun::class.java).isEmpty()) return
        if (text.getSpans(start, end, MetricAffectingSpan::class.java).any { it.sizesLine() } &&
            text.hasTallerRun(start, end, paint, paint.fontMetricsInt)
        ) return
        paint.getFontMetricsInt(fm)
    }
}

/** A visual bidi cut rebuilds the visible prefix. Shape its script runs again at their new positions. */
internal fun Spannable.applyElegantRuns() {
    getSpans(0, length, ElegantRun::class.java).forEach { removeSpan(it) }
    if (!needsElegantFace()) return
    var i = 0
    while (i < length) {
        if (!this[i].needsElegantFace()) {
            i++
            continue
        }
        val start = i++
        while (i < length && (this[i].needsElegantFace() || this[i] == '\u200c' || this[i] == '\u200d')) i++
        setSpan(ElegantRun(), start, i, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    // Android orders higher priorities first. Any explicit CSS line box applied later wins.
    if (getSpans(0, length, LineHeightSpan::class.java).isEmpty()) {
        setSpan(PrimaryLineMetrics, 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_PRIORITY)
    }
}

/** Style the editor's live buffer after each edit. Returning a replacement from a filter loses IME spans. */
private object EditorFallback : TextWatcher {
    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit

    override fun afterTextChanged(s: Editable) {
        // A replacement may split or extend a run, or leave just Latin text. Keep all spans owned by the editor.
        s.removeSpan(PrimaryLineMetrics)
        s.applyElegantRuns()
    }
}

private val elegantFallback = InputFilter { source, start, end, _, _, _ ->
    if (!source.needsElegantFace(start, end)) return@InputFilter null
    SpannableString(source.subSequence(start, end)).apply { applyElegantRuns() }
}

/** Text drawn as a browser draws it ([CSS_TEXT_FLAGS], no hinting). Idempotent. */
fun TextView.setCssText() {
    if (paint.hinting != Paint.HINTING_OFF) paint.hinting = Paint.HINTING_OFF
    if (paintFlags and CSS_TEXT_FLAGS != CSS_TEXT_FLAGS) paintFlags = paintFlags or CSS_TEXT_FLAGS
    if (this is EditText || onCheckIsTextEditor()) {
        if (getTag(R.id.vitro_editor_fallback) === EditorFallback) return
        setTag(R.id.vitro_editor_fallback, EditorFallback)
        addTextChangedListener(EditorFallback)
        val current = text
        if (current is Editable) EditorFallback.afterTextChanged(current)
        else if (current.needsElegantFace()) text = current
    } else if (elegantFallback !in filters) {
        filters += elegantFallback
        val current = text
        if (current.needsElegantFace()) text = current
    }
}

/** Canvas text shapes and draws with the same fallback. Read line metrics with [primaryMetrics]. */
fun Paint.setCssText() {
    setCssFlags()
    isElegantTextHeight = true
}

private fun Paint.setCssFlags() {
    hinting = Paint.HINTING_OFF
    flags = flags or CSS_TEXT_FLAGS
}

/** The primary face's metrics before Android substitutes its fixed elegant metrics. */
internal fun Paint.primaryMetrics(out: Paint.FontMetrics = Paint.FontMetrics(), scratch: Paint? = null): Paint.FontMetrics {
    val primary = if (isElegantTextHeight) (scratch ?: Paint()).apply {
        set(this@primaryMetrics)
        isElegantTextHeight = false
    } else this
    primary.getFontMetrics(out)
    return out
}

/**
 * The typeface of Vitro's text, set as [TextView.setTypeface] sets it, with the text drawn as a browser draws it
 * ([setCssText]). Every text Vitro shows takes its face through this, so none is left hinted.
 */
var TextView.cssTypeface: Typeface?
    get() = typeface
    set(value) {
        setCssText()
        // A view that deliberately sets its own face (e.g. YAML) leaves the page family.
        if (getTag(R.id.vitro_page_font) != null) setTag(R.id.vitro_page_font, null)
        typeface = value
        // Whether the text's ligatures matter depends on the face ([optionalLigaturesMatter]).
        (this as? PicksLigatures)?.ligatureRule?.pick()
    }

/** [TextView.cssTypeface] for a paint that draws or measures text on a canvas. */
var Paint.cssTypeface: Typeface?
    get() = typeface
    set(value) {
        setCssText()
        typeface = value
    }

/**
 * CSS `letter-spacing`, as a fraction of the font size ([em]), kept fractional as a browser keeps it.
 *
 * Minikin on Android 10 (the S1's) rounds letter spacing to a whole pixel unless the paint is linear
 * ([Paint.LINEAR_TEXT_FLAG]): HA's `letter-spacing: 0.1px` on a 14 px name (0.15 px on the S1) becomes 0, and
 * `0.4px` on a 12 px state line (0.6 px) becomes 1. The name then measures narrower than HA's and its ellipsis falls a
 * character later, while the state line measures wider and cuts a character earlier. Vitro's text is linear whatever
 * its spacing ([CSS_TEXT_FLAGS]), which keeps the spacing as given.
 *
 * Any spacing but zero also turns the font's optional ligatures off ([cssFontFeatures]), as Gecko does. Set a text's
 * own `fontFeatureSettings` (a `tnum`) before its spacing: assigning them after drops what the spacing turned off.
 *
 * A length over a text of 0 px is no number, and nothing to space.
 */
fun TextView.setCssLetterSpacing(spacing: Float) {
    val em = if (spacing.isFinite()) spacing else 0f
    setCssText()
    letterSpacing = em
    val own = cssOwnFeatures(fontFeatureSettings)
    if (em == 0f && (this as? PicksLigatures)?.ligatureRule?.apart == true) return cssNoOptionalLigatures()
    cssLigatures(own, cssFontFeatures(own, em))
}

/**
 * Optional ligatures off ([NO_OPTIONAL_LIGATURES]) where they could join a pair in this text, as a text that isn't
 * spaced but is set like one that is (a glance card's lines): [cssFontFeatures] with no spacing to go by. GeckoView sets
 * every text so (#3509). Vitro does it where a line breaks by it: every text that wraps as CSS does (`cssWrap`,
 * [GeckoWrapText]). A one-line label is a px or two narrower than there, and only its "…" can stand elsewhere.
 */
fun TextView.cssNoOptionalLigatures() {
    val own = cssOwnFeatures(fontFeatureSettings)
    cssLigatures(own, if (own == null) NO_OPTIONAL_LIGATURES else "$NO_OPTIONAL_LIGATURES, $own")
    (this as? PicksLigatures)?.ligatureRule?.apart = true
}

/**
 * The text's [own] font features, or [off] (its optional ligatures off too). A text view that [PicksLigatures] (every
 * [GeckoCutText]: a cut label, a tile's, a glance line; a CSS block of text) takes [off] only while turning them off can
 * change how its text looks
 * ([optionalLigaturesMatter]), and picks again on every new text: Android 10's minikin keeps no shaped text in its cache
 * for a paint with any feature settings, so a text measured and drawn under them is shaped again every time (S1 heavy,
 * 2026-12-03: about 190 ms of the view's open, on HA's `letter-spacing: 0.1px` names). Any other text view takes [off]
 * as it is. A TextWatcher can't do it for them: a text view with one keeps its text editable and lays it out
 * dynamically, which doesn't ellipsize.
 */
private fun TextView.cssLigatures(own: String?, off: String?) {
    if (this is PicksLigatures) {
        (ligatureRule ?: CssLigatureRule(this).also { ligatureRule = it }).set(own, off)
        return
    }
    // TextView compares the settings by reference, and lays the text out again on any new string.
    if (off != fontFeatureSettings) fontFeatureSettings = off
}

/**
 * A text view that picks its optional ligatures by its text ([cssLigatures]): it holds a [CssLigatureRule] once one is
 * set, and calls [CssLigatureRule.pick] from its `onTextChanged` (null while TextView's constructor sets its text).
 */
interface PicksLigatures {
    var ligatureRule: CssLigatureRule?
}

/** A plain text that can wrap as CSS does (`cssWrap`), its ligatures picked by its text. */
internal open class CssWrapText(context: Context) : CastingText(context), PicksLigatures {
    override var ligatureRule: CssLigatureRule? = null

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // (TextView's constructor sets its text before [ligatureRule] exists.)
        ligatureRule?.pick(text)
    }
}

/** A text's [own] font features and the ones with its optional ligatures off, for [PicksLigatures]. */
class CssLigatureRule(private val view: TextView) {
    private var own: String? = null
    private var off: String? = null

    /** Its letters stay apart with no spacing too ([cssNoOptionalLigatures]). */
    internal var apart = false

    fun set(own: String?, off: String?) {
        this.own = own
        this.off = off
        pick()
    }

    /** The features for [text] ([optionalLigaturesMatter]); a change lays the text out again, as TextView does. */
    fun pick(text: CharSequence? = (view as? GeckoWrapText)?.wholeText ?: view.text) {
        val want = if (off != own && optionalLigaturesMatter(text, view.typeface)) off else own
        // TextView compares the settings by reference, and lays the text out again on any new string.
        if (want != view.fontFeatureSettings) view.fontFeatureSettings = want
    }
}

/**
 * Whether turning optional ligatures off can change how [text] looks in [face]: in a face whose only ones are "fi" and
 * "fl" ([VitroFonts.fiFlOnly]), only a text that has one; in any other face (cursive, a web font), any text.
 */
fun optionalLigaturesMatter(text: CharSequence?, face: Typeface?): Boolean {
    if (text.isNullOrEmpty()) return false
    if (!VitroFonts.fiFlOnly(face)) return true
    for (i in 0 until text.length - 1) {
        if (text[i] == 'f') {
            val next = text[i + 1]
            if (next == 'i' || next == 'l') return true
        }
    }
    return false
}

/** A text's own font features, without the optional ligatures [cssFontFeatures] or [cssNoOptionalLigatures] put ahead of them. */
private fun cssOwnFeatures(settings: String?): String? =
    settings?.removePrefix(NO_OPTIONAL_LIGATURES)?.removePrefix(",")?.trim()?.takeIf { it.isNotEmpty() }

/** [TextView.setCssLetterSpacing] for text drawn straight on a canvas. */
fun Paint.setCssLetterSpacing(spacing: Float) {
    val em = if (spacing.isFinite()) spacing else 0f
    setCssFlags()
    letterSpacing = em
    val features = cssFontFeatures(fontFeatureSettings, em)
    if (features != fontFeatureSettings) fontFeatureSettings = features
}

/** The font features [cssFontFeatures] puts ahead of a text's own while its letter spacing isn't zero. */
const val NO_OPTIONAL_LIGATURES = "'liga' 0, 'clig' 0"

/**
 * A text's font feature [settings] for a CSS letter spacing of [em]: with any spacing but zero, its optional
 * ligatures off ([NO_OPTIONAL_LIGATURES]) ahead of the text's own settings, which still win where they name the same
 * feature; with none, the text's own settings alone.
 *
 * Gecko turns `liga` and `clig` off whenever `letter-spacing` isn't zero, however small (gfxFont.cpp,
 * `disableOptionalLigatures`), as CSS Text asks. Minikin turns them off only past 0.03 em (Android 10's
 * LayoutCore.cpp), so HA's `letter-spacing: 0.1px` on a 16 px heading title (0.006 em), on a tile's or Mushroom's
 * 14 px name and the card header's -0.012em all kept Roboto's "ffi": "Office" drew 1.3 CSS px narrower in Vitro than
 * HA's 43.5 px, its "fi" 0.6 px narrower. HA's text without spacing isn't ligated in GeckoView either, though Firefox and
 * Chromium on a desktop do it (#3509): [cssNoOptionalLigatures].
 */
fun cssFontFeatures(settings: String?, em: Float): String? {
    val own = cssOwnFeatures(settings)
    return when {
        em == 0f -> own
        own == null -> NO_OPTIONAL_LIGATURES
        else -> "$NO_OPTIONAL_LIGATURES, $own"
    }
}
