/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.ViewBackgroundDrawable
import dev.glassworks.engine.vitro.ui.VitroImageCache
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.Executor

/** A theme's glass behind its see-through cards (#4227). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w600dp-h400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardGlassTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val store = EntityStore()
    private val background = CardGlass.worker
    private lateinit var vv: VitroView
    private val glass get() = vv.backdropController.glass

    @Before fun atOnce() { CardGlass.worker = Executor { it.run() } }

    @After fun after() {
        CardGlass.worker = background
        VitroImageCache.clear()
    }

    /** Black on the left, white on the right: an edge down the middle. */
    private val halves: String by lazy {
        val b = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888)
        for (y in 0 until 40) for (x in 0 until 60) b.setPixel(x, y, if (x < 30) Color.BLACK else Color.WHITE)
        "data:image/png;base64," + Base64.encodeToString(ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), Base64.NO_WRAP)
    }

    private fun theme(vararg more: Pair<String, String>) = JSONObject(mapOf("ha-card-background" to "rgba(255, 0, 0, 0.5)", "ha-card-border-width" to "0px", "ha-card-border-radius" to "10px") + more)
    private fun catalog(theme: JSONObject) = ThemeCatalog.parse(JSONObject().put("default_theme", "Glass").put("default_dark_theme", "Glass").put("themes", JSONObject().put("Glass", theme)))
    private val blur = CardGlass.VARIABLE to "blur(12px)"

    private fun idle(ms: Long = 200) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun show(cards: String, theme: JSONObject = theme(blur), attachment: String = "fixed", view: String = "") {
        for (i in 1..40) store.putLocal(EntityState("sensor.a$i", "$i", mapOf("friendly_name" to "A $i")))
        vv = VitroView(activity, store, Color.BLACK).apply { useTestSession(haBase = "http://homeassistant.local:8123"); holdFirstBuildForStatesMs = 0 }
        vv.setThemes(catalog(theme))
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(600, 400)) })
        val picture = """{"image": "$halves", "attachment": "$attachment", "size": "cover"}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "background": $picture, $view "cards": [$cards]}, {"path": "two", "cards": []}]}""")), "one")
        idle(1000)
        // The image threads decode the picture, however long that takes: moving the looper's clock doesn't wait for them (#4690).
        awaitCondition("the page's background", tick = { idle(0) }) { vv.backdropController.activeImageDrawableForTests != null }
        idle(1000)
    }

    private fun tile(i: Int, more: String = "") = """{"type": "tile", "entity": "sensor.a$i" $more}"""
    private val tiles = (1..40).joinToString { tile(it) }
    private fun all(v: View = vv): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }
    private val cards get() = all().filterIsInstance<CardSurface>().filter { it.isShown }.toList()
    private val CardSurface.surface get() = background as HaCardDrawable
    private fun frame() { vv.viewTreeObserver.dispatchOnPreDraw(); idle(20) }

    /** Where [v] is over the page's background. */
    private fun on(v: View): RectF {
        val a = IntArray(2).also(v::getLocationOnScreen)
        val b = IntArray(2).also(vv.shell::getLocationOnScreen)
        return RectF(a[0] - b[0].toFloat(), a[1] - b[1].toFloat(), a[0] - b[0].toFloat() + v.width, a[1] - b[1].toFloat() + v.height)
    }

    private fun picture() = Bitmap.createBitmap(vv.width, vv.height, Bitmap.Config.ARGB_8888).also { vv.draw(Canvas(it)) }

    @Test fun theGlassFollowsTheCardsEllipticalCorners() {
        show("""{"type": "markdown", "content": " ", "card_mod": {"style": "ha-card { height: 100px; border-radius: 25% 0 / 40% 0; }"}}""", view = """"type": "panel", """)
        frame()
        val card = cards.single()
        assertTrue(card.surface.fillElsewhere)
        val seen = picture()
        val b = on(card)
        val x = b.left.toInt() + 3
        assertEquals("outside the curve", 0, Color.red(seen.getPixel(x, b.top.toInt() + 3)))
        assertTrue("inside the square corner", Color.red(seen.getPixel(x, b.bottom.toInt() - 4)) in 126..129)
    }

    @Test fun theBackgroundIsSoftBehindACardAndSharpBeside() {
        show("""{"type": "markdown", "content": " ", "card_mod": {"style": "ha-card { height: 100px; }"}}""", view = """"type": "panel", """)
        frame()
        val card = cards.single()
        assertEquals(listOf(on(card)), glass.shownPieces)
        assertTrue("the card leaves its fill to the piece", card.surface.fillElsewhere)
        val seen = picture()
        val y = on(card).centerY().toInt()
        val reds = (270..330 step 10).map { Color.green(seen.getPixel(it, y)) }
        assertTrue("the edge is spread out: $reds", reds.zipWithNext().all { (a, b) -> b > a } && reds[1] > 2 && reds[3] in 58..70 && reds[5] < 125)
        // Half red over black, and over white, far from the edge: the fill is there once.
        assertEquals("on black", listOf(128, 0), seen.getPixel(100, y).let { listOf(Color.red(it), Color.green(it)) }.map { if (it in 126..129) 128 else it })
        assertEquals("on white", listOf(255, 128), seen.getPixel(500, y).let { listOf(Color.red(it), Color.green(it)) }.map { if (it in 126..129) 128 else it })
    }

    /** Below Android 10 a card is painted another way (#4413): one with glass still leaves its fill to the glass. */
    @Config(sdk = [28])
    @Test fun theFillIsThereOnceBelowAndroid10Too() {
        show(tile(1), theme(blur, "ha-card-border-width" to "2px", "ha-card-border-color" to "#00ff00"))
        frame()
        val card = cards.single()
        assertTrue(card.surface.fillElsewhere)
        fun alone() = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.surface.draw(Canvas(it)) }
        picture() // the surface gets its size as the page is drawn
        val there = alone()
        assertEquals("no fill of its own", 0, there.getPixel(card.width / 2, card.height / 2))
        assertEquals("but its border", 0xFF00FF00.toInt(), there.getPixel(card.width / 2, 0))
        card.surface.setColor(0xFF0000FF.toInt())
        frame()
        assertEquals("nothing shows through it now: it's painted here again", 0xFF0000FF.toInt(), alone().getPixel(card.width / 2, card.height / 2))
        assertEquals(0, glass.shownPieces.size)
    }

    @Test fun thePiecesFollowTheirCards() {
        show(tiles)
        frame()
        fun check(what: String) {
            frame()
            val page = RectF(0f, 0f, vv.width.toFloat(), vv.height.toFloat())
            val expected = cards.map(::on).filter { RectF.intersects(it, page) && it.height() > 0 }.toSet()
            val there = glass.shownPieces.filter { RectF.intersects(it, page) }.toSet()
            assertTrue(what, expected.size > 3)
            assertEquals(what, expected, there)
        }
        check("as built")
        val scroll = vv.viewCache[0] as android.widget.ScrollView
        scroll.scrollTo(0, 130)
        check("scrolled")
        val first = cards.first { on(it).top > 0 }
        first.visibility = View.INVISIBLE
        check("one hidden, without a scroll")
        first.visibility = View.VISIBLE
        first.translationX = 7f
        check("moved")
        first.translationX = 0f
        first.layout(first.left, first.top, first.right - 20, first.bottom)
        check("narrower")
        first.pivotX = 0f; first.pivotY = 0f; first.scaleX = 0.5f; first.scaleY = 0.5f
        frame()
        val small = on(first).run { RectF(left, top, left + first.width / 2f, top + first.height / 2f) }
        assertTrue("pressed: $small", small in glass.shownPieces)
        vv.openViewAsTab("two")
        idle(1000); frame()
        assertEquals("another view, without cards", emptyList<RectF>(), glass.shownPieces)
        assertEquals("the same background needs one picture", 1, glass.picturesMade)
    }

    /** A fling moves the page while it's drawn, after the frame's look: the glass is under its cards in that same frame. */
    @Test fun aFlingLeavesNoPieceBehind() {
        show(tiles)
        frame()
        val scroll = vv.viewCache[0] as android.widget.ScrollView
        val page = RectF(0f, 0f, vv.width.toFloat(), vv.height.toFloat())
        fun seen(at: Collection<RectF>) = at.filter { RectF.intersects(it, page) && it.height() > 0 }.toSet()
        scroll.fling(4000)
        val tops = (1..5).map {
            ShadowSystemClock.advanceBy(Duration.ofMillis(50)) // a slow frame
            vv.viewTreeObserver.dispatchOnPreDraw()
            picture()
            assertEquals("frame $it, at ${scroll.scrollY}", seen(cards.map(::on)), seen(glass.shownPieces))
            scroll.scrollY
        }
        assertTrue("it scrolls in every frame: $tops", tops.zipWithNext().all { (a, b) -> b > a } && tops[0] > 0)
    }

    @Test fun aPieceFadesWithItsCard() {
        show(tile(1), view = """"type": "panel", """)
        cards.single().alpha = 0f
        frame()
        assertEquals("gone", 0, glass.shownPieces.size)
        cards.single().alpha = 0.5f
        frame()
        val at = on(cards.single())
        assertEquals(1, glass.shownPieces.size)
        val c = picture().getPixel(500, at.centerY().toInt())
        assertTrue("half of it over white: ${Color.green(c)}", Color.green(c) in 188..195)
    }

    @Test fun anImageThatScrollsTakesThePiecesAlong() {
        show(tiles, attachment = "scroll")
        frame()
        val content = (vv.viewCache[0] as ViewGroup).getChildAt(0)
        assertNull(vv.shell.background)
        val before = glass.shownPieces
        assertTrue(before.size > 20)
        assertTrue("all of the page's: ${glass.picture!!.bitmap.height * glass.picture!!.step} of ${content.height}", glass.picture!!.bitmap.height * glass.picture!!.step >= content.height)
        (vv.viewCache[0] as android.widget.ScrollView).scrollTo(0, 200)
        frame()
        assertEquals("nothing to draw anew", before, glass.shownPieces)
        vv.openViewAsTab("two")
        idle(1000)
        assertNull("nothing stays on the view that went", content.background)
    }

    @Test fun aThemeWithoutItHasNoneOfIt() {
        for (t in listOf(theme(), theme(CardGlass.VARIABLE to "none"), theme(CardGlass.VARIABLE to "blur(8px) hue-rotate(20deg)"))) {
            show(tiles, t)
            frame()
            assertNull(vv.shell.background)
            assertNull(glass.picture)
            assertEquals(0, glass.picturesMade)
            assertTrue(cards.none { it.surface.fillElsewhere })
            show(tiles, t, attachment = "scroll")
            assertTrue((vv.viewCache[0] as ViewGroup).getChildAt(0).background is ViewBackgroundDrawable)
        }
    }

    /** The theme's color is worked into the picture; a card with another one of its own gets it as the picture is drawn. */
    @Test fun aCardsOwnColorIsThereLikeTheThemes() {
        show("""${tile(1)}, ${tile(2, """, "card_mod": {"style": "ha-card { background: rgba(0, 0, 255, 0.5); }"}""")}""")
        frame()
        assertEquals(2, glass.shownPieces.size)
        val seen = picture()
        val colors = cards.map { v ->
            val x = on(v).right.toInt() - 40
            val c = seen.getPixel(x, on(v).centerY().toInt())
            // Half of the card's color, over black on the left and white on the right.
            val half = if (x < 300) 0 else 127
            fun near(got: Int, full: Boolean) = kotlin.math.abs(got - half - if (full) 128 else 0) < 5
            assertTrue(Integer.toHexString(c), near(Color.green(c), false))
            if (near(Color.red(c), true) && near(Color.blue(c), false)) "red" else if (near(Color.blue(c), true) && near(Color.red(c), false)) "blue" else Integer.toHexString(c)
        }
        assertEquals("the theme's and its own", setOf("red", "blue"), colors.toSet())
    }

    @Test fun aCardThatIsntStraightOverTheBackgroundKeepsItsFill() {
        show("""{"type": "custom:stack-in-card", "mode": "vertical", "keep": {"background": true}, "cards": [${tile(1)}]}, ${tile(2, """, "card_mod": {"style": "ha-card { background: rgb(1,2,3); }"}""")}, ${tile(3)}""")
        frame()
        val inner = all().filterIsInstance<CardSurface>().first { v -> generateSequence(v.parent) { it.parent }.any { it is CardSurface } }
        assertFalse("on another card", inner.surface.fillElsewhere)
        val solid = cards.single { it.surface.glassFill == null }
        assertFalse("nothing shows through it", solid.surface.fillElsewhere)
        assertEquals("the stack's own, and the plain one", 2, glass.shownPieces.size)
    }

    @Test fun aSurfaceThatComesLaterGetsItsGlass() {
        show("${tile(1)}, ${tile(2)}")
        frame()
        val card = cards.first()
        val surface = card.surface
        card.background = null
        frame()
        assertEquals(1, glass.shownPieces.size)
        assertFalse(surface.fillElsewhere)
        card.background = surface
        frame()
        assertEquals(2, glass.shownPieces.size)
        assertTrue(surface.fillElsewhere)
    }

    @Test fun aSectionWithAColorKeepsItsCardsAsTheyWere() {
        show("", view = """"type": "sections", "sections": [{"type": "grid", "background": true, "cards": [${tile(1)}]}, {"type": "grid", "cards": [${tile(2)}]}], """)
        frame()
        assertEquals(2, cards.size)
        assertEquals("only the one straight on the page", 1, glass.shownPieces.size)
    }

    @Test fun untilThePictureIsThereAndWithoutOneTheCardsAreAsBefore() {
        val later = ArrayDeque<Runnable>()
        CardGlass.worker = Executor { later += it }
        show(tiles)
        frame()
        assertTrue(cards.none { it.surface.fillElsewhere })
        assertEquals("one at a time", 1, later.size)
        while (later.isNotEmpty()) { later.removeFirst().run(); idle(); frame() }
        assertTrue(cards.filter { on(it).top < 400 }.all { it.surface.fillElsewhere })
        // Another theme: at once as without glass, and what's still being made for it comes too late after one more.
        vv.setThemes(catalog(theme(CardGlass.VARIABLE to "blur(30px)")))
        idle(); frame()
        assertTrue(cards.none { it.surface.fillElsewhere })
        vv.setThemes(catalog(theme()))
        idle()
        while (later.isNotEmpty()) later.removeFirst().run()
        idle(); frame()
        assertNull(glass.picture)
        assertTrue(cards.none { it.surface.fillElsewhere })
    }

    @Test fun thePictureGoesWithTheViewAndWhenMemoryIsLow() {
        show(tiles)
        frame()
        assertNotNull(glass.picture)
        @Suppress("DEPRECATION") fun low() = vv.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        val there = glass.picture
        low()
        assertTrue("on a page that shows it stays", there === glass.picture)
        vv.cover.set(true)
        low()
        assertNull("under the photos it goes", glass.picture)
        assertTrue("the cards have their fill at once", cards.none { it.surface.fillElsewhere })
        frame(); idle(); frame()
        assertNull("and isn't made again for nobody", glass.picture)
        vv.cover.set(false)
        frame(); idle(); frame()
        assertNotNull("the page shows and makes another", glass.picture)
        val parent = vv.parent as ViewGroup
        parent.removeView(vv)
        assertNull(glass.picture)
        for (name in listOf("of", "fresh", "made", "making", "failed", "space")) {
            assertNull("$name: a photo's bitmap isn't held", CardGlass::class.java.getDeclaredField(name).apply { isAccessible = true }.get(glass))
        }
        assertNull(vv.shell.background)
        parent.addView(vv, FrameLayout.LayoutParams(600, 400))
        idle(1000); frame()
        assertNotNull("back on screen", glass.picture)
    }

    /** Each card that crossed the screen's edge was drawn anew once. */
    @Test fun aScrollThroughTheWholeViewDrawsNoCardAnewAndMakesOnePicture() {
        for (attachment in listOf("fixed", "scroll")) {
            show(tiles, attachment = attachment)
            frame()
            val scroll = vv.viewCache[0] as android.widget.ScrollView
            val canvas = Canvas(Bitmap.createBitmap(vv.width, vv.height, Bitmap.Config.ARGB_8888))
            vv.draw(canvas)
            var anew = 0
            for (c in cards) {
                val old = c.surface.callback!!
                c.surface.callback = object : android.graphics.drawable.Drawable.Callback by old {
                    override fun invalidateDrawable(who: android.graphics.drawable.Drawable) { anew++; old.invalidateDrawable(who) }
                }
            }
            val bitmap = glass.picture!!.bitmap
            val drawn = bitmap.generationId
            val sheets = glass.sheetsRead
            var last = -1
            while (scroll.scrollY != last) { last = scroll.scrollY; scroll.scrollBy(0, 37); frame(); vv.draw(canvas) }
            assertTrue("$attachment: to the end", last > 400)
            assertTrue("$attachment: its pieces are there", glass.shownPieces.size > 5)
            assertEquals("$attachment: no card drawn anew", 0, anew)
            assertEquals("$attachment: one picture, the same all the way", listOf(1, drawn, sheets), listOf(glass.picturesMade, glass.picture!!.bitmap.generationId, glass.sheetsRead))
            assertTrue(bitmap === glass.picture!!.bitmap)
        }
    }

    /** A long card_mod sheet, read for each card after each batch of the build, stopped a Shelly XL for 0.3 s at a time (2026-12-25). */
    @Test fun aThemesSheetIsReadOnce() {
        show(tiles)
        frame()
        val read = glass.sheetsRead
        assertTrue("$read", read in 1..2)
        val first = cards.first()
        val parent = first.parent as ViewGroup
        val at = parent.indexOfChild(first)
        repeat(3) {
            parent.removeViewAt(at)
            frame()
            assertFalse("gone with its card", first.surface.fillElsewhere)
            parent.addView(first, at)
            idle(); frame()
            assertTrue("and there again", first.surface.fillElsewhere)
        }
        assertEquals(read, glass.sheetsRead)
    }

    /** It's another thread: a throw there would end the app. */
    @Test fun aBackgroundThatCantBeDrawnIsNoBlurAndTriedOnce() {
        show(tiles)
        frame()
        var tries = 0
        val theme = cards.first().cardScope.theme
        glass.follow(theme, "another", Color.BLACK) {
            object : android.graphics.drawable.ColorDrawable(Color.RED) {
                override fun draw(canvas: Canvas) { tries++; error("no") }
            }
        }
        repeat(3) { frame(); idle() }
        assertNull(glass.picture)
        assertEquals(1, tries)
        assertTrue(cards.none { it.surface.fillElsewhere })
    }

    @Test fun whatTheThemeSays() {
        fun of(vararg v: Pair<String, String>) = CardGlass.valueOf(ThemeResolver.resolve(catalog(theme(*v)), dark = true))
        assertEquals("blur(12px)", of(blur))
        assertNull(of())
        val frosted = "blur(10px) saturate(1.25) contrast(var(--frosted-glass-contrast, 1))"
        val sheet = "ha-card { background: transparent; backdrop-filter: none; -webkit-backdrop-filter: none; } "
        val layer = "ha-card::before { content: ''; backdrop-filter: var(--ha-card-backdrop-filter); }"
        val value = of(CardGlass.VARIABLE to frosted, "card-mod-theme" to "Glass", "card-mod-card" to sheet + layer)
        assertNotNull("a layer of its own", dev.glassworks.engine.vitro.ui.BackdropFilter.parse(value))
        assertNull("turned off", of(blur, "card-mod-theme" to "Glass", "card-mod-card" to sheet))
    }
}
