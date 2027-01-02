/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.enablePressFeedback
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.tileRowHeightCss
import dev.glassworks.ui.Inter
import org.json.JSONArray
import java.util.Locale
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.displayLongerPx
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.model.truthyText

/**
 * Native HA `area` card, as HA 2026's `hui-area-card` draws it. The default (`display_type: picture`) is a header
 * that takes the card's spare height (16:9 outside a grid) over a tile row. The header shows the area's picture,
 * the first camera of the area (`display_type: camera`), or else the area's icon, 48 px, on the tile color at 12%.
 * The tile row is the area's icon (`mdi:texture-box` without one) and its name, with the `sensor_classes` line
 * under it. `display_type: compact` keeps only the tile row (`vertical` stacks it). Active `alert_classes` sit as
 * orange boxes over the header, or as a badge on the icon when compact. The area itself (name, icon, picture,
 * temperature and humidity sensors) and its entities come from HA's registries ([HaDisplay]). [AreaControls] shares the tile's feature slots.
 */
class AreaCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), LaysOutFromOriginY {
    /** How far inside the card's painted border its container starts, less than 0 past it: its margin is the CSS border's. */
    internal val containerOverPx: Float get() = laidBorderPx - cardTheme.cardBorderWidthDp * ctx.dp

    private val raw = config.raw
    private val areaId = raw.text("area").orEmpty()
    private val displayType = AreaCardConfig.displayType(raw)
    private val vertical = displayType == "compact" && raw.optBoolean("vertical", false)
    private val hasFixedInfoHeight = HaRelease.has(HaChange.TILE_FIXED_INFO_HEIGHT, ctx.haConfig())
    // hui-area-card.ts: only compact in a sections grid (rows !== "auto") reserves ha-tile-container's fixed info block.
    private val fixedInfo = vertical && ctx.cardLayout == "grid" &&
        hasFixedInfoHeight &&
        raw.optJSONObject("grid_options")?.opt("rows") != "auto"
    private val sensorClasses = strings(raw.optJSONArray("sensor_classes"))
    private val alertClasses = strings(raw.optJSONArray("alert_classes"))
    private val excluded = strings(raw.optJSONArray("exclude_entities")).toSet()
    private fun iconColor() = HaStateColor.cssColor(ctx, raw.truthyText("color")) ?: ctx.iconInk
    private var tileColor = iconColor()
    private val ratio = PictureAspect.parse(raw.opt("aspect_ratio") as? String)

