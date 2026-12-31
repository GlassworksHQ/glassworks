/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * The card says its words anew while it's measured, when the code goes under them or back beside them. That has to come to
 * rest, and leave what a card made at that width shows. The card needs Android 8; its row on Android 6 is in DetailRowTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w480dp-h1200dp-mdpi")
class RadioSectionTurnTest {
    private class Host(context: Context) : FrameLayout(context) {
        var passes = 0
        override fun onMeasure(w: Int, h: Int) { passes++; super.onMeasure(w, h) }
    }

    @Before fun loadFont() {
        Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() }
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    private fun section(a: Activity, mode: RadioMode, width: Int): Pair<Host, View> {
        val section = RadioSectionView(a)
        section.bind(RadioFollowUp.Facts(mode, "ok on", HelperFacts(true, 4), ZigbeeStack.AQARA, null, null, "http://homeassistant.local:8123", "198.51.100.123"))
        val host = Host(a).apply { addView(section.panel, FrameLayout.LayoutParams(width, -2)) }
        a.setContentView(host)
        idle(100)
        return host to section.panel
    }

    /** Every text in sight: its place, and what it was laid out for. */
    private fun texts(panel: View) = views(panel).filterIsInstance<TextView>().filter { it.isShown }.map {
        val at = Rect(0, 0, it.width, it.height).also { r -> (panel as ViewGroup).offsetDescendantRectToMyCoords(it, r) }
        "${it.text} at $at, ${it.textSize} px, laid out ${it.layout?.width} wide in ${it.layout?.lineCount} lines as ${it.layout?.text}"
    }

    @Test @Config(sdk = [27, 34]) @GraphicsMode(GraphicsMode.Mode.NATIVE) fun itSettles() {
        for (mode in listOf(RadioMode.ZIGBEE_TCP, RadioMode.THREAD)) {
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val (host, panel) = section(activity, mode, BESIDE)
            fun words() = views(panel).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
            val beside = words()
            for (w in listOf(BESIDE - 1, BESIDE, BESIDE - 1, BESIDE + 1, 300, BESIDE, 440, BESIDE - 1)) {
                host.passes = 0
                panel.layoutParams = panel.layoutParams.apply { width = w }
                idle(100)
                val at = "$mode at $w"
                assertTrue("$at: ${host.passes} passes", host.passes in 1..2)
                host.passes = 0
                idle(1000)
                assertEquals("$at: still measuring", 0, host.passes)
                assertEquals("$at: still asks for a layout", emptyList<View>(), views(host).filter { it.isShown && it.isLayoutRequested })
                val fresh = texts(section(Robolectric.buildActivity(Activity::class.java).setup().get(), mode, w).second)
                assertEquals(at, fresh, texts(panel))
                assertEquals("$at: the address leads", w < BESIDE, words() != beside)
            }
        }
    }

    private companion object {
        /** The narrowest card with the code beside its words: 340 dp, and 20 on each side. */
        const val BESIDE = 380
    }
}
