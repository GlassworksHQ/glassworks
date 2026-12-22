/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.crossfade
import dev.glassworks.engine.vitro.ui.wrapConditions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Inline area controls too many for their track run past the card (`ha-control-button-group` doesn't clip): there they
 * take taps as they do in HA, and no stack around the card cuts them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class AreaControlsSpillTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val area = """{"type":"area","area":"den","display_type":"compact","features_position":"inline","features":[{"type":"area-controls"}]}"""
    private val tile = """{"type":"tile","entity":"light.desk"}"""

    @Before
    fun fillTheArea() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"den","name":"Den"}]"""))
        val entities = JSONArray()
        for (id in listOf("light.desk", "fan.desk", "cover.blind", "switch.desk")) {
            entities.put(JSONObject().put("ei", id).put("ai", "den"))
            store.putLocal(EntityState(id, "on", mapOf("device_class" to "blind")))
        }
        HaDisplay.applyRegistry(JSONObject().put("entities", entities))
        store.markSnapshot(emptySet())
    }

    @After
    fun close() {
        HaDisplay.reset()
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun buttons(v: View): List<View> =
        all(v).filterIsInstance<ButtonGroup>().first().let { g -> List(g.childCount) { g.getChildAt(it) } }

    private fun layOut(v: View, width: Int, height: Int = 60) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }

    private fun event(host: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x, y, 0).let { host.dispatchTouchEvent(it); it.recycle() }
        ShadowLooper.idleMainLooper()
    }

    private fun tap(host: View, x: Float, y: Float): List<String> {
        calls.clear()
        event(host, MotionEvent.ACTION_DOWN, x, y)
        event(host, MotionEvent.ACTION_UP, x, y)
        return calls.toList()
    }

    private fun boxOf(v: View, host: ViewGroup) = Rect(0, 0, v.width, v.height).also { host.offsetDescendantRectToMyCoords(v, it) }

    /** An area card and a plain view side by side, 8 px apart, as the horizontal stack lays them out. */
    private fun row(width: Int, prepare: (AreaCardView) -> Unit = {}): HorizontalStackRow =
        rowOf(width, 60, areaCard().also(prepare), View(activity))

    private fun areaCard(controls: String? = null): AreaCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
            callService = { domain, service, _, _ -> calls += "$domain.$service" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        ).apply { viewType = "sections" }
        val config = JSONObject(area)
        controls?.let { config.getJSONArray("features").getJSONObject(0).put("controls", JSONArray(it)) }
        return AreaCardView(ctx, LovelaceParser.parseCard(config))
    }

    private fun rowOf(width: Int, height: Int, vararg cards: View): HorizontalStackRow =
        HorizontalStackRow(activity, 8).apply {
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(8, 0) }
            showDividers = android.widget.LinearLayout.SHOW_DIVIDER_MIDDLE
            cards.forEach(::addView)
            activity.setContentView(this)
            ShadowLooper.idleMainLooper()
            layOut(this, width, height)
        }

    /** A stack whose title is [titlePx] tall, over a card [cardPx] tall. */
    private fun titled(titlePx: Int, cardPx: Int) = dev.glassworks.engine.vitro.ui.TitledColumn(activity).apply {
        addView(android.widget.TextView(activity).apply { text = "Den" }, ViewGroup.LayoutParams.MATCH_PARENT, titlePx)
        addView(View(activity), ViewGroup.LayoutParams.MATCH_PARENT, cardPx)
    }

    @Test
    fun aButtonOverTheNextStacksTitleTakesTheTapAndOneUnderItsCardDoesNot() {
        // #3489: HA paints the title, and the room between a stack's cards, under the button.
        val overTitle = rowOf(400, 120, areaCard(), titled(titlePx = 100, cardPx = 20))
        val last = boxOf(buttons(overTitle).last(), overTitle)
        assertTrue("$last over the next column", last.centerX() >= overTitle.getChildAt(1).left && last.centerY() < 100)
        assertEquals(listOf("switch.turn_off"), tap(overTitle, last.exactCenterX(), last.exactCenterY()))

        val underCard = rowOf(400, 120, areaCard(), titled(titlePx = 20, cardPx = 100))
        val covered = boxOf(buttons(underCard).last(), underCard)
        assertEquals(emptyList<String>(), tap(underCard, covered.exactCenterX(), covered.exactCenterY()))
    }

    @Test
    fun whereTwoCardsButtonsOverlapTheOneOnTopTakesTheTap() {
        val row = rowOf(210, 120, areaCard("""["light","fan","cover-blind","switch"]"""), areaCard("""["switch","cover-blind","fan","light"]"""), titled(120, 0))
        val (under, over) = listOf(0, 1).map { i -> buttons(row.getChildAt(i)).map { boxOf(it, row) } }
        val from = row.getChildAt(2).left
        val spots = under.flatMapIndexed { j, a -> over.mapIndexedNotNull { k, b ->
            Rect(a).takeIf { it.intersect(b) && it.right > from + 4 }?.let { Triple(j, k, Rect(maxOf(it.left, from), it.top, it.right, it.bottom)) }
        } }
        assertTrue("buttons of both past both cards: $under $over from $from", spots.isNotEmpty())
        val names = listOf("switch", "cover", "fan", "light")
        for ((_, k, spot) in spots) {
            assertEquals(listOf(names[k]), tap(row, spot.exactCenterX(), spot.exactCenterY()).map { it.substringBefore('.') })
        }
    }

    @Test
    fun aHiddenButtonPastItsCardTakesNoTap() {
        // A child that's GONE keeps the bounds of its last layout.
        for (hidden in listOf(View.GONE, View.INVISIBLE)) {
            val row = rowOf(210, 120, areaCard("""["light","fan","cover-blind","switch"]"""), areaCard("""["switch","cover-blind","fan","light"]"""), titled(120, 0))
            val (under, over) = listOf(0, 1).map { i -> buttons(row.getChildAt(i)) }
            val from = row.getChildAt(2).left
            val (j, k, spot) = under.indices.flatMap { j -> over.indices.mapNotNull { k ->
                val both = boxOf(under[j], row)
                Triple(j, k, both).takeIf { both.intersect(boxOf(over[k], row)) && both.right > from + 4 }?.also { both.left = maxOf(both.left, from) }
            } }.first()
            val (x, y) = spot.exactCenterX() to spot.exactCenterY()
            val names = listOf("switch", "cover", "fan", "light")
            assertEquals("the one on top", listOf(names[k]), tap(row, x, y).map { it.substringBefore('.') })
            over[k].visibility = hidden
            assertEquals("the one under it takes it", listOf(names.reversed()[j]), tap(row, x, y).map { it.substringBefore('.') })
            under[j].visibility = hidden
            assertEquals("none is there", emptyList<String>(), tap(row, x, y))
        }
    }

    @Test
    fun aStackTakenAwayMidFadeLeavesNothingInItsRow() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val ctx = testContext(activity, store)
        val card = Spiller(ctx).apply { spills(true) }
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession() }
        val row = HorizontalStackRow(activity, 0).apply { addView(card) }
        vitro.addView(row, 600, 100)
        activity.setContentView(vitro)
        val conditions = dev.glassworks.engine.vitro.model.VisibilityCondition.parseList(JSONArray("""[{"condition":"state","entity":"light.desk","state":"on"}]"""))
        val stack = titled(20, 40)
        row.addView(vitro.wrapConditions(conditions, stack, ctx))
        fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun fading() = HorizontalStackRow::class.java.getDeclaredField("fading").apply { isAccessible = true }.get(row) as List<*>
        after(0)
        // Its condition stops holding: it fades, and an update takes it out of the row on the way.
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        repeat(6) { after(16) }
        assertEquals("fading", listOf<Any?>(stack), fading())
        row.removeView(stack)
        assertEquals(emptyList<Any?>(), fading())
        after(1_000)
        assertEquals(emptyList<Any?>(), fading())
    }

    @Test
    fun aStackThatFadesDrawsItsOwnTitleSoTheyFadeTogether() {
        // #3490: under one opacity a stack is painted as one group in HA too, its title no longer under its neighbours.
        // Frame by frame: else the test's clock runs a whole fade at once.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val card = Spiller(testContext(activity, store)).apply { spills(true) }
        val stack = titled(20, 40)
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession() }
        val row = HorizontalStackRow(activity, 0).apply { addView(card); addView(stack) }
        vitro.addView(row, 600, 100)
        activity.setContentView(vitro)
        fun pass() { ShadowLooper.idleMainLooper(); row.forceLayout(); layOut(row, 600, 100) }
        fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        pass()
        assertEquals(row, stack.titleDrawer)
        for (show in listOf(false, true)) {
            vitro.crossfade(stack, show, 300)
            assertEquals("fading, shown $show: from the first frame", null, stack.titleDrawer)
            // Its first frames, a few ms apart, as the display steps them.
            repeat(6) { after(16) }
            assertTrue("on its way: ${stack.alpha}", stack.alpha in 0.01f..0.99f)
            pass()
            assertEquals("measured half way", null, stack.titleDrawer)
            after(400)
            assertEquals(if (show) View.VISIBLE else View.GONE, stack.visibility)
        }
        assertEquals("the row's again", row, stack.titleDrawer)
        // Turned round half way, then snapped.
        vitro.crossfade(stack, false, 300)
        repeat(6) { after(16) }
        vitro.crossfade(stack, true, 0)
        assertEquals(row, stack.titleDrawer)
        after(500)
        assertEquals(row, stack.titleDrawer)
    }

    private fun checkSpilledTaps(rtl: Boolean) {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val row = row(500)
        val card = row.getChildAt(0)
        val last = boxOf(buttons(row).last(), row)
        val y = last.exactCenterY()
        // The last button's outer end is past the card, in the gap.
        val x = if (rtl) last.left + 2f else last.right - 2f
        assertTrue("$last past ${card.left}..${card.right}", x < card.left || x >= card.right)
        assertEquals(listOf("switch.turn_off"), tap(row, x, y))
        assertEquals("inside the card", listOf("light.turn_off"), tap(row, boxOf(buttons(row).first(), row).exactCenterX(), y))
        assertEquals("between buttons", emptyList<String>(), tap(row, if (rtl) last.right + 6f else last.left - 6f, y))

        // A finger that leaves the button, and one a scroll takes over, press nothing.
        calls.clear()
        event(row, MotionEvent.ACTION_DOWN, x, y)
        assertTrue(buttons(row).last().isPressed)
        event(row, MotionEvent.ACTION_CANCEL, x, y)
        assertFalse(buttons(row).last().isPressed)
        assertEquals(emptyList<String>(), calls)

        // Narrower, the same button is under the next card, which HA draws, and hits, first.
        layOut(row, 400)
        val covered = boxOf(buttons(row).last(), row)
        val next = row.getChildAt(1)
        assertTrue("$covered under ${next.left}..${next.right}", covered.centerX() in next.left until next.right)
        assertEquals("covered", emptyList<String>(), tap(row, covered.exactCenterX(), y))

        // Wide enough again: nothing past the card takes a tap.
        layOut(row, 1200)
        assertEquals("gap", emptyList<String>(), tap(row, if (rtl) card.left - 4f else card.right + 4f, y))
    }

    @Test
    fun aButtonPastTheCardTakesTaps() = checkSpilledTaps(rtl = false)

    @Test
    fun aButtonPastTheCardTakesTapsOnARightToLeftPage() = checkSpilledTaps(rtl = true)

    /** A row of [cards] as the dashboard builds it, [width] px wide, drawn. */
    private fun drawn(width: Int, cards: String): Pair<HorizontalStackRow, android.graphics.Bitmap> {
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession(); holdFirstBuildForStatesMs = 0 }
        activity.setContentView(vitro)
        vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{"type":"horizontal-stack","cards":[$cards]}]}]}""")), null)
        repeat(3) { ShadowLooper.idleMainLooper(); layOut(vitro, width, 600) }
        val row = all(vitro).filterIsInstance<HorizontalStackRow>().first()
        return row to android.graphics.Bitmap.createBitmap(row.width, row.height, android.graphics.Bitmap.Config.ARGB_8888).also { row.draw(android.graphics.Canvas(it)) }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aCardThatSpillsIsDrawnOverTheNextStacksTitleAndTheTitleUnderEveryCard() {
        // #3382's device run, 150 px: the controls run over the second column's "Den". HA paints the plain title first.
        for (second in listOf("grid" to ""","columns":1,"square":false""", "vertical-stack" to "")) {
            fun cards(title: String) = """{"type":"vertical-stack","cards":[$area]},{"type":"${second.first}"${second.second},"title":"$title","cards":[$tile]}"""
            val (row, bmp) = drawn(150, cards("\u2588\u2588\u2588\u2588"))
            val (_, bare) = drawn(150, cards("\u00a0"))
            val title = all(row).filterIsInstance<dev.glassworks.engine.vitro.cards.CssBlockText>().single { "\u2588" in it.text }
            val box = boxOf(title, row)
            val ink = title.currentTextColor
            // Where a control shows without the title, the title's own color never does: it's under the control's.
            val icons = buttons(row).map { boxOf(it, row) }.filter { Rect.intersects(it, box) }
            assertTrue("${second.first}: a control over the title: $box ${buttons(row).map { boxOf(it, row) }}", icons.isNotEmpty())
            var titled = 0
            for (b in icons) for (y in b.top until minOf(b.bottom, bmp.height)) for (x in maxOf(b.left, 0) until minOf(b.right, bmp.width)) {
                // Past its round corners the control shows nothing.
                if (android.graphics.Color.alpha(bare.getPixel(x, y)) >= 32 && bare.getPixel(x, y) != ink && bmp.getPixel(x, y) == ink) titled++
            }
            assertEquals("${second.first}: no px of the title is over a control", 0, titled)
            // Outside the controls it still shows, once.
            assertTrue("${second.first}: the title itself", (0 until bmp.width).any { x -> (box.top until minOf(box.bottom, bmp.height)).any { y -> bmp.getPixel(x, y) == ink } })
        }
    }

    @Test
    fun aRowWithNothingSpillingLeavesItsTitlesToTheirStacks() {
        val stacks = """{"type":"grid","columns":1,"square":false,"title":"Den","cards":[$tile]},{"type":"vertical-stack","title":"Attic","cards":[$tile]}"""
        val (wide, _) = drawn(1200, stacks)
        assertEquals(listOf(null, null), all(wide).filterIsInstance<dev.glassworks.engine.vitro.ui.TitledStack>().map { it.titleDrawer })
        val (narrow, _) = drawn(150, """{"type":"vertical-stack","cards":[$area]},$stacks""")
        assertEquals(listOf(narrow, narrow), all(narrow).filterIsInstance<dev.glassworks.engine.vitro.ui.TitledStack>().map { it.titleDrawer })
        // The card stops spilling as it's laid out: the row knows on its next measure.
        repeat(2) { narrow.forceLayout(); layOut(narrow, 3000, 200) }
        assertEquals("wide again", listOf(null, null), all(narrow).filterIsInstance<dev.glassworks.engine.vitro.ui.TitledStack>().map { it.titleDrawer })
    }

    /** A card that says when it spills, as an area card does when its controls change. */
    private class Spiller(ctx: VitroCardContext) : dev.glassworks.engine.vitro.ui.CardSurface(ctx) {
        fun spills(yes: Boolean) { contentSpills = yes; requestLayout() }
    }

    @Test
    fun aStackIsDrawnAgainOnlyWhenWhoDrawsItsTitleChanges() {
        // On hardware each view keeps what it last recorded: a stack beside a card that starts or stops spilling measures
        // and lays out as before, so nothing else would record it again (its title drawn twice, or not at all).
        for (nested in listOf(false, true)) {
            val ctx = testContext(activity, store)
            val card = Spiller(ctx)
            val stacks = listOf(dev.glassworks.engine.vitro.ui.TitledColumn(activity), dev.glassworks.engine.vitro.ui.TitledStackColumn(activity))
            stacks.forEach { it.addView(android.widget.TextView(activity).apply { text = "Den" }); it.addView(View(activity), 40, 40) }
            val outer = HorizontalStackRow(activity, 0)
            // Nested: the stacks are in a row of their own beside the card, inside the row it spills in.
            val inner = if (nested) HorizontalStackRow(activity, 0).also { outer.addView(card); outer.addView(it) } else outer.also { it.addView(card) }
            stacks.forEach(inner::addView)
            // In no window, which would lay it out at its own size in between.
            fun pass() = layOut(outer, 600, 100)
            fun draw() = outer.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(600, 100, android.graphics.Bitmap.Config.ARGB_8888)))
            fun dirty() = (stacks + outer).map { it.isDirty }
            repeat(2) { pass(); draw() }
            assertEquals("clean", listOf(false, false, false), dirty())
            for (spills in listOf(true, false, true)) {
                card.spills(spills)
                pass()
                assertEquals("nested $nested, spills $spills", listOf(true, true, true), dirty())
                assertEquals(List(2) { outer.takeIf { spills } }, stacks.map { (it as dev.glassworks.engine.vitro.ui.TitledStack).titleDrawer })
                draw()
                card.requestLayout()
                pass()
                assertEquals("nested $nested, spills $spills, measured again", listOf(false, false), dirty().take(2))
                draw()
            }
        }
    }

    @Test
    fun aCardThatLeavesAndComesBackStillSpills() {
        val row = row(500)
        activity.setContentView(View(activity))
        assertFalse((row.getChildAt(0) as AreaCardView).contentSpills)
        activity.setContentView(row)
        // The same size: nothing inside is measured again.
        layOut(row, 500)
        assertTrue((row.getChildAt(0) as AreaCardView).contentSpills)
        val last = boxOf(buttons(row).last(), row)
        assertEquals(listOf("switch.turn_off"), tap(row, last.right - 2f, last.exactCenterY()))
    }

    @Test
    fun aCardMeasuredBeforeItIsInTheRowTakesTapsInTheGap() {
        // At the size the row gives it: once in the window, its buttons aren't measured again.
        val row = row(500) { layOut(it, 246) }
        assertEquals(246, row.getChildAt(0).width)
        val last = boxOf(buttons(row).last(), row)
        assertTrue(last.right - 2 >= row.getChildAt(0).right)
        assertEquals(listOf("switch.turn_off"), tap(row, last.right - 2f, last.exactCenterY()))
    }

    private fun render(card: String, width: Int): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$card]}]}""")), null)
        ShadowLooper.idleMainLooper()
        layOut(vv, width, 800)
        return vv
    }

    /** The boxes between the area's buttons and the outermost stack that would cut what runs past them. */
    private fun cuts(vv: VitroView): List<String> {
        val outer = all(vv).filterIsInstance<HorizontalStackRow>().first()
        return generateSequence(buttons(vv).last().parent as View) { it.parent as? View }.takeWhile { it !== outer.parent }
            .filterIsInstance<ViewGroup>()
            .filter { it.clipChildren || (it.clipToPadding && it.paddingLeft + it.paddingRight > 0) }
            .map { it.javaClass.simpleName }.toList()
    }

    @Test
    fun noStackAroundTheCardCutsItsButtons() {
        val nests = mapOf(
            "row" to """{"type":"horizontal-stack","cards":[$area,$tile]}""",
            "column" to """{"type":"vertical-stack","cards":[$area]}""",
            "grid" to """{"type":"grid","columns":1,"square":false,"cards":[$area]}""",
            "titled grid" to """{"type":"grid","title":"Den","columns":1,"square":false,"cards":[$area]}""",
            "titled row" to """{"type":"horizontal-stack","title":"Den","cards":[$area]}""",
            "column in a row" to """{"type":"horizontal-stack","cards":[{"type":"vertical-stack","cards":[$area]}]}""",
        )
        for ((name, nest) in nests) {
            val vv = render("""{"type":"horizontal-stack","cards":[$nest,$tile]}""", if (name == "row") 900 else 460)
            assertTrue("$name: spills", all(vv).filterIsInstance<AreaCardView>().single().contentSpills)
            assertEquals(name, emptyList<String>(), cuts(vv))
            // Wide again: the rows clip as before.
            layOut(vv, 2600, 800)
            assertFalse("$name: fits", all(vv).filterIsInstance<AreaCardView>().single().contentSpills)
            assertTrue(name, all(vv).filterIsInstance<HorizontalStackRow>().all { it.clipChildren && it.clipToPadding })
        }
    }

    @Test
    fun aRowsOwnPaddingDoesNotCutItsButtons() {
        val row = row(500)
        row.setPadding(4, 0, 4, 0)
        layOut(row, 500)
        assertTrue((row.getChildAt(0) as AreaCardView).contentSpills)
        assertFalse(row.clipToPadding)
        layOut(row, 1200)
        assertTrue(row.clipToPadding)
    }
}
