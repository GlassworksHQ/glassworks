/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.addPeriodicCheck
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.removePeriodicCheck
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.scheduleTick
import org.json.JSONArray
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Card code a card's views run from callbacks of their own (a `postDelayed` tick, a `postOnAnimation` frame, an
 * animator's update, the view's minute re-checks) never reaches the main looper: Android calls those outside every
 * guard, so a throw there would end the app. Each kind here throws, and the card shows HA's error card instead (or, with
 * no card to show it, the throw is logged and dropped). Also: button-card's endless animations wait while its card does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp") // the size [drawAll] measures at
class GuardedCardCallbacksTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val contained = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String?, Throwable>>()

    /** The user HA says is signed in; throws while [userThrows] (a hook the card's own code reads). */
    private var userThrows = false
    private var userReads = 0

    @Before fun listen() {
        VitroFailures.resetForTest()
        VitroFailures.listener = { where, type, t -> contained += Triple(where, type, t) }
    }

    @After fun stopListening() {
        VitroFailures.listener = null
    }

    /**
     * What [a] goes through from here (`pause`, `resume`, `cancel`, `end`). Robolectric plays an `INFINITE` animator
     * twice and ends it ([org.robolectric.shadows.ShadowValueAnimator] caps the count), and idling the looper runs a
     * started animator's frames, the clock with them, to that end: an animator left running when it should wait has
     * ended by the next look, and one that waits draws no frames. So the tests start it again where they need it running,
     * and read what happened to it from these events.
     */
    private fun events(a: ValueAnimator): List<String> {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        a.addPauseListener(object : android.animation.Animator.AnimatorPauseListener {
            override fun onAnimationPause(animation: android.animation.Animator) { seen += "pause" }
            override fun onAnimationResume(animation: android.animation.Animator) { seen += "resume" }
        })
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) { seen += "cancel" }
            override fun onAnimationEnd(animation: android.animation.Animator) { seen += "end" }
        })
        return seen
    }

    /** Attributes that throw on any read once [armed]: a state the card's render can't take. */
    private class ThrowingAttrs(private val base: Map<String, Any?>) : AbstractMap<String, Any?>() {
        var armed = false
        private fun check() { if (armed) throw IllegalStateException("a state the render can't take") }
        override val entries: Set<Map.Entry<String, Any?>> get() { check(); return base.entries }
        override fun get(key: String): Any? { check(); return base[key] }
        override fun containsKey(key: String): Boolean { check(); return base.containsKey(key) }
    }

    private fun view(views: JSONArray, testCards: ((dev.glassworks.engine.vitro.model.CardConfig, VitroCardContext) -> View?)? = null): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, cb -> cb("x"); {} },
            haUser = {
                userReads++
                if (userThrows) throw IllegalStateException("the user can't be read")
                JSONObject().put("id", "u1").put("is_admin", true)
            },
        )
        vv.testCards = testCards
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", views)), null)
        activity.setContentView(vv)
        drawAll(vv)
        return vv
    }

    private fun oneView(vararg cards: JSONObject): VitroView =
        view(JSONArray().put(JSONObject().put("title", "A").put("path", "a").put("cards", JSONArray().apply { cards.forEach { put(it) } })))

    private fun drawAll(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    /** Runs the main looper [seconds] ahead: whatever escapes a callback comes back here. */
    private fun runFor(seconds: Long): Throwable? = runCatching { ShadowLooper.idleMainLooper(seconds, TimeUnit.SECONDS) }.exceptionOrNull()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private inline fun <reified T : View> find(v: View): T = all(v).filterIsInstance<T>().single()

    private fun surfaceIn(card: View): CardSurface = all(card).filterIsInstance<CardSurface>().first()

    private fun animator(card: CustomButtonCardView, field: String): ValueAnimator? =
        CustomButtonCardView::class.java.getDeclaredField(field).apply { isAccessible = true }.get(card) as ValueAnimator?

    // ---- M4: button-card's `show_last_changed` minute tick

    @Test fun aButtonCardThatFailedOnAnUpdateNeverCrashesOnItsMinuteTick() {
        store.putLocal(EntityState("light.x", "on", mapOf("friendly_name" to "Lamp")))
        val vv = oneView(JSONObject().put("type", "custom:button-card").put("entity", "light.x").put("show_last_changed", true))
        val card = find<CustomButtonCardView>(vv)
        val bad = ThrowingAttrs(mapOf("friendly_name" to "Lamp"))
        bad.armed = true
        store.putLocal(EntityState("light.x", "off", bad))
        drawAll(vv)
        assertEquals("the update is contained", listOf("update"), contained.map { it.first })
        assertNotNull(surfaceIn(card).failure)

        // The tick a minute later (and every minute after) renders no more: it ended with the card.
        assertNull("the tick reached the main looper", runFor(61))
        assertNull(runFor(180))
        assertEquals("nothing more ran or failed", listOf("update"), contained.map { it.first })
    }

    @Test fun aButtonCardWhoseRenderFirstThrowsOnItsMinuteTickShowsTheErrorCard() {
        val attrs = ThrowingAttrs(mapOf("friendly_name" to "Lamp"))
        store.putLocal(EntityState("light.x", "on", attrs))
        val vv = oneView(JSONObject().put("type", "custom:button-card").put("entity", "light.x").put("show_last_changed", true))
        val card = find<CustomButtonCardView>(vv)
        assertNull(surfaceIn(card).failure)
        // No new state: only the minute tick renders again, and that render throws.
        attrs.armed = true
        assertNull("the tick reached the main looper", runFor(61))
        assertEquals(listOf("tick" to "custom:button-card"), contained.map { it.first to it.second })
        assertNotNull("the card is HA's error card", surfaceIn(card).failure)
        assertNull(runFor(180))
        assertEquals("the tick stopped with the card", 1, contained.size)
    }

    // ---- The audit: one test per kind of callback

    /** A `postDelayed` timer on a card inside a [ContainedCard] (Mushroom chips' `user`/`time` re-check). */
    @Test fun aContainedCardsTimerThatThrowsShowsItsErrorCard() {
        store.putLocal(EntityState("light.x", "on", mapOf("friendly_name" to "Lamp")))
        val chip = JSONObject().put("type", "conditional")
            .put("conditions", JSONArray().put(JSONObject().put("condition", "user").put("users", JSONArray().put("u1"))))
            .put("chip", JSONObject().put("type", "entity").put("entity", "light.x"))
        val vv = oneView(JSONObject().put("type", "custom:mushroom-chips-card").put("chips", JSONArray().put(chip)))
        val guard = all(vv).filterIsInstance<ContainedCard>().single { it.content is MushroomChipsCardView }
        userThrows = true
        assertNull("the chips' timer reached the main looper", runFor(16))
        assertEquals(listOf("tick" to "custom:mushroom-chips-card"), contained.map { it.first to it.second })
        assertNotNull("the chips card is HA's error card", guard.failure)
        val reads = userReads
        assertNull(runFor(60))
        assertEquals("the timer stopped with the card", reads, userReads)
    }

    /** A card's own `postDelayed`, from a view inside a [CardSurface]. */
    @Test fun aSurfacesViewTimerThatThrowsShowsTheCardsErrorCard() {
        lateinit var surface: CardSurface
        val vv = view(JSONArray().put(JSONObject().put("title", "A").put("cards", JSONArray().put(JSONObject().put("type", BOOM))))) { _, ctx ->
            object : CardSurface(ctx) {}.also { surface = it; it.addView(View(activity)) }
        }
        val child = surface.getChildAt(0)
        child.postDelayed(child.guardedRunnable("tick") { throw IllegalStateException("tick boom") }, 1_000L)
        assertNull(runFor(2))
        assertEquals(listOf("tick"), contained.map { it.first })
        assertNotNull(surface.failure)
        // Nothing of the failed card runs again.
        var ran = false
        assertFalse(surface.runGuarded("tick") { ran = true })
        assertFalse(ran)
        drawAll(vv)
    }

    /** An animator's update ([HaMotion.run], which the cards' transitions use). */
    @Test fun anAnimatorFrameThatThrowsShowsTheCardsErrorCard() {
        lateinit var surface: CardSurface
        view(JSONArray().put(JSONObject().put("title", "A").put("cards", JSONArray().put(JSONObject().put("type", BOOM))))) { _, ctx ->
            object : CardSurface(ctx) {}.also { surface = it }
        }
        assertTrue(surface.isAttachedToWindow)
        HaMotion.run(surface, 200L) { t -> if (t > 0f) throw IllegalStateException("frame boom") }
        assertNull("the frame reached the main looper", runFor(1))
        assertEquals(listOf("frame"), contained.map { it.first }.distinct())
        assertNotNull(surface.failure)
    }

    @Test fun aNewCheckDuringTheMinuteBoundaryDoesNotDelayThePendingTick() =
        assertPendingTick(60_000L, emptyList())

    @Test fun aNewCheckDuringASecondBoundaryDoesNotDelayThePendingTick() =
        assertPendingTick(30_000L, listOf(30))

    @Test fun anOverdueTickRunsOnceAfterTheMainThreadFinishesRegisteringCards() {
        val vv = oneView(JSONObject().put("type", "markdown").put("content", "a"))
        var ticks = 0
        try {
            VitroClock.freeze(59_900L)
            vv.addPeriodicCheck({ ticks++ })
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(500))
            VitroClock.freeze(60_400L)
            assertEquals(0, ticks)
            vv.addPeriodicCheck({})
            ShadowLooper.idleMainLooper()
            assertEquals(1, ticks)
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            assertEquals(1, ticks)
        } finally {
            VitroClock.reset()
        }
    }

    @Test fun removingTheLastCheckAllowsALaterOneToScheduleItsOwnTick() {
        val vv = oneView(JSONObject().put("type", "markdown").put("content", "a"))
        val old: (Boolean) -> Unit = { throw AssertionError("removed check ran") }
        var ticks = 0
        try {
            VitroClock.freeze(59_900L)
            vv.addPeriodicCheck(old)
            vv.removePeriodicCheck(old)
            VitroClock.freeze(60_400L)
            vv.addPeriodicCheck({ ticks++ })
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            assertEquals(0, ticks)
            ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
            assertEquals(1, ticks)
        } finally {
            VitroClock.reset()
        }
    }

    private fun assertPendingTick(offset: Long, existing: List<Int>) {
        val vv = oneView(JSONObject().put("type", "markdown").put("content", "a"))
        val boundary = Calendar.getInstance(HaLocale.timeZone()).apply {
            clear()
            set(2025, Calendar.JANUARY, 14)
        }.timeInMillis + offset
        var ticks = 0
        try {
            VitroClock.freeze(boundary - 100L)
            vv.addPeriodicCheck({ ticks++ }, existing)
            ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
            VitroClock.freeze(boundary + 100L)
            vv.addPeriodicCheck({}, listOf(45))
            ShadowLooper.idleMainLooper(149, TimeUnit.MILLISECONDS)
            assertEquals(0, ticks)
            VitroClock.freeze(boundary + 250L)
            ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
            assertEquals(1, ticks)
        } finally {
            VitroClock.reset()
        }
    }

    /** The view's own minute re-checks of `time` and `user` conditions: one that throws stops neither the rest nor the app. */
    @Test fun aVisibilityRecheckThatThrowsIsDroppedAndTheOthersRun() {
        val vv = oneView(JSONObject().put("type", "markdown").put("content", "a"))
        var ran = 0
        vv.periodicChecks += { throw IllegalStateException("check boom") }
        vv.periodicChecks += { ran++ }
        vv.scheduleTick()
        assertNull("the re-check reached the main looper", runFor(61))
        assertTrue("the other check ran", ran >= 1)
        assertEquals("tick", contained.first().first)
        val before = ran
        assertNull(runFor(61))
        assertTrue("and the tick goes on", ran > before)
    }

    /** A view in no card (More Info's): the throw is logged and dropped. */
    @Test fun aViewInNoCardHasItsThrowLoggedAndDropped() {
        val free = View(activity)
        assertFalse(free.runGuarded("frame") { throw IllegalStateException("free boom") })
        assertEquals(listOf("frame" to null), contained.map { it.first to it.second })
        assertTrue(free.runGuarded("frame") {})
    }

    // ---- m2: button-card's endless animations wait with the card

    @Test fun aButtonCardsEndlessAnimationPausesWhileItsCardWaits() {
        store.putLocal(EntityState("fan.x", "on", mapOf("friendly_name" to "Fan")))
        val btn = JSONObject().put("type", "custom:button-card").put("entity", "fan.x").put("rotate", true)
            .put("styles", JSONObject().put("card", JSONArray().put(JSONObject().put("animation", "blink 2s ease infinite"))))
        val vv = view(JSONArray()
            .put(JSONObject().put("title", "A").put("path", "a").put("cards", JSONArray().put(btn)))
            .put(JSONObject().put("title", "B").put("path", "b").put("cards", JSONArray().put(JSONObject().put("type", "markdown").put("content", "b")))))
        val card = find<CustomButtonCardView>(vv)
        val anims = listOf(animator(card, "iconAnimator")!!, animator(card, "cardAnimator")!!)
        val seen = anims.map(::events)
        // Running on view A (again: Robolectric played them out while the dashboard was built).
        anims.forEach { if (!it.isStarted) it.start() }
        assertTrue(anims.all { it.isRunning && !it.isPaused })

        // Another view in front: the card's view is cached and hidden, and the card waits. Its animations pause, and
        // draw no frames (an animation left running would have played out and ended here).
        vv.navigateToView("b")
        drawAll(vv)
        assertTrue(surfaceIn(card).paused)
        for ((i, a) in anims.withIndex()) {
            assertTrue("paused behind view B: ${seen[i]}", a.isStarted && a.isPaused)
            assertEquals(listOf("pause"), seen[i])
        }

        // Back on view A: the card runs again, and so do they, from where they were.
        vv.navigateToView("a")
        ShadowLooper.idleMainLooper()
        assertFalse(surfaceIn(card).paused)
        for (s in seen) assertEquals(listOf("pause", "resume"), s.take(2))
    }

    @Test fun aButtonCardsAnimationsEndWhenItFails() {
        val attrs = ThrowingAttrs(mapOf("friendly_name" to "Fan"))
        store.putLocal(EntityState("fan.x", "on", attrs))
        val vv = oneView(JSONObject().put("type", "custom:button-card").put("entity", "fan.x").put("rotate", true))
        val card = find<CustomButtonCardView>(vv)
        val icon = animator(card, "iconAnimator")!!
        val seen = events(icon)
        if (!icon.isStarted) icon.start()
        attrs.armed = true
        store.putLocal(EntityState("fan.x", "off", attrs))
        drawAll(vv)
        assertNotNull(surfaceIn(card).failure)
        assertEquals("the error card spins nothing: cancelled with the card", "cancel", seen.firstOrNull())
    }

    private companion object {
        const val BOOM = "custom:boom-card"
    }
}
