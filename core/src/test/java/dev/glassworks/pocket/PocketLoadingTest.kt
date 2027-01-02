/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.auth.HaAuth
import dev.glassworks.setup.RefusedScreen
import dev.glassworks.testing.FreshFrames
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** Pocket's loading screen (#1878) in a window: what it says when, and that it gets out of the way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h767dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketLoadingTest {
    @get:Rule val freshFrames = FreshFrames()
    private val app = RuntimeEnvironment.getApplication()
    private var tries = 0
    private lateinit var page: Page
    private lateinit var loading: PocketLoading

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        animations(1f)
        animatorScale(1f)
    }

    private fun animations(scale: Float) = Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)

    /** What a battery saver may do to this process alone, whatever the setting says. */
    private fun animatorScale(scale: Float) = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, scale)

    /** Frame by frame, and nothing else: whatever ends a frame loop in between has to be seen. */
    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** On screen as in the app, with no splash before it. */
    private fun shown(): PocketLoading {
        added()
        pass(48)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.connecting("homeassistant.local")
        return loading
    }

    private fun added(): Activity {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        page = Page(activity)
        loading = PocketLoading(activity, { page }, { tries++ })
        activity.setContentView(FrameLayout(activity).apply { addView(page); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        return activity
    }

    private fun said() = texts().filter { it.isShown && it.alpha > 0.5f }.map { it.text.toString() }
    private fun texts() = views(loading).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun place(v: View) = Rect(0, 0, v.width, v.height).also { loading.offsetDescendantRectToMyCoords(v, it) }
    private val name = "Glassworks Pocket"

    @Test fun onlyASlowConnectionNeedsWords() {
        shown()
        pass(2_500)
        assertEquals(listOf(name), said())
        pass(1_500)
        assertEquals(listOf(name, "Connecting to homeassistant.local"), said())
    }

    @Test fun aHomeThatDoesntAnswerSaysSoAndCountsDown() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_100)
        assertEquals(listOf(name, "Can't reach homeassistant.local", "Trying again in 9 seconds", "Try now"), said())
        pass(8_000)
        assertEquals("Trying again in 1 second", said()[2])
        pass(1_500)
        assertEquals("Trying again…", said()[2])
    }

    @Test fun newWordsAreInTheMiddleToo() {
        shown()
        pass(4_000) // "Connecting to homeassistant.local", which is longer
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(3_000)
        for (t in texts()) {
            val middle = t.left + t.totalPaddingLeft + (t.layout.getLineLeft(0) + t.layout.getLineRight(0)) / 2
            assertEquals("${t.text}", loading.width / 2f, middle, 2f)
        }
    }

    @Test fun tryNowTriesOnceAndANewFailureDoesntFlicker() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        val button = texts().last()
        assertTrue(button.isEnabled)
        button.performClick()
        assertEquals(1, tries)
        assertFalse("not again while it's trying", button.isEnabled)
        assertEquals("Trying again…", said()[2])
        loading.connecting("homeassistant.local")
        pass(300)
        assertEquals("the plate stays dashed", 1f, loading.clock.trouble, 0f)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        assertTrue(said().toString(), said()[1].startsWith("Can't reach"))
    }

    @Test fun aNewTryThatTakesLongerIsAConnectionAgain() {
        shown()
        pass(2_000)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        loading.connecting("homeassistant.local")
        val place = texts().last().top
        pass(700)
        assertTrue(said().toString(), "Connecting to homeassistant.local" in said())
        assertEquals("the button fades where it is", place, texts().last().top)
        pass(500)
        assertEquals(listOf(name, "Connecting to homeassistant.local"), said())
        assertEquals(0f, loading.clock.trouble, 0f)
    }

    @Test fun thePlateCarriesThePageAndLeavesItAsItWas() {
        shown()
        pass(2_000)
        loading.hide()
        assertFalse("ready is ready, whatever still moves", loading.isShowing)
        pass(368)
        assertEquals(View.VISIBLE, loading.visibility)
        assertNotNull(page.animationMatrix)
        assertEquals("the page shows through the plate", Color.rgb(17, 17, 19), picture().run { getPixel(width / 2, height / 12) })
        pass(600)
        assertEquals(View.GONE, loading.visibility)
        assertTrue(page.animationMatrix?.isIdentity != false)
    }

    /** A finger on the window, as Android hands it out: to what's on top first. */
    private fun finger(action: Int) = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, 300f, 700f, 0)
        .also { (loading.parent as View).dispatchTouchEvent(it); it.recycle() }

    @Test fun aTapAsThePageComesIsWhollyThePagesOrNotAtAll() {
        shown()
        pass(2_000)
        finger(MotionEvent.ACTION_DOWN)
        loading.hide()
        pass(320)
        assertTrue(loading.clock.through)
        finger(MotionEvent.ACTION_UP)
        assertEquals("it began on the loading screen", emptyList<Int>(), page.touched)
        finger(MotionEvent.ACTION_DOWN)
        assertEquals("nearly there: the page's", listOf(MotionEvent.ACTION_DOWN), page.touched)
        pass(200)
        assertEquals(View.GONE, loading.visibility)
        finger(MotionEvent.ACTION_UP)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), page.touched)
    }

    @Test fun aFingerThatStaysDownUntilThePageIsThereLeavesNoHalfTap() {
        shown()
        pass(2_000)
        loading.hide()
        pass(100)
        finger(MotionEvent.ACTION_DOWN)
        pass(600)
        assertEquals(View.GONE, loading.visibility)
        finger(MotionEvent.ACTION_MOVE)
        finger(MotionEvent.ACTION_UP)
        assertEquals(emptyList<Int>(), page.touched)
    }

    @Test fun talkBackGoesFromOneToTheOtherWithNothingOfThisLeft() {
        shown()
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(4_000)
        loading.asks("I'm at home")
        pass(100)
        loading.hide()
        pass(320)
        assertTrue(loading.clock.through)
        assertEquals("the page speaks", View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, page.importantForAccessibility)
        assertEquals("and nothing over it does", emptyList<String>(), texts().filter { it.isShown }.map { it.text.toString() })
        val finger = MotionEvent.obtain(0, 0, MotionEvent.ACTION_HOVER_MOVE, 40f, 40f, 0).apply { source = InputDevice.SOURCE_MOUSE }
        assertFalse("a finger that explores finds the page", loading.dispatchGenericMotionEvent(finger))
    }

    @Test fun aPageThatWasThereFirstFadesInAndNothingStaysClear() {
        added()
        pass(48)
        loading.connecting("homeassistant.local")
        loading.hide()
        loading.clock.start()
        loading.connecting("homeassistant.local")
        loading.hide()
        pass(64)
        assertTrue("on its way: ${loading.alpha}", loading.alpha > 0f && loading.alpha < 1f)
        pass(100)
        assertEquals(View.GONE, loading.visibility)
        loading.connecting("homeassistant.local")
        assertEquals(View.VISIBLE, loading.visibility)
        assertEquals(1f, loading.alpha, 0f)
    }

    @Test fun aPhoneTurnedInTheMiddleOfItOpensOnTheNewScreen() {
        shown()
        pass(2_000)
        loading.hide()
        pass(200)
        val open = loading.clock.open
        layout(767 * 2, 360 * 2)
        pass(32)
        assertTrue("it goes on", loading.clock.open > open)
        picture()
        pass(1_000)
        assertEquals(View.GONE, loading.visibility)
        assertTrue(page.animationMatrix?.isIdentity != false)
    }

    @Test fun everythingFitsOnATurnedPhone() {
        shown()
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        layout(767 * 2, 360 * 2)
        val button = texts().last()
        assertTrue("${button.bottom} of ${loading.height}", button.bottom <= loading.height)
        pass(2_500)
        val whole = picture()
        assertTrue("nothing above the picture", (0 until whole.width).all { x -> brightness(whole.getPixel(x, 8)) < 60 })
        assertTrue("the picture itself", (16 until texts().first().top).any { y -> (0 until whole.width).any { x -> brightness(whole.getPixel(x, y)) > 100 } })
    }

    @Test fun theButtonStaysOnALowScreenWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        shown()
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        layout(700 * 2, 300 * 2)
        val shown = texts()
        assertTrue("${shown.last().bottom} of ${loading.height}", shown.last().bottom <= loading.height)
        shown.zipWithNext { a, b -> assertTrue("${a.text} over ${b.text}", a.bottom <= b.top + 2 * a.lineHeight / 5) }
        assertTrue("the words aren't cut off", shown.last().height >= shown.last().lineHeight)
    }

    @Test fun bothButtonsStayOnALowScreenWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        withElsewhere("Open another home")
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        loading.elsewhere("Open another home", true)
        layout(700 * 2, 300 * 2)
        val (again, other) = button("Try now") to button("Open another home")
        assertEquals("beside each other", again.top, other.top)
        for (b in listOf(again, other)) {
            assertTrue("${b.text}: ${b.bottom} of ${loading.height}", b.bottom <= loading.height)
            assertTrue("${b.text}: from ${b.left} to ${b.right}", b.left >= 0 && b.right <= loading.width)
            assertTrue("the words aren't cut off", b.height >= b.lineHeight)
        }
        assertTrue(again.right < other.left)
    }

    private fun brightness(c: Int) = maxOf(Color.red(c), Color.green(c), Color.blue(c))

    /** Battery saver on Android 8, and maybe other makers': every animator ends at once, and the setting still says 1. */
    @Test fun animatorsThatOnlyThisProcessHasOffNeverLeaveItUp() {
        animatorScale(0f)
        shown()
        assertEquals("one still picture", LoadingClock.STANDING, loading.clock.at, 0f)
        loading.hide()
        pass(100)
        assertEquals(View.GONE, loading.visibility)
    }

    @Test fun animatorsThatEndWhileItOpensDontLeaveItUpEither() {
        shown()
        pass(2_000)
        loading.hide()
        pass(200)
        assertEquals(View.VISIBLE, loading.visibility)
        animatorScale(0f)
        pass(100)
        assertEquals(View.GONE, loading.visibility)
        assertTrue(page.animationMatrix?.isIdentity != false)
    }

    @Test fun theLightClimbsForAsLongAsItTakes() {
        shown()
        pass(20_000)
        val at = loading.clock.at
        pass(160)
        assertEquals(160f, loading.clock.at - at, 1f)
    }

    /** Android 12's splash has its icon in a view of 192 dp, of which 1.5 dp are a unit: here in the middle, as Android has it. */
    @Test fun nothingMovesAsTheSplashGoes() {
        val activity = added()
        loading.startFrom(activity)
        loading.connecting("homeassistant.local")
        pass(48)
        val before = picture()
        assertEquals("it waits for the splash", 0f, loading.clock.at, 0f)
        val window = activity.window.decorView as ViewGroup
        val side = 192 * 2
        val icon = View(activity)
        window.addView(icon, FrameLayout.LayoutParams(side, side))
        icon.layout((window.width - side) / 2, (window.height - side) / 2, (window.width + side) / 2, (window.height + side) / 2)
        loading.takeOver(icon)
        assertTrue("the same picture, in the same place", before.sameAs(picture()))
        pass(200)
        assertTrue("and then it starts", loading.clock.at > 100f)
    }

    /** Android made the activity again, for another language: no splash comes. */
    @Test fun withNoSplashItStartsAtOnce() {
        val activity = added()
        loading.startFrom(activity, splash = false)
        loading.connecting("homeassistant.local")
        pass(200)
        assertTrue(loading.clock.at > 100f)
    }

    private var left = 0
    private var slowly = 0
    private fun button(words: String) = texts().single { it.text.toString() == words }
    private fun middle(v: View) = v.x + v.width / 2f

    /** As [shown], with [words] for the other way than waiting. */
    private fun withElsewhere(words: String) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        page = Page(activity)
        loading = PocketLoading(activity, { page }, { tries++ }, leave = { left++ }, slow = { slowly++; loading.elsewhere(words, true) })
        activity.setContentView(FrameLayout(activity).apply { addView(page); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        loading.elsewhere(words, false)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.connecting("homeassistant.local")
    }

    @Test fun anotherWayIsOfferedOnceItsSlowAndNothingMovesForIt() {
        withElsewhere("Open another home")
        pass(2_500)
        assertEquals(listOf(name), said())
        val stack = loading.getChildAt(loading.childCount - 1).let { it.left to it.top }
        val top = button("Open another home").top
        pass(2_000)
        assertEquals("told once", 1, slowly)
        assertEquals(listOf(name, "Connecting to homeassistant.local", "Open another home"), said())
        assertEquals("in the middle by itself", loading.width / 2f, middle(button("Open another home")), 2f)
        button("Open another home").performClick()
        assertEquals(1, left)

        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(1_000)
        val (again, other) = button("Try now") to button("Open another home")
        assertEquals("beside each other", again.y, other.y, 1f)
        assertTrue("and apart", again.x + again.width < other.x)
        assertEquals("the two in the middle", loading.width / 2f, (again.x + other.x + other.width) / 2, 2f)
        assertEquals("the stack is where it was", stack, loading.getChildAt(loading.childCount - 1).let { it.left to it.top })
        assertEquals(top, other.top)
    }

    /** Not every language is as short, nor every phone as wide. */
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    @Test fun buttonsWithLongWordsAreUnderEachOther() {
        val words = "Verwende eine ganz andere Adresse"
        withElsewhere(words)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        loading.elsewhere(words, true)
        pass(3_000)
        val (again, other) = button("Try now") to button(words)
        assertTrue(other.y >= again.y + again.height)
        assertTrue("on the screen", other.y + other.height <= loading.height)
        for (b in listOf(again, other)) assertEquals("${b.text}", loading.width / 2f, middle(b), 2f)
    }

    @Test fun anotherHomeStartsWithoutTheLastOnesTrouble() {
        withElsewhere("Open another home")
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        loading.elsewhere("Open another home", true)
        pass(3_000)
        loading.startOver()
        loading.elsewhere("Open another home", false)
        loading.connecting("ha.example")
        pass(1_000)
        assertEquals("nothing is said of either yet", listOf(name), said())
        pass(3_000)
        assertEquals("Connecting to ha.example", said()[1])
    }

    @Test fun talkBackHearsWhatsWrongOnceAndNothingOfThePageUnderneath() {
        shown()
        assertEquals("nothing of the page", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.importantForAccessibility)
        pass(2_000)
        val live = texts().filter { it.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE }
        assertEquals("one place that speaks up", 1, live.size)
        val spoken = ArrayList<String>()
        live.single().addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { spoken += s.toString() }
        })
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        pass(5_000)
        assertEquals("Trying again in 6 seconds", said()[2])
        assertEquals(listOf("Can't reach homeassistant.local"), spoken)
        val finger = MotionEvent.obtain(0, 0, MotionEvent.ACTION_HOVER_MOVE, 40f, 40f, 0).apply { source = InputDevice.SOURCE_MOUSE }
        assertTrue("nor a mouse over it", loading.dispatchGenericMotionEvent(finger))
        loading.hide()
        pass(1_200)
        assertEquals(View.GONE, loading.visibility)
        assertEquals("the page speaks again", View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, page.importantForAccessibility)
    }

    @Test fun thePageSpeaksAgainHoweverThisGoes() {
        fun hidden() = page.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        shown()
        assertTrue(hidden())
        loading.dispatchWindowVisibilityChanged(View.GONE)
        loading.hide()
        assertFalse("ready while nobody looked", hidden())
        loading.dispatchWindowVisibilityChanged(View.VISIBLE)
        loading.connecting("homeassistant.local")
        assertTrue("covered again", hidden())
        (loading.parent as ViewGroup).removeView(loading)
        assertFalse("taken away", hidden())
    }

    @Test fun whatWaitsForItsEndComesOnceAndNotIfItsCoveredAgain() {
        shown()
        pass(2_000)
        var ran = 0
        loading.hide()
        loading.afterwards { ran++ }
        pass(200)
        assertEquals("not under it", 0, ran)
        loading.connecting("homeassistant.local")
        pass(1_000)
        loading.hide()
        pass(1_200)
        assertEquals("that page went", 0, ran)
        loading.afterwards { ran++ }
        assertEquals("nothing over the page: now", 1, ran)
        loading.connecting("homeassistant.local")
        pass(1_000)
        loading.hide()
        loading.afterwards { ran++ }
        pass(1_200)
        assertEquals(2, ran)
    }

    @Test fun leavingInTheMiddleOfItEndsIt() {
        shown()
        pass(500)
        loading.dispatchWindowVisibilityChanged(View.GONE)
        loading.hide()
        assertEquals(View.GONE, loading.visibility)
        loading.dispatchWindowVisibilityChanged(View.VISIBLE)
        pass(100)
        assertEquals("the page, at once", View.GONE, loading.visibility)
        loading.connecting("homeassistant.local")
        assertTrue(loading.isShowing)
        assertEquals(View.VISIBLE, loading.visibility)
    }

    @Test fun withAnimationsOffItsAStillPictureThenThePage() {
        animations(0f)
        shown()
        val first = picture()
        pass(1_000)
        assertTrue("nothing moves", first.sameAs(picture()))
        assertEquals(listOf(name), said())
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        assertEquals("Try now", said().last())
        loading.hide()
        assertEquals(View.GONE, loading.visibility)
    }

    /** As on a panel (#4789): the heading, the reason in white, the two buttons, and the way to another home under them, quieter. */
    @Test fun aRefusedAccountIsAsOnAPanel() {
        var retried = 0
        var switched = 0
        withElsewhere("Open another home")
        pass(2_000)
        fun refused(why: String) = loading.stuck("Not allowed", why, "Try again", 1L, "Use another account", { switched++ }) { retried++ }
        refused("Home Assistant isn't allowing this account: User is not active")
        loading.elsewhere("Open another home", true)
        pass(1_500)
        assertEquals("nothing else, and in this order", listOf("Not allowed", "Home Assistant isn't allowing this account: User is not active", "Try again", "Use another account", "Open another home"), said())
        val (title, why, retry, switch, other) = texts().filter { it.isShown }
        assertTrue(title.isAccessibilityHeading)
        assertEquals(listOf(Glass.TX, Glass.TX), listOf(title, why).map { it.currentTextColor })
        assertTrue("quieter", other.background == null && other.currentTextColor == Glass.MU && switch.background != null)
        for (b in listOf(retry, switch, other)) b.performClick()
        assertEquals(listOf(1, 1, 1), listOf(retried, switched, left))
        // While the finder is open the third one is away, and nothing moves for it.
        val at = listOf(title, why, retry, switch).map(::place)
        loading.elsewhere("Open another home", false)
        layout(loading.width, loading.height)
        assertEquals(4, said().size)
        assertEquals(at, listOf(title, why, retry, switch).map(::place))
        loading.connecting("homeassistant.local")
        pass(4_000)
        assertEquals("nothing of it stays", listOf(name, "Connecting to homeassistant.local"), said().take(2))
        assertFalse("Not allowed" in said())
    }

    @Test fun aTapThatWasOnItsWayToARefusedAccountsButtonsDoesntCount() {
        var pressed = 0
        shown()
        loading.stuck("Not allowed", "Why", "Try again", 1L, "Use another account", { pressed++ }) { pressed++ }
        pass(64)
        val buttons = views(loading).single { it is RefusedScreen }.let(::views).filter { it is TextView && it.isClickable }
        assertEquals(3, buttons.size)
        for (b in buttons.take(2)) b.performClick()
        assertEquals(0, pressed)
    }

    @Test fun talkBackSaysThatTheAccountIsRefused() {
        shadowOf(app.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).setEnabled(true)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val spoken = mutableListOf<String>()
        page = Page(activity)
        loading = PocketLoading(activity, { page }, { tries++ })
        activity.setContentView(object : FrameLayout(activity) {
            override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) spoken += event.text.joinToString()
                return false
            }
        }.apply { addView(page); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        pass(2_000)
        repeat(2) {
            loading.stuck("Not allowed", "User is not active", "Try again", 1L, "Use another account", {}) {}
            pass(1_000)
        }
        assertEquals("once, though it's set again", listOf("Not allowed. User is not active"), spoken)
    }

    /** With a page that would like the keyboard to itself: TalkBack and a keyboard start on what's wrong, and stay on it. */
    @Test fun theFocusComesToARefusedAccountAndStays() {
        shadowOf(app.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).run { setEnabled(true); setTouchExplorationEnabled(true) }
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val field = View(activity).apply { isFocusable = true }
        loading = PocketLoading(activity, { null }, { tries++ })
        activity.setContentView(FrameLayout(activity).apply { addView(FrameLayout(activity).apply { addView(field) }); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(loading, "mAttachInfo"), "mInTouchMode", false)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.connecting("homeassistant.local")
        pass(2_000)
        assertTrue(field.requestFocus())
        loading.stuck("Not allowed", HaAuth.deniedMessage("User is not active"), "Try again", 1L, "Use another account", {}) {}
        loading.elsewhere("Open another home", true)
        pass(1_500)
        System.getProperty("s1.mockupDir")?.let { dir ->
            File(dir).mkdirs()
            File(dir, "ring-pocket.png").outputStream().use { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val (title, _, retry, switch, other) = texts().filter { it.isShown }
        assertTrue("TalkBack is at the heading", title.isAccessibilityFocused)
        assertTrue("and a keyboard at the first button", retry.isFocused)
        for (b in listOf(retry, switch, other)) assertTrue("${b.text} shows it", b.foreground.let { it.isStateful && it.current is android.graphics.drawable.GradientDrawable || !b.isFocused })
        assertFalse("not the page under it", field.requestFocus())
        val met = mutableListOf<View>(retry)
        for (way in listOf(View.FOCUS_DOWN, View.FOCUS_DOWN, View.FOCUS_DOWN, View.FOCUS_UP, View.FOCUS_LEFT, View.FOCUS_RIGHT, View.FOCUS_FORWARD)) {
            val next = met.last().focusSearch(way)
            assertTrue("$way leads to $next", next === retry || next === switch || next === other)
            next.requestFocus()
            met += next
        }
        assertTrue("every button: $met", met.containsAll(listOf(retry, switch, other)))
        loading.connecting("homeassistant.local")
        pass(500)
        assertTrue("the page has it back", field.requestFocus())
    }

    /** It's gone at once then, with no frame in between. */
    @Test fun withAnimationsOffThePageHasTheFocusBackToo() {
        animations(0f)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val field = View(activity).apply { isFocusable = true }
        val under = FrameLayout(activity).apply { addView(field) }
        loading = PocketLoading(activity, { null }, { tries++ })
        activity.setContentView(FrameLayout(activity).apply { addView(under); addView(loading) }, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(loading, "mAttachInfo"), "mInTouchMode", false)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        loading.stuck("Not allowed", "User is not active", "Try again", 1L, "Use another account", {}) {}
        pass(500)
        assertFalse("it's under the refusal", field.requestFocus())
        loading.hide()
        pass(100)
        assertEquals(View.GONE, loading.visibility)
        assertTrue("for a keyboard", field.requestFocus())
        assertEquals("for TalkBack", View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, under.importantForAccessibility)
    }

    /** Insets of a phone held sideways: [left] is its camera, [right] its three buttons. */
    private fun sideways(left: Int, right: Int) {
        loading.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setDisplayCutout(if (left == 0) null else android.view.DisplayCutout(android.graphics.Insets.of(left, 0, 0, 0), Rect(0, 300, left, 420), null, null, null))
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 0, right, 0)).build())
        pass(100)
    }

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun theQuestionsAreClearOfACutoutSideways() {
        withElsewhere("Open another home")
        pass(2_000)
        loading.elsewhere("Open another home", true)
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 60_000, "$LONG. $LONG")
        loading.asks("I'm at home")
        pass(1_500)
        fun places() = texts().filter { it.isShown }.map { it.text.toString().filterNot(Char::isDigit) to place(it) }
        val before = places()
        assertTrue("words and buttons: $before", before.size >= 5)
        sideways(0, 0)
        assertEquals("nothing moves without any", before, places())
        for ((left, right) in listOf(96 to 0, 0 to 96, 120 to 96)) {
            sideways(left, right)
            val edge = maxOf(left, right)
            for ((words, at) in places()) assertTrue("$left and $right, $words: $at", at.left >= edge && at.right <= loading.width - edge)
            places().filter { "I'm at home" in it.first || LONG in it.first }.also { assertEquals(2, it.size) }
                .forEach { (words, at) -> assertTrue("in the middle, $words: $at", Math.abs(at.centerX() - loading.width / 2) <= 1) }
        }
        sideways(0, 0)
        assertEquals("and back", before, places())
    }

    /** A phone held sideways, its camera on the left and three buttons on the right. */
    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun aRefusedAccountIsClearOfACutoutSideways() {
        withElsewhere("Open another home")
        pass(2_000)
        loading.stuck(HaAuth.deniedTitle(), HaAuth.deniedMessage(LONG), HaAuth.deniedRetry(), 1L, HaAuth.deniedSwitchAccount(), {}) {}
        loading.elsewhere("Open another home", true)
        val dp = loading.resources.displayMetrics.density
        val edge = (48 * dp).toInt()
        loading.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setDisplayCutout(android.view.DisplayCutout(android.graphics.Insets.of(edge, 0, 0, 0), Rect(0, 300, edge, 420), null, null, null))
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, (24 * dp).toInt(), edge, 0)).build())
        pass(1_500)
        System.getProperty("s1.mockupDir")?.let { dir ->
            File(dir).mkdirs()
            val b = picture()
            Canvas(b).run {
                drawCircle(edge / 2f, 360f, 20 * dp / 2, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED })
                drawRect(b.width - edge.toFloat(), 0f, b.width.toFloat(), b.height.toFloat(), android.graphics.Paint().apply { color = 0x66FF0000 })
            }
            File(dir, "cutout-pocket.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val shown = texts().filter { it.isShown && it.alpha > 0.9f }
        assertEquals(5, shown.size)
        for (v in shown) place(v).let { assertTrue("${v.text}: $it of ${loading.width}", it.left >= edge && it.right <= loading.width - edge) }
        assertTrue("under the status bar", place(shown[0]).top >= 24 * dp)
    }

    @Test @Config(qualifiers = "w280dp-h560dp-xhdpi") fun aRefusedAccountFitsAt280dp() = refusedFits("280dp") { it == "130-long" }
    @Test fun aRefusedAccountFitsAt360dp() = refusedFits("360dp")
    @Test @Config(qualifiers = "w767dp-h360dp-land-xhdpi") fun aRefusedAccountFitsSideways() = refusedFits("sideways")
    @Test @Config(qualifiers = "w360dp-h300dp-land-xhdpi") fun aRefusedAccountInHalfAScreenScrolls() = refusedFits("half") { true }

    /** As small as Android lets a window be beside another app. */
    @Test @Config(qualifiers = "w220dp-h330dp-xhdpi") fun aRefusedAccountInTheNarrowestWindowScrolls() = refusedFits("220dp") { true }
    @Test @Config(qualifiers = "w360dp-h220dp-land-xhdpi") fun aRefusedAccountInTheLowestWindowScrolls() = refusedFits("lowest") { true }

    /** However much Home Assistant says, in large text and in the languages with the longest buttons, all of it is on the screen or a scroll away. */
    private fun refusedFits(at: String, mayScroll: (String) -> Boolean = { false }) {
        val all = dev.glassworks.i18n.Catalog("pocket")
        fun check(what: String, reason: String) {
            withElsewhere(all("pocket.homes.others"))
            pass(2_000)
            loading.stuck(HaAuth.deniedTitle(), HaAuth.deniedMessage(reason), HaAuth.deniedRetry(), 1L, HaAuth.deniedSwitchAccount(), {}) {}
            loading.elsewhere(all("pocket.homes.others"), true)
            pass(1_500)
            System.getProperty("s1.mockupDir")?.let { dir ->
                File(dir).mkdirs()
                File(dir, "pocket-$at-$what.png").outputStream().use { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val shown = texts().filter { it.isShown && it.alpha > 0.9f }
            assertEquals(what, listOf(HaAuth.deniedTitle(), HaAuth.deniedMessage(reason), HaAuth.deniedRetry(), HaAuth.deniedSwitchAccount(), all("pocket.homes.others")), shown.map { it.text.toString() })
            for (v in shown) v.layout.let { l ->
                assertEquals("$what: the whole of ${v.text}", v.text.length, l.getLineEnd(l.lineCount - 1))
                assertTrue("$what: ${v.text} cut off", (0 until l.lineCount).all { l.getEllipsisCount(it) == 0 } && l.height <= v.height)
            }
            val scroll = views(loading).filterIsInstance<RefusedScreen>().single()
            val scrolls = mayScroll(what)
            if (!scrolls) assertFalse("$what: fits", scroll.canScrollVertically(1))
            val (retry, switch) = shown.slice(2..3).map(::place)
            val between = if (retry.top == switch.top) switch.left - retry.right else switch.top - retry.bottom
            assertEquals("$what: room between the buttons", (12 * loading.resources.displayMetrics.density).toInt(), between)
            val at = shown.map(::place)
            for ((n, a) in at.withIndex()) {
                assertTrue("$what: ${shown[n].text} at $a", a.left >= 0 && a.right <= loading.width && a.top >= 0 && (scrolls || a.bottom <= loading.height))
                for (b in at.drop(n + 1)) assertFalse("$what: $a over $b", Rect.intersects(a, b))
            }
            scroll.scrollTo(0, 10_000)
            assertTrue("$what: the last one is reached", place(shown.last()).bottom <= loading.height)
        }
        try {
            for (font in listOf(1f, 1.3f)) {
                RuntimeEnvironment.setFontScale(font)
                val size = if (font == 1f) "" else "130-"
                check("${size}short", "User is not active")
                check("${size}long", LONG)
                for (language in listOf("de", "pl", "pt-BR")) {
                    dev.glassworks.i18n.Language.setProfile(language)
                    check(size + language, "User is not active")
                }
                dev.glassworks.i18n.Language.reset()
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    // ---- pictures

    private fun layout(w: Int, h: Int) = (loading.parent as View).run {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun picture(): Bitmap = (loading.parent as View).let { v -> Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } }

    /** `-Ps1MockupDir=<dir>`: the approved prototype's own moments, to lay beside its frames. */
    @Test fun frames() {
        val dir = System.getProperty("s1.mockupDir") ?: return
        File(dir).mkdirs()
        fun sheet(file: String, pictures: List<Bitmap>) {
            val w = pictures[0].width / 2
            val h = pictures[0].height / 2
            val out = Bitmap.createBitmap(w * minOf(8, pictures.size), h * ((pictures.size + 7) / 8), Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            pictures.forEachIndexed { i, b -> c.drawBitmap(Bitmap.createScaledBitmap(b, w, h, true), (i % 8 * w).toFloat(), (i / 8 * h).toFloat(), null) }
            File(dir, file).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun at(ms: Int, now: Int) = pass((ms - now).toLong())
        var now = 0
        shown()
        sheet("opening.png", listOf(48, 176, 256, 336, 432, 560, 704, 864, 1008, 1296, 2000, 3136, 3296, 3456, 3600, 3856).map {
            if (now < 3000 && it > 3000) { at(3008, now); now = 3008; loading.hide() }
            at(it, now); now = it
            picture()
        })
        // One strip for each moment a page can be ready at: a picture every 64 ms from there.
        for (ready in listOf(0, 160, 256, 560, 1_200, 3_008)) {
            shown()
            pass(ready.toLong())
            loading.hide()
            sheet("ready-at-$ready.png", (0 until 16).map { if (it > 0) pass(64); picture() })
        }
        val states = ArrayList<Bitmap>()
        shown()
        pass(4_000)
        states += picture()
        loading.unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 8_000)
        pass(600)
        states += picture()
        sheet("states.png", states)
        layout(767 * 2, 360 * 2)
        sheet("turned.png", listOf(picture()))
    }

    /** Stands in for a dashboard. */
    private companion object {
        const val LONG = "This account can only sign in from the local network. Ask whoever looks after Home Assistant to allow it from here, or sign in with another one"
    }

    private class Page(context: Context) : View(context) {
        private val paint = android.graphics.Paint()
        val touched = ArrayList<Int>()
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = true.also { touched += event.actionMasked }
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.rgb(17, 17, 19))
            paint.color = Color.rgb(60, 60, 70)
            val u = width / 12f
            var y = 4 * u
            while (y < height) { canvas.drawRect(u / 2, y, width - u / 2, y + 2 * u, paint); y += 3 * u }
        }
    }
}
