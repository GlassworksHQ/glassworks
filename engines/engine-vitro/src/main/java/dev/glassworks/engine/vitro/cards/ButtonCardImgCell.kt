/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * `#img-cell`: a flex box that centers the icon (or the entity picture). The icon is [iconWidth] wide (button-card's
 * `size`, a share of the cell) and as tall as the cell; its glyph is the smaller side. While the row sizes to its
 * content, the cell's content is a square icon (or the picture at its aspect).
 */
internal class ButtonCardImgCell(
    private val ctx: VitroCardContext,
    private val icon: MdiIconView,
    private val picture: ButtonCardPicture.Entity,
) : FrameLayout(ctx.context), ButtonGridLayout.NaturalHeight {
    var iconWidth: ButtonCardCss.Length? = null
    var iconHeight: ButtonCardCss.Length? = null
    var iconMaxWidth: ButtonCardCss.Length? = null
    var iconMaxHeight: ButtonCardCss.Length? = null
    var iconMaxHeightNone = false
    var fixedCard = false
    var showingPicture = false
    /** `img#icon` uses content-box. Its padding surrounds the picture, a % of it is of [percentWidth]. */
    var picturePadding: List<ButtonCardCss.Length> = ZERO_BOX
    private var justify = "center"
    private var alignItems = "center"
    private var padCss = ZERO_BOX
    private var cellCorners: CssCorners? = null
    private var overflowVisible = false
    private var childRotates = false
    private val clip = ButtonCardPicture.CellClip(ctx.dp)

    private fun px(css: Float): Int = (css * ctx.dp).roundToInt()

    fun applyBox(
        justify: String,
        alignItems: String,
        bg: Int?,
        corners: CssCorners?,
        overflowVisible: Boolean,
        boxAlpha: Float,
        pad: List<ButtonCardCss.Length>,
        rotates: Boolean,
    ) {
        this.justify = justify
        this.alignItems = alignItems
        cellCorners = corners
        this.overflowVisible = overflowVisible
        clipChildren = !overflowVisible
        clipToPadding = !overflowVisible
        childRotates = rotates
        background = if (bg != null) CornerShape(ctx.dp) { cellCorners ?: CssCorners.SQUARE }.apply { setColor(bg) } else null
        alpha = boxAlpha
        padCss = pad
        if (width > 0 && height > 0) clip.sync(this, icon, picture, cellCorners, overflowVisible, childRotates, width, height)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (overflowVisible) return super.dispatchDraw(canvas)
        // `#container` (`grid`) has clipChildren = false, so `#img-cell` clips its own overflow (`overflow: hidden` by default).
        val save = canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    override var areaWidth = 0
    override val sidePaddings get() = padPx(1) + padPx(3)
    override val endPaddings get() = padPx(0) + padPx(2)

    private fun innerWidth(cellW: Int) = (cellW - sidePaddings).coerceAtLeast(0)

    /**
     * What the icon's (or the picture's) sizes in % are of: the cell's content, or, in a card of a fixed height, the
     * cell with its paddings, since the icon is `position: absolute` there.
     */
    private fun percentWidth(cellW: Int) = if (fixedCard) cellW else innerWidth(cellW)

    private fun iconBoxWidth(
        cellW: Int,
        padLR: Int = if (showingPicture) snapSides(picturePad(3, percentWidth(cellW).toFloat()), picturePad(1, percentWidth(cellW).toFloat())).let { it.first + it.second } else 0,
    ): Int {
        val of = percentWidth(cellW) / ctx.dp
        val most = iconMaxWidth?.let { px(it.px(of, BASE_FONT_PX)) } ?: Int.MAX_VALUE
        val desired = min(iconWidth?.takeIf { !it.isAuto }?.let { px(it.px(of, BASE_FONT_PX)) } ?: innerWidth(cellW), most)
        return ButtonCardImgFlex.rowShrinkWidth(
            desired, innerWidth(cellW), padLR, fixedCard, showingPicture, iconWidth?.unit == "%", px(picture.naturalWidthCss),
        )
    }

    /** The icon's or the picture's `max-height`, a % of it only where the cell's height [inner] is known. */
    private fun mostHeight(inner: Int?): Int =
        iconMaxHeight?.let { if (it.unit == "%" && inner == null) null else px(it.px((inner ?: 0) / ctx.dp, BASE_FONT_PX)) } ?: Int.MAX_VALUE

    /** A side's padding, rounded together with the one across from it. */
    private fun padPx(i: Int): Int {
        fun side(n: Int) = geckoPaddingPx(padCss[n], areaWidth / ctx.dp, ctx.dp)
        return if (i == 0 || i == 2) snapSides(side(0), side(2)).let { if (i == 0) it.first else it.second }
        else snapSides(side(3), side(1)).let { if (i == 3) it.first else it.second }
    }

    private fun picturePad(i: Int, inner: Float) = geckoPaddingPx(picturePadding[i], inner / ctx.dp, ctx.dp)

    /** The cell's content height at [width]: the square icon, a fixed icon height, or the picture at its aspect. */
    override fun naturalHeight(width: Int): Int {
        val of = percentWidth(width).toFloat()
        val iw = iconBoxWidth(width)
        val h = when {
            showingPicture -> (iw * picture.aspect + picturePad(0, of) + picturePad(2, of)).roundToInt()
            iconHeight != null -> px(iconHeight!!.px(0f, BASE_FONT_PX))
            // A card of fixed height puts the icon out of the flow (`position: absolute`): it sizes nothing.
            fixedCard -> 0
            else -> iw
        }.coerceAtMost(mostHeight(null))
        return h + endPaddings
    }

    override fun exactEndPaddings(areaCss: Float): Float = geckoPaddingPx(padCss[0], areaCss, ctx.dp) + geckoPaddingPx(padCss[2], areaCss, ctx.dp)

    override fun exactNaturalHeight(contentCss: Float, areaCss: Float): Float {
        val inner = contentCss * ctx.dp
        if (fixedCard && showingPicture && sidePaddings != 0) return Float.NaN
        if (iconMaxWidth != null || iconMaxHeight != null || iconWidth?.unit == "em" || iconHeight?.unit == "em") return Float.NaN
        val rawIw = iconWidth?.takeIf { !it.isAuto }?.let { geckoPaddingPx(it, inner / ctx.dp, ctx.dp) } ?: inner
        val iw = ButtonCardImgFlex.exactRowShrinkWidth(rawIw, inner, fixedCard, showingPicture)
        val h = when {
            showingPicture -> if (iw.isNaN()) iw else {
                val image = geckoPaddingPx(ButtonCardCss.Length(iw / ctx.dp * picture.aspect, "px"), 0f, ctx.dp)
                image + picturePad(0, inner) + picturePad(2, inner)
            }
            iconHeight != null -> geckoPaddingPx(iconHeight!!, 0f, ctx.dp).takeIf { iconHeight!!.unit != "%" } ?: Float.NaN
            fixedCard -> 0f
            else -> iw
        }
        return h + exactEndPaddings(areaCss)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val innerH = if (fixedCard) h else (h - endPaddings).coerceAtLeast(0)
        if (showingPicture) {
            val of = percentWidth(w).toFloat()
            val (left, right) = snapSides(picturePad(3, of), picturePad(1, of))
            val (top, bottom) = snapSides(picturePad(0, of), picturePad(2, of))
            picture.setPadding(left, top, right, bottom)
        }
        val iw = iconBoxWidth(w, if (showingPicture) picture.paddingLeft + picture.paddingRight else 0)
        val outerWidth = if (showingPicture) iw + picture.paddingLeft + picture.paddingRight else iw
        val rawH = when {
            showingPicture -> (iw * picture.aspect).roundToInt() + picture.paddingTop + picture.paddingBottom
            iconHeight != null -> px(iconHeight!!.px(innerH / ctx.dp, BASE_FONT_PX))
            else -> innerH
        }
        val ih = ButtonCardImgFlex.capHeight(rawH, innerH, iconMaxHeight, iconMaxHeightNone, showingPicture, ::px, ctx.dp, BASE_FONT_PX)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(outerWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ih.coerceAtLeast(0), MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val pl = padPx(3); val pr = padPx(1); val pt = padPx(0); val pb = padPx(2)
        // `ha-state-icon { margin: auto }` takes the free room before either alignment does, unless a card of fixed height has the icon
        // out of the flow. A picture has no such margin.
        val centered = !showingPicture && !fixedCard
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val x = when (if (centered) "center" else justify) {
                "flex-start", "start", "left" -> pl
                "flex-end", "end", "right" -> w - pr - c.measuredWidth
                // GeckoView halves the free room in app units and snaps the icon to the nearest device px, a half
                // going right: a 50 px icon (75 device px) in a 324 px card at 1.5x, 484 px inside its borders
                // (1 px each, floored), is 204.5 px in and drawn at 205, where halving whole px put it at 204, a px
                // left of HA's at 324 and 672 (#1436). Across only: GeckoView puts the cell's top a fraction of a
                // px down (the card's `4%` padding), so the same rounding down the card isn't known to hold.
                else -> pl + GeckoSnap.snap(GeckoSnap.au((w - pl - pr - c.measuredWidth).toFloat(), ctx.dp) / 2, ctx.dp)
            }
            val y = when (if (centered) "center" else alignItems) {
                "flex-start", "start" -> pt
                "flex-end", "end" -> h - pb - c.measuredHeight
                else -> pt + (h - pt - pb - c.measuredHeight) / 2
            }
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
        clip.sync(this, icon, picture, cellCorners, overflowVisible, childRotates, w, h)
    }

    private companion object {
        const val BASE_FONT_PX = CustomButtonCardView.BASE_FONT_PX
        val ZERO_BOX = List(4) { ButtonCardCss.Length(0f, "px") }
    }
}
