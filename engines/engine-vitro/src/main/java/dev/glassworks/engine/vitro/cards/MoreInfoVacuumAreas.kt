/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.VacuumAreas
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.followPageParagraph
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * `more-info-vacuum`'s `.clean-areas-button` (frontend 20261125.5, #1907): the fan speed menu's box (48 px, 6 × 10 px
 * inside, `--disabled-color` at 20 % over its words, `--ha-border-radius-lg`), with `mdi:texture-box`, "Cleaning" (12 px)
 * over "By area" (14 px) and `ha-icon-next`, its icons at 20 px. A tap opens the clean-areas view ([VacuumCleanAreas]).
 */
internal class VacuumCleanAreasButton(private val ctx: VitroCardContext) : HaSelectMenuBox(ctx.context, selectMenuFill(ctx)) {
    private val icon = MdiIconView(ctx.context)
    private val next = MdiIconView(ctx.context)
    // more-info-vacuum fixes the button text to the left even when its paragraph reads from the right.
    private val label = cssText(ctx, ctx.pageSize(PageSize.S), ctx.theme.primaryTextColor).apply {
        followPageParagraph()
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(ctx.spacingEm(0.4f, ctx.pageSize(PageSize.S)))
        text = HaText.ui("ui.dialogs.more_info_control.vacuum.cleaning")
        gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
    }
    private val value = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor).apply {
        followPageParagraph()
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(ctx.spacingEm(0.25f, ctx.pageSize(PageSize.M)))
        text = HaText.ui("ui.dialogs.more_info_control.vacuum.by_area")
        gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(10f), ctx.px(6f), ctx.px(10f), ctx.px(6f))
        addView(icon, LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginEnd = ctx.px(10f) })
        val content = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, ctx.pageSize(PageSize.S), 1.4f)))
            addView(value, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, ctx.pageSize(PageSize.M), 1.4f)))
        }
        addView(content, LayoutParams(0, MATCH_PARENT, 1f))
        addView(next, LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
        contentDescription = "${label.text} ${value.text}"
        bind(enabled = true)
    }

    /** `[disabled]` (the vacuum unavailable): HA's disabled color on its words and icons. */
    fun bind(enabled: Boolean) {
        isEnabled = enabled
        val color = if (enabled) ctx.theme.primaryTextColor else disabledColor(ctx)
        label.setTextColor(color)
        value.setTextColor(color)
        icon.setIcon("mdi:texture-box", color)
        next.setIcon("mdi:chevron-right", color)
    }

    /** `ha-more-info-control-select-container ::slotted(*)`: 120 to 160 px wide, its content's width between. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(ctx.px(160f), MeasureSpec.AT_MOST), heightMeasureSpec)
        val w = measuredWidth.coerceIn(ctx.px(120f), ctx.px(160f))
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
    }
}

/**
 * HA's `ha-more-info-view-vacuum-clean-areas` (frontend 20261125.5, #1907), a child view of the vacuum's dialog
 * ([MoreInfoChild]): "Clean areas" over the entity's name. It reads the vacuum's registry entry (a spinner until it
 * answers), then shows the areas mapped to its segments by floor ([VacuumAreas.sections]), each a card to pick (its
 * place in the order in a badge), HA's hint, and a footer whose "Start cleaning (n)" calls `vacuum.clean_area` with the
 * areas in the order picked, then goes back to the dialog once HA took the call; refused, the view stays and shows why
 * in place of the areas. With none mapped, HA's empty state. Mapping segments to
 * areas edits configuration: an admin's "Configure" and the header's mapping button open HA's own dialog.
 */
internal object VacuumCleanAreas {
    fun open(
        host: MoreInfoHost,
        entityId: String,
        initialPicked: List<String> = emptyList(),
        initialEntry: JSONObject? = null,
    ) {
        val ctx = host.ctx
        val configure = { host.inFrontend(entityId, MoreInfoKind.SEGMENT_MAPPING.key, "More Info: mapping a vacuum's segments to areas") }
        val view = VacuumCleanAreasView(ctx, entityId, !host.bottomSheet, configure, initialPicked, initialEntry) { host.closeChild() }
        host.showChild(MoreInfoChild(
            title = HaText.ui("ui.dialogs.more_info_control.vacuum.clean_areas"),
            content = view,
            footer = view.footer,
            headerAction = view.headerAction,
            bind = { view.refresh() },
            release = view::release,
            rebuild = {
                if (view.keepForFonts) view.refreshFonts()
                else open(host, entityId, view.pickedAreas(), view.loadedEntry())
            },
        ))
    }
}

