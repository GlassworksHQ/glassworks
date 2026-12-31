/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.CoverFavoritesView
import dev.glassworks.engine.vitro.cards.LegacyCoverDialog
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VerticalCoverSliderView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LegacyCoverDialogTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val sizes = listOf(1024 to 800, 1440 to 900, 480 to 1280, 960 to 480)
    private val purple = Color.rgb(146, 107, 199)

    private fun sheet(
        w: Int, h: Int, position: Int?, dark: Boolean, version: String,
        cover: String = "open", features: Int = 15, vars: Map<String, String> = emptyMap(),
    ): MoreInfoSheet {
        MdiIcons.init(activity)
        val store = EntityStore()
        val state = EntityState("cover.study", cover, mapOf("friendly_name" to "Study blind", "device_class" to "blind",
            "current_position" to position, "supported_features" to features), lastChanged = 300.0)
        store.putLocal(state)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, haConfig = { JSONObject().put("version", version) },
            theme = ThemeResolver.resolve(ThemeCatalog(haVersion = version), dark).let { it.copy(vars = it.vars + vars) }, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, now = { 600_000L },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callWs = { _, done -> done(true, JSONObject("""{"options":{"cover":{"favorite_positions":[15,62.5]}}}"""), null) },
        )
        val width = ctx.px(w.toFloat())
        val height = ctx.px(h.toFloat())
        activity.window.decorView.layout(0, 0, width, height)
        val sheet = MoreInfoSheet(ctx) {}
        val previous = AnimatorScale.reader
        try {
            AnimatorScale.reader = { 0f }
            sheet.show(state.entityId)
        } finally { AnimatorScale.reader = previous }
        shadowOf(Looper.getMainLooper()).idle()
        sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, width, height)
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun MoreInfoSheet.bounds(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    @Test fun positionAndFavoritesFollowTheViewportAndUseTheFullSheet() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                for ((w, h) in sizes) {
                    val s = sheet(w, h, 60, false, if (w == 480 || w == 1440) "2026.10.4" else "2026.11.3")
                    val slider = s.bounds(all(s).filterIsInstance<VerticalCoverSliderView>().single())
                    val favorites = s.bounds(all(s).filterIsInstance<CoverFavoritesView>().single())
                    fun expect(css: Float, actual: Int) = assertEquals("at $w by $h, density $dp", css * dp, actual.toFloat(), 2f)
                    expect(130f, slider.width())
                    expect((h * .45f).coerceIn(200f, 320f), slider.height())
                    val menu = all(s).filterIsInstance<MdiIconView>().single { it.icon == "mdi:menu" }
                    val modes = s.bounds(menu.parent.parent as View)
                    expect(24f, modes.top - slider.bottom)
                    expect(48f, modes.height())
                    expect(36f, favorites.height())
                    if (w > 870 && h > 500) expect(664.8f, s.surface.height)
                    if (h == 480) assertTrue(modes.bottom > s.height)
                    else expect(24f, s.surface.bottom - favorites.bottom)
                    // 48 above the sheet, 68 header, 24 padding, 96.8 state and half of the spare 567.2.
                    if (w == 480) expect(520.4f, slider.top)
                    else expect(24f, favorites.top - modes.bottom)
                }
            }
        } finally { metrics.density = original }
    }

    @Test fun theHandleStaysInsideTheTranslatedFillOnBothSidesOfHalfOpen() {
        for (position in listOf(30, 60, 100)) {
            val s = sheet(1024, 800, position, false, "2026.11.3")
            val slider = all(s).filterIsInstance<VerticalCoverSliderView>().single()
            val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
            slider.draw(Canvas(bitmap))
            val edge = 320 - (320 - 2 * 16.25 - 4) * position / 100
            val y = (edge - 18.25).toInt()
            assertEquals(Color.WHITE, bitmap.getPixel(35, y))
            assertEquals(purple, bitmap.getPixel(30, y))
            assertEquals(purple, bitmap.getPixel(65, edge.toInt() - 2))
            assertEquals(51, Color.alpha(bitmap.getPixel(65, edge.toInt() + 2)))
            assertTrue(Color.alpha(bitmap.getPixel(1, edge.toInt() - 1)) < 255)
            bitmap.recycle()
        }
    }

    /** Gecko snaps the bar and its handle to whole pixels, so no row is a blend, and the pill's corners are smooth. */
    @Test fun theBarAndHandleSitOnWholePixelsAndTheCornersAreSmooth() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (position in listOf(7, 30, 60, 85)) {
                metrics.density = dp
                val slider = all(sheet(1024, 800, position, false, "2026.11.3")).filterIsInstance<VerticalCoverSliderView>().single()
                val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
                slider.draw(Canvas(bitmap))
                val rows = (0 until bitmap.height).map { bitmap.getPixel(bitmap.width / 2, it) }.distinct()
                assertEquals("purple, white and the track at $dp, $position%: ${rows.map(Integer::toHexString)}", 3, rows.size)
                val corner = (0 until (36 * dp).toInt()).map { Color.alpha(bitmap.getPixel(it, (4 * dp).toInt())) }
                assertTrue("a soft corner at $dp: $corner", corner.any { it in 1..50 || it in 52..254 })
                assertEquals("nothing outside the pill", 0, Color.alpha(bitmap.getPixel(0, 0)))
                bitmap.recycle()
            }
        } finally { metrics.density = original }
    }

    /** Rows read off Home Assistant's own dialog (frontend 20261028.8) at 1.5 px per CSS px. */
    @Test fun theSliderAndItsBarLandOnHomeAssistantsPixels() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            metrics.density = 1.5f
            // The slider's top and the bar's end from the sheet's top: window, position, two rows.
            for ((window, position, rows) in listOf(
                Triple(1024 to 800, 30, 283 to 636), Triple(1024 to 800, 60, 283 to 508),
                Triple(480 to 1280, 30, 709 to 1061), Triple(480 to 1280, 60, 709 to 933),
            )) {
                val s = sheet(window.first, window.second, position, false, "2026.11.3")
                val slider = all(s).filterIsInstance<VerticalCoverSliderView>().single()
                val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
                slider.draw(Canvas(bitmap))
                val end = (0 until bitmap.height).first { Color.alpha(bitmap.getPixel(bitmap.width / 2, it)) < 255 }
                val top = s.bounds(slider).top - s.surface.top
                assertEquals("$window at $position%", rows, top to top + end)
                bitmap.recycle()
            }
        } finally { metrics.density = original }
    }

    /** `--state-cover-inactive-color` is the open color on the position control, so only an unavailable cover is gray. */
    @Test fun aClosedOrUnknownCoversSliderHasTheOpenColor() {
        fun bar(cover: String, position: Int?, version: String, vars: Map<String, String> = emptyMap()): Int {
            val slider = all(sheet(1024, 800, position, false, version, cover, vars = vars)).filterIsInstance<VerticalCoverSliderView>().single()
            val bitmap = Bitmap.createBitmap(slider.width, slider.height, Bitmap.Config.ARGB_8888)
            slider.draw(Canvas(bitmap))
            return bitmap.getPixel(slider.width / 2, 10).also { bitmap.recycle() }
        }
        for (version in listOf("2026.10.4", "2026.11.3")) {
            val open = bar("open", 30, version)
            assertEquals("the bar hangs from the top", 255, Color.alpha(open))
            assertEquals("closed on $version", open, bar("closed", 0, version))
            assertEquals("unknown on $version", open, bar("unknown", null, version))
            assertNotEquals("unavailable on $version", open, bar("unavailable", null, version))
            // A theme's inactive color is what the control replaces. Its color for the state itself wins.
            assertEquals("inactive on $version", open, bar("unknown", null, version, mapOf("state-cover-inactive-color" to "#00ff00")))
            val own = bar("closed", 0, version, mapOf("state-cover-closed-color" to "#00ff00"))
            assertTrue("closed's own color on $version: ${Integer.toHexString(own)}", Color.green(own) > 250 && Color.red(own) < 5)
        }
    }

    /** more-info-cover puts nothing below the state for a cover without features. A lone Stop keeps the buttons' height. */
    @Test fun aCoverThatCannotDoAnythingLeavesNoEmptySpace() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (version in listOf("2026.10.4", "2026.11.3")) {
                metrics.density = dp
                fun control(features: Int): Int {
                    val dialog = all(sheet(1024, 800, null, false, version, features = features)).filterIsInstance<LegacyCoverDialog>().single() as ViewGroup
                    return (0 until dialog.childCount).map(dialog::getChildAt).single { it.javaClass == FrameLayout::class.java }
                        .let { if (it.visibility == View.GONE) 0 else it.height }
                }
                assertEquals("nothing at $dp on $version", 0, control(0))
                assertEquals("a lone Stop at $dp on $version", Math.round(320 * dp), control(8))
            }
        } finally { metrics.density = original }
    }

    @Test fun pictures() {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        for ((w, h) in sizes) for (dark in listOf(false, true)) for (position in listOf(30, 60)) {
            val s = sheet(w, h, position, dark, "2026.11.3")
            val bitmap = Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(if (dark) Color.DKGRAY else Color.LTGRAY)
            s.draw(Canvas(bitmap))
            assertTrue("the surface has drawn", bitmap.getPixel(s.width / 2, s.height / 2) != if (dark) Color.DKGRAY else Color.LTGRAY)
            val file = File(dir, "cover-$w-$h-$dark-$position.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        for ((name, features) in listOf("unknown" to 15, "nothing" to 0)) for ((w, h) in listOf(1024 to 800, 480 to 1280)) {
            val s = sheet(w, h, null, false, "2026.11.3", if (features == 0) "open" else "unknown", features)
            val bitmap = Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.LTGRAY)
            s.draw(Canvas(bitmap))
            File(dir, "cover-$name-$w-$h.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
