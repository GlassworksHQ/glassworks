/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.theme.EdgeInsetsDp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One row of CSS flexbox (css-flexbox-1 §9.7, "Resolving Flexible Lengths"): each item's main size from its
 * `flex-basis`, `flex-grow`, `flex-shrink`, `min-width` and `max-width`, and where `justify-content` and `auto`
 * margins put it. mini-media-player lays its card out with nothing else, so its boxes come from here, in CSS px.
 */
internal object CssFlexRow {
    class Item(
        val basis: Float,
        val grow: Float = 0f,
        val shrink: Float = 1f,
        val min: Float = 0f,
        val max: Float = Float.POSITIVE_INFINITY,
        val marginStart: Float = 0f,
        val marginEnd: Float = 0f,
        /** `margin-left: auto`: takes the free space before it. */
        val autoStart: Boolean = false,
    ) {
        fun clamp(v: Float) = max(min, min(max, v))
        val hypothetical: Float get() = clamp(basis)
    }

    /** The main sizes of [items] in a [container] that wide. */
    fun sizes(container: Float, items: List<Item>): FloatArray {
        val n = items.size
        val target = FloatArray(n) { items[it].hypothetical }
        if (n == 0) return target
        val outer = items.sumOf { (it.hypothetical + it.marginStart + it.marginEnd).toDouble() }.toFloat()
        val growing = outer < container
        val frozen = BooleanArray(n) { i ->
            val it = items[i]
            if (growing) it.grow == 0f || it.basis > it.hypothetical else it.shrink == 0f || it.basis < it.hypothetical
        }
        repeat(n + 1) {
            if (frozen.all { it }) return target
            var free = container
            var factors = 0f
            for (i in 0 until n) {
                val it = items[i]
                free -= it.marginStart + it.marginEnd + if (frozen[i]) target[i] else it.basis
                if (!frozen[i]) factors += if (growing) it.grow else it.shrink
            }
            if (factors < 1f) {
                val scaled = (container - items.indices.sumOf { i -> (items[i].marginStart + items[i].marginEnd + if (frozen[i]) target[i] else items[i].basis).toDouble() }.toFloat()) * factors
                if (abs(scaled) < abs(free)) free = scaled
            }
            var scaledSum = 0f
            for (i in 0 until n) if (!frozen[i]) scaledSum += items[i].shrink * items[i].basis
            var violation = 0f
            val delta = FloatArray(n)
            for (i in 0 until n) {
                if (frozen[i]) continue
                val it = items[i]
                val raw = when {
                    free == 0f -> it.basis
                    growing -> it.basis + if (factors > 0f) free * it.grow / factors else 0f
                    else -> it.basis + if (scaledSum > 0f) free * it.shrink * it.basis / scaledSum else 0f
                }
                val c = it.clamp(raw)
                delta[i] = c - raw
                violation += delta[i]
                target[i] = c
            }
            for (i in 0 until n) {
                if (frozen[i]) continue
                when {
                    violation == 0f -> frozen[i] = true
                    violation > 0f && delta[i] > 0f -> frozen[i] = true
                    violation < 0f && delta[i] < 0f -> frozen[i] = true
                }
            }
        }
        return target
    }

    /**
     * Where each item starts in a [container] that wide, its sizes [sizes]: free space goes to `auto` margins first,
     * then as [justify] says (`flex-start`, `flex-end`, `center`, `space-between`). Negative free space (an overflow)
     * moves `flex-end` and `center` items back past the start, as a browser does.
     */
    fun positions(container: Float, items: List<Item>, sizes: FloatArray, justify: String): FloatArray {
        val n = items.size
        val used = (0 until n).sumOf { (sizes[it] + items[it].marginStart + items[it].marginEnd).toDouble() }.toFloat()
        var free = container - used
        val autos = items.count { it.autoStart }
        val autoShare = if (free > 0f && autos > 0) free / autos else 0f
        if (autos > 0 && free > 0f) free = 0f
        var x = when (justify) {
            "flex-end" -> free
            "center" -> free / 2f
            else -> 0f
        }
        val gap = if (justify == "space-between" && n > 1 && free > 0f) free / (n - 1) else 0f
        val out = FloatArray(n)
        for (i in 0 until n) {
            val it = items[i]
            if (it.autoStart) x += autoShare
            x += it.marginStart
            out[i] = x
            x += sizes[i] + it.marginEnd + gap
        }
        return out
    }
}