internal class VacuumCleanAreasView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    wide: Boolean,
    private val configure: () -> Unit,
    initialPicked: List<String> = emptyList(),
    initialEntry: JSONObject? = null,
    private val started: () -> Unit,
) : LinearLayout(ctx.context) {
    private val theme = ctx.theme
    private val admin: Boolean = runCatching { ctx.haUser().optBoolean("is_admin", false) }.getOrDefault(false)
    private val picked = ArrayList<String>(initialPicked)
    private val cards = LinkedHashMap<String, AreaPickCard>()
    private var released = false
    private var entry: JSONObject? = initialEntry
    private var entryAnswered = initialEntry != null

    /** `_submitting`: the call is on its way, so "Start cleaning" is off. */
    private var submitting = false

    internal val keepForFonts: Boolean get() = submitting || failed || entry == null
    internal fun pickedAreas(): List<String> = picked.toList()
    internal fun loadedEntry(): JSONObject? = entry

    internal fun refreshFonts() {
        // Recompute normal line heights and floor icon alignment from the loaded entry.
        // Keep the outstanding command, its picks, and any loading/error state.
        if (submitting) render() else refreshMoreInfoFontsInPlace(ctx, this)
    }

    /** `_error`: a message takes the areas' place, for as long as the view is open. */
    private var failed = false

    /** `.footer`: 16 px around "Start cleaning", a 1 px divider over it, on the dialog's surface. */
    val footer = LinearLayout(ctx.context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(ctx.px(16f), ctx.px(17f), ctx.px(16f), ctx.px(16f))
        background = android.graphics.drawable.LayerDrawable(arrayOf(
            GradientDrawable().apply { setColor(dialogSurface(theme, wide)) },
            GradientDrawable().apply { setColor(theme.dividerColor) },
        )).apply { setLayerHeight(1, ctx.px(1f)); setLayerGravity(1, Gravity.TOP) }
        visibility = GONE
    }
    private val startButton = HaButton(ctx, accent = true).apply {
        setOnGuardedClick { start() }
    }

    /** `ha-more-info-view-vacuum-clean-areas-header-action`: an admin's mapping button, once the vacuum has a mapping. */
    val headerAction: View = FrameLayout(ctx.context).apply {
        val cog = MdiIconView(ctx.context).apply { setIcon("mdi:cog-outline", theme.primaryTextColor) }
        addView(cog, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
        applyHaRipple(this, 999f, theme.dark)
        isClickable = true
        contentDescription = HaText.ui("ui.dialogs.more_info_control.vacuum.configure_area_mapping")
        setOnGuardedClick { configure() }
        visibility = GONE
    }

    init {
        orientation = VERTICAL
        footer.addView(startButton, LayoutParams(WRAP_CONTENT, ctx.px(40f)))
        if (entryAnswered) {
            render()
        } else {
            showLoading()
            ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, error ->
                ctx.main.post {
                    if (released) return@post
                    entryAnswered = true
                    if (!ok) return@post showError(VacuumAreas.errorMessage(error) ?: "Failed to load areas")
                    entry = result as? JSONObject
                    render()
                }
            }
        }
    }

    fun release() {
        released = true
    }

    /**
     * What the view shows ([render]): the sections, each shown area as the registry has it (its name and icon, which its
     * card draws), and whether the admin's mapping button shows. Null before the entry answered.
     */
    private data class Shown(val sections: List<VacuumAreas.Section>, val areas: List<HaDisplay.Area?>, val mappingButton: Boolean)
    private var shown: Shown? = null

    /**
     * The registries may come after the entry (the area or floor registry read late, a rename): the cards redraw then
     * ([MoreInfoChild.bind]), and so does the view, if what it shows changed. The picks still shown stay picked.
     */
    fun refresh() {
        if (released || !entryAnswered || entry == null || failed) return
        if (shown != sectionsNow()) render()
    }

    private fun sectionsNow(): Shown {
        val mapped = VacuumAreas.mappedAreaIds(entry)
        val sections = VacuumAreas.sections(mapped, HaDisplay.areas, VacuumAreas.floors())
        // An area renamed, or given another icon, while the view is open (#1927 review): its card is drawn again.
        val areas = sections.flatMap { it.areaIds }.map { HaDisplay.areas[it] }
        return Shown(sections, areas, admin && mapped.any { it in HaDisplay.areas })
    }

    private fun showLoading() {
        removeAllViews()
        // `.center`: the spinner 32 px in.
        val box = FrameLayout(ctx.context).apply { setPadding(ctx.px(32f), ctx.px(32f), ctx.px(32f), ctx.px(32f)) }
        box.addView(HaSpinner(ctx, 48f), FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
        addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun showError(message: String) {
        failed = true
        removeAllViews()
        footer.visibility = GONE
        val alert = HaAlert(ctx).apply { bind(message) }
        addView(alert, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f)) })
    }

    /** The registry entry in: the view as HA renders it. */
    private fun render() {
        if (!entryAnswered) return
        removeAllViews()
        cards.clear()
        val now = sectionsNow()
        shown = now
        val sections = now.sections
        // The header action: an admin's, when the mapping names an area the registry has.
        headerAction.visibility = if (now.mappingButton) VISIBLE else GONE
        if (sections.isEmpty()) return showEmpty()
        val content = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        val labels = sections.size > 1
        sections.forEachIndexed { i, section ->
            content.addView(sectionView(section, labels, i), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (i > 0) topMargin = ctx.px(16f) })
        }
        val hint = cssBlockText(ctx, ctx.pageSize(PageSize.S), theme.secondaryTextColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            text = HaText.ui("ui.dialogs.more_info_control.vacuum.clean_areas_order_hint")
            // The hint has a normal line box on every line, including a translated hint that wraps.
            normalLines(this, ctx.pageSize(PageSize.S))
        }
        content.addView(hint, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(16f) })
        addView(content, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // Picks that no longer name a shown area go.
        picked.retainAll(cards.keys)
        footer.visibility = VISIBLE
        bindPicks()
    }

    /** GeckoView's `line-height: normal` ([CssLineBoxSpan.normalLine]) on every line of [tv]'s text, set before. */
    private fun normalLines(tv: TextView, sizeCss: Float) {
        val fm = tv.paint.fontMetrics
        lineBox(ctx, tv, sizeCss, CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)[0] / tv.textSize, gecko = true)
    }

    // ha-floor-icon contains a middle-aligned icon. Its center is half an x-height above
    // the baseline. The line must contain both the normal text and the icon on each side.
    private fun floorLineHeight(name: TextView, iconSize: Int, floorIndex: Int): Int {
        val fm = name.paint.fontMetrics
        val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, name.textSize)
        if (iconSize == 0) return line.roundToInt()
        val xHeight = GeckoMiddleIcon.xHeight(name.paint)
        val height = maxOf(above, (iconSize + xHeight) / 2) + maxOf(line - above, (iconSize - xHeight) / 2)
        // All floor headers share one line box. Snap their cumulative edges, not each height
        // independently: at hdpi two 30.45 px headings take 61 px. The iconless section comes last.
        val step = GeckoSnap.au(height, ctx.dp)
        return GeckoSnap.snap((floorIndex + 1) * step, ctx.dp) - GeckoSnap.snap(floorIndex * step, ctx.dp)
    }

    /** `.section`: the floor's icon and name (with more than one section), then its areas' grid. */
    private fun sectionView(section: VacuumAreas.Section, label: Boolean, index: Int): View = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        if (label) {
            val header = MirrorLinearLayout(ctx.context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconSize = ctx.px(20f)
            section.floor?.let { f ->
                header.addView(MdiIconView(ctx.context).apply { setIcon(VacuumAreas.floorIcon(f), theme.secondaryTextColor) },
                    LayoutParams(iconSize, iconSize).apply { marginEnd = ctx.px(8f) })
            }
            val name = cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor, Inter.MEDIUM).apply {
                followPageParagraph()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                text = section.floor?.name ?: HaText.ui("ui.dialogs.more_info_control.vacuum.other_areas")
            }
            header.minimumHeight = floorLineHeight(name, if (section.floor == null) 0 else iconSize, index)
            header.addView(name, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(8f) })
        }
        val grid = AreaGrid(ctx)
        for (id in section.areaIds) {
            val area = HaDisplay.areas[id] ?: continue
            val card = AreaPickCard(ctx, area.name, area.icon ?: "mdi:texture-box").apply {
                setOnGuardedClick { toggle(id) }
            }
            cards[id] = card
            grid.addView(card)
        }
        addView(grid, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** `.empty`: the 48 px icon, "No areas mapped", what to do, and an admin's "Configure" (HA's frontend's). */
    private fun showEmpty() {
        footer.visibility = GONE
        // `.empty { max-width: 420px }`, a content-box width: 420 px of text inside its 16 px sides, centered (#2908).
        val empty = object : LinearLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthMeasureSpec), ctx.px(420f + 32f)), MeasureSpec.EXACTLY), heightMeasureSpec)
        }.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ctx.px(16f), ctx.px(32f), ctx.px(16f), ctx.px(32f))
        }
        empty.addView(MdiIconView(ctx.context).apply { setIcon("mdi:texture-box", theme.secondaryTextColor) }, LayoutParams(ctx.px(48f), ctx.px(48f)))
        val title = cssBlockText(ctx, ctx.pageSize(PageSize.L), theme.primaryTextColor, Inter.MEDIUM).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            text = HaText.ui("ui.dialogs.more_info_control.vacuum.no_areas_header")
            // HA's `<p class="empty-title">` and `<p>`: `line-height: normal` lines (#2908).
            normalLines(this, ctx.pageSize(PageSize.L))
        }
        empty.addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(12f); bottomMargin = ctx.px(8f) })
        val text = cssBlockText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            text = HaText.ui(if (admin) "ui.dialogs.more_info_control.vacuum.no_areas_text" else "ui.dialogs.more_info_control.vacuum.no_areas_text_non_admin")
            normalLines(this, ctx.pageSize(PageSize.M))
        }
        empty.addView(text, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) })
        if (admin) {
            // `ha-button appearance="plain" size="s"`, a cog in its start slot: `.empty ha-button { --mdc-icon-size: 18px }`.
            val button = HaButton(ctx, accent = false, small = true).apply {
                setLabel(HaText.ui("ui.dialogs.more_info_control.vacuum.configure"))
                setStartIcon("mdi:cog-outline", sizeCss = 18f)
                setOnGuardedClick { configure() }
            }
            empty.addView(button, LayoutParams(WRAP_CONTENT, ctx.px(32f)))
        }
        val box = FrameLayout(ctx.context).apply { setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(16f)) }
        box.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        addView(box, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** `_startCleaning`. */
    private fun start() {
        if (picked.isEmpty() || submitting) return
        submitting = true
        bindPicks()
        val data = JSONObject().put("entity_id", entityId).put("cleaning_area_id", JSONArray(picked))
        ctx.session.callServiceWithError("vacuum", "clean_area", data, null) { outcome, error ->
            ctx.main.post {
                // Left meanwhile (its back button, another dialog): there's nothing to close or tell here.
                if (released) return@post
                submitting = false
                if (outcome == ServiceCallOutcome.ACCEPTED) started()
                else showError(VacuumAreas.errorMessage(error) ?: "Failed to start cleaning")
            }
        }
    }

    private fun toggle(id: String) {
        if (!picked.remove(id)) picked += id
        bindPicks()
    }

    /** Each card's pick and badge, and the footer's "Start cleaning (n)", on while there's one. */
    private fun bindPicks() {
        for ((id, card) in cards) card.bind(picked.indexOf(id).takeIf { it >= 0 }?.plus(1))
        val label = HaText.ui("ui.dialogs.more_info_control.vacuum.start_cleaning_areas")
        startButton.setLabel(if (picked.isEmpty()) label else "$label (${picked.size})")
        startButton.setState(enabled = picked.isNotEmpty() && !submitting, loading = false)
    }
}

