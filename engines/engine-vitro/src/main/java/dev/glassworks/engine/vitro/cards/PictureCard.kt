/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.hasConfiguredAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import java.util.Locale
import kotlin.math.abs
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize
import org.json.JSONArray

/**
 * Native HA `picture`, `picture-entity`, and `picture-glance` card.
 * With `camera_view: live` it plays the camera as HA's `ha-camera-stream` does while it's on screen (WebRTC, HLS or
 * MJPEG, [LiveCameraFeed]) over a still, falling back to a snapshot every [LiveCameraFeed.POLL_MS] when no stream
 * plays (no badge: HA draws none). A `camera.*` source without it (`auto`, HA's default) shows a snapshot refreshed
 * every [LiveCameraFeed.SNAPSHOT_MS], as HA's `hui-image` does.
 * A `picture-glance` with `entities` gets HA's row of tappable entity icons on the right of its caption bar.
 */
class PictureCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val img = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    /**
     * The bar's name or title, `white-space: nowrap; text-overflow: ellipsis`, cut where GeckoView cuts it: a narrow
     * picture-glance's title shows its first letters clipped where no letter fits before the "…"
     * (x-census-picture-glance-camera-ids-titled at 150 px: "F", not a lone "…").
     */
    private val caption = GeckoCutText(ctx.context).apply {
        val scaled = ctx.scaledSp(13f)
        textSize = scaled
        setTextColor(Color.WHITE)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** The footer's state, at the end when the name shows too. */
    private val stateCaption = textView(ctx, 16f, Color.WHITE, Inter.REGULAR).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }
    private val cameraImage = config.raw.text("camera_image")
    /** Where the picture comes from: `camera_image` when set (the entity keeps the caption and actions), else the entity. */
    private val pictureSource: String? = cameraImage ?: config.entity
    private val stream = config.raw.optString("camera_view") == "live"
    private val liveEntityId: String? = pictureSource
        ?.takeIf { stream || it.startsWith("camera.") }
    private val isLive = liveEntityId != null
    private var latestPicture: String? = null
    /** The live players' views, over [img] and under the caption bar. */
    private val streamHost = FrameLayout(ctx.context)
    private val feed: LiveCameraFeed? = liveEntityId?.let { id ->
        LiveCameraFeed(
            ctx, id, { latestPicture },
            stream = stream,
            host = streamHost,
            fitMode = config.raw.optString("fit_mode").ifEmpty { null },
            onVideoSize = { w, h -> takeAspect(w, h) },
            cardType = config.type,
            still = img,
        ) { bmp -> showBitmap(bmp) }
    }

    /** Its camera's feed, or null. Tests. */
    internal val feedForTests: LiveCameraFeed? get() = feed

    /** Whether HA's camera placeholder shows in place of the picture. Tests. */
    internal val placeholderShownForTests: Boolean get() = placeholder?.visibility == VISIBLE

    /**
     * hui-image's `ha-camera-placeholder` (20261125.5, HA #56271): while the `camera_image` camera is unavailable, a 40 px
     * video-off icon in the secondary text color on `--ha-color-fill-neutral-normal-resting` takes the picture's box (its
     * ratio, else the last picture's height, else 16:9), and no picture is asked for until the camera is back.
     */
    private val placeholder = (cameraImage ?: liveEntityId?.takeUnless { stream })?.let { cameraPlaceholder(ctx) }
    private var cameraUnavailable = false

    private fun setCameraUnavailable(unavailable: Boolean, picture: String?) {
        if (unavailable == cameraUnavailable) return
        cameraUnavailable = unavailable
        placeholder?.visibility = if (unavailable) VISIBLE else GONE
        img.visibility = if (unavailable) INVISIBLE else VISIBLE
        streamHost.visibility = if (unavailable) INVISIBLE else VISIBLE
        // Back: the feed's first snapshot reads the picture it came back with (the picture's own observer runs after this one).
        if (!unavailable) latestPicture = picture
        if (unavailable) feed?.stop() else followShown()
    }

    /** Width / height from `aspect_ratio` when it is a string HA's `parseAspectRatio` accepts, else null. */
    private val configuredAspect: Float? = parseAspectRatioOrNull(config.raw.opt("aspect_ratio"))
    /** Width / height fallback before a natural-aspect image loads (HA's 56.25% / 16:9). */
    private val aspect: Float = configuredAspect ?: DEFAULT_ASPECT
    /** `state_filter`: a CSS filter per state. */
    private val stateFilters: JSONObject? = config.raw.optJSONObject("state_filter")
    /**
     * Without a valid `aspect_ratio`, hui-image is the image at full width and its own shape once it has loaded:
     * picture, picture-entity and picture-glance alike.
     */
    private val naturalAspect = configuredAspect == null
    private var imageAspect: Float? = null

    /**
     * hui-picture-entity-card in a section's slot of a fixed number of rows (`layout === "grid"`, and the rows hui-card
     * reads: `grid_options.rows` a number, else, without `grid_options`, `layout_options.grid_rows`). `ha-card` is
     * `height: 100%` of the slot (`min-height: 75px`, `overflow: hidden`) and `hui-image` fills it (`object-fit: cover`).
     */
    private val fixedRowsSlot: Boolean = config.type == "picture-entity" && ctx.cardLayout == "grid" && run {
        val grid = config.raw.optJSONObject("grid_options")
        if (grid != null) grid.opt("rows") is Number else config.raw.optJSONObject("layout_options")?.opt("grid_rows") is Number
    }

    /**
     * The image's shape in [fixedRowsSlot], or null to fill the card: the card's `aspect_ratio` (when HA's
     * `parseAspectRatio` accepts it), unless `grid_options.rows` is a number (`ignoreAspectRatio`). A legacy
     * `layout_options.grid_rows` sizes only the slot (hui-card migrates it for the grid, not the card's config), so
     * there hui-image keeps its `.ratio` box, from the top, clipped by the card.
     */
    private val slotAspect: Float? = configuredAspect?.takeIf {
        fixedRowsSlot && config.raw.optJSONObject("grid_options")?.opt("rows") !is Number
    }

    /**
     * hui-image's filter: the card's `state_filter` for the state, else `grayscale(100%)` while the entity is missing
     * or closed / locked / off.
     */
    private fun applyStateFilter(s: EntityState?) {
        val state = s?.state ?: "unavailable"
        val configured = stateFilters?.optString(state)?.takeIf { it.isNotBlank() }
        val css = configured ?: if (s == null || state in STATES_OFF) "grayscale(100%)" else null
        val filter = CssFilter.matrix(css)?.let { android.graphics.ColorMatrixColorFilter(it) }
        img.colorFilter = filter
        // hui-image filters its whole container, the live video included: its players draw in the window (a
        // TextureView, or MJPEG's image), so the stream host's layer carries the filter to them.
        if (isLive) {
            if (filter != null) {
                streamHost.setLayerType(LAYER_TYPE_HARDWARE, android.graphics.Paint().apply { colorFilter = filter })
            } else if (streamHost.layerType != LAYER_TYPE_NONE) {
                streamHost.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
    }

    private fun showBitmap(bmp: android.graphics.Bitmap) {
        if (!cameraUnavailable) placeholder?.visibility = GONE
        img.setImageBitmap(bmp)
        takeAspect(bmp.width, bmp.height)
    }

    /** Without `aspect_ratio` the card takes the picture's shape: the still's, then the live video's. */
    private fun takeAspect(width: Int, height: Int) {
        if (!naturalAspect || width <= 0 || height <= 0) return
        val a = width.toFloat() / height
        if (imageAspect == null || kotlin.math.abs(imageAspect!! - a) > 0.01f) {
            imageAspect = a
            requestLayout()
        }
    }

    init {
        addView(img, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (isLive) addView(streamHost, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        placeholder?.let { error ->
            addView(error, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // A timed-out still shows the camera error without stopping the next refresh.
            if (!stream) feed?.onSnapshotError = { error.visibility = VISIBLE }
        }
        // Before the picture's own observers, so they see whether the camera is there.
        // From 2026.12 (HaChange.CAMERA_PLACEHOLDER): an older Home Assistant keeps asking for the picture.
        if (placeholder != null) cameraImage?.let { cam -> observe(cam) { s -> setCameraUnavailable(s?.state == "unavailable", s?.entityPicture) } }
        val showName = config.raw.defaultOn("show_name")
        val showState = config.raw.defaultOn("show_state")
        val glanceEntities = if (config.type == "picture-glance") config.entities().filter { it.isEntity } else emptyList()
        if (config.type == "picture-entity" && (showName || showState)) {
            // hui-picture-entity-card's footer: 16 px white text on rgba(0,0,0,.3), 16 px padding; name and state
            // spread apart, or one of them centered (`.single`).
            caption.textSize = ctx.scaledSp(16f)
            caption.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(16f))
            caption.gravity = Gravity.CENTER_VERTICAL or if (showName && showState) Gravity.START else Gravity.CENTER_HORIZONTAL
            val bar = if (showName && showState) {
                // `.footer.both`: the footer's ellipsis is on a flex container, which never draws one; its name and
                // state keep their whole width and, past the footer, are clipped at its padding box (PictureFooterBoth).
                caption.ellipsize = null
                PictureFooterBoth(ctx.context).apply {
                    addView(caption, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                    addView(stateCaption, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                }
            } else {
                FrameLayout(ctx.context).apply { addView(caption, LayoutParams(MATCH_PARENT, ctx.px(48f))) }
            }
            bar.setBackgroundColor(0x4D000000)
            bar.setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            addView(bar, LayoutParams(MATCH_PARENT, ctx.px(48f), Gravity.BOTTOM))
        } else if (config.type != "picture" && (showName || showState || glanceEntities.isNotEmpty())) {
            // hui-picture-glance-card's .box: rgba(0,0,0,.3), 4 px 8 px padding, 48 px tall; the title 16 px / 500 on
            // a 32 px line 8 px in; then the entities' 40 px icon buttons in two rows, the ones that open More Info and
            // the ones that toggle, spread out as the box's `justify-content: space-between` does.
            caption.textSize = ctx.scaledSp(16f)
            caption.cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, ctx.scaledSp(16f))
            val forceDialog = config.raw.optBoolean("force_dialog", false)
            val (toggles, dialogs) = glanceEntities.partition { !forceDialog && it.entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE }
            val bar = GlanceBar(ctx.context).apply {
                setBackgroundColor(0x4D000000)
                setPadding(ctx.px(16f), ctx.px(4f), ctx.px(8f), ctx.px(4f))
                minimumHeight = ctx.px(48f)
                addView(caption, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(dialogs, dialog = true), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(toggles, dialog = false), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }

        val staticImage = MediaSourceResolver.extractImageUrl(config.raw.opt("image"))
        // hui-picture-card's `image_entity` (frontend 20261125.1): the picture comes from the entity instead.
        val imageEntity = if (config.type == "picture") config.raw.text("image_entity") else null
        if (staticImage != null && imageEntity == null) {
            val mediaImageEntity = MediaSourceResolver.imageEntityId(staticImage)
            if (mediaImageEntity != null) {
                var mediaGen = 0
                var lastMediaUrl: String? = null
                observe(mediaImageEntity) { s ->
                    val target = MediaSourceResolver.imageEntityUrl(mediaImageEntity, s)
                        ?: if (s == null && lastMediaUrl == null) staticImage else return@observe
                    if (target == lastMediaUrl) return@observe
                    lastMediaUrl = target
                    val gen = ++mediaGen
                    ctx.loadImage(target, this) { bmp -> if (bmp != null && gen == mediaGen) showBitmap(bmp) }
                }
            } else {
                ctx.loadImage(staticImage, this) { bmp -> if (bmp != null) showBitmap(bmp) }
            }
        }
        // HA's picture-glance labels its bar with `title` alone (its `entity` only sets the image, the state filter and
        // the actions); the other picture cards use `name`.
        val glance = config.type == "picture-glance"
        fun label(s: EntityState?): String? = if (glance) config.title else config.name(s)
        label(null)?.let { caption.text = it }
        val eid = config.entity ?: cameraImage
        // Bumped by every picture change: only the newest request lands, even when the URL came back to an older one.
        var pictureGeneration = 0
        /** Shows [pic] (the source's `entity_picture`): only the newest request may land, and none clears the image. */
        fun showPicture(pic: String?) {
            val generation = ++pictureGeneration
            latestPicture = pic
            // Live cards are refreshed by the feed; others load once per state change, and none while the camera is out.
            if (isLive || cameraUnavailable) return
            if (pic == null) {
                img.setImageDrawable(null)
                return
            }
            ctx.loadImage(pic, this) { bmp -> if (bmp != null && generation == pictureGeneration) showBitmap(bmp) }
        }
        if (config.type == "picture") bindImageEntity(imageEntity, staticImage, ::showPicture)
        if (staticImage == null && pictureSource != null && pictureSource != eid) {
            observe(pictureSource) { s -> showPicture(s?.entityPicture) }
        }
        if (eid != null) {
            isClickable = true
            setGuardedClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action")), eid) }
            bindHoldAction(holdActionFor(config.raw, eid), eid)
            bindDoubleTapAction(ActionConfig.doubleTap(config.raw), eid)
            // hui-picture-entity-card labels nothing itself: what a screen reader reads is its footer, and without one
            // (`show_name` and `show_state` both off) hui-image's picture, whose `alt` is the card's
            // `entity` id. The warning that replaces the picture names itself.
            val bareEntityPicture = config.type == "picture-entity" && !showName && !showState
            observe(eid) { s ->
                // hui-picture-entity-card: hui-warning instead of the picture while the entity doesn't exist.
                val notFound = config.type == "picture-entity" && showEntityNotFound(eid, s)
                if (bareEntityPicture) contentDescription = if (notFound) null else config.entity
                if (notFound) return@observe
                applyStateFilter(s)
                // hui-picture-entity-card: HA's formatEntityState, without the tile's extras ("On", not "65%").
                if (glance) {
                    // The title set above, whatever the entity's name and state. Without one the card is still named
                    // for TalkBack, after the entity it opens.
                    contentDescription = if (config.title == null) s?.displayName ?: eid else null
                } else if (config.type == "picture-entity" && showName && showState) {
                    caption.text = label(s) ?: s?.displayName ?: eid
                    stateCaption.text = s?.plainState().orEmpty()
                } else {
                    val parts = buildList {
                        if (showName) add(label(s) ?: s?.displayName ?: eid)
                        if (showState && s != null && glanceEntities.isEmpty()) add(s.plainState())
                    }
                    caption.text = parts.joinToString(" · ")
                }
                if (staticImage == null && pictureSource == eid) showPicture(s?.entityPicture)
            }
        }
    }

    /**
     * hui-picture-card's `image_entity`, `alt_text` and actions (frontend 20261125.6, hui-picture-card.ts): an image
     * entity's picture (`computeImageUrl`, none without its `access_token`), a person's `entity_picture` (else the
     * card's `image`), any other entity's the card's `image`; HA's warning while the entity doesn't exist; tap, hold
     * and double-tap actions (`tap_action` defaults to `more-info` when `image_entity` is set, else `none`; #3354).
     * The picture's `alt` is `alt_text`, else the entity's name.
     */
    private fun bindImageEntity(imageEntity: String?, staticImage: String?, showPicture: (String?) -> Unit) {
        val alt = config.raw.text("alt_text")
        val defaultTap = if (imageEntity != null) "more-info" else "none"
        val interactive = (imageEntity != null && config.raw.optJSONObject("tap_action") == null) ||
            hasConfiguredAction(config.raw, "tap_action") ||
            hasConfiguredAction(config.raw, "hold_action") ||
            hasConfiguredAction(config.raw, "double_tap_action")
        if (interactive) {
            bindHaActions(ctx, config.raw, imageEntity, defaultTap = defaultTap, defaultHold = "none")
            isClickable = true
            isFocusable = true
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
        } else {
            VitroAccess.role(this, A11yRole.IMAGE)
            isFocusable = false
        }
        if (imageEntity == null) {
            contentDescription = when {
                alt != null -> alt
                interactive -> pictureFileName(staticImage)
                else -> null
            }
            return
        }
        observe(imageEntity) { s ->
            // The picture's `alt`: `alt_text`, else the entity's name (formatEntityName); while HA has no such entity,
            // its id, as picture-entity names a bare picture. HA's warning then takes the card's place.
            contentDescription = alt ?: s?.displayName ?: imageEntity
            if (showEntityNotFound(imageEntity, s)) return@observe
            val pic = when (imageEntity.substringBefore('.')) {
                "image" -> imageEntityProxyUrl(imageEntity, s)
                "person" -> s?.entityPicture ?: staticImage
                else -> staticImage
            }
            showPicture(pic)
        }
    }

    /** The last path segment of [url] ("kitchen.jpg"), decoded; null for a `data:` image, which has no file. */
    private fun pictureFileName(url: String?): String? {
        if (url == null || url.trimStart().startsWith("data:")) return null
        val name = url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
        return runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name).ifBlank { null }
    }

    /**
     * One of HA picture-glance's two icon rows: 24 dp icons in 40 dp touch targets, each with its own actions. A
     * [dialog] row's icons open More Info by default, the other row's toggle.
     */
    private fun buildGlanceIcons(entries: List<EntityRowConfig>, dialog: Boolean): LinearLayout = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        entries.forEach { entry ->
            val icon = MdiIconView(ctx.context)
            // hui-warning-element, which `_renderEntity` draws for an entity HA doesn't have, has no action handler:
            // nothing taps, holds or double taps while it shows, and the entity's actions act again once it is back.
            fun missing() = ctx.store[entry.entity] == null && ctx.store.isMissing(entry.entity)
            val target = FrameLayout(ctx.context).apply {
                isClickable = true
                isFocusable = true
                applyHaRipple(this, 999f, true)
                addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                setGuardedClickListener { if (!missing()) ctx.performAction(glanceTapAction(entry, dialog), entry.entity) }
                bindHoldAction(ctx, entry.holdAction ?: ActionConfig("more-info"), entry.entity) { !missing() }
                bindDoubleTapAction(ctx, entry.doubleTapAction, entry.entity) { !missing() }
            }
            addView(target, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
            observe(entry.entity) { s ->
                if (s == null && ctx.store.isMissing(entry.entity)) {
                    // `mdi:alert-outline` in `--warning-color`: the element is the icon's 24 px box with 8 px either
                    // side (`padding: 0 8px`), laid out at the row's top, not centered in a 40 px button like the
                    // wrapper beside it (parity case t-picture-glance-added-to-removed).
                    icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
                    target.isClickable = false
                    target.isFocusable = false
                    target.contentDescription = HaText.ui("ui.card.common.entity_not_found")
                    icon.setIcon("mdi:alert-outline", haWarningColor(ctx))
                    return@observe
                }
                icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.CENTER }
                target.isClickable = true
                target.isFocusable = true
                val name = s?.friendlyName ?: entry.entity
                target.contentDescription = entry.nameFor(s)?.ifEmpty { null } ?: name
                // hui-picture-glance-card: `--ha-picture-icon-button-color` (#a9a9a9), white (`state-on`) where HA's
                // `stateActive` holds: a sensor's value too, not only `on` (x-census-picture-glance-camera-ids-titled).
                val tint = if (s != null && HaStateActive.of(s)) GLANCE_ACTIVE else GLANCE_INACTIVE
                icon.setIcon(MdiIcons.resolveIconName(entry.icon, s), tint)
            }
        }
    }

    /** The picture's shape in the cell's exact width, not its whole one (#3469); NaN in a slot, or with no exact width. */
    override val exactHeightPx: Float
        get() {
            val width = ExactOrigin.exactWidthOf(this)
            if (fixedRowsSlot || width == null) return Float.NaN
            val picture = (width - paddingLeft - paddingRight) / (imageAspect ?: aspect)
            return maxOf(picture + paddingTop + paddingBottom, if (config.type == "picture-entity") 75f * ctx.dp else 0f)
        }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (mode == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // hui-image takes the card's width inside its border: the picture's height comes from that, then the border.
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val minHeight = if (config.type == "picture-entity") ctx.px(75f) else 1
        if (fixedRowsSlot && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            // The slot's height, at least `min-height: 75px` (one 56 px row: the card runs over the gap below).
            val height = maxOf(MeasureSpec.getSize(heightMeasureSpec), minHeight)
            val box = slotAspect?.let { Math.round(inner / it).coerceAtLeast(1) } ?: MATCH_PARENT
            for (v in listOfNotNull(img, streamHost, placeholder)) v.layoutParams?.height = box
            super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            return
        }
        val content = Math.round(inner / (imageAspect ?: aspect)).coerceAtLeast(1)
        val naturalHeight = content + paddingTop + paddingBottom
        val height = naturalHeight.coerceAtLeast(minHeight)
        // When `min-height: 75px` grows the card past hui-image's `.ratio` box, the image keeps its ratio box at the
        // top and the card's background shows below it. A loaded natural-aspect image has no `.ratio` box: its
        // `height: 100%` resolves against the card only in a sections slot, a grid item whose stretched height is
        // definite, where it fills the card. In a masonry column (or any card of auto height) the percentage is auto
        // and the picture keeps its natural height at the top (#1740, picture-entity-wide-masonry / -wide-sections).
        val fills = configuredAspect == null && imageAspect != null && ctx.cardLayout == "grid"
        val box = if (height > naturalHeight && !fills) content else MATCH_PARENT
        for (v in listOfNotNull(img, streamHost, placeholder)) v.layoutParams?.height = box
        super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        for (v in arrayOf(img, streamHost, placeholder)) {
            if (v != null && v.parent === this && v.layoutParams.height == MATCH_PARENT) v.reachDown(bottom - top - measuredHeight)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android calls onWindowVisibilityChanged on attach only when the window isn't GONE: read it here, so a card
        // attached to a hidden window starts nothing, and one attached to a visible window starts now.
        windowVisible = windowVisibility == VISIBLE
        followShown()
        if (feed != null) {
            viewTreeObserver.addOnScrollChangedListener(onScrolled)
            viewTreeObserver.addOnGlobalLayoutListener(onLaidOut)
            followOnScreen()
        }
    }

    override fun onDetachedFromWindow() {
        if (feed != null) {
            viewTreeObserver.removeOnScrollChangedListener(onScrolled)
            viewTreeObserver.removeOnGlobalLayoutListener(onLaidOut)
        }
        // The card went: its players close (it starts afresh if it comes back).
        feed?.stop()
        super.onDetachedFromWindow()
    }

    private val visibleRect = android.graphics.Rect()
    private val onScrolled = android.view.ViewTreeObserver.OnScrollChangedListener { followOnScreen() }
    private val onLaidOut = android.view.ViewTreeObserver.OnGlobalLayoutListener { followOnScreen() }

    /**
     * Whether any of the card is inside the window (a scrolled view clips the rest): a camera scrolled out of sight
     * stops drawing, and its slot goes to one on screen ([LiveCameraFeed.setOnScreen]). A hidden card counts as on
     * screen here: [followShown] pauses it.
     */
    private fun followOnScreen() {
        val f = feed ?: return
        if (!isAttachedToWindow) return
        val on = !isShown || width == 0 || height == 0 || getGlobalVisibleRect(visibleRect)
        guarded("camera") { f.setOnScreen(on) }
    }

    /**
     * A cached view that is hidden (another view shown, HA's own page in front) stays attached: its players pause
     * until it shows again, and a card that was never on screen opens none.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) followShown()
    }

    /** Whether the window shows: false while it's gone (the panel's screen off, the app in the background). */
    private var windowVisible = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (isAttachedToWindow) followShown()
    }

    /** Plays (starting if it hasn't) while the card and its window show, and pauses otherwise. */
    private fun followShown() {
        val f = feed ?: return
        if (cameraUnavailable) return
        guarded("camera") {
            if (isShown && windowVisible) {
                f.start()
                f.setActive(true)
            } else {
                f.setActive(false)
            }
        }
    }

    /**
     * Starts a live camera as its view builds, before the view is attached ([VitroView] calls it for a card its build
     * shows), when the connection knows the camera's capabilities: its players open and connect while the rest of the
     * view builds, rather than once it's on screen. Attached, it plays or pauses as usual ([followShown]); one the
     * build never attached (a card replaced or dropped) closes what it opened on the next turn of the main loop.
     */
    internal fun startEarly() {
        val f = feed ?: return
        if (isAttachedToWindow || !f.capabilitiesKnown || cameraUnavailable) return
        guarded("camera") { f.start() }
        ctx.main.post { if (!isAttachedToWindow) guarded("camera") { f.stop() } }
    }

    override fun onCardFailed() {
        feed?.stop()
    }

    internal companion object {
        private const val GLANCE_INACTIVE = 0xFFA9A9A9.toInt()
        private const val GLANCE_ACTIVE = Color.WHITE

        /**
         * picture-glance's per-icon `tap_action`: the configured one, else what its row does, `more-info` in the
         * [dialog] row (every domain outside HA's DOMAINS_TOGGLE, or all of them with `force_dialog`), `toggle` in the other.
         */
        fun glanceTapAction(entry: EntityRowConfig, dialog: Boolean): ActionConfig =
            entry.tapAction ?: ActionConfig(if (dialog) "more-info" else "toggle")

        const val DEFAULT_ASPECT = 16f / 9f
        /**
         * hui-image's STATES_OFF (`src/common/const.ts`, HA 2026.11 and 2026.12): the states its default grey filter
         * applies to. A person who is away (`not_home`) isn't one: their picture keeps its colors.
         */
        internal val STATES_OFF = setOf("closed", "locked", "off")

        private val ASPECT_PERCENT = Regex("""^\s*(\d+(?:\.\d*)?|\.\d+)\s*%\s*$""")
        private val ASPECT_RATIO = Regex("""^\s*(\d+(?:\.\d*)?|\.\d+)\s*(?:[x:]\s*(\d+(?:\.\d*)?|\.\d+)\s*)?$""")

        /**
         * HA's `parseAspectRatio` (`src/common/util/parse-aspect-ratio.ts`), returning `w / h` or null when [raw] isn't
         * a string matching HA's pattern (YAML loads an unquoted `16:9` as the base-60 number 969) or has a non-positive side.
         */
        fun parseAspectRatioOrNull(raw: Any?): Float? {
            val s = raw as? String ?: return null
            val pct = ASPECT_PERCENT.matchEntire(s)
            if (pct != null) {
                val h = pct.groupValues[1].toFloatOrNull() ?: return null
                return (100f / h).takeIf { it.isFinite() && h > 0f }
            }
            val ratio = ASPECT_RATIO.matchEntire(s) ?: return null
            val w = ratio.groupValues[1].toFloatOrNull() ?: return null
            val h = ratio.groupValues[2].takeIf { it.isNotEmpty() }?.toFloatOrNull() ?: 1f
            return (w / h).takeIf { it.isFinite() && w > 0f && h > 0f }
        }

        fun parseAspectRatio(raw: String?): Float = parseAspectRatioOrNull(raw) ?: DEFAULT_ASPECT

        /** HA's `computeImageUrl` (`src/data/image.ts`): `/api/image_proxy/<id>?token=<tok>&state=<state>`, or null without token. */
        internal fun imageEntityProxyUrl(entityId: String, s: EntityState?): String? {
            val st = s ?: return null
            val tok = (st.attributes["access_token"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
            return "/api/image_proxy/$entityId?token=$tok&state=${st.state}"
        }
    }
}

/**
 * hui-picture-entity-card's footer with both the name and the state (`.footer.both`, hui-picture-entity-card.ts:142-146
 * and 251-274, frontend 20261125.1): `display: flex; justify-content: space-between`, `nowrap; overflow: hidden`, 16 px
 * padding, `position: absolute; left: 0; right: 0`. Its `text-overflow: ellipsis` is on the flex container, whose items
 * are blocks of their own, so no "…" is ever drawn (TextOverflow.cpp:809-814 and 839-850, FIREFOX_159_0_RELEASE). Each
 * item keeps its whole text (`min-width: auto` is its nowrap line), so the name sits at the start and the state at the
 * end while both fit; past that, the free space is negative, `space-between` packs them from the start, and the state
 * follows the name straight on. The footer clips them at its padding box (Gecko's scroll port, inside the border:
 * [dev.glassworks.engine.vitro.ui.GeckoTextCut.clipEdge]), that is the card's edge and not its 16 px padding: hence
 * `clipToPadding = false`.
 */
internal class PictureFooterBoth(context: android.content.Context) : ViewGroup(context) {
    init {
        clipToPadding = false
    }

    private fun items(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val inner = MeasureSpec.makeMeasureSpec((height - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY)
        // Each item at its whole one-line width: a flex item's `min-width: auto` keeps it from shrinking below that.
        for (v in items()) v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), inner)
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val kids = items()
        val room = (r - l) - paddingLeft - paddingRight
        val free = room - kids.sumOf { it.measuredWidth }
        // `space-between`: the free space between the items; none (packed from the start) once it's negative.
        val gap = if (free > 0 && kids.size > 1) free.toFloat() / (kids.size - 1) else 0f
        var x = paddingLeft.toFloat()
        for (v in kids) {
            val left = kotlin.math.round(x).toInt()
            v.layout(left, paddingTop, left + v.measuredWidth, paddingTop + v.measuredHeight)
            x += v.measuredWidth + gap
        }
    }
}

/**
 * hui-picture-glance-card's `.box`: a flex row with `justify-content: space-between` holding the title (when it has
 * one) and the two icon rows. The icon rows take their width first and the title what is left (it ellipsizes); the
 * free space goes evenly between the items, each centered vertically. An empty title takes no slot, as HA renders no
 * title element then; an empty icon row keeps its (zero-width) slot, as HA's empty `.row` does.
 */
internal class GlanceBar(context: android.content.Context) : ViewGroup(context) {
    private fun present(v: View): Boolean = v.visibility != GONE && !(v is TextView && v.text.isNullOrEmpty())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var used = 0
        var tallest = 0
        val texts = ArrayList<View>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (c is TextView) { texts += c; continue }
            c.measure(unbounded, unbounded)
            used += c.measuredWidth
            tallest = maxOf(tallest, c.measuredHeight)
        }
        for (c in texts) {
            c.measure(MeasureSpec.makeMeasureSpec((avail - used).coerceAtLeast(0), MeasureSpec.AT_MOST), unbounded)
            if (present(c)) tallest = maxOf(tallest, c.measuredHeight)
        }
        val height = maxOf(tallest + paddingTop + paddingBottom, minimumHeight)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val items = (0 until childCount).map(::getChildAt).filter(::present).ifEmpty { return }
        val avail = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        val free = (avail - items.sumOf { it.measuredWidth }).coerceAtLeast(0)
        val gaps = items.size - 1
        val inner = b - t - paddingTop - paddingBottom
        var x = paddingLeft.toFloat()
        items.forEachIndexed { i, c ->
            val top = paddingTop + (inner - c.measuredHeight) / 2
            val left = Math.round(x)
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
            x += c.measuredWidth + if (gaps > 0 && i < gaps) free.toFloat() / gaps else 0f
        }
    }
}

internal object PictureCardSpec : CardSpec(
    type = "picture",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 5 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = { if (!truthy("image") && !truthy("image_entity")) "Image required" else null },
)

internal object PictureEntityCardSpec : CardSpec(
    type = "picture-entity",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = {
        when {
            !truthy("entity") -> "Entity must be specified"
            domainOf("entity") !in setOf("camera", "image", "person") && !truthy("image") && !truthy("state_image") &&
                !truthy("camera_image") && !truthy("show_entity_picture") -> "No image source configured"
            else -> null
        }
    },
)

internal object PictureGlanceCardSpec : CardSpec(
    type = "picture-glance",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = {
        val e = raw.opt("entities")
        if (e !is JSONArray || !hasImage(raw, ::truthy)) "Invalid configuration" else processConfigEntities(e)
    },
)
