/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.BarCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * On a masonry page prepared in part, a card that's ready before the ones above it leaves the layout until they're in.
 * What it stopped meanwhile goes on then: it looks as on a page that was built as it opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w290dp-h600dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardsBehindGapTest {
    private val start = Instant.parse("2026-12-30T12:20:07Z").toEpochMilli()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()

    private val scale = AnimatorScale.reader

    @After fun done() {
        VitroClock.reset()
        AnimatorScale.reader = scale
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private inner class Page(private val type: String, card: String, prepare: Boolean = true, last: String? = null) {
        private val store = EntityStore()
        private val frames = ArrayDeque<Runnable>()
        private var clock = 0L
        val owner = VitroView(activity, store, Color.BLACK)
        val card: CardSurface get() = ParityViews.all(owner).filterIsInstance<CardSurface>().single { it.cardType == type }

        init {
            VitroClock.freeze(start)
            putStates()
            owner.useTestSession(testSession(store = store, now = VitroClock::now, haConfig = { JSONObject("""{"version":"2026.12.4","latitude":52,"longitude":5,"elevation":0,"time_zone":"UTC"}""") }))
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, !prepare) }
            owner.scheduler.sliceClock = { clock += 20L; clock }
            owner.scheduler.postSlice = { task, _ -> frames.addLast(task); { frames.remove(task); Unit } }
            activity.setContentView(owner, FrameLayout.LayoutParams(290, 600))
            layout()
            val graphs = (1..8).joinToString { """{"type":"history-graph","entities":["sensor.a$it"]}""" }
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[]},{"path":"room","cards":[$graphs,$card${last?.let { ",$it" }.orEmpty()}]}]}""")), "home")
            drain()
            repeat(4) { idle(3_000); drain() }
            assertEquals("$type prepared", prepare, owner.viewCache.preparedNative[1]?.partial != null)
            owner.navigateToView("room")
            layout()
            if (prepare) assertFalse("$type is behind the graphs", this.card.isShown)
        }

        /** Playing since the page opened, and a timer of an hour. */
        fun putStates(volume: Double = 0.4, lock: String = "locked", load: Int = 30) {
            val at = Instant.ofEpochMilli(start)
            store.putLocal(EntityState("lock.front", lock, emptyMap()))
            store.putLocal(EntityState("sensor.load", "$load", emptyMap()))
            store.putLocal(EntityState("timer.tea", "active", mapOf("friendly_name" to "Tea", "duration" to "1:00:00", "remaining" to "1:00:00", "finishes_at" to at.plusSeconds(3_600).toString())))
            store.putLocal(EntityState("weather.home", "cloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 0)))
            store.putLocal(EntityState("sun.sun", "above_horizon", mapOf("elevation" to 10)))
            store.putLocal(EntityState("media_player.den", "playing", mapOf(
                "friendly_name" to "Den", "media_title" to "Song", "media_duration" to 3_600, "media_position" to 60,
                "media_position_updated_at" to at.toString(), "volume_level" to volume, "supported_features" to 0)))
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(290, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, 290, 600)
        }

        /** One frame's work. False when there's none left. */
        fun step(): Boolean {
            (frames.removeFirstOrNull() ?: return false).run()
            layout()
            return true
        }

        fun drain() { while (step()) Unit }

        /** All cards are in, and this one, the last, is on screen. */
        fun finish() {
            drain()
            assertTrue("$type is back", card.isShown)
            owner.currentScroll()!!.scrollTo(0, 100_000)
            layout()
            idle(100)
        }
    }

    private fun look(card: View): List<Int> {
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bitmap))
        return IntArray(card.width * card.height).also { bitmap.getPixels(it, 0, card.width, 0, 0, card.width, card.height) }.asList()
    }

    /** Twenty minutes pass, and the timers with them. */
    private fun later(minutes: Long = 20) {
        VitroClock.freeze(start + minutes * 60_000)
        idle(90_000)
    }

    /** The same card on a page built as it opens and behind a gap for [gap] ms, with [meanwhile] while it's in there. */
    private fun goesOn(type: String, card: String, gap: Long = 70_000, meanwhile: Page.() -> Unit = {}) {
        val plain = Page(type, card, prepare = false).apply { finish(); meanwhile() }
        plain.layout()
        val before = look(plain.card)
        later()
        plain.layout()
        val expected = look(plain.card)
        assertFalse("$type changes as time goes by", before == expected)
        val page = Page(type, card)
        idle(gap)
        page.meanwhile()
        idle(1_000)
        page.finish()
        later()
        page.layout()
        assertTrue("$type goes on", expected == look(page.card))
    }

    /** What a change starts, while the card is behind the gap or on a page built as it opens, [runs] once it's shown. */
    private fun moves(type: String, card: String, change: Page.() -> Unit, runs: (CardSurface) -> Boolean) {
        AnimatorScale.reader = { 1f }
        for (prepare in listOf(false, true)) {
            val page = Page(type, card, prepare)
            if (!prepare) page.finish()
            assertFalse("$type rests", runs(page.card))
            page.change()
            idle(100)
            page.finish()
            assertTrue("$type moves, behind the gap: $prepare", runs(page.card))
        }
    }

    private val floorplan = """{"type":"picture-elements","image":"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='200' height='100'/%3E","elements":[{"type":"state-badge","entity":"timer.tea","style":{"left":"50%","top":"50%"}}]}"""

    @Test fun clock() = goesOn("clock", """{"type":"clock"}""")
    @Test fun clockWithSeconds() = goesOn("clock", """{"type":"clock","show_seconds":true}""")
    @Test fun analogClock() = goesOn("clock", """{"type":"clock","clock_style":"analog"}""")
    @Test fun analogClockWithSeconds() = goesOn("clock", """{"type":"clock","clock_style":"analog","show_seconds":true,"seconds_motion":"tick"}""")
    @Test fun clockWeather() = goesOn("custom:clock-weather-card", """{"type":"custom:clock-weather-card","entity":"weather.home","sections":{"header":{"animated_icons":false}}}""")
    @Test fun timerBadge() = goesOn("picture-elements", floorplan)

    /** It can turn out to be a web card, so it's made as its page opens, never ahead (#5429), and moves nothing that's in already. */
    @Test fun horizonIsMadeAsItsPageOpens() {
        val json = """{"type":"custom:horizon-card"}"""
        val plain = Page("custom:horizon-card", json, prepare = false).apply { finish() }
        val before = look(plain.card)
        later()
        plain.layout()
        val expected = look(plain.card)
        assertFalse("it changes as time goes by", before == expected)
        val page = Page("clock", """{"type":"clock"}""", last = json)
        fun cards() = ParityViews.all(page.owner).filterIsInstance<CardSurface>()
        fun horizon() = cards().singleOrNull { it.cardType == "custom:horizon-card" }
        assertEquals("not made while its page waited", null, horizon())
        val places = HashMap<CardSurface, Int>()
        var steps = 0
        while (page.step()) {
            steps++
            for (c in cards()) if (c.isShown) {
                val top = IntArray(2).also(c::getLocationInWindow)[1]
                assertEquals("${c.cardType} stays where it is", places.getOrPut(c) { top }, top)
            }
        }
        assertTrue("cards came in over $steps steps", steps > 0 && places.size > 1)
        val made = requireNotNull(horizon()) { "made once its page is open" }
        assertTrue("it's on the page", made.isShown)
        later()
        page.layout()
        assertTrue("it goes on", expected == look(made))
    }

    /** Its position goes on in the gap too, but a change of its player in there asks whether it's shown. */
    @Test fun miniMediaPlayer() = goesOn("custom:mini-media-player", """{"type":"custom:mini-media-player","entity":"media_player.den"}""") { putStates(volume = 0.6) }

    @Test fun tilePulse() = moves("tile", """{"type":"tile","entity":"lock.front"}""", { putStates(lock = "jammed") }) { (it as TileCardView).isPulseRunning }
    @Test fun alertPulse() = moves("alert", """{"type":"alert","entity":"lock.front","alert_color":"red","pulse":true}""", { putStates(lock = "unlocked") }) {
        AlertCardView::class.java.getDeclaredField("pulse").apply { isAccessible = true }.get(it) != null
    }
    @Test fun barAnimation() = moves("custom:bar-card", """{"type":"custom:bar-card","entity":"sensor.load","animation":{"state":"on","speed":4}}""", { putStates(load = 50) }) { (it as BarCardView).animTicking }

    /** The gap fills while the screen is off: the card is back in its column, and goes on only with its page. */
    @Test fun aCoveredPagesCardWaits() {
        val page = Page("clock", """{"type":"clock"}""")
        idle(70_000)
        page.owner.activityShown = false
        page.finish()
        assertTrue("it waits", page.card.paused)
        val before = look(page.card)
        later()
        assertTrue("nothing moves", before == look(page.card))
        page.owner.activityShown = true
        page.layout()
        assertFalse("it goes on", before == look(page.card))
    }

    /** A page left before its cards are in, and one that's gone: nothing in there goes on. */
    @Test fun aCardNobodySeesDoesNotGoOn() {
        val cards = mapOf(
            "clock" to """{"type":"clock"}""",
            "custom:clock-weather-card" to """{"type":"custom:clock-weather-card","entity":"weather.home","sections":{"header":{"animated_icons":false}}}""",
            "picture-elements" to floorplan, "custom:mini-media-player" to """{"type":"custom:mini-media-player","entity":"media_player.den"}""",
        )
        for ((type, json) in cards) for (gone in listOf(false, true)) for (filled in listOf(false, true)) {
            val page = Page(type, json)
            val card = page.card
            if (filled) page.finish()
            if (gone) page.owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[]}]}""")), "home")
            else page.owner.navigateToView("home")
            page.layout()
            page.drain()
            idle(1_000)
            assertFalse("$type, gone $gone, filled $filled: off the screen", card.isShown)
            val before = look(card)
            later()
            assertTrue("$type, gone $gone, filled $filled: nothing moves", before == look(card))
        }
    }
}