/**
 * `.area-grid`: `repeat(auto-fill, minmax(120px, 1fr))` with 12 px gaps: as many 120 px columns as fit, sharing what's
 * left, each row as tall as its tallest card.
 */
internal class AreaGrid(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    private val gap get() = ctx.px(12f)

    private fun columns(width: Int): Int = maxOf(1, (width + gap) / (ctx.px(120f) + gap))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val n = columns(w)
        val colW = (w - gap * (n - 1)) / n
        var h = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            rowH = maxOf(rowH, c.measuredHeight)
            // A row ends: its height, and the gap under the one before.
            if (i % n == n - 1 || i == childCount - 1) {
                h += rowH + if (i >= n) gap else 0
                rowH = 0
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = columns(r - l)
        val colW = (r - l - gap * (n - 1)) / n
        var y = 0
        var i = 0
        while (i < childCount) {
            val row = (i until minOf(childCount, i + n)).map { getChildAt(it) }
            val rowH = row.maxOf { it.measuredHeight }
            row.forEachIndexed { k, c ->
                val x = k * (colW + gap)
                val left = if (pageRtl(this)) (r - l) - x - colW else x
                // A grid item stretches to its row's height.
                c.measure(MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.EXACTLY))
                c.layout(left, y, left + colW, y + rowH)
            }
            y += rowH + gap
            i += n
        }
    }
}

