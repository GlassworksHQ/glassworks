/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** The page draws a card's shadow and glass for it: none while the card itself isn't drawn yet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UndrawnCardTest {
    private val store = EntityStore()
    private val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
    private lateinit var view: VitroView
    private val worker = CardGlass.worker

    @Before fun atOnce() { CardGlass.worker = Executor { it.run() } }

    @After fun close() {
        CardGlass.worker = worker
        controller.close()
    }

    private fun on(id: String) = store.putLocal(EntityState(id, "on", mapOf("friendly_name" to id)))

    private fun show(shown: String, vararg theme: Pair<String, String>) {
        val vars = mapOf("ha-card-border-width" to "0px") + theme
        view = VitroView(controller.get(), store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 1_000
            useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }))
            setThemes(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(vars))))
            resourcesList = emptyList()
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$shown]}""")), null)
        }
        controller.get().setContentView(view)
        repeat(4) { frame() }
    }

    private fun frame() {
        ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 1200)
        view.viewTreeObserver.dispatchOnGlobalLayout()
        view.viewTreeObserver.dispatchOnPreDraw()
    }

    private val cards get() = ParityViews.all(view).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }.toList()

    private fun reds(): Int {
        val bitmap = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        val data = IntArray(960 * 1200).also { bitmap.getPixels(it, 0, 960, 0, 0, 960, 1200) }
        return data.count { it == Color.RED }
    }

    private val shadow = arrayOf("ha-card-background" to "white", "ha-card-box-shadow" to "0 0 0 6px rgb(255,0,0)")
    private val section = """{"type":"sections","sections":[{"type":"grid","cards":[{"type":"tile","entity":"light.a"}]}]}"""

    private fun hold(held: Boolean) = cards.single().let { (it.parent as HaGridLayout).holdBack(it, held) }

    @Test fun aHeldBackCardHasNoShadow() {
        on("light.a")
        show(section, *shadow)
        assertTrue(reds() > 0)
        hold(true)
        repeat(3) { frame() }
        assertEquals(0, reds())
        hold(false)
        repeat(3) { frame() }
        assertTrue(reds() > 0)
    }

    @Test fun aHeldBackCardHasNoGlass() {
        on("light.a")
        show(section, "ha-card-background" to "rgba(255, 0, 0, 0.5)", CardGlass.VARIABLE to "blur(12px)", "lovelace-background" to "linear-gradient(blue, green)")
        val glass = view.backdropController.glass
        assertEquals(1, glass.shownPieces.size)
        hold(true)
        repeat(3) { frame() }
        assertEquals(0, glass.shownPieces.size)
        hold(false)
        repeat(3) { frame() }
        assertEquals(1, glass.shownPieces.size)
    }

    @Test fun aCardThatIsStillBlankHasNoShadow() {
        show("""{"cards":[{"type":"tile","entity":"light.a"}]}""", *shadow)
        assertNotNull(cards.single().loadingSlot)
        assertEquals("nothing of it before half a second", 0, reds())
        on("light.a")
        repeat(3) { frame() }
        assertTrue(reds() > 0)
    }
}
