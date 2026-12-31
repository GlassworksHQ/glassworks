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
import dev.glassworks.engine.vitro.ui.CardShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun show(shown: String, theme: Map<String, String>) {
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

    private fun colors(bitmap: Bitmap): IntArray = IntArray(960 * 1200).also { bitmap.getPixels(it, 0, 960, 0, 0, 960, 1200) }

    private fun reds(): Int = colors(Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }).count { it == Color.RED }

    private val shadow = mapOf("ha-card-background" to "white", "ha-card-box-shadow" to "0 0 0 6px rgb(255,0,0)")
    private val section = """{"type":"sections","sections":[{"type":"grid","cards":[{"type":"tile","entity":"light.a"}]}]}"""

    private fun hold(held: Boolean) = cards.single().let { (it.parent as HaGridLayout).holdBack(it, held) }

    @Test fun aHeldBackCardHasNoShadow() {
        on("light.a")
        show(section, shadow)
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
        show(section, mapOf("ha-card-background" to "rgba(255, 0, 0, 0.5)", CardGlass.VARIABLE to "blur(12px)", "lovelace-background" to "linear-gradient(blue, green)"))
        val glass = view.backdropController.glass
        assertEquals(1, glass.shownPieces.size)
        hold(true)
        repeat(3) { frame() }
        assertEquals(0, glass.shownPieces.size)
        hold(false)
        repeat(3) { frame() }
        assertEquals(1, glass.shownPieces.size)
    }

    /** One frame as the window draws it: the look at the shadows, then every view that changed records itself. */
    private fun oneFrame(): Bitmap {
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 1200)
        view.viewTreeObserver.dispatchOnPreDraw()
        val seen = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        view.viewTreeObserver.dispatchOnDraw()
        val node = android.graphics.RenderNode("window").apply { setPosition(0, 0, 960, 1200) }
        view.draw(node.beginRecording())
        node.endRecording()
        return seen
    }

    /** Whatever Home Assistant answers, and whichever card: the frame that has its content has its shadow. */
    @Test fun theFirstFrameWithTheAnswerIsThatOfAPageThatHadIt() {
        val answers = mapOf<String, () -> Unit>(
            "a state" to { store.putLocal(EntityState("sensor.a", "42", mapOf("friendly_name" to "A"))) },
            "no such entity" to { store.markSnapshot(setOf("sensor.a")) },
            "a refusal" to { store.recordFailure(setOf("sensor.a"), null)?.invoke() },
        )
        for (type in listOf("tile", "button", "entity", "gauge")) for ((what, answer) in answers) for (late in listOf(false, true)) {
            val card = """{"type":"$type","entity":"sensor.a","name":"A","grid_options":{"rows":3}}"""
            val page = """{"type":"sections","sections":[{"type":"grid","cards":[$card]}]}"""
            fun all() = ParityViews.all(view).filterIsInstance<CardSurface>().filter { it.cardType == type }.single()
            store.clear()
            answer()
            show(page, shadow)
            val expected = oneFrame()
            assertTrue("$type, $what: a shadow", Color.RED in colors(expected))
            store.clear()
            show(page, shadow)
            if (late) ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)
            repeat(2) { oneFrame() }
            assertTrue("Android tells of each change here", CardShadows.told(view))
            assertNotNull("$type waits", all().loadingSlot)
            answer()
            ShadowLooper.idleMainLooper()
            val first = oneFrame()
            assertNull("$type, $what, late $late: the wait is over", all().loadingSlot)
            assertTrue("$type, $what, late $late: whole in its first frame", expected.sameAs(first))
        }
    }

    /** Once it's drawn, nothing makes a card wait again: it would lose its shadow with its content still there. */
    @Test fun aDrawnCardNeverWaitsAgain() {
        show(section, shadow)
        assertNotNull(cards.single().loadingSlot)
        on("light.a")
        ShadowLooper.idleMainLooper()
        assertTrue(Color.RED in colors(oneFrame()))
        val card = cards.single()
        store.forget(setOf("light.a"))
        val config = view.dashboard!!.views[0]
        assertTrue(view.scheduler.loading.begin(0, config, setOf("light.a")))
        view.scheduler.loading.bind(0, config.sections[0].cards[0], card)
        assertNull(card.loadingSlot)
        ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)
        assertTrue(Color.RED in colors(oneFrame()))
    }

    /** The placeholder has the card's surface, so it has its shadow, from its first frame on. */
    @Test fun aPlaceholderHasItsShadowAtOnce() {
        show(section, shadow)
        assertEquals(0, reds())
        ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS)
        assertNotNull(cards.single().loadingSlot)
        val seen = colors(oneFrame())
        assertTrue("its surface", Color.WHITE in seen)
        assertTrue("and its shadow", Color.RED in seen)
    }

    /** Letting go of a card says nothing about the card itself, and may come with no layout. */
    @Test fun aCardLetGoHasItsShadowInThatFrame() = letGo(section)

    /** There the grid is what draws the shadow, and it's all that says something changed. */
    @Test fun aCardLetGoOnItsSectionsBackgroundHasItsShadowInThatFrame() = letGo(section.replace(""""cards"""", """"background":{"color":"#0000ff","opacity":100},"cards""""))

    private fun letGo(page: String) {
        on("light.a")
        show(page, shadow)
        repeat(2) { oneFrame() }
        assertTrue(CardShadows.told(view))
        hold(true)
        assertFalse(Color.RED in colors(oneFrame()))
        hold(false)
        assertTrue(Color.RED in colors(oneFrame()))
    }

    @Test fun aCardThatIsStillBlankHasNoShadow() {
        show("""{"cards":[{"type":"tile","entity":"light.a"}]}""", shadow)
        assertNotNull(cards.single().loadingSlot)
        assertEquals("nothing of it before half a second", 0, reds())
        on("light.a")
        repeat(3) { frame() }
        assertTrue(reds() > 0)
    }
}
