/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** hui-conditional-row hides its wrapper, so even a hidden row can receive the next screen change. */
internal class ConditionalRowHolder(
    private val ctx: VitroCardContext,
    private val row: View,
    private val conditions: List<VisibilityCondition>,
    private val fixGaps: () -> Unit,
) : FrameLayout(ctx.context), FractionalHeight {
    init {
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun fractionalHeight(): Float {
        val inner = row as? FractionalHeight
        return if (inner != null && row.visibility != GONE) inner.fractionalHeight() else measuredHeight.toFloat()
    }

    override fun placeAt(exactTop: Float, top: Int) {
        if (row.visibility != GONE) (row as? FractionalHeight)?.placeAt(exactTop, top + row.top)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        update()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        update() // A detached card may have missed the resize.
    }

    fun update() {
        val widthDp = resources.configuration.screenWidthDp.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels / ctx.dp).toInt()
        val userId = ctx.haUser().optString("id", "").ifEmpty { null }
        val shown = conditions.all { VisibilityCondition.evaluateAt(it, ctx.now(), ctx.store::get, widthDp, userId, ctx.scope.viewColumns) }
        val want = if (shown) VISIBLE else GONE
        if (visibility == want) return
        visibility = want
        fixGaps()
    }
}
