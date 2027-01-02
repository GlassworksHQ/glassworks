/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.BubbleConditions
import dev.glassworks.engine.vitro.model.BubbleMenu
import dev.glassworks.engine.vitro.model.BubbleSlider
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.SpillTouch
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.FollowsViewport

/**
 * A Bubble card's sub-buttons ([BubbleSubButtons]) over its other parts, placed by [BubbleSubLayout]: one layer as large
 * as the card's block, whose [endInset] is what its row leaves free at the end. A touch between them reaches what's
 * under it, as in Bubble.
 */
internal class BubbleSubButtonLayer(
    private val ctx: VitroCardContext, private val card: JSONObject, private val subs: BubbleSubButtons, colors: BubbleColors,
    look: BubbleLook = BubbleLook.NONE,
    /** Where the buttons at the end start from the top, CSS px; null: centered. */
    private val top: Float?,
    /** The nearest they come to the card's start, CSS px: past that they run out of its end. */
    var least: Float,
    /** They show, and take a tap, where they run past the card (a separator's `overflow: visible`). */
    private val spills: Boolean,
    private val wire: BubbleSubButtonView.Wire,
    /** The card's layout puts the ones at its end in a grid, [Grid.rowSize] rows of the card tall (`--row-size`), each [Grid.rowHeight] with [Grid.rowGap] apart. */
    grid: Grid, templates: BubbleTemplates,
) : ViewGroup(ctx.context), FollowsViewport {
    class Grid(val kind: BubbleSubButtons.Grid?, val rowSize: Float, val rowHeight: Float, val rowGap: Float, val large: Boolean = kind != null)

    var row: View? = null
    /** Where a main-row tap-to-open slider starts from the top, CSS px; null: centered (`styles.css:462`). */
    var sliderTop: Float? = top
    /** Additional card views hidden while a main-row tap-to-open slider is open (e.g. media-player transport buttons). */
    var extraHidden: () -> List<View> = { emptyList() }
    /** Called before a tap-to-open sub-button slider opens (e.g. to close a media-player volume slider). */
    var onOpenSlider: (() -> Unit)? = null
    val rowHeight = grid.rowHeight
    val large = grid.large
    var openSlider: BubbleSubSlider? = null

    val views: Map<BubbleSubButtons.Button, BubbleSubButtonView> = subs.all.associateWith { b ->
        BubbleSubButtonView(ctx, card, b, colors, look, wire, templates, inBottom = subs.bottom.any { b in it.buttons }, atStart = grid.kind == BubbleSubButtons.Grid.TWO_ROWS).also(::addView)
    }

    /** The ones at the card's end, without those along its bottom. */
    val atEnd: List<View> get() = subs.main.flatMap { it.buttons }.map(views::getValue)

    fun bottomGroupOf(button: BubbleSubButtons.Button): BubbleSubButtons.Group? =
        subs.bottom.firstOrNull { button in it.buttons }

    fun groupBox(group: BubbleSubButtons.Group): BubbleSubLayout.Box? = layout.groupBoxes[group]

    fun groupViews(group: BubbleSubButtons.Group): List<View> = group.buttons.map(views::getValue)

    /** Every entity a sub-button shows or its conditions read. */
    val entities: Set<String> = views.values.flatMapTo(LinkedHashSet()) { it.entities }

    /** The card's own state color, which one of theirs steps away from. */
    var cardColor: Int? = null
        private set

    /** Renders the sub-buttons. */
    fun render(cardColor: Int?) {
        this.cardColor = cardColor
        views.values.forEach { it.render(cardColor) }
    }

    /** [entity] changed: the ones that show or check it render, or all when the card's own color did. */
    fun changed(entity: String, cardColor: Int?) {
        if (cardColor != this.cardColor) return render(cardColor)
        views.values.forEach { if (entity in it.entities) it.render(cardColor) }
    }

    // ---- conditions on the window's width and on who is signed in, which no entity tells

    private val checksScreen = views.values.any { it.conditions.dependsOnScreen }
    private val checksUser = views.values.any { it.conditions.dependsOnUser }
    private var unwatchUser: (() -> Unit)? = null
    private fun checkAgain() = views.values.forEach { it.check() }

    override fun viewportChanged() { if (checksScreen) checkAgain() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        viewportChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The signed-in user's record comes after the dashboard's first build.
        if (checksUser && unwatchUser == null) unwatchUser = ctx.watchToken { ctx.main.post { checkAgain() } }
        if (checksScreen || checksUser) checkAgain()
        // Measured before it was here, it knew only the boxes round it then.
        spillTouch.stop()
        updateSpill()
    }

    private val spill = CardSpill(this)
    private val spillTouch = SpillTouch(this)
    private var runsOut = false
    private fun updateSpill() {
        if (runsOut) { spill.spill(); spillTouch.start() } else { spill.unspill(); spillTouch.stop() }
    }

    override fun onDetachedFromWindow() {
        spillTouch.stop()
        unwatchUser?.invoke()
        unwatchUser = null
        super.onDetachedFromWindow()
    }

    private val layout = BubbleSubLayout(
        subs, grid.kind, grid.rowSize, grid.rowHeight, grid.rowGap, style = { views.getValue(it).cssSize },
    ) { b -> views.getValue(b).takeIf { it.visibility != GONE }?.naturalWidth() }

    /** What the card has after the ones at its end, CSS px: a media player's own buttons. */
    var after: () -> Float = { 0f }

    /** The width the buttons at the end take, CSS px. */
    fun endWidth(): Float = layout.mainWidth

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        layout.place(w / ctx.dp, h / ctx.dp, top, from = least, after = after())
        for ((b, box) in layout.boxes) {
            val v = views.getValue(b)
            v.exact(box)
            v.measure(exactly(snap(box.x + box.w) - snap(box.x)), exactly(snap(box.y + box.h) - snap(box.y)))
        }
        if (!spills) return
        runsOut = layout.boxes.values.any { snap(it.x) < 0 || snap(it.y) < 0 || snap(it.x + it.w) > w || snap(it.y + it.h) > h }
        updateSpill()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        for ((button, box) in layout.boxes) {
            val v = views.getValue(button)
            val x = if (rtl) width - snap(box.x + box.w) else snap(box.x)
            v.layout(x, snap(box.y), x + v.measuredWidth, snap(box.y) + v.measuredHeight)
        }
        openSlider?.followLayout()
    }

    override fun shouldDelayChildPressedState(): Boolean = false
    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)

    /** GeckoView's edge for a box at [css]: the nearest device px, half up. */
    private fun snap(css: Float): Int = floor(css * ctx.dp + 0.5f).toInt()
}

