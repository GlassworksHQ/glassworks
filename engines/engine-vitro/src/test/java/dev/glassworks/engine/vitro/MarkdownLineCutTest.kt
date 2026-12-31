/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdBox
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.MdHtml
import dev.glassworks.engine.vitro.cards.MdLineText
import dev.glassworks.engine.vitro.cards.MdNode
import dev.glassworks.engine.vitro.cards.MdSheet
import dev.glassworks.engine.vitro.cards.MdStyle
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Markdown lines that don't wrap or stop after some lines (`white-space: nowrap`, `text-overflow: ellipsis`,
 * `-webkit-line-clamp`), as GeckoView and Chromium draw them (checked side by side in Firefox 159 and Chromium 141),
 * and a Mushroom chip's own `--chip-*` variables, which card-mod applies to the chip's `ha-card`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths
class MarkdownLineCutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun context(subscribe: ((String) -> Unit) -> Unit = {}) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, cb -> subscribe(cb); {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun View.measureAt(widthPx: Int): View = apply {
        measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun ViewGroup.all(): List<View> = (0 until childCount).flatMap { i ->
        val c = getChildAt(i)
        listOf(c) + ((c as? ViewGroup)?.all() ?: emptyList())
    }

    private fun styled(md: String, sheet: String): MdNode {
        val root = MdHtml.fromMarkdown(md)
        val parent = MdStyle().apply { display = "block"; fontSize = 14f; lineHeightFactor = 1.6f; lineHeight = 22.4f }
        MdCascade.apply(root, parent, MdSheet.parse(sheet), emptyMap())
        return root
    }

    private fun MdNode.find(tag: String): MdNode? {
        if (this.tag == tag) return this
        for (c in children) c.find(tag)?.let { return it }
        return null
    }

    /** A text-only Markdown card with [sheet] in its `ha-markdown$`, laid out [widthCss] CSS px wide. */
    private fun markdown(content: String, sheet: String, widthCss: Int = 150): MarkdownCardView {
        val config = card(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", content)
                .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", sheet))).toString(),
        )
        return MarkdownCardView(context(), config).apply { measureAt((widthCss * dp).toInt()) }
    }

    private fun MarkdownCardView.texts(): List<TextView> = all().filterIsInstance<TextView>()

    /** What the view draws (its layout's text: a cut is a transformation, [getText] stays whole). */
    private val TextView.shown: String get() = layout.text.toString()

    private fun TextView.lines(): List<String> =
        (0 until layout.lineCount).map { shown.substring(layout.getLineStart(it), layout.getLineEnd(it)).trimEnd('\n') }

    private val list = "Milk · Eggs · Bread · Butter · Cheese · Apples · Pears · Coffee"

    private val ellipsisSheet = "ha-markdown-element p { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin: 0 }"

    private fun clampSheet(lines: Int, extra: String = "overflow: hidden;") =
        "ha-markdown-element p { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: $lines; $extra margin: 0 }"

    // ---- The cascade ----

    @Test
    fun theCascadeReadsEllipsisAndClampOnTheBlockAlone() {
        val root = styled("Some **bold** text", ellipsisSheet + " ha-markdown-element b { overflow: hidden }")
        val p = root.find("p")!!.style!!
        assertTrue(p.noWrap)
        assertTrue(p.ellipsizesLines)
        // white-space inherits, text-overflow doesn't.
        val b = root.find("strong")?.style ?: root.find("b")!!.style!!
        assertTrue(b.noWrap)
        assertFalse(b.textOverflowEllipsis)

        assertEquals(2, styled("x", clampSheet(2)).find("p")!!.style!!.clampLines)
        // The clamp needs the vertical -webkit-box, but not overflow: hidden (both engines clamp without it).
        assertEquals(1, styled("x", clampSheet(1, extra = "")).find("p")!!.style!!.clampLines)
        assertEquals(0, styled("x", "p { -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden }").find("p")!!.style!!.clampLines)
        assertEquals(0, styled("x", "p { display: -webkit-box; -webkit-line-clamp: 2; overflow: hidden }").find("p")!!.style!!.clampLines)
        // GeckoView and Chromium ignore the unprefixed property.
        assertEquals(0, styled("x", "p { display: -webkit-box; -webkit-box-orient: vertical; line-clamp: 2; overflow: hidden }").find("p")!!.style!!.clampLines)
        // An ellipsis needs a box that clips; the two-value form puts it at the end.
        assertFalse(styled("x", "p { white-space: nowrap; text-overflow: ellipsis }").find("p")!!.style!!.ellipsizesLines)
        assertTrue(styled("x", "p { white-space: nowrap; overflow: hidden; text-overflow: clip ellipsis }").find("p")!!.style!!.ellipsizesLines)
        assertFalse(styled("x", "p { white-space: nowrap; overflow: hidden; text-overflow: ellipsis clip }").find("p")!!.style!!.ellipsizesLines)
    }

