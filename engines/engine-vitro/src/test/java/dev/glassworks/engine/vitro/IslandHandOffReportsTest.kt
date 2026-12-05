/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.IslandCardError
import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What an island page reports once (its card error, its size) reaches the card showing the page, even when the page is
 * being handed to the next build of its card ([WebIslandCardView.handOff]) as it reports. Device parity run 47477560744
 * lost `x-census-horizontal-stack-button-card-template-name-state` that way: a button-card whose template doesn't exist
 * throws in `setConfig`, its page says `cardError` once, and a rebuild that kept the islands parked the page as it did.
 * The report reached no card, the page never sent it again, and the card that took the page stayed a blank island at the
 * default height where HA shows its error card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandHandOffReportsTest {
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

    /** An administrator's context: HA's error card is titled for one ([ErrorCardView.TITLE]). */
    private fun context() = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
        islandServer = islands, openIslandPage = { RecordingPage(activity).also { pages += it } },
    )

    private val config: CardConfig = LovelaceParser.parseCard(
        JSONObject("""{"type": "custom:button-card", "template": "census_name_state_row", "entity": "sensor.sensor_temperature"}"""),
    )

    private fun card(adopted: WebIslandCardView.Island? = null, fill: Boolean = false, grid: IslandGrid? = null) =
        WebIslandCardView(context(), config, fillViewport = fill, grid = grid, adopted = adopted)

    /** What the island server routes slot [id]'s page messages to now (the card's handler, or a parked slot). */
    private fun slotHandler(id: String): VitroIslandServer.SlotHandler {
        @Suppress("UNCHECKED_CAST")
        val slots = islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>
        return slots.getValue(id)
    }

    private val noReply: (JSONObject) -> Unit = {}

    private fun cardError() = JSONObject().put("type", "cardError").put("message", "Template census_name_state_row is missing!")

    private fun texts(v: View, into: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) into += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), into)
        return into
    }

    /** [c] is HA's error card with the page's message, its page closed. */
    private fun assertErrorCard(c: WebIslandCardView) {
        val failure = c.failure
        assertTrue("the card failed with the page's error: $failure", failure is IslandCardError)
        assertEquals("Template census_name_state_row is missing!", failure?.message)
        assertTrue("HA's error card is in place: ${texts(c)}", ErrorCardView.TITLE in texts(c))
    }

    /** A card showing its page, which the next build of the card takes over ([WebIslandCardView.handOff]). */
    private fun shownCard(fill: Boolean = false, grid: IslandGrid? = null): WebIslandCardView {
        val first = card(fill = fill, grid = grid)
        activity.setContentView(first)
        idle()
        assertNotNull(first.islandSlotId)
        return first
    }

    @Test
    fun aCardErrorThePageSendsWhileParkedReachesTheCardThatTakesThePage() {
        val first = shownCard()
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull("the rebuild keeps the island", island)
        // The page reconnects to its parked slot (the hand-over closed its bridge) and reports there: the error is sent
        // once, and the page won't send it again to the next card.
        slotHandler(id).onMessage(cardError(), noReply)
        idle()

        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertSame("the next build took the page", pages.single(), pages.last())
        assertErrorCard(next)
        assertTrue("the failed card's page closed", pages.single().closed)
    }

    @Test
    fun aCardErrorTheOldCardReadAfterItsHandOffReachesTheCardThatTakesThePage() {
        val first = shownCard()
        val id = first.islandSlotId!!
        val handler = slotHandler(id)
        val island = first.handOff()
        assertNotNull(island)
        // A line the old bridge read as the slot was being parked: the old card's handler hears it.
        handler.onMessage(cardError(), noReply)
        idle()
        assertNull("the card that let the page go doesn't fail for it", first.failure)

        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertErrorCard(next)
    }

    @Test
    fun aCardErrorPostedBeforeTheHandOffRanReachesTheCardThatTakesThePage() {
        val first = shownCard()
        // The old card hears the error, and a rebuild hands the page over before what it posted runs.
        first.handleIslandMessage(cardError(), noReply)
        val island = first.handOff()
        assertNotNull(island)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertNull("the card that let the page go doesn't fail for it", first.failure)
        assertErrorCard(next)
    }

    @Test
    fun aFailedCardGivesItsPageToNoBuildEvenBeforeItsErrorCardIsDrawn() {
        val failed = shownCard()
        // fail() sets the failure and posts the error card; a rebuild comes before that post runs.
        failed.fail("island", IslandCardError("Template census_name_state_row is missing!"))
        val page = pages.last()
        assertNull("a failed card's page isn't handed on", failed.handOff())
        assertTrue("its page closes", page.closed)
        idle()
        assertErrorCard(failed)
        // The next build opens a page of its own, which reports its error to it.
        val next = card(adopted = null)
        activity.setContentView(next)
        idle()
        assertFalse("a new page", pages.last() === page)
    }

    @Test
    fun theSizeAndGridAnswerThePageSendsWhileParkedReachTheCardThatTakesThePage() {
        val first = shownCard()
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull(island)
        // The card's first height, said once (the page reports it again only when it changes).
        slotHandler(id).onMessage(JSONObject().put("type", "resize").put("height", 312), noReply)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertEquals("the page view takes the height the page reported while parked", next.islandHeightPx(312), pages.single().view.layoutParams.height)
        assertNull(next.failure)
    }

    @Test
    fun aPinThePageMadeWhileParkedIsAnsweredOnTheAdoptedPagesFirstBridge() {
        // The page pins its card's width until it hears how far its view reaches: its content stopped running past its
        // end (or a full-screen island resized) while parked. The adopting card's answer had no bridge to go out on (the
        // hand-over closed the page's), and its next bridge said nothing of the reach: the card kept a fixed px width.
        for (fill in listOf(false, true)) {
            pages.clear()
            val first = shownCard(fill = fill)
            val id = first.islandSlotId!!
            val island = first.handOff()
            assertNotNull(island)
            slotHandler(id).onMessage(JSONObject().put("type", "resize").put("height", 200).put("overflowEnd", 0).put("overflowPinned", true), noReply)
            val next = card(adopted = island, fill = fill)
            activity.setContentView(next)
            idle()
            val sent = ArrayList<JSONObject>()
            slotHandler(id).onConnected { sent += it }
            idle()
            val overflow = sent.filter { it.optString("type") == "overflow" }
            assertEquals("fill=$fill: the page's first bridge to the adopting card answers its pin: $sent", 1, overflow.size)
            assertEquals(0.0, overflow.single().getDouble("end"), 0.0)
            // Answered once: a later bridge of the page hears the reach only when there is one.
            val again = ArrayList<JSONObject>()
            slotHandler(id).onConnected { again += it }
            idle()
            assertTrue("fill=$fill: $again", again.none { it.optString("type") == "overflow" })
        }
    }

    @Test
    fun theGridAnswerThePageSendsWhileParkedReachesTheCardThatTakesThePage() {
        val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)
        val first = shownCard(grid = slot)
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull(island)
        // The card's getGridOptions(), said when it changes: once here.
        slotHandler(id).onMessage(JSONObject().put("type", "gridOptions").put("options", JSONObject().put("columns", 6).put("rows", 2)), noReply)
        val next = card(adopted = island, grid = slot)
        val answers = ArrayList<JSONObject>()
        next.onGridOptions = { answers += it }
        activity.setContentView(next)
        idle()
        assertEquals("the adopting card sizes its slot by the answer: $answers", 1, answers.size)
        assertEquals(6, answers.single().optInt("columns"))
        assertEquals(2, answers.single().optInt("rows"))
    }

    @Test
    fun aScriptThatArrivedWhileParkedGivesTheAdoptingCardItsPageBack() {
        // The card's script wasn't defined yet (HA's error card meanwhile), then was, both while parked: the adopting
        // card shows the page's card, not an error card, and waits for nothing.
        val first = shownCard()
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull(island)
        slotHandler(id).onMessage(
            JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: button-card.").put("waiting", true),
            noReply,
        )
        slotHandler(id).onMessage(JSONObject().put("type", "cardDefined"), noReply)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertNull(next.failure)
        assertFalse("no error card: ${texts(next)}", ErrorCardView.TITLE in texts(next))
        val page = pages.single()
        assertSame("the adopting card shows the page", next, page.view.parent)
        assertFalse(page.closed)
        // Its time limit for the script was called off: the page stays well past it.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(3))
        assertNull(next.failure)
        assertFalse(page.closed)
    }

    @Test
    fun aParkedSlotKeepsOnlyOneShotReportsAndHandsLaterOnesOn() {
        val parked = WebIslandCardView.ParkedSlot()
        assertFalse("a subscription is asked again on the next bridge", parked.deliver(JSONObject().put("type", "subscribe")))
        assertTrue(parked.deliver(JSONObject().put("type", "resize").put("height", 100)))
        assertTrue(parked.deliver(JSONObject().put("type", "cardError").put("message", "x").put("waiting", true)))
        assertTrue(parked.deliver(JSONObject().put("type", "resize").put("height", 200)))
        val got = ArrayList<JSONObject>()
        parked.deliverTo { got += it }
        assertEquals("the latest of each, in the order they came", listOf("cardError", "resize"), got.map { it.optString("type") })
        assertEquals(200, got[1].optInt("height"))
        parked.deliver(JSONObject().put("type", "cardDefined"))
        assertEquals("a later one goes straight on", "cardDefined", got.last().optString("type"))
    }
}
