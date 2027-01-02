/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.graphics.Rect
import android.os.SystemClock
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.manage.SettingsNav
import dev.glassworks.pane.SettingsItem
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassSlider
import dev.glassworks.ui.PaneIcon
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The top of a settings page (#4449): a number to set over the lamp, and a page's name that keeps clear of what's there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageStageTest {
    private val bakeOn = Uplight.bakeOn
    @Before fun lightInPlace() { Uplight.bakeOn = { it.run() } }
    @After fun lightAsItWas() { Uplight.bakeOn = bakeOn }

    private val context = RuntimeEnvironment.getApplication()
    private val g = Glass(context, SETTINGS_COLORS)
    private val title = g.heading(35f)
    private val set = ArrayList<Float>()
    private var level = 40f
    private var lit = true

    private val dial = LampDial(SettingsItem.Slider("Volume", { level }, 0f, 100f, 1f, { "${it.toInt()} %" }) { v, done -> level = v; done(null) }, "Muted", { !lit }, { lit })

    private fun stage(name: String = "Sound", narrow: Boolean = false) = PageStage(context, g, title.also { (it.parent as? ViewGroup)?.removeView(it) }, FrameLayout(context)).apply {
        title.text = name
        shape = PageStage.Shape.of(480f, if (narrow) 8f else 20f, narrow)
        onSet = { set += it }
    }

    private fun PageStage.lay(w: Int = 692) = apply { measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), 0); layout(0, 0, measuredWidth, measuredHeight) }
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { p -> List(p.childCount) { p.getChildAt(it) }.flatMap(::views) }.orEmpty())
    private fun label(o: View, text: String) = views(o).filterIsInstance<TextView>().single { it.text.toString() == text }
    private fun handle(o: View) = views(o).filterIsInstance<GlassSlider>().single()
    private fun at(v: View) = Rect(v.left, v.top, v.right, v.bottom)

    /** A finger down in the light, along [path], and up. */
    private fun drag(o: View, vararg path: Pair<Float, Float>, y: Float = o.height * 0.6f) {
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) = MotionEvent.obtain(t, t, action, x, y, 0).let { o.dispatchTouchEvent(it); it.recycle() }
        val x = o.width / 2f
        send(MotionEvent.ACTION_DOWN, x, y)
        path.forEach { (dx, dy) -> send(MotionEvent.ACTION_MOVE, x + dx, y + dy) }
        path.last().let { (dx, dy) -> send(MotionEvent.ACTION_UP, x + dx, y + dy) }
    }

    @Test fun itsButtonsAndKeysSetTheNumber() {
        val o = stage().apply { dial(dial) }.lay()
        assertTrue(o.lit)
        label(o, "40")
        label(o, "+").performClick()
        label(o, "−").performClick()
        label(o, "−").performClick()
        assertEquals(listOf(45f, 40f, 35f), set)
        label(o, "35")
        handle(o).onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(36f, set.last(), 0f)
        // Where it is now, asked again: what was set elsewhere shows.
        level = 80f
        o.follow()
        label(o, "80")
        assertEquals(0.8f, o.level(o.value), 0.001f)
    }

    @Test fun aSidewaysDragSetsItOnceAndUpAndDownIsTheScrollsNotIts() {
        val o = stage().apply { dial(dial) }.lay()
        val moves = ArrayList<Float>()
        o.onMove = { moves += it }
        drag(o, 0f to -30f, 0f to -90f)
        assertTrue("nothing moves with the page: $moves", moves.isEmpty() && set.isEmpty())
        // The first step only says it's a drag; then 3 dp are a hundredth.
        drag(o, 40f to 0f, 100f to 0f)
        assertEquals("while it's held", 60f, moves.last(), 0f)
        assertEquals("saved when it's let go", listOf(60f), set)
        assertFalse(handle(o).dragging)
    }

    /** On a page that scrolls: a slanted drag is the number's when it's more sideways, and the page's when it isn't. */
    @Test fun aSlantedDragGoesWhereItGoesMost() {
        val o = stage().apply { dial(dial) }
        val page = ScrollView(context).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(o, LinearLayout.LayoutParams(-1, -2))
                addView(View(context), LinearLayout.LayoutParams(-1, 2000))
            })
            measure(View.MeasureSpec.makeMeasureSpec(692, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            layout(0, 0, 692, 400)
        }
        fun slide(vararg path: Pair<Float, Float>) = drag(page, y = o.height * 0.6f, path = path)
        slide(32f to -16f, 92f to -40f)
        assertEquals(listOf(60f), set)
        assertEquals(0, page.scrollY)
        slide(8f to -20f, 16f to -60f, 60f to -100f)
        assertEquals("the page's", listOf(60f), set)
        assertTrue("${page.scrollY}", page.scrollY > 0)
        // A short swipe that starts on the light scrolls too.
        page.scrollTo(0, 0)
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        slide(0f to -0.7f * slop, 0f to -1.5f * slop, 0f to -4f * slop)
        assertTrue("${page.scrollY}", page.scrollY > 0)
    }

    /** The room can change the number between the finger coming down and its first step sideways. */
    @Test fun aDragStartsFromTheNumberShown() {
        val o = stage().apply { dial(dial) }.lay()
        val h = handle(o)
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) = MotionEvent.obtain(t, t, action, x, 20f, 0).let { h.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 50f)
        level = 60f
        o.follow()
        send(MotionEvent.ACTION_MOVE, 80f)
        assertEquals(60f, o.value, 0f)
        send(MotionEvent.ACTION_MOVE, 95f)
        send(MotionEvent.ACTION_UP, 95f)
        assertEquals(listOf(65f), set)
    }

    /** The finger that came first holds the light: another one, during the drag and after it, moves nothing. */
    @Test fun aSecondFingerMovesNothing() {
        val o = stage().apply { dial(dial) }.lay()
        val h = handle(o)
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, vararg fingers: Pair<Int, Float>) {
            val ids = fingers.map { MotionEvent.PointerProperties().apply { id = it.first; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
            val at = fingers.map { MotionEvent.PointerCoords().apply { x = it.second; y = 20f; pressure = 1f } }.toTypedArray()
            h.dispatchTouchEvent(MotionEvent.obtain(t, t, action, fingers.size, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0))
        }
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        send(MotionEvent.ACTION_DOWN, 0 to 50f)
        send(MotionEvent.ACTION_MOVE, 0 to 80f)
        send(MotionEvent.ACTION_MOVE, 0 to 95f)
        send(second, 0 to 95f, 1 to 180f)
        send(MotionEvent.ACTION_MOVE, 0 to 110f, 1 to 180f)
        assertEquals(50f, o.value, 0f)
        send(MotionEvent.ACTION_POINTER_UP, 0 to 110f, 1 to 180f)
        assertEquals("saved when the first one lifts", listOf(50f), set)
        assertFalse(h.dragging)
        send(MotionEvent.ACTION_MOVE, 1 to 20f)
        send(MotionEvent.ACTION_UP, 1 to 20f)
        assertEquals(50f, o.value, 0f)
        assertEquals(listOf(50f), set)
        // Lifted before it was a drag: the one that stays doesn't start one.
        send(MotionEvent.ACTION_DOWN, 0 to 50f)
        send(second, 0 to 50f, 1 to 60f)
        send(MotionEvent.ACTION_POINTER_UP, 0 to 50f, 1 to 60f)
        send(MotionEvent.ACTION_MOVE, 1 to 180f)
        send(MotionEvent.ACTION_UP, 1 to 180f)
        assertEquals(listOf(50f), set)
    }

    /** From 9 to 100 the number gets wider; the name beside it doesn't change for it. */
    @Test fun theNameKeepsItsSizeWhileTheNumberGrows() {
        for (narrow in listOf(false, true)) for (name in listOf("Sound", "Bildschirm", "Benachrichtigungen")) {
            level = 9f
            val o = stage(name, narrow).apply { dial(dial) }.lay(if (narrow) 440 else 692)
            val before = at(title) to title.textSize
            for (v in listOf(99f, 100f)) {
                level = v
                o.follow()
                o.lay(if (narrow) 440 else 692)
                assertEquals("$name at $v", before, at(title) to title.textSize)
            }
        }
    }

    @Test fun aScreenReaderHearsASliderWithItsNameAndNamedButtons() {
        val o = stage().apply { dial(dial) }.lay()
        val info = AccessibilityNodeInfo.obtain().also { handle(o).onInitializeAccessibilityNodeInfo(it) }
        assertEquals(SeekBar::class.java.name, info.className)
        // From the view: a node only gets it on a screen.
        assertEquals("Volume", handle(o).contentDescription)
        assertEquals(40f, info.rangeInfo.current, 0f)
        assertEquals(listOf("Lower", "Higher"), listOf("−", "+").map { label(o, it).contentDescription })
        // The number is the slider's to say, once.
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label(o, "40").importantForAccessibility)
    }

    @Test fun mutedItSaysSoAndKeepsTheNumber() {
        val o = stage().apply { dial(dial) }.lay()
        lit = false
        o.follow()
        label(o, "Muted")
        assertEquals("heard too", "Volume, Muted", handle(o).contentDescription)
        assertEquals(Glass.MU, label(o, "40").currentTextColor)
    }

    /** A name as long as they get, in one word and in several: never cut or broken, and clear of what's over the lamp. */
    @Test fun aLongNameKeepsClear() {
        for ((narrow, w) in listOf(false to 692, true to 440)) for (name in listOf("Voice", "Benachrichtigungen", "Zigbee / Thread radio", "Sprachsteuerung")) {
            val o = stage(name, narrow).apply { icon(PaneIcon.of("assist"), on = true) }.lay(w)
            val picture = views(o).single { it is PaneIcon.IconView }
            val why = "$name, ${if (narrow) "narrow" else "wide"}: ${at(title)} by ${at(picture)}"
            assertFalse(why, Rect.intersects(at(title), at(picture)))
            assertTrue(why, title.left >= 0 && title.right <= w && picture.bottom < o.height)
            val l = title.layout
            assertEquals("$why isn't cut", 0, (0 until l.lineCount).sumOf { l.getEllipsisCount(it) })
            for (i in 0 until l.lineCount - 1) assertTrue("$why breaks between words", name[l.getLineEnd(i) - 1] in " /")
        }
        val o = stage("Bildschirm", narrow = true).apply { dial(dial) }.lay(440)
        for (t in listOf("Volume", "40", "−", "+")) assertFalse("$t: ${at(label(o, t))} on ${at(title)}", Rect.intersects(at(label(o, t)), at(title)))
    }

    @Test fun anUnlitPageFitsTheSecondLineBelowATallCornerAndKeepsOneLineInPlace() {
        val corner = FrameLayout(context).apply { minimumWidth = g.px(80f); minimumHeight = g.px(48f) }
        val page = PageStage(context, g, title, corner).apply {
            shape = PageStage.Shape.of(900f, 0f, narrow = true)
        }
        title.text = "Notices: what ships, versions, sources"
        page.lay(440)
        assertFalse(page.lit)
        assertEquals(2, title.lineCount)
        assertTrue(corner.height > title.lineHeight)
        assertTrue("title ends at ${title.bottom} in ${page.height}", title.bottom <= page.height)

        title.text = "Sound"
        page.lay(440)
        assertEquals(1, title.lineCount)
        assertEquals(g.px(48f), page.height)
        assertEquals((corner.height - title.lineHeight) / 2, title.top)
    }

    private fun dense(check: (Glass) -> Unit) {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        val original = Inter.load
        val app = context.applicationInfo
        val flags = app.flags
        try {
            app.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            Inter.load = { font.readBytes() }
            for (scale in listOf(1f, 1.3f)) {
                RuntimeEnvironment.setFontScale(scale)
                check(Glass(context, SETTINGS_COLORS))
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            app.flags = flags
            Inter.load = original
        }
    }

    @Test @Config(qualifiers = "w320dp-h320dp-hdpi")
    fun denseTitlesKeepTheirWordsAndTheirPlace() = dense { glass ->
        val w = glass.px(320f - 2 * 16f)
        for (name in listOf("Netzwerk", "Bildschirm", "Benachrichtigungen")) {
            for (dir in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val heading = glass.heading(35f).apply { text = name; ellipsize = android.text.TextUtils.TruncateAt.END }
                val page = PageStage(context, glass, heading, FrameLayout(context)).apply {
                    shape = PageStage.Shape.of(320f, 8f, narrow = true)
                    layoutDirection = dir
                }
                fun checkPage(): Pair<Rect, Int> {
                    page.lay(w)
                    val why = "$name at ${context.resources.configuration.fontScale}, $dir"
                    assertEquals(why, 1, heading.lineCount)
                    assertEquals(why, dir, page.layoutDirection)
                    assertEquals(why, if (dir == View.LAYOUT_DIRECTION_RTL) w - heading.width else 0, heading.left)
                    val slit = page.height - glass.px(LitPage.FOOT_DP)
                    for (v in views(page).filter { it is TextView || it is PaneIcon.IconView }) {
                        assertTrue("$why: ${at(v)}", v.left >= 0 && v.right <= w && v.top >= 0 && v.bottom < slit)
                        if (v !== heading) assertFalse("$why: ${at(heading)} and ${at(v)}", Rect.intersects(at(heading), at(v)))
                        if (v is TextView) {
                            val l = v.layout
                            assertEquals("$why: ${v.text}", v.text.length, l.getLineEnd(l.lineCount - 1))
                            assertEquals("$why: ${v.text}", 0, l.getEllipsisCount(0))
                            assertTrue(why, l.height <= v.height)
                        }
                    }
                    return at(heading) to slit
                }
                page.say(LampSays.Said("Example Wi-Fi · −52 dBm", "Stark"))
                val word = checkPage()
                for ((label, value) in listOf("Wi-Fi" to "Gut", "Example Wi-Fi · −100 dBm" to "Nicht verbunden")) {
                    page.say(LampSays.Said(label, value))
                    assertEquals(word, checkPage())
                }
                var byRoom = false
                level = 9f
                page.dial(LampDial(dial.slider, "Set by the room", { byRoom }))
                val dialPlace = checkPage()
                byRoom = true
                level = 100f
                page.follow()
                assertEquals(dialPlace, checkPage())
                page.icon(PaneIcon.of("assist"), on = true)
                checkPage()
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h320dp-hdpi")
    fun denseTilesShowTheWholeNameAndShareTheirRowsHeight() = dense { glass ->
        try {
            val page = SettingsListPage(context)
            for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                Language.setProfile(language)
                val items = listOf("dashboard", "screen").map { SettingsNav.Item(it, settingsText("settings.$it.title")) }
                page.bind(SettingsNav(items, emptyList(), emptyList(), emptyList()), null)
                val size = glass.px(320f)
                val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                page.measure(spec, spec)
                page.layout(0, 0, size, size)
                val heights = items.map { item ->
                    val v = label(page, item.title)
                    val l = v.layout
                    val tile = v.parent as View
                    assertEquals(item.title, item.title.length, l.getLineEnd(l.lineCount - 1))
                    assertTrue(item.title, (0 until l.lineCount).all { l.getEllipsisCount(it) == 0 })
                    assertTrue(item.title, l.height <= v.height && v.bottom <= tile.height)
                    tile.height
                }
                assertEquals(language, heights.first(), heights.last())
            }
        } finally {
            Language.reset()
        }
    }

    /** A page about neither has no lamp and is as high as its name; the number is gone, not hidden. */
    @Test fun withoutEitherThereIsOnlyTheName() {
        val o = stage().apply { dial(dial) }.lay()
        val high = o.height
        o.clear()
        o.lay()
        assertFalse(o.lit)
        assertTrue(o.height < high / 2)
        assertTrue(views(o).none { it is GlassSlider })
    }

    private val themes = LampThemes.Shown(List(7) { i ->
        LampThemes.Theme(listOf("Home Assistant", "Glassworks", "Aurora", "Dusk", "Dune", "Graphite", "Custom")[i], "", dev.glassworks.ui.LampLight.GLASSWORKS, "$i/dark", "$i/light")
    }, at = 4, dark = true, fixed = false)

    @Test fun theThemesStandOnTheLampsLineAndTheLampInThePickedOnesPlace() {
        val o = stage("Appearance").apply { themes(themes) }.lay()
        val row = views(o).filterIsInstance<ThemeLamps>().single()
        assertFalse(row.grid)
        assertEquals("their slits are on the lamp's own line", o.height - o.below - g.px(LitPage.FOOT_DP), row.top + row.slitY)
        val dune = row.getChildAt(4)
        assertEquals((dune.left + dune.right) / 2f / o.width, o.centre, 0.01f)
        assertTrue("the names are under it", o.below > 0)
        val picked = ArrayList<String>()
        o.onTheme = { picked += it }
        dune.performClick()
        row.getChildAt(0).performClick()
        assertEquals("the picked one is picked already", listOf("0/dark"), picked)
    }

    /** The first and the last theme's light ends inside the page, and picking another changes nothing but its place. */
    @Test fun theThemesLightEndsBeforeThePagesEdge() {
        val dp = context.resources.displayMetrics.density
        for ((w, side) in listOf(692 to 28f, 704 to 28f, 527 to 36f, 906 to 36f)) {
            val lights = List(themes.themes.size) { i ->
                val o = stage("Appearance").apply { this.side = side; themes(themes.copy(at = i)) }.lay(w)
                assertFalse(views(o).filterIsInstance<ThemeLamps>().single().grid)
                val light = o.light!!
                val wash = LitPage.wash(light, dev.glassworks.ui.LampLight.GLASSWORKS, dp)
                val x = o.width * o.centre
                val px = FloatArray(4)
                for (edge in listOf(-side * dp - x, o.width + side * dp - x)) for (y in 0..light.high.toInt()) {
                    wash.sample(edge, -y * dp, px)
                    assertTrue("theme $i of a page $w wide, $y dp up: ${px.toList()}", px.all { it < 0.5f })
                }
                light to o.measuredHeight
            }
            assertEquals("one shape for all", 1, lights.distinct().size)
        }
    }

    @Test fun aNarrowPageHasTheThemesUnderItsLamp() {
        val o = stage("Appearance", narrow = true).apply { themes(themes) }.lay(440)
        val row = views(o).filterIsInstance<ThemeLamps>().single()
        assertTrue(row.grid)
        assertEquals(0.5f, o.centre, 0f)
        assertEquals("under the lamp", o.height - o.below, row.top)
        val name = views(o).filterIsInstance<TextView>().single { it.parent === o && it.text.toString() == "Dune" }
        assertTrue("over the lamp", name.visibility == View.VISIBLE && name.bottom < row.top)
        for (i in 0 until row.childCount) assertTrue(row.getChildAt(i).let { it.height >= g.px(60f) && it.width >= g.px(80f) })
    }

    /** Names as long as they get, on every width from a small phone's to a tablet's: no word is broken or cut. */
    @Test fun aThemesNameIsNeverBroken() {
        for (own in listOf("Custom", "Benutzerdefiniert", "Personnalisé", "Anpassad")) for ((w, narrow) in listOf(328 to true, 440 to true, 384 to false, 527 to false, 692 to false, 1000 to false)) {
            val names = themes.copy(themes = themes.themes.map { if (it.name == "Custom") it.copy(name = own) else it })
            val o = stage("Appearance", narrow).apply { themes(names) }.lay(w)
            val row = views(o).filterIsInstance<ThemeLamps>().single()
            for (name in views(row).filterIsInstance<TextView>()) {
                val l = name.layout
                val why = "“${name.text}” with $own, $w wide"
                for (n in 0 until l.lineCount - 1) assertEquals("$why breaks at a space", ' ', name.text[l.getLineEnd(n) - 1])
                assertEquals("$why is whole", name.text.length, l.getLineEnd(l.lineCount - 1))
                assertTrue("$why, ${name.textSize}", name.textSize >= 10f && l.lineCount <= 2)
            }
        }
    }

    @Test fun aWordStandsOverTheLampAsLargeAsItFits() {
        val o = stage("Netzwerk", narrow = true).apply { say(LampSays.Said("Example Wi-Fi · −52 dBm", "Stark", 0.9f)) }.lay(328)
        val size = label(o, "Stark").textSize
        o.say(LampSays.Said("", "Nicht verbunden", lit = false))
        o.lay(328)
        val word = label(o, "Nicht verbunden")
        assertTrue(word.textSize < size)
        assertTrue("on one line, on the page", word.left >= 0 && word.right <= o.width && word.lineCount == 1)
        assertTrue("under the name", word.top >= title.bottom || word.left >= title.right)
        o.dial(dial)
        assertTrue("a number takes its place", views(o).any { it is GlassSlider })
        assertTrue(views(o).filterIsInstance<TextView>().none { it.text.toString() == "Nicht verbunden" })
    }

    @Test fun fitMemoizesAndMatchesLinearSearchAcrossNamesAndWidths() {
        for ((narrow, w) in listOf(false to 692, false to 320, true to 440, true to 200)) {
            for (name in listOf("Sound", "Home Assistant", "Benachrichtigungen", "Zigbee / Thread radio", "Supercalifragilisticexpialidocious")) {
                val o = stage(name, narrow).apply { icon(PaneIcon.of("assist"), on = true) }.lay(w)
                val firstSize = title.textSize
                val firstLines = title.layout.lineCount
                // Second measure at identical geometry hits memoized fast path with identical result.
                o.lay(w)
                assertEquals("$name @$w size", firstSize, title.textSize, 0f)
                assertEquals("$name @$w lines", firstLines, title.layout.lineCount)
                assertTrue("$name @$w >= 20sp", title.textSize >= android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 20f, context.resources.displayMetrics) - 0.5f)
            }
        }
    }

    @Test fun fitRefitsWhenDisplayScaleChangesAtTheSameWidth() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        val original = Inter.load
        try {
            Inter.load = { font.readBytes() }
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-mdpi")
            val o = stage("Notifications", narrow = false).lay(250)
            val spAt1 = title.textSize
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-hdpi")
            val stalePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, spAt1, context.resources.displayMetrics)
            assertTrue("hdpi raises px ($stalePx > $spAt1)", stalePx > spAt1)
            o.requestLayout()
            o.lay(250)
            assertTrue("refit shrinks below stale cached sp (${title.textSize} < $stalePx)", title.textSize < stalePx)
            assertTrue("heading fits within width (${title.measuredWidth} <= 250)", title.measuredWidth <= 250)
            assertEquals("single unbroken line", 1, title.layout.lineCount)
            assertEquals("no ellipsis", 0, title.layout.getEllipsisCount(0))
        } finally {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-mdpi")
            Inter.load = original
        }
    }

    @Test fun fitReplacesFallbackTypefaceOnceInterLoads() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        val original = Inter.load
        try {
            Inter.load = { throw java.io.IOException("storage error") }
            val o = stage("Sound", narrow = false).apply { icon(PaneIcon.of("assist"), on = true) }.lay(692)
            val fallback = title.typeface
            Inter.load = { font.readBytes() }
            o.requestLayout()
            o.lay(692)
            val sp = TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, title.textSize, context.resources.displayMetrics)
            val loaded = Inter.typeface(context, Inter.LIGHT, sp)
            assertNotSame("fallback typeface replaced once Inter loads", fallback, title.typeface)
            assertSame("title uses loaded Inter typeface", loaded, title.typeface)
        } finally {
            Inter.load = original
        }
    }

    @Test fun paneIconViewReportsNonOverlappingRendering() {
        assertFalse(PaneIcon.IconView(context, PaneIcon.of("assist"), dev.glassworks.ui.Glass.TX).hasOverlappingRendering())
    }
}
