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
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ReachingScrollView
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
 *
 * Below too, for a card in a sections grid slot of a fixed height (`grid_options.rows`): HA's grid gives the card that
 * height and doesn't clip it, so `x-census-apexcharts-card-day-power-annotated` (a 430 px chart, its header and its
 * legend in a 504 px slot) drew its legend and fill over the next row on HA's page, and Vitro cut it at the island's
 * bottom. The page says how far (`overflowBottom`), and the island's page view reaches that far below the island, which
 * keeps the slot's height, over the next row and no further than the bottom of what the view scrolls.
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

    /** [island] laid out [width] px wide, before that layout's watch runs (a page can connect in between). */
    private fun layOutBeforeItsWatch(island: WebIslandCardView, width: Int) {
        (island.layoutParams as FrameLayout.LayoutParams).width = width
        island.requestLayout()
        root.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, 720, root.measuredHeight)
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

    private val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)

    private fun gridIsland(adopted: WebIslandCardView.Island? = null) =
        WebIslandCardView(context(), LovelaceParser.parseCard(JSONObject(cardJson)), grid = slot, adopted = adopted)

    private lateinit var scroll: ScrollView
    private lateinit var nextRow: View

    /**
     * [v] in a 504 px slot that measures it exactly, as a sections grid's fixed rows do, with the next row's card
     * ([nextRow], [nextHeight] px) under it, in a scrolling view whose content ends with that row.
     */
    private fun showInSlot(v: View, nextHeight: Int = 300, scroller: ScrollView = ScrollView(activity)) {
        scroll = scroller
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        column.addView(v, LinearLayout.LayoutParams(150, 504))
        nextRow = View(activity)
        column.addView(nextRow, LinearLayout.LayoutParams(150, nextHeight))
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(scroll)
        idle()
        relayoutScroll()
    }

    private fun relayoutScroll() {
        repeat(2) {
            scroll.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
            scroll.layout(0, 0, 720, 1600)
            scroll.viewTreeObserver.dispatchOnGlobalLayout()
            idle()
        }
    }

    private fun resizeBelow(island: WebIslandCardView, below: Double, end: Double = 0.0, pinned: Boolean = false) {
        val msg = JSONObject().put("type", "resize").put("height", 504).put("overflowEnd", end).put("overflowBottom", below)
        if (pinned) msg.put("overflowPinned", true)
        island.handleIslandMessage(msg) {}
        idle()
        relayoutScroll()
    }

    private fun pageView() = pages.last().view

    @Test fun theMessageGivesTheReachInCssPixels() {
        // The S1's 1.5: 26 device px are 17.33 CSS px, to a hundredth.
        assertEquals(17.33, WebIslandCardView.overflowMessage(26, 1.5f).getDouble("end"), 0.0)
        assertEquals(17.0, WebIslandCardView.overflowMessage(51, 3f).getDouble("end"), 0.0)
        assertEquals(0.0, WebIslandCardView.overflowMessage(0, 1.5f).getDouble("end"), 0.0)
        assertEquals("overflow", WebIslandCardView.overflowMessage(0, 1.5f).getString("type"))
        // The island's inside width, which the page's card takes in px, when known (#1721); none otherwise.
        assertEquals(150.0, WebIslandCardView.overflowMessage(23, 1.5f, 225).getDouble("card"), 0.0)
        assertEquals(100.667, WebIslandCardView.overflowMessage(0, 1.5f, 151).getDouble("card"), 0.0)
        assertFalse(WebIslandCardView.overflowMessage(15, 1.5f).has("card"))
        assertFalse("no viewport width to wait for", WebIslandCardView.overflowMessage(15, 1.5f, 225).has("view"))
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
        // And the island's width, which its card takes whatever its viewport (#1721).
        assertEquals("the 150 px island", 150.0, overflows(sent).single().getDouble("card"), 0.0)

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
        assertEquals("the card stays the island's 150", 150.0, overflows(sent).last().getDouble("card"), 0.0)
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

    @Test fun anIslandWithNoWidthLeavesItsPagesReachAsItIs() {
        // #1721: a layout pass while the island has no width (a loaded panel's) read the dashboard's edge as 0 px away:
        // the view shrank to the island and the page heard `end 0` while its viewport was still 167 px, so its card
        // laid out at 167, its overflow went, and the view and the card chased each other.
        val island = island()
        show(island)
        val sent = connect()
        resize(island, 240, 17.0)
        assertEquals(167, pageView().width)
        sent.clear()
        (island.layoutParams as FrameLayout.LayoutParams).width = 0
        island.requestLayout()
        relayout()
        assertEquals(0, island.width)
        assertTrue("nothing told while it has no width: ${overflows(sent)}", overflows(sent).isEmpty())
        assertEquals("the reach it had", 17, island.overflowEndPx)
        // Laid out again: the same reach, and nothing new for the page.
        (island.layoutParams as FrameLayout.LayoutParams).width = 150
        island.requestLayout()
        relayout()
        relayout()
        assertEquals(167, pageView().width)
        assertTrue(overflows(sent).none { it.getDouble("end") == 0.0 })
        island.release()
    }

    @Test fun aReportHandledWhileTheIslandIsOutOfTheWindowTellsNoReach() {
        // #1721: a page's report that the main thread reaches after the island left its window (before the island is
        // let go) read the dashboard's edge as 0 px away and told the page `end 0`, so its card took the whole view.
        val island = island()
        show(island)
        val sent = connect()
        resize(island, 240, 17.0)
        sent.clear()
        island.handleIslandMessage(JSONObject().put("type", "resize").put("height", 240).put("overflowEnd", 17.0).put("overflowPinned", true)) {}
        root.removeView(island)
        idle()
        assertTrue("nothing told while it's out of the window: ${overflows(sent)}", overflows(sent).none { it.getDouble("end") == 0.0 })
        assertEquals("the reach it had", 17, island.overflowEndPx)
    }

    @Test fun aPinThatComesBeforeTheIslandIsLaidOutIsAnsweredOnceItIs() {
        // An answer owed while the island had no width goes once it has one, with the island's width for its card.
        val island = island()
        show(island)
        val sent = connect()
        (island.layoutParams as FrameLayout.LayoutParams).width = 0
        island.requestLayout()
        relayout()
        sent.clear()
        resize(island, 240, 17.0)
        assertTrue("nothing told while it has no width: ${overflows(sent)}", overflows(sent).isEmpty())
        (island.layoutParams as FrameLayout.LayoutParams).width = 150
        island.requestLayout()
        relayout()
        relayout()
        assertEquals(167, pageView().width)
        assertEquals("answered once it has a width", 17.0, overflows(sent).last().getDouble("end"), 0.0)
        assertEquals("with the island's width for its card", 150.0, overflows(sent).last().getDouble("card"), 0.0)
        island.release()
    }

    @Test fun aPinOfTheSameReachOwedWhileTheIslandHadNoWidthIsStillAnswered() {
        // A page that pins for the reach it already has (it loaded again) while the island has no width: nothing moves
        // when the island is back, and the page still hears its answer, or its card stays held at its own width.
        val island = island()
        show(island)
        val sent = connect()
        resize(island, 240, 17.0)
        (island.layoutParams as FrameLayout.LayoutParams).width = 0
        island.requestLayout()
        relayout()
        sent.clear()
        resize(island, 240, 17.0, pinned = true)
        assertTrue(overflows(sent).isEmpty())
        (island.layoutParams as FrameLayout.LayoutParams).width = 150
        island.requestLayout()
        relayout()
        relayout()
        assertEquals(17.0, overflows(sent).single().getDouble("end"), 0.0)
        assertEquals(150.0, overflows(sent).single().getDouble("card"), 0.0)
        island.release()
    }

    @Test fun anAnswerOwedWhenThePageIsHandedOnIsSentByTheNextBuild() {
        // Codacy on #1837: a page that pinned while its island had no width, handed to a new build of the card before
        // the island was laid out, with no reach and no width told: nothing changes when the new island lays out, and
        // the page, still pinned, heard nothing.
        val old = island()
        show(old)
        connect()
        (old.layoutParams as FrameLayout.LayoutParams).width = 0
        old.requestLayout()
        relayout()
        resize(old, 240, 0.0, pinned = true)
        val handed = old.handOff()!!
        val next = island(adopted = handed)
        val sent = connect()
        assertTrue("nothing told before it's laid out: ${overflows(sent)}", overflows(sent).isEmpty())
        root = FrameLayout(activity)
        root.addView(next, FrameLayout.LayoutParams(150, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        relayout()
        assertEquals("the owed answer, once laid out", 0.0, overflows(sent).single().getDouble("end"), 0.0)
        assertEquals(150.0, overflows(sent).single().getDouble("card"), 0.0)
        next.release()
    }

    @Test fun anAnswerOwedAcrossAHandOverThatGoesToNoSocketIsGivenWhenThePageAsksAgain() {
        // #1840: the page pinned while its island had no width, was handed to a new build, and that island was laid out
        // before the page's socket came back, so the owed answer went to no one. The page, still held at its width,
        // asks again on its new bridge (wireResize: `overflowPinned` while vitroMountPinned), and is answered.
        val old = island()
        show(old)
        connect()
        (old.layoutParams as FrameLayout.LayoutParams).width = 0
        old.requestLayout()
        relayout()
        resize(old, 240, 0.0, pinned = true)
        val next = island(adopted = old.handOff()!!)
        root = FrameLayout(activity)
        root.addView(next, FrameLayout.LayoutParams(150, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        relayout()
        val sent = connect()
        assertEquals("the width its card was told, first on the new socket", 150.0, overflows(sent).first().getDouble("card"), 0.0)
        sent.clear()
        resize(next, 240, 0.0, pinned = true)
        assertEquals("the page's second ask is answered", 0.0, overflows(sent).single().getDouble("end"), 0.0)
        assertEquals(150.0, overflows(sent).single().getDouble("card"), 0.0)
        next.release()
    }

    @Test fun aCardToldAWidthHearsTheIslandsNewOne() {
        // The card takes the island's width in px (#1721), so once told one it no longer follows its viewport: the island
        // laid out wider (a rotation, another column) tells it the new width, though its card fits by then.
        val island = island()
        show(island)
        val sent = connect()
        resize(island, 240, 17.0)
        resize(island, 240, 0.0)
        assertEquals(150.0, overflows(sent).last().getDouble("card"), 0.0)
        sent.clear()
        (island.layoutParams as FrameLayout.LayoutParams).width = 200
        island.requestLayout()
        relayout()
        relayout()
        assertEquals("the island's new width", 200.0, overflows(sent).single().getDouble("card"), 0.0)
        assertEquals(0.0, overflows(sent).single().getDouble("end"), 0.0)
        // And a page that loads again hears it first.
        assertEquals(200.0, connect().first { it.optString("type") == "overflow" }.getDouble("card"), 0.0)
        island.release()
    }

    @Test fun theNextBuildOfTheCardKeepsTheWidthItsPageWasTold() {
        // A page handed to a new build of the card in a wider slot, whose card was told the old one's width: told the
        // new width, though it runs past nothing now.
        val old = island()
        show(old)
        val sent = connect()
        resize(old, 240, 17.0)
        resize(old, 240, 0.0)
        val handed = old.handOff()!!
        val next = island(adopted = handed)
        root = FrameLayout(activity)
        root.addView(next, FrameLayout.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        sent.clear()
        val again = connect()
        relayout()
        relayout()
        assertEquals("the new build's island", 200.0, (again + sent).filter { it.optString("type") == "overflow" }.last().getDouble("card"), 0.0)
        next.release()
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

    @Test fun aWidthToldOnConnectIsntToldAgainByTheNextLayout() {
        // #1840: a page that connects after the island was laid out wider, before that layout's watch ran, hears the new
        // width first. The watch then has nothing new to tell it: the width was recorded as told.
        val island = island()
        show(island)
        connect()
        resize(island, 240, 17.0)
        layOutBeforeItsWatch(island, 200)
        val again = connect()
        root.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals("told once, on connect: ${overflows(again)}", 200.0, overflows(again).single().getDouble("card"), 0.0)
        island.release()
    }

    @Test fun aSocketStillOpenWhenAnotherConnectsHearsTheWidthTheNewOneWasTold() {
        // Codacy on #1859: the island server keeps every socket of a slot until it closes (a page that reloads can
        // connect again before its old socket's close is read), so a width told on connect is told to the sockets
        // already open too. Recorded as told for the new one alone, the layout watch would never tell the old one.
        val island = island()
        show(island)
        val first = connect()
        resize(island, 240, 17.0)
        layOutBeforeItsWatch(island, 200)
        first.clear()
        connect()
        root.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals("the socket already open hears the new width: ${overflows(first)}", 200.0, overflows(first).lastOrNull()?.getDouble("card"))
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
    fun aPageHandedOverFromATrimmedCellHearsItsNewCellHasNone() {
        // #1443: a view rebuilt (a rotation, a config change) that takes the page of a card in a 497.8 px cell, where
        // its own cell is whole: the page was told 0.2, and the new view's trim is 0 from its start, so [syncTrim] never
        // tells it. Its next connect does.
        val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 36, 12, 12, stretch = true)
        val old = island()
        grid.addView(old, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(36))
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(747, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        grid.viewTreeObserver.dispatchOnGlobalLayout()
        idle()
        assertEquals(listOf(0.2), trims(connect()))
        val handed = old.handOff()!!
        val next = island(adopted = handed)
        show(next)
        assertEquals(0f, next.trimCss, 0f)
        // The page's socket ended with the hand-over; on its next one it hears the new cell's trim: none.
        assertEquals(listOf(0.0), trims(connect()))
        next.release()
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

    @Test fun aWaitingTileDoesNotInheritOrReapplyThePagesOverflow() {
        val island = gridIsland()
        showInSlot(island)
        connect()
        resizeBelow(island, 73.6)
        val page = pageView()
        assertEquals(578, page.height)
        island.showWaitingError("late")
        // A global layout before the next frame must not replace the temporary margin.
        scroll.viewTreeObserver.dispatchOnGlobalLayout()
        assertEquals(1 - 578, (page.layoutParams as FrameLayout.LayoutParams).bottomMargin)
        relayoutScroll()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(64))
        relayoutScroll()
        assertEquals(1, page.height)
        resizeBelow(island, 120.0)
        assertEquals(1, page.height)
        assertEquals(74, island.overflowBottomPx)
        island.scriptArrived()
        relayoutScroll()
        assertEquals(578, page.height)
    }

    @Test fun aCardThatRunsPastTheBottomOfItsFixedSlotDrawsOverTheNextRowWithoutPushingIt() {
        val island = gridIsland()
        showInSlot(island)
        val sent = connect()
        sent.clear()
        assertTrue("the island clips its page until its card runs past", island.clipChildren)

        resizeBelow(island, 73.6)
        val v = pageView()
        assertEquals("the page view reaches 74 px below the 504 px slot", 578, v.height)
        assertEquals("from the island's top", 0, v.top)
        assertEquals(150, v.width)
        assertEquals(74, island.overflowBottomPx)
        assertEquals("the island keeps its slot's height", 504, island.height)
        assertEquals("the next row isn't pushed", 504, nextRow.top)
        assertFalse("the island doesn't cut it", island.clipChildren)
        assertTrue(island.contentSpills)
        assertEquals(View.LAYER_TYPE_NONE, island.layerType)
        assertTrue("the page isn't told: its card keeps the slot's height in px", overflows(sent).isEmpty())

        // The same report again changes nothing; a new height of the slot keeps the reach.
        resizeBelow(island, 73.6)
        assertEquals(578, v.height)
        island.handleIslandMessage(JSONObject().put("type", "resize").put("height", 400).put("overflowEnd", 0.0).put("overflowBottom", 73.6)) {}
        idle()
        relayoutScroll()
        assertEquals(474, v.height)
        resizeBelow(island, 73.6)
        assertEquals(578, v.height)

        // It fits again: the view is the island's height, and the island clips as before.
        resizeBelow(island, 0.0)
        assertEquals(504, v.height)
        assertEquals(0, island.overflowBottomPx)
        assertTrue(island.clipChildren)
        assertFalse(island.contentSpills)
        assertTrue(overflows(sent).isEmpty())
        island.release()
    }

    @Test fun theReachBelowEndsWithWhatTheViewScrolls() {
        // The slot is the last row: 40 px of content under it, so the view reaches 40, never past the view's end.
        val island = gridIsland()
        showInSlot(island, nextHeight = 40)
        connect()
        resizeBelow(island, 120.0)
        assertEquals(40, island.overflowBottomPx)
        assertEquals(544, pageView().height)
        // The content grows under it: the next layout lets it reach as far as its card runs.
        nextRow.layoutParams.height = 300
        nextRow.requestLayout()
        relayoutScroll()
        relayoutScroll()
        assertEquals(120, island.overflowBottomPx)
        assertEquals(624, pageView().height)
        // Scrolled, the reach stays: it's the bottom of what scrolls, not of the screen.
        scroll.scrollTo(0, 200)
        relayoutScroll()
        assertEquals(120, island.overflowBottomPx)
        island.release()
    }

    /** In a dashboard's view (#4240): it scrolls on to the end of a last card that runs past its slot, as Home Assistant's page does. */
    @Test fun aViewScrollsToTheEndOfItsLastCard() {
        val island = gridIsland()
        showInSlot(island, nextHeight = 40, scroller = ReachingScrollView(activity).apply { isFillViewport = true })
        connect()
        val content = scroll.getChildAt(0)
        resizeBelow(island, 1500.0)
        relayoutScroll()
        assertEquals("504 px of slot and 1500 past it", 2004, content.height)
        assertEquals("the card shows all of it", 1500, island.overflowBottomPx)
        assertEquals("and its slot stays", 504, island.height)
        resizeBelow(island, 1200.0)
        relayoutScroll()
        assertEquals("a shorter card, a shorter view", 1704, content.height)
        assertEquals(1200, island.overflowBottomPx)
        resizeBelow(island, 0.0)
        relayoutScroll()
        assertEquals("the screen's height again", 1600, content.height)
        island.release()
    }

    /** A card 1500 px past its 504 px slot, with 1300 px under it, in a dashboard's view: 1804 px of slots, 2004 with the card. */
    private fun runner(): WebIslandCardView {
        val island = gridIsland()
        showInSlot(island, nextHeight = 1300, scroller = ReachingScrollView(activity).apply { isFillViewport = true })
        connect()
        resizeBelow(island, 1500.0)
        relayoutScroll()
        assertEquals(2004, scroll.getChildAt(0).height)
        return island
    }

    private fun WebIslandCardView.hears(type: String, vararg more: Pair<String, Any>): Int {
        handleIslandMessage(JSONObject().put("type", type).apply { more.forEach { (k, v) -> put(k, v) } }) {}
        idle()
        relayoutScroll()
        relayoutScroll()
        return scroll.getChildAt(0).height
    }

    @Test fun aCardThatFailsNoLongerNeedsTheRoom() {
        val island = runner()
        assertEquals("the slots' height: the error tile fills its own", 1804, island.hears("cardError", "message" to "No entity"))
        assertEquals(0, island.runsPastSlotPx)
    }

    @Test fun aReleasedPageLeavesNoRoomBehind() {
        val island = runner()
        island.release()
        relayoutScroll()
        relayoutScroll()
        assertEquals(1804, scroll.getChildAt(0).height)
    }

    /** HA's error card stands in while the script is late, and the card comes back with it. Its page doesn't say its size again. */
    @Test fun aCardThatComesBackHasItsRoomAgain() {
        val island = runner()
        assertEquals("the error card fills the slot", 1804, island.hears("cardError", "message" to "Custom element doesn't exist", "waiting" to true))
        assertEquals("the card is back, as long as it was", 2004, island.hears("cardDefined"))
        assertEquals(1500, island.overflowBottomPx)
        island.release()
    }

    /** Built again, the next card takes the page and what it said: the view keeps its height, and so where it's scrolled to. */
    @Test fun theNextBuildKeepsTheRoom() {
        val old = runner()
        val kept = old.handOff()
        relayoutScroll()
        assertEquals("until then, too", 2004, scroll.getChildAt(0).height)
        val column = scroll.getChildAt(0) as LinearLayout
        column.removeView(old)
        val next = gridIsland(adopted = kept)
        column.addView(next, 0, LinearLayout.LayoutParams(150, 504))
        relayoutScroll()
        relayoutScroll()
        assertEquals(2004, column.height)
        assertEquals(1500, next.overflowBottomPx)
        next.release()
    }

    @Test fun bothReachesAtOnceAndEachGoesOnItsOwn() {
        val island = gridIsland()
        showInSlot(island)
        val sent = connect()
        sent.clear()
        resizeBelow(island, 30.0, end = 17.0, pinned = true)
        val v = pageView()
        assertEquals(167, v.width)
        assertEquals(534, v.height)
        assertEquals(17.0, overflows(sent).single().getDouble("end"), 0.0)
        // The end fits again, the bottom doesn't: the island still spills.
        resizeBelow(island, 30.0, end = 0.0, pinned = true)
        assertEquals(150, v.width)
        assertEquals(534, v.height)
        assertFalse(island.clipChildren)
        assertEquals(0.0, overflows(sent).last().getDouble("end"), 0.0)
        resizeBelow(island, 0.0)
        assertTrue(island.clipChildren)
        island.release()
    }

    @Test fun theNextBuildOfTheCardKeepsTheReachBelowAndTheSlotsHeight() {
        val old = gridIsland()
        showInSlot(old)
        connect()
        resizeBelow(old, 73.6)
        assertEquals(578, pageView().height)
        val handed = old.handOff()!!
        assertEquals("the island's height is handed on, not the view's", 504, handed.height)
        val next = gridIsland(adopted = handed)
        showInSlot(next)
        assertEquals(74, next.overflowBottomPx)
        assertEquals(578, pageView().height)
        assertEquals(504, next.height)
        assertFalse(next.clipChildren)
        next.release()
    }

    @Test fun aReportFromAFixedSlotThatTurnedAutoDoesntGrowTheIsland() {
        // #1443: the card's rows go from fixed to `auto` while a resize the page measured in its fixed slot is still on
        // the way. An auto row is the card's height, which nothing runs past: the late report's overflow is ignored.
        val island = gridIsland()
        showInSlot(island)
        connect()
        island.setGridSlot(IslandGrid(null, rowSize = 8.0, columns = 12))
        idle()
        resizeBelow(island, 73.6)
        assertEquals(0, island.overflowBottomPx)
        assertEquals(504, pageView().height)
        assertTrue(island.clipChildren)
        // Back in a fixed slot, the page's next report reaches below again.
        island.setGridSlot(slot)
        idle()
        resizeBelow(island, 73.6)
        assertEquals(74, island.overflowBottomPx)
        island.release()
    }

    @Test fun aReachBelowEndsWhenTheSlotTurnsAuto() {
        // A slot that turns `auto` ends the reach below at once, not at the page's next report.
        val island = gridIsland()
        showInSlot(island)
        connect()
        resizeBelow(island, 73.6)
        assertEquals(578, pageView().height)
        island.setGridSlot(IslandGrid(null, rowSize = 8.0, columns = 12))
        idle()
        relayoutScroll()
        assertEquals(0, island.overflowBottomPx)
        assertEquals(504, pageView().height)
        assertTrue(island.clipChildren)
        island.release()
    }

    @Test fun aPageOutsideAFixedSlotThatSaysNothingOfTheBottomKeepsTheIslandsHeight() {
        // An older page's resize has no overflowBottom: none.
        val island = gridIsland()
        showInSlot(island)
        connect()
        island.handleIslandMessage(JSONObject().put("type", "resize").put("height", 504)) {}
        idle()
        relayoutScroll()
        assertEquals(504, pageView().height)
        assertEquals(0, island.overflowBottomPx)
        assertTrue(island.clipChildren)
        island.release()
    }
    @Test fun aFixedSlotsPageLetsItsBodyFillTheViewportSoNothingClipsTheCardAtTheSlot() {
        // html and body are overflow: hidden, and body is #mount's height: in a 504 px slot it cut the card at 504 px
        // however tall the view was (the device run's first try). In a fixed slot body fills the viewport instead.
        val fixed = WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson)), grid = slot)
        assertTrue(fixed.contains("<html lang=") && fixed.contains("class=\"vitro-slot-fixed\">"))
        assertTrue(fixed.contains("html.vitro-slot-fixed { height: 100%; }"))
        assertTrue(fixed.contains("html.vitro-slot-fixed body { min-height: 100%; }"))
        assertTrue(fixed.contains("let vitroSlotFixed = true;"))
        // The grid message keeps the class with the slot: an `auto` slot is the card's height, and body is too.
        assertTrue(fixed.contains("document.documentElement.classList.toggle('vitro-slot-fixed', vitroSlotFixed);"))
        // A slot the card's height, a masonry card and a full-screen island don't get it.
        val auto = WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson)), grid = IslandGrid(null))
        assertFalse(auto.contains("class=\"vitro-slot-fixed\""))
        assertTrue(auto.contains("let vitroSlotFixed = false;"))
        assertFalse(WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson))).contains("class=\"vitro-slot-fixed\""))
        assertFalse(WebIslandCardView.buildIslandHtml(context(), LovelaceParser.parseCard(JSONObject(cardJson)), fillViewport = true, grid = slot).contains("class=\"vitro-slot-fixed\""))
    }
}