    // ---- white-space: nowrap and text-overflow: ellipsis ----

    @Test
    fun aNowrapLineEndsInAnEllipsisOnOneLine() {
        val view = markdown(list, ellipsisSheet)
        val tv = view.texts().single()
        assertTrue("a block that cuts its lines draws with MdLineText", tv is MdLineText)
        assertEquals(1, tv.layout.lineCount)
        val shown = tv.shown
        assertTrue("ends in an ellipsis: $shown", shown.endsWith("…"))
        assertTrue("keeps the start: $shown", list.startsWith(shown.dropLast(1)))
        assertTrue(tv.layout.getLineWidth(0) <= tv.width - tv.compoundPaddingLeft - tv.compoundPaddingRight + 0.5f)
        assertEquals("the view keeps the whole text (TalkBack, an in-place update)", list, tv.text.toString())
    }

    @Test
    fun eachLineOfANowrapBlockIsCutOnItsOwn() {
        val view = markdown("$list<br>Short<br>Another very long second line of the list", ellipsisSheet)
        val tv = view.texts().single()
        val lines = tv.lines()
        assertEquals(lines.toString(), 3, lines.size)
        assertTrue(lines[0], lines[0].endsWith("…"))
        assertEquals("Short", lines[1])
        assertTrue(lines[2], lines[2].endsWith("…") && lines[2].startsWith("Another"))
    }

    @Test
    fun aNowrapLineThatFitsStaysWhole() {
        val view = markdown("Milk · Eggs", ellipsisSheet)
        val tv = view.texts().single()
        assertEquals("Milk · Eggs", tv.shown)
    }

    @Test
    fun aNowrapLineWithoutAnEllipsisIsCutAtTheBoxOrSpillsPastIt() {
        val box = (150 * dp).toInt()
        val clipped = markdown(list, "ha-markdown-element p { white-space: nowrap; overflow: hidden; margin: 0 }").texts().single()
        assertEquals(1, clipped.layout.lineCount)
        assertEquals("no marker without text-overflow", list, clipped.shown)
        // The paragraph's own box clips it at its edge (its padding box, as CSS's overflow does), not the text's box.
        val p = clipped.parent as MdBox
        assertTrue("the line runs past the text's box: ${clipped.width} > $box", clipped.width > box)
        assertEquals(android.graphics.Rect(0, 0, p.width, p.height), p.clipBounds)
        val spilling = markdown(list, "ha-markdown-element p { white-space: nowrap; margin: 0 }").texts().single()
        assertEquals(1, spilling.layout.lineCount)
        assertTrue("the line runs past the box: ${spilling.width} > $box", spilling.width > box)
        assertEquals(null, (spilling.parent as MdBox).clipBounds)
    }

    @Test
    fun aCodeBlockClipsItsLongLinesAsHasPreDoes() {
        // HA's `pre { overflow: auto }`: a long code line stays one line and is cut at the block.
        val view = markdown("```\nsensor.living_room_temperature: 21.4 °C, humidity 47 %\n```", "")
        val tv = view.texts().single()
        assertEquals(1, tv.layout.lineCount)
        val pre = generateSequence(tv.parent as? View) { it.parent as? View }.filterIsInstance<MdBox>().first()
        assertEquals(android.graphics.Rect(0, 0, pre.width, pre.height), pre.clipBounds)
    }

