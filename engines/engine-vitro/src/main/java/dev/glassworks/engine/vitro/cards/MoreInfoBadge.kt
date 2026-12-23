/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.Gravity
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildrenNow
import dev.glassworks.engine.vitro.ui.pageRtl

/**
 * `state-info`'s 40 px `state-badge` in a More Info row (`stateColor`, frontend 20261125.5): the entity's picture
 * (`entity_picture_local`, else `entity_picture`, #3699), or its 24 px icon in the state's color.
 */
internal class MoreInfoBadge(private val ctx: VitroCardContext, private val entityId: String) : FrameLayout(ctx.context) {
    private val icon = MdiIconView(ctx.context)
    private val picture = EntityRowSupport.RowBadgePicture(this, ::showIcon)

    init {
        setWillNotDraw(false)
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
    }

    private fun showIcon() {
        icon.visibility = if (picture.hidesIcon) GONE else VISIBLE
    }

    fun bind(s: EntityState?) {
        // `stateColorCss`: an active entity in its state's color and an unavailable one in `--state-unavailable-color`; an
        // inactive one in the icon color (the badge's `--state-inactive-color: initial`).
        val tint = s?.takeIf { it.isActive || it.state == "unavailable" }?.let { HaStateColor.of(ctx, it) } ?: ctx.theme.stateIconColor
        icon.setIcon(MdiIcons.resolveIconName(null, s), tint)
        picture.bind(ctx, EntityRowSupport.rowPictureUrl(EntityRowConfig(entity = entityId), s), corners())
    }

    /** `getClass`: an update's picture is square and a media player's has 8 %; any other takes the theme's picture corners. */
    private fun corners(): Float = when (entityId.substringBefore('.')) {
        "update", "media_player" -> EntityRowSupport.badgeCorners(entityId)
        else -> if (HaRelease.has(HaChange.STATE_BADGE_PICTURE_CORNERS, ctx.haConfig())) {
            ThemeResolver.parseDimensionDp(ctx.theme.vars["ha-picture-border-radius"], 12f).coerceIn(0f, 20f)
        } else 20f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        picture.draw(canvas, 0, 0, width)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The flex-shrunk badge can be an odd pixel wider than the icon. CENTER leaves that pixel on the right even in
        // RTL, but HA leaves it at the inline end.
        if (pageRtl(this)) mirrorChildrenNow(this)
    }
}
