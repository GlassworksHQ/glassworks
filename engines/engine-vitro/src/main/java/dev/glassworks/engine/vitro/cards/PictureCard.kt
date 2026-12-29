/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.stateImages
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.coverPadding
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.LaysOutInDefiniteHeight
import dev.glassworks.engine.vitro.ui.DashboardCamera
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.findVitroView
import dev.glassworks.engine.vitro.ui.isCoveredByOverlay
import dev.glassworks.engine.vitro.ui.bindHaActions
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.hasConfiguredAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroImageCache
import kotlin.math.abs
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.displayLongerPx

/**
 * Native HA `picture`, `picture-entity`, and `picture-glance` card.
 * With `camera_view: live` it plays the camera as HA's `ha-camera-stream` does while it's on screen (WebRTC, HLS or
 * MJPEG, [LiveCameraFeed]) over a still, falling back to a snapshot every [LiveCameraFeed.POLL_MS] when no stream
 * plays (no badge: HA draws none). A `camera.*` source without it (`auto`, HA's default) shows a snapshot refreshed
 * every [LiveCameraFeed.SNAPSHOT_MS], as HA's `hui-image` does.
 * A `picture-glance` with `entities` gets HA's row of tappable entity icons on the right of its caption bar.
 */
class PictureCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, LaysOutInDefiniteHeight, DashboardCamera {
    private val fitMode: String? =
        if (config.type == "picture-entity" || config.type == "picture-glance") config.raw.text("fit_mode") else null
    private val img: ImageView = PhotoView(ctx.context).apply { scaleType = scaleTypeFor(fitMode) }
    /** The bar over the picture and what's in it, HA's own colors unless a theme sets them. */
    private var footer: View? = null
    private val barFill get() = ctx.componentInk("ha-picture-card-background-color") ?: 0x4D000000
    private val barText get() = ctx.componentInk("ha-picture-card-text-color") ?: Color.WHITE
    private val glanceOff get() = ctx.componentInk("ha-picture-icon-button-color") ?: GLANCE_INACTIVE
    private val glanceOn get() = ctx.componentInk("ha-picture-icon-button-on-color") ?: GLANCE_ACTIVE

    /**
     * The bar's name or title, `white-space: nowrap; text-overflow: ellipsis`, cut where GeckoView cuts it: a narrow
     * picture-glance's title shows its first letters clipped where no letter fits before the "…"
     * (x-census-picture-glance-camera-ids-titled at 150 px: "F", not a lone "…").
     */
    private val caption = GeckoCutText(ctx.context).apply {
        pageParagraph = true
        val scaled = ctx.scaledSp(13f)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
        setTextColor(barText)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** `--ha-font-size-l`: a footer's name and state, and picture-glance's title on a line twice as high. */
    private val largeCss = ctx.pageSize(PageSize.L)
    /** The footer's state, at the end when the name shows too. */
    private val stateCaption = textView(ctx, largeCss, barText, Inter.REGULAR).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        transformationMethod = PageParagraph
    }
    /**
     * The camera the card hands to hui-image, which shows it before any image: a picture-entity's own camera, whatever
     * its `camera_image`, else `camera_image`. A picture-glance's `entity` is never its picture's camera (#3636).
     */
    private val cameraImage: String? = when (config.type) {
        "picture-entity" -> config.entity?.takeIf { it.startsWith("camera.") } ?: config.raw.text("camera_image")
        "picture-glance" -> config.raw.text("camera_image")
        else -> null
    }
    /** A picture for each state of the card's `entity`, in place of `image`; a camera shows before it (#3932). */
    private val stateImages: JSONObject? = config.raw.optJSONObject("state_image").takeIf { config.type != "picture" }
    /** The card's `image.*` entity: hui-image draws its own picture in place of the card's `image` (#3637). */
    private val ownImageEntity: String? = config.entity?.takeIf { config.type != "picture" && cameraImage == null && stateImages == null && it.startsWith("image.") }
    private val stream = !ctx.scope.lookOnly && cameraImage != null && config.raw.optString("camera_view") == "live"
    private val isLive = cameraImage != null
    private var latestPicture: String? = null
    private val filtered = CssFilteredImage(img)

