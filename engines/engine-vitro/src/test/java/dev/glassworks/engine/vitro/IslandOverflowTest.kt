/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * An island's card that runs past its end shows there, as on HA's page, whose `ha-card` doesn't clip (#1296): the device
 * run's `w150/clock-weather-card` drew its forecast column ("15°C", 688 to 719 CSS px) 17 CSS px past the 150 px card
 * (552 to 702) on HA's page, and Vitro cut it at the island's edge, since the island's page was a viewport the card's
 * size. The page says how far its card runs past its end (`overflowEnd`, island-hass.test.mjs runs that side), and the
 * island's page view reaches that far past the island, no further than the dashboard's edge, and not at all without it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandOverflowTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
    private val pages = ArrayList<RecordingPage>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun context() = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = islands, openIslandPage = { RecordingPage(activity).also { pages += it } },
    )

    private val cardJson = """{"type": "custom:clock-weather-card", "entity": "weather.home"}"""

    private fun island(adopted: WebIslandCardView.Island? = null) =
        WebIslandCardView(context(), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = adopted)

    private fun connect(): CopyOnWriteArrayList<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it }
        idle()
        return sent
    }

    private lateinit var root: FrameLayout

    /** [v] in a window as wide as the screen (720 px at mdpi), [left] px in and 150 px wide, as a card in a section. */
    private fun show(v: View, left: Int = 0) {
        root = FrameLayout(activity)
        root.addView(v, FrameLayout.LayoutParams(150, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = left })
        activity.setContentView(root)
        idle()
        relayout()
    }

    private fun relayout() {
        val w = activity.window.decorView.width.takeIf { it > 0 } ?: 720
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, w, root.measuredHeight)
        // What a frame's traversal tells after its layout pass (the island's layout watch).
        root.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, w, root.measuredHeight)
    }

    private fun resize(island: WebIslandCardView, height: Int, end: Double?, pinned: Boolean = end != null) {
        val msg = JSONObject().put("type", "resize").put("height", height)
        if (end != null) msg.put("overflowEnd", end)
        if (pinned) msg.put("overflowPinned", true)
        island.handleIslandMessage(msg) {}
        idle()
        relayout()
    }

    private fun overflows(sent: List<JSONObject>) = sent.filter { it.optString("type") == "overflow" }

    private fun pageView() = pages.last().view

    @Test fun theMessageGivesTheReachInCssPixels() {
        // The S1's 1.5: 26 device px are 17.33 CSS px, to a hundredth.
        assertEquals(17.33, WebIslandCardView.overflowMessage(26, 1.5f).getDouble("end"), 0.0)
        assertEquals(17.0, WebIslandCardView.overflowMessage(51, 3f).getDouble("end"), 0.0)
        assertEquals(0.0, WebIslandCardView.overflowMessage(0, 1.5f).getDouble("end"), 0.0)
        assertEquals("overflow", WebIslandCardView.overflowMessage(0, 1.5f).getString("type"))
    }

    @Test fun aCardThatRunsPastItsEndShowsThereAsOnHasPage() {
        val island = island()
        show(island)
        val sent = connect()
        assertTrue("a card that never ran past its island hears nothing of it", overflows(sent).isEmpty())
        assertTrue("the island clips its page until it runs past", island.clipChildren)
        sent.clear()

        resize(island, 240, 16.4)
        val v = pageView()
        assertEquals("the page view reaches 17 px past the 150 px island", 167, v.width)
        assertEquals("from the island's start", 0, v.left)
        assertEquals(240, v.height)
        assertEquals(150, island.width)
        assertEquals(17, island.overflowEndPx)
        assertFalse("the island doesn't cut it", island.clipChildren)
        assertFalse(island.clipToPadding)
        assertTrue("nor does a layer: it spills, as a native card's content", island.contentSpills)
        assertEquals(View.LAYER_TYPE_NONE, island.layerType)
        assertEquals("the page hears how far", 17.0, overflows(sent).single().getDouble("end"), 0.0)

        // A new height keeps the reach, and with the same overflow the page hears nothing more.
        sent.clear()
        resize(island, 300, 16.4, pinned = false)
        assertEquals(167, v.width)
        assertEquals(300, v.height)
        assertTrue(overflows(sent).isEmpty())

        // The card fits again: the view is the island's again, and the island clips as before.
        resize(island, 300, 0.0)
        assertEquals(150, v.width)
        assertEquals(0, island.overflowEndPx)
        assertTrue(island.clipChildren)
        assertFalse(island.contentSpills)
        assertEquals(0.0, overflows(sent).last().getDouble("end"), 0.0)
        island.release()
    }

    @Test fun aCardThatFitsKeepsAViewTheIslandsSize() {
        // The browser's surface is the page view's size: no island grows one bigger than it shows.
        val island = island()
        show(island)
        val sent = connect()
        sent.clear()
        resize(island, 240, null)
        assertEquals(150, pageView().width)
        assertTrue(island.clipChildren)
        assertTrue("nothing to answer", overflows(sent).isEmpty())
        // An older page's resize says nothing of an overflow: none.
        resize(island, 240, 0.0, pinned = false)
        assertEquals(150, pageView().width)
        island.release()
    }

    @Test fun theViewReachesNoFurtherThanTheDashboardsEdge() {
        // The island's end 10 px from the window's: HA's page shows nothing past the screen either.
        val island = island()
        show(island, left = 560)
        val sent = connect()
        sent.clear()
        resize(island, 240, 17.0)
        assertEquals(160, pageView().width)
        assertEquals("the page is told what it got, not what it asked", 10.0, overflows(sent).single().getDouble("end"), 0.0)
        // Moved away from the edge: it reaches as far as the card runs.
        (island.layoutParams as FrameLayout.LayoutParams).leftMargin = 0
        island.requestLayout()
        relayout()
        relayout()
        assertEquals(167, pageView().width)
        assertEquals(17.0, overflows(sent).last().getDouble("end"), 0.0)
        // Against the edge: none, and the page is answered though the view doesn't change.
        (island.layoutParams as FrameLayout.LayoutParams).leftMargin = 720 - 150
        island.requestLayout()
        relayout()
        relayout()
        assertEquals(150, pageView().width)
        sent.clear()
        resize(island, 240, 18.0)
        assertEquals(150, pageView().width)
        assertEquals(0.0, overflows(sent).single().getDouble("end"), 0.0)
        island.release()
    }

    @Test fun aPageThatConnectsToAWiderViewHearsHowMuchFirst() {
        // A page that loads again (a reload, a crash) in a view still wider than its island: told before its card is
        // made, it lays the card out at the island's width, never at the view's.
        val island = island()
        show(island)
        connect()
        resize(island, 240, 17.0)
        val again = connect()
        assertEquals("overflow", again.first().getString("type"))
        assertEquals(17.0, again.first().getDouble("end"), 0.0)
        island.release()
    }

    @Test fun aPinnedPageIsAlwaysAnswered() {
        // A page that loaded again measures what the card already had, and holds its card until the panel answers.
        val island = island()
        show(island)
        val sent = connect()
        resize(island, 240, 17.0)
        sent.clear()
        resize(island, 240, 17.0, pinned = true)
        assertEquals(17.0, overflows(sent).single().getDouble("end"), 0.0)
        assertEquals(167, pageView().width)
        island.release()
    }

    @Test fun aFullScreenIslandAnswersAPinAndItsPageNeverPins() {
        // A view-sized island is the page: its view reaches nowhere past the card, and its page, which pinned #mount to a
        // pixel width for the answer, would have kept it there for good without one (batch 7 review).
        val full = WebIslandCardView(context(), LovelaceParser.parseCard(JSONObject(cardJson)), fillViewport = true)
        val answers = ArrayList<JSONObject>()
        full.handleIslandMessage(JSONObject().put("type", "resize").put("height", 240).put("overflowEnd", 17.0).put("overflowPinned", true)) { answers += it }
        idle()
        assertEquals(0.0, overflows(answers).single().getDouble("end"), 0.0)
        // And its page doesn't measure an overflow to pin for.
        val html = WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson)), fillViewport = true)
        assertTrue(html.contains("const VITRO_FILL = true;"))
        assertTrue(html.contains("const end = VITRO_FILL ? 0 : vitroOverflowEnd(mount, document.dir);"))
        assertTrue(WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson))).contains("const VITRO_FILL = false;"))
        full.release()
    }

    @Test fun aPinIsAnsweredWhenTheIslandHasNoPageViewAnyMore() {
        // A page's resize that arrives after its card handed it off (or closed it): no view to widen, and still an answer.
        val island = island()
        show(island)
        connect()
        island.handOff()
        val answers = ArrayList<JSONObject>()
        island.handleIslandMessage(JSONObject().put("type", "resize").put("height", 240).put("overflowEnd", 17.0).put("overflowPinned", true)) { answers += it }
        idle()
        assertEquals(0.0, overflows(answers).single().getDouble("end"), 0.0)
    }

    @Test fun aStateUpdateIsMeasuredOnceTheCardHasDrawnIt() {
        // feedCard measures after the card's update (its updateComplete, then a frame), not on a timer that can read the
        // old DOM, and only what the panel wants measured.
        val html = WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson)))
        val feed = html.substring(html.indexOf("function feedCard() {"), html.indexOf("function vitroOnCardThrow("))
        assertTrue(feed.contains("vitroAfterUpdate();"))
        assertFalse("no timer started on every update", feed.contains("resizeNow()"))
        val after = html.substring(html.indexOf("function vitroAfterUpdate() {"), html.indexOf("function vitroNextFrame("))
        assertTrue(after.contains("el.updateComplete"))
        assertTrue(after.contains("vitroNextFrame("))
        assertTrue(after.contains("if (resizeMeasure && (wantMinContent || !VITRO_FILL)) resizeMeasure();"))
    }

    @Test fun theNextBuildOfTheCardKeepsTheReach() {
        // The page reports an overflow only when it changes: a new build of the card (a theme change) that adopts the
        // page keeps its view as wide, or the page's card (the viewport less what it was told) would come out narrower.
        val old = island()
        show(old)
        connect()
        resize(old, 240, 17.0)
        assertEquals(167, pageView().width)
        val handed = old.handOff()!!
        val next = island(adopted = handed)
        show(next)
        relayout()
        assertEquals(17, next.overflowEndPx)
        assertEquals(167, pageView().width)
        assertFalse(next.clipChildren)
        next.release()
    }

    private fun trims(sent: List<JSONObject>) = sent.filter { it.optString("type") == "trim" }.map { it.getDouble("trim") }

    @Test
    @Config(qualifiers = "w720dp-h1600dp-hdpi")
    fun aCardInASectionsCellIsTheCellsExactWidthInItsPage() {
        // A full-width card in a 3-column section at 1.5x: GeckoView's 36 tracks of 6.05 px make the card 497.8 px, and
        // the island is 747 device px, 498. apexcharts-card sizes its chart from a box's clientWidth, so the island's
        // page keeps its card 0.2 px narrower than its viewport, as HA's page has it (device parity run,
        // w498/x-census-apexcharts-card-donut-title: HA's card 676.4 device px tall, the island's 678).
        assertEquals(1.5f, activity.resources.displayMetrics.density, 0f)
        assertEquals("the message gives the trim in CSS px, to a thousandth", 0.2, WebIslandCardView.trimMessage(0.2f).getDouble("trim"), 0.0)
        val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 36, 12, 12, stretch = true)
        val island = island()
        grid.addView(island, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(36))
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(747, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        grid.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals(747, island.width)
        assertEquals(0.2f, island.trimCss, 1e-6f)
        // A page that connects hears it before its card is made, in its seed.
        val sent = connect()
        assertEquals(listOf(0.2), trims(sent))
        // The same layout again tells nothing new.
        grid.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals(listOf(0.2), trims(sent))
        // A 1-column section's card is 150 px exactly (225 device px): the connected page hears its trim go to none.
        grid.measure(View.MeasureSpec.makeMeasureSpec(225, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 225, grid.measuredHeight)
        grid.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals(225, island.width)
        assertEquals(listOf(0.2, 0.0), trims(sent))
        // And back to the 3-column section's cell.
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        grid.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals(listOf(0.2, 0.0, 0.2), trims(sent))
        island.release()
    }

    @Test
    @Config(qualifiers = "w720dp-h1600dp-hdpi")
    fun anIslandOutsideAGridCellIsItsOwnWidth() {
        // A masonry column, a stack: no cell of whole app units to follow.
        val island = island()
        show(island)
        val sent = connect()
        relayout()
        assertEquals(0f, island.exactTrimCss(), 0f)
        assertTrue(trims(sent).isEmpty())
        island.release()
    }

    @Test
    @Config(qualifiers = "w720dp-h1600dp-hdpi")
    fun anIslandBesideAnotherCardInItsCellTakesNoTrim() {
        // A horizontal stack in a full-width cell: the cell's fraction is the stack's, not one of its cards' to take.
        val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 36, 12, 12, stretch = true)
        val island = island()
        val row = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(island, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(activity), android.widget.LinearLayout.LayoutParams(0, 10, 1f))
        }
        grid.addView(row, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(36))
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(747, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        assertTrue(island.width in 372..374)
        assertEquals(0f, island.exactTrimCss(), 0f)
        island.release()
    }
}
