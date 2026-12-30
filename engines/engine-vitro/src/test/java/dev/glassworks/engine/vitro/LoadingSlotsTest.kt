/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.beginInitialRead
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingSlotsTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val store = EntityStore()
    private val page by lazy { VitroView(activity, store, 0xff111111.toInt()) }
    private var connection: ((Boolean) -> Unit)? = null
    private val room = "light.room"
    private val level = "sensor.level"
    private val tiles = """[{"type":"tile","entity":"light.room"},{"type":"tile","entity":"sensor.level"}]"""
    private val root by lazy { FrameLayout(activity).also { activity.setContentView(it) } }
    private fun advance(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private var started = 0L
    private fun sinceStart(ms: Long) = advance(started + ms - SystemClock.uptimeMillis())
    private fun draw() {
        advance()
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 400, 800)
    }

    private fun start(
        version: String = "2027.1.0",
        view: String = """{"cards":$tiles}""",
        hass: JSONObject = JSONObject().put("version", version),
    ) {
        page.useTestSession(testSession(store = store, haConfig = { hass },
            watchConnection = { watcher -> connection = watcher; ({ connection = null }) }))
        page.holdFirstBuildForStatesMs = 1000
        val config = LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}"""))
        root.addView(page)
        started = SystemClock.uptimeMillis()
        page.setDashboard(config, null)
        draw()
    }

    private fun tile(id: String): TileCardView {
        fun find(v: View): TileCardView? {
            if (v is TileCardView && v.config.entity == id) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return requireNotNull(find(page)) { "missing tile $id while waiting for states" }
    }

    private fun put(id: String, state: String) = store.putLocal(EntityState(id, state, emptyMap()))
    @After fun close() {
        ShadowChoreographer.reset()
        page.closeIslands()
    }

    @Test fun oneSlowTileDoesNotHoldItsSiblingOrMoveItWhenItArrives() {
        put(level, "12")
        start()
        val slow = tile(room)
        val ready = tile(level)
        val before = listOf(slow.width, slow.height, ready.top, ready.height)
        assertTrue(slow.height > 0)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, slow.importantForAccessibility)
        assertFalse(slow.isFocusable)
        assertFalse(slow.performClick())
        assertFalse(slow.performLongClick())
        assertTrue(ready.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        advance(600)
        put(room, "on")
        draw()
        assertSame(ready, tile(level))
        assertSame(slow, tile(room))
        assertEquals(before, listOf(slow.width, slow.height, ready.top, ready.height))
        assertTrue(slow.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
    }

    @Test fun theReleaseFromSignInIsEnoughBeforeTheConfigArrives() {
        put(level, "12")
        start(hass = HaRelease.KnownRelease("2027.1.0", JSONObject()))
        assertTrue(tile(room).loadingSlot != null)
        assertTrue(tile(level).loadingSlot == null)
    }

    private fun pixels(tile: View): Set<Int> {
        val bitmap = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888)
        tile.draw(Canvas(bitmap))
        val data = IntArray(tile.width * tile.height)
        bitmap.getPixels(data, 0, tile.width, 0, 0, tile.width, tile.height)
        return data.toSet()
    }

    @Test fun paintOnlyAfterHalfASecondAndNeverOverAnAnswer() {
        page.darkMode = false
        start()
        val slow = tile(room)
        val quick = tile(level)
        sinceStart(499)
        assertEquals(setOf(0), pixels(slow))
        put(level, "12")
        draw()
        assertTrue(quick.loadingSlot == null)
        sinceStart(500)
        assertTrue(0xffe6e6e6.toInt() in pixels(slow))
        assertTrue(quick.loadingSlot == null)
        put(room, "off")
        draw()
        store.resetSnapshot()
        advance(700)
        assertSame(slow, tile(room))
        assertTrue(slow.loadingSlot == null)
    }

    @Test fun theFirstStateShowsAtOnceAndOnlyLaterOnesFade() {
        put(level, "12")
        start()
        val card = tile(room)
        // Real 16 ms frames, so a fade can be caught halfway.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        fun frames(state: String): Pair<Set<Int>, Set<Int>> {
            put(room, state)
            advance(64)
            draw()
            val first = pixels(card)
            advance(400)
            return first to pixels(card)
        }
        val (arrived, settled) = frames("on")
        assertTrue(card.loadingSlot == null)
        assertEquals("nobody saw the card without its state", settled, arrived)
        val (changed, faded) = frames("off")
        assertTrue("a change someone can watch still fades", changed != faded)
    }

    @Test fun darkSectionsKeepTheirGridRows() {
        page.darkMode = true
        start(view = """{"type":"sections","sections":[{"type":"grid","cards":$tiles}]}""")
        advance(500)
        val slow = tile(room)
        val before = listOf(slow.width, slow.height, tile(level).left, tile(level).top)
        assertTrue(0xff202020.toInt() in pixels(slow))
        put(room, "on")
        draw()
        assertEquals(before, listOf(slow.width, slow.height, tile(level).left, tile(level).top))
    }

    @Test fun oneAnnouncementForTheViewAndNoFocusOnEitherCard() {
        val manager = shadowOf(activity.getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        fun announcements() = manager.sentAccessibilityEvents.filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        start()
        sinceStart(499)
        assertTrue(announcements().isEmpty())
        sinceStart(500)
        assertEquals(1, announcements().size)
        assertTrue(announcements().single().text.joinToString("").isNotBlank())
        assertFalse(tile(room).requestFocus())
        assertFalse(tile(level).requestFocus())
        put(room, "on")
        draw()
        advance(700)
        assertEquals(1, announcements().size)
    }

    @Test fun noLateAnnouncementAfterLeaving() {
        val manager = shadowOf(activity.getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        start()
        advance(300)
        root.removeView(page)
        advance(500)
        assertTrue(manager.sentAccessibilityEvents.none { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT })
    }

    @Test fun anUnmeasuredButtonIsBlankAndASignInDropsItsMeasurement() {
        page.darkMode = false
        val view = """{"cards":[{"type":"button","name":"Room","entity":"light.room"}]}"""
        fun button(v: View = page): View? {
            if (v is dev.glassworks.engine.vitro.cards.ButtonCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) button(v.getChildAt(i))?.let { return it }
            return null
        }
        fun visitAgain() {
            store.forget(setOf(room))
            page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
            draw()
            advance(600)
        }
        start(view = view)
        advance(600)
        assertEquals(setOf(0), pixels(requireNotNull(button())))
        put(room, "on")
        draw()
        visitAgain()
        assertTrue(0xffe6e6e6.toInt() in pixels(requireNotNull(button())))
        page.useTestSession(haConfig = { JSONObject().put("version", "2027.1.0") })
        visitAgain()
        assertEquals(setOf(0), pixels(requireNotNull(button())))
    }

    @Test fun aPictureKeepsItsBackground() {
        start(view = """{"background":"linear-gradient(#ffeedd,#baadcc)","cards":$tiles}""")
        advance(600)
        assertEquals(setOf(0), pixels(tile(room)))
    }

    @Test fun glassKeepsItsBackground() {
        val theme = JSONObject().put("ha-card-background", "rgba(255,255,255,0.25)")
        page.setThemes(ThemeCatalog.parse(JSONObject().put("default_theme", "Glass")
            .put("default_dark_theme", "Glass").put("themes", JSONObject().put("Glass", theme))))
        start()
        advance(600)
        assertEquals(setOf(0), pixels(tile(room)))
    }

    @Test fun anAnswerWithoutAReadingAlsoEndsTheWait() {
        start()
        store.markSnapshot(setOf(room))
        store.recordFailure(setOf(level), null)!!.invoke()
        draw()
        assertTrue(tile(room).loadingSlot == null)
        assertTrue(tile(level).loadingSlot == null)
        assertTrue(store.isMissing(room))
        assertFalse(store.isMissing(level))
    }

    private fun reading(): Pair<TileCardView, () -> Unit> {
        put(level, "45")
        start()
        val card = tile(room)
        val done = card.beginInitialRead(card.config)
        put(room, "on")
        draw()
        assertTrue(card.loadingSlot != null)
        assertTrue(tile(level).loadingSlot == null)
        return card to done
    }

    @Test fun theCardCanFinishWithDataAfterItsEntityArrives() {
        val (card, done) = reading()
        advance(550)
        assertTrue(pixels(card).size > 1)
        done()
        assertTrue(card.loadingSlot == null)
        assertTrue(connection == null)
        card.beginInitialRead(card.config)
        assertTrue(card.loadingSlot == null)
    }

    @Test fun anEmptyAnswerBeforeTheEntityStillWaitsForTheEntity() {
        start()
        val card = tile(room)
        val empty = card.beginInitialRead(card.config)
        empty()
        assertTrue(card.loadingSlot != null)
        put(room, "off")
        draw()
        assertTrue(card.loadingSlot == null)
    }

    @Test fun readErrorReleasesEvenIfTheStateWasAlreadyThere() {
        put(room, "off")
        put(level, "15")
        start()
        val original = tile(room)
        // A new card starting a read from its constructor, with a settled dashboard.
        val card = TileCardView(original.surfaceContext, original.config)
        val failed = card.beginInitialRead(card.config)
        root.addView(card)
        draw()
        assertTrue(card.loadingSlot != null)
        failed()
        assertTrue(card.loadingSlot == null)
        pixels(original)
        original.beginInitialRead(original.config)
        assertTrue(original.loadingSlot == null)
    }

    @Test fun disconnectReleasesAndReconnectCannotRestartTheWait() {
        val (card, done) = reading()
        requireNotNull(connection)(false)
        advance()
        assertTrue(card.loadingSlot == null)
        assertTrue(connection == null)
        done()
        card.beginInitialRead(card.config)
        assertTrue(card.loadingSlot == null)
    }

    @Test fun detachReleasesAndAStaleReplyCannotRestartTheWait() {
        val (card, done) = reading()
        root.removeView(page)
        assertTrue(card.loadingSlot == null)
        assertTrue(connection == null)
        root.addView(page)
        done()
        assertTrue(card.loadingSlot == null)
    }

    @Test fun overlappingReadsShareTheFirstDeadline() {
        val (card, old) = reading()
        advance(6000)
        card.beginInitialRead(card.config)
        old()
        assertTrue(card.loadingSlot != null)
        advance(4000)
        assertTrue(card.loadingSlot == null)
        assertTrue(connection == null)
    }

    @Test fun theNewestAnswerWinsEvenWhenTheOlderOneComesLast() {
        val (card, old) = reading()
        val latest = card.beginInitialRead(card.config)
        latest()
        assertTrue(card.loadingSlot == null)
        old()
        assertTrue(card.loadingSlot == null)
    }

    @Test fun aReadCanFinishInTheViewCache() {
        put(level, "22")
        start(view = """{"path":"living","cards":$tiles},{"path":"other","cards":[{"type":"tile","entity":"sensor.level"}]}""")
        val firstTree = requireNotNull(page.viewCache[0])
        val card = tile(room)
        val done = card.beginInitialRead(card.config)
        put(room, "on")
        draw()
        assertTrue(card.loadingSlot != null)
        page.navigateToView("other")
        draw()
        assertSame(firstTree, page.viewCache[0])
        done()
        page.navigateToView("living")
        draw()
        assertSame(firstTree, page.viewCache[0])
        assertSame(card, tile(room))
        assertTrue(card.loadingSlot == null)
        assertTrue(pixels(card).size > 1)
        assertTrue(connection == null)
    }

    private fun checkStopped(stop: () -> Unit) {
        put(room, "off")
        put(level, "20")
        start()
        val original = tile(room)
        val card = TileCardView(original.surfaceContext, original.config)
        card.isFocusable = true
        val accessibility = card.importantForAccessibility
        val descendants = card.descendantFocusability
        val done = card.beginInitialRead(card.config)
        root.addView(card)
        draw()
        val timer = requireNotNull(card.loadingSlot?.read?.limit)
        val handler = card.surfaceContext.main
        assertTrue(handler.hasCallbacks(timer))
        assertFalse(card.isFocusable)
        assertTrue(connection != null)
        stop()
        assertTrue(card.isAttachedToWindow)
        assertFalse(handler.hasCallbacks(timer))
        assertTrue(connection == null)
        assertTrue(card.loadingSlot == null)
        assertTrue(card.isFocusable)
        assertEquals(descendants, card.descendantFocusability)
        assertEquals(accessibility, card.importantForAccessibility)
        done()
        assertTrue(card.loadingSlot == null)
    }

    @Test fun stoppingTheViewWaitRestoresTheCardEvenBeforeDetach() {
        checkStopped { page.scheduler.forgetWaits() }
    }

    @Test fun swappingSessionsReleasesTheOldReadImmediately() {
        checkStopped { page.useTestSession(haConfig = { JSONObject().put("version", "2027.1.0") }) }
    }

    private fun assertOpen(card: TileCardView) {
        assertTrue(card.loadingSlot == null)
        assertTrue(card.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        assertTrue(card.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS)
    }

    @Test fun aCardThatFailsWhileItWaitsShowsItsErrorToEveryone() {
        put(level, "12")
        start()
        advance(600)
        val card = tile(room)
        assertTrue(card.loadingSlot != null)
        card.fail("test", IllegalStateException("made up"))
        draw()
        assertOpen(card)
        assertTrue(pixels(card).size > 1)
    }

    @Test fun aCardThatFailedAsItWasMadeGetsNoSlot() {
        put(level, "12")
        start()
        val original = tile(room)
        val card = TileCardView(original.surfaceContext, original.config)
        card.fail("test", IllegalStateException("made up"))
        page.scheduler.loading.bind(0, card.config, card)
        assertOpen(card)
        card.beginInitialRead(card.config)
        assertOpen(card)
    }

    @Test fun stoppingTheWaitNeverLeavesABlankCard() {
        put(level, "12")
        start()
        advance(300)
        val shown = tile(room)
        val later = TileCardView(shown.surfaceContext, shown.config)
        page.scheduler.loading.bind(0, later.config, later)
        assertTrue(shown.loadingSlot != null && later.loadingSlot != null)
        page.scheduler.forgetWaits()
        assertOpen(shown)
        assertTrue(pixels(shown).size > 1)
        root.addView(later)
        assertOpen(later)
    }

    @Test fun aCardWithAMarginOfItsOwnWaitsLikeAnyOther() {
        put(level, "12")
        start(view = """{"cards":[{"type":"tile","entity":"light.room","card_mod":{"style":"ha-card { margin: 8px; }"}},{"type":"tile","entity":"sensor.level"}]}""")
        val card = tile(room)
        assertTrue(card.loadingSlot != null)
        assertFalse(card.performClick())
        put(room, "on")
        draw()
        assertOpen(card)
    }

    @Test fun aWaitingPageSaysSoWhenItIsOpenedAgain() {
        val manager = shadowOf(activity.getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        fun announced() = manager.sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        fun frame() {
            draw()
            root.draw(Canvas(Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)))
        }
        put(level, "22")
        start(view = """{"path":"living","cards":$tiles},{"path":"other","cards":[{"type":"tile","entity":"sensor.level"}]}""")
        advance(300)
        page.navigateToView("other")
        frame()
        advance(700)
        frame()
        assertEquals("not while another page is open", 0, announced())
        page.navigateToView("living")
        frame()
        frame()
        assertEquals(1, announced())
    }

    @Test fun olderReleasesKeepTheOriginalWait() {
        put(level, "12")
        start("2026.12.0")
        advance(600)
        assertTrue(page.viewCache.isEmpty())
        put(room, "on")
        draw()
        assertTrue(tile(level).height > 0)
    }
}
