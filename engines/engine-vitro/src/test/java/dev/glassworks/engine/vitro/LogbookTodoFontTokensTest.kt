/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetailView
import dev.glassworks.engine.vitro.cards.LogbookDetailWords
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.logbookCauseBadge
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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

    private fun sampleTodo(ctx: VitroCardContext): TodoListCardView {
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
                    description = "Whole organic",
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
