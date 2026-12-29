/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.text.Spanned
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdCheckboxSpan
import dev.glassworks.engine.vitro.cards.MdLinkSpan
import dev.glassworks.engine.vitro.cards.MdListSymbol
import dev.glassworks.engine.vitro.cards.MdSheet
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Tap, hold and double-tap actions on `markdown` cards (#3354), including verifying that links inside an interactive
 * markdown card take priority over the card's own actions on tap, long press, and double tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownActionsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val navigated = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val services = ArrayList<String>()

    private fun makeCtx(store: EntityStore = EntityStore()): VitroCardContext {
        val session = VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = store,
            accessToken = { "test-token" },
            callService = { domain, service, _, _ -> services += "$domain.$service" },
            navigate = { navigated += it },
            openMoreInfo = { moreInfo += it },
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
    }

    private fun layout(v: View, w: Int = 600, h: Int = 400) {
        activity.setContentView(v)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST),
        )
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun tapAt(target: View, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        val eUp = MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, x, y, 0)
        target.dispatchTouchEvent(eDown)
        target.dispatchTouchEvent(eUp)
        eDown.recycle()
        eUp.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun longPressAt(target: View, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        val eDown = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0)
        target.dispatchTouchEvent(eDown)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.HOLD_MS + 100L, TimeUnit.MILLISECONDS)
        val eUp = MotionEvent.obtain(down, down + ActionGestures.HOLD_MS + 100L, MotionEvent.ACTION_UP, x, y, 0)
        target.dispatchTouchEvent(eUp)
        eDown.recycle()
        eUp.recycle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun allViews(root: View): List<View> = buildList {
        add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) addAll(allViews(root.getChildAt(i)))
    }

    private fun cardCoordsOf(card: View, child: View, localX: Float, localY: Float): Pair<Float, Float> {
        var x = localX
        var y = localY
        var cur: View? = child
        while (cur != null && cur !== card) {
            x += cur.left
            y += cur.top
            cur = cur.parent as? View
        }
        return x to y
    }

    @Test
    fun markdownCardWithoutActionsOrOnlyNoneIsNotInteractive() {
        val plain = MarkdownCardView(makeCtx(), CardConfig("markdown", raw = JSONObject("""{"type":"markdown","content":"Plain text"}""")))
        assertFalse(plain.isClickable)
        assertFalse(plain.isFocusable)
        assertNull(plain.foreground)

        val explicitNone = MarkdownCardView(
            makeCtx(),
            CardConfig(
                "markdown",
                raw = JSONObject(
                    """{
                        "type": "markdown",
                        "content": "Plain text",
                        "tap_action": {"action": "none"},
                        "hold_action": {"action": "none"},
                        "double_tap_action": {"action": "none"}
                    }""",
                ),
            ),
        )
        assertFalse(explicitNone.isClickable)
        assertFalse(explicitNone.isFocusable)
        assertNull(explicitNone.foreground)
    }

    @Test
    fun markdownCardLinksWinOnTapLongPressAndDoubleTapWhilePlainTextAndTitleRunCardActions() {
        val card = MarkdownCardView(
            makeCtx(),
            CardConfig(
                "markdown",
                raw = JSONObject(
                    """{
                        "type": "markdown",
                        "title": "Quick Note",
                        "content": "[KitchenLink](/kitchen)\n\nPlain body text below",
                        "tap_action": {"action": "navigate", "navigation_path": "/card-tap"},
                        "hold_action": {"action": "perform-action", "perform_action": "script.card_hold"},
                        "double_tap_action": {"action": "more-info", "entity": "light.hall"}
                    }""",
                ),
            ),
        )
        assertTrue(card.isClickable)
        assertTrue(card.isFocusable)
        assertNotNull(card.foreground)
        @Suppress("DEPRECATION")
        val info = AccessibilityNodeInfo.obtain()
        card.onInitializeAccessibilityNodeInfo(info)
        assertEquals("android.widget.Button", info.className)
        @Suppress("DEPRECATION")
        info.recycle()

        layout(card)
        val textViews = allViews(card).filterIsInstance<TextView>()
        val titleTv = textViews.first { it.text.toString() == "Quick Note" }
        val linkTv = textViews.first { tv ->
            val sp = tv.text as? Spanned ?: return@first false
            sp.getSpans(0, sp.length, MdLinkSpan::class.java).isNotEmpty()
        }
        val plainTv = textViews.first { "Plain body text" in it.text.toString() }

        // 1. Tap on the link opens the link's href and does NOT trigger the card's tap_action.
        val (lx, ly) = cardCoordsOf(card, linkTv, linkTv.totalPaddingLeft + 8f, linkTv.totalPaddingTop + 8f)
        tapAt(card, lx, ly)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals("tap on link must navigate to link href only", listOf("/kitchen"), navigated)
        assertTrue("tap on link must not fire card hold", services.isEmpty())
        assertTrue("tap on link must not fire card double-tap", moreInfo.isEmpty())

        // 2. Long press on the link must NOT trigger the card's hold_action.
        navigated.clear()
        longPressAt(card, lx, ly)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertTrue("long press on link must not fire card hold_action", services.isEmpty())
        assertFalse("long press on link must not fire card tap_action", "/card-tap" in navigated)

        // 3. Double tap on the link must NOT trigger the card's double_tap_action.
        navigated.clear()
        tapAt(card, lx, ly)
        tapAt(card, lx, ly)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertTrue("double tap on link must not fire card double_tap_action", moreInfo.isEmpty())
        assertFalse("double tap on link must not fire card tap_action", "/card-tap" in navigated)

        // 4. Tap on plain text runs the card's tap_action.
        navigated.clear()
        val (px, py) = cardCoordsOf(card, plainTv, plainTv.totalPaddingLeft + 8f, plainTv.totalPaddingTop + 8f)
        tapAt(card, px, py)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("/card-tap"), navigated)

        // 5. Long press on plain text runs the card's hold_action.
        longPressAt(card, px, py)
        assertEquals(listOf("script.card_hold"), services)

        // 6. Double tap on plain text runs the card's double_tap_action.
        tapAt(card, px, py)
        tapAt(card, px, py)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("light.hall"), moreInfo)

        // 7. Tap on the card's title header runs the card's tap_action.
        navigated.clear()
        val (tx, ty) = cardCoordsOf(card, titleTv, titleTv.totalPaddingLeft + 8f, titleTv.totalPaddingTop + 8f)
        tapAt(card, tx, ty)
        shadowOf(Looper.getMainLooper()).idleFor(ActionGestures.DOUBLE_TAP_MS + 50L, TimeUnit.MILLISECONDS)
        assertEquals(listOf("/card-tap"), navigated)
    }

    @Test
    fun textOnlyMarkdownCardSupportsTapAction() {
        val card = MarkdownCardView(
            makeCtx(),
            CardConfig(
                "markdown",
                raw = JSONObject(
                    """{
                        "type": "markdown",
                        "text_only": true,
                        "content": "Text only banner",
                        "tap_action": {"action": "navigate", "navigation_path": "/banner"}
                    }""",
                ),
            ),
        )
        assertTrue(card.isClickable)
        assertTrue(card.isFocusable)
        assertNotNull(card.foreground)
        layout(card)

        tapAt(card, 20f, 10f)
        assertEquals(listOf("/banner"), navigated)
    }

    private fun alertCard(content: String): MarkdownCardView {
        val raw = JSONObject().put("type", "markdown").put("content", content)
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/card"))
        return MarkdownCardView(makeCtx(), CardConfig("markdown", raw = raw)).also { layout(it, h = 2000) }
    }

    @Test
    fun alertLinksWinOverTheCardAndStrippedAttributesCannotCreateActions() {
        val card = alertCard(
            """<ha-alert title="A &amp; B" dismissable narrow style="display:none" onclick="bad()"><a slot="action" href="/door">Door</a> <a href="java&#115;cript:bad()">Bad</a><img src="javascript:bad()" onerror="bad()"></ha-alert>""",
        )
        val alert = allViews(card).filterIsInstance<HaAlert>().single()
        val texts = allViews(alert).filterIsInstance<TextView>()
        assertEquals(listOf("A & B", "Door Bad"), texts.map { it.text.toString() })
        val body = texts.last()
        val text = body.text as Spanned
        assertEquals("/door", text.getSpans(0, text.length, MdLinkSpan::class.java).single().href)
        val (x, y) = cardCoordsOf(card, body, 5f, 8f)
        tapAt(card, x, y)
        assertEquals(listOf("/door"), navigated)
    }

    @Test
    fun onlyLinesWithHebrewUseTheTallerFallbackFont() {
        val card = alertCard("""<ha-alert title="דלת">Hall<br>פתוח<br>Door</ha-alert>""")
        val (title, body) = allViews(card).filterIsInstance<TextView>()
        val hebrew = dev.glassworks.engine.vitro.ui.hebrewLine(title.text, title.textSize)!!.sum()
        val layout = body.layout
        fun height(i: Int) = layout.getLineBottom(i) - layout.getLineTop(i)
        assertEquals(hebrew, title.height)
        assertEquals(hebrew, height(1))
        assertEquals(height(0), height(2))
        assertTrue(height(0) < hebrew)
    }

    @Test
    fun anUnknownTypeKeepsTheIconSpaceWithoutTheIconOrTint() {
        val card = alertCard("<ha-alert>Default</ha-alert>\n\n<ha-alert alert-type=\"WARNING\">Unknown</ha-alert>")
        val (normal, unknown) = allViews(card).filterIsInstance<HaAlert>()
        assertNotNull(normal.foreground)
        assertNull(unknown.foreground)
        assertEquals(View.INVISIBLE, unknown.getChildAt(0).visibility)
        assertEquals(normal.getChildAt(1).left, unknown.getChildAt(1).left)
        assertEquals(normal.getChildAt(1).width, unknown.getChildAt(1).width)
    }

    @Test
    fun githubAlertsKeepWrittenWordsAndIgnoreExamplesInCode() {
        val card = alertCard(
            "> [!nOte] The door is open\n\n> [!TIP] **Lock**\n> it\n\n> Before [!CAUTION] after\n\n" +
                "> [!warning]\n> **[!warning]**\n\n`> [!TIP]`\n\n> [!other] text",
        )
        val alerts = allViews(card).filterIsInstance<HaAlert>()
        assertEquals(listOf("The door is open", "Lockit", "Before after", "[!warning]"),
            alerts.map { alert -> allViews(alert).filterIsInstance<TextView>().joinToString("") { it.text.toString() } })
    }

    @Test
    fun referenceLinksNavigateAndBlockedSchemesMatchInlineLinks() {
        val card = MarkdownCardView(
            makeCtx(),
            CardConfig(
                "markdown",
                raw = JSONObject().put("type", "markdown").put(
                    "content",
                    "See [manual][m], [bad1][j] and [bad2][d].\n\n[m]: /lovelace/manual\n[j]: javascript:alert(1)\n[d]: data:text/html,hi",
                ),
            ),
        )
        layout(card)
        val tvs = allViews(card).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
        assertEquals("definitions are hidden", 1, tvs.size)
        val tv = tvs.single()
        assertFalse("definition text not shown", tv.text.toString().contains("[m]:"))
        val spanned = tv.text as Spanned
        val spans = spanned.getSpans(0, spanned.length, MdLinkSpan::class.java)
        assertEquals("only the HA reference link is clickable", 1, spans.size)
        assertEquals("/lovelace/manual", spans.single().href)
        val spanStart = spanned.getSpanStart(spans.single())
        val (lx, ly) = cardCoordsOf(card, tv, tv.totalPaddingLeft + tv.layout.getPrimaryHorizontal(spanStart) + 6f, tv.totalPaddingTop + 8f)
        tapAt(card, lx, ly)
        assertEquals(listOf("/lovelace/manual"), navigated)
    }

    @Test
    fun outsideLinksStayOnTheDashboardAndLeaveTapsToTheCard() {
        val card = alertCard("[Space](https://example.com/Upper%20floor) [Query](https://example.com/?a=1&b=2) [Anchor](#other)")
        val text = allViews(card).filterIsInstance<TextView>().single { it.text.startsWith("Space") }
        for (word in listOf("Space", "Query", "Anchor")) text.tapMarkdownAt(text.text.toString().indexOf(word))
        assertEquals(listOf("/card", "/card", "/card"), navigated)
    }

    @Test
    fun emailAutolinksRenderWithoutLeavingTheDashboardOnTap() {
        val card = MarkdownCardView(
            makeCtx(),
            CardConfig(
                "markdown",
                raw = JSONObject().put("type", "markdown").put("content", "Write me@example.com or <ops@example.com>."),
            ),
        )
        layout(card)
        val tv = allViews(card).filterIsInstance<TextView>().single { it.text.contains("me@example.com") }
        val spanned = tv.text as Spanned
        assertEquals("mailto links never install MdLinkSpan", 0, spanned.getSpans(0, spanned.length, MdLinkSpan::class.java).size)
        assertTrue(
            "both email addresses are underlined as links",
            spanned.getSpans(0, spanned.length, dev.glassworks.engine.vitro.ui.GeckoUnderlineSpan::class.java).size >= 2,
        )
        val off = tv.text.toString().indexOf("me@example.com") + 2
        val (ex, ey) = cardCoordsOf(card, tv, tv.totalPaddingLeft + tv.layout.getPrimaryHorizontal(off) + 2f, tv.totalPaddingTop + 8f)
        tapAt(card, ex, ey)
        assertEquals(emptyList<String>(), navigated)
        assertEquals(emptyList<String>(), moreInfo)
        assertEquals(emptyList<String>(), services)
    }

    @Test
    fun orderedMarkersLeaveOneSpaceInTheItemsFontInBothDirections() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        val items = (1..100).joinToString("\n") { "$it. Entry" }
        val sheet = MdSheet.parse("li:last-child { font-size: 20px; font-weight: bold }")
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (rtl in listOf(false, true)) {
                metrics.density = dp
                val body = LinearLayout(activity)
                MarkdownRenderer(makeCtx()).apply { ownRtl = rtl }.render(items, body, sheet = sheet)
                layout(body, w = 800, h = 10000)
                val texts = allViews(body).filterIsInstance<TextView>()
                for (number in listOf(1, 12, 100)) {
                    val marker = texts.single { it.text.toString().trimStart('\u200F') == "$number." }
                    val frame = marker.parent as View
                    val gap = if (rtl) marker.left - frame.width else -marker.right
                    val case = "$number at $dp, rtl=$rtl"
                    assertEquals(case, (if (number == 100) 20f else 14f) * dp, marker.textSize, 0.01f)
                    assertEquals(case, 1, marker.lineCount)
                    assertEquals(case, marker.paint.measureText(" "), gap.toFloat(), 0.51f)
                }
            }
        } finally {
            metrics.density = original
        }
    }

    @Test
    fun mixedTaskListsKeepOrdinaryBulletsNestedCheckboxesAndClickableLinks() {
        val card = alertCard("- Groceries\n- [ ] [Filters](/filters)\n  - [x] Bulbs\n  - Tape\n- Soap")
        val views = allViews(card)
        val markers = views.filterIsInstance<MdListSymbol>()
        assertEquals("only ordinary entries have bullets", 3, markers.size)
        // The task hides its own marker. Tape, an ordinary nested item, has Gecko's hollow circle.
        val tape = markers[1]
        val image = Bitmap.createBitmap(tape.width, tape.height, Bitmap.Config.ARGB_8888)
        tape.draw(Canvas(image))
        assertTrue("Tape has a ring with a clear center", (0 until image.height).any { y ->
            val ink = (0 until image.width).filter { x -> image.getPixel(x, y) != 0 }
            ink.isNotEmpty() && image.getPixel((ink.first() + ink.last()) / 2, y) == 0
        })
        val texts = views.filterIsInstance<TextView>()
        fun checked(label: String): Boolean {
            val s = texts.single { it.text.contains(label) }.text as Spanned
            return s.getSpans(0, s.length, MdCheckboxSpan::class.java).single().checked
        }
        assertFalse(checked("Filters"))
        assertTrue(checked("Bulbs"))
        val link = texts.single { it.text.contains("Filters") }
        link.tapMarkdownAt(link.text.indexOf("Filters") + 2)
        assertEquals(listOf("/filters"), navigated)
    }

    @Test
    fun markdownCardDrawsTaskCheckboxesAndAnnouncesStateForTalkBack() {
        val ctx = makeCtx()
        val card = MarkdownCardView(
            ctx,
            CardConfig(
                "markdown",
                raw = JSONObject().put("type", "markdown").put("content", "- [ ] Filters\n- [x] Bulbs"),
            ),
        )
        layout(card)
        val tvs = allViews(card).filterIsInstance<TextView>().filter { it.text.contains("Filters") || it.text.contains("Bulbs") }
        assertEquals("both task items rendered", 2, tvs.size)
        assertFalse("a task checkbox replaces the bullet", allViews(card).any { it is MdListSymbol })
        val open = tvs.single { it.text.contains("Filters") }
        val done = tvs.single { it.text.contains("Bulbs") }
        val openSpans = (open.text as Spanned).getSpans(0, open.text.length, android.text.style.ReplacementSpan::class.java)
        val doneSpans = (done.text as Spanned).getSpans(0, done.text.length, android.text.style.ReplacementSpan::class.java)
        assertEquals("unchecked task item draws a checkbox span in markdown card", 1, openSpans.size)
        assertEquals("checked task item draws a checkbox span in markdown card", 1, doneSpans.size)
        val width = openSpans.single().getSize(open.paint, open.text, 0, 1, null)
        assertEquals("no left margin, just the box and trailing margin", 17f * ctx.dp, width.toFloat(), 0.5f)
        assertNotNull("unchecked item has TalkBack description", open.contentDescription)
        assertNotNull("checked item has TalkBack description", done.contentDescription)
        assertTrue(
            "TalkBack distinguishes checked vs unchecked checkbox (${open.contentDescription} vs ${done.contentDescription})",
            open.contentDescription.toString().replace("Filters", "") != done.contentDescription.toString().replace("Bulbs", ""),
        )
    }
}

/** Tap the glyph or inline picture at [offset] through the whole window. */
internal fun TextView.tapMarkdownAt(offset: Int) {
    val at = IntArray(2).also { getLocationInWindow(it) }
    val x = at[0] + totalPaddingLeft + (layout.getPrimaryHorizontal(offset) + layout.getPrimaryHorizontal(offset + 1)) / 2f
    val line = layout.getLineForOffset(offset)
    val y = at[1] + totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
    val t = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(t, t + 40, action, x, y, 0)
        rootView.dispatchTouchEvent(event)
        event.recycle()
    }
    shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
}