    @Test
    fun aBoxInTheCutPartStillSetsTheLinesHeight() {
        // Gecko hides what text-overflow cuts but keeps it in the line box: a big inline past the cut still makes the
        // line as tall as it is when the line fits whole.
        val content = "Milk · Eggs · Bread · Butter · Cheese · Apples · Pears <font size=\"7\">Big</font>"
        val narrow = markdown(content, ellipsisSheet).texts().single()
        val wide = markdown(content, ellipsisSheet, widthCss = 900).texts().single()
        assertTrue(narrow.shown, narrow.shown.endsWith("…") && "Big" !in narrow.shown)
        assertFalse(wide.shown, wide.shown.endsWith("…"))
        assertEquals(wide.layout.getLineBottom(0), narrow.layout.getLineBottom(0))
    }

    @Test
    fun plainMarkdownKeepsItsOwnTextView() {
        val tv = markdown(list, "ha-markdown-element p { margin: 0 }").texts().single()
        assertFalse(tv is MdLineText)
        assertTrue("it wraps", tv.layout.lineCount > 1)
    }

    // ---- -webkit-line-clamp ----

    @Test
    fun aClampedBlockShowsItsLinesAndEndsTheLastInAnEllipsis() {
        val whole = markdown(list, "ha-markdown-element p { margin: 0 }").texts().single()
        val wrapped = whole.lines()
        assertTrue("the list wraps to 3 or more lines: $wrapped", wrapped.size >= 3)

        val one = markdown(list, clampSheet(1)).texts().single()
        assertEquals(1, one.layout.lineCount)
        assertTrue(one.shown, one.shown.endsWith("…"))
        assertEquals("one line as tall as the unclamped one's first", whole.layout.getLineBottom(0), one.layout.getLineBottom(0))
        assertEquals(list, one.text.toString())

        val two = markdown(list, clampSheet(2)).texts().single()
        val lines = two.lines()
        assertEquals(2, lines.size)
        // The first line breaks as the whole text does, and the second is the whole text's second, ended by "…" (cut to
        // make room when it doesn't fit): never filled with words from the third, as Android's own clamp would.
        assertEquals(wrapped[0].trimEnd(), lines[0].trimEnd())
        val second = lines[1]
        assertTrue(second, second.endsWith("…"))
        val kept = second.removeSuffix("…").trimEnd()
        assertTrue("the second line is the whole text's second, or the start of it: \"$second\" vs \"${wrapped[1]}\"", wrapped[1].trimEnd().startsWith(kept))
        assertTrue(kept.isNotEmpty())
    }

    @Test
    fun aClampedLineThatEndsAtABreakGetsItsEllipsisRightAfterIt() {
        // Both engines draw "Milk · Eggs…": the marker follows the line's last glyph, the break and what's after it go.
        val tv = markdown("Milk · Eggs<br>Bread", clampSheet(1)).texts().single()
        assertEquals("Milk · Eggs…", tv.shown)
        assertEquals(1, tv.layout.lineCount)
    }

    @Test
    fun aClampOnTheMarkdownElementClampsItsOneParagraph() {
        // Markdown wraps text in a <p>: a clamp on `ha-markdown-element` counts that paragraph's lines.
        val sheet = "ha-markdown-element { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 1; overflow: hidden } ha-markdown-element p { margin: 0 }"
        val tv = markdown(list, sheet).texts().single()
        assertEquals(1, tv.layout.lineCount)
        assertTrue(tv.shown, tv.shown.endsWith("…"))
    }

