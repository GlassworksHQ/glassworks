/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.R
import kotlin.math.abs

/*
 * The display's size, for what isn't laid out in the dashboard's page (#4159): how wide a dialog may get, how far a sheet
 * slides in, and what pictures and card layers may hold in memory. A card, a view or a condition asks the page for its size
 * instead ([HostViewport]), and so does a dialog for its shape: Android's height leaves out its own bars, hidden ones too,
 * and a 480 px panel is no 396 px high one.
 */

/**
 * What the dashboard is drawn with: [activity] with Vitro's own few styles over its theme (`VitroTheme`), at the density the
 * app's Zoom asks for (#4239), as GeckoView's `devPixelsPerPx` does for a web page. Automatic, or a Zoom that is the screen's
 * own, has the activity's own resources, but for GeckoView's scale where that is another ([PageContext], #4880).
 *
 * It follows the activity's turns and its day and night: only the density is set here.
 */
internal fun dashboardContext(activity: Activity, settings: EngineSettings?): Context {
    val own = activity.resources.displayMetrics
    val dpi = settings?.densityDpi?.takeIf { it > 0 && it != own.densityDpi }
    if (dpi == null) return PageContext(activity, R.style.VitroTheme).apply { getTheme() }
    val theme = runCatching { activity.packageManager.getActivityInfo(activity.componentName, 0).themeResource }.getOrDefault(0)
    return PageContext(activity, theme, screen = activity.resources).apply {
        applyOverrideConfiguration(densityAlone(dpi))
        this.theme.applyStyle(R.style.VitroTheme, true)
    }
}

/** On Android 6 a new Configuration says a font scale of 1, which would take the place of the panel's own: 0 leaves that alone. */
internal fun densityAlone(dpi: Int) = Configuration().apply { densityDpi = dpi; fontScale = 0f }

/** Glassworks' loading and handoff messages follow Android's text preference outside the HA page. */
internal fun TextView.setPanelTextSize(sp: Float) {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
}

internal val Resources.displayWidthPx: Int get() = displayMetrics.widthPixels
internal val Resources.displayHeightPx: Int get() = displayMetrics.heightPixels

/** The most px a picture can need on a side ([PictureBox.most]), whichever way the screen is turned. */
internal val Resources.displayLongerPx: Int get() = maxOf(displayWidthPx, displayHeightPx)

/** As media queries see it, CSS px: a page 2270 px wide at 2.625x is 870.2 of them, so wider than 870. Whole where the screen is as it comes. */
internal val Resources.displayWidthDp: Float get() = atDensity(configuration.screenWidthDp, displayWidthPx)
internal val Resources.displayHeightDp: Float get() = atDensity(configuration.screenHeightDp, displayHeightPx)

/** Android's scale of the screen, which Glassworks' own pieces beside the page have. */
internal val Resources.screenDensity: Float get() = (this as? PageResources)?.screenDensity ?: displayMetrics.density

/**
 * [dp] of the screen's in the dashboard's: Android leaves a configuration's own sizes alone when the density is overridden.
 * They're whole, up to one short of the screen's [px], which say it exactly unless a system bar takes some of them.
 */
private fun Resources.atDensity(dp: Int, px: Int): Float {
    val own = (this as? PageResources)?.screenDensity ?: return dp.toFloat()
    val shown = if (abs(px - dp * own) < own) px.toFloat() else dp * own
    return shown * GeckoTextCut.appUnitsPerDevPx(displayMetrics.density) / 60f
}
