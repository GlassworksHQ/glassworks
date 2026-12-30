/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.R

/*
 * The display's size, for what isn't laid out in the dashboard's page (#4159): dialogs, which are windows of their own over
 * the whole screen, how far a sheet slides in, and what pictures and card layers may hold in memory. A card, a view or a
 * condition asks the page for its size instead.
 */

/** The screen's own density while the dashboard has another ([dashboardContext]), else 0. */
@Volatile private var screenDensity = 0f

/**
 * What the dashboard is drawn with: [activity] with Vitro's own few styles over its theme (`VitroTheme`), at the density the
 * app's Zoom asks for (#4239), as GeckoView's `devPixelsPerPx` does for a web page. Automatic, or a Zoom that is the screen's
 * own, has the activity's own resources.
 *
 * It follows the activity's turns and its day and night: only the density is set here.
 */
internal fun dashboardContext(activity: Activity, settings: EngineSettings?): Context {
    val own = activity.resources.displayMetrics
    val dpi = settings?.densityDpi?.takeIf { it > 0 && it != own.densityDpi }
    screenDensity = if (dpi != null) own.density else 0f
    if (dpi == null) return ContextThemeWrapper(activity, R.style.VitroTheme)
    val theme = runCatching { activity.packageManager.getActivityInfo(activity.componentName, 0).themeResource }.getOrDefault(0)
    return ContextThemeWrapper(activity, theme).apply {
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

/** As media queries see it, whole CSS px. */
internal val Resources.displayWidthDp: Int get() = atDensity(configuration.screenWidthDp)
internal val Resources.displayHeightDp: Int get() = atDensity(configuration.screenHeightDp)

/** [dp] of the screen's in the dashboard's: Android leaves a configuration's own sizes alone when the density is overridden. */
private fun Resources.atDensity(dp: Int): Int = if (screenDensity > 0f) (dp * screenDensity / displayMetrics.density).toInt() else dp
