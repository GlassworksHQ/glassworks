/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.auth.HaAuth
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.testing.FreshFrames
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Pocket's loading screen with more words than the window has room for: nobody answers a question they can't read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h767dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketLoadingLowWindowTest {
    @get:Rule val freshFrames = FreshFrames()
    private val t = Catalog("pocket")
    private val name = "Glassworks Pocket"
    private var tries = 0
    private lateinit var loading: PocketLoading

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    @After fun tearDown() { ShadowChoreographer.setPaused(false) }

    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun shown() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        loading = PocketLoading(activity, { null }, {})
        activity.setContentView(FrameLayout(activity).apply { addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.connecting("homeassistant.local") // which starts its frames
    }

    private fun texts(v: View = loading): List<TextView> = when (v) {
        is TextView -> listOf(v).filter { it.text.isNotEmpty() }
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private val scroll get() = loading.getChildAt(0) as ScrollView
    private val pictures get() = (1 until loading.childCount).map(loading::getChildAt)

    /** Whether the new network is the home's, in large letters: all of it can be read, and its picture makes way for it. */
    private fun asksWhereThisIs(largeText: Float = 2f): List<TextView> {
        RuntimeEnvironment.setFontScale(largeText)
        shown()
        pass(4_000)
        loading.stuck(t("pocket.reach.new", "home" to "Harbour House"), t("pocket.reach.new.why"), t("pocket.reach.here"), 1L) { tries++ }
        loading.elsewhere(t("pocket.addresses.title"), true)
        pass(1_500)
        return texts().filter { it.isShown && it.alpha > 0.9f }
    }

    private fun allOfItIsThere(shown: List<TextView>) {
        val page = generateSequence(shown[0].parent) { it.parent }.filterIsInstance<ScrollView>().first().getChildAt(0) as ViewGroup
        val at = shown.map { v -> Rect(0, 0, v.width, v.height).also { page.offsetDescendantRectToMyCoords(v, it) } }
        for ((v, r) in shown.zip(at)) assertTrue("${v.text}: $r of ${page.height}", r.top >= 0 && r.bottom <= page.height)
        for ((n, a) in at.withIndex()) for ((m, b) in at.withIndex().drop(n + 1)) assertFalse("${shown[n].text} over ${shown[m].text}", Rect.intersects(a, b))
        for (v in shown) for (i in 0 until v.lineCount) assertEquals("${v.text}: cut", 0, v.layout.getEllipsisCount(i))
    }

    private fun drag(from: Float, to: Float) {
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, loading.width / 2f, y, 0).let { loading.dispatchTouchEvent(it); it.recycle() }
        touch(MotionEvent.ACTION_DOWN, from)
        for (i in 1..10) { pass(16); touch(MotionEvent.ACTION_MOVE, from + (to - from) * i / 10) }
        pass(200)
        touch(MotionEvent.ACTION_UP, to)
        pass(500)
    }

    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun aQuestionTooLongForTheWindowScrollsFromItsFirstWord() {
        val shown = asksWhereThisIs()
        assertEquals(listOf(name, "Are you at Harbour House?"), shown.take(2).map { it.text.toString() })
        allOfItIsThere(shown)
        assertEquals("from the top", 0, scroll.scrollY)
        assertTrue("the picture makes way", pictures.all { it.alpha == 0f || it.visibility != View.VISIBLE })
        val yes = shown.single { it.text.toString() == "I'm home here" }
        assertTrue("its button is further down", yes.bottom > loading.height)
        drag(loading.height * 0.9f, loading.height * 0.1f)
        drag(loading.height * 0.9f, loading.height * 0.1f)
        assertTrue("and can be reached: ${yes.bottom - scroll.scrollY} of ${loading.height}", yes.bottom - scroll.scrollY <= loading.height)
        yes.performClick()
        assertEquals(1, tries)
        loading.hide()
        pass(1_500)
        assertEquals(View.GONE, loading.visibility)
    }

    /** From Android 15 it's drawn under Android's bars: three buttons at the bottom are 48 dp high, and would be over the last one. */
    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun itsFirstWordAndItsLastButtonAreClearOfAndroidsBars() {
        val shown = asksWhereThisIs()
        val dp = loading.resources.displayMetrics.density
        loading.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, (40 * dp).toInt(), 0, (48 * dp).toInt())).build())
        pass(64)
        allOfItIsThere(shown)
        assertTrue("under the status bar: ${shown[0].top}", shown[0].top >= 40 * dp)
        scroll.scrollTo(0, 100_000)
        val last = shown.maxOf { it.bottom } - scroll.scrollY
        assertTrue("under the buttons: $last of ${loading.height}", last <= loading.height - 48 * dp)
    }

    private fun isRefused(largeText: Float): List<TextView> {
        RuntimeEnvironment.setFontScale(largeText)
        shown()
        pass(4_000)
        loading.stuck(HaAuth.deniedTitle(), HaAuth.deniedMessage("User is not active"), HaAuth.deniedRetry(), 1L, HaAuth.deniedSwitchAccount(), {}) { tries++ }
        loading.elsewhere(t("pocket.homes.others"), true)
        pass(1_500)
        return texts().filter { it.isShown && it.alpha > 0.9f }
    }

    /** Where [v] is in the window, scrolled as it is. */
    private fun inWindow(v: View) = Rect(0, 0, v.width, v.height).also { loading.offsetDescendantRectToMyCoords(v, it) }

    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun aRefusalTooLongForTheWindowScrollsInGerman() {
        try {
            Language.setProfile("de")
            val shown = isRefused(2f)
            assertEquals(5, shown.size)
            allOfItIsThere(shown)
            assertTrue("from its first word", inWindow(shown[0]).top in 0..loading.height / 4)
            assertEquals("the picture makes way", 0f, pictures[0].alpha, 0f)
            assertTrue("its last button is further down", inWindow(shown.last()).bottom > loading.height)
            repeat(3) { drag(loading.height * 0.9f, loading.height * 0.1f) }
            assertTrue("and can be reached", inWindow(shown.last()).bottom <= loading.height)
            shown[2].performClick()
            assertEquals(1, tries)
            loading.hide()
            pass(1_500)
            assertEquals(View.GONE, loading.visibility)
        } finally {
            Language.reset()
        }
    }

    /** In a low window and in a whole one. */
    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun aRefusalIsClearOfAndroidsBarsInALowWindow() = refusalClearOfBars(2f)
    @Test @Config(qualifiers = "w360dp-h480dp-xhdpi") fun aRefusalIsClearOfAndroidsBars() = refusalClearOfBars(1f)

    private fun refusalClearOfBars(largeText: Float) {
        val shown = isRefused(largeText)
        val dp = loading.resources.displayMetrics.density
        loading.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, (100 * dp).toInt(), 0, (80 * dp).toInt())).build())
        pass(64)
        allOfItIsThere(shown)
        assertTrue("under the status bar: ${inWindow(shown[0])}", inWindow(shown[0]).top >= 100 * dp)
        (1 until loading.childCount).map(loading::getChildAt).filterIsInstance<ScrollView>().single().scrollTo(0, 100_000)
        assertTrue("under the buttons: ${inWindow(shown.last())} of ${loading.height}", inWindow(shown.last()).bottom <= loading.height - 80 * dp)
    }

    /** What the refusal took the place of is there again, and its words still scroll. */
    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun aQuestionAfterARefusalScrollsToo() {
        isRefused(2f)
        loading.stuck(t("pocket.reach.new", "home" to "Harbour House"), t("pocket.reach.new.why"), t("pocket.reach.here"), 2L) { tries++ }
        pass(1_500)
        val shown = texts().filter { it.isShown && it.alpha > 0.9f }
        assertEquals(listOf(name, "Are you at Harbour House?"), shown.take(2).map { it.text.toString() })
        allOfItIsThere(shown)
        assertTrue(scroll.canScrollVertically(1))
    }

    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun aQuestionInAFlatWindowIsAllThereToo() {
        for (size in listOf(1f, 2f)) allOfItIsThere(asksWhereThisIs(size))
    }

    @Test fun whereTheWordsFitThePictureStaysAndNothingScrolls() {
        val shown = asksWhereThisIs(1f)
        allOfItIsThere(shown)
        assertFalse(scroll.canScrollVertically(1))
        assertEquals(1f, pictures[0].alpha, 0f)
        drag(loading.height * 0.9f, loading.height * 0.1f)
        assertEquals(0, scroll.scrollY)
    }

    /** Until it says something, the picture is all there is to see that it's on its way. */
    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun theWayInIsShownInALowWindow() {
        RuntimeEnvironment.setFontScale(2f)
        shown()
        pass(2_000)
        assertEquals(listOf(name), texts().filter { it.isShown && it.alpha > 0.5f }.map { it.text.toString() })
        assertEquals(1f, pictures[0].alpha, 0f)
        pass(2_000)
        assertEquals("its words take the place", 0f, pictures[0].alpha, 0f)
        assertTrue(texts().filter { it.isShown }.all { it.top >= 0 })
    }
}
