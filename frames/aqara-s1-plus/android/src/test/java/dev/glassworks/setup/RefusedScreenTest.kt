/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Looper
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

/**
 * A panel whose account Home Assistant refuses (#4789): the heading, the reason in white under it, then the buttons, all of it on
 * the screen however long the reason is. With `-Ps1MockupDir=<dir>` it draws them, before it checks anything.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RefusedScreenTest {
    private val spoken = mutableListOf<String>()

    @Before fun inter() = Mockup.interFromSources()

    @After fun tearDown() {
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
    private fun on(o: LoadingOverlay, rtl: Boolean = false): LoadingOverlay {
        val a = o.context as android.app.Activity
        a.setContentView(object : FrameLayout(a) {
            override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) spoken += event.text.joinToString()
                return false
            }
        }.apply { if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(o) }, ViewGroup.LayoutParams(-1, -1))
        return o
    }

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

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
        o.show(refused("User cannot authenticate remotely"))
        after(50)
        assertTrue("another reason: $spoken", spoken.size == 2 && "remotely" in spoken[1])
        assertTrue(read(o).any { "remotely" in it.text })
    }

    @Test fun itComesOverTheConnectingScreenAndLeavesItAsItWas() {
        val o = on(LoadingOverlay(Mockup.activity()))
        val connecting = LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local")
        val pressed = mutableListOf<String>()
        o.onAction = { pressed += "again" }
        o.onSecondaryAction = { pressed += "another" }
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

    private companion object {
        const val SHORT = "User is not active"
        const val LONG = "This account can only sign in from the local network. Ask whoever looks after Home Assistant to allow it from here, or sign in with another one"
    }
}
