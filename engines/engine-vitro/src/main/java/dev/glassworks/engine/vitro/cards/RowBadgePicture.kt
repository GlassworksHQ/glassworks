/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** Home Assistant's state-badge.ts image selection and sizing, shared by rows, chips and floor plans. */
internal object StateBadgeImage {
    fun badgePictureUrl(s: EntityState?): String? {
        if (s == null) return null
        val url = (s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture ?: return null
        // `cameraUrlWithWidthHeight(imageUrl, 80, 80)`.
        return if (s.domain == "camera") "$url&width=80&height=80" else url
    }

    private val BRAND_URL = Regex("(https?://[^/]+)?/api/brands/.*|https://brands\\.home-assistant\\.io/.*")
    private val BRAND_IMAGE = Regex("/(?=(icon|logo)(@2x)?\\.png($|[?#]))")

    /** HA's `darkBrandUrl`: a brand's image (an `update`'s picture) in the variant for a dark theme; any other URL as it is. */
    fun darkBrandUrl(url: String): String = if (BRAND_URL.matches(url)) BRAND_IMAGE.replaceFirst(url, "/dark_") else url

    /** state-badge.ts getClass: cameras moved from media to ordinary pictures when those stopped being circles. */
    fun badgeCorners(ctx: VitroCardContext, entityId: String, sizeCss: Float = 40f): Float {
        fun radius(name: String) = CssLength.parse(ctx.cssVar(name))?.toDp(sizeCss)?.coerceIn(0f, sizeCss / 2)
        val domain = entityId.substringBefore('.')
        val modern = HaRelease.has(HaChange.STATE_BADGE_PICTURE_CORNERS, ctx.haConfig())
        return when {
            domain == "update" -> radius("ha-border-radius-square") ?: 0f
            domain == "media_player" || domain == "camera" && !modern -> radius("state-badge-with-media-image-border-radius") ?: sizeCss * 8 / 100
            else -> radius("state-badge-with-image-border-radius") ?: if (modern) radius("ha-picture-border-radius") ?: 12f else sizeCss / 2
        }
    }
}

/** Draws a cover-scaled `state-badge` image, its corners rounded ([StateBadgeImage.badgeCorners]), on its owner's Canvas. */
internal class RowBadgePicture(private val owner: View, private val sizeCss: Float = 40f, private val onChanged: () -> Unit = {}) {
    /** Whether the row's icon gives way to the picture: only once one has come ([onChanged] says when it changes). */
    val hidesIcon: Boolean get() = bitmap != null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var url: String? = null
        private set
    private var corners = 0f
    private var entity: String? = null
    private var stopConfig: (() -> Unit)? = null
    private var bitmap: Bitmap? = null
    /** The picture being fetched, if one is, and the card it's for (to ask again once the row is back on screen). */
    private var loading: String? = null
    private var lastCtx: VitroCardContext? = null
    private var small: SmallPicture? = null

    /** The side it was last drawn at, px. */
    private var side = 0
    private var shaderSize = -1

    init {
        // A load waiting for a hidden row to show never reports back once the row goes off screen: asked again on its return.
        owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(v: View) {
                loading = null
                unwatch()
            }
            override fun onViewAttachedToWindow(v: View) {
                val ctx = lastCtx ?: return
                val picture = url ?: return
                entity?.let { watchCorners(ctx, it) }
                bind(ctx, picture, corners)
            }
        })
    }

    /** Only pictures need the release. An attached one can outlive the config it was made with (warm start). */
    fun bind(ctx: VitroCardContext, picture: String?, entityId: String) {
        if (picture == null) {
            unwatch()
            entity = null
        } else if (entityId != entity || ctx !== lastCtx) {
            unwatch()
            entity = entityId
            watchCorners(ctx, entityId)
        }
        bind(ctx, picture, corners)
    }

    private fun watchCorners(ctx: VitroCardContext, id: String) {
        fun refresh() {
            val radius = StateBadgeImage.badgeCorners(ctx, id, sizeCss)
            if (radius == corners) return
            corners = radius
            owner.invalidate()
        }
        if (owner.isAttachedToWindow && stopConfig == null) {
            stopConfig = ctx.watchConfig {
                ctx.main.post { if (stopConfig != null && lastCtx === ctx && entity == id) refresh() }
            }
        }
        // Subscribe before reading so an answer between the two can't be missed.
        refresh()
    }

    private fun unwatch() {
        stopConfig?.invoke()
        stopConfig = null
    }

    /** [picture] as the row's picture; its icon, never a blank badge, until one comes ([PictureFallback]: none for a minute after a failure). */
    fun bind(ctx: VitroCardContext, picture: String?, corners: Float) {
        val newUrl = if (ctx.theme.dark) picture?.let(StateBadgeImage::darkBrandUrl) else picture
        this.corners = corners
        lastCtx = ctx
        if (newUrl != url) {
            url = newUrl
            small?.clear()
            loading = null
            bitmap = null
            paint.shader = null
            shaderSize = -1
            owner.invalidate()
            onChanged()
        }
        val u = url ?: return
        if (bitmap != null || loading == u || PictureFallback.skip(u)) return
        loading = u
        val gen = PictureFallback.started()
        small?.clear()
        small = SmallPicture(ctx, owner, usual = sizeCss) { side to side }.also { it.load(u) { bmp ->
            if (loading == u) loading = null
            PictureFallback.ended(u, gen, bmp)
            if (url != u || bmp == null) return@load
            bitmap = bmp
            paint.shader = null
            shaderSize = -1
            owner.invalidate()
            onChanged()
        } }
    }

    /** Draws the picture at ([left], [top]) of side [size]. True when it did (hiding the icon). */
    fun draw(canvas: Canvas, left: Int, top: Int, size: Int): Boolean {
        if (url == null) return false
        val b = bitmap ?: return false
        if (b.width <= 0 || b.height <= 0 || size <= 0) return false
        if (side != size) { side = size; small?.look() }
        if (paint.shader == null || shaderSize != size) {
            val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = maxOf(size / b.width.toFloat(), size / b.height.toFloat())
            // From its top left: state-badge's `background-size: cover` names no position.
            shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
            paint.shader = shader
            shaderSize = size
        }
        canvas.save()
        canvas.translate(left.toFloat(), top.toFloat())
        val r = corners * owner.resources.displayMetrics.density
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, paint)
        canvas.restore()
        return true
    }
}
