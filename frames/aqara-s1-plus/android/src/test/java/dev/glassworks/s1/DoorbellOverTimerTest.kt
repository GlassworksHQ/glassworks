/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.i18n.Language
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.Sound
import dev.glassworks.testing.FreshFrames
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.ui.Mockup
import java.util.concurrent.CompletableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Someone rings at the door while a finished timer has the screen: the card comes at once, over the timer, and both can be
 * read and used. In the real MainActivity, so through the app's own wiring. `-Ps1MockupDir=<dir>` keeps the pictures.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-mdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class DoorbellOverTimerTest {
    private val german = """{"priority":"high","actions":[{"action":"open","title":"Haust\u00fcr \u00f6ffnen"},""" +
        """{"action":"talk","title":"Gegensprechanlage"},{"action":"ignore","title":"Jetzt ignorieren"}]}"""
    private val buttons = listOf("Haust\u00fcr \u00f6ffnen", "Gegensprechanlage", "Jetzt ignorieren")

    @get:Rule val frames = FreshFrames()

    @After fun tearDown() {
        TimerBoard.reset()
        Language.reset()
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun label(root: View, text: String) = views(root).filterIsInstance<TextView>().single { it.text.toString() == text }

    /** Where [v] can be seen in the window, and that all of it can. */
    private fun whole(what: String, v: View): Rect {
        val seen = Rect()
        assertTrue("$what can be seen", v.isShown && v.getGlobalVisibleRect(seen))
        assertEquals("$what: all of its height", v.height, seen.height())
        assertEquals("$what: all of its width", v.width, seen.width())
        return seen
    }

    /** The part of a label as wide as the screen that has words in it. */
    private fun words(place: Rect, v: TextView): Rect {
        if (v.isClickable) return place
        val width = (0 until v.layout.lineCount).maxOf { v.layout.getLineWidth(it) }.toInt() + 1
        return Rect(place.centerX() - width / 2, place.top, place.centerX() + width / 2, place.bottom)
    }

    private fun scene(block: (GeckoPinHarness, View, NotificationCenter) -> Unit) = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        h.advance(1_000)
        val hub = ((h.app as KioskApp).glassworks.app as S1Panes).notifications
        val center = NotificationCenter(
            NotificationStore({ 0L }),
            object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                    hub.update { it.copy(cards = cards, page = page, list = list) }
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            },
            report = {}, doNotDisturb = { false }, haBase = { "http://192.0.2.10:8123" }, now = { 0L },
            schedule = { _, _ -> CompletableFuture<Unit>() },
        )
        hub.attach(center)
        try {
            TimerBoard.update(listOf(TimerBoard.Entry("e", "Eier", 420, 220, true), TimerBoard.Entry("k", NAME, 2_700, 0, true)))
            TimerBoard.finished(NAME, id = "k", totalSeconds = 2_700)
            TimerBoard.update(listOf(TimerBoard.Entry("e", "Eier", 420, 220, true)))
            val timers = h.rootChildren().filterIsInstance<TimerOverlay>().single()
            timers.refresh()
            h.advance(1_000)
            h.settle()
            block(h, timers.getChildAt(4), center)
        } finally {
            hub.detach(center)
        }
    }

    /** Robolectric's window never shows, so it lays nothing out after the start. The layers answer each other over a few passes. */
    private fun GeckoPinHarness.settle() {
        val root = rootChildren().first().parent as View
        repeat(4) {
            Mockup.layout(root, root.width, root.height)
            advance(300)
        }
    }

    private fun GeckoPinHarness.save(name: String) {
        val root = rootChildren().first().parent as View
        if (Mockup.dir != null) Mockup.save(name, root, root.width, root.height)
    }

    /** The card and the timer on a [w] x [h] dp screen, at each density. */
    private fun bothCanBeUsed(w: Int, h: Int, scale: Float, vararg densities: String) {
        val size = "${w}x$h"
        Mockup.interFromSources()
        for (density in densities) {
            // Robolectric gives the window a 48 dp title bar, which the app doesn't have.
            RuntimeEnvironment.setQualifiers("w${w}dp-h${h + 48}dp-${if (h + 48 > w) "port" else "land"}-$density")
            RuntimeEnvironment.setFontScale(scale)
            Language.setProfile("de")
            val at = "$size-$density"
            scene { h, done, center ->
                val alone = Rect().also { label(done, "Stopp").getGlobalVisibleRect(it) }
                center.handle("Die T\u00fcrklingel wurde bet\u00e4tigt. Schau nach, wer da ist.", "Jemand steht vor der Haust\u00fcr", german)
                h.settle()
                h.save("door-$size-$density-$scale")
                val notes = h.rootChildren().filterIsInstance<NotificationOverlay>().single()
                val card = whole("$at: the card", views(notes).single { it.javaClass.simpleName == "NotificationCard" })
                whole("$at: the first button", label(notes, buttons[0]))
                val gap = (8 * h.activity.resources.displayMetrics.density).toInt()
                val stop = label(done, "Stopp")
                val name = label(done, NAME)
                for ((what, v) in listOf("Stop" to stop, "the name" to name)) {
                    val place = words(whole("$at: $what", v), v)
                    assertFalse("$at: $what at $place is clear of the card at $card", Rect.intersects(Rect(card).apply { inset(-gap + 1, -gap + 1) }, place))
                    Mockup.assertFullText(v)
                }
                // And when the card goes, the timer has its screen back.
                center.dismiss(h.entry())
                h.settle()
                assertEquals("$at: back where it was", alone, Rect().also { stop.getGlobalVisibleRect(it) })
            }
            TimerBoard.reset()
        }
    }

    private fun GeckoPinHarness.entry() = ((app as KioskApp).glassworks.app as S1Panes).notifications.state.list.single().id

    @Test fun onAPhoneWithLargeText() = bothCanBeUsed(360, 780, 1.5f, "mdpi", "xhdpi", "420dpi")
    @Test fun onASquarePanel() = bothCanBeUsed(480, 480, 1.3f, "mdpi", "tvdpi", "hdpi")
    @Test fun onAShortWidePhone() = bothCanBeUsed(640, 320, 1f, "mdpi", "xhdpi")
    @Test fun onATablet() = bothCanBeUsed(1280, 800, 1f, "mdpi", "hdpi")
    @Test fun onTheS1() = bothCanBeUsed(960, 480, 1f, "hdpi")

    private companion object {
        const val NAME = "Kartoffelgratin mit Bergk\u00e4se"
    }
}
