/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HostViewport
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The page's own size decides its layout, not the display's (#4159): here 1280 x 800 CSS px at 1.5x. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30, 34], qualifiers = "w1280dp-h800dp-hdpi")
class HostViewportTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { for (i in 0..5) putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Lamp $i"))) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }

    private fun page(widthCss: Int, heightCss: Int, view: String, before: (VitroView) -> Unit = {}): VitroView {
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        before(vv)
        activity.setContentView(FrameLayout(activity).apply { addView(vv, vv.layoutParams ?: FrameLayout.LayoutParams(widthCss * 3 / 2, heightCss * 3 / 2)) })
        settle()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        settle()
        return vv
    }

    private fun VitroView.resize(widthCss: Int, heightCss: Int) {
        layoutParams = FrameLayout.LayoutParams(widthCss * 3 / 2, heightCss * 3 / 2)
        settle()
    }

    /** Six cards of 5 or more `getCardSize` units each: a column for every one there's room for. */
    private val masonry = (0..5).joinToString(prefix = """{"cards": [""", postfix = "]}") {
        """{"type": "vertical-stack", "cards": [${List(6) { _ -> """{"type": "tile", "entity": "light.l$it"}""" }.joinToString()}]}"""
    }

    private fun columns(vv: VitroView) = all(vv).filterIsInstance<MasonryColumnsLayout>().single { it.isShown }.childCount

    private fun shownTiles(vv: VitroView) = all(vv).filterIsInstance<TileCardView>().filter { it.isShown && it.height > 0 }.map { it.titleView.text.toString() }

    /** Three tiles, each on a `screen` condition: from 600 px wide, up to 700 px high, and in portrait. */
    private val conditions = listOf("(min-width: 600px)", "(max-height: 700px)", "(orientation: portrait)").withIndex().joinToString(prefix = """{"cards": [""", postfix = "]}") { (i, q) ->
        """{"type": "tile", "entity": "light.l$i", "visibility": [{"condition": "screen", "media_query": "$q"}]}"""
    }

    @Test fun aNarrowPageOnAWideDisplayHasItsOwnColumnsAndConditions() {
        assertEquals("the whole display", 4, columns(page(1280, 800, masonry)))
        assertEquals("500 px of it", 1, columns(page(500, 800, masonry)))
        assertEquals("500 x 800: portrait only", listOf("Lamp 2"), shownTiles(page(500, 800, conditions)))
        assertEquals("1280 x 600", listOf("Lamp 0", "Lamp 1"), shownTiles(page(1280, 600, conditions)))
    }

    @Test fun aPageThatChangesItsSizeIsBuiltAgainOnceForOtherColumns() {
        val vv = page(1250, 800, masonry)
        val first = vv.viewCache[0]
        vv.resize(1210, 780)
        assertSame("four columns still", first, vv.viewCache[0])
        vv.resize(700, 780)
        val second = vv.viewCache[0]
        assertNotSame("two now", first, second)
        assertEquals(2, columns(vv))
        settle()
        vv.requestLayout()
        settle()
        assertSame("and that's all", second, vv.viewCache[0])
    }

    @Test fun conditionsFollowAPageThatChangesItsSize() {
        val vv = page(1280, 800, conditions)
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
        vv.resize(500, 650)
        assertEquals(listOf("Lamp 1", "Lamp 2"), shownTiles(vv))
        vv.resize(1280, 800)
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
    }

    /** A view with layout-card's grid as its own layout is drawn here, its `mediaquery` with it (#3760): only the first that holds, and only its grid. */
    @Test fun aGridViewFollowsItsMediaQueries() {
        val view = """{"type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr", "margin": "0px", "mediaquery": {
            "(max-width: 600px)": {"grid-template-columns": "1fr", "margin": "90px"}, "(max-width: 700px)": {"grid-template-columns": "1fr 1fr 1fr"}}},
            "cards": [{"type": "tile", "entity": "light.l0"}, {"type": "tile", "entity": "light.l1"}, {"type": "tile", "entity": "light.l2"}]}"""
        assertEquals(null, WebFallback.viewReason(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")).views.single()))
        val vv = page(1280, 800, view)
        fun places() = all(vv).filterIsInstance<TileCardView>().map { t -> IntArray(2).also(t::getLocationInWindow) }
        fun lines() = places().groupBy { it[1] }.toSortedMap().values.map { it.size }
        assertEquals(listOf(2, 1), lines())
        vv.resize(650, 800)
        assertEquals(listOf(3), lines())
        vv.resize(500, 800)
        assertEquals(listOf(1, 1, 1), lines())
        assertEquals("not its margin", 6, places().first()[0])
        vv.resize(1280, 800)
        assertEquals(listOf(2, 1), lines())
    }

    /** Android's bars shown for a moment: the configuration's height is another, the page's isn't. */
    @Test fun androidsBarsShownForAMomentChangeNothing() {
        val vv = page(1280, 720, conditions)
        val built = vv.viewCache[0]
        val shown = shownTiles(vv)
        val was = activity.resources.configuration.screenHeightDp
        vv.dispatchConfigurationChanged(Configuration(activity.resources.configuration).apply { screenHeightDp = was - 110 })
        settle()
        assertSame(built, vv.viewCache[0])
        assertEquals(shown, shownTiles(vv))
        assertEquals(1280 to 720, vv.viewport.widthDp to vv.viewport.heightDp)
    }

    /** A phone in landscape with Android's bars beside the page, then half of a split screen: the window is 1920 x 1080 px, 736 x 414 in CSS px. */
    @Config(qualifiers = "w731dp-h411dp-land-420dpi")
    @Test fun aPageSmallerThanItsWindowGoesByItsOwnSize() {
        fun page(widthPx: Int, heightPx: Int) = page(0, 0, masonry) { it.layoutParams = FrameLayout.LayoutParams(widthPx, heightPx) }
        val besideTheBars = page(1794, 1017)
        assertEquals(687 to 389, besideTheBars.viewport.run { widthDp to heightDp })
        assertEquals("from 600 px", 2, columns(besideTheBars))
        val half = page(948, 1017)
        assertEquals(363 to 389, half.viewport.run { widthDp to heightDp })
        assertEquals(1, columns(half))
    }

    /** The keyboard takes 400 px of the page's height, and gives them back. */
    @Test fun theHeightStaysWhileTheKeyboardIsOpen() {
        var open = false
        val vv = page(1280, 800, conditions)
        vv.viewport.keyboardOpen = { open }
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
        open = true
        vv.resize(1280, 400)
        assertEquals("open", listOf("Lamp 0"), shownTiles(vv))
        assertEquals(800, vv.viewport.heightDp)
        open = false
        vv.resize(1280, 800)
        assertEquals("closed", 800, vv.viewport.heightDp)
        vv.resize(1280, 650)
        assertEquals("lower without a keyboard", listOf("Lamp 0", "Lamp 1"), shownTiles(vv))
    }

    @Test fun aLengthInVwOrVhIsOfItsOwnPage() {
        val (small, large) = page(500, 400, masonry) to page(1280, 800, masonry)
        fun px(raw: String, vv: VitroView) = ButtonCardCss.length(raw, page = vv.viewport)!!.px(0f)
        assertEquals(listOf(50f, 40f, 128f, 80f), listOf(px("10vw", small), px("10vh", small), px("10vw", large), px("10vh", large)))
    }

    /** The rows of a button-card's own grid: 10 and 20 % of the page's height, and again once it has another. */
    @Test fun aButtonCardsGridInVhFollowsItsPage() {
        val vv = page(1280, 800, """{"cards": [{"type": "custom:button-card", "entity": "light.l0", "name": "Lamp", "styles": {"grid": [
            {"grid-template-areas": "\"i\" \"n\""}, {"grid-template-columns": "50vw"}, {"grid-template-rows": "10vh 20vh"}]}}]}""")
        fun middle(v: View) = IntArray(2).also(v::getLocationInWindow).let { it[0] + v.width / 2f to it[1] + v.height / 2f }
        /** From the icon's middle to the name's: half of each row. In CSS px. */
        fun apart(): Float {
            val card = all(vv).filterIsInstance<CustomButtonCardView>().single()
            val name = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Lamp" }
            val icon = all(card).filterIsInstance<MdiIconView>().single { it.isShown }
            return (middle(name).second - middle(icon).second) / 1.5f
        }
        assertEquals("10vh / 2 + 20vh / 2 of 800", 120f, apart(), 1.5f)
        vv.resize(1280, 400)
        assertEquals("and of 400", 60f, apart(), 1.5f)
    }

    /** GeckoView on Android 10: 1080 x 1920 px at 2.625x is a page of 414 x 736. */
    @Config(qualifiers = "w411dp-h731dp-420dpi")
    @Test fun aPageIsAsLargeInCssPxAsGeckoViewSaysAtAnOddDensity() {
        val page = HostViewport(activity.resources).apply { resized(1080, 1920) }
        assertEquals(414 to 736, page.widthDp to page.heightDp)
    }

    /** `ui/DisplaySize.kt` is the one place that asks for the display: a dialog or a memory budget goes through it, the page's layout asks `CardScope.viewport`. */
    @Test fun nothingElseReadsTheDisplaysSize() {
        val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
        val reads = Regex("""\b(widthPixels|heightPixels|screenWidthDp|screenHeightDp|smallestScreenWidthDp)\b""")
        val files = RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .filter { reads.containsMatchIn(KotlinComments.code(it.readText())) }.map { RepoFiles.packagePath(it) }
        assertEquals(listOf("dev/glassworks/engine/vitro/ui/DisplaySize.kt"), files)
    }
}