    /** The card's picture, read at the size it has in the card; a camera's comes from its [feed]. */
    private val sized = SizedPicture(ctx, img) {
        // Without a ratio of its own, each picture's shape makes the height, and the one before it may have had another.
        val height = if (naturalAspect && !coversSlot) 0 else img.height
        val across = ExactOrigin.exactWidthOf(this)?.let { it - paddingLeft - paddingRight }?.takeIf { abs(it - img.width) < 1f } ?: img.width.toFloat()
        PictureBox(img.width, height, fills = fitMode != "contain", most = resources.displayLongerPx, across = across, filterPng = !isLive,
            jpegHeight = img.height.takeIf { !isLive && height == 0 })
    }
    /** The live players' views, over [img] and under the caption bar. */
    private val streamHost = FrameLayout(ctx.context)
    private val feed: LiveCameraFeed? = cameraImage?.let { id ->
        LiveCameraFeed(
            ctx, id, { latestPicture },
            stream = stream,
            host = streamHost,
            fitMode = fitMode,
            onVideoSize = { w, h -> takeAspect(w.toFloat() / h) },
            cardType = config.type,
            still = img,
        ) { bmp -> showBitmap(bmp) }
    }

    /** Whether this card runs a live camera stream (`camera_view: live`). */
    internal val hasLiveCamera: Boolean get() = stream

    /** Its camera's feed, or null. Tests. */
    internal val feedForTests: LiveCameraFeed? get() = feed

    /** The camera whose picture shows, or null. Tests. */
    internal val cameraForTests: String? get() = cameraImage

    /** The picture last asked for from an entity. Tests. */
    internal val pictureForTests: String? get() = latestPicture

    private val januaryImages = HaRelease.has(HaChange.PICTURE_IMAGE_FALLBACK, ctx.haConfig())
    private val imageEntity = config.raw.text("image_entity").takeIf { config.type == "picture" || januaryImages && config.type == "picture-glance" }
    internal val placeholderShownForTests: Boolean get() = placeholder?.visibility == VISIBLE

    /**
     * hui-image's `ha-camera-placeholder` (20261125.5, HA #56271): while the card's camera is unavailable, a 40 px
     * video-off icon in the secondary text color on `--ha-color-fill-neutral-normal-resting` takes the picture's box (its
     * ratio, else the last picture's height, else 16:9), and no picture is asked for until the camera is back.
     */
    private val placeholder = when {
        cameraImage != null -> cameraPlaceholder(ctx)
        januaryImages && config.type == "picture" && imageEntity?.startsWith("image.") == true -> picturePlaceholder(ctx, "mdi:image-off-outline")
        else -> null
    }
    private var cameraUnavailable = false

    /** In place of a picture-entity's or picture-glance's picture that can't be loaded; hui-picture-card has a plain `<img>`. */
    private val broken = if (config.type == "picture") null else BrokenPicture(ctx, this) { placeholder ?: if (isLive) streamHost else img }

    /** [url] isn't there: its box, and no earlier picture under it. */
    private fun refuse(url: String) { sized.clear(); filtered.show(null); broken?.show(url) }

    /** Whether the gray box of a picture that couldn't be loaded shows. Tests. */
    internal val brokenShownForTests: Boolean get() = broken?.shown == true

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

    /** Width / height from `aspect_ratio` when it is a string HA's `parseAspectRatio` accepts, else null. A picture card has no such option (#4503). */
    private val configuredAspect: Float? = if (config.type == "picture") null else PictureAspect.parseOrNull(config.raw.opt("aspect_ratio"))
    /** Width / height fallback before a natural-aspect image loads (HA's 56.25% / 16:9). */
    private val aspect: Float = configuredAspect ?: PictureAspect.DEFAULT
    /** `state_filter`: a CSS filter per state. */
    private val stateFilters: JSONObject? = config.raw.optJSONObject("state_filter")
    /**
     * Without a valid `aspect_ratio`, hui-image is the image at full width and its own shape once it has loaded:
     * picture, picture-entity and picture-glance alike.
     */
    private val naturalAspect = configuredAspect == null
    private var imageAspect: Float? = null