    @Test
    fun aClampedBlockIsCutAgainWhenItsTextChangesInPlace() {
        // A template's next value goes into the same text view (MarkdownRenderer.updateInPlace). TextView skips its
        // measure when a full-width view keeps its height, as a clamped one does, and would show Android's own clamp
        // (its last line filled to the box): the view cuts the new text itself. In a window, laid out by a real pass.
        var push: (String) -> Unit = {}
        val ctx = context(subscribe = { cb -> push = cb })
        val config = card(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", "{{ states('sensor.demo') }}")
                .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", clampSheet(1)))).toString(),
        )
        val view = MarkdownCardView(ctx, config)
        activity.setContentView(view, ViewGroup.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        push("Tea and biscuits")
        looper.idle()
        val tv = view.texts().single()
        assertEquals("Tea and biscuits", tv.shown)
        assertFalse(tv.isLayoutRequested)

        // A draw may follow, but no layout pass: TextView asked for none.
        push(list)
        looper.idle()
        assertTrue("the same view takes the new text", tv === view.texts().single())
        assertEquals(list, tv.text.toString())
        // What a fresh card draws: the first line as the whole text breaks it, then "…".
        val fresh = markdown(list, clampSheet(1)).texts().single()
        assertEquals(fresh.shown, tv.shown)
        assertTrue(tv.shown, tv.shown.endsWith("…"))
    }

    @Test
    fun aClampedBlockWithFewerLinesIsWhole() {
        val tv = markdown("Milk · Eggs", clampSheet(2)).texts().single()
        assertEquals("Milk · Eggs", tv.shown)
        assertEquals(1, tv.layout.lineCount)
    }

    @Test
    fun aNewTextIsCutAgainInPlace() {
        val view = markdown(list, ellipsisSheet)
        val tv = view.texts().single()
        assertTrue(tv.shown.endsWith("…"))
        // The same views take a shorter text (a sensor's new state): it now fits, whole.
        tv.text = "Tea"
        view.measureAt((150 * dp).toInt())
        assertEquals("Tea", tv.shown)
        tv.text = list
        view.measureAt((150 * dp).toInt())
        assertTrue(tv.shown, tv.shown.endsWith("…"))
    }

    /** A bare [MdLineText] for nowrap + ellipsis, measured at [boxPx] of text. */
    private fun ellipsisLine(text: CharSequence, boxPx: Int) =
        MdLineText(activity, noWrap = true, ellipsis = true, clampLines = 0, clips = true).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            this.text = text
            measureAt(boxPx + compoundPaddingLeft + compoundPaddingRight)
        }

    @Test
    fun noLoneEllipsisWhereNoLetterFits() {
        // Gecko drops the marker when not one character fits before it: the line is only clipped, never a bare "…".
        val probe = ellipsisLine("Milk", 1000)
        val marker = probe.paint.measureText("…")
        val m = probe.paint.measureText("M")
        val tv = ellipsisLine("Milk", kotlin.math.ceil(marker + m / 2).toInt())
        assertEquals("Milk", tv.shown)
        // A zero-width direction mark fits, but it isn't a letter before the ellipsis.
        val address = "\u200EMail@example.com"
        assertEquals(address, ellipsisLine(address, kotlin.math.ceil(marker + m / 2).toInt()).shown)
        // With room for a letter and the marker, the marker is there.
        val one = ellipsisLine("Milk", kotlin.math.ceil(marker + m + 1).toInt())
        assertTrue(one.shown, one.shown.endsWith("…") && one.shown.length >= 2)
    }

    @Test
    fun theCutFollowsTheWidth() {
        // The same text in a narrow box, then a wide one, then narrow again (a rotation, a column that grows).
        val tv = MdLineText(activity, noWrap = true, ellipsis = true, clampLines = 0, clips = true).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            text = list
        }
        tv.measureAt((150 * dp).toInt())
        val narrow = tv.shown
        assertTrue(narrow, narrow.endsWith("…"))
        tv.measureAt((900 * dp).toInt())
        assertEquals("whole in a box it fits", list, tv.shown)
        tv.measureAt((250 * dp).toInt())
        val middle = tv.shown
        assertTrue("a wider cut: $middle vs $narrow", middle.endsWith("…") && middle.length > narrow.length)
        tv.measureAt((150 * dp).toInt())
        assertEquals(narrow, tv.shown)
    }

