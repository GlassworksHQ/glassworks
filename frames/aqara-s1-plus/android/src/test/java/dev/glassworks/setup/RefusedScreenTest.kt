/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.auth.HaAuth
import dev.glassworks.i18n.Language
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * A panel whose account Home Assistant refuses (#4789): the heading, the reason in white under it, then the buttons, all of it on
 * the screen however long the reason is. With `-Ps1MockupDir=<dir>` it draws them, before it checks anything.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RefusedScreenTest {
    private val spoken = mutableListOf<String>()

    @Before fun setUp() {
        Mockup.interFromSources()
        // Frame by frame, as on a panel: without this every fade is over at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        Language.reset()
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun refused(reason: String) =
        LoadingOverlay.State.Offline(HaAuth.deniedTitle(), HaAuth.deniedMessage(reason), HaAuth.deniedRetry(), HaAuth.deniedSwitchAccount())

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    /** What TalkBack finds, in its order. */
    private fun read(v: View): List<TextView> = when {
        v.visibility != View.VISIBLE || v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO -> emptyList()
        v is TextView -> listOf(v).filter { it.text.isNotBlank() }
        v is ViewGroup -> (0 until v.childCount).flatMap { read(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** In a window of a panel, where what TalkBack is told is noted. */
    private fun on(o: LoadingOverlay, rtl: Boolean = false, under: View? = null, over: View? = null): LoadingOverlay {
        val a = o.context as android.app.Activity
        a.setContentView(object : FrameLayout(a) {
            override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) spoken += event.text.joinToString()
                return false
            }
        }.apply { if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL; under?.let(::addView); addView(o); over?.let(::addView) }, ViewGroup.LayoutParams(-1, -1))
        return o
    }

    private fun after(ms: Long) = repeat(((ms + 15) / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun check(at: String, w: Int, h: Int, floor: Float, reason: String, scrolls: Boolean = false, rtl: Boolean = false) {
        val s = refused(reason)
        val o = on(LoadingOverlay(Mockup.activity(), scaleFloor = floor), rtl)
        o.show(s)
        o.previewBoot(LoadingOverlay.BOOT_END_MS)
        Mockup.layout(o.parent as View, w, h)
        Mockup.dir?.let { Mockup.save("panel-$at", o.parent as View, w, h) }
        val shown = read(o)
        assertEquals(at, listOf(s.title, s.detail, s.action, s.secondaryAction), shown.map { it.text.toString() })
        fun place(v: View) = Rect(0, 0, v.width, v.height).also { o.offsetDescendantRectToMyCoords(v, it) }
        val (title, why, retry, switch) = shown.map(::place)
        shown.forEach(Mockup::assertFullText)
        assertEquals("$at: the reason is as white as the heading", listOf(Glass.TX, Glass.TX), shown.take(2).map { it.currentTextColor })
        // Android 14 enlarges large words less than small ones.
        assertTrue("$at: the heading is the larger, ${shown[0].textSize} over ${shown[1].textSize}", shown[0].textSize > shown[1].textSize * 1.4f)
        assertTrue("$at: readable, ${shown[1].textSize}", shown[1].textSize >= 14f * o.resources.displayMetrics.scaledDensity - 0.01f)
        assertTrue("$at: in order: $title $why $retry $switch", title.bottom <= why.top && why.bottom < retry.top)
        if (retry.top == switch.top) assertTrue("$at: Try again comes first", (if (rtl) retry.left - switch.right else switch.left - retry.right) >= (12 * o.resources.displayMetrics.density).toInt())
        else assertTrue("$at: Try again is over the other", retry.bottom < switch.top && Math.abs(retry.centerX() - switch.centerX()) <= 1)
        for (r in listOf(title, why, retry, switch)) assertTrue("$at: $r beside the screen", r.left >= 0 && r.right <= w)
        for (b in shown.drop(2)) assertTrue("$at: ${b.text} is ${b.height} px high", b.height >= 48 * o.resources.displayMetrics.density - 1)
        val scroll = views(o).filterIsInstance<ScrollView>().single()
        assertEquals("$at: more than the screen has room for", scrolls, scroll.canScrollVertically(1))
        assertTrue("$at: starts at the top", title.top >= 0)
        if (scrolls) { scroll.scrollTo(0, 10_000); assertTrue("$at: the last button is reached", place(shown[3]).bottom <= h) }
        else {
            assertTrue("$at: all on the screen, to ${switch.bottom} of $h", switch.bottom <= h)
            val stack = views(scroll).single { it is dev.glassworks.ui.StackView }
            if (stack.height > 0) place(stack).let { assertTrue("$at: the picture is over the words: $it", it.top >= 0 && it.bottom <= title.top) }
        }
    }

    /** The reasons and languages on one screen. [large]: the longest reason in large text is more than it has room for. */
    private fun everyOne(at: String, w: Int, h: Int, floor: Float = 0f, large: Boolean = false) {
        for (font in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setFontScale(font)
            val size = if (font == 1f) at else "$at-130"
            check(size, w, h, floor, SHORT)
            check("$size-long", w, h, floor, LONG, scrolls = large && font > 1f)
            for (language in listOf("de", "pl", "pt-BR")) {
                Language.setProfile(language)
                check("$size-$language", w, h, floor, SHORT)
            }
            Language.reset()
        }
    }

    @Test @Config(qualifiers = "w480dp-h480dp-notlong-mdpi") fun on480() = everyOne("480x480", 480, 480, floor = 1.1f)
    @Test @Config(qualifiers = "w320dp-h320dp-land-hdpi") fun on480WithLargerEverything() = everyOne("480x480-hdpi", 480, 480, large = true)
    @Test @Config(qualifiers = "w480dp-h480dp-notlong-hdpi") fun on720() = everyOne("720x720", 720, 720, floor = 1.1f)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun on1280() = everyOne("1280x800", 1280, 800)
    @Test fun on1440() = everyOne("1440x720", 1440, 720)
    @Test @Config(qualifiers = Mockup.PORTRAIT) fun upright() = everyOne("750x1334", 750, 1334, floor = 1.5f)
    @Test @Config(qualifiers = "w360dp-h767dp-port-xhdpi") fun onAPhone() = everyOne("phone-upright", 720, 1534)
    @Test @Config(qualifiers = "w767dp-h360dp-land-xhdpi") fun onAPhoneSideways() = everyOne("phone-sideways", 1534, 720)

    /** As drawn: 36 and 19 sp, and 30 and 17 on a small square panel. */
    @Test fun theWordsHaveTheSizesDrawn() {
        fun sizes(w: Int, h: Int) = LoadingOverlay(Mockup.activity()).let { o ->
            o.show(refused(SHORT))
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, w, h)
            read(o).take(2).map { it.textSize / o.resources.displayMetrics.scaledDensity }
        }
        assertEquals(listOf(36f, 19f), sizes(1440, 720))
        assertEquals(listOf(30f, 17f), sizes(720, 720))
    }

    /** The app's own screens aren't turned round yet; if they are, the order follows. */
    @Test fun rightToLeft() {
        RuntimeEnvironment.getApplication().applicationInfo.flags = RuntimeEnvironment.getApplication().applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        check("1440x720-rtl", 1440, 720, 0f, LONG, rtl = true)
    }

    @Test fun talkBackSaysItAsItComesUp() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).setEnabled(true)
        val o = on(LoadingOverlay(Mockup.activity()))
        o.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        after(5_000)
        assertEquals(emptyList<String>(), spoken)
        val s = refused(SHORT)
        o.show(s)
        after(5_000)
        assertEquals(listOf("${s.title}. ${s.detail}"), spoken)
        o.show(s.copy())
        after(5_000)
        assertEquals("once", 1, spoken.size)
        val (title, _, retry, switch) = read(o)
        assertTrue(title.isAccessibilityHeading)
        for (b in listOf(retry, switch)) AccessibilityNodeInfo.obtain().let { b.onInitializeAccessibilityNodeInfo(it); assertEquals("android.widget.Button", it.className); assertTrue(it.isClickable) }
        o.show(refused("Backup refused"))
        after(50)
        assertTrue("another reason: $spoken", spoken.size == 2 && "Backup refused" in spoken[1])
        assertTrue(read(o).any { "Backup refused" in it.text })
    }

    @Test fun itComesOverTheConnectingScreenAndLeavesItAsItWas() {
        val o = on(LoadingOverlay(Mockup.activity()))
        val pressed = mutableListOf<String>()
        o.onRefusedRetry = { pressed += "again" }
        o.onSwitchAccount = { pressed += "another" }
        o.show(connecting)
        after(3_000)
        val before = read(o).map { it.text.toString() }
        assertEquals(listOf(LoadingOverlay.WORDMARK, LoadingOverlay.lineOf(connecting)), before)
        o.show(refused(SHORT))
        after(3_000)
        assertEquals(4, read(o).size)
        for (b in read(o).drop(2)) b.performClick()
        assertEquals(listOf("again", "another"), pressed)
        o.show(connecting)
        after(3_000)
        assertEquals(before, read(o).map { it.text.toString() })
        assertTrue(read(o).all { it.alpha == 1f })
        // Gone from the screen and back with something else: the line is there too.
        o.show(refused(SHORT))
        after(3_000)
        o.hide()
        after(1_000)
        o.show(connecting)
        after(100)
        assertEquals(before, read(o).map { it.text.toString() })
        assertTrue(read(o).all { it.alpha == 1f })
        assertFalse(views(o).any { it is ScrollView && it.isShown })
    }

    private val connecting = LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local")

    /** With what its buttons did. */
    private fun counted(o: LoadingOverlay) = mutableListOf<String>().also { pressed ->
        o.onAction = { pressed += "Wi-Fi" }
        o.onRefusedRetry = { pressed += "again" }
        o.onSwitchAccount = { pressed += "another" }
    }

    private fun talkBack() = shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager)
        .run { setEnabled(true); setTouchExplorationEnabled(true) }

    /** It takes 760 ms to leave, and a double tap is faster. */
    @Test fun itsButtonsDoNothingFromTheMomentItLeaves() {
        for (leave in listOf<(LoadingOverlay) -> Unit>({ it.show(connecting) }, { it.hide() })) {
            val o = on(LoadingOverlay(Mockup.activity()))
            val pressed = counted(o)
            o.show(connecting)
            after(3_000)
            o.show(refused(SHORT))
            after(3_000)
            val buttons = read(o).drop(2)
            leave(o)
            repeat(20) {
                for (b in buttons) b.performClick()
                after(50)
            }
            assertEquals(emptyList<String>(), pressed)
        }
    }

    @Test fun itsButtonsWorkAgainIfItStaysAfterAll() {
        val o = on(LoadingOverlay(Mockup.activity()))
        val pressed = counted(o)
        o.show(refused(SHORT))
        after(3_000)
        o.show(connecting)
        after(300)
        o.show(refused(SHORT))
        after(3_000)
        for (b in read(o).drop(2)) b.performClick()
        assertEquals(listOf("again", "another"), pressed)
    }

    /** Allowed again as it fades in: the dashboard is there, and nobody hears or sees a refusal over it. */
    @Test fun hiddenAsItFadesInItNeverComes() {
        talkBack()
        val o = on(LoadingOverlay(Mockup.activity()))
        o.show(connecting)
        after(3_000)
        o.show(refused(SHORT))
        after(LoadingOverlay.SETTLE_MS + 60)
        assertEquals("still fading the last words out", connecting, o.state)
        o.hide()
        repeat(40) {
            after(16)
            assertFalse("after ${it * 16} ms", views(o).any { v -> v is ScrollView && v.isShown })
        }
        after(2_000)
        assertEquals(emptyList<String>(), spoken)
        assertEquals(View.GONE, o.visibility)
    }

    /** At a cold start the boot's picture is still on top. */
    @Test fun itWaitsUnderTheBootsPicture() {
        talkBack()
        val o = on(LoadingOverlay(Mockup.activity()))
        val pressed = counted(o)
        o.show(refused(SHORT))
        val screen = views(o).single { it is ScrollView }
        fun press() = views(screen).filter { it.hasOnClickListeners() }.forEach { it.performClick() }
        var hidden = 0
        while (screen.alpha < 0.1f) {
            press()
            after(16)
            hidden++
        }
        assertTrue("$hidden frames", hidden > 10)
        assertEquals(emptyList<String>(), pressed + spoken)
        after(1_500)
        press()
        assertEquals(listOf("again", "another"), pressed)
        assertEquals(1, spoken.size)
    }

    /** The page under it would like the keyboard to itself. */
    @Test fun theFocusComesToItAndStays() {
        talkBack()
        val activity = Mockup.activity()
        // As a browser engine's: the page's own view takes the focus.
        val page = FrameLayout(activity).apply { isFocusable = true; addView(View(activity).apply { isFocusable = true }) }
        val o = on(LoadingOverlay(activity), under = page)
        after(48)
        org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(o, "mAttachInfo"), "mInTouchMode", false)
        o.show(connecting)
        after(3_000)
        assertTrue(page.requestFocus())
        val s = refused(SHORT)
        o.show(s)
        after(3_000)
        Mockup.dir?.let { Mockup.save("ring-panel", o.parent as View, 1440, 720) }
        val (title, _, retry, switch) = read(o)
        assertTrue("TalkBack is at the heading", title.isAccessibilityFocused)
        assertEquals("which it reads by itself", listOf(s.detail), spoken)
        assertTrue("a keyboard is at the first button", retry.isFocused)
        assertTrue("and that shows", retry.foreground.isStateful && retry.foreground.current is android.graphics.drawable.GradientDrawable)
        assertFalse("only there", switch.foreground.current is android.graphics.drawable.GradientDrawable)
        page.requestFocus()
        assertFalse("the page can't have it", page.hasFocus())
        assertTrue(retry.isFocused)
        for (way in listOf(View.FOCUS_RIGHT, View.FOCUS_RIGHT, View.FOCUS_DOWN, View.FOCUS_UP, View.FOCUS_LEFT, View.FOCUS_LEFT, View.FOCUS_FORWARD)) {
            val next = (if (switch.isFocused) switch else retry).focusSearch(way)
            assertTrue("$way leads to $next", next === retry || next === switch)
            next.requestFocus()
        }
        o.show(connecting)
        after(3_000)
        assertTrue("it's the page's again", page.requestFocus() && page.hasFocus())
    }

    /** The PIN's keypad or the settings are open over it. */
    @Test fun theFocusStaysOnWhatIsOpenOverIt() {
        talkBack()
        val activity = Mockup.activity()
        val keypad = View(activity).apply { isFocusable = true }
        val page = page(activity)
        val o = on(LoadingOverlay(activity), under = page, over = keypad)
        o.covered = { true }
        after(48)
        org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(o, "mAttachInfo"), "mInTouchMode", false)
        o.show(connecting)
        after(3_000)
        assertTrue(keypad.requestFocus())
        o.show(refused(SHORT))
        after(3_000)
        assertTrue(keypad.isFocused)
        assertFalse(read(o)[0].isAccessibilityFocused)
        page.requestFocus()
        assertTrue("a page that takes it gives it back", keypad.isFocused)
    }

    /** A keyboard and no touch, as [o]'s window has it. */
    private fun keyboard(o: View) {
        after(48)
        org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(o, "mAttachInfo"), "mInTouchMode", false)
    }

    private fun press(o: View, key: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) o.rootView.dispatchKeyEvent(KeyEvent(action, key))
        after(500)
    }

    /** As a browser engine's: the page's own view takes the focus. */
    private fun page(a: android.app.Activity) = FrameLayout(a).apply { isFocusable = true; addView(View(a).apply { isFocusable = true }) }

    /** A card in a corner, over the screen: its button is a few keys away, and the page under the screen isn't. */
    @Test fun aKeyboardReachesWhatLiesOverIt() {
        for (gravity in listOf(Gravity.TOP or Gravity.END, Gravity.BOTTOM or Gravity.START)) {
            val activity = Mockup.activity()
            val card = View(activity).apply { isFocusable = true }
            val page = page(activity)
            val o = on(LoadingOverlay(activity), under = page, over = FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(200, 90, gravity)) })
            keyboard(o)
            o.show(connecting)
            after(3_000)
            o.show(refused(SHORT))
            after(3_000)
            val (retry, switch) = read(o).drop(2)
            assertTrue(retry.isFocused)
            fun goes(way: Int, steps: Int = 4) = generateSequence(o.rootView.findFocus()) { at ->
                val next = at.focusSearch(way)
                if (at !== card) assertFalse("$way, from $at to $next: under it", next === page || next.parent === page)
                next?.requestFocus()
                o.rootView.findFocus().also { assertFalse("$way, from $at by $next to $it: under it", it == null || page.hasFocus()) }
            }.take(steps + 1).toList()
            goes(View.FOCUS_FORWARD).let { assertTrue("Tab: $it", card in it) }
            retry.requestFocus()
            goes(View.FOCUS_BACKWARD).let { assertTrue("Tab, back: $it", card in it) }
            switch.requestFocus()
            assertTrue("an arrow", card in goes(if (gravity and Gravity.TOP == Gravity.TOP) View.FOCUS_UP else View.FOCUS_DOWN, 1))
            assertTrue("and back", goes(if (gravity and Gravity.TOP == Gravity.TOP) View.FOCUS_DOWN else View.FOCUS_UP, 1).last().let { it === retry || it === switch })
        }
    }

    /** In large text on a small screen the buttons are a scroll away, and the words come first. */
    @Test @Config(qualifiers = "w320dp-h240dp-land-xhdpi") fun aKeyboardDoesntScrollTheWordsAway() {
        RuntimeEnvironment.setFontScale(1.5f)
        val activity = Mockup.activity()
        val page = page(activity)
        val o = on(LoadingOverlay(activity), under = page)
        keyboard(o)
        o.show(connecting)
        after(3_000)
        assertTrue(page.requestFocus())
        o.show(refused(LONG))
        after(3_000)
        val scroll = views(o).single { it is ScrollView }
        assertTrue("more than fits", scroll.canScrollVertically(1))
        assertEquals("from the heading on", 0, scroll.scrollY)
        page.requestFocus()
        after(100)
        assertFalse("nor is the page under it", page.hasFocus())
        assertEquals(0, scroll.scrollY)
        val retry = read(o)[2]
        assertTrue("Tab goes on to the button", generateSequence(o.rootView.findFocus()) { it.focusSearch(View.FOCUS_FORWARD) }.take(3).any { it === retry })
        (scroll as ScrollView).isSmoothScrollingEnabled = false // nothing draws here, and it scrolls as it draws
        repeat(8) { if (!retry.isFocused) press(o, KeyEvent.KEYCODE_DPAD_DOWN) }
        assertTrue("and so do the arrows, past all the words", retry.isFocused)
        page.requestFocus()
        assertTrue("it stays where someone went", retry.isFocused)
    }

    /** A phone held sideways, its camera on the left, three buttons on the right and the status bar on top. */
    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun itIsClearOfEverySide() {
        val activity = Mockup.activity()
        val edge = 96
        val marks = object : View(activity) {
            private val red = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.RED }
            override fun onDraw(c: android.graphics.Canvas) {
                c.drawCircle(edge / 2f, height / 2f, 20f, red)
                red.alpha = 0x66
                c.drawRect(width - edge.toFloat(), 0f, width.toFloat(), height.toFloat(), red)
                red.alpha = 0xFF
            }
        }
        for (font in listOf(1f, 1.5f)) {
            RuntimeEnvironment.setFontScale(font)
            val o = on(LoadingOverlay(activity), over = marks.also { (it.parent as? ViewGroup)?.removeView(it) })
            o.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
                .setDisplayCutout(android.view.DisplayCutout(android.graphics.Insets.of(edge, 0, 0, 0), Rect(0, 300, edge, 420), null, null, null))
                .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 48, edge, 40)).build())
            o.show(refused(LONG))
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o.parent as View, 1280, 720)
            Mockup.dir?.let { Mockup.save(if (font == 1f) "cutout-panel" else "cutout-panel-150", o.parent as View, 1280, 720) }
            fun place(v: View) = Rect(0, 0, v.width, v.height).also { o.offsetDescendantRectToMyCoords(v, it) }
            val shown = read(o)
            assertEquals(4, shown.size)
            for (v in shown) place(v).let { assertTrue("${v.text}: $it", it.left >= edge && it.right <= 1280 - edge) }
            assertTrue("under the status bar: ${place(shown[0])}", place(shown[0]).top >= 48)
            views(o).single { it is ScrollView }.scrollTo(0, 10_000)
            assertTrue("under the bar at the bottom: ${place(shown[3])}", place(shown[3]).bottom <= 720 - 40)
        }
    }

    /** Right to left from its first layout on. */
    @Test fun theGapIsBetweenTheButtonsAtOnce() {
        RuntimeEnvironment.getApplication().applicationInfo.flags = RuntimeEnvironment.getApplication().applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val o = on(LoadingOverlay(Mockup.activity()), rtl = true)
        o.show(refused(SHORT))
        Mockup.layout(o.parent as View, 1440, 720)
        val (retry, switch) = views(o).single { it is ScrollView }.let(::views).filter { it.hasOnClickListeners() }.take(2)
        assertEquals((12 * o.resources.displayMetrics.density).toInt(), retry.left - switch.right)
    }

    private companion object {
        const val SHORT = "User is not active"
        const val LONG = "This account can only sign in from the local network. Ask whoever looks after Home Assistant to allow it from here, or sign in with another one"
    }
}
