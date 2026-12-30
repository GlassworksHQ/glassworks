/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import dev.glassworks.engine.CssPx

/** Device px in a CSS px where Android's scale is [density] ([CssPx.scale]). */
internal fun geckoScale(density: Float): Float = CssPx.scale(density)

/**
 * The page's context: [base]'s resources, or [PageResources] over them where GeckoView's scale isn't Android's or the page has a Zoom
 * ([screen] is then the screen it's on). Asked each time, as the activity stays through a turn, day and night and another density.
 */
internal class PageContext(base: Context, theme: Int, private val screen: Resources? = null) : ContextThemeWrapper(base, theme) {
    @Volatile private var page: PageResources? = null

    /** The last density that is GeckoView's too. */
    @Volatile private var evenDensity = 0f
    private var themed = false
    private var theming = false

    override fun getResources(): Resources {
        val own = super.getResources()
        if (theming) return own
        val density = own.displayMetrics.density
        if (screen == null) {
            if (density == evenDensity) return own
            if (geckoScale(density) == density) {
                evenDensity = density
                return own
            }
        }
        page?.takeIf { it.own === own && it.isCurrent }?.let { return it }
        return PageResources(own, screen ?: own).also { page = it }
    }

    /** Made by the resources themselves, which keep it up to date: a theme made by [PageResources] would stay as it was. */
    override fun getTheme(): Resources.Theme {
        if (themed || theming) return super.getTheme()
        theming = true
        try {
            return super.getTheme().also { themed = true }
        } finally {
            theming = false
        }
    }
}

/**
 * [own] at GeckoView's scale, on [screen]: what's laid out in the page's CSS px, its texts too, reads it from here. Only the metrics'
 * `density` is other than [own]'s. `densityDpi` stays Android's, by which it decides whether to resize a picture.
 * Android's text size setting still counts for sp, which only Glassworks' own messages have.
 *
 * What Android looks up itself (a dialog's theme, a picture) goes by the metrics and the configuration it was made with, so
 * [PageContext] makes a new one once [own] has others ([isCurrent]). A view keeps the one it was made with: what it reads from it
 * is always [own]'s of the moment.
 */
@Suppress("DEPRECATION")
internal class PageResources(val own: Resources, private val screen: Resources) : Resources(own.assets, own.displayMetrics, own.configuration) {
    private val madeWith = own.assets
    private val madeFor = Configuration(own.configuration)
    private val madeAt = DisplayMetrics().apply { setTo(own.displayMetrics) }
    val isCurrent: Boolean get() = own.assets === madeWith && own.displayMetrics == madeAt && own.configuration == madeFor

    /** Android's scale of the screen, whatever Zoom the page has. */
    val screenDensity: Float get() = screen.displayMetrics.density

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

    override fun getDimension(id: Int): Float = own.getDimension(id)
    override fun getDimensionPixelOffset(id: Int): Int = own.getDimensionPixelOffset(id)
    override fun getDimensionPixelSize(id: Int): Int = own.getDimensionPixelSize(id)
}
