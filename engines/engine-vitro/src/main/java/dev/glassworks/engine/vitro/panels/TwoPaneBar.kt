/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl

/** ha-top-app-bar-fixed .title uses the viewport breakpoint, even when the pane has less room. */
internal fun View.insetPanelTitle(ctx: VitroCardContext, viewportWidth: Int) {
    val gap = ctx.px(if (viewportWidth / ctx.dp > NativePanels.NARROW_MAX_CSS) 24f else 8f)
    if (pageRtl(this)) setPadding(0, 0, gap, 0) else setPadding(gap, 0, 0, 0)
}

/** Both panels put a pill-shaped ha-button with --ha-box-shadow-l above their scrolling content. */
internal class TwoPaneContent(ctx: VitroCardContext, private val fab: View) : MirrorFrameLayout(ctx.context) {
    private val shadow = DialogShadow(ctx.theme.dark, ctx.dp, ctx.px(48f) / 2f)

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === fab) shadow.draw(canvas, child)
        return super.drawChild(canvas, child, drawingTime)
    }
}