    private val header = FrameLayout(ctx.context)
    private val sized = SizedPicture(ctx, header) {
        PictureBox(header.width, header.height, fills = true, most = resources.displayLongerPx)
    }
    private val headerIcon = MdiIconView(ctx.context)
    private val picture: ImageView = PhotoView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = GONE }
    private val cameraView = if (displayType == "camera") AreaCamera(ctx, this, !ctx.scope.lookOnly && raw.text("camera_view") == "live") else null
    private val alerts = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
    }
    private val tileIcon = MdiIconView(ctx.context)
    private val badge = FrameLayout(ctx.context).apply {
        visibility = GONE
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ALERT_ORANGE) }
    }
    private val badgeIcon = MdiIconView(ctx.context)
    // ha-tile-info's lines: `text-overflow: ellipsis; overflow: hidden; white-space: nowrap` (ha-tile-info.ts:130-138).
    private val style = TileInfoStyle(ctx)
    private val nameView = style.primary.let { extLabel(ctx, ctx.scaledSp(it.size), it.color, it.weight, cut = true) }
    private val secondaryView = style.secondary.let { extLabel(ctx, ctx.scaledSp(it.size), it.color, it.weight, cut = true) }

    /** The area's entities the card reads (sensors, alerts, its camera), for the state changes it follows. Read on the store's thread. */
    @Volatile private var watched: Set<String> = emptySet()

    /** How often it worked out what it shows (tests). */
    internal var renders = 0
        private set
    private var pictureUrl: String? = null

    /**
     * The header's own `image_tap_action` (more-info on the camera for `display_type: camera`), or null for the card's.
     * Declared before `init`, which sets it.
     */
    private var headerTap: ActionConfig? = null

    private val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val tileRowView: LinearLayout
    private val controls: AreaControls

    init {
        style.follow(nameView, secondaryView)
        ctx.onColors(tileIcon) {
            tileColor = iconColor()
            tileIcon.tintColor = tileColor
            headerIcon.tintColor = tileColor
            if (picture.visibility != VISIBLE && cameraView == null) header.setBackgroundColor(CardSurface.withAlpha(tileColor, 0.12f))
        }
        if (displayType != "compact") {
            header.setBackgroundColor(CardSurface.withAlpha(tileColor, 0.12f))
            header.addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            header.addView(headerIcon, FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.CENTER))
            cameraView?.let { header.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            header.addView(alerts, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
            col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        controls = AreaControls(ctx, raw, tileRow())
        tileRowView = controls.container
        col.addView(tileRowView, LinearLayout.LayoutParams(MATCH_PARENT, if (displayType == "compact") 0 else WRAP_CONTENT,
            if (displayType == "compact") 1f else 0f))
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // HA: `tap_action` defaults to none (`navigation_path` makes it navigate); the header has its own
        // `image_tap_action` (more-info on the camera for display_type camera), else the card's.
        val nav = raw.text("navigation_path")
        val tap = when {
            raw.has("tap_action") -> ActionConfig.parse(raw.actionOf("tap_action"), "none")
            nav != null -> ActionConfig("navigate", navigationPath = nav)
            else -> ActionConfig("none")
        }
        val imageTap = when {
            raw.has("image_tap_action") -> ActionConfig.parse(raw.actionOf("image_tap_action"), "none")
            displayType == "camera" -> ActionConfig("more-info")
            else -> null
        }
        if (tap.action != "none") {
            isClickable = true
            setGuardedClickListener { ctx.performAction(tap, null) }
            enablePressFeedback()
        }
        val fallback = HaRelease.has(HaChange.AREA_IMAGE_ACTION, ctx.haConfig())
        val own = imageTap?.takeIf { it.action != "none" }
        if (displayType != "compact" && (own != null || (fallback || imageTap == null) && tap.action != "none")) {
            headerTap = own
            header.isClickable = true
            header.setGuardedClickListener {
                // A camera may have appeared or gone away since the card was built.
                val camera = cameraEntity()
                if (own != null && (!fallback || own.action != "more-info" || !own.entity.isNullOrEmpty() || camera != null)) {
                    ctx.performAction(own, camera)
                } else ctx.performAction(tap, null)
            }
        }

        // Off screen it waits, and a burst of changes renders once ([observeAny]).
        observeAny({ it in watched }) { render() }
        // The area and its entities arrive with HA's registries: the store renotifies its listeners then. Its first call is the first render.
        observe(EntityStore.DISPLAY_KEY) { render() }
    }

    override fun onCardFailed() {
        cameraView?.bind(null)
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        cameraView?.paused = paused
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (displayType != "compact") {
            // In a grid the header takes the height the row leaves; elsewhere it keeps the aspect ratio (16:9).
            val lp = header.layoutParams as LinearLayout.LayoutParams
            val grid = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            val innerWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val h = if (grid) 0 else (innerWidth / ratio).roundToInt()
            val w = if (grid) 1f else 0f
            if (lp.height != h || lp.weight != w) { lp.height = h; lp.weight = w }
            // ha-tile-container subtracts the CSS border variable from both ends of its row,
            // not the painted border. At 1.5x the two margins total 3 device px. Snap the row
            // and header ends separately so the row overlaps the bottom of the picture.
            val margin = cardTheme.cardBorderWidthDp * ctx.dp
            val over = margin.roundToInt()
            (col.layoutParams as LayoutParams).bottomMargin = -over
            (tileRowView.layoutParams as LinearLayout.LayoutParams).topMargin = over - (2 * margin).roundToInt()
            clipToPadding = false
        }
        // ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }`: the row runs over the
        // card's side borders, as Vitro's tile and alert rows do (they lay out from the card's outer edge). Inset by the
        // border, the icon and name sat a device px right of HA's at 1.5 (s-area-display_type-compact).
        // Inside a border thicker than the variable's, it starts where the container does.
        val over = containerOverPx
        val near = kotlin.math.floor(over + 0.5f).toInt()
        val far = -kotlin.math.floor(-over + 0.5f).toInt()
        val side = -drawnBorderPx + if (near > 0 || over <= -1f) near else 0
        (tileRowView.layoutParams as LinearLayout.LayoutParams).takeIf { it.leftMargin != side || it.rightMargin != side }?.let {
            it.leftMargin = side; it.rightMargin = side
        }
        if (displayType == "compact") {
            // The compact tile's negative margins extend its controls to the outer card edges.
            // They pass the snapped border by a fraction of a px: snapped at each end, as the tile's container is.
            (col.layoutParams as LayoutParams).apply {
                val inset = contentInsets
                topMargin = near - inset[1]
                bottomMargin = far - inset[3]
            }
            (controls.container as? CssColumn)?.around(over, near, far)
            clipToPadding = false
        }
        // The feature's track is a share of `.container`, which card_mod's `ha-card` padding insets.
        controls.measure(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - 2 * side)
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // Without controls the row is the card's own, not in a [FeatureColumn].
        if (displayType == "compact") tileRowView.keepMinimumHeight()
    }

    override fun layOutFromOriginY() {
        if (controls.hasFeatures) readTrendGraphOrigins()
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        layOutFromOriginY()
        if (displayType == "compact" || headerIcon.visibility != VISIBLE) return
        // The flex center in .picture .icon-container uses the unrounded track width.
        val dp = ctx.dp
        val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
            ?.takeIf { kotlin.math.abs(it - width) < 1f } ?: width.toFloat()
        val inner = header.width + (track - width)
        val x = GeckoSnap.centeredTop(0, GeckoSnap.au(inner, dp), headerIcon.width, dp)
        val y = GeckoSnap.centeredTop(0, GeckoSnap.au(header.height.toFloat(), dp), headerIcon.height, dp)
        headerIcon.offsetLeftAndRight(x - headerIcon.left)
        headerIcon.offsetTopAndBottom(y - headerIcon.top)
    }

    /** ha-tile-container: a 36 px icon 10 px in, the name 14 px / 500 and the sensors line, 56 px tall. */
    private fun tileRow(): LinearLayout {
        val pad = ctx.px(10f)
        val row = MirrorLinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // ha-tile-container .vertical side padding: 10 px <= 2026.5, 0 in 2026.6–2026.7 (a147fc4fe), 8 px from 2026.8 (799109031).
            val sidePad = when {
                hasFixedInfoHeight -> ctx.px(8f)
                HaRelease.has(HaChange.TILE_VERTICAL_ZERO_SIDE_PADDING, ctx.haConfig()) -> 0
                else -> pad
            }
            if (vertical) setPadding(sidePad, pad, sidePad, pad) else setPadding(pad, 0, pad, 0)
            minimumHeight = ctx.px(ctx.tileRowHeightCss())
            clipChildren = false
            clipToPadding = false
        }
        val iconPad = ctx.px(6f)
        val iconFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(tileIcon, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { setMargins(iconPad, iconPad, iconPad, iconPad) })
            badge.addView(badgeIcon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
            addView(badge, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
                topMargin = -ctx.px(3f); rightMargin = -ctx.px(3f)
            })
        }
        row.addView(iconFrame, LinearLayout.LayoutParams(ctx.px(36f), ctx.px(36f)).apply {
            if (vertical) bottomMargin = ctx.px(if (fixedInfo) 2f else 10f) else marginEnd = ctx.px(10f)
        })
        val info = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (fixedInfo) Gravity.CENTER else if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            if (fixedInfo) minimumHeight = ctx.px(48f)
            for (t in listOf(nameView, secondaryView)) {
                if (t is GeckoCutText) t.pageParagraph = true
                t.maxLines = 1
                t.ellipsize = TextUtils.TruncateAt.END
                t.gravity = Gravity.CENTER_VERTICAL or when {
                    vertical -> Gravity.CENTER_HORIZONTAL
                    rtlByHand(t) -> Gravity.RIGHT
                    else -> Gravity.START
                }
            }
            if (fixedInfo) {
                nameView.maxLines = 2
                // ha-tile-info.twoline > [slot="primary"]: white-space: normal; overflow-wrap: anywhere.
                nameView.cssWrap()
            }
            nameView.setCssLetterSpacing(style.primary.spacingEm)
            secondaryView.setCssLetterSpacing(style.secondary.spacingEm)
            val w = if (vertical) WRAP_CONTENT else MATCH_PARENT
            addView(nameView, LinearLayout.LayoutParams(w, if (fixedInfo) ctx.px(32f) else (ctx.scaledSp(style.primary.line) * ctx.dp).roundToInt()))
            addView(secondaryView, LinearLayout.LayoutParams(w, (ctx.scaledSp(style.secondary.line) * ctx.dp).roundToInt()).apply {
                if (fixedInfo) topMargin = ctx.px(2f)
            })
        }
        row.addView(info, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))
        return row
    }

    private fun render() {
        renders++
        val area = HaDisplay.areas[areaId]
        // hui-area-card: hui-warning instead of the card for an area Home Assistant doesn't have, deleted while it's on
        // screen too. Until the area list is in, the card waits under the area's id.
        if (showEntityNotFound(area == null && HaDisplay.areasIn, HaText.ui("ui.card.area.area_not_found"))) return
        // hui-area-card: `this._config.name || computeAreaName(area)`, so an empty name is the area's.
        nameView.text = config.name(null)?.ifEmpty { null } ?: area?.name ?: areaName(config)
        // ha-tile-info.twoline: --_tile-info-fixed-primary-line-height: var(--ha-space-4) (fixed 16 px, unscaled by fontScale) inside the 32 px box.
        if (fixedInfo && nameView.text.isNotEmpty()) lineBox(ctx, nameView, 16f / ctx.theme.fontScale, 1f, cumulative = true)
        val icon = area?.icon
        tileIcon.setIcon(icon ?: "mdi:texture-box", tileColor)
        icon?.let { headerIcon.setIcon(it, tileColor) }

        val ids = if (area != null) HaDisplay.areaEntityIds(areaId) else emptyList()
        // Before any of them is read: a change from here on is told.
        watched = (ids + controls.explicit + listOfNotNull(area?.temperatureEntityId, area?.humidityEntityId, headerTap?.entity)).toSet()
        val members = ids.filter { it !in excluded }
        val sensors = sensorLine(area, members)
        secondaryView.text = sensors
        if (fixedInfo) {
            // ha-tile-info still keeps an empty secondary slot in its 2 px gap when sensors is empty, keeping the
            // 32 px primary centered 7 px into the 48 px info block (same as TileCard's emptySecondary).
            val lp = secondaryView.layoutParams as LinearLayout.LayoutParams
            val wantH = if (sensors.isEmpty()) 0 else (ctx.scaledSp(style.secondary.line) * ctx.dp).roundToInt()
            if (lp.height != wantH) { lp.height = wantH; secondaryView.requestLayout() }
            secondaryView.visibility = VISIBLE
        } else {
            secondaryView.visibility = if (sensors.isEmpty()) GONE else VISIBLE
        }
        val active = activeAlerts(members)
        if (displayType == "compact") {
            badge.visibility = if (active.isEmpty()) GONE else VISIBLE
            active.firstOrNull()?.let { badgeIcon.setIcon(MdiIcons.resolveIconName(null, it), Color.WHITE) }
        } else {
            renderAlerts(active)
        }
        // HA selects the camera independently of the sensor and alert exclusions.
        val camera = cameraEntity(ids)
        controls.bind(members, excluded, area != null)
        if (displayType != "compact") {
            showPicture(if (camera == null) area?.picture else null)
            cameraView?.bind(camera)
            // `.icon-container::before`: the tint is the icon's, and a camera has none behind it (#4466).
            if (camera != null) header.background = null
            else if (picture.visibility != VISIBLE) header.setBackgroundColor(CardSurface.withAlpha(tileColor, 0.12f))
            headerIcon.visibility = if (camera == null && icon != null && picture.visibility != VISIBLE) VISIBLE else GONE
        }
        contentDescription = listOf(nameView.text, sensors).filter { it.isNotEmpty() }.joinToString(", ")
        // The header's own button (`.picture`, role="button") has no name on HA's page: TalkBack reads it after what
        // it opens, the camera's More Info for a camera area, else (or while that camera isn't known) the area, as
        // the card does.
        if (header.isClickable) {
            val own = headerTap
            val target = if (own?.action == "more-info") own.entity ?: camera else null
            header.contentDescription = target?.let { ctx.store[it]?.displayName } ?: nameView.text
        }
    }

    private fun renderAlerts(active: List<EntityState>) {
        alerts.removeAllViews()
        for ((i, s) in active.withIndex()) {
            val box = FrameLayout(ctx.context).apply {
                background = GradientDrawable().apply { cornerRadius = ctx.px(12f).toFloat(); setColor(ALERT_ORANGE) }
                addView(MdiIconView(ctx.context).apply { setIcon(MdiIcons.resolveIconName(null, s), Color.WHITE) },
                    LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER))
            }
            alerts.addView(box, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { if (i > 0) marginStart = ctx.px(8f) })
        }
    }

    /** The picture the card wants, one that failed too: it may still come, once Home Assistant is back. */
    private var pictureWanted: String? = null

    private fun showPicture(url: String?) {
        pictureWanted = url
        if (url == pictureUrl) return
        pictureUrl = url
        // The look with no picture for one not fetched now ([PictureFallback]): one that failed (or an SVG Vitro doesn't
        // draw) within the minute, which a later render asks for again.
        if (url == null || PictureFallback.skip(url)) {
            sized.clear()
            picture.setImageDrawable(null)
            picture.visibility = GONE
            header.setBackgroundColor(CardSurface.withAlpha(tileColor, 0.12f))
            if (url != null) pictureUrl = null
            return
        }
        val gen = PictureFallback.started()
        sized.load(url) { bmp ->
            PictureFallback.ended(url, gen, bmp)
            if (pictureWanted != url) return@load
            if (bmp != null) {
                pictureUrl = url
                picture.setImageBitmap(bmp)
                picture.visibility = VISIBLE
                headerIcon.visibility = GONE
                header.background = null
            } else {
                // Failed: no older picture stays on screen, the fallback look comes back, and the next render of the
                // same picture tries again.
                picture.setImageDrawable(null)
                picture.visibility = GONE
                headerIcon.visibility = if (HaDisplay.areas[areaId]?.icon != null) VISIBLE else GONE
                header.setBackgroundColor(CardSurface.withAlpha(tileColor, 0.12f))
                pictureUrl = null
            }
        }
    }

    /** The area's first camera, for `display_type: camera`. */
    private fun cameraEntity(ids: List<String> = HaDisplay.areaEntityIds(areaId)): String? =
        if (displayType != "camera" || HaDisplay.areas[areaId] == null) null
        else ids.firstOrNull { it.startsWith("camera.") && ctx.store[it] != null }

    /** The `sensor_classes` line: per class, the area's temperature/humidity sensor, else the median (or sum). */
    private fun sensorLine(area: HaDisplay.Area?, members: List<String>): String {
        if (area == null || sensorClasses.isEmpty()) return ""
        return sensorClasses.mapNotNull { cls -> sensorValue(cls, area, members) }.filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private fun sensorValue(cls: String, area: HaDisplay.Area, members: List<String>): String? {
        val own = when (cls) { "temperature" -> area.temperatureEntityId; "humidity" -> area.humidityEntityId; else -> null }
        if (own != null) {
            val s = ctx.store[own] ?: return ""
            return if (s.isUnavailable) "" else s.formattedState()
        }
        val values = ArrayList<Double>()
        var unit: String? = null
        val devicesWithValues = HashSet<String>()
        for (id in members) {
            if (!id.startsWith("sensor.")) continue
            val s = ctx.store[id] ?: continue
            if (s.deviceClass != cls || s.isUnavailable || !s.numericFromAttributes) continue
            val v = s.state.toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            if (unit == null) unit = s.unit
            if (s.unit == unit) {
                values += v
                HaDisplay.registry[id]?.deviceId?.let { devicesWithValues += it }
            }
        }
        // HA also reads climate (and humidifier) entities' current temperature / humidity, once per device.
        val attr = ATTRIBUTE_SOURCES[cls]
        if (attr != null) {
            for (id in members) {
                val dom = id.substringBefore('.')
                val attribute = attr[dom] ?: continue
                if (HaDisplay.registry[id]?.deviceId?.let { it in devicesWithValues } == true) continue
                val v = (ctx.store[id]?.attributes?.get(attribute) as? Number)?.toDouble()
                    ?: (ctx.store[id]?.attributes?.get(attribute) as? String)?.toDoubleOrNull() ?: continue
                if (unit == null) unit = if (cls == "temperature") ThermostatCardView.temperatureUnit(ctx) else "%"
                values += v
            }
        }
        if (values.isEmpty()) return null
        val value = if (cls in SUM_CLASSES) values.sum() else median(values)
        return formatWithUnit(value, unit)
    }

    /** Per `alert_classes` entry, the first of the area's binary sensors of that class that is on. */
    private fun activeAlerts(members: List<String>): List<EntityState> {
        if (alertClasses.isEmpty()) return emptyList()
        return alertClasses.mapNotNull { cls ->
            members.asSequence().filter { it.startsWith("binary_sensor.") }.mapNotNull { ctx.store[it] }
                .firstOrNull { it.deviceClass == cls && it.state == "on" }
        }
    }

    companion object {
        private val ALERT_ORANGE = 0xFFFF9800.toInt()
        private val SUM_CLASSES = setOf("power", "apparent_power", "reactive_power", "energy", "reactive_energy",
            "current", "gas", "monetary", "volume", "water")
        private val ATTRIBUTE_SOURCES = mapOf(
            "temperature" to mapOf("climate" to "current_temperature"),
            "humidity" to mapOf("climate" to "current_humidity", "humidifier" to "current_humidity"),
        )

        /** The card's `name`, else the area id in words (`living_room` → `Living room`), until HA's registry is in. */
        fun areaName(config: CardConfig): String =
            config.name(null)?.ifEmpty { null } ?: (config.raw.text("area") ?: "Area")
                .replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

        internal fun median(values: List<Double>): Double {
            val s = values.sorted()
            return if (s.size % 2 == 0) (s[s.size / 2] + s[s.size / 2 - 1]) / 2 else s[s.size / 2]
        }

        /** HA's `formatNumberWithUnit` (at most one decimal), with `blankBeforeUnit`. */
        internal fun formatWithUnit(value: Double, unit: String?): String {
            // Intl's halfExpand on the number's exact value: 0.25 → 0.3, 21.45 (21.4499…) → 21.4.
            val n = HaDisplay.formatValue(value, 1)
            return if (unit.isNullOrEmpty()) n else n + HaFormat.blankBeforeUnit(unit) + unit
        }

        private fun strings(arr: JSONArray?): List<String> =
            if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { if (arr.isNull(it)) null else arr.optString(it).ifEmpty { null } }
    }
}

// ---------------------------------------------------------------------------------------------
// picture-elements
// ---------------------------------------------------------------------------------------------

internal object AreaCardSpec : CardSpec(
    type = "area",
    build = { AreaCardView(ctx, card) },
    masonry = MasonrySize.Static {
        val compact = AreaCardConfig.displayType(raw) == "compact"
        1 + (if (compact) (if (raw.optBoolean("vertical")) 1 else 0) else 2) + areaFeatureLayout(raw).second
    },
    gridDefaults = { areaGridSize(raw, minimum = false) },
    gridMinimums = { areaGridSize(raw, minimum = true) },
    fullHeight = true,
    configError = { if (!truthy("area")) "Specify an area" else null },
)