    /** The picture covers a card whose height something else gives (a stack that stretches it, a panel, a slot): not its own shape. */
    private var coversSlot = false

    /**
     * In a section's slot of a fixed number of rows (`layout === "grid"`, and the rows hui-card reads: `grid_options.rows`
     * a number, else, without `grid_options`, `layout_options.grid_rows`): the slot sizes the card, not its picture.
     */
    private val fixedRowsSlot: Boolean = ctx.cardLayout == "grid" && run {
        val grid = config.raw.optJSONObject("grid_options")
        if (grid != null) grid.opt("rows") is Number else config.raw.optJSONObject("layout_options")?.opt("grid_rows") is Number
    }

    /**
     * hui-image's `.ratio` box in a card taller or shorter than it: the card's `aspect_ratio` (when HA's
     * `parseAspectRatio` accepts it), unless `grid_options.rows` is a number (`ignoreAspectRatio`). A legacy
     * `layout_options.grid_rows` sizes only the slot (hui-card migrates it for the grid, not the card's config), so
     * there hui-image keeps its box, from the top, clipped by the card.
     */
    private val slotAspect: Float? = configuredAspect?.takeUnless {
        fixedRowsSlot && config.raw.optJSONObject("grid_options")?.opt("rows") is Number
    }

    /** picture-glance's title, null where it's only spaces: HTML draws none of those, so the bar has no line for them. */
    private val glanceTitle: String? = config.title?.takeUnless { t -> t.isNotEmpty() && t.all { it in " \t\n\r\u000C" } }

    /** `ha-card { min-height }`: 75 px on a picture-entity, 48 on a picture-glance, none on a picture. */
    private val minHeightCss: Float = when (config.type) {
        "picture-entity" -> 75f
        "picture-glance" -> 48f
        else -> 0f
    }

