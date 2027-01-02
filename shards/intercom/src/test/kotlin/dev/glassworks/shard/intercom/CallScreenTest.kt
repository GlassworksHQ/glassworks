/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.shard.testing.FakeShardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** The call's card on every size of screen, with every size of text: what ends a call or opens the door is always there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CallScreenTest {
    /** What the panel's stage leaves a card, in pixels, with the screen it's on. */
    private class Stage(val name: String, val qualifiers: String, val w: Int, val h: Int)
    private val stages = listOf(
        Stage("480 x 480", "w480dp-h480dp-mdpi", 448, 330),
        Stage("480 x 480 at 1.5", "w320dp-h320dp-hdpi", 432, 270),
        Stage("720 x 720", "w480dp-h480dp-hdpi", 672, 495),
        Stage("1440 x 720", "w960dp-h480dp-land-hdpi", 1392, 510),
        Stage("1280 x 800", "w1280dp-h800dp-land-mdpi", 1248, 660),
        Stage("800 x 1280", "w800dp-h1280dp-port-mdpi", 768, 1140),
        Stage("a phone", "w360dp-h800dp-port-xhdpi", 656, 1320),
    )

    private lateinit var context: FakeShardContext
    private lateinit var screen: OverlayCallScreen
    private lateinit var pairing: PairingCards
    private var window: Activity? = null
    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun on(stage: Stage, text: Float, language: String) {
        RuntimeEnvironment.setQualifiers(stage.qualifiers)
        RuntimeEnvironment.setFontScale(text)
        context = FakeShardContext(RuntimeEnvironment.getApplication(), "intercom")
        val words = JSONObject(File("src/main/shard/words/$language.json").readText())
        for (k in words.keys()) context.words.messages[k] = words.getString(k)
        val cards = IntercomCards({ context.overlays })
        pairing = PairingCards(context, cards) {}
        screen = OverlayCallScreen(context, cards, { it.run() }, { error("no calls here") }, CallVolume(context.volume, apply = {}), {})
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun laid(stage: Stage): ViewGroup {
        idle()
        val view = context.overlays.current!!.view as ViewGroup
        val frame = view.parent as? FrameLayout ?: FrameLayout(context.appContext).also {
            it.addView(view)
            // In a window a button can be pressed.
            window?.setContentView(FrameLayout(context.appContext).apply { addView(it, stage.w, stage.h) })
        }
        repeat(2) {
            frame.measure(MeasureSpec.makeMeasureSpec(stage.w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(stage.h, MeasureSpec.EXACTLY))
            frame.layout(0, 0, stage.w, stage.h)
        }
        return frame
    }

    private fun check(frame: ViewGroup, what: String, vararg labels: String) {
        for (label in labels) {
            val button = all(frame).filterIsInstance<TextView>().single { it.text.toString() == context.words.messages[label] ?: label }
            val at = Rect(0, 0, button.width, button.height).also { frame.offsetDescendantRectToMyCoords(button, it) }
            assertTrue("$what: $label at $at", at.height() > 0 && at.width() > 0 && Rect(0, 0, frame.width, frame.height).contains(at))
            assertTrue("$what: $label scrolls", generateSequence(button.parent) { it.parent }.none { it is ScrollView })
            val text = button.layout
            assertTrue("$what: $label is cut off", text.height <= button.height && (0 until text.lineCount).all { text.getEllipsisCount(it) == 0 })
        }
    }

    @Test fun `Hang up and Open door, Answer and Decline are on every screen with every text, without scrolling`() {
        val door = CallAction(CallAction.Config("Open the garden gate"), { 0L }) {}
        for (stage in stages) for (text in listOf(1f, 1.3f, 2f)) for (language in listOf("de", "pl")) {
            on(stage, text, language)
            val what = "${stage.name}, text $text, $language"
            screen.incoming("Front door", camera = true, action = door)
            check(laid(stage), "$what, ringing", "intercom.decline", "intercom.answer", "Open the garden gate")
            screen.dismiss(); idle()
            screen.inCall("Front door", SystemClock.elapsedRealtime(), false, null, null, door)
            check(laid(stage), "$what, sound", "intercom.hang_up", "Open the garden gate")
            screen.dismiss(); idle()
            screen.inCall("Front door", SystemClock.elapsedRealtime(), false, CallVideo {}, CameraButton(on = true), door)
            val frame = laid(stage)
            check(frame, "$what, video", "intercom.hang_up", "Open the garden gate")
            assertTrue("$what: the picture", all(frame).single { it is CallPicture }.height > 0)
            // What scrolls can be reached: it has a place of its own, however small.
            assertTrue("$what: room to scroll", all(frame).single { it is ScrollView }.height >= 24 * frame.resources.displayMetrics.density)
            screen.dismiss(); idle()
        }
    }

    @Test fun `with room for everything Hang up stays in one row with the others`() {
        val stage = stages.first { it.name == "1280 x 800" }
        on(stage, 1f, "en")
        screen.inCall("Front door", SystemClock.elapsedRealtime(), false, null, null, null)
        val frame = laid(stage)
        val (mute, end) = listOf("Mute mic", "Hang up").map { t -> all(frame).single { it is TextView && it.text.toString() == t } }
        val places = listOf(mute, end).map { v -> Rect(0, 0, v.width, v.height).also { frame.offsetDescendantRectToMyCoords(v, it) } }
        assertEquals("one row: $places", places[0].top, places[1].top)
        assertEquals(places[0].bottom, places[1].bottom)
        assertEquals(places[0].width(), places[1].width())
        assertTrue("side by side: $places", places[1].left > places[0].right)
    }

    @Test fun `a word on the card is never broken, whatever the text's size`() {
        for (stage in stages) for (language in listOf("de", "pt-BR")) {
            on(stage, 2f, language)
            screen.inCall("Front door", SystemClock.elapsedRealtime(), false, null, CameraButton(on = false), null)
            val frame = laid(stage)
            val volume = all(frame).filterIsInstance<TextView>().single { it.text.startsWith(context.words.messages["intercom.volume"]!!.substringBefore(' ')) }
            assertTrue("${stage.name}, $language: ${volume.text} in ${volume.width}", volume.paint.measureText(volume.text.toString()) <= volume.width - volume.compoundPaddingLeft - volume.compoundPaddingRight + 1)
            assertTrue("${stage.name}, $language: still large", volume.textSize >= 15 * 1.3f * frame.resources.displayMetrics.density)
            for (button in all(frame).filterIsInstance<TextView>().filter { it.isClickable }) for (line in 0 until button.layout.lineCount - 1) {
                val end = button.layout.getLineEnd(line)
                assertTrue("${stage.name}, $language: ${button.text} breaks inside a word", button.text[end - 1].isWhitespace() || button.text[end - 1] == '-')
            }
            screen.dismiss(); idle()

            pairing.askHere("Hallway", "482915"); idle()
            val card = context.overlays.current!!.view!!
            // What a quiet card has inside: 324 dp, or the screen's width less its margins on a small one (OverlayHost).
            val dp = frame.resources.displayMetrics.density
            val inside = minOf(324f, frame.resources.displayMetrics.widthPixels / dp - 2 * (12 + 14))
            card.measure(MeasureSpec.makeMeasureSpec((inside * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val buttons = all(card).filterIsInstance<TextView>().filter { it.isClickable }
            assertEquals(2, buttons.size)
            for (b in buttons) assertEquals("$language: ${b.text}", 1, b.layout.lineCount)
            assertEquals("one height", 1, buttons.map { it.height }.toSet().size)
        }
    }

    private fun places(frame: ViewGroup) = all(frame).filterIsInstance<TextView>().filter { it.isClickable }
        .map { v -> Rect(0, 0, v.width, v.height).also { frame.offsetDescendantRectToMyCoords(v, it) } }

    @Test fun `a tap on the door's button moves no other, and neither does Mute or Start video`() {
        for (stage in stages) for (text in listOf(1f, 2f)) for (language in listOf("de", "pl")) {
            on(stage, text, language)
            val what = "${stage.name}, text $text, $language"
            val labels = context.words.messages
            val opened = Robolectric.buildActivity(Activity::class.java).setup()
            window = opened.get()
            val door = CallAction(CallAction.Config("Tor"), { SystemClock.elapsedRealtime() }) {}
            screen.incoming("Front door", camera = false, action = door)
            val before = places(laid(stage))
            val button = all(laid(stage)).filterIsInstance<TextView>().single { it.text == "Tor" }
            button.performClick()
            assertEquals(labels["intercom.action.requested"], button.text.toString())
            assertEquals("$what: requested", before, places(laid(stage)))
            idle(2_100)
            assertEquals("Tor", button.text.toString())
            assertEquals("$what: and back", before, places(laid(stage)))
            screen.dismiss(); idle()

            val since = SystemClock.elapsedRealtime()
            fun on(muted: Boolean, filming: Boolean): List<Rect> {
                screen.inCall("Front door", since, muted, null, CameraButton(on = filming), null)
                val frame = laid(stage)
                val end = all(frame).single { it is TextView && it.text.toString() == labels["intercom.hang_up"] }
                return listOf(Rect(0, 0, end.width, end.height).also { frame.offsetDescendantRectToMyCoords(end, it) })
            }
            val hangUp = on(muted = false, filming = false)
            for ((muted, filming) in listOf(true to false, true to true, false to true)) assertEquals("$what: Hang up, muted $muted, filming $filming", hangUp, on(muted, filming))
            screen.dismiss(); idle()
            opened.pause().stop().destroy()
            window = null
        }
    }

    @Test fun `a long label of the owner's own leaves every button whole and room to scroll`() {
        val label = "Open the garden gate for the delivery person and switch on the light over the steps"
        for (stage in stages) for (text in listOf(1f, 2f)) {
            on(stage, text, "de")
            val what = "${stage.name}, text $text"
            screen.inCall("Front door", SystemClock.elapsedRealtime(), false, CallVideo {}, CameraButton(on = true), CallAction(CallAction.Config(label), { 0L }) {})
            val frame = laid(stage)
            for (t in listOf(label, context.words.messages["intercom.hang_up"]!!)) {
                val button = all(frame).filterIsInstance<TextView>().single { it.text.toString() == t }
                val at = Rect(0, 0, button.width, button.height).also { frame.offsetDescendantRectToMyCoords(button, it) }
                assertTrue("$what: $at", Rect(0, 0, frame.width, frame.height).contains(at) && at.height() >= 36 * frame.resources.displayMetrics.density)
                assertTrue("$what: its lines fit", button.layout.height <= button.height)
            }
            assertTrue("$what: room to scroll", all(frame).single { it is ScrollView }.height >= 24 * frame.resources.displayMetrics.density)
            screen.dismiss(); idle()
        }
    }
}
