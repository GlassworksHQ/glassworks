/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.MdTypefaceSpan
import dev.glassworks.engine.vitro.cards.LogbookDetailView
import dev.glassworks.engine.vitro.cards.LogbookDetailWords
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.LogbookTimeline
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.TodoMarkdown
import dev.glassworks.engine.vitro.cards.logbookCauseBadge
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Logbook and Todo views read their real HA typography tokens (`--ha-font-size-*`) while cause-avatar 1-2 letter initials stay fixed at 9 px (#4804). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogbookTodoFontTokensTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall Light")))
        putLocal(EntityState("todo.chores", "2", mapOf("friendly_name" to "Chores", "supported_features" to 15)))
    }

    private val modernConfig = JSONObject().put("version", "2026.12.0")

    private fun makeCtx(activity: Activity, vars: Map<String, String>): VitroCardContext {
        val theme = ThemeResolver.resolve(
            ThemeCatalog.parse(
                JSONObject()
                    .put("themes", JSONObject().put("T", JSONObject(vars + ("a" to "b"))))
                    .put("default_theme", "T")
                    .put("default_dark_theme", "T"),
            ),
            dark = true,
            overrideTheme = "T",
        )
        return testContext(activity, store = store, theme = theme, session = testSession(store = store, haConfig = { modernConfig }))
    }

    private fun allViews(v: View): List<View> =
        if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { allViews(v.getChildAt(it)) } else listOf(v)

    private fun texts(v: View): List<TextView> = allViews(v).filterIsInstance<TextView>()

    private fun normalize(s: CharSequence): String = s.toString().replace('\u00a0', ' ').replace("\u200b", "").trim()

    private fun assertTextPx(all: List<TextView>, label: String, expectedPx: Float) {
        val tv = all.firstOrNull { normalize(it.text) == label }
            ?: throw AssertionError("text '$label' not found in ${all.map { normalize(it.text) }}")
        assertEquals("text '$label'", expectedPx, tv.textSize, 0.05f)
    }

    private val sampleEntry = LogbookEntry(
        entityId = "light.hall",
        name = "Hall Light",
        message = null,
        state = "on",
        whenSec = 1_760_000_000.0,
        contextUserId = "u1",
    )

    private val shortUser = HaLogbook.Users(names = mapOf("u1" to "Ada Lovelace"), persons = emptyMap(), system = emptySet())
    private val longUser = HaLogbook.Users(names = mapOf("u1" to "Ana Maria Silva"), persons = emptyMap(), system = emptySet())

    private fun sampleDetail(ctx: VitroCardContext): LogbookDetailView {
        val view = LogbookDetailView(ctx, sampleEntry, users = { shortUser }, onClose = {}, onEntity = {}, onTrace = {}, picture = { null })
        view.show(
            facts = LogbookDetailWords.Facts(
                name = "Hall Light",
                context = "Entryway",
                entityId = "light.hall",
                before = "Off",
                state = "On",
                event = null,
            ),
            settled = true,
            steps = listOf(
                LogbookDetailWords.Step(
                    name = "Night Routine",
                    secondary = "Automation",
                    state = "Triggered",
                    whenSec = 1_760_000_000.0,
                ),
            ),
            warn = false,
            waiting = false,
        )
        return view
    }

    private fun sampleTodo(ctx: VitroCardContext, description: String = "Whole organic"): TodoListCardView {
        val card = TodoListCardView(
            ctx,
            LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.chores"}""")),
        )
        card.setItemsForTest(
            listOf(
                TodoItem(
                    uid = "1",
                    summary = "Buy milk",
                    completed = false,
                    due = "2026-12-28",
                    description = description,
                ),
            ),
        )
        return card
    }

    @Test
    fun defaultThemeMatchesHaTokenDefaultsAcrossDensities() {
        for (dpi in listOf(160, 240, 320, 480)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val ctx = makeCtx(activity, emptyMap())
                val dp = ctx.dp

                val rows = LogbookRows(ctx, { shortUser }, LogbookRows.Layout.LIST, showCause = true, details = LogbookDetails(ctx))
                assertEquals("$dpi dpi date", 14f * dp, rows.dateView("December 28").textSize, 0.05f)
                val listRow = rows.row(sampleEntry, firstOfDay = true, lastOfDay = true, detail = HaLogbook.NameDetail.NONE)
                val rowTexts = texts(listRow)
                assertTextPx(rowTexts, "Hall Light", 14f * dp)
                assertTextPx(rowTexts, "On", 14f * dp)
                assertEquals(
                    "$dpi dpi short cause badge",
                    9f * dp,
                    (logbookCauseBadge(ctx, HaLogbook.Cause("user", "Ada Lovelace", userId = "u1"), shortUser) { null } as TextView).textSize,
                    0.05f,
                )
                assertEquals(
                    "$dpi dpi long cause badge",
                    12f * dp,
                    (logbookCauseBadge(ctx, HaLogbook.Cause("user", "Ana Maria Silva", userId = "u1"), longUser) { null } as TextView).textSize,
                    0.05f,
                )

                val detailTexts = texts(sampleDetail(ctx))
                assertTextPx(detailTexts, HaText.ui("ui.dialogs.logbook_detail.title"), 20f * dp)
                assertTextPx(detailTexts, "Hall Light", 14f * dp)
                assertTextPx(detailTexts, "Entryway", 12f * dp)
                assertTextPx(detailTexts, "Night Routine", 14f * dp)
                assertTextPx(detailTexts, "Automation", 12f * dp)

                val todoTexts = texts(sampleTodo(ctx))
                assertTextPx(todoTexts, HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items"), 14f * dp)
                assertTextPx(todoTexts, "Buy milk", 14f * dp)
                assertTextPx(todoTexts, "Whole organic", 12f * dp)
            }
        }
    }

    @Test
    fun singleTokenChangesMoveOnlyBoundLogbookAndTodoTexts() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()

            // Only --ha-font-size-s changed: moves secondary/description/due/long-initials, leaves M/XL/fixed 9px alone.
            val ctxS = makeCtx(activity, mapOf("ha-font-size-s" to "16px"))
            val dp = ctxS.dp
            val shortBadgeS = logbookCauseBadge(ctxS, HaLogbook.Cause("user", "Ada Lovelace", userId = "u1"), shortUser) { null } as TextView
            val longBadgeS = logbookCauseBadge(ctxS, HaLogbook.Cause("user", "Ana Maria Silva", userId = "u1"), longUser) { null } as TextView
            assertEquals("2-letter cause avatar stays 9px when S changes", 9f * dp, shortBadgeS.textSize, 0.05f)
            assertEquals("3-letter cause avatar follows S", 16f * dp, longBadgeS.textSize, 0.05f)

            val detailS = texts(sampleDetail(ctxS))
            assertTextPx(detailS, HaText.ui("ui.dialogs.logbook_detail.title"), 20f * dp)
            assertTextPx(detailS, "Hall Light", 14f * dp)
            assertTextPx(detailS, "Entryway", 16f * dp)
            assertTextPx(detailS, "Automation", 16f * dp)

            val todoS = texts(sampleTodo(ctxS))
            assertTextPx(todoS, HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items"), 14f * dp)
            assertTextPx(todoS, "Buy milk", 14f * dp)
            assertTextPx(todoS, "Whole organic", 16f * dp)

            // Only --ha-font-size-xl changed: moves LogbookDetail header title, leaves body (M) and secondary (S) alone.
            val ctxXl = makeCtx(activity, mapOf("ha-font-size-xl" to "26px"))
            val detailXl = texts(sampleDetail(ctxXl))
            assertTextPx(detailXl, HaText.ui("ui.dialogs.logbook_detail.title"), 26f * dp)
            assertTextPx(detailXl, "Hall Light", 14f * dp)
            assertTextPx(detailXl, "Entryway", 12f * dp)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onlyATruncatedTimelineTimeStartsAtTheLeadingEdge() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (size in listOf(9, 22)) {
                val ctx = makeCtx(controller.get(), mapOf("ha-font-size-s" to "${size}px"))
                val rows = LogbookRows(ctx, { shortUser }, LogbookRows.Layout.TIMELINE, details = LogbookDetails(ctx))
                val row = rows.row(sampleEntry, true, true, HaLogbook.NameDetail.NONE) as ViewGroup
                layout(row, 740)
                val time = row.getChildAt(0) as TextView
                assertEquals(ctx.px(72f), time.width)
                val cut = size == 22
                assertEquals(cut, time.layout.getEllipsisCount(0) > 0)
                assertEquals("leading edge for a cut time", cut, time.layout.getLineLeft(0) < 1f)
            }
        }
    }

    @Test
    fun twentyPixelBodyLeavesSecondaryTextAndTheDialogTitleAtTheirOwnSizes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ctx = makeCtx(controller.get(), mapOf("ha-font-size-m" to "20px"))
            val dp = ctx.dp
            val rows = LogbookRows(ctx, { shortUser }, LogbookRows.Layout.LIST, showCause = true, details = LogbookDetails(ctx))
            assertEquals(20f * dp, rows.dateView("December 28").textSize, 0.05f)
            val list = texts(rows.row(sampleEntry, firstOfDay = true, lastOfDay = true, detail = HaLogbook.NameDetail.NONE))
            assertTextPx(list, "Hall Light", 20f * dp)
            val detail = texts(sampleDetail(ctx))
            assertTextPx(detail, HaText.ui("ui.dialogs.logbook_detail.title"), 20f * dp)
            assertTextPx(detail, "Entryway", 12f * dp)
            val todo = texts(sampleTodo(ctx))
            assertTextPx(todo, "Buy milk", 20f * dp)
            assertTextPx(todo, "Whole organic", 12f * dp)
        }
    }

    private fun layout(view: View, cssWidth: Int = 480) {
        val width = (cssWidth * view.resources.displayMetrics.density).roundToInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, width, view.measuredHeight)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun detailContentStartsBelowTheMeasuredHeaderEvenWhenScrolling() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (title in listOf(20, 50, 80)) {
                val ctx = makeCtx(controller.get(), mapOf("ha-font-size-xl" to "${title}px"))
                val detail = sampleDetail(ctx)
                val panel = detail.panel
                val scroll = panel.getChildAt(1) as ViewGroup
                val content = scroll.getChildAt(0) as ViewGroup
                for (height in listOf(1800, 400)) {
                    detail.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    detail.layout(0, 0, 720, height)
                    val header = detail.headerChromeView
                    assertEquals(header.bottom, scroll.top)
                    assertTrue("first row at XL=$title, height=$height", content.getChildAt(0).top >= 0)
                    if (height == 1800) {
                        assertEquals("room for the whole body", content.height.toFloat(), scroll.height.toFloat(), 1f)
                    } else {
                        assertTrue(content.height > scroll.height)
                    }
                }
            }
        }
    }

    @Test fun descriptionMarginsFollowOneEmOfTheSmallText() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (size in listOf(12, 20)) {
                val ctx = makeCtx(controller.get(), mapOf("ha-font-size-s" to "${size}px"))
                for (markdown in listOf("- Filters", "> Filters")) {
                    val (blocks, trailing) = TodoMarkdown(ctx).blocks(markdown)
                    assertEquals(size.toFloat(), blocks.single().gapCss, 0f)
                    assertEquals(size.toFloat(), trailing, 0f)
                }
            }
        }
    }

    @Test fun picturesAndTablesKeepTheDescriptionSizeAndQuoteMargins() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ctx = makeCtx(controller.get(), mapOf("ha-font-size-s" to "20px", "vitro-font-scale" to "1.25"))
            val card = sampleTodo(ctx, "> **Bring** ![logo](/local/brand.png)\n\n| Part |\n| --- |\n| *Filter* |")
            val picture = texts(card).single { it.text.startsWith("Bring") }
            val cell = texts(card).single { it.text.toString() == "Filter" }
            for (view in listOf(picture, cell)) {
                assertEquals(25f * ctx.dp, view.textSize, 0.01f)
                val rich = view.text as Spanned
                val span = rich.getSpans(0, rich.length, MdTypefaceSpan::class.java).single()
                assertEquals(25f, span.size, 0.01f)
            }
            val table = allViews(card).filterIsInstance<dev.glassworks.engine.vitro.cards.MdTableView>().single()
            for (block in listOf(picture, table)) {
                val lp = block.layoutParams as android.view.ViewGroup.MarginLayoutParams
                assertEquals("one em above and below the quote", 25f * ctx.dp, lp.topMargin.toFloat(), 1f)
            }
        }
    }

    @Test fun emphasisUsesTheDescriptionSizeForItsOpticalVariant() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ctx = makeCtx(controller.get(), mapOf("ha-font-size-s" to "20px", "vitro-font-scale" to "1.25"))
            val card = sampleTodo(ctx, "**Bold** and *italic*")
            val text = texts(card).single { it.text.toString() == "Bold and italic" }
            val rich = text.text as Spanned
            val spans = rich.getSpans(0, rich.length, MdTypefaceSpan::class.java)
            assertEquals(2, spans.size)
            assertEquals(25f * ctx.dp, text.textSize, 0.01f)
            for (span in spans) assertEquals(text.textSize / ctx.dp, span.size, 0.01f)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun detailCentersTheTitleLineAndGrowsAboveTheMinimum() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for ((vars, xl) in listOf(
                mapOf("ha-font-size-m" to "20px") to 20f,
                mapOf("ha-font-size-scale" to "1.25") to 25f,
                mapOf("ha-font-size-xl" to "50px") to 50f,
            )) {
                val ctx = makeCtx(controller.get(), vars)
                val header = sampleDetail(ctx).headerChromeView
                layout(header)
                val title = texts(header).single()
                val line = 1.2f * xl
                assertEquals("$vars top", ((10 + maxOf(0f, 48 - line) / 2) * ctx.dp).roundToInt(), title.top)
                assertEquals("$vars header", ((20 + maxOf(48f, line)) * ctx.dp).roundToInt(), header.height)
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun firstCompletedTaskSnapsTheHalfPixelAfterThreeDatedTasks() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ctx = makeCtx(controller.get(), mapOf("ha-font-size-m" to "20px"))
            val card = sampleTodo(ctx)
            controller.get().setContentView(card)
            card.setItemsForTest((1..4).map { TodoItem("$it", "Task $it", it == 4, due = "2030-01-15") })
            layout(card)
            val task = texts(card).single { normalize(it.text) == "Task 4" }
            val box = Rect()
            card.offsetDescendantRectToMyCoords(task, box)
            // GeckoView at 1.5x with the add field. The baseline is 834.5 px from the card top.
            assertEquals(835, box.top + task.baseline)
        }
    }

    private val scales = listOf(
        Triple(mapOf("ha-font-size-m" to "20px"), 20f, 12f),
        Triple(mapOf("ha-font-size-scale" to "1.3"), 18.2f, 15.6f),
        Triple(mapOf("vitro-font-scale" to "1.5"), 21f, 18f),
    )

    @Test
    fun showMoreAndLongInitialsFollowDifferentSizes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for ((vars, body, small) in scales) {
                val ctx = makeCtx(controller.get(), vars)
                val rows = LogbookRows(ctx, { longUser }, LogbookRows.Layout.LIST, showCause = true, details = LogbookDetails(ctx))
                val timeline = LogbookTimeline(ctx, rows, { HaLogbook.NameDetail.NONE })
                timeline.show(listOf(sampleEntry)) {}
                val more = timeline.list.adapter.getView(1, null, timeline.list) as TextView
                assertEquals("$vars show more", body * ctx.dp, more.textSize, 0.05f)
                val badge = logbookCauseBadge(ctx, HaLogbook.Cause("user", "Ana Maria Silva", userId = "u1"), longUser) { null } as TextView
                assertEquals("$vars three initials", small * ctx.dp, badge.textSize, 0.05f)
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun theAddFieldHasOneCondensedBodyLineInsideItsFixedBox() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (release in listOf("2026.10.0", "2026.11.0", "2026.12.0")) for ((vars, body) in scales) {
                modernConfig.put("version", release)
                val ctx = makeCtx(controller.get(), vars)
                val card = sampleTodo(ctx)
                controller.get().setContentView(card)
                layout(card)
                val input = texts(card).filterIsInstance<EditText>().single()
                assertEquals(HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"), input.hint.toString())
                assertEquals("$release $vars hint", body * ctx.dp, input.textSize, 0.05f)
                card.draft = "Shopping"
                layout(card)
                assertEquals("$release $vars value", body * ctx.dp, input.textSize, 0.05f)
                assertEquals("$release $vars line", (body * 1.2f * ctx.dp).roundToInt(), input.lineHeight)
                assertEquals("$release $vars field", (56 * ctx.dp).roundToInt(), input.height)
                assertEquals("$release $vars extra vertical padding", false, input.includeFontPadding)
                if (release == "2026.12.0") {
                    assertTextPx(texts(card), HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items"), body * ctx.dp)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun narrowTodoKeepsTheAddButtonInsideTheCard() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            for (vars in listOf(emptyMap(), mapOf("ha-font-size-m" to "20px"))) {
                val ctx = makeCtx(controller.get(), vars)
                val card = sampleTodo(ctx)
                controller.get().setContentView(card)
                layout(card, 150)
                val add = allViews(card).single { it.contentDescription == HaText.ui("ui.panel.lovelace.cards.todo-list.add_item") }
                val box = Rect()
                add.getDrawingRect(box)
                card.offsetDescendantRectToMyCoords(add, box)
                assertTrue("$vars add button $box", add.isShown && add.isClickable && box.width() > 0 && box.height() > 0)
                assertTrue("$vars add button $box", Rect(0, 0, card.width, card.height).contains(box))
            }
        }
    }

    @Test
    fun fixedCauseAvatarIgnoresFontSizeMAndFollowsVitroFontScale() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()

            val ctxM20 = makeCtx(activity, mapOf("ha-font-size-m" to "20px"))
            val dp = ctxM20.dp
            val shortBadgeM20 = logbookCauseBadge(ctxM20, HaLogbook.Cause("user", "Ada Lovelace", userId = "u1"), shortUser) { null } as TextView
            assertEquals("2-letter cause avatar ignores --ha-font-size-m", 9f * dp, shortBadgeM20.textSize, 0.05f)

            val ctxVitro = makeCtx(activity, mapOf("vitro-font-scale" to "1.5"))
            val shortBadgeVitro = logbookCauseBadge(ctxVitro, HaLogbook.Cause("user", "Ada Lovelace", userId = "u1"), shortUser) { null } as TextView
            assertEquals("2-letter cause avatar scales with explicit --vitro-font-scale", 13.5f * dp, shortBadgeVitro.textSize, 0.05f)
        }
    }
}
