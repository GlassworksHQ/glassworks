package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.drawable.PictureDrawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.ScrollView
import dev.glassworks.discovery.NoHome
import dev.glassworks.frame.Frame
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Setup in each shape it has a layout for, and with letters twice their size (#1878): on every scene nothing is cut or
 * lies over anything else, the way on is on screen, and a screen reader has a name for all that takes a tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupShapesTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { RuntimeEnvironment.setFontScale(1f); SetupLight.now = SetupLight.BRAND }

    private fun walk(w: Int, h: Int, letters: Float = 1f, allTilesFit: Boolean = false, frame: (Context) -> Frame = { TestFrames.tablet(it) }) {
        RuntimeEnvironment.setFontScale(letters)
        val seen = ArrayList<String>()
        val wrong = ArrayList<String>()
        SetupScenes(w, h, frame) { name, s ->
            seen += name
            if (allTilesFit && name == "08-panes") assertFalse("all eight choices fit under the shard notice", SetupEyes.scroll(s).canScrollVertically(1))
            for (check in listOf(::whole, ::wayOn, ::spoken, ::nothingCut, ::wrongIsSeen, ::arrowIsFree, ::shardsAreExplained)) try { check(name, s, w, h) } catch (e: AssertionError) { wrong += e.message.orEmpty() }
        }.all()
        assertEquals(emptyList<String>(), wrong)
        assertEquals("every scene: $seen", SetupScenes.COUNT, seen.size)
    }

    private fun whole(at: String, s: View, w: Int, h: Int) = SetupEyes.assertWhole(at, s, w, h)

    /** The button that goes on is whole on the screen, not under its edge or its scroll. */
    private fun wayOn(at: String, s: View, w: Int, h: Int) {
        val go = SetupEyes.go(s)
        assertEquals("$at has a button that goes on", at.substringBefore('-') !in byThemselves, go != null)
        if (go == null) return
        assertTrue("$at: '${go.text}' is whole on the screen", SetupEyes.whole(s, go))
    }

    /** The scenes that go on by themselves, or by something on a row or on a phone. */
    private val byThemselves = setOf("02a", "02b", "02d", "02e", "02f", "02g", "02i", "02m", "03", "03b", "03f", "03g", "05", "05b", "05c", "05d", "05e", "05f", "06", "07", "14")

    /** Only a list, or tiles, may be longer than the screen; everything else is there at once, at the usual size of letters. */
    private fun nothingCut(at: String, s: View, w: Int, h: Int) {
        if (s.resources.configuration.fontScale > 1f) {
            val controls = SetupEyes.views(s).filter { it !== s && it.isShown && it.isClickable }
            for (v in (SetupEyes.shown(s) + controls).distinct()) {
                if (v.layoutParams.height == 0 || SetupEyes.whole(s, v)) continue
                val scrolls = SetupEyes.up(v).drop(1).filterIsInstance<ScrollView>().toList()
                val was = scrolls.map { it.scrollY }
                try {
                    // A paragraph can be taller than the viewport. Both ends must be reachable.
                    for (bottom in listOf(false, true)) {
                        for (scroll in scrolls) {
                            val r = android.graphics.Rect().also { v.getDrawingRect(it); scroll.offsetDescendantRectToMyCoords(v, it) }
                            scroll.scrollTo(0, if (bottom) r.bottom - scroll.height else r.top)
                        }
                        val box = SetupEyes.box(s, v)
                        val seen = SetupEyes.seen(s, v)
                        assertTrue("$at: ${(v as? android.widget.TextView)?.text ?: v.javaClass.simpleName} only $seen of $box",
                            !seen.isEmpty && seen.width() == box.width() && (if (bottom) seen.bottom == box.bottom else seen.top == box.top))
                    }
                } finally {
                    scrolls.zip(was).forEach { (scroll, y) -> scroll.scrollTo(0, y) }
                }
            }
            return
        }
        if (at.substringBefore('-') in listOf("02a", "02b", "02d", "02e", "02f", "02g", "02m", "03f", "08", "09", "10", "10b", "10c", "11", "12", "13")) return
        val scroll = SetupEyes.scroll(s)
        assertTrue("$at: something is cut off", !scroll.canScrollVertically(1) && !scroll.canScrollVertically(-1))
    }

    /** What went wrong stands under the list or the field, and is in view as it comes: else nobody knows why nothing happened. */
    private fun wrongIsSeen(at: String, s: View, w: Int, h: Int) {
        val wrong = SetupEyes.shown(s).filter { t -> t.textSize < 24 * s.resources.displayMetrics.density * s.resources.configuration.fontScale && (t.text as? android.text.Spanned)?.getSpans(0, t.text.length, Any::class.java).orEmpty().any { it.javaClass.simpleName == "RoseDot" } }.toList()
        if (at.substringBefore('-') in listOf("02g", "02j", "03e")) assertEquals("$at says what went wrong", 1, wrong.size)
        for (t in wrong) assertTrue("$at: '${t.text}' is in view (${SetupEyes.seen(s, t)} of ${SetupEyes.box(s, t)})", SetupEyes.box(s, t).let { b -> SetupEyes.seen(s, t).let { it.top <= b.top + 1 && (it.bottom >= b.bottom - 1 || s.resources.configuration.fontScale > 1f && !it.isEmpty) } })
    }

    /** What a shard may do is read before one is picked: without a tap or a scroll, however large the letters. */
    private fun shardsAreExplained(at: String, s: View, w: Int, h: Int) {
        val says = when (at.substringBefore('-')) {
            "08" -> dev.glassworks.i18n.Catalog("onboarding")("onboarding.panes.shards", "one" to "Photos", "other" to "Intercom")
            "10b" -> dev.glassworks.i18n.Catalog("settings")("settings.shards.trust")
            else -> return
        }
        val line = SetupEyes.shown(s).singleOrNull { it.text.toString() == says }
        assertTrue("$at says '$says': ${SetupEyes.texts(s)}", line != null)
        assertTrue("$at: '$says' is whole (${SetupEyes.seen(s, line!!)} of ${SetupEyes.box(s, line)})", SetupEyes.whole(s, line))
    }

    /** What the radio reaches stands beside the back arrow, not where a finger goes for it. */
    private fun arrowIsFree(at: String, s: View, w: Int, h: Int) {
        val arrow = SetupEyes.views(s).firstOrNull { it.isShown && it is ImageView && it.isClickable } ?: return
        val r = android.graphics.RectF(SetupEyes.box(s, arrow))
        val tiles = SetupEyes.stage(s).around
        if (at.startsWith("10-") && s.resources.configuration.fontScale == 1f) assertEquals("$at: what the radio reaches", if (w >= h * 1.2f) 5 else if (w > h * .8f) 0 else 4, tiles.size) // the question takes their room on a square one
        for ((i, t) in tiles.withIndex()) {
            assertTrue("$at: a tile ($t) is on the back arrow ($r)", !android.graphics.RectF.intersects(t, r))
            for (o in tiles.drop(i + 1)) assertTrue("$at: two tiles lie over each other", !android.graphics.RectF.intersects(t, o))
        }
    }

    private fun spoken(at: String, s: View, w: Int, h: Int) {
        val dp = s.resources.displayMetrics.density
        for (v in SetupEyes.views(s).filter { it !== s && it.isShown && it.isClickable }) {
            val info = AccessibilityNodeInfo.obtain(v)
            v.onInitializeAccessibilityNodeInfo(info)
            val name = info.contentDescription ?: info.text ?: SetupEyes.shown(v).firstOrNull()?.text ?: (v as? EditText)?.hint
            assertTrue("$at: a ${v::class.java.simpleName} that takes a tap has a name", !name.isNullOrBlank())
            assertTrue("$at: '$name' is big enough for a finger (${v.width / dp} by ${v.height / dp})", v.height * SetupEyes.size(v) >= 47 * dp && v.width * SetupEyes.size(v) >= 47 * dp)
        }
        // What the scene is about is read as it comes.
        val title = SetupEyes.shown(s).filter { it.text.length > 1 }.maxByOrNull { it.textSize }!!
        assertTrue("$at: '${title.text}' is read out", SetupEyes.up(title).any { it.accessibilityLiveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE })
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theS1() = walk(1440, 720, allTilesFit = true) { TestFrames.s1() }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theS1WithLargeLetters() = walk(1440, 720, 2f) { TestFrames.s1() }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = walk(1280, 800)
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun smallTablet() = walk(1024, 600)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun tabletUpright() = walk(800, 1280)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = walk(480, 480)
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun aSquareWithAndroidsBar() = walk(480, 408) // what a Shelly X1i gives the app
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480WithLargeLetters() = walk(480, 480, 2f)
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun aSquareWithAndroidsBarAndLargeLetters() = walk(480, 408, 2f)
    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") fun square720() = walk(720, 720)
    @Test @Config(qualifiers = Mockup.PORTRAIT) fun portraitPanel() = walk(750, 1334)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = walk(720, 1600) { TestFrames.phone(it) }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phoneWithLargeLetters() = walk(720, 1600, 2f) { TestFrames.phone(it) }

    private fun german(walk: () -> Unit) { dev.glassworks.i18n.Language.setProfile("de"); try { walk() } finally { dev.glassworks.i18n.Language.setProfile(null) } }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theS1InGerman() = german { walk(1440, 720) { TestFrames.s1() } }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480InGerman() = german { walk(480, 480) }

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480InGermanWithLargeLetters() = german { walk(480, 480, 2f) }
    /** The least room there is with the longest words: a button may have to scroll there, but not what a shard may do. */
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun whatAShardMayDoWithTheLeastRoom() = german {
        RuntimeEnvironment.setFontScale(2f)
        var seen = 0
        SetupScenes(480, 408, { TestFrames.tablet(it) }) { name, s -> if (name.startsWith("08") || name.startsWith("10b")) { seen++; shardsAreExplained(name, s, 480, 408) } }.all()
        assertEquals(2, seen)
    }

    /** The screen draws setup every second or so. With no news that lays nothing out, and a screen reader hears nothing. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theSameSceneAgainChangesNothing() {
        val restless = ArrayList<String>()
        SetupScenes(1440, 720, { TestFrames.s1() }) { name, s ->
            s as SetupOverlay
            s.model?.let { m -> s.render(m); Mockup.idle(); Mockup.layout(s, 1440, 720); s.render(m); if (s.isLayoutRequested) restless += name }
        }.all()
        assertEquals(emptyList<String>(), restless)
    }

    /** While somebody types, the field, what's wrong with it and the button are all there over the keyboard, [keyboard] px high. */
    private fun typing(w: Int, h: Int, keyboard: Int, frame: (Context) -> Frame = { TestFrames.tablet(it) }) {
        val seen = ArrayList<String>()
        SetupScenes(w, h, frame) { name, s ->
            if (SetupEyes.views(s).none { it is EditText && it.isShown }) return@SetupScenes
            seen += name.substringBefore('-')
            (s as SetupOverlay).covered = keyboard
            Mockup.layout(s, w, h); Mockup.idle(); Mockup.layout(s, w, h)
            SetupEyes.arrowIsClear("$name, typing", s)
            val scroll = SetupEyes.scroll(s)
            assertTrue("$name: something is cut off", !scroll.canScrollVertically(1) && !scroll.canScrollVertically(-1))
            val go = SetupEyes.go(s)!!
            assertTrue("$name: '${go.text}' is whole", SetupEyes.whole(s, go))
            assertTrue("$name: '${go.text}' (${SetupEyes.box(s, go)}) is over the keyboard", SetupEyes.box(s, go).bottom <= h - keyboard)
            s.covered = 0
            Mockup.layout(s, w, h); Mockup.idle()
        }.all()
        assertEquals(listOf("02h", "02j", "03d") + List(NoHome.values().size + 1) { "03e" }, seen)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theKeyboardOnTheS1() = typing(1440, 720, 379) { TestFrames.s1() }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun theKeyboardOnTheS1InGerman() = german { typing(1440, 720, 379) { TestFrames.s1() } }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun theKeyboardOnASquare() = typing(480, 480, 240)

    /** Why an address didn't work is whole beside the address, with the way on, in every language: without a scroll. */
    private fun reasons(w: Int, h: Int, keyboard: Int = 0) {
        val wrong = ArrayList<String>()
        try {
            for (language in Languages.tags) {
                Language.setProfile(language)
                SetupScenes(w, h, { TestFrames.tablet(it) }) { name, s ->
                    if (!name.startsWith("03e")) return@SetupScenes
                    if (keyboard > 0) { (s as SetupOverlay).covered = keyboard; Mockup.layout(s, w, h); Mockup.idle(); Mockup.layout(s, w, h) }
                    for (check in listOf(::whole, ::wayOn, ::nothingCut, ::wrongIsSeen)) try { check(name, s, w, h) } catch (e: AssertionError) { wrong += "$language ${e.message}" }
                    if (keyboard > 0) { (s as SetupOverlay).covered = 0; Mockup.layout(s, w, h); Mockup.idle() }
                }.find()
            }
        } finally { Language.setProfile(null) }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun reasonsOnASquare() = reasons(480, 480)
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun reasonsOnASquareWithAndroidsBar() = reasons(480, 408)
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun reasonsOverTheKeyboardOnASquare() = reasons(480, 480, keyboard = 240)

    /** A slow panel keeps no picture of the step that goes, and has the new light at once. What it holds up comes without its way there. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aSlowPanelDrawsLess() {
        var spread = false
        fun pictures(slow: Boolean): Int {
            var most = 0
            spread = false
            SetupScenes(1440, 720, { TestFrames.s1() }) { _, _ -> }.apply {
                overlay.can = if (slow) SetupMove.QUIET else SetupMove.ALL
                watch = {
                    spread = spread || overlay.lampSpreads
                    most = maxOf(most, SetupEyes.views(overlay).filterIsInstance<ImageView>().count { it.isShown && it.drawable is PictureDrawable })
                }
            }.all()
            return most
        }
        assertEquals("a slow panel", 0, pictures(slow = true))
        assertTrue("the light has its new colors at once", !spread)
        SetupLight.now = SetupLight.BRAND // it turns again
        assertEquals("any other: the step that goes fades over the new one", 1, pictures(slow = false))
        assertTrue("and the new colors spread", spread)
    }
}
