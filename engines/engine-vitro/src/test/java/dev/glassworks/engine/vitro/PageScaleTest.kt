/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.PageResources
import dev.glassworks.engine.vitro.ui.dashboardContext
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.geckoScale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.math.abs

/** The page has GeckoView's scale, a whole number of app units to a device px (#4880), and follows the activity in all else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 30, 34], qualifiers = "w400dp-h800dp-port-notnight-mdpi")
class PageScaleTest {
    private lateinit var controller: ActivityController<Activity>
    private val activity: Activity get() = controller.get()

    private fun open(dpi: Int, zoom: Float = 0f): Context {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        return dashboardContext(activity, EngineSettings(emptyList(), zoom, remoteDebugging = false))
    }

    private fun change(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        controller.configurationChange()
    }

    @After fun automatic() { open(160) }

    @Test fun wholeScalesHaveTheActivitysOwnResources() {
        for (dpi in listOf(160, 240, 320, 480)) {
            val page = open(dpi)
            assertSame("$dpi dpi", activity.resources, page.resources)
            assertSame("$dpi dpi, a view's", activity.resources, View(page).resources)
        }
    }

    @Test fun theOthersHaveGeckoViewsScale() {
        for ((dpi, per) in mapOf(213 to 45, 280 to 34, 360 to 27, 420 to 23, 520 to 18, 560 to 17)) {
            val page = open(dpi).resources
            val own = activity.resources.displayMetrics
            assertEquals("$dpi dpi", 60f / per, page.displayMetrics.density, 0f)
            assertEquals("the app's own screens stay as they are", dpi / 160f, own.density, 1e-4f)
            assertEquals("a picture isn't resized", own.densityDpi, page.displayMetrics.densityDpi)
            assertEquals(own.densityDpi, page.configuration.densityDpi)
            assertEquals(own.widthPixels to own.heightPixels, page.displayMetrics.run { widthPixels to heightPixels })
        }
    }

    @Test fun textAndBoxesHaveTheSame() {
        val page = open(420)
        val scale = page.resources.displayMetrics.density
        assertEquals(14f * scale, TextView(page).apply { setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f) }.textSize, 1e-3f)
        assertEquals("the app's own", 14f * 2.625f, TextView(activity).apply { setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f) }.textSize, 1e-3f)
    }

    /** As the web page has it: 1050 px across are 402.5 CSS px of 60/23 px. */
    @Test fun theDisplaysSizeIsInThePagesOwnPx() {
        val page = open(420).resources
        assertEquals(1050, page.displayMetrics.widthPixels)
        assertEquals(400, page.configuration.screenWidthDp)
        assertEquals(402.5f, page.displayWidthDp, 0.01f)
        assertEquals(805f, page.displayHeightDp, 0.01f)
    }

    @Test fun aZoomHasGeckoViewsScaleToo() {
        val page = open(240, zoom = 2.625f).resources
        assertEquals(420, page.displayMetrics.densityDpi)
        assertEquals(60f / 23, page.displayMetrics.density, 0f)
        assertEquals("600 px", 230f, page.displayWidthDp, 0.01f)
        // Another page, a preview or another activity's, is none of this one's business.
        dashboardContext(activity, null)
        assertEquals("600 px still", 230f, page.displayWidthDp, 0.01f)
        change("+320dpi")
        assertEquals("the zoom stays when the screen's density changes", 60f / 23, page.displayMetrics.density, 0f)
        assertEquals("800 px", 306.67f, page.displayWidthDp, 0.01f)
        change("+night")
        assertEquals("and so do day and night", Configuration.UI_MODE_NIGHT_YES, page.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
    }

    /** The activity isn't made again for these: a view that was there before sees them, through the resources it was made with. */
    @Test fun changesReachAViewThatWasThere() {
        val page = open(420)
        val view = View(page)
        assertTrue(view.resources is PageResources)
        change("w800dp-h400dp-land-night-420dpi")
        for (now in listOf(view.resources, page.resources)) {
            assertEquals(Configuration.ORIENTATION_LANDSCAPE, now.configuration.orientation)
            assertEquals(Configuration.UI_MODE_NIGHT_YES, now.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            assertEquals(2100 to 1050, now.displayMetrics.run { widthPixels to heightPixels })
            assertEquals(805f, now.displayWidthDp, 0.01f)
            assertEquals(402.5f, now.displayHeightDp, 0.01f)
        }
        change("+560dpi")
        for (now in listOf(view.resources, page.resources)) assertEquals(60f / 17, now.displayMetrics.density, 0f)
        change("+320dpi")
        assertSame("a whole scale has the activity's own again", activity.resources, page.resources)
        assertEquals(2f, view.resources.displayMetrics.density, 0f)
    }

    /** From Android 14 on, sp goes through the density: at the page's scale there. Robolectric has no other font size on Android 6. */
    @Config(sdk = [30, 34])
    @Test fun glassworksOwnMessagesFollowAndroidsTextSize() {
        RuntimeEnvironment.setFontScale(1.3f)
        val page = open(420).resources
        assertEquals(1.3f, page.configuration.fontScale, 0f)
        assertEquals(13f * 2.625f, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, page.displayMetrics), 0.25f)
        RuntimeEnvironment.setFontScale(1f)
    }

    /** What Android looks up itself, by the resources' inner state: a dimension, and how far a finger may slip. */
    @Test fun androidsOwnSizesFollowTheScreen() {
        val page = open(420)
        val view = View(page)
        fun slop() = ViewConfiguration.get(page).scaledTouchSlop
        fun check(dpi: Int) {
            val own = activity.resources
            for ((who, at) in mapOf("the page" to page.resources, "a view that was there" to view.resources)) {
                assertEquals("$who at $dpi", 48f * dpi / 160, at.getDimension(android.R.dimen.app_icon_size), 0.5f)
                assertEquals("$who at $dpi", own.getDimensionPixelSize(android.R.dimen.app_icon_size), at.getDimensionPixelSize(android.R.dimen.app_icon_size))
                assertEquals("$who at $dpi", own.getDimensionPixelOffset(android.R.dimen.app_icon_size), at.getDimensionPixelOffset(android.R.dimen.app_icon_size))
            }
            assertEquals("$dpi, touch slop", ViewConfiguration.get(activity).scaledTouchSlop, slop())
        }
        check(420)
        val was = slop()
        change("+560dpi")
        check(560)
        assertTrue("more px at 560 dpi than $was", slop() > was)
        change("+320dpi")
        check(320)
        assertTrue("fewer px at 320 dpi than $was", slop() < was)
    }

    /** `@media (max-width: 870px)` on a page of 870.17: it's wider. */
    @Test fun aWidthKeepsItsFraction() {
        // What Android says of 2270 px at 2.625x, cut to whole.
        RuntimeEnvironment.setQualifiers("w864dp-h600dp-land-420dpi")
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        val page = dashboardContext(activity, null).resources
        page.own().displayMetrics.widthPixels = 2270
        assertTrue("${page.displayWidthDp}", page.displayWidthDp > 870)
        page.own().displayMetrics.widthPixels = 2269
        assertTrue("${page.displayWidthDp}", page.displayWidthDp <= 870)
    }

    private fun android.content.res.Resources.own() = (this as PageResources).own

    /** Read while cards are measured and drawn: nothing new for each read. */
    @Test fun aReadMakesNothingNew() {
        val page = open(420)
        val resources = page.resources
        val metrics = resources.displayMetrics
        repeat(3) {
            assertSame(resources, page.resources)
            assertSame(metrics, page.resources.displayMetrics)
        }
        change("+560dpi")
        assertNotEquals(metrics.density, resources.displayMetrics.density)
        assertEquals("what was handed out isn't changed", 60f / 23, metrics.density, 0f)
        assertSame(resources.displayMetrics, resources.displayMetrics)
    }

    /** Android looks a dialog's theme up in the resources itself. */
    @Config(sdk = [30, 34])
    @Test fun aDialogFollowsDayAndNight() {
        val page = open(420)
        fun light(): Boolean {
            val theme = Dialog(page, android.R.style.Theme_DeviceDefault_DayNight).context.theme
            return TypedValue().also { assertTrue(theme.resolveAttribute(android.R.attr.isLightTheme, it, true)) }.data != 0
        }
        assertTrue(light())
        change("+night")
        assertTrue(!light())
        change("+notnight")
        assertTrue(light())
    }

    /** `VitroTheme`'s one line of text style, in the one theme the page has. */
    @Test fun thePagesThemeIsVitros() {
        for (dpi in listOf(320, 420)) {
            val page = open(dpi)
            assertSame(page.theme, page.theme)
            assertEquals("$dpi dpi", 1f, TextView(page).lineSpacingMultiplier, 0f)
            assertSame("the theme's resources are the ones Android updates", activity.resources, page.theme.resources)
        }
    }

    @Test fun itsNearAndroidsScale() {
        for (dpi in 120..640) {
            val scale = geckoScale(dpi / 160f)
            assertEquals("$dpi dpi", dpi / 160f, scale, dpi / 160f * 0.035f)
            // The whole number of app units nearest Android's, as GeckoView takes it.
            val units = 60 / scale.toDouble()
            assertEquals("$dpi dpi", Math.rint(units), units, 1e-4)
            assertTrue("$dpi dpi: $units", abs(units - 9600.0 / dpi) <= 0.5 + 1e-4)
            assertEquals("$dpi dpi", GeckoTextCut.appUnitsPerDevPx(dpi / 160f), Math.round(units).toInt())
            assertEquals("$dpi dpi, asked again", scale, geckoScale(scale), 0f)
        }
    }
}
