/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.BarFillView
import dev.glassworks.engine.vitro.cards.BarGauge
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.RoundClip
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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

/** What keeps a slider's or a bar's drawing in its round corners: on Android 6 to 8.1 the view's outline, else a path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], qualifiers = "w800dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoundClipTest {
    private lateinit var activity: Activity

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** Fills itself with red, clipped as [how] says. */
    private inner class Filled(var how: (RoundClip, Canvas) -> Unit) : View(activity) {
        private val round = RoundClip(this)
        init { layout(0, 0, 100, 40) }
        override fun onDraw(canvas: Canvas) {
            canvas.save()
            how(round, canvas)
            canvas.drawColor(Color.RED)
            canvas.restore()
        }
    }

    /** A canvas that says it's a panel's, and counts what a slow graphics chip pays for. */
    private class PanelCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        var paths = 0
        override fun isHardwareAccelerated() = true
        override fun clipPath(path: Path): Boolean { paths++; return super.clipPath(path) }
    }

    private fun bitmap() = Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888)
    private fun View.outline(): Pair<Rect, Float> = Outline().also { outlineProvider.getOutline(this, it) }.let { o -> Rect().also(o::getRect) to o.radius }

    /** Which of the four corners is cut, from the top left clockwise. */
    private fun cut(v: View): List<Boolean> = bitmap().also { v.draw(Canvas(it)) }.let { b ->
        listOf(0 to 0, 99 to 0, 99 to 39, 0 to 39).map { (x, y) -> b.getPixel(x, y) != Color.RED }
    }

    @Test fun aPanelClipsByTheOutline() {
        val v = Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(0, canvas.paths)
        assertTrue(v.clipToOutline)
        assertEquals(Rect(0, 0, 100, 40) to 12f, v.outline())
    }

    @Test fun aRadiusLargerThanTheViewIsAsLargeAsFits() {
        val v = Filled { r, c -> r.clip(c, 9999f) }
        v.draw(PanelCanvas(bitmap()))
        assertEquals(20f, v.outline().second)
    }

    /** The outline goes on above the view, so the corners at the top are square. */
    @Test fun aGraphIsRoundAtTheBottomAlone() {
        val v = Filled { r, c -> r.clipBottom(c, 8f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(0, canvas.paths)
        assertEquals(Rect(0, -8, 100, 40) to 8f, v.outline())
        assertEquals(listOf(false, false, true, true), cut(v))
    }

    /** And the view isn't clipped to an outline with nothing in it, which Android draws nothing of. */
    @Test fun cornersThatDifferTakeAPath() {
        val v = Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }
        v.draw(PanelCanvas(bitmap()))
        v.how = { r, c -> r.clip(c, CssCorners.parse("20px 0", 16f)!!, 1f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(1, canvas.paths)
        assertFalse(v.clipToOutline)
        assertEquals(listOf(true, false, true, false), cut(v))
    }

    @Test fun aRoundClipIsRebuiltAfterUnequalCornersAtTheSameSize() {
        val v = Filled { r, c -> r.clip(c, 12f) }
        val round = listOf(true, true, true, true)
        assertEquals(round, cut(v))
        v.how = { r, c -> r.clip(c, CssCorners.parse("20px 0", 16f)!!, 1f) }
        assertEquals(listOf(true, false, true, false), cut(v))
        v.how = { r, c -> r.clip(c, 12f) }
        assertEquals(round, cut(v))
    }

    @Test fun aSoftwareCanvasTakesAPath() {
        assertEquals(listOf(true, true, true, true), cut(Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }))
    }

    /** A path cuts in steps on some Androids: the fill under it is a round shape of its own. */
    @Test fun aFillIsRoundByItselfWhereAPathClips() {
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
        fun drawn(corners: CssCorners): List<String> = ArrayList<String>().also { did ->
            val v = object : View(activity) {
                private val round = RoundClip(this)
                init { layout(0, 0, 100, 40) }
                override fun onDraw(canvas: Canvas) = round.fill(canvas, corners, 1f, red)
            }
            v.draw(object : Canvas(bitmap()) {
                override fun isHardwareAccelerated() = true
                override fun drawPath(path: Path, paint: Paint) { did += "shape" }
                override fun drawRect(rect: RectF, paint: Paint) { did += "rect" }
                override fun clipPath(path: Path): Boolean { did += "path"; return true }
            })
        }
        assertEquals(listOf("shape", "path"), drawn(CssCorners.parse("20px 0", 16f)!!))
        assertEquals(listOf("rect"), drawn(CssCorners.of(12f)))
    }

    @Test fun offEndsTheClip() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        v.draw(PanelCanvas(bitmap()))
        v.how = { r, _ -> r.off() }
        v.draw(PanelCanvas(bitmap()))
        assertFalse(v.clipToOutline)
        assertEquals(listOf(false, false, false, false), cut(v))
    }

    /** A picture of the view on a software canvas changes nothing about how the panel draws it. */
    @Test fun aSoftwareCanvasLeavesTheOutline() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        v.draw(PanelCanvas(bitmap()))
        v.draw(Canvas(bitmap()))
        assertTrue(v.clipToOutline)
    }

    /** Whether a bar with corners of 8 px, laid out at [at] in a 200 x 100 box that clips to corners of 30, takes a path. */
    private fun pathIn(at: Rect, scrolled: Boolean = false, surface: GradientDrawable = GradientDrawable()): Boolean {
        val v = Filled { r, c -> r.clip(c, 8f) }
        val outer = FrameLayout(activity).apply {
            background = surface.apply { cornerRadius = 30f }
            clipToOutline = true
        }
        val inner = if (scrolled) ScrollView(activity).also(outer::addView) else outer
        inner.addView(v)
        outer.layout(0, 0, 200, 100)
        outer.background.setBounds(0, 0, 200, 100)
        if (scrolled) inner.layout(0, 0, 200, 100)
        v.layout(at.left, at.top, at.right, at.bottom)
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals("one of the two", canvas.paths == 0, v.clipToOutline)
        return canvas.paths == 1
    }

    /** Android 6 to 8.1 has one round clip at a time: there an outline would undo the one of a card or a pop-up around it. */
    @Test fun inAnOuterRoundCornerAnOldAndroidTakesAPath() {
        assertTrue("in the corner", pathIn(Rect(0, 60, 200, 100)))
        assertTrue("a little inside it", pathIn(Rect(4, 60, 196, 96)))
        assertFalse("between the corners", pathIn(Rect(0, 32, 200, 68)))
        assertFalse("clear of the arc", pathIn(Rect(12, 48, 188, 88)))
        assertTrue("scrolled, it comes to the corner", pathIn(Rect(4, 32, 196, 168), scrolled = true))
        assertFalse("scrolled, clear of both sides", pathIn(Rect(30, 32, 170, 168), scrolled = true))
    }

    /** Android 6 doesn't tell an outline's radius: a card's surface does, so a slider in a card stays quick there. */
    @Config(sdk = [23])
    @Test fun android6KnowsTheCornersOfACard() {
        val slider = Rect(12, 48, 188, 88)
        assertFalse("in a card", pathIn(slider, surface = HaCardDrawable()))
        assertTrue("in the card's corner", pathIn(Rect(0, 60, 200, 100), surface = HaCardDrawable()))
        assertTrue("in another box", pathIn(slider))
    }

    /** Nothing draws the bar again as the box around it changes: it asks for that itself. */
    @Test fun aPlaceThatChangesIsNoticed() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        val box = FrameLayout(activity).apply { background = GradientDrawable().apply { cornerRadius = 30f }; clipToOutline = true }
        box.addView(v, FrameLayout.LayoutParams(200, 40).apply { topMargin = 32 })
        activity.setContentView(FrameLayout(activity).apply { addView(box, FrameLayout.LayoutParams(200, 104)) })
        assertFalse("between the corners", v.takesAPath())
        box.layoutParams = box.layoutParams.apply { height = 72 }
        idle()
        assertTrue("the box is shorter: it asks to be drawn", v.isDirty)
        assertTrue("and is in the corner", v.takesAPath())
        box.layoutParams = box.layoutParams.apply { height = 140 }
        assertFalse("clear of it again", v.takesAPath())
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    /** Whether [this] takes a path as it's drawn now, once the page is laid out. */
    private fun View.takesAPath(): Boolean { idle(); return PanelCanvas(bitmap()).also(::draw).paths == 1 }

    @Test fun aCardThatGetsRounderIsNoticed() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        val card = object : CardSurface(card()) {}
        card.addView(v, FrameLayout.LayoutParams(-1, 40).apply { setMargins(6, 6, 6, 0) })
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(200, 104)) })
        card.applyStyleCss("ha-card { border-radius: 12px; }")
        assertFalse("inside the card's corners", v.takesAPath())
        card.applyStyleCss("ha-card { border-radius: 50px; }")
        assertTrue("in them", v.takesAPath())
        card.applyStyleCss("ha-card { border-radius: 12px; }")
        assertFalse("inside again", v.takesAPath())
    }

    /** What it knew of its old place doesn't count in the new one, off the page or in a pop-up. */
    @Test fun aViewThatMovesElsewhereLooksAgain() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        val page = FrameLayout(activity)
        val popUp = FrameLayout(activity).apply { background = GradientDrawable().apply { cornerRadius = 30f }; clipToOutline = true }
        activity.setContentView(FrameLayout(activity).apply {
            addView(page, FrameLayout.LayoutParams(200, 100))
            addView(popUp, FrameLayout.LayoutParams(200, 100).apply { topMargin = 200 })
        })
        page.addView(v, FrameLayout.LayoutParams(200, 40))
        assertFalse("on the page", v.takesAPath())
        page.removeView(v)
        popUp.addView(v)
        assertTrue("in the pop-up's corner", v.takesAPath())
        popUp.removeView(v)
        page.addView(v)
        assertFalse("back on the page", v.takesAPath())
        v.draw(PanelCanvas(bitmap()))
        assertTrue("with its outline", v.clipToOutline)
    }

    /** A theme's `--mush-control-border-radius`: one length is an outline of it, several are a path. */
    @Test fun aMushroomSliderHasTheThemesCorners() {
        fun drawn(corners: String?): Pair<PanelCanvas, View> {
            val v = HaHorizontalSliderView(card(corners), Color.RED) {}.apply { mushroom = true; setValue(1f, true); layout(0, 0, 100, 40) }
            return PanelCanvas(bitmap()).also(v::draw) to v
        }
        for ((css, px) in listOf(null to 12f, "6px" to 6f)) {
            val (canvas, v) = drawn(css)
            assertEquals("$css", 0, canvas.paths)
            assertEquals("$css", Rect(0, 0, 100, 40) to px, v.outline())
        }
        val (canvas, v) = drawn("20px 0")
        assertEquals(1, canvas.paths)
        assertFalse(v.clipToOutline)
        val b = bitmap().also { v.draw(Canvas(it)) }
        assertEquals("the top left is cut, the top right isn't", listOf(0, 255), listOf(b.getPixel(1, 1), b.getPixel(98, 1)).map(Color::alpha))
    }

    private fun card(mushroomCorners: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true).let { t -> if (mushroomCorners == null) t else t.copy(vars = t.vars + ("mush-control-border-radius" to mushroomCorners)) },
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, haConfig = { JSONObject() },
    )

    /** What the panel with Android 8.1 was measured with: in cards with Home Assistant's corners, none of these takes a path. */
    @Test fun slidersAndGraphsInCardsTakeNoPath() {
        val store = EntityStore()
        store.putLocal(EntityState("light.a", "on", mapOf("supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 120)))
        store.putLocal(EntityState("sensor.a", "42", mapOf("unit_of_measurement" to "%", "state_class" to "measurement")))
        val cards = listOf(
            """{"type": "tile", "entity": "light.a", "features": [{"type": "light-brightness"}]}""",
            """{"type": "tile", "entity": "sensor.a", "features": [{"type": "trend-graph"}]}""",
            """{"type": "tile", "entity": "sensor.a", "features": [{"type": "bar-gauge"}]}""",
            """{"type": "custom:bar-card", "entity": "sensor.a"}""",
        )
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [${cards.joinToString()}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val slider = all(vv).filterIsInstance<HaHorizontalSliderView>().single()
        val bar = all(vv).filterIsInstance<BarFillView>().single()
        val gauge = all(vv).filterIsInstance<BarGauge>().single()
        for (v in listOf(slider, bar, gauge)) {
            val canvas = PanelCanvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888))
            v.draw(canvas)
            assertEquals(v.javaClass.simpleName, 0, canvas.paths)
            assertTrue(v.javaClass.simpleName, v.clipToOutline)
        }
    }

    /** The outline is no faster there, and takes memory: see [RoundClip]. */
    @Config(sdk = [28])
    @Test fun fromAndroid9OnItsAPath() {
        val bar = Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }
        val graph = Filled { r, c -> r.clipBottom(c, 8f) }
        for (v in listOf(bar, graph)) {
            val canvas = PanelCanvas(bitmap())
            v.draw(canvas)
            assertEquals(1, canvas.paths)
            assertFalse(v.clipToOutline)
            assertSame("the view's own outline is left alone", ViewOutlineProvider.BACKGROUND, v.outlineProvider)
        }
    }
}
