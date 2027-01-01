/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * A section with a color of its own draws its cards' shadows itself. Beside a card that always moves it's on a layer, which ends at its
 * edge: not while a shadow goes on past that. Drawn by Robolectric's hardware renderer, as a software draw has no layers of its own.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SectionShadowTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
    private val scale = AnimatorScale.reader
    private lateinit var view: VitroView

    @Before fun animated() {
        AnimatorScale.reader = { 1f }
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    }

    @After fun back() {
        AnimatorScale.reader = scale
        System.clearProperty("robolectric.pixelCopyRenderMode")
    }

    private fun theme(shadow: String) = ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(mapOf(
        "primary-background-color" to "#ffffff", "ha-card-background" to "#ffffff", "ha-card-border-width" to "0px", "ha-card-box-shadow" to shadow,
    ))))

    private fun show(shadow: String) {
        val tile = """{"type":"tile","entity":"light.a"}"""
        val clock = """{"type":"clock","clock_style":"analog","show_seconds":true}"""
        view = VitroView(activity, store, Color.WHITE).apply {
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.BIG
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setThemes(theme(shadow))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"sections","sections":[
                {"background":{"color":"#c8dcff","opacity":100},"cards":[$tile,$tile]},{"cards":[$clock]}]}]}""")), null)
        }
        activity.setContentView(view)
        settle()
    }

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }

    private val cards get() = ParityViews.all(view).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }.toList()
    private val section get() = generateSequence<View>(cards.first()) { it.parent as? View }.first { it is HaGridLayout }
    private val layered get() = section.layerType == View.LAYER_TYPE_HARDWARE

    /** The page as the window's hardware drawing has it. */
    private fun picture(): Bitmap {
        val window = activity.window.decorView
        val all = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        var done = false
        PixelCopy.request(activity.window, all, { done = true }, Handler(Looper.getMainLooper()))
        settle()
        assertTrue("PixelCopy answered", done)
        val at = IntArray(2).also(view::getLocationInWindow)
        return Bitmap.createBitmap(all, at[0], at[1], view.width, view.height)
    }

    /** How dark the page is right past the middle of each of the section's sides: left, top, right and bottom. */
    private fun past(): List<Int> {
        val b = Rect(0, 0, section.width, section.height).also { view.offsetDescendantRectToMyCoords(section, it) }
        val page = picture()
        val by = 3
        return listOf(b.left - by to b.centerY(), b.centerX() to b.top - by, b.right + by - 1 to b.centerY(), b.centerX() to b.bottom + by - 1)
            .map { (x, y) -> 255 - Color.green(page.getPixel(x, y)) }
    }

    private fun assertWhole() = past().let { assertTrue("it goes on past each side: $it", it.all { dark -> dark > 15 }) }

    private fun aShadowPastTheSectionsEdgeIsNotCut() {
        show(WIDE)
        assertWhole()
        assertTrue("no layer", !layered)
    }

    @Test fun aShadowPastTheSectionsEdgeIsNotCutAt150() = aShadowPastTheSectionsEdgeIsNotCut()

    @Test @Config(qualifiers = "w960dp-h480dp-land-tvdpi") fun aShadowPastTheSectionsEdgeIsNotCutAt133() = aShadowPastTheSectionsEdgeIsNotCut()

    @Test fun aShadowWithinTheSectionLeavesItTheLayer() {
        for (shadow in listOf("none", "0 2px 4px rgba(0,0,0,0.4)", "0 0 0 8px rgb(200,0,0)")) {
            show(shadow)
            assertTrue(shadow, layered)
            assertEquals("$shadow: nothing past the edge", listOf(0, 0, 0, 0), past())
        }
    }

    /** A style's answer, or another theme, brings the shadow when the layer is there. */
    @Test fun aShadowThatComesLaterTakesTheLayerAndOneThatGoesGivesItBack() {
        show("none")
        assertTrue("no shadow", layered)
        fun style(shadow: String) = cards.forEach { it.applyStyleCss("ha-card { box-shadow: $shadow; }") }
        repeat(2) {
            style(WIDE)
            settle()
            assertTrue("a style's shadow", !layered)
            assertWhole()
            style("none")
            settle()
            assertTrue("gone again", layered)
        }
        view.setThemes(theme(WIDE))
        settle()
        assertTrue("another theme's", !layered)
        assertWhole()
        view.setThemes(theme("none"))
        settle()
        assertTrue("and back", layered)
    }

    private companion object {
        const val WIDE = "0 6px 28px rgba(0,0,0,0.9)"
    }
}