    /**
     * hui-image's filter: the card's `state_filter` for the state of its `entity` ("unavailable" without one), else
     * `grayscale(100%)` while that entity is missing or closed / locked / off, unless `state_image` has a say.
     */
    private fun applyStateFilter(s: EntityState?) {
        val state = s?.state ?: "unavailable"
        val css = stateFilters?.text(state)
            ?: if (config.entity != null && (s == null || state in STATES_OFF) && (stateImages == null || !isLive && !stateImage(stateImages, s, null).listed)) "grayscale(100%)" else null
        filtered.steps = CssFilter.steps(css)
        // hui-image filters its whole container, the live video included: its players draw in the window (a
        // TextureView, or MJPEG's image), so the stream host's layer carries the filter to them.
        if (isLive) {
            val filter = CssFilter.matrix(css)?.let { android.graphics.ColorMatrixColorFilter(it) }
            if (filter != null) {
                streamHost.setLayerType(LAYER_TYPE_HARDWARE, android.graphics.Paint().apply { colorFilter = filter })
            } else if (streamHost.layerType != LAYER_TYPE_NONE) {
                streamHost.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
    }

    private fun showBitmap(bmp: android.graphics.Bitmap) {
        if (!cameraUnavailable) placeholder?.visibility = GONE
        broken?.hide()
        filtered.show(bmp)
        takeAspect(VitroImageCache.ratioOf(bmp))
    }

    /** Without `aspect_ratio` the card takes the picture's shape: the still's, then the live video's. */
    private fun takeAspect(a: Float) {
        if (!naturalAspect || !(a > 0f) || a.isInfinite()) return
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
            caption.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(largeCss))
            caption.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(largeCss))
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
            bar.setBackgroundColor(barFill)
            bar.setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            footer = bar
            addView(bar, LayoutParams(MATCH_PARENT, ctx.px(48f), Gravity.BOTTOM))
        } else if (config.type == "picture-glance") {
            // hui-picture-glance-card's .box: rgba(0,0,0,.3), 4 px 8 px padding, as tall as what's in it (48 px with icons,
            // 40 with a title alone, #3707); the title 16 px / 500 on a 32 px line 8 px in; then the entities' 40 px icon
            // buttons in two rows, the ones that open More Info and the ones that toggle, spread out as the box's
            // `justify-content: space-between` does.
            caption.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(largeCss))
            caption.cssTypeface = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.MEDIUM), ctx.scaledSp(largeCss))
            val forceDialog = config.raw.optBoolean("force_dialog", false)
            val cardShowState = config.raw.opt("show_state") == true
            val (toggles, dialogs) = glanceEntities.partition { !forceDialog && it.entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE }
            val bar = GlanceBar(ctx.context).apply {
                // `.box` lies beside the image that has the card's actions: a press on it isn't one on the picture.
                isClickable = true
                VitroAccess.notAControl(this)
                setBackgroundColor(barFill)
                setPadding(ctx.px(16f), ctx.px(4f), ctx.px(8f), ctx.px(4f))
                if (!glanceTitle.isNullOrEmpty()) minimumHeight = ctx.px(8f + 2f * largeCss * ctx.theme.fontScale)
                addView(caption, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(dialogs, dialog = true, cardShowState), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(toggles, dialog = false, cardShowState), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            footer = bar
            addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }

        footer?.let { bar ->
            ctx.onColors(bar) {
                bar.setBackgroundColor(barFill)
                caption.setTextColor(barText)
                stateCaption.setTextColor(barText)
            }
        }
        val staticImage = MediaSourceResolver.extractImageUrl(config.raw.opt("image"))
        if (staticImage != null && imageEntity == null && cameraImage == null && ownImageEntity == null && stateImages == null) {
            val mediaImageEntity = MediaSourceResolver.imageEntityId(staticImage)
            if (mediaImageEntity != null) {
                var mediaGen = 0
                var shownMediaUrl: String? = null
                var loadingMediaUrl: String? = null
                var askedMediaUrl: String? = null
                observe(mediaImageEntity) { s ->
                    val target = MediaSourceResolver.imageEntityUrl(mediaImageEntity, s)
                        ?: if (s == null && !ctx.store.isMissing(mediaImageEntity)) {
                            if (shownMediaUrl == null && loadingMediaUrl == null) staticImage else return@observe
                        } else {
                            ++mediaGen
                            loadingMediaUrl = null
                            shownMediaUrl = null
                            sized.clear()
                            broken?.asked(null)
                            filtered.show(null)
                            return@observe
                        }
                    if (target == loadingMediaUrl) return@observe
                    val gen = ++mediaGen
                    // Asked for again after another was, as [StateImageLoader] does.
                    if (target == shownMediaUrl && target == askedMediaUrl) {
                        loadingMediaUrl = null
                        return@observe
                    }
                    loadingMediaUrl = target
                    askedMediaUrl = target
                    broken?.asked(target)
                    sized.load(target, refused = { if (gen == mediaGen) { shownMediaUrl = null; loadingMediaUrl = null; refuse(target) } }) { bmp ->
                        if (gen != mediaGen) return@load
                        loadingMediaUrl = null
                        if (bmp != null) {
                            shownMediaUrl = target
                            showBitmap(bmp)
                        }
                    }
                }
            } else {
                sized.load(staticImage, refused = { refuse(staticImage) }) { bmp -> if (bmp != null) showBitmap(bmp) }
            }
        }
        // HA's picture-glance labels its bar with `title` alone (its `entity` only sets the image, the state filter and
        // the actions); the other picture cards use `name`.
        val glance = config.type == "picture-glance"
        fun label(s: EntityState?): String? = if (glance) glanceTitle else config.name(s)
        label(null)?.let { caption.text = it }
        val eid = config.entity ?: cameraImage
        // Bumped by every picture change: only the newest request lands, even when the URL came back to an older one.
        var pictureGeneration = 0
        /** Shows [pic] (the source's `entity_picture`): only the newest request may land, and none clears the image. */
        fun showPicture(pic: String?) {
            val generation = ++pictureGeneration
            val had = !latestPicture.isNullOrBlank()
            latestPicture = pic
            broken?.asked(pic)
            // Live cards are refreshed by the feed; others load once per state change, and none while the camera is out.
            if (isLive || cameraUnavailable) {
                if (isLive && !cameraUnavailable && !had && !pic.isNullOrBlank()) feed?.pictureAvailable()
                return
            }
            if (pic == null) {
                sized.clear()
                filtered.show(null)
                return
            }
            sized.load(pic, refused = { if (generation == pictureGeneration) refuse(pic) }) { bmp ->
                if (bmp != null && generation == pictureGeneration) showBitmap(bmp)
            }
        }
        if (config.type == "picture") bindImageEntity(imageEntity, staticImage, ::showPicture)
        var fallback = staticImage
        val byState = stateImages?.takeIf { cameraImage == null }?.let { map -> StateImageLoader(ctx, sized, map, { ownCardImage(config.type, it, fallback) }, broken) { if (it != null) showBitmap(it) else filtered.show(null) } }
        if (glance && imageEntity != null && cameraImage == null) {
            fun updateImage(s: EntityState?) {
                if (staticImage == null && stateImages == null && showEntityNotFound(imageEntity, s)) return
                fallback = glanceImage(s, staticImage, ctx.store)
                if (byState != null) byState.update(ctx.store[eid.orEmpty()])
                else if (ownImageEntity == null || ctx.store.isMissing(ownImageEntity)) showPicture(fallback)
            }
            observe(imageEntity, ::updateImage)
            MediaSourceResolver.imageEntityId(staticImage)?.let { id -> observe(id) { updateImage(ctx.store[imageEntity]) } }
        }
        if (byState != null) config.raw.stateImages().mapNotNull { MediaSourceResolver.imageEntityId(MediaSourceResolver.extractImageUrl(it)) }.forEach { id -> observe(id) { byState.update(ctx.store[config.entity.orEmpty()]) } }
        if (cameraImage != null && cameraImage != eid) observe(cameraImage) { s -> showPicture(s?.entityPicture) }
        if (config.entity == null) applyStateFilter(null)
        if (eid != null) {
            isClickable = true
            bindHaActions(ctx, config.raw, config.entity, defaultTap = "more-info", defaultHold = "none", moreInfoId = eid)
            // hui-picture-entity-card labels nothing itself: what a screen reader reads is its footer, and without one
            // (`show_name` and `show_state` both off) hui-image's picture, whose `alt` is the card's
            // `entity` id. The warning that replaces the picture names itself.
            val bareEntityPicture = config.type == "picture-entity" && !showName && !showState
            observe(eid) { s ->
                // hui-picture-entity-card: hui-warning instead of the picture while the entity doesn't exist.
                val notFound = config.type == "picture-entity" && showEntityNotFound(eid, s)
                if (bareEntityPicture) contentDescription = if (notFound) null else config.entity
                if (notFound) return@observe
                if (config.entity != null) applyStateFilter(s)
                // hui-picture-entity-card: HA's formatEntityState, without the tile's extras ("On", not "65%").
                if (glance) {
                    // Named for TalkBack after its title (the bar that shows it isn't part of the card's own press),
                    // or without one after the entity it opens.
                    contentDescription = glanceTitle ?: s?.displayName ?: eid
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
                when {
                    cameraImage != null -> if (cameraImage == eid) showPicture(s?.entityPicture)
                    byState != null -> if (s != null || ctx.store.isMissing(eid)) byState.update(s)
                    // hui-image: the entity's picture while HA has the entity, else the card's `image`.
                    ownImageEntity != null -> showPicture(
                        if (s == null && ctx.store.isMissing(ownImageEntity)) fallback else imageEntityProxyUrl(ownImageEntity, s),
                    )
                    staticImage == null && imageEntity == null -> showPicture(s?.entityPicture)
                }
            }
        } else if (glance) {
            val defaultInfo = imageEntity != null && config.raw.actionOf("tap_action") == null
            val hasTap = defaultInfo || hasConfiguredAction(config.raw, "tap_action")
            val hasHold = hasConfiguredAction(config.raw, "hold_action")
            val hasDouble = hasConfiguredAction(config.raw, "double_tap_action")
            if (hasTap || hasHold || hasDouble) {
                bindHaActions(ctx, config.raw, entityId = null, defaultTap = if (defaultInfo) "more-info" else "none", defaultHold = "none", moreInfoId = imageEntity)
                isClickable = true
                isFocusable = hasTap
                applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
                if (hasTap) VitroAccess.role(this, A11yRole.BUTTON)
                contentDescription = config.title ?: pictureFileName(staticImage)
            }
        }
    }

    /** A picture opens its image entity by default. The alt text falls back to its name (#3354). */
    private fun bindImageEntity(imageEntity: String?, staticImage: String?, showPicture: (String?) -> Unit) {
        val alt = config.raw.text("alt_text")
        val defaultTap = if (imageEntity != null) "more-info" else "none"
        val interactive = (imageEntity != null && config.raw.actionOf("tap_action") == null) ||
            hasConfiguredAction(config.raw, "tap_action") ||
            hasConfiguredAction(config.raw, "hold_action") ||
            hasConfiguredAction(config.raw, "double_tap_action")
        if (interactive) {
            bindHaActions(ctx, config.raw, config.entity, defaultTap = defaultTap, defaultHold = "none", moreInfoId = config.entity ?: imageEntity)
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
            if (placeholder != null) {
                val unavailable = s != null && pic == null
                if (unavailable) imageAspect = null
                placeholder.visibility = if (unavailable) VISIBLE else GONE
            }
            showPicture(pic)
        }
    }

    /**
     * One of HA picture-glance's two icon rows: 24 dp icons in 40 dp touch targets, each with its own actions and
     * optional 12 px state line beneath it (`this._config.show_state === true || entityConf.show_state === true`,
     * hui-picture-glance-card.ts:290-303). A [dialog] row's icons open More Info by default, the other row's toggle.
     */
    private fun buildGlanceIcons(entries: List<EntityRowConfig>, dialog: Boolean, cardShowState: Boolean): LinearLayout = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP or Gravity.END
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
            val showsEntityState = cardShowState || entry.showsState
            val stateText = if (showsEntityState) {
                GeckoCutText(ctx.context).apply {
                    pageParagraph = true
                    val scaled = ctx.scaledSp(12f)
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
                    setTextColor(barText)
                    cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, scaled)
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    visibility = GONE
                }
            } else null
            if (stateText != null) {
                val wrapper = LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(target, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
                    addView(stateText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                addView(wrapper, LinearLayout.LayoutParams(ctx.px(40f), WRAP_CONTENT))
            } else {
                addView(target, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
            }
            fun tint(s: EntityState?) = when {
                s == null && ctx.store.isMissing(entry.entity) -> ctx.colorOverride("warning-color") ?: haWarningColor(ctx)
                s != null && HaStateActive.of(s) -> glanceOn
                else -> glanceOff
            }
            ctx.onColors(icon) {
                icon.tintColor = tint(ctx.store[entry.entity])
                stateText?.setTextColor(barText)
            }
            observe(entry.entity) { s ->
                if (s == null && ctx.store.isMissing(entry.entity)) {
                    // `mdi:alert-outline` in `--warning-color`: the element is the icon's 24 px box with 8 px either
                    // side (`padding: 0 8px`), laid out at the row's top, not centered in a 40 px button like the
                    // wrapper beside it (parity case t-picture-glance-added-to-removed).
                    icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
                    target.isClickable = false
                    target.isFocusable = false
                    target.contentDescription = HaText.ui("ui.card.common.entity_not_found")
                    icon.setIcon("mdi:alert-outline", tint(s))
                    stateText?.visibility = GONE
                    return@observe
                }
                icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.CENTER }
                val enabled = !januaryImages || entry.tapAction?.action != "none"
                target.isClickable = enabled
                target.isFocusable = enabled
                val name = entry.nameFor(s)?.ifEmpty { null } ?: s?.displayName ?: entry.entity
                target.contentDescription = if (s == null) name else "$name : ${s.plainState()}"
                // hui-picture-glance-card: `--ha-picture-icon-button-color` (#a9a9a9), or `-on-color` (white, `state-on`) where HA's
                // `stateActive` holds: a sensor's value too, not only `on` (x-census-picture-glance-camera-ids-titled).
                icon.setIcon(MdiIcons.resolveIconName(entry.icon, s), tint(s))
                if (stateText != null) {
                    val label = if (s != null) glanceEntityStateText(entry, s) else ""
                    if (label.isNotEmpty()) {
                        stateText.text = label
                        lineBox(ctx, stateText, 12f / ctx.theme.fontScale, 1f, gecko = true)
                        stateText.visibility = VISIBLE
                    } else {
                        stateText.text = ""
                        stateText.visibility = GONE
                    }
                }
            }
        }
    }

    /** The picture's shape in the cell's exact width, not its whole one (#3469); NaN in a slot, or with no exact width. */
    override val exactHeightPx: Float
        get() {
            val width = ExactOrigin.exactWidthOf(this)
            if (fixedRowsSlot || width == null) return Float.NaN
            val picture = (width - paddingLeft - paddingRight) / (imageAspect ?: aspect)
            return maxOf(picture + paddingTop + paddingBottom, minHeightCss * ctx.dp)
        }

    /**
     * The card's `min-height` is taller than its picture, which then covers it only at a definite height ([measureCard]).
     * Of the card and its picture alone, not of its last measure: Android may replay an earlier one before a layout.
     */
    override var changesInDefiniteHeight = false
        private set

    // .footer and .box have left, right and bottom zero. Only the image stays in the content box.
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        footer?.let { coverPadding(it) }
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (mode == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // hui-image takes the card's width inside its border: the picture's height comes from that, then the border.
        // A column's exact width, where it's known: 746.7 px and not the 747 it's laid out at, which made it a px too tall (#4482).
        val inner = ((ExactOrigin.exactWidthOf(this, width) ?: width.toFloat()) - paddingLeft - paddingRight).coerceAtLeast(1f)
        val content = Math.round(inner / (imageAspect ?: aspect)).coerceAtLeast(1)
        val naturalHeight = content + paddingTop + paddingBottom
        // `ha-card { height: 100% }`: a card its container stretches (a grid's row, a horizontal stack, a section's slot)
        // is as tall as that, whatever its picture (#3724), and at least its `min-height`.
        val given = MeasureSpec.getSize(heightMeasureSpec).takeIf { MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY }
        val height = (given ?: naturalHeight).coerceAtLeast(ctx.px(minHeightCss)).coerceAtLeast(1)
        // In a card of another height than its picture's:
        // - hui-picture-card's `img` has no height of its own: it keeps its shape, from the top.
        // - hui-image's `.ratio` box does too, the card's background below it.
        // - A loaded natural-aspect image has no `.ratio` box: its `height: 100%` resolves against the card where the
        //   card's height is definite (stretched, or a section's grid item), and it covers the card. In a masonry column
        //   (or any card of auto height) the percentage is auto and the picture keeps its natural height at the top
        //   (#1740, picture-entity-wide-masonry / -wide-sections).
        //   Until its first picture loads, hui-image keeps a 16:9 `.ratio` box (`_lastImageHeight === undefined`).
        val loaded = imageAspect != null
        val covers = config.type != "picture" && slotAspect == null &&
            (loaded && ctx.cardLayout == "grid" || given != null && (loaded || fixedRowsSlot))
        coversSlot = covers && given != null
        val box = when {
            covers || height == naturalHeight -> MATCH_PARENT
            else -> slotAspect?.let { Math.round(inner / it).coerceAtLeast(1) } ?: content
        }
        img.fitBox(ownShape = loaded && slotAspect == null && (height == naturalHeight || box == content), fitMode)
        changesInDefiniteHeight = loaded && naturalHeight < ctx.px(minHeightCss) && slotAspect == null && ctx.cardLayout != "grid"
        for (v in listOfNotNull(img, streamHost, placeholder)) v.layoutParams?.height = box
        if (config.type == "picture") placeholder?.layoutParams?.height = MATCH_PARENT
        broken?.view?.layoutParams?.height = if (loaded || box != MATCH_PARENT) box else Math.round(inner / (slotAspect ?: PictureAspect.DEFAULT)).coerceAtLeast(1).takeIf { it < height - paddingTop - paddingBottom } ?: MATCH_PARENT
        super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun setCoveredBySheet(covered: Boolean) {
        feed?.setCovered(covered)
    }

    override fun recheckVisibility() = followOnScreen(scrolled = false)

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        captionsOnTheirLine(ctx.dp, caption, stateCaption)
        for (v in arrayOf(img, streamHost, placeholder, broken?.view)) {
            if (v == null || v.parent !== this) continue
            if (v.layoutParams.height == MATCH_PARENT) v.reachDown(bottom - top - measuredHeight)
            else if (v !== broken?.view || slotAspect != null || configuredAspect == null) pictureEnd?.let(v::endAt)
        }
        if (feed != null && isAttachedToWindow) followOnScreen(scrolled = false)
    }

    /** Where a picture that ends above its card's bottom does, px in the card, from its exact shape and place (#4104); null with no exact width. */
    private val pictureEnd: Int?
        get() = ExactOrigin.exactWidthOf(this)?.let {
            // At least a px each way, as [measureCard] has it: a padding wider than the card leaves the picture no width.
            val inner = (it - paddingLeft - paddingRight).coerceAtLeast(1f).toDouble()
            ExactOrigin.snap(ExactOrigin.ofY(this), paddingTop + (inner / (slotAspect ?: imageAspect ?: aspect)).coerceAtLeast(1.0))
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android calls onWindowVisibilityChanged on attach only when the window isn't GONE: read it here, so a card
        // attached to a hidden window starts nothing, and one attached to a visible window starts now.
        windowVisible = windowVisibility == VISIBLE
        if (feed != null) {
            feed.setCovered(findVitroView()?.isCoveredByOverlay(this) == true)
            viewTreeObserver.addOnScrollChangedListener(onScrolled)
            viewTreeObserver.addOnGlobalLayoutListener(onLaidOut)
        }
        followShown()
    }

    override fun onDetachedFromWindow() {
        if (feed != null) {
            viewTreeObserver.removeOnScrollChangedListener(onScrolled)
            viewTreeObserver.removeOnGlobalLayoutListener(onLaidOut)
        }
        earlyStarted = false
        // The card went: its players close (it starts afresh if it comes back).
        feed?.stop()
        super.onDetachedFromWindow()
    }

    private val visibleRect = android.graphics.Rect()
    private val onScrolled = android.view.ViewTreeObserver.OnScrollChangedListener { followOnScreen(scrolled = true) }
    private val onLaidOut = android.view.ViewTreeObserver.OnGlobalLayoutListener { followOnScreen(scrolled = false) }
    private var earlyStarted = false

    private fun followOnScreen(scrolled: Boolean) {
        val f = feed ?: return
        guarded("camera") {
            CameraRest.followView(
                this, f, stream, cameraUnavailable, windowVisible, visibleRect, scrolled,
                earlyStarted, clearEarly = { earlyStarted = false }, markEarly = { earlyStarted = true },
            )
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) followShown()
    }

    private var windowVisible = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (isAttachedToWindow) followShown()
    }

    private fun followShown() {
        val f = feed ?: return
        guarded("camera") { CameraRest.followShown(this, f, stream, cameraUnavailable, windowVisible) { followOnScreen(scrolled = false) } }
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
        earlyStarted = true
        guarded("camera") { f.start() }
        ctx.main.post {
            if (!isAttachedToWindow) {
                earlyStarted = false
                guarded("camera") { f.stop() }
            }
        }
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

        /**
         * hui-image's STATES_OFF (`src/common/const.ts`, HA 2026.11 and 2026.12): the states its default grey filter
         * applies to. A person who is away (`not_home`) isn't one: their picture keeps its colors.
         */
        internal val STATES_OFF = setOf("closed", "locked", "off")

        /** HA's `computeImageUrl` (`src/data/image.ts`): `/api/image_proxy/<id>?token=<tok>&state=<state>`, or null without token. */
        internal fun imageEntityProxyUrl(entityId: String, s: EntityState?): String? {
            val st = s ?: return null
            val tok = (st.attributes["access_token"] as? String)?.takeIf { it.isNotEmpty() } ?: return null
            return "/api/image_proxy/$entityId?token=$tok&state=${st.state}"
        }
    }
}
