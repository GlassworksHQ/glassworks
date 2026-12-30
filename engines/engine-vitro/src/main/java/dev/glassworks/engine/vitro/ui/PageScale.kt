/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper

/**
 * Device px in a CSS px where Android's scale is [density] (#4880). Gecko counts in app units, 60 to a CSS px, and has a whole
 * number of them in a device px: at 420 dpi 23, so its CSS px is 60/23 device px, 2.609, where Android's dp is 2.625. The same at
 * 160, 240, 320 and 480 dpi.
 */
internal fun geckoScale(density: Float): Float = 60f / GeckoTextCut.appUnitsPerDevPx(density)

/**
 * The page's context: [base]'s resources, or [PageResources] over them where GeckoView's scale isn't Android's. Asked each time,
 * as the activity stays through a turn, day and night and another density.
 */
internal class PageContext(base: Context, theme: Int) : ContextThemeWrapper(base, theme) {
    @Volatile private var page: PageResources? = null
    private var themed = false
    private var theming = false

    override fun getResources(): Resources {
        val own = super.getResources()
        if (theming) return own
        val density = own.displayMetrics.density
        if (geckoScale(density) == density) return own
        page?.takeIf { it.own === own && it.isCurrent }?.let { return it }
        return PageResources(own).also { page = it }
    }

    /** Made by the resources themselves, which keep it up to date: a theme made by [PageResources] would stay as it was. */
    override fun getTheme(): Resources.Theme {
        if (themed || theming) return super.getTheme()
        theming = true
        return super.getTheme().also { theming = false; themed = true }
    }
}

/**
 * [own] at GeckoView's scale: what's laid out in the page's CSS px, its texts too, reads it from here. Only the metrics' `density` is
 * other than [own]'s. `densityDpi` stays Android's, by which it decides whether to resize a picture.
 * Android's text size setting still counts for sp, which only Glassworks' own messages have.
 *
 * A view keeps the resources it was made with, so the metrics and the configuration are always [own]'s of the moment. What Android
 * itself looks up (a dialog's theme) comes from the assets it was made with: [PageContext] makes a new one when those are others.
 */
@Suppress("DEPRECATION")
internal class PageResources(val own: Resources) : Resources(own.assets, own.displayMetrics, own.configuration) {
    private val madeWith = own.assets
    val isCurrent: Boolean get() = own.assets === madeWith

    val androidDensity: Float get() = own.displayMetrics.density

    /** What [of] said, and the same at GeckoView's scale. Never changed once made: charts and pictures read it on other threads. */
    private class Scaled(of: DisplayMetrics) {
        val from = DisplayMetrics().apply { setTo(of) }
        val page = DisplayMetrics().apply {
            setTo(of)
            density = geckoScale(of.density)
        }
    }

    @Volatile private var scaled: Scaled? = null

    // A new one only once the screen has other metrics: this is read while cards are measured and drawn.
    override fun getDisplayMetrics(): DisplayMetrics {
        @Suppress("USELESS_ELVIS") val now = (own ?: return super.getDisplayMetrics()).displayMetrics // Resources' constructor may ask
        scaled?.takeIf { it.from == now }?.let { return it.page }
        return Scaled(now).also { scaled = it }.page
    }

    @Suppress("USELESS_ELVIS")
    override fun getConfiguration(): Configuration = (own ?: return super.getConfiguration()).configuration
}