    @Test
    fun aLinkAfterACutLineTakesTapsWhereItIsDrawn() {
        // The first line is cut, so the second starts much earlier in the drawn text than in the whole one: the tap
        // must find the link at the drawn text's offsets.
        val went = ArrayList<String>()
        val config = card(
            JSONObject().put("type", "markdown").put("text_only", true).put("content", "$list<br>[Open](/lovelace/kitchen) the kitchen")
                .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", ellipsisSheet))).toString(),
        )
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { went += it },
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val view = MarkdownCardView(ctx, config).apply { measureAt((150 * dp).toInt()) }
        val tv = view.texts().single()
        assertEquals(2, tv.layout.lineCount)
        assertTrue(tv.shown, tv.lines()[0].endsWith("…"))
        val at = tv.shown.indexOf("Open")
        assertTrue("the link starts earlier in the drawn text: $at", at in 1 until tv.text.toString().indexOf("Open"))
        val x = tv.totalPaddingLeft + tv.layout.getPrimaryHorizontal(at + 2)
        val line = tv.layout.getLineForOffset(at)
        val y = tv.totalPaddingTop + (tv.layout.getLineTop(line) + tv.layout.getLineBottom(line)) / 2f
        fun ev(action: Int) = android.view.MotionEvent.obtain(0L, 0L, action, x, y, 0)
        tv.dispatchTouchEvent(ev(android.view.MotionEvent.ACTION_DOWN))
        tv.dispatchTouchEvent(ev(android.view.MotionEvent.ACTION_UP))
        assertEquals(listOf("/lovelace/kitchen"), went)
    }

