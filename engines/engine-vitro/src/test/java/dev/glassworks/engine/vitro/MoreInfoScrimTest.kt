/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** HA 20261125.1 main.globals.ts, ha-bottom-sheet.ts and ha-dialog.ts, and Web Awesome's show-backdrop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MoreInfoScrimTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun sheet(dark: Boolean = false, vars: Map<String, String> = emptyMap(), closed: () -> Unit = {}): MoreInfoSheet {
        val theme = testTheme(dark)
        val store = EntityStore()
        store.putLocal(EntityState("switch.study", "on", emptyMap()))
        return MoreInfoSheet(testContext(activity, store, theme.copy(vars = theme.vars + vars)), closed)
    }

    private val MoreInfoSheet.color get() = (background as ColorDrawable).color

    @Test fun bothThemesLeave68PercentOfTheDashboard() {
        for (dark in listOf(false, true)) assertEquals(0x52000000, sheet(dark).color)
    }

    @Test fun theSheetTintWinsOverTheLegacyTintAndComposesOverBrightness() {
        val vars = mapOf(
            "ha-bottom-sheet-scrim-color" to "var(--shade)",
            "shade" to "rgba(255,0,0,0.5)",
            "mdc-dialog-scrim-color" to "#0000ff",
        )
        for (dark in listOf(false, true)) {
            val color = sheet(dark, vars).color
            // Over white, half red over 68% brightness leaves red at 84% and green/blue at 34%.
            val white = 255 - Color.alpha(color)
            assertEquals(87.0, white + Color.green(color) * Color.alpha(color) / 255.0, 1.0)
            assertEquals(87.0, white + Color.blue(color) * Color.alpha(color) / 255.0, 1.0)
            assertEquals(214.0, white + Color.red(color) * Color.alpha(color) / 255.0, 1.0)
        }
    }

    private fun checkDimming(filter: String, alpha: Int) {
        val vars = mapOf("ha-dialog-scrim-backdrop-filter" to filter)
        assertEquals(filter, alpha, Color.alpha(sheet(vars = vars).color))
    }

    @Test fun dimmingSurvivesAnUnsupportedFilterOnEitherSide() {
        checkDimming("brightness(68%) blur(5px)", 82)
        checkDimming("blur(5px) brightness(.5)", 128)
        checkDimming("drop-shadow(0 2px 3px rgb(0 0 0 / 0.2))\tBRIGHTNESS( 40% )", 153)
    }

    @Test fun brightnessNamesAreCaseInsensitive() {
        checkDimming("BRIGHTNESS(50%)", 128)
    }

    @Test fun aPercentageBlueSheetTintIsOpaqueBlue() {
        val vars = mapOf("ha-bottom-sheet-scrim-color" to "rgb(0%, 0%, 100%)")
        assertEquals(Color.BLUE, sheet(vars = vars).color)
    }

    @Test fun eachBrightnessIsClampedBeforeMultiplying() {
        checkDimming("brightness(.5) brightness(60%)", 179)
        checkDimming("brightness(200%) brightness(0.4)", 153)
        checkDimming("brightness(-0.2)", 255)
    }

    @Test fun missingOrUnparseableDimmingLeavesTheDashboardAlone() {
        for (value in listOf("none", "blur(2px)", "brightness(abc)", "brightness(NaN)", "brightness(5px)", "brightness(.5")) {
            checkDimming(value, 0)
        }
    }

    @Test fun aSheetCanDisableDimmingAndInheritTheLegacyTint() {
        val vars = mapOf(
            "ha-bottom-sheet-scrim-backdrop-filter" to "none",
            "mdc-dialog-scrim-color" to "var(--shade)",
            "shade" to "#12345680",
        )
        assertEquals(0x80123456.toInt(), sheet(vars = vars).color)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun aCenteredDialogIgnoresTheSheetOverrides() {
        val vars = mapOf("ha-bottom-sheet-scrim-color" to "red", "ha-bottom-sheet-scrim-backdrop-filter" to "none")
        for (dark in listOf(false, true)) {
            assertEquals(0x52000000, sheet(dark, vars).color)
            assertEquals(Color.BLUE, sheet(dark, vars + ("mdc-dialog-scrim-color" to "blue")).color)
        }
    }

    private fun open(closed: () -> Unit = {}): MoreInfoSheet = sheet(closed = closed).also {
        activity.setContentView(it)
        it.show("switch.study")
        it.viewTreeObserver.dispatchOnPreDraw()
        it.enterMotion.runPendingForTests()
    }

    // Seek the real ValueAnimator without depending on the test looper's frame boundaries.
    private fun animator(sheet: MoreInfoSheet) = MoreInfoSheet::class.java.getDeclaredField("scrimAnimator")
        .apply { isAccessible = true }.get(sheet) as ValueAnimator

    private fun verifyFade(duration: Long) {
        var closed = 0
        val sheet = open { closed++ }
        val enter = animator(sheet)
        assertEquals(duration, enter.duration)
        assertEquals(0, Color.alpha(sheet.color))
        // CSS ease at 25%, 50% and 75% is 0.4085, 0.8024 and 0.9605.
        fun checkFrame(anim: ValueAnimator, quarter: Int, alpha: Int) {
            anim.currentPlayTime = duration * quarter / 4
            assertEquals(alpha.toDouble(), Color.alpha(sheet.color).toDouble(), 1.0)
        }
        checkFrame(enter, 1, 33)
        checkFrame(enter, 2, 66)
        enter.end()
        assertEquals(82, Color.alpha(sheet.color))
        sheet.dismiss()
        val exit = animator(sheet)
        assertEquals(duration, exit.duration)
        checkFrame(exit, 0, 82)
        checkFrame(exit, 1, 79)
        checkFrame(exit, 2, 66)
        checkFrame(exit, 3, 33)
        assertEquals(0, closed)
        exit.end()
        assertEquals(0, Color.alpha(sheet.color))
        assertEquals(1, closed)
    }

    @Test fun drawerFadesFor300msAndReversesOnClose() = verifyFade(300L)

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun dialogFadesFor200msAndReversesOnClose() = verifyFade(200L)

    @Test fun dismissingMidEntranceDoesNotMultiplyTheOpacityTwice() {
        val sheet = open()
        val enter = animator(sheet)
        enter.currentPlayTime = enter.duration / 2
        val color = sheet.color
        sheet.dismiss()
        animator(sheet).currentPlayTime = 0
        assertEquals(color, sheet.color)
    }
}
