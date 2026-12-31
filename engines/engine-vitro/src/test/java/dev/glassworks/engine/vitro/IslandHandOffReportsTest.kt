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
import dev.glassworks.engine.vitro.cards.IslandLoad
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.HaCardDrawable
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
 * What an island page says once about its card (its error, its script arriving, its size) reaches the card showing the
 * page, even when the page is being handed to the next build of its card ([WebIslandCardView.handOff]) as it says it. Device parity run 47477560744
 * lost `x-census-horizontal-stack-button-card-template-name-state` that way: a button-card whose template doesn't exist
 * throws in `setConfig`, its page says `cardError` once, and a rebuild that kept the islands parked the page as it did.
 * The report reached no card, the page never sent it again, and the card that took the page stayed a blank island at the
 * default height where HA shows its error card.
 *
 * The page now says all of it again on every bridge after its first (island-bridge.js `vitroReannounce`,
 * island-hass.test.mjs runs that side), so these tests play that page: whatever it said into the parked slot (which
 * drops it) or into a bridge that closed, it says again on the bridge to the card that took it. The card acts on what
 * the page says now, on its own bridge, in order.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandHandOffReportsTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
    private val pages = ArrayList<RecordingPage>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        IslandCardSizes.clear()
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

    private fun waitingError() = JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: button-card.").put("waiting", true)

    private fun cardDefined() = JSONObject().put("type", "cardDefined")

    /**
     * The page's bridge to whatever card slot [id] answers to now opens: the card seeds it (returned), and the page says
     * again what it said once ([reannounce]), as island-bridge.js does on every bridge after its first.
     */
    private fun reconnect(id: String, vararg reannounce: JSONObject): List<JSONObject> {
        val seed = ArrayList<JSONObject>()
        val handler = slotHandler(id)
        handler.onConnected { seed += it }
        for (msg in reannounce) handler.onMessage(msg, noReply)
        idle()
        return seed
    }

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
    fun aCardErrorLostWhileParkedIsSaidAgainToTheCardThatTakesThePage() {
        // Device parity run 47477560744: the page said its error once, into the parked slot, which drops it.
        val first = shownCard()
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull("the rebuild keeps the island", island)
        slotHandler(id).onMessage(cardError(), noReply)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        assertNull("nothing reached the card yet", next.failure)
        // The adoption closes the parked bridge; the page's next one says the error again.
        reconnect(id, cardError())
        assertSame("the next build took the page", pages.single(), pages.last())
        assertErrorCard(next)
        assertTrue("the failed card's page closed", pages.single().closed)
    }

    /** The card that gave its page up is released as it leaves the window (#5450): that's no word to the page any more. */
    @Test
    fun theOldCardsReleaseLeavesThePageToTheCardThatTookIt() {
        for (release in listOf<(WebIslandCardView) -> Unit>({ activity.setContentView(it) }, { it.release() })) {
            pages.clear()
            val first = shownCard()
            val id = first.islandSlotId!!
            val island = first.handOff()
            assertNotNull(island)
            assertNull("nothing of the page is left with it", WebIslandCardView::class.java.getDeclaredField("loading").apply { isAccessible = true }.get(first))
            val next = card(adopted = island)
            // On screen beside the next build, then off it: the old card goes last.
            activity.setContentView(first)
            idle()
            activity.setContentView(next)
            idle()
            release(first)
            activity.setContentView(next)
            idle()
            val page = pages.single()
            assertFalse(page.closed)
            assertSame("the next card shows the page", next, page.view.parent)
            assertEquals(id, next.islandSlotId)
            assertNotNull("and its load is still that card's", IslandLoad.of(page.view))
            reconnect(id)
            assertNull(next.failure)
            next.release()
        }
    }

    @Test
    fun aScriptThatCameAcrossTheHandOffLeavesNoErrorCardWhateverTheOldCardStillReads() {
        // Neon's ordering on #1514's first design: the old card's bridge thread reads the page's waiting error after the
        // hand-over, the page says its script came, the next build adopts. Forwarding the old card's report to the new
        // card queued it behind the new card's cardDefined: a defined card stuck behind HA's waiting error card for good.
        // Now only the page's own bridge to the new card counts, and on it the page says what holds: the script came.
        val first = shownCard()
        val id = first.islandSlotId!!
        val oldBridge = slotHandler(id)
        val island = first.handOff()
        assertNotNull(island)
        oldBridge.onMessage(waitingError(), noReply)
        slotHandler(id).onMessage(cardDefined(), noReply)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        reconnect(id, cardDefined())
        assertNull(next.failure)
        assertFalse("no error card: ${texts(next)}", ErrorCardView.TITLE in texts(next))
        val page = pages.single()
        assertSame("the adopting card shows the page", next, page.view.parent)
        // Past the script's time limit too: nothing waits for it.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(3))
        assertNull(next.failure)
        assertFalse(page.closed)
        assertNull("the card that let the page go shows nothing for it", first.failure)
    }

    @Test
    fun aWaitingErrorSaidAgainThenItsScriptGivesTheAdoptingCardItsPageBack() {
        // The page lost both while parked; on its new bridge it says its error, and the script coming after it.
        val first = shownCard()
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull(island)
        val next = card(adopted = island)
        activity.setContentView(next)
        idle()
        reconnect(id, waitingError())
        assertTrue("HA's error card while the script may still come: ${texts(next)}", ErrorCardView.TITLE in texts(next))
        slotHandler(id).onMessage(cardDefined(), noReply)
        idle()
        assertNull(next.failure)
        assertFalse("the error card went: ${texts(next)}", ErrorCardView.TITLE in texts(next))
        assertSame(next, pages.single().view.parent)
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
    fun whatThePageSaysAgainOnAReconnectOfTheSameCardChangesNothing() {
        // A bridge that stopped reading or failed a ping is closed, and the page says everything again on the next:
        // the card's handlers take a report they already have as it is.
        val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)
        val c = shownCard(grid = slot)
        val id = c.islandSlotId!!
        val answers = ArrayList<JSONObject>()
        c.onGridOptions = { answers += it }
        val grid = JSONObject().put("type", "gridOptions").put("options", JSONObject().put("columns", 6).put("rows", 2))
        val size = JSONObject().put("type", "resize").put("height", 312)
        reconnect(id, grid, size)
        val height = pages.single().view.layoutParams.height
        assertEquals(c.islandHeightPx(312), height)
        reconnect(id, grid, size)
        reconnect(id, grid, size)
        assertEquals("one grid answer", 1, answers.size)
        assertEquals(height, pages.single().view.layoutParams.height)
        // A script not defined yet, said on three bridges: one error card, sized once.
        reconnect(id, waitingError())
        val sized = answers.size
        reconnect(id, waitingError())
        reconnect(id, waitingError())
        assertEquals("one error card", 1, texts(c).count { it == ErrorCardView.TITLE })
        assertEquals("the error card's size once", sized, answers.size)
        // It came, said on two bridges: the card is back once, and nothing fails.
        reconnect(id, cardDefined())
        reconnect(id, cardDefined())
        assertFalse(ErrorCardView.TITLE in texts(c))
        assertNull(c.failure)
        assertSame(c, pages.single().view.parent)
    }

    @Test
    fun theSizeAndGridAnswerSaidAgainReachTheCardThatTakesThePage() {
        val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)
        val first = shownCard(grid = slot)
        val id = first.islandSlotId!!
        val island = first.handOff()
        assertNotNull(island)
        val next = card(adopted = island, grid = slot)
        val answers = ArrayList<JSONObject>()
        next.onGridOptions = { answers += it }
        activity.setContentView(next)
        idle()
        reconnect(
            id,
            JSONObject().put("type", "gridOptions").put("options", JSONObject().put("columns", 6).put("rows", 2)),
            JSONObject().put("type", "resize").put("height", 312),
        )
        assertEquals("the adopting card sizes its slot by the answer: $answers", 1, answers.size)
        assertEquals(6, answers.single().optInt("columns"))
        assertEquals(next.islandHeightPx(312), pages.single().view.layoutParams.height)
    }

    @Test
    fun aPinThePageStillHoldsIsAnsweredWhenItAsksAgainOnItsNewBridge() {
        // The page pinned its card's width while parked (its content stopped running past its end), and no card heard
        // the pin. Still held at that width, the page asks again on its next bridge (island-bridge.js
        // vitroMountPinned), and the card that took it answers there. A full-screen island's page never pins (its card
        // runs past nothing), but its card answers any pin it hears all the same: none goes unanswered.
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
            val answers = ArrayList<JSONObject>()
            val handler = slotHandler(id)
            handler.onConnected { answers += it }
            handler.onMessage(JSONObject().put("type", "resize").put("height", 200).put("overflowEnd", 0).put("overflowPinned", true)) { answers += it }
            idle()
            val overflow = answers.filter { it.optString("type") == "overflow" }
            assertEquals("fill=$fill: the pin is answered on the new bridge: ${answers.map { it.optString("type") }}", 1, overflow.size)
            assertEquals(0.0, overflow.single().getDouble("end"), 0.0)
        }
    }

    @Test
    fun whatTheOldBridgeReadAfterTheHandOffChangesNothingOnTheCardThatTookThePage() {
        // A line the old bridge read just before the slot was handed over is handled after the hand-over, by the card that
        // let the page go: an error it would fail for, a grid answer and a size it would record by config, which the
        // card that took the page (the same config) would take as its own.
        val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)
        val first = shownCard(grid = slot)
        val id = first.islandSlotId!!
        val oldBridge = slotHandler(id)
        val island = first.handOff()
        assertNotNull(island)
        oldBridge.onMessage(cardError(), noReply)
        oldBridge.onMessage(JSONObject().put("type", "gridOptions").put("options", JSONObject().put("columns", 3).put("rows", 1)), noReply)
        oldBridge.onMessage(JSONObject().put("type", "cardSize").put("size", 9), noReply)
        oldBridge.onMessage(JSONObject().put("type", "cardBroken").put("member", "someNewMember"), noReply)
        val next = card(adopted = island, grid = slot)
        val answers = ArrayList<JSONObject>()
        next.onGridOptions = { answers += it }
        activity.setContentView(next)
        idle()
        assertNull("the card that let the page go doesn't fail", first.failure)
        assertNull("nor does the card that took it", next.failure)
        assertFalse(ErrorCardView.TITLE in texts(next))
        assertTrue("no grid answer reached the card that took the page: $answers", answers.isEmpty())
        assertNull("no grid answer recorded for the config", IslandCardSizes.gridOptions(config.raw))
        assertNull("no size recorded for the config", IslandCardSizes.size(config.raw))
        assertFalse(pages.single().closed)
    }

    @Test
    fun aWaitingErrorCardFillsItsSlot() {
        // A custom card that isn't installed in a tall slot (#4237): red from top to bottom, not only behind the title.
        val c = shownCard(grid = IslandGrid(376f, rowSize = 6.0, columns = 12))
        c.handleIslandMessage(waitingError(), noReply)
        idle()
        c.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(376, View.MeasureSpec.EXACTLY))
        c.layout(0, 0, 480, 376)
        val error = c.getChildAt(c.childCount - 1) as ViewGroup
        assertEquals(376, error.height)
        assertNotNull("the wash", error.foreground)
        val header = error.getChildAt(0)
        assertEquals("the title's row at the top", 0, header.top)
        assertTrue("as tall as its title: ${header.height}", header.height < 100)
        // `border-width: 0`, until the script arrives and the card's own surface is back.
        val surface = c.background as HaCardDrawable
        assertTrue("no border round the error card", surface.borderHidden)
        c.handleIslandMessage(cardDefined(), noReply)
        idle()
        assertFalse("the card's border is back", surface.borderHidden)
    }

    @Test
    fun aWaitingErrorCardsSizeIsntRecordedAsTheCards() {
        // HA's error card while the script may still come is 6 x 1 in a sections grid, but that's not the card's size:
        // recorded by config, the card's next build would start in that slot.
        val slot = IslandGrid(504f, rowSize = 8.0, columns = 12)
        val c = shownCard(grid = slot)
        val answers = ArrayList<JSONObject>()
        c.onGridOptions = { answers += it }
        c.handleIslandMessage(waitingError(), noReply)
        idle()
        assertEquals("the slot takes the error card's size", 1, answers.size)
        assertNull("but it isn't recorded for the config", IslandCardSizes.gridOptions(config.raw))
        // A permanent error is the card's size from now on, as before.
        val d = shownCard(grid = slot)
        d.handleIslandMessage(cardError(), noReply)
        idle()
        assertNotNull(IslandCardSizes.gridOptions(config.raw))
    }
}