/** A box in CSS px, relative to the card's outer edge. */
internal data class MmpBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
}

/**
 * The controls of a `mmp-media-controls` (mediaControls.js) in the order the card draws them, each a [kind] the view
 * makes a button (or the slider, or the volume level) for.
 */
internal enum class MmpControl { MUTE, SLIDER, VOL_DOWN, VOL_UP, LEVEL, SHUFFLE, REPEAT, PREV, REWIND, PLAY, PAUSE, PLAY_PAUSE, STOP, FAST_FORWARD, NEXT }

/** What the powerstrip (powerstrip.js) holds, in order. */
internal enum class MmpStrip { LABEL, IDLE_PLAY, CONTROLS, SOURCE, GROUP, POWER }

/**
 * mini-media-player 1.16.12's boxes for one card width, from its stylesheets (style.ts, sharedStyle.ts, and each
 * component's own) as a browser lays them out: every flex row through [CssFlexRow]. All in CSS px.
 */
internal class MmpLayout(
    /** The `--mmp-unit`: 40 px times the card's scale. */
    private val unit: Float,
    /** The ha-card's border width (1 px; 0 for `group`). */
    private val border: Float,
    private val group: Boolean,
    /** Text widths and heights the view measures. */
    private val text: Text,
    /** ha-card's padding surrounds .mmp-player. The absolute background and progress still cover it. */
    private val outer: EdgeInsetsDp? = null,
) {
    interface Text {
        /** The name's one-line width. */
        fun nameWidth(): Float
        /** The media line's one-line width (its max-content). */
        fun mediaWidth(): Float
        /** The media line's height laid out [width] wide ([short]: one line, cut at half a unit). */
        fun mediaHeight(width: Float, short: Boolean): Float
        fun labelWidth(): Float
        fun levelWidth(): Float
        fun sourceWidth(): Float
        /** How tall what's under the controls is in [width] (shortcuts, text field, speaker list: [MmpAddsView]). */
        fun moreHeight(width: Float): Float = 0f
    }

    /** The font size (`calc(var(--mmp-unit) * 0.35)`) and its line height (HA's 1.6). */
    val fontSize: Float get() = unit * 0.35f
    val lineHeight: Float get() = fontSize * 1.6f

    /** The header's info: which of the icon, name and media line show, and how the media line is cut. */
    class Header(
        val showIcon: Boolean,
        val showName: Boolean,
        val showInfo: Boolean,
        val short: Boolean,
        /** The idle view's dim media line (`.mmp-player__core[inactive]`): at most 200 px wide. */
        val inactiveCore: Boolean,
    )

    /** The powerstrip's children, the controls it holds (one of the volume or media groups) and its source menu's kind. */
    class Strip(
        val items: List<MmpStrip>,
        val controls: Controls?,
        val sourceIcon: Boolean,
        /** `source: full`: the source menu as wide as its name. */
        val sourceFull: Boolean = false,
    )

    class Input(
        val width: Float,
        val header: Header,
        val stripSpec: Strip,
        /** The controls under the header (`.mmp-player__adds`), null without. */
        val adds: Controls?,
        /** `.mmp-player`'s padding: top, right, bottom, left. */
        val padding: FloatArray,
        /** `ha-card:before`'s padding-top as a share of the card's content width (full-cover art), 0 without. */
        val coverRatio: Float,
        val responsive: Boolean,
        val flow: Boolean,
        val rtl: Boolean = false,
    ) {
        val showIcon: Boolean get() = header.showIcon
        val showName: Boolean get() = header.showName
        val showInfo: Boolean get() = header.showInfo
        val short: Boolean get() = header.short
        val inactiveCore: Boolean get() = header.inactiveCore
        val strip: List<MmpStrip> get() = stripSpec.items
        val stripControls: Controls? get() = stripSpec.controls
        val sourceIcon: Boolean get() = stripSpec.sourceIcon
        val sourceFull: Boolean get() = stripSpec.sourceFull

        /** The same card at [w] CSS px. */
        fun at(w: Float) = Input(w, header, stripSpec, adds, padding, coverRatio, responsive, flow, rtl)
    }

    /** One `mmp-media-controls`: its groups ([volume], shuffle, repeat, [media]) and whether it lays its buttons out wide. */
    class Controls(
        val volume: List<MmpControl>,
        val stateless: Boolean,
        val shuffle: Boolean,
        val repeat: Boolean,
        val media: List<MmpControl>,
        /** `[flow]` on the media group (`config.flow || break`): its buttons spread out. */
        val flow: Boolean,
    )

    class Result(
        val height: Float,
        val icon: MmpBox?,
        val info: MmpBox?,
        val name: MmpBox?,
        val media: MmpBox?,
        val strip: List<Pair<MmpStrip, MmpBox>>,
        val controls: List<Pair<MmpControl, MmpBox>>,
        /** `.mmp-player`'s box (the full-cover gradient's). */
        val player: MmpBox,
        /** What's under the controls ([Text.moreHeight]). */
        val more: MmpBox,
    )

    private val button = 48f
    private val buttonMin get() = unit
    /** Width of an unshrunk `ha-icon-button` (`min-width: var(--mmp-unit)` over HA's 48 px inner button). */
    private val buttonWidth get() = max(button, buttonMin)
    /** Height of `ha-icon-button`: 48 px until the card's line strut (at `font-size: 0.35 * unit`) exceeds HA's 28.67 px button baseline (#3371). */
    val buttonHeight: Float get() = buttonHeight(unit)

    private fun buttonItem(min: Float = buttonMin) = CssFlexRow.Item(basis = button, shrink = 1f, min = min)

    /** A group's min-content width, as a flex container's (the sum of its items' contributions). */
    private fun volumeMin(c: Controls): Float = c.volume.sumOf { k ->
        when (k) {
            MmpControl.SLIDER -> 100.0
            MmpControl.LEVEL -> text.levelWidth().toDouble()
            else -> max(button, buttonMin).toDouble()
        }
    }.toFloat()

    private fun mediaMin(c: Controls): Float = c.media.size * max(button, buttonMin)

    /** An `mmp-media-controls`' min-content: every group it holds, shuffle and repeat included (a button each). */
    private fun controlsMin(c: Controls): Float =
        (if (c.volume.isNotEmpty()) volumeMin(c) else 0f) + (if (c.shuffle) max(button, buttonMin) else 0f) +
            (if (c.repeat) max(button, buttonMin) else 0f) + (if (c.media.isNotEmpty()) mediaMin(c) else 0f)

    /**
     * Lays out a `mmp-media-controls` [w] wide at [x], [y]: its groups in one row (or wrapped, [wrap]), each 48 px tall,
     * into [out]; the height it takes.
     */
    private fun controls(c: Controls, x: Float, y: Float, w: Float, wrap: Boolean, justify: String, rtl: Boolean, out: MutableList<Pair<MmpControl, MmpBox>>): Float {
        // mediaControls.js styles: `.flex { flex: 1; justify-content: space-between }`, the volume group `flex: 100`,
        // shuffle and repeat `flex: 3; flex-shrink: 200`, the media group `margin-left: auto`.
        class G(val kind: String, val item: CssFlexRow.Item)
        val groups = ArrayList<G>()
        if (c.volume.isNotEmpty()) groups += G("volume", CssFlexRow.Item(0f, grow = 100f, shrink = 1f, min = volumeMin(c)))
        if (c.shuffle) groups += G("shuffle", CssFlexRow.Item(0f, grow = 3f, shrink = 200f, min = max(button, buttonMin)))
        if (c.repeat) groups += G("repeat", CssFlexRow.Item(0f, grow = 3f, shrink = 200f, min = max(button, buttonMin)))
        if (c.media.isNotEmpty()) groups += G("media", CssFlexRow.Item(0f, grow = 1f, shrink = 1f, min = mediaMin(c), autoStart = true))
        if (groups.isEmpty()) return 0f
        val lines = ArrayList<List<G>>()
        if (wrap) {
            var line = ArrayList<G>()
            var used = 0f
            for (g in groups) {
                val s = g.item.hypothetical
                if (line.isNotEmpty() && used + s > w) { lines += line; line = ArrayList(); used = 0f }
                line += g; used += s
            }
            if (line.isNotEmpty()) lines += line
        } else lines += groups
        var top = y
        for (line in lines) {
            val items = line.map { it.item }
            val sizes = CssFlexRow.sizes(w, items)
            val pos = CssFlexRow.positions(w, items, sizes, justify)
            for ((i, g) in line.withIndex()) {
                val gx = x + pos[i]
                val gw = sizes[i]
                when (g.kind) {
                    "volume" -> volume(c, gx, top, gw, rtl, out)
                    "shuffle" -> out += MmpControl.SHUFFLE to MmpBox(gx + (gw - buttonWidth) / 2f, top, buttonWidth, buttonHeight)
                    "repeat" -> out += MmpControl.REPEAT to MmpBox(gx + (gw - buttonWidth) / 2f, top, buttonWidth, buttonHeight)
                    "media" -> {
                        val bi = c.media.map { buttonItem() }
                        val bs = CssFlexRow.sizes(gw, bi)
                        // `.mmp-media-controls__media { justify-content: inherit }`, or space-between with [flow].
                        val bp = CssFlexRow.positions(gw, bi, bs, if (c.flow) "space-between" else justify)
                        c.media.forEachIndexed { k, kind -> out += kind to MmpBox(gx + bp[k], top, bs[k], buttonHeight) }
                    }
                }
            }
            top += buttonHeight
        }
        return top - y
    }

    private fun volume(c: Controls, x: Float, y: Float, w: Float, rtl: Boolean, out: MutableList<Pair<MmpControl, MmpBox>>) {
        // `.mmp-media-controls__volume > ha-icon-button { flex-shrink: 0 }`; `ha-slider { width: 100%; min-width: 100px }`.
        val items = c.volume.map { k ->
            when (k) {
                MmpControl.SLIDER -> CssFlexRow.Item(basis = w, shrink = 1f, min = 100f)
                MmpControl.LEVEL -> text.levelWidth().let { CssFlexRow.Item(basis = it, shrink = 1f, min = it) }
                else -> CssFlexRow.Item(basis = button, shrink = 0f, min = buttonMin)
            }
        }
        val sizes = CssFlexRow.sizes(w, items)
        // mediaControls.js:305-307: `.--buttons { justify-content: left }` is physical; `.flip()` maps flex-end to left.
        val volJustify = if (!c.stateless) "space-between" else if (rtl) "flex-end" else "flex-start"
        val pos = CssFlexRow.positions(w, items, sizes, volJustify)
        c.volume.forEachIndexed { i, k ->
            val h = when (k) {
                MmpControl.SLIDER -> 4f
                MmpControl.LEVEL -> lineHeight
                else -> buttonHeight
            }
            out += k to MmpBox(x + pos[i], y + (buttonHeight - h) / 2f, sizes[i], h)
        }
    }

    fun layout(i: Input): Result {
        val leftPad = outer?.left ?: 0f
        val rightPad = outer?.right ?: 0f
        val above = outer?.top ?: 0f
        val contentW = (i.width - 2 * border - leftPad - rightPad).coerceAtLeast(0f)
        val pad = i.padding
        val left = border + pad[3] + if (i.rtl) rightPad else leftPad
        val innerW = contentW - pad[1] - pad[3]
        val controls = ArrayList<Pair<MmpControl, MmpBox>>()

        // ---- the core row (`.mmp-player__core`, a flex row): the icon, the info, the powerstrip.
        // style.ts:262-265, 293-296: under `--rtl`, the icon drops its end margin (`margin-right: auto`) and the info
        // takes `margin-right: unit / 5` (8 px instead of LTR's 8 + 8 = 16 px gap).
        val iconItem = CssFlexRow.Item(basis = unit, shrink = 1f, min = unit, marginEnd = if (i.rtl) 0f else unit / 5f)
        val nameW = if (i.showName) text.nameWidth() else 0f
        val mediaW = if (i.showInfo) text.mediaWidth().let { if (i.inactiveCore) min(it, 200f) else it } else 0f
        // `.entity__info` is `overflow: hidden`, so it shrinks to nothing; its basis is its widest line.
        val infoItem = CssFlexRow.Item(basis = max(nameW, mediaW), shrink = 1f, min = 0f, marginStart = if (i.rtl) unit / 5f else 8f)
        // `mmp-powerstrip { flex: 1; max-width: 100% }`: its automatic minimum (its children's min-content) is clamped
        // by that maximum, so a narrow card's controls spill past the row rather than widen it.
        val stripItem = CssFlexRow.Item(basis = 0f, grow = 1f, shrink = 1f, min = min(stripMinWidth(i), innerW), max = innerW, autoStart = true)
        val coreItems = ArrayList<CssFlexRow.Item>()
        if (i.showIcon) coreItems += iconItem
        val hasInfo = !i.flow
        if (hasInfo) coreItems += infoItem
        coreItems += stripItem
        val coreSizes = CssFlexRow.sizes(innerW, coreItems)
        val corePos = CssFlexRow.positions(innerW, coreItems, coreSizes, "flex-start")
        var k = 0
        val iconX = if (i.showIcon) left + corePos[k++] else null
        val infoX = if (hasInfo) left + corePos[k] else null
        val infoW = if (hasInfo) coreSizes[k++] else 0f
        val stripX = left + corePos[k]
        val stripW = coreSizes[k]

        // The info's height: the name's line (half a unit) and the media line as it wraps.
        val nameH = if (i.showName) unit / 2f else 0f
        val mediaShown = i.showInfo
        val mediaH = if (mediaShown) {
            val w = if (i.inactiveCore) min(infoW, 200f) else infoW
            min(text.mediaHeight(w, i.short), if (i.short) unit / 2f else fontSize * 6f)
        } else 0f
        val infoH = nameH + mediaH
        // The powerstrip's tallest child: a button (48), the label's line, or the source button.
        val stripH = i.strip.maxOfOrNull { s -> stripHeight(s) } ?: 0f
        val iconH = if (i.showIcon) unit else 0f
        val coreH = max(iconH, max(if (hasInfo) infoH else 0f, stripH))
        val top = border + pad[0]

        // ---- the powerstrip's children, centered on the row (`align-items: center`).
        val strip = ArrayList<Pair<MmpStrip, MmpBox>>()
        if (i.strip.isNotEmpty()) {
            val items = i.strip.map { s -> stripItem(s, i, stripW) }
            val sizes = CssFlexRow.sizes(stripW, items)
            val pos = CssFlexRow.positions(stripW, items, sizes, if (i.flow) "space-between" else "flex-end")
            i.strip.forEachIndexed { n, s ->
                val h = stripHeight(s)
                val box = MmpBox(stripX + pos[n], top + (coreH - h) / 2f, sizes[n], h)
                strip += s to box
                val sc = i.stripControls
                if (s == MmpStrip.CONTROLS && sc != null) {
                    // In the powerstrip: `max-width: calc(var(--mmp-unit) * 5); justify-content: flex-end`, no wrap.
                    controls(sc, box.x, top + (coreH - buttonHeight) / 2f, box.w, wrap = false, justify = "flex-end", rtl = i.rtl, out = controls)
                }
            }
        }

        // ---- the adds: the controls under the header, indented by 1.2 units unless the card is narrow.
        val addsX = left + if (i.responsive) 0f else unit * 1.2f
        val addsW = innerW - if (i.responsive) 0f else unit * 1.2f
        val addsH = i.adds?.let { controls(it, addsX, top + coreH, addsW, wrap = true, justify = "space-between", rtl = i.rtl, out = controls) } ?: 0f

        val moreH = text.moreHeight(addsW)
        val playerH = pad[0] + coreH + addsH + moreH + pad[2]
        val coverH = contentW * i.coverRatio
        val contentH = max(playerH, coverH)
        val playerY = border + above + contentH - playerH
        // A full-cover card puts the player at its bottom: move what was laid out from the top down to it.
        val dy = playerY - border
        fun MmpBox.down() = if (dy == 0f) this else copy(y = y + dy)
        // style.ts:262-265, 293-296, 386-389, 409-411, 418-420: `--rtl` mirrors every horizontal flex box and auto margin.
        fun MmpBox.flip() = if (i.rtl) copy(x = i.width - x - w) else this
        val nameBox = if (hasInfo && i.showName) MmpBox(infoX!!, top + (coreH - infoH) / 2f, infoW, nameH).down().flip() else null
        val mediaBox = if (hasInfo && mediaShown) MmpBox(infoX!!, top + (coreH - infoH) / 2f + nameH, if (i.inactiveCore) min(infoW, 200f) else infoW, mediaH).down().flip() else null
        return Result(
            height = contentH + 2 * border + above + (outer?.bottom ?: 0f),
            icon = iconX?.let { MmpBox(it, top, unit, unit).down().flip() },
            info = if (hasInfo) MmpBox(infoX!!, top, infoW, coreH).down().flip() else null,
            name = nameBox,
            media = mediaBox,
            strip = strip.map { it.first to it.second.down().flip() },
            controls = controls.map { it.first to it.second.down().flip() },
            player = MmpBox(border + leftPad, playerY, contentW, playerH),
            more = MmpBox(addsX, top + coreH + addsH, addsW, moreH).down().flip(),
        )
    }

    private fun stripItem(s: MmpStrip, i: Input, stripW: Float): CssFlexRow.Item = when (s) {
        // `.label { margin: 0 8px }`, one line cut with an ellipsis.
        MmpStrip.LABEL -> CssFlexRow.Item(basis = text.labelWidth(), shrink = 1f, min = 0f, marginStart = 8f, marginEnd = 8f)
        // `mmp-media-controls { max-width: calc(var(--mmp-unit) * 5) }` (none with `flow`), `width: 100%`.
        MmpStrip.CONTROLS -> {
            val c = i.stripControls!!
            val mx = if (i.flow) Float.POSITIVE_INFINITY else unit * 5f
            // Its automatic minimum is its content's, clamped by its `width: 100%` and its maximum.
            val mn = minOf(mx, stripW, controlsMin(c))
            CssFlexRow.Item(basis = stripW, shrink = 1f, min = mn, max = mx)
        }
        // `mmp-source-menu { min-width: 0; max-width: 120px; flex: 0 1 auto }` (no maximum with `source: full`): the
        // chevron's 48 px button, or the source's name and the chevron in an `mmp-button`.
        MmpStrip.SOURCE -> CssFlexRow.Item(basis = if (i.sourceIcon) buttonWidth else text.sourceWidth(), shrink = 1f, min = 0f, max = if (i.sourceFull) Float.POSITIVE_INFINITY else 120f)
        else -> buttonItem()
    }

    /** A powerstrip child's height: the label's line, the source menu's unit (dropdown.js `.icon`), a button. */
    private fun stripHeight(s: MmpStrip): Float = when (s) {
        MmpStrip.LABEL -> lineHeight
        MmpStrip.SOURCE -> unit
        else -> buttonHeight
    }

    /** The powerstrip's min-content width: what keeps it from shrinking below its children. */
    private fun stripMinWidth(i: Input): Float = i.strip.sumOf { s ->
        when (s) {
            MmpStrip.LABEL -> (text.labelWidth() + 16f).toDouble()
            MmpStrip.CONTROLS -> i.stripControls!!.let { c -> min(if (i.flow) Float.POSITIVE_INFINITY else unit * 5f, controlsMin(c)) }.toDouble()
            MmpStrip.SOURCE -> (if (i.sourceIcon) min(if (i.sourceFull) Float.POSITIVE_INFINITY else 120f, buttonWidth) else min(if (i.sourceFull) Float.POSITIVE_INFINITY else 120f, text.sourceWidth())).toDouble()
            else -> buttonWidth.toDouble()
        }
    }.toFloat()

    companion object {
        // HA 2026.12's `ha-icon-button` is `display: inline-block` holding a 48 px `ha-button` (`vertical-align:
        // baseline`, whose 14 px inner baseline sits 27.94 px below its top in GeckoView on Android; 28.67 px in
        // Linux Chromium). When the card's inherited `font-size: 0.35 * unit` strut (Roboto `line-height: 1.6`,
        // 1.1418 em above baseline) exceeds that baseline (scale > ~1.75), the host grows vertically and pushes the
        // 48 px inner button down by the difference (at scale 2 / unit 80: +4.03 px top offset, 52.03 px row height).
        private const val BUTTON_SIZE = 48f
        private const val BUTTON_BASELINE = 27.94f
        private const val STRUT_ABOVE_EM = 1.1418f

        fun buttonTopOffset(unit: Float): Float {
            val strutAbove = unit * 0.35f * STRUT_ABOVE_EM
            return max(0f, strutAbove - BUTTON_BASELINE)
        }

        fun buttonHeight(unit: Float): Float {
            val font = unit * 0.35f
            val strutAbove = font * STRUT_ABOVE_EM
            val strutBelow = font * 1.6f - strutAbove
            return max(BUTTON_BASELINE, strutAbove) + max(BUTTON_SIZE - BUTTON_BASELINE, strutBelow)
        }
    }
}
