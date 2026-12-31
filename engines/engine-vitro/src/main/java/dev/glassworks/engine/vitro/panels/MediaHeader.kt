/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.TodoText
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.cssWrap
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageFont
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.plainCardColor

/** What a folder has over its list. */
internal enum class MediaFind { NONE, FILTER, SEARCH, SEARCH_CLASSES }

/**
 * ha-media-player-browse's `.header`: a field to filter or search the folder, and for one that plays its picture, title,
 * class and Play. Left to right in any language. [scrolled]: a list under it has moved on, and it shrinks to one line.
 */
@SuppressLint("ViewConstructor")
internal class MediaHeader(
    ctx: VitroCardContext, pictures: MediaPictures, private val item: MediaItem, private val find: MediaFind, newest: Boolean,
    filter: (String) -> Unit, search: () -> Unit, play: () -> Unit, initialFilter: String = "",
) : PlacedGroup(ctx, mirrors = false) {
    private val theme = ctx.theme
    private val line = Paint().apply { color = theme.dividerColor }

    private val field: SearchField?
    private val classes: View?
    private val searchButton: View?
    private val tapSearch: View?
    private val picture: MediaPicture?
    private val frame: FrameLayout?
    private val floating: View?
    private val title: TodoText?
    private val subtitle: TextView?
    private val button: PlayPill?
    private val titleSize = PageSize.XXXXL
    private var titleFor: Pair<Boolean, Boolean>? = null

    var scrolled = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    init {
        setBackgroundColor(theme.plainCardColor)
        // Taps on it aren't the list's.
        isClickable = true
        VitroAccess.notAControl(this)
        val name = mapOf("name" to item.title)
        field = when (find) {
            MediaFind.NONE -> null
            MediaFind.FILTER -> SearchField(ctx, HaText.ui("ui.components.media-browser.filter.filter_placeholder", name), initial = initialFilter, leftToRight = true) { filter(it.toString()) }
            else -> SearchField(ctx, HaText.ui("ui.components.media-browser.search.search_placeholder", name), leftToRight = true) {}
        }?.let { put(it) }
        val asks = find == MediaFind.SEARCH || find == MediaFind.SEARCH_CLASSES
        classes = if (find != MediaFind.SEARCH_CLASSES) null else put(iconBox("mdi:filter-variant", theme.secondaryTextColor))
        searchButton = if (!asks) null else put(HaButton(ctx, accent = false, filled = true, labelSize = ctx.pageSize(PageSize.M)).apply {
            setLabel(HaText.ui("ui.common.search"))
            setState(enabled = false, loading = false)
            // From 2027.1 the disabled colors alone say so.
            if (newest) alpha = 1f
        })
        // Home Assistant's page searches: one control for the whole row, which opens it.
        tapSearch = if (!asks) null else put(View(context).apply {
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.components.media-browser.search.search_placeholder", name))
            setOnClickListener { search() }
        })
        if (asks) for (part in listOfNotNull(field, classes, searchButton)) part.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (item.canPlay) {
            picture = item.thumbnail?.let { MediaPicture(ctx, pictures).apply { bind(it, true) } }
            floating = if (picture == null) null else iconBox("mdi:play", theme.color("ha-color-on-primary-loud")).apply {
                background = pill()
                VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.components.media-browser.play"))
                applyHaRipple(this, 999f, theme.dark)
                setOnClickListener { play() }
            }
            frame = picture?.let {
                put(FrameLayout(context).apply {
                    addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    addView(floating, FrameLayout.LayoutParams(ctx.px(FAB), ctx.px(PILL)))
                })
            }
            // `-webkit-line-clamp`: the last line keeps its own words, and Android's would take letters of the next.
            title = put(TodoText(context).apply {
                setTextColor(theme.primaryTextColor)
                pageFont(ctx, ctx.pageWeight(PageWeight.BOLD))
                includeFontPadding = false
                cssWrap()
            })
            subtitle = put(mediaText(ctx, PageSize.L, theme.primaryTextColor, PageWeight.MEDIUM))
            subtitle.setLine(ctx, HaText.ui("ui.components.media-browser.class." + item.mediaClass), ctx.pageSize(PageSize.L), 1.6f)
            button = put(PlayPill(ctx).apply {
                background = pill()
                setOnClickListener { play() }
            })
        } else {
            picture = null
            floating = null
            frame = null
            title = null
            subtitle = null
            button = null
        }
    }

    private fun pill() = GradientDrawable().apply {
        cornerRadius = 999f * ctx.dp
        setColor(theme.color("ha-color-fill-primary-loud-resting"))
    }

    private fun iconBox(name: String, ink: Int) = FrameLayout(context).apply {
        addView(MdiIconView(context).apply { setIcon(name, ink) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
    }

    /** As [MediaList.askAgain]. */
    fun askAgain() = picture?.bind(item.thumbnail, true)

    internal data class TypedFilter(val text: String, val focused: Boolean, val start: Int, val end: Int)

    fun typedFilter(): TypedFilter? = field?.takeIf { find == MediaFind.FILTER }?.input?.let {
        TypedFilter(it.text.toString(), it.isFocused, it.selectionStart, it.selectionEnd)
    }

    fun restoreFilterFocus(saved: TypedFilter) {
        val input = field?.takeIf { find == MediaFind.FILTER }?.input ?: return
        val len = input.text.length
        input.setSelection(saved.start.coerceIn(0, len), saved.end.coerceIn(0, len))
        if (saved.focused) input.requestFocus()
    }

    /** Its height without the fraction, as the page moves the list down by (`offsetHeight`), CSS px. */
    fun offsetHeight(width: Float): Int = Math.round(arrange(width))

    override fun arrange(width: Float): Float {
        val narrow = width < 450
        val only = title == null
        // `.img { border-radius: 2px }`, and none on a narrow page.
        picture?.corners = if (narrow) 0f else 2f
        var top = 0f
        if (field != null) {
            top = if (narrow || only) 8f else 16f
            placeFind(width, top)
            top += SearchField.HEIGHT + 8
        } else if (!narrow) top = 16f
        if (only) return top + BORDER
        return (if (narrow) placeNarrow(width, top) else placeWide(width, top)) + BORDER
    }

    private fun placeFind(width: Float, top: Float) {
        val field = field ?: return
        var right = width - 16
        tapSearch?.let { place(it, 16f, top, width - 32, SearchField.HEIGHT) }
        searchButton?.let {
            val wide = wide(it)
            place(it, right - wide, top, wide, SearchField.HEIGHT)
            right -= wide + 8
        }
        classes?.let {
            place(it, right - 40, top, 40f, 40f)
            right -= 48
        }
        place(field, 16f, top, right - 16, SearchField.HEIGHT)
    }

    private fun placeWide(width: Float, top: Float): Float {
        val side = if (frame == null) 0f else if (scrolled) 75f else 175f
        val left = 16 + if (frame == null) 0f else side + 16
        val right = width - 16
        frame?.let {
            place(it, 16f, top, side, side)
            floating?.visibility = GONE
        }
        val button = button ?: return top
        button.visibility = VISIBLE
        val line = lineHeight(narrow = false)
        if (scrolled) {
            val high = maxOf(side, PILL, line)
            val wide = wide(button)
            place(button, right - wide - INSET, top + (high - PILL) / 2, wide, PILL)
            write(left, top + (high - line) / 2, right - wide - INSET - left, narrow = false)
            return top + high + 16
        }
        val end = write(left, top + 16, right - left, narrow = false)
        val high = maxOf(side, end + PILL + 16 - top)
        // `.no-img .header-info ha-button` keeps its shrunk inset.
        place(button, left, top + high - PILL - 16, right - left - if (frame == null) INSET else 0f, PILL)
        return top + high + 16
    }

    private fun placeNarrow(width: Float, start: Float): Float {
        var top = start
        val button = button ?: return top
        val picture = frame
        if (picture == null) button.visibility = VISIBLE else button.visibility = GONE
        val line = lineHeight(narrow = true)
        if (scrolled) {
            val side = if (picture == null) 0f else 100f
            picture?.let {
                place(it, 0f, top, side, side)
                // `right: calc(var(--ha-space-6) * -1)`: half of it past the picture, which cuts it.
                floating(side - FAB + 24, side - PILL)
            }
            val left = side + 24
            val wide = if (picture == null) wide(button) + 16 else 0f
            val room = maxOf(if (picture == null) PILL else line, side - 30)
            if (picture == null) place(button, left, top + 20 + (room - PILL) / 2, wide - 16, PILL)
            write(left + wide, top + 20 + (room - line) / 2, width - 24 - left - wide, narrow = true)
            return top + room + 30
        }
        picture?.let {
            val high = width / 2
            place(it, 0f, top, width, high)
            floating(width - 20 - FAB, high - 20)
            top += high + 8
        }
        top = write(16f, top + 16, width - 32, narrow = true)
        if (picture == null) {
            place(button, 16f, top + 16, width - 32 - INSET, PILL)
            top += 16 + PILL + 16 + 8
        }
        return top + 8
    }

    private fun floating(left: Float, top: Float) {
        val fab = floating ?: return
        fab.visibility = VISIBLE
        fab.translationX = at(left).toFloat()
        fab.translationY = at(top).toFloat()
    }

    private fun lineHeight(narrow: Boolean) = ctx.pageCssPx(if (narrow) PageSize.XXL else titleSize) * CONDENSED

    /** The title and, unless it's [scrolled], the class under it. Answers where they end. */
    private fun write(left: Float, top: Float, width: Float, narrow: Boolean): Float {
        val title = title ?: return top
        val size = if (narrow) PageSize.XXL else titleSize
        if (titleFor != narrow to scrolled) {
            titleFor = narrow to scrolled
            title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(size))
            title.clampLines = if (scrolled) 1 else 2
            title.setLine(ctx, item.title, ctx.pageSize(size), CONDENSED)
            title.gravity = Gravity.LEFT or Gravity.TOP
        }
        title.measure(MeasureSpec.makeMeasureSpec(at(width - TITLE_END).coerceAtLeast(1), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val high = title.lineCount.coerceIn(1, title.clampLines) * lineHeight(narrow)
        place(title, left, top, width - TITLE_END, high)
        val subtitle = subtitle ?: return top + high
        subtitle.visibility = if (scrolled || subtitle.text.isEmpty()) GONE else VISIBLE
        if (subtitle.visibility == GONE) return top + high
        val second = ctx.pageCssPx(PageSize.L)
        // An h2's own margin over it, 0.83 em.
        place(subtitle, left, top + high + second * .83f, width, second * 1.6f)
        return top + high + second * (.83f + 1.6f)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val thick = ctx.dp.toInt().coerceAtLeast(1)
        canvas.drawRect(0f, (height - thick).toFloat(), width.toFloat(), height.toFloat(), line)
    }

    private companion object {
        const val BORDER = 1f
        const val PILL = 40f
        const val FAB = 58f
        const val INSET = 4f
        const val TITLE_END = 8f
        const val CONDENSED = 1.2f
    }
}

/** The header's Play: its icon and label in the middle of however wide it is, the icon first in any language. */
private class PlayPill(ctx: VitroCardContext) : PlacedGroup(ctx, mirrors = false) {
    private val ink = ctx.theme.color("ha-color-on-primary-loud")
    private val icon = put(MdiIconView(context).apply { setIcon("mdi:play", ink) })
    private val label = put(mediaText(ctx, PageSize.M, ink, PageWeight.MEDIUM))
    private val line = ctx.pageCssPx(PageSize.M) * 1.6f

    init {
        label.setLine(ctx, HaText.ui("ui.components.media-browser.play"), ctx.pageSize(PageSize.M), 1.6f)
        applyHaRipple(this, 999f, ctx.theme.dark)
        VitroAccess.role(this, A11yRole.BUTTON, label.text)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        else super.onMeasure(MeasureSpec.makeMeasureSpec(at(wide(label) + SIDES), MeasureSpec.EXACTLY), heightMeasureSpec)

    override fun arrange(width: Float): Float {
        val words = wide(label)
        // 8 px inside the border before an icon, 16 after the label.
        val start = 9 + (width - SIDES - words) / 2
        place(icon, start, 8f, 24f, 24f)
        place(label, start + 28, (40 - line) / 2, words, line)
        return 40f
    }

    private companion object {
        const val SIDES = 9f + 28 + 17
    }
}
