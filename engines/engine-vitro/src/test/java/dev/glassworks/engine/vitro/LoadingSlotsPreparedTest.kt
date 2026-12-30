/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.beginInitialRead
import dev.glassworks.engine.vitro.ui.dropView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A page made while the panel rests never waits in a slot. One that opens starts its own half second. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingSlotsPreparedTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
    private val store = EntityStore()
    private val page = VitroView(activity, store, 0xff111111.toInt())
    private val room = "light.room"
    private val level = "sensor.level"
    private var onShell: (() -> Unit)? = null

    private fun tile(id: String) = """{"type":"tile","entity":"$id"}"""

    /** Nine cards in one step: too many for idle time, so they're made as the page opens. */
    private val stack = """{"type":"vertical-stack","cards":[${List(9) { tile(level) }.joinToString()}]}"""

    private fun january() = testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") })
    private fun put(id: String, state: String) = store.putLocal(EntityState(id, state, emptyMap()))
    private fun idle(ms: Long = 0) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun layout() {
        page.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 400, 800)
    }

    private fun start(cards: String = "${tile(room)},${tile(level)}") {
        page.useTestSession(january())
        page.resourcesList = emptyList()
        page.holdFirstBuildForStatesMs = 1_000
        page.idlePreparer.runWarmup = { it() }
        page.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false) }
        page.idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView" && index == 1) onShell?.invoke() }
        activity.setContentView(page, FrameLayout.LayoutParams(400, 800))
        layout()
        val home = """{"path":"home","cards":[{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/room"}}]}"""
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$home,{"path":"room","cards":[$cards]}]}""")), "home")
        idle()
    }

    /** Opens the room before [room]'s state is there, waits past the half second, and leaves it to be let go. */
    private fun visitedTooEarly() {
        page.navigateToView("room")
        idle()
        assertNotNull(tiles(room).single().loadingSlot)
        idle(700)
        page.navigateToView("home")
        page.dropView(1, keepIslands = false)
        assertNull(page.viewCache[1])
        put(room, "on")
    }

    private fun prepare() {
        idle(6_000)
        assertTrue("prepared", 1 in page.viewCache.preparedViews && 1 !in page.viewCache.unfinished)
    }

    private fun tiles(id: String, root: View? = page.viewCache[1]): List<TileCardView> {
        if (root is TileCardView && root.config.entity == id) return listOf(root)
        val group = root as? ViewGroup ?: return emptyList()
        return (0 until group.childCount).flatMap { tiles(id, group.getChildAt(it)) }
    }

    private fun waiting() = (tiles(room) + tiles(level)).filter { it.loadingSlot != null }
    private fun timed() = page.scheduler.loading.waits.values.any { page.mainHandler.hasCallbacks(it.reveal) }

    private fun pixels(card: View): Set<Int> {
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bitmap))
        val data = IntArray(card.width * card.height)
        bitmap.getPixels(data, 0, card.width, 0, 0, card.width, card.height)
        return data.toSet()
    }

    @After fun close() = page.closeIslands()

    @Test fun aPageMadeWhileIdleHasNoSlotEvenAfterAnEarlierWait() {
        put(level, "12")
        start()
        visitedTooEarly()
        // The state goes between the page's frame and its cards.
        onShell = {
            onShell = null
            store.forget(setOf(room))
        }
        idle(2_300)
        val made = tiles(room).single()
        assertTrue(1 in page.viewCache.preparedViews)
        assertNull(made.loadingSlot)
        assertFalse(timed())
        put(room, "off")
        prepare()
        page.navigateToView("room")
        idle(700)
        assertEquals("Off", tiles(room).single().stateView.text.toString())
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
    }

    @Test fun aReadAsThePageOpensGetsItsOwnHalfSecond() {
        put(level, "12")
        start()
        visitedTooEarly()
        prepare()
        page.darkMode = false
        prepare()
        val card = tiles(room).single()
        page.navigateToView("room")
        assertSame("the prepared card opens", card, tiles(room).single())
        val done = card.beginInitialRead(card.config)
        assertNotNull(card.loadingSlot)
        idle(400)
        layout()
        assertEquals("nothing before the half second", setOf(0), pixels(card))
        idle(150)
        assertTrue(0xffe6e6e6.toInt() in pixels(card))
        done()
        assertNull(card.loadingSlot)
        assertFalse(timed())
    }

    @Test fun aHiddenPageCannotStartAWait() {
        put(level, "12")
        put(room, "on")
        start()
        prepare()
        val card = tiles(room).single()
        card.beginInitialRead(card.config)
        assertNull(card.loadingSlot)
        assertFalse(timed())
        page.navigateToView("room")
        assertSame(card, tiles(room).single())
        val done = card.beginInitialRead(card.config)
        assertNotNull("it may still wait once it's open", card.loadingSlot)
        done()
        assertNull(card.loadingSlot)
    }

    @Test fun cardsMadeAsAPreparedPageOpensDoNotWaitForStatesThatAreThere() {
        put(level, "12")
        start("${tile(room)},$stack")
        visitedTooEarly()
        prepare()
        val ahead = tiles(room).single()
        assertTrue("the stack waits for the page to open", tiles(level).isEmpty())
        page.navigateToView("room")
        idle(300)
        assertSame(ahead, tiles(room).single())
        assertEquals(9, tiles(level).size)
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
    }

    @Test fun aPartlyPreparedPageWhoseStateWentMissingOpensWithOnlyThatCardWaiting() {
        put(level, "12")
        put(room, "on")
        start("${tile(room)},$stack")
        prepare()
        store.forget(setOf(room))
        page.navigateToView("room")
        idle(300)
        assertEquals(tiles(room), waiting())
        assertEquals(9, tiles(level).size)
        put(room, "off")
        idle()
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
    }

    @Test fun aReadyPageThatHasToBeMadeAgainWaitsOnlyForTheMissingCard() {
        put(level, "12")
        put(room, "on")
        start()
        prepare()
        // A light's controls follow its state, so this page is made again as it opens.
        store.forget(setOf(room))
        page.navigateToView("room")
        idle(300)
        val opened = tiles(room).single()
        assertEquals(listOf(opened), waiting())
        put(room, "off")
        idle(700)
        assertSame("made once", opened, tiles(room).single())
        assertEquals("Off", opened.stateView.text.toString())
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
    }

    @Test fun aReadyPageWhoseStateWentMissingOpensAsItIsAndTakesTheNextState() {
        put(level, "12")
        put(room, "on")
        start()
        prepare()
        val card = tiles(level).single()
        store.forget(setOf(level))
        page.navigateToView("room")
        idle(700)
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
        put(level, "30")
        idle(700)
        layout()
        assertSame(card, tiles(level).single())
        assertEquals("30", card.stateView.text.toString())
        assertTrue(pixels(card).size > 1)
    }

    @Test fun anotherSessionLeavesNothingBehindOnAPreparedPage() {
        put(level, "12")
        start()
        visitedTooEarly()
        prepare()
        val old = tiles(room).single()
        page.useTestSession(january())
        assertTrue(page.scheduler.loading.waits.isEmpty())
        old.beginInitialRead(old.config)
        assertNull(old.loadingSlot)
        page.navigateToView("room")
        idle(700)
        layout()
        assertTrue(waiting().isEmpty())
        assertFalse(timed())
        assertTrue(pixels(tiles(room).single()).size > 1)
    }
}