    /** An inline box whose width can change after the text is set, as an inline image's does when it loads. */
    private class GrowingBox(var w: Int) : android.text.style.ReplacementSpan() {
        override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?) = w
        override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) = Unit
    }

    @Test
    fun aNowrapLineIsCutAgainWhenAnInlineImageLoads() {
        // MarkdownRenderer's image loader sets the same text again once the picture has its size (`tv.text = tv.text`).
        // The text is equal, but the line is wider now: the cut must follow, or the nowrap line breaks in two.
        val box = GrowingBox(1)
        val text = android.text.SpannableString("￼ $list").apply { setSpan(box, 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val tv = MdLineText(activity, noWrap = true, ellipsis = true, clampLines = 0, clips = true)
        tv.text = text
        val frame = android.widget.FrameLayout(activity).apply { addView(tv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        activity.setContentView(frame, ViewGroup.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        looper.idle()
        assertEquals(1, tv.layout.lineCount)
        val before = tv.shown
        assertTrue(before, before.endsWith("…"))

        box.w = (60 * dp).toInt()
        tv.text = tv.text
        looper.idle()
        assertEquals("still one line: ${tv.lines()}", 1, tv.layout.lineCount)
        assertTrue(tv.shown, tv.shown.endsWith("…"))
        assertTrue("the picture takes room, so fewer letters fit: ${tv.shown} vs $before", tv.shown.length < before.length)
        val room = tv.width - tv.compoundPaddingLeft - tv.compoundPaddingRight
        assertTrue("the line fits the box: ${tv.layout.getLineWidth(0)} <= $room", tv.layout.getLineWidth(0) <= room + 0.5f)
    }

    // ---- Mushroom chips ----

    private fun chips(json: String) = MushroomChipsCardView(context(), card(json)).apply { measureAt((430 * dp).toInt()) }

    @Test
    fun aChipsOwnCardModSetsItsOwnChipVariables() {
        val view = chips(
            """{"type": "custom:mushroom-chips-card", "chips": [
                {"type": "action", "icon": "mdi:minus"},
                {"type": "action", "icon": "mdi:toggle-switch-off-outline",
                 "card_mod": {"style": "ha-card { --chip-height: 52px; --chip-icon-size: 40px; --chip-spacing: 40px; --mush-chip-border-radius: 2px; }"}},
                {"type": "action", "icon": "mdi:plus"}
            ]}""",
        )
        val small = view.getChildAt(0)
        val big = view.getChildAt(1)
        val after = view.getChildAt(2)
        val border = 2 * maxOf(1, dp.toInt())
        assertEquals("the plain chip keeps --chip-height 36", Math.round(36 * dp) + border, small.measuredHeight)
        assertEquals("the chip's own --chip-height", Math.round(52 * dp) + border, big.measuredHeight)
        assertEquals("the chip after it is the card's again", small.measuredHeight, after.measuredHeight)
        // --chip-spacing is the row's gap, read on the chips card: the gaps stay 8 px.
        val gap1 = big.left - small.right
        val gap2 = after.left - big.right
        assertTrue("gaps are the card's 8 px: $gap1, $gap2", kotlin.math.abs(gap1 - 8 * dp) <= 1 && kotlin.math.abs(gap2 - 8 * dp) <= 1)
        // The icon is the chip's own size.
        val icon = (big as ViewGroup).getChildAt(0)
        assertEquals(Math.round(40 * dp), icon.measuredHeight)
    }

    @Test
    fun aLongChipLabelWrapsAndSpillsPastTheChipWhole() {
        // Mushroom's label has no ellipsis: a chip the row shrinks wraps it, and lines past the chip's 36 px overflow it,
        // centered on the row, as GeckoView draws them (`w150/mushroom-chips-long-label`, four lines).
        val label = "Milk, eggs, bread, butter, cheese, apples, pears, coffee and a bag of rice"
        val json = """{"type": "custom:mushroom-chips-card", "chips": [
            {"type": "template", "icon": "mdi:cart", "content": "$label"}, {"type": "action", "icon": "mdi:plus"}]}"""
        val view = MushroomChipsCardView(context(), card(json))
        val host = android.widget.FrameLayout(activity).apply { addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        activity.setContentView(host, ViewGroup.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val chip = view.getChildAt(0) as ViewGroup
        val tv = chip.all().filterIsInstance<TextView>().single()
        assertTrue("wraps to several lines: ${tv.lineCount}", tv.lineCount >= 3)
        assertTrue("the label is as tall as all its lines: ${tv.height} < ${tv.layout.height}", tv.height >= tv.layout.height)
        assertTrue("the lines run past the chip, above and below", tv.top < 0 && tv.bottom > chip.height)
        // Nothing between the label and the page cuts them.
        assertFalse(chip.clipChildren)
        assertFalse(view.clipChildren)
        assertFalse(host.clipChildren)

        // A label that fits keeps every clip.
        val plain = MushroomChipsCardView(context(), card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "icon": "mdi:cart", "content": "Milk"}]}"""))
        val host2 = android.widget.FrameLayout(activity).apply { addView(plain, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        activity.setContentView(host2, ViewGroup.LayoutParams((150 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue((plain.getChildAt(0) as ViewGroup).clipChildren)
        assertTrue(plain.clipChildren)
    }

    @Test
    fun aLabelWhoseLinesExactlyFillTheChipIsNotClippedToIt() {
        // Lines a font size apart (`line-height: 1`) that fill the chip's row exactly: the label's own box is still a
        // little taller (the last line's descent, the first line's accents), so it passes the chip's edges. A chip that
        // still clips would cut it there; the label's real height decides, not lines times the font size.
        val label = "Ágyp Ágyp Ágyp Ágyp Ágyp Ágyp Ágyp Ágyp Ágyp"
        var checked = 0
        for (widthCss in 150..320 step 10) {
            val json = """{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "icon": "mdi:cart", "content": "$label",
                "card_mod": {"style": "ha-card { --chip-height: 48px; --chip-font-size: 16px; }"}}]}"""
            val view = MushroomChipsCardView(context(), card(json))
            val host = android.widget.FrameLayout(activity).apply { addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
            activity.setContentView(host, ViewGroup.LayoutParams((widthCss * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val chip = view.getChildAt(0) as ViewGroup
            val tv = chip.all().filterIsInstance<TextView>().single()
            val rowH = chip.height - chip.paddingTop - chip.paddingBottom
            if (tv.lineCount < 2 || kotlin.math.abs(tv.lineCount * tv.textSize - rowH) > 0.5f) continue
            checked++
            val inside = tv.top >= 0 && tv.bottom <= chip.height
            assertTrue(
                "at $widthCss px the label (${tv.top}..${tv.bottom}) passes the ${chip.height} px chip, which still clips",
                inside || (!view.clipChildren && !chip.clipChildren),
            )
        }
        assertTrue("a width where the lines fill the row exactly", checked > 0)
    }

    @Test
    fun aChipWithoutChipVariablesSharesTheCardsStyle() {
        val view = chips(
            """{"type": "custom:mushroom-chips-card",
                "card_mod": {"style": "ha-card { --chip-height: 44px; }"},
                "chips": [{"type": "action", "icon": "mdi:minus", "card_mod": {"style": "ha-card { --primary-text-color: red; }"}}]}""",
        )
        val border = 2 * maxOf(1, dp.toInt())
        assertEquals(Math.round(44 * dp) + border, view.getChildAt(0).measuredHeight)
    }
}
