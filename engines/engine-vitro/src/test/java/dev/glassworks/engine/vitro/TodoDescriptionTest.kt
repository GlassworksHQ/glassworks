/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.Spanned
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.MdCheckboxSpan
import dev.glassworks.engine.vitro.cards.MdImageSpan
import dev.glassworks.engine.vitro.cards.MdLinkSpan
import dev.glassworks.engine.vitro.cards.MdTableView
import dev.glassworks.engine.vitro.cards.MdTypefaceSpan
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.TodoMarkdown
import dev.glassworks.engine.vitro.cards.TodoText
import dev.glassworks.engine.vitro.cards.homePathOf
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoUnderlineSpan
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.concurrent.TimeUnit

/** A to-do item's description as Markdown, cut at three lines (#3692). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TodoDescriptionTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val navigated = mutableListOf<String>()

    private fun ctx(version: String) = testContext(activity, store, session = testSession(
        store, haConfig = { JSONObject().put("version", version) }, navigate = { navigated += it }))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(description: String?, version: String = "2026.12.0", features: Int = 4): TodoListCardView {
        store.putLocal(EntityState("todo.chores", "1", mapOf("supported_features" to features)))
        val card = TodoListCardView(ctx(version), LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores"}""")))
        activity.setContentView(card)
        card.setItemsForTest(listOf(TodoItem("a", "Filters", false, description = description)))
        idleMainLooper(100, TimeUnit.MILLISECONDS)
        return card
    }

    private fun shown(card: View) = all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.layout.text.toString() }.let { it.drop(it.indexOf("Filters") + 1) }

    private fun blocks(md: String) = TodoMarkdown(ctx("2026.12.0")).blocks(md).let { (b, last) -> b.map { it.text.toString() to it.gapCss } to last }

    @Test
    fun paragraphsListsAndRulesHaveTheirOwnSpacing() {
        assertEquals(listOf("Ask for the F7 ones, see the sheet" to 0f) to 0f, blocks("Ask for the **F7** ones,\nsee the [sheet](https://example.com)"))
        assertEquals("a list has a line's margin around it", listOf("Bring" to 0f, "Towels" to 12f, "Games" to 0f, "Then go" to 12f) to 0f, blocks("Bring\n\n- Towels\n- *Games*\n\nThen go"))
        assertEquals(listOf("One" to 12f, "Two" to 0f) to 12f, blocks("1. One\n2. Two"))
        assertEquals("a rule too", listOf("One" to 0f, "Two" to 0f) to 0f, blocks("One\n\n---\n\nTwo"))
        assertEquals("nothing but a rule", emptyList<Pair<String, Float>>() to 0f, blocks("---"))
    }

    @Test
    fun descriptionTablesKeepCellsAndDoNotSpendTextLines() {
        val table = "| Part | Count |\n|:-----|------:|\n| Bulbs | 12 |\n| Fuses | 6 |"
        for (version in listOf("2026.11.0", "2026.12.0")) {
            val mixed = card("First note\n\n$table\n\nLast note", version)
            val grid = all(mixed).filterIsInstance<MdTableView>().single()
            val cells = all(grid).filterIsInstance<TextView>().map { it.text.toString() }
            assertEquals(version, listOf("Part", "Count", "Bulbs", "12", "Fuses", "6"), cells)
            assertTrue("text below the table stays visible", shown(mixed).contains("Last note"))
            val afterThree = card("One\n\nTwo\n\nThree\n\n$table", version)
            assertTrue(version, all(afterThree).filterIsInstance<MdTableView>().single().isShown)
            assertEquals("the last line is whole", "Three", shown(afterThree)[2])
        }
    }

    @Test
    fun descriptionImagesKeepTheirPlaceAmongWordsAndLinks() {
        val c = card("""Take <img width="24" height="18" src="/local/brand.png"> [outside](/lovelace/yard).""")
        val tv = all(c).filterIsInstance<TextView>().single { it.text.contains("outside") }
        val text = tv.text as Spanned
        val span = text.getSpans(0, text.length, MdImageSpan::class.java).single()
        assertEquals("/local/brand.png", span.src)
        assertEquals(36, span.w)
        assertEquals(27, span.h)
        assertEquals("Take ", text.toString().substring(0, text.getSpanStart(span)))
        assertEquals(" outside.", text.toString().substring(text.getSpanEnd(span)))
        assertEquals(1, text.getSpans(0, text.length, MdLinkSpan::class.java).size)
        val rejected = card("![outside](data:image/png,not-base64)")
        assertEquals(listOf("outside"), shown(rejected))
        assertTrue(all(rejected).filterIsInstance<TextView>().none { v ->
            val s = v.text as? Spanned
            s != null && s.getSpans(0, s.length, MdImageSpan::class.java).isNotEmpty()
        })
    }

    @Test
    fun rtlDirectionMarkKeepsTheTallPictureOnItsOwnLine() {
        val original = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val c = card("""Hello<br><img width="100" height="200" src="/local/x.png">""")
            val layout = all(c).filterIsInstance<TodoText>().single { it.text.startsWith("Hello") }.layout
            assertEquals(2, layout.lineCount)
            assertTrue("page direction mark", layout.text.startsWith("\u200F"))
            assertTrue("Hello is one ordinary line, got ${layout.getLineBottom(0)}", layout.getLineBottom(0) < 40)
            assertTrue("the picture gets 200 CSS px", layout.getLineBottom(1) - layout.getLineTop(1) >= 300)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(original, notify = false)
        }
    }

    @Test
    fun tablePicturesAnnounceAlternativeTextBesideTheWords() {
        val grid = all(card("| Part |\n|---|\n| Take ![Filter](/local/x.png) outside |")).filterIsInstance<MdTableView>().single()
        val cell = all(grid).filterIsInstance<TextView>().single { it.text.contains("Take") }
        assertEquals("Take Filter outside", cell.contentDescription?.toString())
    }

    @Test
    fun aPictureOnTheThirdLineStaysBeforeTheEllipsis() {
        val c = card("""One<br>Two<br>Take <img width="24" height="18" src="/local/brand.png"> outside<br>Four""")
        val text = all(c).filterIsInstance<TodoText>().single { it.text.startsWith("One") }.layout.text as Spanned
        assertEquals("One\nTwo\nTake \uFFFC outside…", text.toString())
        assertEquals(1, text.getSpans(0, text.length, MdImageSpan::class.java).size)
    }

    @Test
    fun plainTextSkipsTheParser() {
        for (s in listOf("About the kitchen tap, mornings only", "Call at 10.30", "It's 5 o'clock", "a - b")) assertTrue(s, TodoMarkdown.isPlain(s))
        for (s in listOf("**now**", "- a", "1. a", "2) b", "a\nb", "see https://x.example", "www.x.example", "me@x.example", "a & b", "`x`", "---", "----", " - - -", "-")) assertFalse(s, TodoMarkdown.isPlain(s))
    }

    @Test
    fun threeLinesAreShownAndTheThirdEndsInDotsWhenMoreFollows() {
        for (version in listOf("2026.12.0", "2026.11.0")) {
            assertEquals(version, listOf("One", "Two", "Three…"), shown(card("One\n\nTwo\n\nThree\n\nFour", version)))
            assertEquals(version, listOf("One", "Two", "Three"), shown(card("One\n\nTwo\n\nThree", version)))
            val picture = card("![Doorbell](/local/x.png)", version)
            val tv = all(picture).filterIsInstance<TodoText>().single { it.contentDescription == "Doorbell" }
            val body = tv.text as Spanned
            assertEquals("$version: a picture alone", "/local/x.png", body.getSpans(0, body.length, MdImageSpan::class.java).single().src)
        }
        val long = "word ".repeat(120)
        val both = card("First\n\n$long\n\nLast")
        val views = all(both).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.takeLast(2)
        assertEquals("one line, then two of the long one", listOf(1, 2), views.map { it.lineCount })
        assertTrue(views.last().layout.text.endsWith("word…"))
        assertEquals("a list too", listOf("One", "Two", "Three…"), shown(card("- One\n- Two\n- *Three*\n- Four")))
    }

    /** [md]'s lines as they're drawn, in a card [css] px wide. */
    private fun lines(md: String?, css: Int, features: Int = 4, version: String = "2026.12.0"): List<String> {
        val card = card(md, version, features)
        card.layoutParams = card.layoutParams.apply { width = (css * activity.resources.displayMetrics.density).toInt() }
        idleMainLooper(100, TimeUnit.MILLISECONDS)
        return all(card).filterIsInstance<TodoText>().filter { it.isShown }.flatMap { v ->
            (0 until v.lineCount).map { v.layout.text.subSequence(v.layout.getLineStart(it), v.layout.getLineEnd(it)).toString().trimEnd() }
        }
    }

    @Test
    fun a202611RowHasMaterialsLetterSpacing() {
        fun spacing(version: String) = all(card("Text", version)).filterIsInstance<TextView>()
            .filter { it.text.toString() in listOf("Filters", "Text") }.map { it.letterSpacing * it.textSize / activity.resources.displayMetrics.density }
        assertEquals(2, spacing("2026.11.0").size)
        for (css in spacing("2026.11.0")) assertEquals(0.13f, css, 0.005f)
        assertEquals(listOf(0f, 0f), spacing("2026.12.0"))
    }

    @Test
    fun anEmptyListsMessageSitsWhereThePageHasIt() {
        // Measured in GeckoView at 324 px (#3918): the message's text in the card, and the next header's under it.
        for ((version, want) in listOf("2026.12.0" to listOf(33.2f, 32f, 85f), "2026.11.0" to listOf(40.5f, 32f, 83.6f))) {
            val card = card(null, version)
            card.layoutParams = card.layoutParams.apply { width = 486 }
            card.setItemsForTest(listOf(TodoItem("a", "Done", true)))
            idleMainLooper(100, TimeUnit.MILLISECONDS)
            val at = IntArray(2)
            val origin = IntArray(2).also { card.getLocationInWindow(it) }
            fun place(key: String) = all(card).filterIsInstance<TextView>()
                .single { it.isShown && it.text.toString() == HaText.ui("ui.panel.lovelace.cards.todo-list.$key") }
                .let { v -> v.getLocationInWindow(at); (at[0] - origin[0] + v.paddingLeft) / 1.5f to (at[1] - origin[1] + v.baseline) / 1.5f }
            val message = place("no_unchecked_items")
            // From Roboto's baseline up to its text's top: 20 device px at 21.
            assertEquals("$version: down", want[0], message.second - 20 / 1.5f, 1.4f)
            assertEquals("$version: in", want[1], message.first, 1f)
            assertEquals("$version: the next header", want[2], place("checked_items").second - message.second, 1.4f)
        }
    }

    /** A "Completed" too wide by a hair broke before its last letter. */
    @Test
    fun aHeaderKeepsItsWordsWhole() {
        for (version in listOf("2026.12.0", "2026.11.0")) for (css in listOf(150, 120)) {
            val card = card(null, version, features = 2)
            card.layoutParams = card.layoutParams.apply { width = (css * 1.5f).toInt() }
            card.setItemsForTest(listOf(TodoItem("a", "Done", true)))
            idleMainLooper(100, TimeUnit.MILLISECONDS)
            val title = all(card).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items") }
            if (version == "2026.11.0" || css == 150) assertEquals("$version at $css", 1, title.lineCount)
        }
    }

    /** Android 10 lays a text with spans out another way. */
    @Test
    @Config(sdk = [29, 34])
    fun aCutTextOfSeveralLinesIsLaidOutOnOldAndroidsToo() {
        for (md in listOf("Ask for the **F7** ones, see the [spec sheet](/lovelace/filters)", "word ".repeat(120))) {
            for (version in listOf("2026.12.0", "2026.11.0")) {
                val lines = lines(md, 120, version = version).takeLast(3)
                assertTrue("$version: $lines", lines.size == 3 && lines.last().endsWith("…"))
            }
        }
    }

    @Test
    fun aNarrowRowBreaksBetweenWordsOnlyAndTheCutEndsTheLineItWasOn() {
        assertEquals(listOf("Filters", "Ask for the", "F7 ones,", "see the…"), lines("Ask for the **F7** ones, see the [spec sheet](/lovelace/filters)", 150))
        assertEquals("words wider than the row stay whole", listOf("Filters", "Towels", "Sunscreen"), lines("- Towels\n- Sunscreen", 150))
        // A delete button leaves the text next to nothing.
        assertEquals(listOf("Filters", "Order", "some"), lines("Order some", 150, features = 2))
        val cut = lines("one two three four five six seven eight nine ten", 150)
        assertEquals("a cut line gives up letters only for the dots", 4, cut.size)
        assertTrue(cut.toString(), cut.last().endsWith("…") && !cut.last().endsWith(" …"))
    }

    @Test
    fun aListKeepsItsMarginUnderItAndItsBulletsRoom() {
        for (version in listOf("2026.12.0", "2026.11.0")) {
            fun tops(md: String): List<Int> {
                val card = card(md, version)
                val at = IntArray(2)
                val texts = all(card).filterIsInstance<TodoText>().filter { it.isShown }
                // The texts' column, in its row.
                return texts.map { v -> v.getLocationInWindow(at); at[1] + v.baseline } + (texts.last().parent.parent as View).height
            }
            val plain = tops("One\n\nTwo\n\nThree")
            val list = tops("- One\n- Two\n- Three")
            fun steps(t: List<Int>) = t.zipWithNext { a, b -> b - a }.takeLast(3).take(2)
            // At 1.5x a bullet lifts its line by a device px, and the list has 18 px above and below it.
            assertEquals(version, steps(plain).map { it + 1 }, steps(list))
            assertEquals("$version: the height", (3 + 36).toFloat(), (list.last() - plain.last()).toFloat(), 1f)
        }
    }

    @Test
    fun whatIsCutIsStillReadOut() {
        val card = card("One two\n\nTwo\n\nThree\n\nFour")
        val last = all(card).filterIsInstance<TodoText>().last { it.isShown }
        assertEquals("Three…" to "Three", last.layout.text.toString() to last.contentDescription?.toString())
        assertNull(all(card).filterIsInstance<TodoText>().first { it.text.toString() == "Two" }.contentDescription)
    }

    private fun tap(card: View, v: TextView, word: String, dy: Float = 0f) {
        tapAt(card, v, v.text.toString().indexOf(word) + 1, dy)
    }

    private fun tapAt(card: View, v: TextView, i: Int, dy: Float = 0f, dx: Float = 1f) {
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        val x = at[0] + v.totalPaddingLeft + v.layout.getPrimaryHorizontal(i) + dx
        val line = v.layout.getLineForOffset(i)
        val y = at[1] + v.totalPaddingTop + (v.layout.getLineTop(line) + v.layout.getLineBottom(line)) / 2f
        val t = SystemClock.uptimeMillis()
        for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_UP to dy)) {
            val e = MotionEvent.obtain(t, t + 40, a, x, y + d, 0)
            card.rootView.dispatchTouchEvent(e)
            e.recycle()
        }
        idleMainLooper(400, TimeUnit.MILLISECONDS)
    }

    @Test
    fun aLinkOpensFromATapOnItsWordsAndTheRestOfTheRowOpensTheItem() {
        val card = card("See the [spec sheet](/lovelace/filters) first")
        val text = all(card).filterIsInstance<TextView>().first { it.text.startsWith("See the") }
        tap(card, text, "spec")
        assertEquals(listOf("/lovelace/filters"), navigated)
        assertNull("the item stays closed", card.editDialog)
        navigated.clear()
        tap(card, text, "sheet", dy = 80f)
        assertEquals("a finger lifted elsewhere", emptyList<String>(), navigated)
        assertNull(card.editDialog)
        tap(card, text, "first")
        assertEquals(emptyList<String>(), navigated)
        assertNotNull("the item opens", card.editDialog)
    }

    @Test
    fun aLinkWithThisHomeAssistantsOwnAddressOpensItsPage() {
        val base = ctx("2026.12.0").haBase
        val card = card("See the [spec sheet]($base/lovelace/filters?a=1#top) first")
        tap(card, all(card).filterIsInstance<TextView>().first { it.text.startsWith("See the") }, "spec")
        assertEquals(listOf("/lovelace/filters?a=1#top"), navigated)
        fun page(href: String) = homePathOf(href, "https://homeassistant.local")
        assertEquals("/x", page("https://homeassistant.local:443/x"))
        assertEquals("/", page("HTTPS://homeassistant.local"))
        assertEquals("/?a", page("https://homeassistant.local?a"))
        for (href in listOf(
            "http://homeassistant.local/x", "https://homeassistant.local:8123/x", "https://homeassistant.local.example.com/x",
            "https://homeassistant.local@example.com/x", "https://homeassistant.local//example.com", "//homeassistant.local/x", "x",
        )) assertNull(href, page(href))
    }

    @Test
    fun aLinkOutOfHomeAssistantIsTextThatLooksLikeOne() {
        for (href in listOf("https://example.com/Upper%20floor", "https://example.com/?a=1&b=2", "#other", "//example.com/filters", "javascript:alert(1)", "mailto:a@example.com", "filters")) {
            // Raw HTML too: Markdown drops some of these by itself.
            for (md in listOf("See the [spec sheet]($href) first", "See the <a href=\"$href\">spec sheet</a> first")) {
                val card = card(md)
                val text = all(card).filterIsInstance<TextView>().first { it.text.startsWith("See the") }
                tap(card, text, "spec")
                assertEquals(md, emptyList<String>(), navigated)
                assertNotNull("$md: the row's tap", card.editDialog)
                card.editDialog!!.close()
                idleMainLooper(400, TimeUnit.MILLISECONDS)
            }
        }
        val blocks = TodoMarkdown(ctx("2026.12.0")).blocks("the [sheet](https://example.com)").first
        assertEquals(1, (blocks.single().text as Spanned).getSpans(0, 9, GeckoUnderlineSpan::class.java).size)
    }

    /** One crisp pixel in the link's color, which stops short of the "p": Android's own is spread over two, through the letter (#5032). */
    @Test @Config(qualifiers = "mdpi")
    fun aLinksLineIsTheBrowsers() {
        val card = TodoListCardView(ctx("2026.12.0"), LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores"}""")))
        activity.setContentView(card)
        card.setItemsForTest(listOf(TodoItem("1", "Oven", false, description = "[manual page](https://example.com)")))
        card.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, 400, card.measuredHeight)
        val link = all(card).filterIsInstance<TodoText>().first { it.text.toString() == "manual page" }
        val span = (link.text as Spanned).getSpans(0, 1, GeckoUnderlineSpan::class.java).single()
        val bmp = Bitmap.createBitmap(link.width, link.height, Bitmap.Config.ARGB_8888).also { link.draw(Canvas(it)) }
        val wide = link.layout.getLineWidth(0).toInt()
        val rows = (link.baseline + 1 until link.height).map { y -> (0 until wide).count { x -> bmp.getPixel(x, y) == span.color } }
        assertEquals("one row of whole pixels: $rows of $wide", 1, rows.count { it > wide * 0.6 })
        assertTrue("a gap at the p and the g: $rows of $wide", rows.max() < wide - 6)
    }

    @Test
    fun theCutFollowsTheCardsWidth() {
        val long = "word ".repeat(120)
        for (md in listOf("First\n\n$long\n\nLast", "One two three four five six\n\nTwo\n\nThree\n\nFour")) {
            val resized = card(md)
            for (width in listOf(500, 180, 640, 500, 160, 700)) {
                fun lines(c: TodoListCardView): List<Any> {
                    c.layoutParams = c.layoutParams.apply { this.width = width }
                    idleMainLooper(100, TimeUnit.MILLISECONDS)
                    return all(c).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }
                        .map { listOf(it.layout.text.toString(), it.lineCount, it.height) } + c.height
                }
                val after = lines(resized)
                val fresh = card(md).let { lines(it) }
                activity.setContentView(resized)
                assertEquals("$width", fresh, after)
            }
        }
    }

    @Test
    fun aDescriptionIsParsedOnceAndOnlyItsStart() {
        val page = "**a** ".repeat(50_000)
        assertTrue(blocks(page).first.single().first.length <= 4_000)
        assertTrue(blocks("a".repeat(50_000)).first.single().first.length <= 4_000)
        val card = card("the **blue** one")
        fun span() = all(card).filterIsInstance<TextView>().first { it.text.startsWith("the blue") }
            .let { (it.text as Spanned).getSpans(0, it.text.length, MdTypefaceSpan::class.java).single() }
        val before = span()
        card.setItemsForTest(listOf(TodoItem("a", "Filters", true, description = "the **blue** one"), TodoItem("b", "More", false)))
        idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertSame(before, span())
    }

    @Test
    fun theDeleteIconIsDrawnOnEveryRelease() {
        for (version in listOf("2026.12.0", "2026.11.0")) {
            val card = card(null, version, features = 2)
            val button = all(card).single { it.contentDescription == HaText.ui("ui.panel.lovelace.cards.todo-list.delete_item") }
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
            val icon = (button as ViewGroup).getChildAt(0)
            val a = IntArray(2).also { icon.getLocationInWindow(it) }
            val c = IntArray(2).also { card.getLocationInWindow(it) }
            val y = a[1] - c[1] + icon.height / 2
            val row = (0 until icon.width).map { bitmap.getPixel((a[0] - c[0] + it).coerceAtMost(card.width - 1), y) }
            assertTrue("$version: ink in the icon's middle row", row.distinct().size > 1)
        }
    }

    @Test
    fun referenceLinksAndEmailsWorkInTodoDescriptions() {
        val base = ctx("2026.12.0").haBase
        val card = card("See [spec][s] and [bad][j] or me@example.com\n\n[s]: $base/lovelace/filters\n[j]: javascript:alert(1)")
        val text = all(card).filterIsInstance<TextView>().first { it.text.startsWith("See spec") }
        assertFalse("definition hidden", all(card).filterIsInstance<TextView>().any { it.text.contains("[s]:") })
        tap(card, text, "spec")
        assertEquals(listOf("/lovelace/filters"), navigated)
        assertNull(card.editDialog)

        navigated.clear()
        tap(card, text, "bad")
        assertEquals("javascript: definition never navigates", emptyList<String>(), navigated)
        assertNotNull("tap on blocked ref link opens the item", card.editDialog)
        card.editDialog!!.close()
        idleMainLooper(400, TimeUnit.MILLISECONDS)

        val spanned = text.text as Spanned
        val emailStart = text.text.toString().indexOf("me@example.com")
        assertTrue("bare email is underlined as a link", spanned.getSpans(emailStart, emailStart + 14, GeckoUnderlineSpan::class.java).isNotEmpty())
        tap(card, text, "me@example.com")
        assertEquals("mailto tap never navigates", emptyList<String>(), navigated)
        assertNotNull("tap on email opens the item", card.editDialog)
    }

    @Test fun taskCheckboxesSitOnTheContentEdgeInBothStates() {
        // Gecko's native 14 CSS px square exports a baseline at its lower content edge,
        // one CSS px inside its border. Paint both states against the same text baseline.
        val baseline = 64
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            for (checked in listOf(false, true)) {
                val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                val span = MdCheckboxSpan(checked, dp, dark = true)
                span.draw(Canvas(bitmap), " ", 0, 1, 0f, 0, baseline, bitmap.height, Paint())
                val x = span.getSize(Paint(), " ", 0, 1, null) / 2
                val rows = (0 until bitmap.height).filter { bitmap.getPixel(x, it) != 0 }
                val tag = "dp=$dp checked=$checked"
                assertEquals("top $tag", baseline - 13f * dp, rows.first().toFloat(), 1f)
                assertEquals("bottom $tag", baseline + dp, rows.last() + 1f, 1f)
                assertEquals("height $tag", 14f * dp, rows.size.toFloat(), 1f)
                assertEquals("browser margins $tag", 21f * dp, span.getSize(Paint(), " ", 0, 1, null).toFloat(), 0.5f)
            }
        }
    }

    @Test
    fun taskListCheckboxesAreDrawnAndTappingThemOpensTheItem() {
        val card = card("- [ ] Spare\n- [x] Bulbs")
        val texts = all(card).filterIsInstance<TodoText>().filter { it.isShown && it.text.toString() != "Filters" }
        assertEquals(2, texts.size)
        val firstSpanned = texts[0].text as Spanned
        val secondSpanned = texts[1].text as Spanned
        val firstBoxes = firstSpanned.getSpans(0, firstSpanned.length, android.text.style.ReplacementSpan::class.java)
        val secondBoxes = secondSpanned.getSpans(0, secondSpanned.length, android.text.style.ReplacementSpan::class.java)
        assertEquals("unchecked task item draws a checkbox span", 1, firstBoxes.size)
        assertEquals("checked task item draws a checkbox span", 1, secondBoxes.size)
        assertFalse("raw [ ] marker stripped", texts[0].text.toString().contains("[ ]"))
        assertFalse("raw [x] marker stripped", texts[1].text.toString().contains("[x]"))
        assertFalse("no U+FFFC in task text", texts[0].text.toString().contains('\uFFFC'))

        // Both checkboxes actually draw ink on screen (unchecked border/fill and checked checkmark).
        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
        val cardAt = IntArray(2).also { card.getLocationInWindow(it) }
        for (tv in texts) {
            val tvAt = IntArray(2).also { tv.getLocationInWindow(it) }
            val bx = tvAt[0] - cardAt[0] + tv.totalPaddingLeft + tv.layout.getPrimaryHorizontal(0).toInt()
            val by = tvAt[1] - cardAt[1] + tv.height / 2
            val pixels = (0 until 24).map { dx -> bmp.getPixel((bx + dx).coerceIn(0, card.width - 1), by.coerceIn(0, card.height - 1)) }
            assertTrue("checkbox span draws distinct pixels", pixels.distinct().size > 1)
        }

        // Tapping directly on the drawn checkbox opens the item like the rest of the description.
        val at = IntArray(2).also { texts[0].getLocationInWindow(it) }
        val x = at[0] + texts[0].totalPaddingLeft + texts[0].layout.getPrimaryHorizontal(0) + 6f
        val y = at[1] + texts[0].height / 2f
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(t, t + 40, a, x, y, 0)
            card.rootView.dispatchTouchEvent(e)
            e.recycle()
        }
        idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertNotNull("tapping the task checkbox opens the item", card.editDialog)
    }

    @Test
    fun githubAlertsInDescriptionsRenderAsAlertsInsteadOfQuotes() {
        val card = card("> [!NOTE]\n> Bring the spare key")
        val texts = all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }
        assertFalse("alert marker [!NOTE] is stripped", texts.any { it.text.toString().contains("[!NOTE]") })
        assertTrue("alert body is shown", texts.any { it.text.toString().contains("Bring the spare key") })
        assertTrue("renders an HaAlert view", all(card).any { it.javaClass.simpleName == "HaAlert" })

        val afterThree = card("P1\n\nP2\n\nP3\n\n> [!WARNING]\n> Hidden after three lines")
        assertFalse(
            "alert after 3 lines is clamped out",
            all(afterThree).filterIsInstance<TextView>().any { it.isShown && it.text.toString().contains("Hidden after three lines") },
        )

        val twoAlerts = card("> [!TIP]\n> First alert\n\n> [!CAUTION]\n> Second alert")
        assertEquals(2, all(twoAlerts).count { it.isShown && it.javaClass.simpleName == "HaAlert" })

        // Narrow card (150 dp): a tall multi-line alert measures unconstrained and is not capped by pass 1's row height,
        // and honors CSS flexbox min-width: auto so its text view doesn't collapse narrower than its widest glyph.
        val narrow = card("> [!WARNING]\n> First sentence of a long warning about the attic hatch that wraps past three lines in Home Assistant.")
        narrow.layoutParams = narrow.layoutParams.apply { width = (150f * ctx("2026.12.0").dp).toInt() }
        idleMainLooper(100, TimeUnit.MILLISECONDS)
        val narrowAlert = all(narrow).single { it.javaClass.simpleName == "HaAlert" } as ViewGroup
        assertTrue("narrow tall alert is not capped at default row height (${narrowAlert.height} px)", narrowAlert.height > 400)
        val alertText = all(narrowAlert).filterIsInstance<TextView>().single()
        val mWidth = alertText.paint.measureText("m")
        assertTrue("narrow alert text (${alertText.width} px) is at least as wide as 'm' ($mWidth px)", alertText.width >= mWidth.toInt())
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun aSqueezedAlertKeepsTapsOnTheLinkAndOnTheTask() {
        fun warning(body: String): Pair<TodoListCardView, TextView> {
            val list = card("> [!WARNING]\n> $body")
            list.layoutParams = list.layoutParams.apply { width = 150 }
            idleMainLooper(100, TimeUnit.MILLISECONDS)
            return list to all(all(list).filterIsInstance<HaAlert>().single()).filterIsInstance<TextView>().single()
        }
        val (list, text) = warning("wow [fix](/lovelace/x)")
        val lines = text.layout.text as Spanned
        val link = lines.getSpans(0, lines.length, MdLinkSpan::class.java).single()
        val at = lines.getSpanStart(link)
        assertTrue("the displayed link moved past inserted breaks", at > text.text.indexOf("fix"))
        tapAt(list, text, at)
        assertEquals(listOf("/lovelace/x"), navigated)
        assertNull(list.editDialog)

        val (tasks, task) = warning("wow\n>\n> - [x] Done")
        val shown = task.layout.text as Spanned
        val box = shown.getSpans(0, shown.length, MdCheckboxSpan::class.java).single()
        assertTrue(box.checked)
        tapAt(tasks, task, shown.getSpanStart(box), dx = 7f)
        assertNotNull(tasks.editDialog)
        assertEquals(listOf("/lovelace/x"), navigated)
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun aSqueezedHebrewAlertKeepsAndroidLineBreaksAndItsIconOnTheRight() {
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val list = card("> [!WARNING]\n> מים חמים")
            list.layoutParams = list.layoutParams.apply { width = 150 }
            idleMainLooper(100, TimeUnit.MILLISECONDS)
            val alert = all(list).filterIsInstance<HaAlert>().single()
            val text = all(alert).filterIsInstance<TextView>().single()
            assertTrue(alert.getChildAt(0).left >= text.right)
            assertTrue(text.lineCount > 1)
            assertFalse(text.layout.text.contains('\n'))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun todoAlertKeepsInlineFormattingLinksCheckboxesLineBreaksAndDoesNotLeakCheckboxFlag() {
        val base = ctx("2026.12.0").haBase
        val md = "> [!NOTE]\n> See [manual]($base/lovelace/x) with **bold**, ~~old~~\n>\n> - [x] Done\n> - [ ] Todo\n\nPlain after"
        val card = card(md)
        val alert = all(card).single { it.javaClass.simpleName == "HaAlert" } as ViewGroup
        val tv = all(alert).filterIsInstance<TextView>().single()
        val spanned = tv.text as Spanned
        assertTrue("bold span preserved inside alert", spanned.getSpans(0, spanned.length, MdTypefaceSpan::class.java).isNotEmpty())
        assertTrue("strikethrough span preserved inside alert", spanned.getSpans(0, spanned.length, android.text.style.StrikethroughSpan::class.java).isNotEmpty())
        val links = spanned.getSpans(0, spanned.length, MdLinkSpan::class.java)
        assertEquals("link span preserved inside alert", 1, links.size)
        assertEquals("/lovelace/x", links.single().href)
        val boxes = spanned.getSpans(0, spanned.length, android.text.style.ReplacementSpan::class.java)
        assertEquals("both task checkboxes preserved inside alert", 2, boxes.size)
        assertTrue("list items in alert sit on separate lines (${tv.text})", tv.text.toString().contains('\n'))

        // Tapping the link inside the alert navigates instead of opening the item editor.
        tap(card, tv, "manual")
        assertEquals(listOf("/lovelace/x"), navigated)
        assertNull(card.editDialog)

        // hasCheckbox inside an alert must not leak to the next block.
        val blocks = TodoMarkdown(ctx("2026.12.0")).blocks(md).first
        assertFalse("plain block after alert with checkboxes must not be marked checkboxed", blocks.last().checkboxed)

        // Single-line `> [!NOTE] Hello` keeps "Hello" (deliberate improvement over HA's empty alert).
        val singleLine = card("> [!NOTE] Hello")
        assertTrue(
            "single-line alert keeps its text",
            all(singleLine).filterIsInstance<TextView>().any { it.isShown && it.text.toString().contains("Hello") },
        )
    }

    @Test
    fun taskCheckboxesAnnounceState() {
        val card = card("- [ ] Filters\n- [x] Bulbs")
        val texts = all(card).filterIsInstance<TodoText>().filter { it.isShown && it.text.toString() != "Filters" }
        assertEquals(2, texts.size)
        val openDesc = texts[0].contentDescription?.toString()
        val doneDesc = texts[1].contentDescription?.toString()
        assertNotNull("unchecked task has TalkBack contentDescription", openDesc)
        assertNotNull("checked task has TalkBack contentDescription", doneDesc)
        assertTrue("TalkBack distinguishes checked vs unchecked ($openDesc vs $doneDesc)", openDesc!!.replace("Filters", "") != doneDesc!!.replace("Bulbs", ""))
    }

    @Test
    fun untitledAlertUsesTheMessageDirectionOnAHebrewPageFromJanuary() {
        val previous = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            fun checkIcon(version: String, message: String, right: Boolean) {
                val alert = HaAlert(ctx(version), "warning").apply { bind(message) }
                alert.measure(
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST),
                )
                alert.layout(0, 0, alert.measuredWidth, alert.measuredHeight)
                val icon = alert.getChildAt(0)
                val text = alert.getChildAt(1)
                if (right) assertTrue("$version $message: icon on right", icon.left > text.right)
                else assertTrue("$version $message: icon on left", icon.right < text.left)
            }

            // ha-alert.ts checked only the empty title through 2026.12. In 2027.1 it checks the slot.
            for (message in listOf("Alert text", "הודעה")) checkIcon("2026.12.0", message, right = false)
            checkIcon("2027.1.0", "הודעה", right = true)
            checkIcon("2027.1.0", "Alert text", right = false)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(previous, notify = false)
        }
    }
}
