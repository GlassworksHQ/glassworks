/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureFooterBoth
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Gecko's clip with no marker ([GeckoCutText.clip]): HA's `white-space: nowrap; overflow: hidden` with no
 * `text-overflow`, or an ellipsis on a box the text isn't a line of. The whole line is laid out and clipped at the
 * box, the last glyph cut through. And the texts HA clips that way, each against its CSS (HA frontend 20261125.1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeckoClipTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore = EntityStore(), haConfig: JSONObject = JSONObject()) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, haConfig = { haConfig }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun clipView(text: String, ellipsizeAfter: Boolean = true): GeckoCutText = GeckoCutText(activity).apply {
        clip = true
        this.text = text
        textSize = 14f
        maxLines = 1
        // A view sets Android's ellipsis after the clip as often as before it: it never comes back.
        if (ellipsizeAfter) ellipsize = TextUtils.TruncateAt.END
    }

    private fun lay(v: View, width: Int, mode: Int = View.MeasureSpec.AT_MOST) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, mode), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test
    fun theClipKeepsTheWholeLineWithNoMarker() {
        val text = "Bedroom Strip Accent"
        val whole = TextView(activity).apply { textSize = 14f }.paint.measureText(text)
        for (width in listOf(20, 60, (whole / 2).toInt(), whole.toInt() - 1)) {
            val v = clipView(text)
            lay(v, width)
            // No "…" anywhere, Android's or Gecko's: the layout holds the whole text on one line past the box.
            assertNull("at $width px", v.ellipsize)
            assertEquals("at $width px", text, v.layout.text.toString())
            assertEquals("at $width px", 1, v.layout.lineCount)
            assertEquals("at $width px", 0, v.layout.getEllipsisCount(0))
            assertTrue("at $width px: the line runs past the box", v.layout.getLineWidth(0) > width)
            // The view takes the box the parent offers, and no more.
            assertEquals("at $width px", width, v.measuredWidth)
            assertEquals("TalkBack reads the whole text", text, v.text.toString())
        }
        // A box the text fits in: the text's own width, as any wrap-content TextView.
        val fits = clipView(text)
        lay(fits, whole.toInt() + 20)
        assertTrue(fits.measuredWidth <= whole.toInt() + 1)
        assertEquals(text, fits.layout.text.toString())
    }

    @Test
    fun theClipEdgeIsTheBoxInWholeAppUnits() {
        // 40 app units a device px at 1.5: a grid track's 106.5 px is 4260, exact; 77.51 px is 3100.4, held as 3100.
        assertEquals(106.5f, GeckoTextCut.clipEdge(106.5f, 1.5f), 0f)
        assertEquals(77.5f, GeckoTextCut.clipEdge(77.51f, 1.5f), 0f)
        assertEquals(77.525f, GeckoTextCut.clipEdge(77.52f, 1.5f), 1e-4f)
        // 30 app units a device px at 2x: 10.01 px is 300.3, held as 300.
        assertEquals(10f, GeckoTextCut.clipEdge(10.01f, 2f), 0f)
    }

    @Test
    fun theLineIsClippedAtTheExactBoxThroughAGlyph() {
        val v = clipView("WWWWWWWWWWWWWWWWWWWW").apply { setTextColor(Color.BLACK) }
        // A 60 px view whose CSS box is 40.5 px: the line is drawn up to the box's edge and not a pixel past it.
        v.exactBox = 40.5f
        lay(v, 60, View.MeasureSpec.EXACTLY)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        fun inked(x: Int) = (0 until bmp.height).any { Color.alpha(bmp.getPixel(x, it)) > 0 }
        val edge = GeckoTextCut.clipEdge(40.5f, activity.resources.displayMetrics.density)
        // Canvas clips a whole pixel when its centre is inside: 40 is in, 41 out.
        assertTrue("ink up to the edge", inked(Math.round(edge) - 1))
        for (x in Math.round(edge) + 1 until v.width) assertFalse("no ink at $x, past the box", inked(x))
        // Without the exact box the same view draws to its content box, as TextView clips it.
        v.exactBox = null
        lay(v, 60, View.MeasureSpec.EXACTLY)
        val full = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(full))
        assertTrue((50 until 60).any { x -> (0 until full.height).any { Color.alpha(full.getPixel(x, it)) > 0 } })
    }

    @Test
    fun aPictureEntityFootersNameAndStateFollowOnPastTheFooterWithNoMarker() {
        // hui-picture-entity-card's `.footer.both`: a flex row, `space-between`, its ellipsis on the flex container.
        fun footer(name: String, state: String, width: Int): PictureFooterBoth = PictureFooterBoth(activity).apply {
            setPadding(16, 0, 16, 0)
            addView(TextView(activity).apply { text = name; textSize = 16f; maxLines = 1 }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(TextView(activity).apply { text = state; textSize = 16f; maxLines = 1 }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY))
            layout(0, 0, width, 48)
        }
        // Both fit: the name at the start of the content box, the state at its end.
        val wide = footer("Accent", "Off", 600)
        val (n, s) = (wide.getChildAt(0) as TextView) to (wide.getChildAt(1) as TextView)
        assertEquals(16, n.left)
        assertEquals(600 - 16, s.right)
        // They don't: each keeps its whole text, the state straight after the name, past the 16 px padding.
        val narrow = footer("Bedroom Strip Accent", "Off", 150)
        val (n2, s2) = (narrow.getChildAt(0) as TextView) to (narrow.getChildAt(1) as TextView)
        assertEquals(16, n2.left)
        assertEquals(n2.right, s2.left)
        assertEquals("Bedroom Strip Accent", n2.layout.text.toString())
        assertEquals(0, n2.layout.getEllipsisCount(0))
        assertTrue(n2.right > 150 - 16)
        // Clipped at the footer's padding box (its own bounds), not its content box.
        assertFalse(narrow.clipToPadding)
        val shown = android.graphics.Rect()
        activity.setContentView(narrow)
        narrow.measure(View.MeasureSpec.makeMeasureSpec(150, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY))
        narrow.layout(0, 0, 150, 48)
        assertTrue(n2.getGlobalVisibleRect(shown))
        assertEquals("the name shows into the right padding, up to the footer's edge", 150 - n2.left, shown.width())
    }

    @Test
    fun aPictureEntityCardWithNameAndStateUsesTheFlexFooter() {
        val store = EntityStore().apply { putLocal(EntityState("light.strip", "off", mapOf("friendly_name" to "Bedroom Strip Accent"))) }
        val card = PictureCardView(context(store), CardConfig("picture-entity", JSONObject("""{"type": "picture-entity", "entity": "light.strip", "image": "/local/x.png"}""")))
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        val bar = all(card).filterIsInstance<PictureFooterBoth>().single()
        val texts = all(bar).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(listOf("Bedroom Strip Accent", "Off"), texts)
        // Neither has Android's "…".
        assertTrue(all(bar).filterIsInstance<TextView>().all { it.ellipsize == null })
        // Only the name (or only the state): `.footer.single`, a block with its own ellipsis, as before.
        val single = PictureCardView(context(store), CardConfig("picture-entity", JSONObject("""{"type": "picture-entity", "entity": "light.strip", "image": "/local/x.png", "show_state": false}""")))
        assertTrue(all(single).none { it is PictureFooterBoth })
    }

    @Test
    fun theMoreInfoTitleKeepsGeckosEllipsis() {
        // ha-more-info-dialog's `.title p` (ha-more-info-dialog.ts:1281-1287) has its own `overflow: hidden;
        // text-overflow: ellipsis` and inherits ha-dialog-header's `nowrap` (ha-dialog-header.ts:86-92): the main
        // title's text is a line of that block, so Gecko draws its "…". It stays on Gecko's ellipsis cut, not the clip.
        val store = EntityStore().apply { putLocal(EntityState("light.strip", "off", mapOf("friendly_name" to "Upstairs Guest Bedroom Reading Nook Strip Accent Light"))) }
        val sheet = MoreInfoSheet(context(store)) {}
        activity.setContentView(sheet)
        sheet.show("light.strip")
        ShadowLooper.idleMainLooper()
        val title = all(sheet).filterIsInstance<GeckoCutText>().single { it.text.toString() == "Upstairs Guest Bedroom Reading Nook Strip Accent Light" }
        assertFalse(title.clip)
        assertEquals(1, title.maxLines)
    }

    @Test
    fun aOneLineTodoSummaryIsClippedAndAMultilineOneOnlyBefore202612() {
        // HA 2026.12 (ha-row-item's `.headline` around `.column`) and 2026.11 (mwc's text box around `.column`): a
        // one-line row's summary is clipped with no "…". From 2026.12 a row with a due date or a description wraps its
        // summary (`.multiline .column`). Before, mwc's text box is `nowrap` for every line of the row: the summary and
        // the due time are one line each, clipped with no "…" (#2936; the device run drew 2026.11 as 2026.12 until #2882).
        for (version in listOf("2026.12.0", "2026.11.0")) {
            val todo = TodoListCardView(context(haConfig = JSONObject().put("version", version)), CardConfig("todo-list", JSONObject("""{"type": "todo-list", "entity": "todo.chores"}""")))
            activity.setContentView(todo)
            todo.setItemsForTest(listOf(
                TodoItem("1", "Replace the hallway bulb", false, due = "2026-12-03"),
                TodoItem("2", "Wipe the oven door", true),
            ))
            val texts = all(todo).filterIsInstance<TextView>()
            val oneLine = texts.single { it.text.toString() == "Wipe the oven door" }
            assertTrue(version, oneLine is GeckoCutText && oneLine.clip)
            lay(oneLine, 40, View.MeasureSpec.EXACTLY)
            assertEquals(version, "Wipe the oven door", oneLine.layout.text.toString())
            assertEquals(version, 0, oneLine.layout.getEllipsisCount(0))
            val multi = texts.single { it.text.toString() == "Replace the hallway bulb" }
            assertFalse(version, multi is GeckoCutText && multi.clip)
            if (version == "2026.11.0") {
                lay(multi, 40, View.MeasureSpec.EXACTLY)
                assertEquals("$version: no ellipsis", 0, multi.layout.getEllipsisCount(0))
                assertEquals("$version: the summary is one line, cut", multi.text.length, multi.layout.getLineEnd(0))
                val due = texts.single { it.parent?.javaClass?.simpleName == "DueRow" }
                lay(due, 30, View.MeasureSpec.EXACTLY)
                assertEquals("$version: the due time is one line, cut", due.text.length, due.layout.getLineEnd(0))
            }
        }
    }
}