/**
 * `.area-card`: at least 80 px of content, 12 px inside a 1 px `--divider-color` border with the card's radius, on
 * `--card-background-color`; the area's icon (28 px, `--secondary-text-color`, the primary color picked) over its name
 * (14 px, `line-height: 1.2`, centered, at least 32 px), 8 px apart, centered. Picked, `::before` lays
 * `--primary-color` at 20 % over the name (the icon and the badge, positioned, are over it), and a 20 px
 * `--primary-color` badge 6 px from the top end holds its place in the order.
 */
internal class AreaPickCard(private val ctx: VitroCardContext, name: String, icon: String) : FrameLayout(ctx.context) {
    private val theme = ctx.theme
    private val radius = theme.cardBorderRadiusDp * ctx.dp
    private val iconView = MdiIconView(ctx.context)
    private val iconName = icon
    private val nameView = cssBlockText(ctx, ctx.pageSize(PageSize.M), theme.primaryTextColor).apply {
        gravity = Gravity.CENTER
        text = name
    }
    private val badge = cssText(ctx, ctx.pageSize(PageSize.XS), theme.color("text-primary-color"), Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(theme.primaryColor) }
        visibility = GONE
    }
    private val overlay = GradientDrawable().apply { cornerRadius = radius }
    private var pickedAt: Int? = null

    init {
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(theme.plainCardColor)
            setStroke(ctx.px(1f), theme.dividerColor)
        }
        val column = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(iconView, LinearLayout.LayoutParams(ctx.px(28f), ctx.px(28f)).apply { bottomMargin = ctx.px(8f) })
            addView(nameView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        nameView.minHeight = ctx.px(32f)
        lineBox(ctx, nameView, ctx.pageSize(PageSize.M), 1.2f, cumulative = true)
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        // Absolutely placed: 6 px inside the border, independent of the 12 px padding.
        addView(badge, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.TOP or Gravity.END).apply {
            topMargin = -ctx.px(6f)
            marginEnd = -ctx.px(6f)
        })
        // Gecko floors each CSS border to device pixels before adding it to the content box.
        // At hdpi the 80 px minimum plus padding and both borders is 120 + 36 + 2, not 159.
        val inset = ctx.px(12f) + ctx.px(1f)
        setPadding(inset, inset, inset, inset)
        minimumHeight = ctx.px(80f) + 2 * inset
        clipToOutline = true
        isClickable = true
        isFocusable = true
        applyHaRipple(this, radius, theme.dark)
        contentDescription = name
        bind(null)
    }

    /** Picked at [place] (1 for the first), or not (null). */
    fun bind(place: Int?) {
        pickedAt = place
        isSelected = place != null
        iconView.setIcon(iconName, if (place != null) theme.primaryColor else theme.secondaryTextColor)
        badge.visibility = if (place != null) VISIBLE else GONE
        badge.text = place?.toString().orEmpty()
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (pickedAt == null) return
        // The tint over the name, then the icon and the badge again over it (they're positioned, HA paints them later).
        overlay.setColor(CardSurface.withAlpha(theme.primaryColor, 0.2f))
        overlay.setBounds(0, 0, width, height)
        overlay.draw(canvas)
        val column = getChildAt(0) as ViewGroup
        canvas.save()
        canvas.translate((column.left + iconView.left).toFloat(), (column.top + iconView.top).toFloat())
        iconView.draw(canvas)
        canvas.restore()
        drawChild(canvas, badge, drawingTime)
    }
}
