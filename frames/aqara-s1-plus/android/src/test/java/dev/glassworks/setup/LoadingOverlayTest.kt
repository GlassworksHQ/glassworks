package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import dev.glassworks.testing.FreshFrames
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.ui.Mockup
import java.time.Duration

/** The connecting screen (#63 round 2): one continuous screen from the boot, and no flicker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class LoadingOverlayTest {

    private val loading = LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local")
    private val wifi = LoadingOverlay.State.Connecting("Connecting to Wi-Fi…", "Home Assistant loads as soon as it's connected", host = false)

    private fun overlay(): LoadingOverlay {
        val a = Mockup.activity()
        val o = LoadingOverlay(a, AqaraS1Plus.BOOT_REST)
        // Robolectric here runs without the app's resources: any bitmap stands in for the boot's frame.
        o.loadRest = { BitmapDrawable(a.resources, Bitmap.createBitmap(335, 485, Bitmap.Config.ARGB_8888)) }
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        return o
    }

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Every state the screen showed, recorded each [stepMs] over [ms]. */
    private fun watch(o: LoadingOverlay, ms: Long, stepMs: Long = 50): List<LoadingOverlay.State?> =
        (0 until ms / stepMs).map { after(stepMs); o.state }.fold(emptyList()) { acc, s -> if (acc.lastOrNull() == s) acc else acc + s }

    @Test
    fun theLiveStackAndTypeFollowTheBootScale() {
        fun check(w: Int, h: Int, expected: Float, floor: Float = 0f, expectedLine: Float = expected) {
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = floor)
            o.show(loading)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, w, h)
            val children = (0 until o.childCount).map { o.getChildAt(it) }
            assertEquals((150 * expected).toInt(), children.single { it is dev.glassworks.ui.StackView }.width)
            assertEquals(46 * expected, Mockup.label(o, LoadingOverlay.WORDMARK).textSize, 0f)
            assertEquals(14 * expectedLine, Mockup.label(o, o.lineText).textSize, 0f)
        }
        // Class qualifier is hdpi (density 1.5), so floorless layouts floor the status line at 1.5.
        check(1440, 720, 1.5f)
        check(1080, 1920, 1.125f, expectedLine = 1.5f)
        check(750, 1334, 750f / 960, expectedLine = 1.5f)
        check(750, 1334, 1.5f, floor = 1.5f)
        check(1920, 1080, 2f, floor = 1.5f)
    }

    @Test
    fun theFirstFrameIsTheBootsThenTheState() {
        val o = overlay()
        o.show(loading)
        o.previewBoot(0)
        assertTrue(o.showsBootFrame) // the boot's last frame, its device line in it
        o.previewBoot(LoadingOverlay.BOOT_HOLD_MS)
        assertTrue(o.showsBootFrame) // held
        o.previewBoot(LoadingOverlay.BOOT_END_MS)
        assertFalse(o.showsBootFrame)
        assertEquals("Connecting to Home Assistant · homeassistant.local", o.lineText)
    }

    @Test
    fun onlyTheFirstShowContinuesFromTheBoot() {
        // Home Assistant drops later: the connecting screen comes back, the boot's frame doesn't.
        val o = overlay()
        o.show(loading)
        after(3_000)
        o.hide()
        after(1_000)
        o.show(loading)
        assertFalse(o.showsBootFrame)
        assertEquals("Connecting to Home Assistant · homeassistant.local", o.lineText)
    }

    /** Frames 16 ms apart, as on a panel: Robolectric otherwise runs an animation to its end in one step. */
    private fun frames() { ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)) }

    /** [ms] on, a frame at a time: in one jump an animation falls a whole jump behind. */
    private fun play(ms: Long) = repeat((ms / 16).toInt() + 1) { after(16) }

    @get:Rule val fresh = FreshFrames()
    @After fun frameDelay() = ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))

    /** Where the handoff from the boot stands: the stack's float, the boot's frame over it, the line, and the wordmark's place. */
    private fun pose(o: LoadingOverlay): String {
        val children = (0 until o.childCount).map { o.getChildAt(it) }
        val stack = children.single { it is dev.glassworks.ui.StackView } as dev.glassworks.ui.StackView
        val word = Mockup.label(o, LoadingOverlay.WORDMARK)
        val line = children.filterIsInstance<android.widget.TextView>()[1]
        return "lifts ${stack.lifts.toList()} glow ${stack.glow} rising ${stack.risingMix} boot ${children.last().alpha} ${children.last().visibility} " +
            "word ${word.left},${word.top} ${word.width}x${word.height} line ${line.text} ${line.alpha}"
    }

    @Test
    fun theBootsHandoffEndsWithTheScreenNotBehindTheDashboard() {
        frames()
        val o = overlay()
        o.show(loading)
        play(500)
        val before = pose(o)
        play(50)
        assertFalse("it moves", before == pose(o))
        o.hide()
        play(350)
        assertEquals(android.view.View.GONE, o.visibility)
        val gone = pose(o)
        repeat(60) { after(16); assertEquals("nothing moves behind the dashboard", gone, pose(o)) }
    }

    @Test
    fun hidingDuringTheHandoffNeitherStopsNorMovesItWhileItFades() {
        frames()
        for (at in listOf(100L, 400L, 600L, 900L)) {
            val a = Mockup.activity()
            val both = List(2) { LoadingOverlay(a, AqaraS1Plus.BOOT_REST).apply { loadRest = { BitmapDrawable(a.resources, Bitmap.createBitmap(335, 485, Bitmap.Config.ARGB_8888)) } } }
            a.setContentView(android.widget.FrameLayout(a).apply { both.forEach { addView(it, ViewGroup.LayoutParams(-1, -1)) } })
            both.forEach { it.show(loading) }
            play(at)
            val (stays, goes) = both
            goes.hide()
            var frames = 0
            while (true) {
                after(16)
                if (goes.visibility != android.view.View.VISIBLE) break
                assertEquals("hidden at $at ms, frame $frames", pose(stays), pose(goes))
                frames++
            }
            assertTrue("$frames frames of the fade", frames > 10)
        }
    }

    @Test
    fun aScreenHiddenDuringTheHandoffIsWholeWhenItComesBack() {
        frames()
        for (away in listOf(100L, 1_000L)) { // still fading, and long gone
            val o = overlay()
            o.show(loading)
            play(500)
            o.hide()
            play(away)
            o.show(loading)
            if (away > 300) assertFalse("no boot frame the second time", o.showsBootFrame)
            play(1_100)
            assertFalse(o.showsBootFrame)
            assertEquals(1f, o.alpha)
            val line = Mockup.label(o, LoadingOverlay.lineOf(loading))
            assertEquals("the line is all there", 1f, line.alpha)
            val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView } as dev.glassworks.ui.StackView
            assertEquals("and the stack in place", listOf(0f, 0f, 0f), stack.lifts.map { Math.abs(it) })
            assertEquals(1f, stack.risingMix)
        }
    }

    @Test
    fun aFrameWithoutABootFrameStartsLive() {
        val o = overlay().apply { loadRest = { null } }
        o.show(loading)
        o.previewBoot(0)
        assertFalse(o.showsBootFrame)
        assertEquals("ON AQARA S1 PLUS", o.lineText) // the device line still, as the boot drew it
    }

    @Test
    fun newWordsDuringTheBootsLineWaitForIt() {
        // Home Assistant is already unreachable at power-on: the countdown's next words come while the
        // boot's device line still shows. That line stays; the newest words come after it.
        val o = overlay()
        val first = LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        o.show(first)
        o.previewBoot(0)
        val next = first.copy(retryAt = first.retryAt + 10_000)
        o.show(next)
        assertEquals("ON AQARA S1 PLUS", o.lineText)
        o.previewBoot(LoadingOverlay.BOOT_END_MS)
        assertEquals(LoadingOverlay.lineOf(next), o.lineText)
    }

    @Test
    fun aStateReplacedMidFadeNeverShows() {
        // Verifier 4bc205dc / 6d0f2cd7: a fade's end action bound the state it started with, even after a
        // newer one was asked for. Wi-Fi went off and its fade started; HA's retry is asked for before it
        // ends. Robolectric runs view animations to their end at once, so the end action is called as the
        // fade would call it.
        val o = overlay()
        o.show(loading)
        after(3_000) // the boot's handoff is over
        val off = LoadingOverlay.State.Offline(OfflineText.WIFI_OFF_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION)
        val unreachable = LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        o.show(off)
        o.show(unreachable) // asked for while the fade to the Wi-Fi words would run
        o.fadedOut(off) // the fade that started for the Wi-Fi words ends
        assertEquals(unreachable, o.state)
        assertFalse(o.lineText == LoadingOverlay.lineOf(off))
        val seen = HashSet<String>()
        repeat(100) { after(16); seen += o.lineText }
        assertFalse(seen.toString(), LoadingOverlay.lineOf(off) in seen)
    }

    @Test
    fun theLastStateAskedForWinsAQuickBackAndForth() {
        val o = overlay()
        o.show(loading)
        after(2_000)
        o.show(LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000))
        o.show(loading) // a new load starts before the cross-fade ends
        after(2_000)
        assertEquals(loading, o.state)
    }

    /** All of it, on two lines, between the button and the edge: it ran off both sides of an S1's screen. */
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // real text widths
    fun whatIsLeftWithoutBluetoothFits() {
        Mockup.interFromSources() // else it's measured in Inter only after a test that loaded it (#4924)
        val o = overlay()
        o.show(LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.noBluetooth("Bluetooth didn't start", "Aqara settings"), OfflineText.SETUP_ACTION))
        o.previewBoot(LoadingOverlay.BOOT_END_MS)
        Mockup.layout(o)
        val line = Mockup.label(o, o.lineText)
        val button = Mockup.label(o, OfflineText.SETUP_ACTION)
        assertEquals("two lines", 2, line.layout.lineCount)
        assertEquals("nothing left out", 0, line.layout.getEllipsisCount(1))
        assertEquals("to the last word", o.lineText.length, line.layout.getLineEnd(1))
        for (i in 0..1) assertTrue("line $i", line.layout.getLineWidth(i) <= line.width)
        assertTrue("${line.left}..${line.right}", line.left > 0 && line.right < o.width)
        assertTrue("both lines show: ${line.layout.height} in ${line.height}", line.layout.height + line.textSize / 2 <= line.height)
        assertTrue("button to ${button.bottom}, line ${line.top}..${line.bottom} of ${o.height}", button.bottom < line.top && line.bottom < o.height)
    }

    /** The NSPanel Pro 120, upright: the last step was cut off, with half the screen free above it. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    @Test fun theWholeWayOutShowsUpright() = wholeWayOut(Triple(750, 1334, 1.5f), Triple(720, 1440, 0f))

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun theWholeWayOutShowsOnTheS1() = wholeWayOut(Triple(1440, 720, 0f))

    /** 480 wide, square and upright, with and without a frame's own scale, and the mdpi tablets. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test fun theWholeWayOutShowsAt160Dpi() = wholeWayOut(Triple(480, 480, 1.1f), Triple(480, 480, 0f), Triple(480, 800, 0f), Triple(800, 1280, 0f), Triple(1280, 800, 0f))

    /** The Shelly X1i: 720x720 at 240 dpi. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-hdpi")
    @Test fun theWholeWayOutShowsOnASquareAt240Dpi() = wholeWayOut(Triple(720, 720, 1.1f))

    /** What's left without Bluetooth, to its last word, in every language and with large text, clear of everything else. */
    private fun wholeWayOut(vararg screens: Triple<Int, Int, Float>) {
        Mockup.interFromSources()
        val wrong = ArrayList<String>()
        try {
            for (size in listOf(1f, 1.3f)) for (language in dev.glassworks.i18n.Languages.tags) {
                org.robolectric.RuntimeEnvironment.setFontScale(size)
                dev.glassworks.i18n.Language.setProfile(language)
                val why = dev.glassworks.i18n.Catalog("provisioning")("provisioning.improv.bluetooth_off")
                val help = OfflineText.noBluetooth(why, dev.glassworks.settings.SettingsMenu.deviceSettingsTitle(AqaraS1Plus()))
                for ((w, h, floor) in screens) {
                    val at = "$language ${w}x$h floor $floor text $size"
                    val o = LoadingOverlay(Mockup.activity(), scaleFloor = floor)
                    o.show(LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, help, OfflineText.SETUP_ACTION))
                    o.previewBoot(LoadingOverlay.BOOT_END_MS)
                    Mockup.layout(o, w, h)
                    if (Mockup.dir != null) Mockup.save("offline-help-${w}x$h-$floor-$language-$size", o, w, h)
                    val line = Mockup.label(o, o.lineText)
                    val text = line.layout
                    val last = text.lineCount - 1
                    if (text.getLineEnd(last) != o.lineText.length || (0..last).any { text.getEllipsisCount(it) > 0 }) wrong += "$at: cut after ${last + 1} lines"
                    if (text.height > line.height) wrong += "$at: ${text.height} px of text in ${line.height}"
                    val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                    val shown = listOf(stack, Mockup.label(o, LoadingOverlay.WORDMARK), Mockup.label(o, OfflineText.SETUP_ACTION), line).filter { it.height > 0 }
                    for (v in shown) if (v.left < 0 || v.top < 0 || v.right > w || v.bottom > h) wrong += "$at: ${v.javaClass.simpleName} off the screen at ${v.top}..${v.bottom}"
                    for ((a, b) in shown.zipWithNext()) if (a.bottom > b.top) wrong += "$at: ${a.javaClass.simpleName} to ${a.bottom} over ${b.javaClass.simpleName} from ${b.top}"
                }
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun aFlickeringStateDuringBootShowsOnce() {
        // "Connecting to Wi-Fi…" came and went several times before HA (the maintainer's power-on).
        val o = overlay()
        o.show(LoadingOverlay.State.Connecting("Starting up", "", host = false))
        val seen = ArrayList<LoadingOverlay.State?>(listOf(o.state))
        repeat(4) {
            o.show(wifi); seen += watch(o, 200)
            o.show(LoadingOverlay.State.Connecting("Starting up", "", host = false)); seen += watch(o, 200)
        }
        o.show(wifi); seen += watch(o, 3_000)
        o.show(loading); seen += watch(o, 3_000)
        val shown = seen.fold(emptyList<LoadingOverlay.State?>()) { acc, s -> if (acc.lastOrNull() == s) acc else acc + s }
        assertEquals(listOf(LoadingOverlay.State.Connecting("Starting up", "", host = false), wifi, loading), shown)
    }

    @Test
    fun theCountdownUpdatesWithoutATransition() {
        val o = overlay()
        val first = LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        o.show(first)
        after(2_000)
        val next = first.copy(retryAt = first.retryAt + 10_000)
        o.show(next)
        assertEquals(next, o.state) // at once: the same state, new words
    }

    /** On the S1's screen, and on a narrow one where the sentence needs two lines. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun everyLineAboutAnotherHomeAssistantShows() {
        for ((w, h) in listOf(1440 to 720, 720 to 1280)) {
            val o = overlay()
            o.show(LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 60_000, other = true))
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            val line = (0 until o.childCount).map(o::getChildAt).filterIsInstance<android.widget.TextView>().first { "another Home Assistant" in it.text }
            Mockup.layout(o, w, h)
            line.requestLayout() // a new size set the text's size: a screen makes a second pass then
            Mockup.layout(o, w, h)
            val word = Mockup.label(o, "Glassworks")
            assertEquals("no words cut", line.text.length, line.layout.getLineEnd(line.lineCount - 1))
            assertTrue("all lines show: ${line.layout.height} in ${line.height}", line.layout.height + line.textSize / 2 <= line.height)
            assertTrue("on the screen: ${line.top}..${line.bottom} of $h", line.bottom < h)
            assertTrue("below the name: ${word.bottom}, ${line.top}", word.bottom <= line.top)
        }
    }

    @Test
    fun anotherHomeAssistantIsMentionedOnALineOfItsOwn() {
        val o = overlay()
        val s = LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 10_000)
        o.show(s)
        after(3_000)
        assertFalse("another Home Assistant" in o.lineText)
        o.show(s.copy(other = true))
        after(3_000)
        assertEquals("There's another Home Assistant on your network. You can switch to it in this panel's settings.", o.lineText.lines().last())
        assertEquals(2, o.lineText.lines().size)
    }

    @Test
    fun unreachableCountsDown() {
        val s = LoadingOverlay.State.Unreachable("homeassistant.local", retryAt = 10_000)
        assertEquals("Trying again in 4 s · homeassistant.local", LoadingOverlay.unreachableLine(s, 6_000))
        assertEquals("Trying again… · homeassistant.local", LoadingOverlay.unreachableLine(s, 10_500))
        assertEquals("Trying again in 1 s", LoadingOverlay.unreachableLine(s.copy(host = ""), 9_200))
    }

    /** "Not allowed" on wide (S1 landscape) and narrow (portrait) panels: both buttons fit cleanly, no overlap. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun deniedScreenFitsBothButtonsWideAndNarrow() {
        val dir = System.getProperty("s1.mockupDir")?.let { java.io.File(it).apply { mkdirs() } }
        var primaryClicks = 0
        var secondaryClicks = 0
        val denied = LoadingOverlay.State.Offline(
            title = "Not allowed",
            detail = "Home Assistant isn't allowing this account: User is not active",
            action = "Try again",
            secondaryAction = "Use another account",
        )
        for ((name, dims, floor) in listOf(
            Triple("denied-panel-wide.png", 1440 to 720, 0f),
            Triple("denied-panel-narrow.png", 720 to 1280, 1.5f),
        )) {
            val (w, h) = dims
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = floor).apply {
                onAction = { primaryClicks++ }
                onSecondaryAction = { secondaryClicks++ }
            }
            o.show(denied)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, w, h)
            val line = Mockup.label(o, o.lineText)
            line.requestLayout()
            Mockup.layout(o, w, h)
            val word = Mockup.label(o, LoadingOverlay.WORDMARK)
            val retryBtn = Mockup.label(o, "Try again")
            val switchBtn = Mockup.label(o, "Use another account")
            assertEquals("Try again visible", android.view.View.VISIBLE, retryBtn.visibility)
            assertEquals("Use another account visible", android.view.View.VISIBLE, switchBtn.visibility)
            assertTrue("line fits: ${line.bottom} < $h", line.bottom < h)
            assertEquals("no line truncation", o.lineText.length, line.layout.getLineEnd(line.lineCount - 1))
            for (btn in listOf(retryBtn, switchBtn)) {
                assertTrue("${btn.text} in x: ${btn.left}..${btn.right} of $w", btn.left >= 0 && btn.right <= w)
                assertTrue("${btn.text} below wordmark: ${word.bottom} <= ${btn.top}", word.bottom <= btn.top)
                assertTrue("${btn.text} above line: ${btn.bottom} <= ${line.top}", btn.bottom <= line.top)
            }
            val overlaps = retryBtn.left < switchBtn.right && switchBtn.left < retryBtn.right &&
                retryBtn.top < switchBtn.bottom && switchBtn.top < retryBtn.bottom
            assertFalse("buttons must not overlap on $name", overlaps)
            retryBtn.performClick()
            switchBtn.performClick()
            if (dir != null) {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                o.draw(android.graphics.Canvas(bmp))
                java.io.File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertEquals(2, primaryClicks)
        assertEquals(2, secondaryClicks)
    }

    /** 480x480: the NSPanel Pro (gen 2) at its own scale and any other square panel at Android's 160 dpi, and once with larger buttons. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-land-mdpi")
    @Test fun deniedLongWordsFitOnTheSmallestPanel() { for (floor in listOf(0f, 1.1f)) deniedLongWords(480, 480, floor, "480x480-$floor") }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h320dp-land-hdpi")
    @Test fun deniedLongWordsFitOnTheSmallestPanelWithLargerButtons() = deniedLongWords(480, 480, 1.1f, "480x480-hdpi")

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun deniedLongWordsFitOnTheS1() = deniedLongWords(1440, 720, 0f, "1440x720")

    /** However much Home Assistant says, and in the languages with the longest buttons, nothing lies over anything else. */
    private fun deniedLongWords(w: Int, h: Int, floor: Float, at: String) {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        fun check(what: String, reason: String) {
            val s = LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage(reason), auth.deniedRetry(), auth.deniedSwitchAccount())
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = floor)
            o.show(s)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, w, h)
            val line = Mockup.label(o, o.lineText)
            line.requestLayout() // a new size set the text's size: a screen makes a second pass then
            Mockup.layout(o, w, h)
            Mockup.dir?.let { dir ->
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                o.draw(android.graphics.Canvas(b))
                java.io.File(dir).mkdirs()
                java.io.File(dir, "denied-panel-$what-$at.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val shown = listOf(Mockup.label(o, LoadingOverlay.WORDMARK), Mockup.label(o, s.action!!), Mockup.label(o, s.secondaryAction!!), line)
            for (v in shown) assertTrue("$what $at: ${v.text} at ${v.left},${v.top}..${v.right},${v.bottom}", v.left >= 0 && v.top >= 0 && v.right <= w && v.bottom <= h)
            for ((n, a) in shown.withIndex()) for (b in shown.drop(n + 1)) {
                assertFalse("$what $at: ${a.text} (${a.top}..${a.bottom}) over ${b.text} (${b.top}..${b.bottom})", a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom)
            }
            for (b in shown.subList(1, 3)) assertEquals("$what $at: the whole of ${b.text}", b.text.length, b.layout.getLineEnd(b.lineCount - 1))
        }
        try {
            check("long", "Denied:\r\n\t" + "made up words ".repeat(143))
            for (language in listOf("de", "pl", "pt-BR")) {
                dev.glassworks.i18n.Language.setProfile(language)
                check(language, "User is not active")
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
        }
    }

    /** #4926: on 480x480 without a boot scale floor, the words stay readable while the mark and wordmark stay put. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun smallSquareKeepsReadableWordsAndUnchangedLogo() {
        Mockup.interFromSources()
        fun check(w: Int, h: Int, floor: Float, expectedBootScale: Float, expectedLineScale: Float) {
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = floor)
            o.show(loading)
            o.previewBoot(0)
            Mockup.layout(o, w, h)
            val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
            val word = Mockup.label(o, LoadingOverlay.WORDMARK)
            val bootRect = listOf(stack.left, stack.top, stack.right, stack.bottom, word.left, word.top, word.right, word.bottom)
            val bootWordSize = word.textSize
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, w, h)
            val line = Mockup.label(o, o.lineText)
            assertEquals("logo and wordmark stay put after boot handoff ($w x $h floor=$floor)", bootRect, listOf(stack.left, stack.top, stack.right, stack.bottom, word.left, word.top, word.right, word.bottom))
            assertEquals("wordmark size stays put ($w x $h floor=$floor)", bootWordSize, word.textSize, 0f)
            val viewH = h / expectedBootScale
            val lockTop = (viewH - (150f + 22f + 46f * 1.5f)) / 2f
            val expectedStackSide = (150f * expectedBootScale).toInt()
            val expectedSx = (w / 2f - 150f / 2f * expectedBootScale).toInt()
            val expectedSy = (lockTop * expectedBootScale).toInt()
            val expectedWordTop = ((lockTop + 150f + 22f) * expectedBootScale).toInt()
            assertEquals("stack side ($w x $h floor=$floor)", expectedStackSide, stack.width)
            assertEquals("stack left ($w x $h floor=$floor)", expectedSx, stack.left)
            assertEquals("stack top ($w x $h floor=$floor)", expectedSy, stack.top)
            assertEquals("word top ($w x $h floor=$floor)", expectedWordTop, word.top)
            assertEquals("word size ($w x $h floor=$floor)", 46f * expectedBootScale, word.textSize, 0.01f)
            assertEquals("line size ($w x $h floor=$floor)", 14f * expectedLineScale, line.textSize, 0.01f)
            assertTrue("line readable ($w x $h floor=$floor): ${line.textSize}", line.textSize >= 14f)
        }
        check(480, 480, floor = 0f, expectedBootScale = 0.5f, expectedLineScale = 1.1f)
        check(480, 480, floor = 1.1f, expectedBootScale = 1.1f, expectedLineScale = 1.1f)
        check(1440, 720, floor = 0f, expectedBootScale = 1.5f, expectedLineScale = 1.5f)
        check(1280, 800, floor = 0f, expectedBootScale = 1280f / 960f, expectedLineScale = 1280f / 960f)
        check(1080, 1920, floor = 0f, expectedBootScale = 1.125f, expectedLineScale = 1.125f)
        check(750, 1334, floor = 1.5f, expectedBootScale = 1.5f, expectedLineScale = 1.5f)
    }

    /** #4926: every state fits on 480x480 without overlap or clipping across languages and 1.3x font scale. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun everyStateFitsOnSmallSquareMdpi() = assertAllStatesFit(480, 480, "mdpi")

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h320dp-land-hdpi")
    @Test
    fun everyStateFitsOnSmallSquareHdpi() = assertAllStatesFit(480, 480, "hdpi")

    private fun assertAllStatesFit(w: Int, h: Int, densityTag: String) {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        try {
            for (fontScale in listOf(1f, 1.3f)) {
                org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
                for (lang in listOf("en", "de", "es", "fr", "pt-BR")) {
                    dev.glassworks.i18n.Language.setProfile(lang)
                    val now = SystemClock.elapsedRealtime()
                    val cases = listOf(
                        "connecting" to LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"),
                        "wifi" to LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false),
                        "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
                        "wifi-off" to LoadingOverlay.State.Offline(OfflineText.WIFI_OFF_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
                        "no-bt" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.noBluetooth("Bluetooth didn't start", "Aqara settings"), OfflineText.SETUP_ACTION),
                        "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L),
                        "unreachable-retrying" to LoadingOverlay.State.Unreachable("homeassistant.local", now),
                        "unreachable-other" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L, other = true),
                        "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("User is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
                        "denied-long" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("Denied: " + "word ".repeat(80)), auth.deniedRetry(), auth.deniedSwitchAccount()),
                    )
                    for ((label, s) in cases) {
                        val tag = "$densityTag font=$fontScale lang=$lang state=$label"
                        val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
                        o.show(s)
                        o.previewBoot(LoadingOverlay.BOOT_END_MS)
                        Mockup.layout(o, w, h)
                        val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                        val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                        val line = Mockup.label(o, o.lineText)
                        val minScale = maxOf(1.1f, o.resources.displayMetrics.density)
                        val minPx = if (label == "no-bt" && o.resources.displayMetrics.density > 1.1f && fontScale > 1f) 14f * 1.1f else 14f * minScale * fontScale
                        assertTrue("$tag: readable textSize=${line.textSize} < $minPx", line.textSize >= minPx - 0.01f)
                        val visible = buildList<android.view.View> {
                            if (stack.width > 0 && stack.height > 0) add(stack)
                            add(word); add(line)
                            if (s is LoadingOverlay.State.Offline) {
                                s.action?.let { add(Mockup.label(o, it)) }
                                s.secondaryAction?.let { add(Mockup.label(o, it)) }
                            }
                        }
                        for (v in visible) {
                            assertTrue(
                                "$tag: ${v.javaClass.simpleName} out of bounds ${v.left},${v.top}..${v.right},${v.bottom} in ${w}x${h}",
                                v.left >= 0 && v.top >= 0 && v.right <= w && v.bottom <= h,
                            )
                        }
                        for ((i, a) in visible.withIndex()) for (b in visible.drop(i + 1)) {
                            val overlaps = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
                            assertFalse(
                                "$tag: ${a.javaClass.simpleName}(${a.left},${a.top}..${a.right},${a.bottom}) overlaps ${b.javaClass.simpleName}(${b.left},${b.top}..${b.right},${b.bottom})",
                                overlaps,
                            )
                        }
                        val layout = checkNotNull(line.layout) { "$tag: missing line layout" }
                        assertTrue("$tag: vertical clip layout=${layout.height} > view=${line.height}", layout.height <= line.height)
                        for (i in 0 until layout.lineCount) {
                            val lineWidth = layout.getLineMax(i)
                            assertTrue("$tag: line $i width=$lineWidth > viewWidth=${line.width}", lineWidth <= line.width + 1f)
                            val visualMargin = (w - lineWidth) / 2f
                            assertTrue("$tag: line $i cramped to edges (margin=$visualMargin)", visualMargin >= 16f)
                        }
                        if (label != "denied-long") {
                            assertEquals("$tag: line truncated", o.lineText.length, layout.getLineEnd(layout.lineCount - 1))
                            for (i in 0 until layout.lineCount) assertEquals("$tag: line $i ellipsized", 0, layout.getEllipsisCount(i))
                        }
                        if (s is LoadingOverlay.State.Offline) {
                            for (btnText in listOfNotNull(s.action, s.secondaryAction)) {
                                val btn = Mockup.label(o, btnText)
                                val bl = checkNotNull(btn.layout)
                                assertEquals("$tag: button '$btnText' truncated", btnText.length, bl.getLineEnd(bl.lineCount - 1))
                                for (i in 0 until bl.lineCount) assertEquals("$tag: button '$btnText' ellipsized", 0, bl.getEllipsisCount(i))
                            }
                        }
                    }
                }
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** #4926: Aqara S1 (1440x720, floor 0, hdpi) at fontScale 1.0 equals main in every state (fixed main numbers). */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test
    fun s1MatchesMainNumbersAtDefaultFontScale() {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        val now = SystemClock.elapsedRealtime()
        val states = listOf(
            "connecting" to loading,
            "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L),
            "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("Login is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
        )
        for ((name, s) in states) {
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
            o.show(s)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, 1440, 720)
            val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
            val word = Mockup.label(o, LoadingOverlay.WORDMARK)
            val line = Mockup.label(o, o.lineText)
            assertEquals("S1 $name line textSize", 21f, line.textSize, 0f)
            assertEquals("S1 $name lineCount", 1, line.layout.lineCount)
            assertEquals("S1 $name line width", 1440, line.width)
            assertEquals("S1 $name line top", 650, line.top)
            assertEquals("S1 $name line bottom", 683, line.bottom)
            assertEquals("S1 $name stack rect", listOf(607, 179, 832, 404), listOf(stack.left, stack.top, stack.right, stack.bottom))
            assertEquals("S1 $name word rect", listOf(0, 437, 1440, 540), listOf(word.left, word.top, word.right, word.bottom))
        }
        // Offline no-Bluetooth wraps to 2 lines (width 1238 = 1440 * 0.86); only word/stack lift differs from main
        // under the unified button-gap rule because main left < 18 px around the button.
        val noBt = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
        noBt.show(LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.noBluetooth("Bluetooth didn't start", "Aqara settings"), OfflineText.SETUP_ACTION))
        noBt.previewBoot(LoadingOverlay.BOOT_END_MS)
        Mockup.layout(noBt, 1440, 720)
        val noBtLine = Mockup.label(noBt, noBt.lineText)
        assertEquals("S1 noBt line textSize", 21f, noBtLine.textSize, 0f)
        assertEquals("S1 noBt lineCount", 2, noBtLine.layout.lineCount)
        assertEquals("S1 noBt wrap width", 1238, noBtLine.width)
    }

    /** #4926: a long host name on the S1 while connecting keeps main's single-line, un-ellipsized layout. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @Test
    fun longHostOnS1ConnectingMatchesMain() {
        Mockup.interFromSources()
        val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
        o.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "a".repeat(80) + ".local"))
        o.previewBoot(LoadingOverlay.BOOT_END_MS)
        Mockup.layout(o, 1440, 720)
        val line = Mockup.label(o, o.lineText)
        assertEquals(21f, line.textSize, 0f)
        assertEquals(1, line.maxLines)
        assertEquals(1, line.layout.lineCount)
        assertEquals(null, line.ellipsize)
        assertEquals(1440, line.width)
        assertEquals(650, line.top)
        assertEquals(683, line.bottom)
    }

    /** #4926: NSPanel Pro 120 (750x1334, floor 1.5) matches main numbers at fontScale 1.0 and 1.3. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    @Test
    fun nsPanel120MatchesMainAtFontScale10And13() {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        val now = SystemClock.elapsedRealtime()
        val states = listOf(
            "connecting" to loading,
            "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L),
            "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("Login is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
        )
        try {
            for (fs in listOf(1f, 1.3f)) {
                org.robolectric.RuntimeEnvironment.setFontScale(fs)
                for ((name, s) in states) {
                    val o = LoadingOverlay(Mockup.activity(), scaleFloor = 1.5f)
                    o.show(s)
                    o.previewBoot(LoadingOverlay.BOOT_END_MS)
                    Mockup.layout(o, 750, 1334)
                    val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                    val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                    val line = Mockup.label(o, o.lineText)
                    assertEquals("120 fs=$fs $name line textSize", 21f, line.textSize, 0f)
                    assertEquals("120 fs=$fs $name stack rect", listOf(262, 486, 487, 711), listOf(stack.left, stack.top, stack.right, stack.bottom))
                    assertEquals("120 fs=$fs $name word rect", listOf(0, 744, 750, 847), listOf(word.left, word.top, word.right, word.bottom))
                    if (name == "connecting") {
                        assertEquals("120 fs=$fs $name lineCount", 1, line.layout.lineCount)
                        assertEquals("120 fs=$fs $name line width", 750, line.width)
                        assertEquals("120 fs=$fs $name line top", 1264, line.top)
                        assertEquals("120 fs=$fs $name line bottom", 1297, line.bottom)
                    } else if (name == "unreachable") {
                        // #2664: breaks cleanly at " · " when wider than 86% of the 750 px screen.
                        assertEquals("120 fs=$fs $name wrap width", 645, line.width)
                        assertEquals("120 fs=$fs $name lineCount", 2, line.layout.lineCount)
                        assertEquals("120 fs=$fs $name first half", LoadingOverlay.UNREACHABLE, o.lineText.lines().first())
                    } else {
                        assertEquals("120 fs=$fs $name wrap width", 645, line.width)
                        assertEquals("120 fs=$fs $name lineCount", 2, line.layout.lineCount)
                    }
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** #4926: NSPanel Pro gen 2 (480x480, floor 1.1) matches main numbers at fontScale 1.0 and 1.3 (except point 4 gap fix on 1-button Offline). */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun nsPanelGen2MatchesMainAtFontScale10And13() {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        val now = SystemClock.elapsedRealtime()
        val states = listOf(
            "connecting" to loading,
            "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L),
            "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("Login is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
        )
        try {
            for (fs in listOf(1f, 1.3f)) {
                org.robolectric.RuntimeEnvironment.setFontScale(fs)
                for ((name, s) in states) {
                    val o = LoadingOverlay(Mockup.activity(), scaleFloor = 1.1f)
                    o.show(s)
                    o.previewBoot(LoadingOverlay.BOOT_END_MS)
                    Mockup.layout(o, 480, 480)
                    val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                    val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                    val line = Mockup.label(o, o.lineText)
                    assertEquals("gen2 fs=$fs $name line textSize", 15.4f, line.textSize, 0.01f)
                    assertEquals("gen2 fs=$fs $name word textSize", 50.6f, word.textSize, 0.01f)
                    if (name == "connecting") {
                        assertEquals("gen2 fs=$fs $name lineCount", 1, line.layout.lineCount)
                        assertEquals("gen2 fs=$fs $name line width", 480, line.width)
                        assertEquals("gen2 fs=$fs $name line top", 428, line.top)
                        assertEquals("gen2 fs=$fs $name line bottom", 452, line.bottom)
                        assertEquals("gen2 fs=$fs $name stack rect", listOf(157, 107, 322, 272), listOf(stack.left, stack.top, stack.right, stack.bottom))
                        assertEquals("gen2 fs=$fs $name word rect", listOf(0, 296, 480, 371), listOf(word.left, word.top, word.right, word.bottom))
                    } else if (name == "unreachable") {
                        // #2664: breaks cleanly at " · " instead of cutting off the host on 480x480.
                        assertEquals("gen2 fs=$fs $name wrap width", 412, line.width)
                        assertEquals("gen2 fs=$fs $name lineCount", 2, line.layout.lineCount)
                        assertEquals("gen2 fs=$fs $name first half", LoadingOverlay.UNREACHABLE, o.lineText.lines().first())
                        assertEquals("gen2 fs=$fs $name stack rect", listOf(157, 107, 322, 272), listOf(stack.left, stack.top, stack.right, stack.bottom))
                        assertEquals("gen2 fs=$fs $name word rect", listOf(0, 296, 480, 371), listOf(word.left, word.top, word.right, word.bottom))
                    } else {
                        assertEquals("gen2 fs=$fs $name wrap width", 412, line.width)
                        assertEquals("gen2 fs=$fs $name lineCount", 2, line.layout.lineCount)
                        // Offline (1 button) is the point-4 state where main's 46 px space was smaller than the
                        // 49..55 px button; Denied (2 buttons) keeps main's exact gap (13 px) and lifted layout.
                        val btn = Mockup.label(o, (s as LoadingOverlay.State.Offline).action!!)
                        assertTrue("gen2 fs=$fs $name gap above button >= 13", btn.top - word.bottom >= 13)
                        val lastBtn = s.secondaryAction?.let { Mockup.label(o, it) } ?: btn
                        assertTrue("gen2 fs=$fs $name gap below button >= 13", line.top - lastBtn.bottom >= 13)
                    }
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** #4926: 1080x1920 at dense phone densities (2.0 and 2.625) enlarges status words while keeping logo at 1.125. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    @Test
    fun upright1080Density20IsReadableAndFits() = assertDenseUprightFits(2.0f)

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w411dp-h731dp-port-420dpi")
    @Test
    fun upright1080Density2625IsReadableAndFits() = assertDenseUprightFits(2.625f)

    private fun assertDenseUprightFits(expectedDensity: Float) {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        val now = SystemClock.elapsedRealtime()
        val states = listOf(
            "connecting" to loading,
            "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", now + 15_000L),
            "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("User is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
        )
        for ((name, s) in states) {
            val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
            assertEquals(expectedDensity, o.resources.displayMetrics.density, 0.01f)
            o.show(s)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(o, 1080, 1920)
            val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
            val word = Mockup.label(o, LoadingOverlay.WORDMARK)
            val line = Mockup.label(o, o.lineText)
            assertEquals("1080@${expectedDensity} $name stack width", (150 * 1.125f).toInt(), stack.width)
            assertEquals("1080@${expectedDensity} $name word size", 46f * 1.125f, word.textSize, 0.01f)
            assertEquals("1080@${expectedDensity} $name line size", 14f * expectedDensity, line.textSize, 0.05f)
            val visible = buildList<android.view.View> {
                add(stack); add(word); add(line)
                if (s is LoadingOverlay.State.Offline) {
                    s.action?.let { add(Mockup.label(o, it)) }
                    s.secondaryAction?.let { add(Mockup.label(o, it)) }
                }
            }
            for (v in visible) assertTrue("1080@${expectedDensity} $name in bounds", v.left >= 0 && v.top >= 0 && v.right <= 1080 && v.bottom <= 1920)
            for ((i, a) in visible.withIndex()) for (b in visible.drop(i + 1)) {
                assertFalse("1080@${expectedDensity} $name no overlap", a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom)
            }
            assertEquals("1080@${expectedDensity} $name no truncation", o.lineText.length, line.layout.getLineEnd(line.layout.lineCount - 1))
        }
    }

    /** #4926: countdown from 12 to 0 keeps the same line count and logo position, breaking cleanly at " · ". */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun countdownBreaksBetweenHalvesAndStaysSteady() {
        Mockup.interFromSources()
        try {
            for (fs in listOf(1f, 1.3f)) {
                org.robolectric.RuntimeEnvironment.setFontScale(fs)
                for (lang in listOf("en", "de", "pt-BR", "fr")) {
                    dev.glassworks.i18n.Language.setProfile(lang)
                    val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
                    val start = SystemClock.elapsedRealtime()
                    val retryAt = start + 12_000L
                    o.show(LoadingOverlay.State.Unreachable("homeassistant.local", retryAt))
                    o.previewBoot(LoadingOverlay.BOOT_END_MS)
                    Mockup.layout(o, 480, 480)
                    val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                    val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                    val line = Mockup.label(o, o.lineText)
                    val initialLines = line.layout.lineCount
                    val initialStack = listOf(stack.left, stack.top, stack.right, stack.bottom)
                    val initialWord = listOf(word.left, word.top, word.right, word.bottom)
                    val initialLineTop = line.top
                    for (sec in 12 downTo 0) {
                        val tag = "countdown fs=$fs lang=$lang sec=$sec"
                        val text = o.lineText
                        val parts = text.split('\n')
                        assertEquals("$tag: first half is UNREACHABLE", LoadingOverlay.UNREACHABLE, parts.first())
                        assertFalse("$tag: dot dropped at break", parts.first().endsWith("·") || parts[1].startsWith("·"))
                        assertEquals("$tag: line count unchanged", initialLines, line.layout.lineCount)
                        assertEquals("$tag: stack unchanged", initialStack, listOf(stack.left, stack.top, stack.right, stack.bottom))
                        assertEquals("$tag: word unchanged", initialWord, listOf(word.left, word.top, word.right, word.bottom))
                        assertEquals("$tag: lineTop unchanged", initialLineTop, line.top)
                        if (sec > 0) {
                            after(1_000)
                            Mockup.layout(o, 480, 480)
                        }
                    }
                }
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** #4926: 1-button and 2-button states at 480x480 keep at least 20 px gaps in all languages at fontScale 1.0 and 1.3. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun smallSquareButtonsKeepClearGaps() {
        Mockup.interFromSources()
        val auth = dev.glassworks.auth.HaAuth
        try {
            for (fs in listOf(1f, 1.3f)) {
                org.robolectric.RuntimeEnvironment.setFontScale(fs)
                for (lang in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                    dev.glassworks.i18n.Language.setProfile(lang)
                    val cases = listOf(
                        "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
                        "denied" to LoadingOverlay.State.Offline(auth.deniedTitle(), auth.deniedMessage("User is not active"), auth.deniedRetry(), auth.deniedSwitchAccount()),
                    )
                    for ((name, s) in cases) {
                        val tag = "gaps fs=$fs lang=$lang state=$name"
                        val o = LoadingOverlay(Mockup.activity(), scaleFloor = 0f)
                        o.show(s)
                        o.previewBoot(LoadingOverlay.BOOT_END_MS)
                        Mockup.layout(o, 480, 480)
                        val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                        val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                        val line = Mockup.label(o, o.lineText)
                        val primary = Mockup.label(o, s.action!!)
                        val secondary = s.secondaryAction?.let { Mockup.label(o, it) }
                        val topBtn = if (secondary != null && secondary.top < primary.top) secondary else primary
                        val bottomBtn = if (secondary != null && secondary.bottom > primary.bottom) secondary else primary
                        assertTrue("$tag: gap above button (${topBtn.top - word.bottom} < 20)", topBtn.top - word.bottom >= 20)
                        assertTrue("$tag: gap below button (${line.top - bottomBtn.bottom} < 20)", line.top - bottomBtn.bottom >= 20)
                        if (secondary != null && primary.bottom <= secondary.top) {
                            assertTrue("$tag: gap between stacked buttons (${secondary.top - primary.bottom} < 20)", secondary.top - primary.bottom >= 20)
                        }
                        assertEquals("$tag: stack lifted without shrinking", 75, stack.width)
                    }
                }
            }
        } finally {
            dev.glassworks.i18n.Language.reset()
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** #2664: floor frames break "Can't reach…" at " · " with steady line count when too wide, and stay one line when it fits. */
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    @Test
    fun floorFrameCountdownBreaksAtDotAndStaysSteady() {
        Mockup.interFromSources()
        try {
            // NSPanel Pro gen 2 (480x480, floor 1.1): breaks cleanly at " · ", never cuts the host, steady across 12..0.
            for (lang in listOf("en", "de", "pt-BR")) {
                dev.glassworks.i18n.Language.setProfile(lang)
                val o = LoadingOverlay(Mockup.activity(), scaleFloor = 1.1f)
                val retryAt = SystemClock.elapsedRealtime() + 12_000L
                o.show(LoadingOverlay.State.Unreachable("homeassistant.local", retryAt))
                o.previewBoot(LoadingOverlay.BOOT_END_MS)
                Mockup.layout(o, 480, 480)
                val stack = (0 until o.childCount).map { o.getChildAt(it) }.single { it is dev.glassworks.ui.StackView }
                val word = Mockup.label(o, LoadingOverlay.WORDMARK)
                val line = Mockup.label(o, o.lineText)
                val initialLines = line.layout.lineCount
                val initialStack = listOf(stack.left, stack.top, stack.right, stack.bottom)
                val initialWord = listOf(word.left, word.top, word.right, word.bottom)
                val initialLineTop = line.top
                assertEquals("gen2 $lang textSize unchanged", 15.4f, line.textSize, 0.01f)
                for (sec in 12 downTo 0) {
                    val tag = "gen2 countdown lang=$lang sec=$sec"
                    val parts = o.lineText.split('\n')
                    assertEquals("$tag: first half is UNREACHABLE", LoadingOverlay.UNREACHABLE, parts.first())
                    assertFalse("$tag: dot dropped at break", parts.first().endsWith("·") || parts[1].startsWith("·"))
                    assertEquals("$tag: full host visible", o.lineText.length, line.layout.getLineEnd(line.layout.lineCount - 1))
                    for (i in 0 until line.layout.lineCount) assertEquals("$tag: line $i not ellipsized", 0, line.layout.getEllipsisCount(i))
                    assertEquals("$tag: steady line count", initialLines, line.layout.lineCount)
                    assertEquals("$tag: steady stack", initialStack, listOf(stack.left, stack.top, stack.right, stack.bottom))
                    assertEquals("$tag: steady word", initialWord, listOf(word.left, word.top, word.right, word.bottom))
                    assertEquals("$tag: steady lineTop", initialLineTop, line.top)
                    if (sec > 0) {
                        after(1_000)
                        Mockup.layout(o, 480, 480)
                    }
                }
            }
            // Shelly X1i (720x720, floor 1.1): English countdown fits on one line and stays untouched.
            dev.glassworks.i18n.Language.setProfile("en")
            val x1i = LoadingOverlay(Mockup.activity(), scaleFloor = 1.1f)
            x1i.show(LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 12_000L))
            x1i.previewBoot(LoadingOverlay.BOOT_END_MS)
            Mockup.layout(x1i, 720, 720)
            val x1iLine = Mockup.label(x1i, x1i.lineText)
            assertEquals("X1i stays 1 line", 1, x1iLine.layout.lineCount)
            assertEquals("X1i stays full width", 720, x1iLine.width)
            assertEquals("X1i textSize unchanged", 15.4f, x1iLine.textSize, 0.01f)
            assertFalse("X1i keeps dot on single line", '\n' in x1i.lineText)
        } finally {
            dev.glassworks.i18n.Language.reset()
        }
    }
}