/** One sub-button (`handleDefaultSubButton`): its icon or picture, and its name and state on a round background. */
internal class BubbleSubButtonView(
    private val ctx: VitroCardContext, private val card: JSONObject, private val button: BubbleSubButtons.Button, private val colors: BubbleColors,
    private val look: BubbleLook,
    private val wire: Wire, templates: BubbleTemplates, private val inBottom: Boolean,
    /** Its content keeps to its start instead of its middle (`.rows-2 .bubble-sub-button { justify-content: start }`). */
    private val atStart: Boolean,
) : FrameLayout(ctx.context) {
    /** The card's own way to give a view its actions (`addActions`), and to find a picture's address. */
    interface Wire {
        fun act(view: View, tap: ActionConfig, hold: ActionConfig, double: ActionConfig?, entity: String?, radius: Float, label: () -> CharSequence?): Boolean
        /** The same for one whose tap does [open] instead of an action. */
        fun menu(view: View, hold: ActionConfig, double: ActionConfig?, entity: String?, radius: Float, label: () -> CharSequence?, open: () -> Unit)
        fun action(raw: JSONObject?, default: String, entity: String?): ActionConfig
        fun loadPicture(url: String, view: View, done: (Bitmap?) -> Unit)
    }

    private val raw = button.raw
    private val cardEntity = card.text("entity")
    private val entity: String? = raw.text("entity") ?: cardEntity
    val conditions = BubbleConditions.of(raw.opt("visibility"))
    private val hidesWithCard = raw.optBoolean("hide_when_parent_unavailable", false) && cardEntity != null
    val entities: Set<String> = LinkedHashSet<String>().apply {
        entity?.let(::add)
        if (hidesWithCard || button.slider) cardEntity?.let(::add)
        conditions.referencedEntities(this)
    }

    // An inline slider replaces its host in the DOM. It owns every press, even when it only displays a value.
    private val inlineSub = button.inlineSlider
    private val opensSlider = button.slider && !inlineSub
    private val openSlider get() = (parent as? BubbleSubButtonLayer)?.openSlider?.takeIf { it.belongsTo(this) }
    val holds = button.slider || BubbleMenu.isMenu(raw, entity) || wire.action(raw.optJSONObject("hold_action"), "none", entity).action != "none"
    private val selectors = if (button.index > 0) arrayOf(BubbleStyles.SUB_BUTTON, BubbleStyles.subButton(button.index)) else arrayOf(BubbleStyles.SUB_BUTTON)
    // An explicit width is inline. The two-row layout's height rule has two classes.
    val cssSize = if (inlineSub) null else BubbleSubLayout.Size(
        look.number(selectors, "width", inline = button.width != null),
        look.number(selectors, "height", inline = atStart),
    )
    private val subBorder = if (inlineSub) null else look.border(selectors)
    private val borderPx = subBorder?.widthPx(ctx.dp) ?: 0
    private val borderCss = borderPx / ctx.dp
    private val subRadius = if (inlineSub) null else look.radius(selectors)
    private val radius = if (subRadius == null) colors.subButtonRadius() else if (subRadius == BubbleLook.ROUND) 999f else subRadius
    // changeStatus marks the ha-card only on buttons and media players. A pop-up marks the header instead.
    private val blockingHost = when (card.opt("card_type")) {
        "button" -> cardEntity.takeUnless { card.opt("button_type") == "name" }
        "media-player" -> cardEntity
        else -> null
    }
    private val slider: BubbleSliderFrame? = if (inlineSub) {
        val id = entity.orEmpty()
        val model = BubbleSlider(raw, id) { ctx.haConfig().optJSONObject("unit_system")?.optString("temperature") != "°F" }
        BubbleSliderFrame(ctx, raw, model, colors, radius * ctx.dp, id,
            { resolvedName ?: ctx.store[id]?.friendlyName ?: id }, role = BubbleSliderFrame.Role.INLINE, look = look, host = blockingHost, inPopUp = card.opt("card_type") == "pop-up")
    } else null

    private val withInfo = slider?.withInfo == true
    private val content = if (inlineSub && !withInfo) null else BubbleStateLine.subContent(raw)
    private val answers = templates.bind(raw, entity, content) { render((parent as? BubbleSubButtonLayer)?.cardColor) }
    private val resolvedName: String? get() = raw.nullishText("name")?.let { answers[it] ?: ButtonCardCompat.decodeName(it) }
    private val resolvedIcon get() = raw.text("icon")?.let { answers[it] ?: it }?.ifEmpty { null }
    private val showsIcon = (!inlineSub || withInfo) && raw.optBoolean("show_icon", true)
    private val textLook = (if (inlineSub) BubbleLook.NONE else look).text(selectors, 12f, 400, 1f, ctx.theme.primaryTextColor, readOpacity = false)
    private val scrolls = (raw.opt("scrolling_effect") ?: card.opt("scrolling_effect")) != false
    /** GeckoView uses a 1.6 line height while scrolling and 1.1 when the text wraps. */
    private val lineHeight = textLook.size * if (scrolls) 1.6f else 1.1f
    private val line = BubbleTextLine(ctx, textLook, scrolls, lineHeight, spills = false)
    // components/sub-button/create.js:506 puts content-* on the unattached host; inline slider info is always row-reverse (styles.css:684).
    private val layout = if (inlineSub) "icon-left" else raw.text("content_layout") ?: "icon-left"
    private val icon = MdiIconView(ctx.context)
    private val picture = SubButtonPictureView(ctx.context).apply { visibility = GONE }
    private val corners = BubbleCorners(radius * ctx.dp, oval = subRadius == BubbleLook.ROUND)
    private val fill = corners.fill(0)
    private val framedBg = subBorder?.over(fill, ctx.dp, corners)

    /** The menu a tap opens instead of its `tap_action`, and the arrow that says so (components/dropdown). */
    private val menu: BubbleSubMenu? = if (entity != null && BubbleMenu.isAlarm(raw, entity)) {
        BubbleAlarmMenu(ctx, entity, this, colors, ::opened)
    } else BubbleMenu.of(raw, entity)?.let { BubbleMenuPopup(ctx, it, this, colors, ::opened) }
    // .bubble-sub-button-name-container clips a full line to the space left after flex-shrink.
    private val nameBox: View = if (menu != null && vertical) FrameLayout(ctx.context).apply {
        addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    } else line
    private val arrow = if (menu != null && raw.opt("show_arrow") !in NO_ARROW) MdiIconView(ctx.context) else null
    private var openBorder: GradientDrawable? = null

    /** The picture on screen, the one on its way, and the last that failed and when. */
    private var pictureShown: String? = null
    private var pictureLoading: String? = null
    /** The picture the card wants, one that failed too: it may still come, once Home Assistant is back. */
    private var pictureWanted: String? = null
    private var pictureFailed: String? = null
    private var pictureFailedAt = 0L

    init {
        if (slider != null) {
            addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            if (withInfo) slider.onInfoFocus = { focused ->
                line.alpha = if (focused) 0f else 1f
                icon.alpha = line.alpha
                if (!focused) fitNumber()
            }
        }
        addView(nameBox, LayoutParams(0, 0)); addView(icon, LayoutParams(0, 0)); addView(picture, LayoutParams(0, 0))
        arrow?.let { addView(it, LayoutParams(0, 0)) }
        clipToOutline = true
        if (inlineSub) {
            background = corners.fill(colors.subSliderBackground())
            VitroAccess.notAControl(this)
        } else {
            alpha = look.number(selectors, "opacity") ?: 1f
            bindActions()
        }
    }

    private fun openSubSlider() {
        val id = entity.orEmpty()
        val layer = parent as? BubbleSubButtonLayer ?: return
        layer.openSlider?.let { it.dismiss(); return }
        if (!isAttachedToWindow || !OpenWindows.canOpen(context, this)) return
        layer.onOpenSlider?.invoke()
        val group = if (inBottom) layer.bottomGroupOf(button) else null
        val radius = colors.overlayRadius(layer.large, layer.rowHeight) * ctx.dp
        val slider = BubbleSliderFrame(ctx, raw,
            BubbleSlider(raw, id) { ctx.haConfig().optJSONObject("unit_system")?.optString("temperature") != "°F" },
            colors, radius, id, { resolvedName ?: id.takeIf { it.isNotEmpty() }?.let { ctx.store[it]?.friendlyName ?: it } },
            role = BubbleSliderFrame.Role.OVERLAY, look = look, host = blockingHost, inPopUp = card.opt("card_type") == "pop-up")
        val host = cardEntity?.let { ctx.store[it] }
        val behind = if (card.opt("button_type") == "slider") colors.behindInlineSlider(host, card) else layer.cardColor
        slider.render(id.takeIf { it.isNotEmpty() }?.let { ctx.store[it] }, behind, colors.lightSliderHost(card, host))
        BubbleSubSlider(ctx, this, layer, colors, slider, radius, group).show()
    }

    private fun bindActions() {
        val tap = wire.action(raw.optJSONObject("tap_action"), "more-info", entity)
        val hold = wire.action(raw.optJSONObject("hold_action"), "none", entity)
        val double = wire.action(raw.optJSONObject("double_tap_action"), "none", entity).takeIf { it.action != "none" }
        val label = { resolvedName ?: line.wholeText.toString().ifEmpty { null } ?: entity?.let { ctx.store[it]?.friendlyName ?: it } ?: bubbleActionLabel(tap) }
        if (opensSlider) {
            wire.menu(this, hold, double, entity, radius * ctx.dp, label, ::openSubSlider)
            return
        }
        val acts = if (menu == null) wire.act(this, tap, hold, double, entity, radius * ctx.dp, label) else true.also { wire.menu(this, hold, double, entity, radius * ctx.dp, label, menu::open) }
        // One without any action keeps the card's from running at the end of the card, and lets it through along the bottom.
        if (!acts) {
            isClickable = !inBottom
            VitroAccess.notAControl(this)
        }
    }

    fun render(cardColor: Int?) {
        val s = entity?.let { ctx.store[it] }
        val text = if (inlineSub && !withInfo) "" else text(s, ctx.now())
        show(text)
        // A line that stands still needs no clock, but for one that ticked until now.
        if (s != null && content != null && BubbleStateLine.ages(s, content) || dev.glassworks.engine.vitro.ui.TimestampText.isTicking(this)) dev.glassworks.engine.vitro.ui.TimestampText.show(this, { line.wholeText }, { show(it.toString()) }, s, text, ctx.now, { ctx.store[it] }, ctx.main, ticking)
        if (slider != null) {
            val host = cardEntity?.let { ctx.store[it] }
            val behind = if (card.opt("button_type") == "slider") colors.behindInlineSlider(host, card) else cardColor
            slider.render(s, behind, lightHost = colors.lightSliderHost(card, host))
            fitNumber()
            val color = ctx.theme.primaryTextColor
            line.setTextColor(color)
            val name = if (!showsIcon) null else resolvedIcon ?: s?.let { MdiIcons.resolveIconName(null, it) }
            if (name == null) icon.visibility = GONE else {
                icon.setIcon(name, look.paint(BubbleStyles.SUB_ICON, "color", unset = color) ?: color)
                icon.visibility = VISIBLE
            }
            check()
            return
        }
        if (opensSlider) {
            val host = cardEntity?.let { ctx.store[it] }
            val behind = if (card.opt("button_type") == "slider") colors.behindInlineSlider(host, card) else cardColor
            openSlider?.slider?.render(s, behind, colors.lightSliderHost(card, host))
        }
        val subLook = colors.subButton(s, raw, card, entity == cardEntity, cardColor, menu != null)
        // `.bubble-sub-button.is-select.background-on` has 3 classes (`components/sub-button/styles.css:371`), so an
        // active menu's background needs `!important`; all other sub-button background and text rules are 1 class.
        val activeMenu = menu != null && s != null && colors.isStateOn(s) && raw.optBoolean("show_background", true) && raw.optBoolean("state_background", true)
        val bgColor = look.background(selectors, inline = activeMenu) ?: subLook.background
        val textColor = look.paint(selectors, "color", unset = subLook.text) ?: subLook.text
        fill.setColor(bgColor ?: 0)
        val wanted = framedBg ?: if (bgColor == null) null else fill
        if (background !== wanted) background = wanted
        line.setTextColor(textColor)
        // components/sub-button/types/slider/index.js:526-555 never renders entity_picture on slider sub-buttons.
        if (!opensSlider) picture(s?.takeIf { showsIcon }?.let(::pictureOf))
        val sliderIcon = if (opensSlider) when (raw.text("light_slider_type")) {
            "hue" -> "mdi:palette"
            "saturation" -> "mdi:contrast-circle"
            "white_temp" -> "mdi:thermometer"
            else -> null
        } else null
        val name = if (!showsIcon) "" else resolvedIcon ?: sliderIcon ?: s?.let { menu?.selectedIcon(it) ?: MdiIcons.resolveIconName(null, it) }.orEmpty()
        val iconColor = look.paint(BubbleStyles.SUB_ICON, "color", unset = textColor) ?: textColor
        if (name.isEmpty()) icon.visibility = GONE else { icon.setIcon(name, iconColor); icon.visibility = if (pictureShown != null) GONE else VISIBLE }
        arrow?.setIcon("mdi:chevron-down", textColor)
        menu?.refresh()
        check()
    }

    /** Its menu opened or closed: the arrow turns over 0.2 s, and the border is there at once. */
    private fun opened(open: Boolean) {
        arrow?.animate()?.rotation(if (open) 180f else 0f)?.setDuration(200L)?.setInterpolator(EASE)?.start()
        openBorder = if (!open) null else colors.menuBorder().let { (line, corner) ->
            line?.let { GradientDrawable().apply { cornerRadius = corner * ctx.dp; setStroke(it.widthPx(ctx.dp), it.color) } }
        }
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        openBorder?.let { it.setBounds(0, 0, width, height); it.draw(canvas) }
    }

    /** Shows it or not. Like every other part, it asks for a new layout only where that changes one. */
    fun check() {
        val shows = when {
            hidesWithCard && cardEntity?.let { ctx.store[it] }?.state == "unavailable" -> false
            conditions.any -> conditions.hold { ctx.holds(it, VisibilityCondition.By.BUBBLE) }
            else -> inlineSub || line.wholeText.isNotEmpty() || showsIcon || menu != null
        }
        if (!shows) {
            menu?.close()
            if (opensSlider) openSlider?.dismiss()
            slider?.deactivate()
        }
        val now = if (shows) VISIBLE else GONE
        if (visibility != now) visibility = now
    }

    private val ticking: (EntityState, Long) -> String? = { s, now -> if (content != null && BubbleStateLine.ages(s, content)) text(s, now) else null }
    private fun show(text: String) {
        if (line.wholeText.toString() == text) return
        // A timer's next second is as wide as the one before, and only draws.
        val width = line.naturalWidth()
        line.setLine(text)
        if (line.naturalWidth() != width) requestLayout()
    }

    /** `buildDisplayedState`: the name, then the state line's parts, its first letter a capital. */
    private fun text(s: EntityState?, now: Long): String {
        val name = resolvedName ?: s?.attributes?.get("friendly_name") as? String ?: ""
        val parts = ArrayList<String>()
        if (raw.optBoolean("show_name", false) && name.isNotEmpty() && name != "unknown") parts += name
        if (content != null) parts += BubbleStateLine.parts(s, content, now, ctx.haConfig(), capitalTimes = false, name = name, entityId = entity, answers = answers)
        return parts.joinToString(" · ").replaceFirstChar { it.uppercaseChar() }
    }

    /** `getSubButtonImage`: the entity's picture, unless the sub-button has an icon of its own. */
    private fun pictureOf(s: EntityState): String? {
        if (raw.optBoolean("force_icon", false) || resolvedIcon != null) return null
        return (s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture
    }

    private fun picture(url: String?) {
        pictureWanted = url
        if (url != pictureShown) { pictureShown = null; picture.setImageDrawable(null); picture.visibility = GONE }
        if (url == null) { pictureLoading = null; return }
        val now = android.os.SystemClock.uptimeMillis()
        if (url == pictureShown || url == pictureLoading || (url == pictureFailed && now - pictureFailedAt < PICTURE_RETRY_MS)) return
        pictureLoading = url
        wire.loadPicture(url, this) { bmp ->
            if (pictureWanted != url) return@loadPicture
            pictureLoading = null
            if (bmp == null) { pictureFailed = url; pictureFailedAt = android.os.SystemClock.uptimeMillis(); return@loadPicture }
            pictureShown = url
            picture.setImageBitmap(bmp)
            picture.visibility = VISIBLE
            icon.visibility = GONE
            requestLayout()
        }
    }

    // ---- layout, CSS px (`.bubble-sub-button`: `padding: 0 8px`, its content centered)

    private val hasText get() = line.wholeText.isNotEmpty()
    private val vertical get() = layout == "icon-top" || layout == "icon-bottom"
    private val hasImage get() = picture.visibility == VISIBLE
    private val hasIcon get() = icon.visibility == VISIBLE
    /** `.icon-with-state` and `.icon-without-state`; a picture is 20 px. */
    private val cssIconSize = look.subIconSize()
    private val iconSize get() = when {
        hasImage -> 20f
        !hasIcon -> 0f
        cssIconSize != null -> cssIconSize
        hasText -> 16f
        else -> 20f
    }
    private val gap get() = if (iconSize > 0f && hasText && !vertical) 4f else 0f
    private val fullPicture get() = hasImage && !hasText && arrow == null
    /** `.bubble-dropdown-container`, with the arrow in its middle. */
    private val arrowRoom get() = if (menu == null) 0f else if (!hasText && !showsIcon) 16f else if (arrow == null) 0f else ARROW

    private val inset get() = if (inlineSub) 12f else BubbleSubLayout.PADDING + borderCss
    private var measuredNumberRoom = 0f
    private fun fitNumber() {
        if (slider?.dragging == false && numberRoom != measuredNumberRoom) requestLayout()
    }
    // types/slider/index.js:333-336 always moves nameContainer into sliderInfoWrapper, keeping margin-inline-end: 16px even when empty (styles.css:694).
    private val numberRoom get() = (slider?.number?.textWidth ?: 0f) + if (withInfo) 16f else 0f

    /** Its `max-content` width. */
    fun naturalWidth(): Float {
        val text = if (hasText) line.naturalWidth() / ctx.dp else 0f
        if (inlineSub) {
            val content = 24f + numberRoom + text + gap + iconSize
            // .bubble-sub-button-bottom-container sets --slider-container-min-width.
            return if (button.fill) content else maxOf(if (inBottom) 36f else 96f, content)
        }
        return if (fullPicture) 0f else 2 * inset + if (vertical) maxOf(text, iconSize, arrowRoom) else text + gap + iconSize + arrowRoom
    }

    private var box = BubbleSubLayout.Box(0f, 0f, 0f, 0f)
    private val exactWidth get() = box.w
    private val exactHeight get() = box.h

    /** The box it's about to be measured in, on the card, before its edges snapped to device px. */
    fun exact(b: BubbleSubLayout.Box) {
        // As large as before, but a part of a px along: its text can end on another one.
        if (b.x != box.x || b.w != box.w) forceLayout()
        box = b
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        slider?.measure(widthMeasureSpec, heightMeasureSpec)
        measuredNumberRoom = numberRoom
        val room = (exactWidth - 2 * inset - measuredNumberRoom - if (vertical) 0f else gap + iconSize).coerceAtLeast(0f)
        val natural = if (hasText) line.naturalWidth() / ctx.dp else 0f
        // Where they don't fit, the text and the arrow's box shrink alike (`flex-shrink: 1`), the text from what it holds then.
        // It scrolls once it's half a px too wide, and the box as wide as its parts can come out a rounding error narrower.
        val fits = vertical || natural + arrowRoom <= room + 0.01f
        val held = if (fits || natural * (1f - room / (natural + arrowRoom)) <= 0.5f) natural else line.overflowWidth() / ctx.dp
        arrowWidth = if (fits) arrowRoom else arrowRoom * room / (held + arrowRoom)
        textWidth = if (fits) minOf(natural, room) else room - arrowWidth
        line.subButtonBox(textWidth, natural)
        line.refits = arrowRoom > 0f && held != natural
        // Rounded up, so that a text that fits isn't cut for the part of a px it is wider than the view. One that scrolls ends
        // where its box does, each edge on its device px.
        val at = box.x + textX
        val wide = if (scrolls && natural > textWidth + 0.5f) snap(at + textWidth) - snap(at) else kotlin.math.ceil(textWidth * ctx.dp - 0.01f).toInt()
        nameBox.measure(exactly(wide), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        icon.measure(exactly(dpx(iconSize)), exactly(dpx(iconSize)))
        if (fullPicture) {
            picture.measure(exactly(MeasureSpec.getSize(widthMeasureSpec) - 2 * borderPx), exactly(MeasureSpec.getSize(heightMeasureSpec) - 2 * borderPx))
        } else {
            picture.measure(exactly(dpx(20f)), exactly(dpx(20f)))
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        arrow?.measure(exactly(dpx(ARROW)), exactly(dpx(ARROW)))
    }

    private var textWidth = 0f
    private var arrowWidth = 0f
    private val iconFirst get() = if (vertical) layout == "icon-top" else layout != "icon-right"

    /** Where its content starts, and its text; the arrow is at the text's other end from the icon. */
    private val startX get() = when {
        // `.with-button-info` uses `flex-direction: row-reverse; justify-content: flex-start`, so when the icon + value
        // overflow the content box the icon shifts past the start padding from the end edge (`styles.css:684`).
        withInfo -> minOf(inset, exactWidth - inset - measuredNumberRoom - gap - iconSize)
        inlineSub || atStart -> inset
        else -> (exactWidth - iconSize - gap - textWidth - arrowWidth) / 2f
    }
    private val textX get() = if (vertical) (exactWidth - textWidth) / 2f else if (iconFirst) startX + iconSize + gap else startX + arrowWidth

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = pageRtl(this)
        // Snapped where it stands on the card, as GeckoView does, not within the button.
        fun put(v: View, x: Float, y: Float, w: Float, h: Int = v.measuredHeight) {
            if (v.visibility == GONE) return
            // The slider's reversed info row anchors the name's inline start beside the icon. Its
            // measured line rounds outwards, so place that edge first or the gap can lose a pixel.
            val left = when {
                !rtl -> snap(box.x + x) - snap(box.x)
                withInfo && v === line -> snap(box.x + box.w) - snap(box.x + x) - v.measuredWidth
                else -> snap(box.x + box.w) - snap(box.x + x + w)
            }
            val top = snap(box.y + y) - snap(box.y)
            v.layout(left, top, left + v.measuredWidth, top + h)
        }
        slider?.layout(0, 0, width, height)
        val mark: View = if (hasImage) picture else icon
        if (fullPicture) {
            picture.oval = subRadius == BubbleLook.ROUND
            picture.cornerRadius = radius * ctx.dp
            if (borderPx > 0) {
                picture.layout(borderPx, borderPx, (r - l - borderPx).coerceAtLeast(borderPx), (b - t - borderPx).coerceAtLeast(borderPx))
            } else {
                picture.layout(0, 0, r - l, b - t)
            }
            return
        }
        if (hasImage) {
            picture.oval = true
            picture.cornerRadius = 0f
        }
        val size = iconSize
        // One line's exact height; two lines', as measured.
        val height = if (!hasText) 0f else if (line.lineCount > 1) line.measuredHeight / ctx.dp else lineHeight * ctx.theme.fontScale
        // GeckoView snaps the text's baseline to the screen, not its box.
        fun text(x: Float, y: Float, room: Float = height) {
            if (!hasText) return
            val top = snap(box.y + y)
            val h = if (nameBox === line) line.measuredHeight else snap(box.y + y + room) - top
            put(nameBox, x, y, textWidth, h)
            val baseline = floor((box.y + y) * ctx.dp + line.exactBaseline() + 0.5f).toInt()
            line.offsetTopAndBottom(baseline - (if (nameBox === line) snap(box.y) else top) - line.baseline - line.top)
        }
        if (vertical) {
            // components/sub-button/styles.css: even a hidden arrow leaves a 36 px dropdown.
            // It and the name shrink in proportion. Only the icon keeps its full height.
            val dropdown = if (menu == null) 0f else 36f
            val scale = if (menu == null) 1f else ((exactHeight - 2 * borderCss - size) / (height + dropdown)).coerceIn(0f, 1f)
            val label = height * scale
            val slot = dropdown * scale
            val y = (exactHeight - size - label - slot) / 2f
            val labelY = y + if (iconFirst) size else slot
            put(mark, (exactWidth - size) / 2f, if (iconFirst) y else labelY + label, size)
            text(textX, labelY, label)
            arrow?.let {
                val slotY = if (iconFirst) labelY + label else y
                put(it, (exactWidth - ARROW) / 2f, slotY + (slot - ARROW) / 2f, ARROW)
            }
        } else {
            val x = startX
            val textAt = textX
            put(mark, if (iconFirst) x else textAt + textWidth + gap, (exactHeight - size) / 2f, size)
            text(textAt, (exactHeight - height) / 2f)
            arrow?.let { put(it, (if (iconFirst) textAt + textWidth else x) + (arrowWidth - ARROW) / 2f, (exactHeight - ARROW) / 2f, ARROW) }
        }
    }

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
    private fun dpx(css: Float) = (css * ctx.dp).roundToInt()
    private fun snap(css: Float): Int = floor(css * ctx.dp + 0.5f).toInt()

    private companion object {
        const val ARROW = 24f
        /** `show_arrow ?? true`, false to JavaScript. */
        val NO_ARROW = setOf<Any?>(false, 0, "")
        /** CSS's `ease`. */
        val EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    }
}

/**
 * Draws a sub-button's entity picture center-cropped into an oval or rounded rect via a cached [BitmapShader]: works
 * identically on API 23–35 (including non-square 50% ovals where `Outline.setOval` cannot clip before API 33) and
 * inherits the full outer corner radius (`border-radius: inherit` on `.image-full`).
 */
private class SubButtonPictureView(context: android.content.Context) : ImageView(context) {
    var oval: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var cornerRadius: Float = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    private var bmp: Bitmap? = null
    private var shader: BitmapShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cropMatrix = Matrix()
    private val bounds = RectF()
    private var matrixW = -1
    private var matrixH = -1

    override fun setImageBitmap(bm: Bitmap?) {
        bmp = bm
        shader = bm?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        paint.shader = shader
        matrixW = -1
        super.setImageBitmap(bm)
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        if (drawable == null) {
            bmp = null
            shader = null
            paint.shader = null
            matrixW = -1
        }
        super.setImageDrawable(drawable)
    }

    override fun onDraw(canvas: Canvas) {
        val b = bmp ?: return
        val s = shader ?: return
        val w = width; val h = height
        if (w <= 0 || h <= 0 || b.width <= 0 || b.height <= 0) return
        if (w != matrixW || h != matrixH) {
            matrixW = w; matrixH = h
            val bw = b.width.toFloat(); val bh = b.height.toFloat()
            val scale = maxOf(w / bw, h / bh)
            cropMatrix.setScale(scale, scale)
            cropMatrix.postTranslate((w - bw * scale) * 0.5f, (h - bh * scale) * 0.5f)
            s.setLocalMatrix(cropMatrix)
            bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        }
        if (oval) canvas.drawOval(bounds, paint) else canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, paint)
    }
}
