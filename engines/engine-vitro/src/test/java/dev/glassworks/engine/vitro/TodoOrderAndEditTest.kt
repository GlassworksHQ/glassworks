/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaInputField
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemEditDialog
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.sortTodoItems
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

/**
 * To-do list card `display_order` sorting and `item_tap_action` (`edit` default vs `toggle`) (#3352):
 * - All five documented `display_order` modes match HA's `_sortItems` (including numeric case-insensitive alpha sort
 *   and undated items last in `duedate_asc`, first in `duedate_desc`).
 * - Default `item_tap_action` opens `TodoItemEditDialog` on row tap while the checkbox still toggles directly;
 *   `item_tap_action: toggle` toggles on any row tap.
 * - The edit dialog reuses `HaInputField` (`FieldLeave`), `DatePickerDialog` (`MonthGrid` + clear), `HaTimeField` and
 *   `HaConfirmDialog` (destructive delete confirmation), gates controls on `supported_features`, and never sends
 *   half-typed text when the dialog or card leaves.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TodoOrderAndEditTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val wsCalls = ArrayList<JSONObject>()
    private val navigations = ArrayList<String>()
    private var wsResult: (JSONObject) -> Triple<Boolean, Any?, JSONObject?> = { Triple(true, JSONObject(), null) }
    private val pendingWs = ArrayList<() -> Unit>()
    private var deferWs = false
    private var onSubscribeEvent: ((JSONObject) -> Unit)? = null

    @Before
    fun reset() {
        HaConfirmDialog.forget()
        wsCalls.clear()
        navigations.clear()
        wsResult = { Triple(true, JSONObject(), null) }
        pendingWs.clear()
        deferWs = false
        onSubscribeEvent = null
    }

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun attachCard(
        configJson: String,
        features: Int = 127,
        state: String = "3",
        items: List<TodoItem> = sampleItems(),
        gate: CardGate? = null,
    ): Pair<FrameLayout, TodoListCardView> {
        val store = EntityStore().apply {
            putLocal(EntityState("todo.chores", state, mapOf("friendly_name" to "Chores", "supported_features" to features)))
        }
        val ctx = VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            callServiceThen = { domain, service, data, _, done ->
                val msg = JSONObject().put("type", "call_service").put("domain", domain).put("service", service).put("service_data", data)
                wsCalls += msg
                done(wsResult(msg).first)
            },
            callWs = { msg, done ->
                wsCalls += msg
                val (ok, res, err) = wsResult(msg)
                if (deferWs) pendingWs += { done(ok, res, err) } else done(ok, res, err)
            },
            navigate = { path -> navigations += path },
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "todo/item/subscribe") onSubscribeEvent = onEvent
                ({})
            },
            now = { 1_795_608_000_000L }, // 2026-11-26T12:00:00Z
        )
        val config: CardConfig = LovelaceParser.parseCard(JSONObject(configJson))
        val host = FrameLayout(activity)
        val card = TodoListCardView(VitroCardContext(ctx.session, ctx.scope.copy(gate = gate)), config)
        activity.setContentView(host)
        host.addView(card)
        idle()
        card.setItemsForTest(items)
        card.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return host to card
    }

    private fun sampleItems(): List<TodoItem> = listOf(
        TodoItem("u1", "Task 10", completed = false, due = "2026-11-30", description = "Check attic"),
        TodoItem("u2", "Buy milk", completed = false, due = null, description = null),
        TodoItem("u3", "Task 2", completed = false, due = "2026-11-27T09:30:00Z", description = null),
        TodoItem("u4", "apple pie", completed = false, due = "2026-11-28"),
        TodoItem("u5", "Wipe stove", completed = true, due = null, completedTime = "2026-11-25T15:00:00Z"),
        TodoItem("u6", "Clean sink", completed = true, due = "2026-11-24"),
    )

    private fun activeSummaries(card: TodoListCardView): List<String> =
        descendants(card).filterIsInstance<TodoItemRow>()
            .map { it.summary.text.toString() }
            .toList()

    // ---- display_order sorting ----

    @Test
    fun sortNonePreservesServerOrder() {
        val items = sampleItems().filter { !it.completed }
        assertEquals(listOf("Task 10", "Buy milk", "Task 2", "apple pie"), sortTodoItems(items, "none").map { it.summary })
    }

    @Test
    fun sortAlphaAscAndDescAreCaseInsensitiveAndNumeric() {
        val items = sampleItems().filter { !it.completed }
        assertEquals(
            listOf("apple pie", "Buy milk", "Task 2", "Task 10"),
            sortTodoItems(items, "alpha_asc").map { it.summary },
        )
        assertEquals(
            listOf("Task 10", "Task 2", "Buy milk", "apple pie"),
            sortTodoItems(items, "alpha_desc").map { it.summary },
        )
    }

    @Test
    fun sortDueDateAscPutsUndatedLastAndDescPutsUndatedFirstAsHaDoes() {
        val items = listOf(
            TodoItem("a", "Later", false, due = "2026-12-05"),
            TodoItem("b", "Undated 1", false, due = null),
            TodoItem("c", "Earliest", false, due = "2026-11-27T09:00:00Z"),
            TodoItem("d", "Undated 2", false, due = null),
            TodoItem("e", "Middle", false, due = "2026-11-28"),
        )
        assertEquals(
            listOf("Earliest", "Middle", "Later", "Undated 1", "Undated 2"),
            sortTodoItems(items, "duedate_asc").map { it.summary },
        )
        // HA's `_sortItems`: `aDue = _getDueDate(a) ?? Infinity; aDue < bDue ? -(-1) : -1` -> undated first, stable ties.
        assertEquals(
            listOf("Undated 1", "Undated 2", "Later", "Middle", "Earliest"),
            sortTodoItems(items, "duedate_desc").map { it.summary },
        )
    }

    @Test
    fun cardRendersActiveAndCompletedSectionsSortedByDisplayOrder() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores","display_order":"alpha_asc"}""")
        // Active sorted alphabetically, then completed sorted alphabetically.
        assertEquals(
            listOf("apple pie", "Buy milk", "Task 2", "Task 10", "Clean sink", "Wipe stove"),
            activeSummaries(card),
        )
    }

    // ---- item_tap_action: edit (default) vs toggle ----

    @Test
    fun defaultItemTapOpensEditDialogWhileCheckboxStillTogglesDirectly() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val firstRow = descendants(card).filterIsInstance<TodoItemRow>().first()
        val checkbox = firstRow.getChildAt(0) as HaCheckbox

        // Tapping the checkbox toggles completion without opening the edit dialog.
        assertTrue(checkbox.performClick())
        idle()
        assertNull(card.editDialog)
        val toggleCall = wsCalls.single { it.optString("service") == "update_item" }
        assertEquals("u1", toggleCall.getJSONObject("service_data").getString("item"))
        assertEquals("completed", toggleCall.getJSONObject("service_data").getString("status"))

        // Tapping the row body opens the edit dialog instead of toggling again.
        wsCalls.clear()
        val activeRow = descendants(card).filterIsInstance<TodoItemRow>().first()
        assertTrue(activeRow.performClick())
        idle()
        assertNotNull(card.editDialog)
        assertTrue(card.editDialog!!.isShowing)
        assertTrue("opening the dialog sends no service call", wsCalls.isEmpty())
    }

    @Test
    fun itemTapActionToggleTogglesOnRowTapWithoutOpeningDialog() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores","item_tap_action":"toggle"}""")
        val firstRow = descendants(card).filterIsInstance<TodoItemRow>().first()
        assertTrue(firstRow.performClick())
        idle()
        assertNull(card.editDialog)
        assertEquals("update_item", wsCalls.single().getString("service"))
    }

    // ---- Edit dialog: Save, DatePickerDialog + clear, HaTimeField, FieldLeave ----

    @Test
    fun editDialogSavesSummaryDescriptionCheckboxAndDueDateTime() {
        val prevTz = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
        try {
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
            val row = descendants(card).filterIsInstance<TodoItemRow>().first()
            row.performClick()
            idle()
            val dlg = card.editDialog!!
            val v = dlg.view!!

            // Save starts disabled while clean.
            assertFalse(dlg.hasChanges)
            assertFalse(v.saveButton.isEnabled)

            // Edit summary, description, and checkbox.
            v.summaryField.editor.setText("Task 10 updated")
            v.descriptionField!!.editor.setText("Check attic fan")
            v.checkboxSlot.performClick()
            idle()
            assertTrue(dlg.hasChanges)
            assertTrue(v.saveButton.isEnabled)

            // Pick a new due date via DatePickerDialog + MonthGrid, and a time via HaTimeField.
            v.dateField!!.performClick()
            idle()
            val picker = dlg.datePicker!!
            picker.view!!.month.cell(15).performClick()
            picker.view!!.buttons["ui.common.ok"]!!.performClick()
            idle()
            v.timeField!!.type(0, "14")
            v.timeField!!.type(1, "45")
            idle()

            v.saveButton.performClick()
            idle()

            val call = wsCalls.single { it.optString("service") == "update_item" }
            val data = call.getJSONObject("service_data")
            assertEquals("todo.chores", data.getString("entity_id"))
            assertEquals("u1", data.getString("item"))
            assertEquals("Task 10 updated", data.getString("rename"))
            assertEquals("completed", data.getString("status"))
            assertEquals("Check attic fan", data.getString("description"))
            assertFalse("due_date omitted when due_datetime is set", data.has("due_date"))
            assertEquals(
                TodoItemEditDialog.formatDueInstantUtc(LocalDate.of(2026, 11, 15), "14:45:00", ZoneId.of("UTC")),
                data.getString("due_datetime"),
            )
            assertFalse("dialog closes after save succeeds", dlg.isShowing)
            assertNull(card.editDialog)
        } finally {
            HaLocale.deviceTimeZone = prevTz
        }
    }

    /** The card's conditions hide it while somebody edits an item (#3834): Save sends it at once, and only once. */
    @Test
    fun theEditorOfAHiddenCardSavesAtOnce() {
        val gate = CardGate(null, shown = true)
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", gate = gate)
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val dialog = card.editDialog!!
        gate.hide()
        dialog.view!!.summaryField.editor.setText("Task 10 updated")
        dialog.view!!.saveButton.performClick()
        idle()
        assertEquals("Task 10 updated", wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data").getString("rename"))
        assertFalse(dialog.isShowing)
        gate.show()
        idle()
        assertEquals("not sent again", 1, wsCalls.count { it.optString("service") == "update_item" })
    }

    /** The name is a one-line `<input>`: a pasted line break doesn't get in, and one the item had goes only with an edit (#3965). */
    @Test
    fun aNamesLineBreakIsntPastedInNorTakenOutUnasked() {
        for (paste in listOf(true, false)) {
            wsCalls.clear()
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", items = listOf(TodoItem("u1", "Buy\nmilk", false)))
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val v = card.editDialog!!.view!!
            if (paste) v.summaryField.editor.setText("Oat\r\nmilk") else v.descriptionField!!.editor.setText("Two\nbottles")
            idle()
            v.saveButton.performClick()
            idle()
            val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            if (paste) assertEquals("Oatmilk", data.getString("rename"))
            else {
                assertFalse("nobody renamed it", data.has("rename"))
                assertEquals("a description has lines", "Two\nbottles", data.getString("description"))
            }
        }
    }

    @Test
    fun addKeepsTheEnteredSpacesAndClearsTheField() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val input = descendants(card).filterIsInstance<android.widget.EditText>().first()
        val add = descendants(card).first { it.contentDescription == HaText.ui("ui.panel.lovelace.cards.todo-list.add_item") }
        for (name in listOf("", "   ", " Milk ")) {
            wsCalls.clear()
            input.setText(name)
            if (name == " Milk ") input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE) else add.performClick()
            idle()
            assertEquals("", input.text.toString())
            val calls = wsCalls.filter { it.optString("service") == "add_item" }
            if (name.isEmpty()) {
                assertTrue(calls.isEmpty())
                continue
            }
            assertEquals("todo", calls.single().getString("domain"))
            val data = calls.single().getJSONObject("service_data")
            assertEquals("todo.chores", data.getString("entity_id"))
            assertEquals(name, data.getString("item"))
        }
    }

    @Test
    fun aPastedLineBreakIsntAddedWithAnItem() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val input = descendants(card).filterIsInstance<android.widget.EditText>().first()
        input.setText("Oat\nmilk")
        input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        idle()
        assertTrue("$wsCalls", wsCalls.any { it.optString("service") == "add_item" && it.getJSONObject("service_data").getString("item") == "Oatmilk" })
    }

    @Test
    fun savingAnItemWithoutAStatusMakesItActiveOrDoneAsHaDoes() {
        // dialog-todo-item-editor's `_saveItem` always sends `status: this._checked ? completed : needs_action`.
        for (check in listOf(false, true)) {
            wsCalls.clear()
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", items = listOf(TodoItem("u1", "Filters", false, noStatus = true)))
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val v = card.editDialog!!.view!!
            v.summaryField.editor.setText("New filters")
            if (check) v.checkboxSlot.performClick()
            idle()
            v.saveButton.performClick()
            idle()
            val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            assertEquals(if (check) "completed" else "needs_action", data.getString("status"))
            val none = HaText.ui("ui.panel.lovelace.cards.todo-list.no_status_items")
            assertFalse("it left the section at once", descendants(card).any { it is TextView && it.isShown && it.text.toString() == none })
        }
    }

    @Test
    fun clearingDueDateAndDescriptionSendsExplicitNullsWhenSupported() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val dlg = card.editDialog!!
        val v = dlg.view!!

        // Clear description.
        v.descriptionField!!.editor.setText("")
        // Clear due date using DatePickerDialog's Clear header button.
        v.dateField!!.performClick()
        idle()
        val clearBtn = dlg.datePicker!!.view!!.buttons["ui.dialogs.date-picker.clear"]
        assertNotNull("can-clear button shown in DatePickerDialog", clearBtn)
        clearBtn!!.performClick()
        idle()
        assertEquals("", v.dateField!!.text)

        v.saveButton.performClick()
        idle()

        val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
        assertTrue("description sent as JSON null", data.isNull("description"))
        assertTrue("due_date sent as JSON null", data.isNull("due_date"))
        assertFalse("due_datetime omitted when clearing", data.has("due_datetime"))
    }

    @Test
    fun emptySummaryShowsErrorAndDoesNotSendServiceCall() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val dlg = card.editDialog!!
        val v = dlg.view!!

        v.summaryField.editor.setText("")
        idle()
        assertTrue(v.saveButton.isEnabled)
        v.saveButton.performClick()
        idle()

        assertTrue("no call sent for empty summary", wsCalls.isEmpty())
        assertEquals(View.VISIBLE, v.errorBox.visibility)
        assertTrue(v.summaryField.showsInvalid)
        assertTrue(dlg.isShowing)
    }

    @Test
    fun detachingCardMidEditClosesDialogAndNeverSendsHalfTypedText() {
        val (host, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val dlg = card.editDialog!!
        val v = dlg.view!!

        // Focus and type half-finished edits into summary and description, then detach the card (page left).
        v.summaryField.editor.requestFocus()
        v.summaryField.editor.setText("Half typed")
        v.descriptionField!!.editor.requestFocus()
        v.descriptionField!!.editor.setText("Partial note")
        host.removeAllViews()
        idle(400)

        assertFalse("dialog closed when card detached", dlg.isShowing)
        assertNull(card.editDialog)
        assertTrue("half-typed edits were never sent", wsCalls.isEmpty())
    }

    // ---- Delete confirmation (HA asks first!) ----

    @Test
    fun deleteAsksDestructiveConfirmationBeforeRemovingItem() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val dlg = card.editDialog!!
        val v = dlg.view!!

        // Clicking Delete opens HaConfirmDialog; no remove_item call yet.
        v.deleteButton!!.performClick()
        idle()
        val confirm = HaConfirmDialog.lastView
        assertNotNull("delete asks confirmation first", confirm)
        assertTrue("cancel is focused on destructive confirmation", confirm!!.dismissButton.isFocused)
        assertTrue("no remove_item before confirmation", wsCalls.isEmpty())

        // Cancelling keeps the edit dialog open and sends nothing.
        confirm.dismissButton.performClick()
        idle(400)
        assertTrue(wsCalls.isEmpty())
        assertTrue(dlg.isShowing)
        assertTrue(v.deleteButton!!.isEnabled)

        // Confirming sends todo.remove_item with [uid] and closes the edit dialog.
        v.deleteButton!!.performClick()
        idle()
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle(400)

        val del = wsCalls.single { it.optString("service") == "remove_item" }
        assertEquals("todo.chores", del.getJSONObject("service_data").getString("entity_id"))
        assertEquals(JSONArray().put("u1").toString(), del.getJSONObject("service_data").getJSONArray("item").toString())
        assertFalse(dlg.isShowing)
        assertNull(card.editDialog)
    }

    // ---- supported_features gating ----

    @Test
    fun editDialogHidesOptionalFieldsAndDisablesEditingBySupportedFeatures() {
        // Only DELETE (2), no UPDATE (4), no DUE_DATE (16), no DUE_DATETIME (32), no DESCRIPTION (64).
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", features = 2)
        val row = descendants(card).filterIsInstance<TodoItemRow>().first()
        val checkbox = row.getChildAt(0) as HaCheckbox
        assertFalse("checkbox disabled without UPDATE_TODO_ITEM", checkbox.isEnabled)

        row.performClick()
        idle()
        val v = card.editDialog!!.view!!
        assertNull("description hidden without SET_DESCRIPTION", v.descriptionField)
        assertNull("date hidden without SET_DUE_DATE/DATETIME", v.dateField)
        assertNull("time hidden without SET_DUE_DATETIME", v.timeField)
        assertFalse("summary disabled without UPDATE", v.summaryField.isEnabled)
        assertFalse("save disabled without UPDATE", v.saveButton.isEnabled)
        assertNotNull("delete shown with DELETE", v.deleteButton)
        assertTrue("delete enabled with DELETE", v.deleteButton!!.isEnabled)
    }

    // ---- Review fixes: clear-completed confirmation, live time input, fullscreen keyboard, reorder hand-off, "unknown" summary ----

    @Test
    fun clearCompletedAsksDestructiveConfirmationWithCountBeforeCallingService() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val completedMenu = descendants(card).first { it.isShown && it.contentDescription == "Completed menu" }
        assertTrue(completedMenu.performClick())
        idle()
        val popup = activity.shownDropdown()
        assertTrue(popup.dropdownRows().single().performClick())
        idle()

        // Destructive confirmation dialog shown with the count of completed items (2); no service call yet.
        val confirm = HaConfirmDialog.lastView
        assertNotNull("clear completed asks confirmation first", confirm)
        assertTrue(confirm!!.dismissButton.isFocused)
        val texts = descendants(confirm).filterIsInstance<android.widget.TextView>().map { it.text.toString() }.toList()
        assertTrue("shows delete_confirm_title: $texts", texts.any { "Remove completed items?" in it })
        assertTrue("shows delete_confirm_text with count 2: $texts", texts.any { "2 items" in it })
        assertTrue("no remove_item before confirm", wsCalls.isEmpty())

        // Cancel leaves completed items untouched.
        confirm.dismissButton.performClick()
        idle(400)
        assertTrue(wsCalls.isEmpty())
        assertTrue(descendants(card).filterIsInstance<TodoItemRow>().any { it.summary.text == "Wipe stove" })

        // Confirm calls todo.remove_item with the exact confirmed UIDs.
        completedMenu.performClick()
        idle()
        activity.shownDropdown().dropdownRows().single().performClick()
        idle()
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle(400)
        val call = wsCalls.single { it.optString("service") == "remove_item" }
        assertEquals("todo.chores", call.getJSONObject("service_data").getString("entity_id"))
        assertEquals(JSONArray(listOf("u5", "u6")).toString(), call.getJSONObject("service_data").getJSONArray("item").toString())
    }

    private fun press(v: View, key: Int) {
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) v.rootView.dispatchKeyEvent(KeyEvent(a, key))
        idle(600)
    }

    /** `.preventScrimClose=${this.isDirtyState}`, whether Android still has the editor to draw (`View.isDirty`) or not (#4031). */
    @Test
    fun itClosesWithNothingChangedAndKeepsWhatIsTypedDrawnOrNot() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val ways = mapOf<String, (View) -> Unit>("Back" to { press(it, KeyEvent.KEYCODE_BACK) }, "Escape" to { press(it, KeyEvent.KEYCODE_ESCAPE) }, "a tap outside" to { it.performClick(); idle(600) })
        val wrong = ArrayList<String>()
        for ((how, leave) in ways) for (typed in listOf(false, true)) for (typing in listOf(false, true)) for (drawn in listOf(false, true)) {
            val what = "$how, text typed: $typed, in the field: $typing, drawn: $drawn"
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle(600)
            val dlg = card.editDialog!!
            val v = dlg.view!!
            val before = v.summaryField.editor.text.toString()
            fun check(says: String, holds: Boolean) { if (!holds) wrong += "$what: $says" }
            check("Save is on at first", !v.saveButton.isEnabled)
            v.summaryField.editor.setText("Oat milk"); idle()
            check("Save is off after a change", v.saveButton.isEnabled)
            if (!typed) v.summaryField.editor.setText(before)
            idle()
            check("Save is ${if (typed) "off" else "on"} in the end", typed == v.saveButton.isEnabled)
            if (typing) v.summaryField.editor.requestFocus()
            idle()
            v.invalidate()
            // PFLAG_DIRTY: a real frame clears it. Here a draw asks for the next one at once.
            if (drawn) ReflectionHelpers.setField(View::class.java, v, "mPrivateFlags", ReflectionHelpers.getField<Int>(v, "mPrivateFlags") and 0x00200000.inv())
            assertEquals("$what: Android's own flag", !drawn, v.isDirty)
            leave(v)
            check(if (typed) "what was typed is lost" else "it stays open", typed == dlg.isShowing)
            dlg.close(); idle(600)
        }
        assertEquals("", wrong.joinToString("\n"))
        assertTrue(wsCalls.none { it.optString("service") == "update_item" })
    }

    @Test
    fun typingOnlyATimeEnablesSaveAndPreventsScrimOrBackFromDroppingIt() {
        val prevTz = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
        try {
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val dlg = card.editDialog!!
            val v = dlg.view!!
            assertFalse(dlg.hasChanges)
            assertFalse(v.saveButton.isEnabled)

            // Type ONLY into the hour box without pressing Done or leaving focus.
            val hour = v.timeField!!.editors[0]
            hour.requestFocus()
            hour.setText("14")
            idle()

            assertTrue("dialog is dirty while typing time", dlg.hasChanges)
            assertTrue("Save is enabled immediately while typing time", v.saveButton.isEnabled)

            // Scrim tap commits pending time and refuses to close because dialog is dirty.
            v.performClick()
            idle()
            assertTrue("scrim tap does not close dirty time edit", dlg.isShowing)
            assertTrue("dialog stays dirty after scrim tap", dlg.hasChanges)

            // Back key also commits pending time and refuses to close.
            press(v, KeyEvent.KEYCODE_BACK)
            assertTrue("Back does not close dirty time edit", dlg.isShowing)

            // Save sends due_datetime with the typed time.
            v.saveButton.performClick()
            idle()
            val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            assertEquals(
                TodoItemEditDialog.formatDueInstantUtc(LocalDate.of(2026, 11, 30), "14:00:00", ZoneId.of("UTC")),
                data.getString("due_datetime"),
            )
        } finally {
            HaLocale.deviceTimeZone = prevTz
        }
    }

    @Test
    fun activeDotsMenuReordersOnTheCard() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val activeMenu = descendants(card).first { it.isShown && it.contentDescription == "Active menu" }
        assertTrue(activeMenu.performClick())
        idle()
        val popup = activity.shownDropdown()
        val row = popup.dropdownRows().single()
        assertTrue(row.performClick())
        idle()
        assertEquals("not on Home Assistant's own page (TodoReorderTest)", emptyList<String>(), navigations)
    }

    @Test
    fun editDialogAllowsRenamingToUnknownOrUnavailableWhileDefaultInputFieldStillReverts() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
        idle()
        val v = card.editDialog!!.view!!

        v.summaryField.type("unknown")
        assertEquals("unknown", v.summaryField.text)
        v.descriptionField!!.type("unavailable")
        assertEquals("unavailable", v.descriptionField!!.text)
        v.saveButton.performClick()
        idle()

        val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
        assertEquals("unknown", data.getString("rename"))
        assertEquals("unavailable", data.getString("description"))

        // Default HaInputField (input_text) still rejects "unknown" / "unavailable".
        val defaultField = HaInputField(
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
                navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            ),
        )
        defaultField.bind("hello", "Text", "Text", disabled = false)
        defaultField.type("unknown")
        assertEquals("hello", defaultField.text)
    }

    @Test
    @Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi")
    fun fullscreenPanelDialogUsesAvoidKeyboardAndAdjustResize() {
        @Suppress("DEPRECATION")
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        try {
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val dlg = card.editDialog!!
            val v = dlg.view!!
            assertTrue(dlg.isShowing)
            val h = v.height.takeIf { it > 0 } ?: 720
            v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, v.measuredWidth, h)
            shadowOf(v.display).setHeight(h - 240)
            v.viewTreeObserver.dispatchOnGlobalLayout()
            assertEquals("fullscreen dialog pads bottom above keyboard", 240, v.paddingBottom)
        } finally {
            @Suppress("DEPRECATION")
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    /** The Aqara S1 Plus and its keyboard, 399 px high, and one that leaves less (#4189): what's typed stays in sight. */
    @Test @Config(sdk = [29])
    fun aLowScreenShowsTheLineBeingTypedAboveTheKeyboard() {
        val hidden = ArrayList<String>()
        for (keyboard in listOf(399, 480)) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val dialog = card.editDialog!!
            val v = dialog.view!!
            val h = v.height
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            val fields = listOf("summary" to v.summaryField.editor, "description" to v.descriptionField!!.editor, "hour" to v.timeField!!.editors[0])
            for ((name, field) in fields) {
                field.requestFocus()
                shadowOf(v.display).setHeight(h - keyboard)
                try {
                    v.viewTreeObserver.dispatchOnGlobalLayout()
                    v.measure(exact(v.width), exact(h))
                    v.layout(0, 0, v.width, h)
                    idle()
                    assertEquals("$keyboard: the title", if (keyboard == 399) View.VISIBLE else View.GONE, v.headerView.visibility)
                    val line = android.graphics.Rect(0, field.totalPaddingTop, field.width, field.totalPaddingTop + field.layout.getLineBottom(0))
                    val seen = android.graphics.Rect()
                    field.getLocalVisibleRect(seen)
                    if (seen.top > line.top || seen.bottom < line.bottom) hidden += "$keyboard $name: line $line, seen $seen of ${field.height}"
                } finally {
                    shadowOf(v.display).setHeight(h)
                    v.viewTreeObserver.dispatchOnGlobalLayout()
                    v.measure(exact(v.width), exact(h))
                    v.layout(0, 0, v.width, h)
                }
            }
            assertEquals("the title is back", View.VISIBLE, v.headerView.visibility)
            dialog.close()
            idle(500)
        }
        assertEquals(emptyList<String>(), hidden)
    }

    @Test
    fun sameDayDueDatesKeepStableServerOrderInBothDirections() {
        val items = listOf(
            TodoItem("a", "First", false, due = "2026-11-28"),
            TodoItem("b", "Second", false, due = "2026-11-28"),
            TodoItem("c", "Third", false, due = "2026-11-28"),
        )
        assertEquals(listOf("First", "Second", "Third"), sortTodoItems(items, "duedate_asc").map { it.summary })
        assertEquals(listOf("First", "Second", "Third"), sortTodoItems(items, "duedate_desc").map { it.summary })
    }

    @Test
    fun longSingleWordTitleDoesNotBreakMidWordAtNarrowWidth() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores","title":"Alphabetical"}""")
        val w150 = Math.round(150f * activity.resources.displayMetrics.density)
        card.measure(View.MeasureSpec.makeMeasureSpec(w150, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val title = descendants(card).filterIsInstance<android.widget.TextView>().first { it.text.toString().contains("Alphabetical") }
        assertEquals("single-word header stays on one line like CSS h1.card-header", 1, title.lineCount)
    }

    // ---- #3620 follow-ups: minimal diff payload, exact feature gating, confirmed-UID clear, <= 1970 due dates ----

    @Test
    fun renamingAnItemKeepsItsDueDayWhenServerTimeIsBehindTheDevice() {
        val prev = HaLocale.deviceTimeZone
        try {
            HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
            HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(timeZone = "server"), notify = false)
            HaLocale.applyConfig(JSONObject().put("time_zone", "America/Los_Angeles"))
            val item = TodoItem("u_day", "Old", false, due = "2026-03-08")
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", items = listOf(item))
            descendants(card).filterIsInstance<TodoItemRow>().single().performClick()
            idle()
            val v = card.editDialog!!.view!!
            val noon = java.time.Instant.parse("2026-03-08T19:00:00Z").toEpochMilli()
            assertEquals(dev.glassworks.engine.vitro.data.HaFormat.formatDateNumeric(noon), v.dateField!!.text)
            v.summaryField.editor.setText("New")
            v.saveButton.performClick()
            idle()
            val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            assertFalse(data.has("due_date"))
            assertFalse(data.has("due_datetime"))
        } finally {
            HaLocale.reset()
            HaLocale.deviceTimeZone = prev
        }
    }

    @Test
    fun editDialogSendsOnlyChangedFieldsAndPreservesDstRepeatedHourDue() {
        val prevTz = HaLocale.deviceTimeZone
        // America/New_York falls back on 2026-11-01 at 02:00 EDT (-04:00) -> 01:00 EST (-05:00).
        // 01:30 EST (-05:00) is the second occurrence of the repeated hour; re-formatting local 01:30 would shift it to EDT (-04:00).
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/New_York") }
        try {
            val dstItem = TodoItem("u_dst", "Change clocks", completed = false, due = "2026-11-01T01:30:00-05:00", description = "Keep note")
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", items = listOf(dstItem))
            descendants(card).filterIsInstance<TodoItemRow>().single().performClick()
            idle()
            val v = card.editDialog!!.view!!

            // Edit ONLY the summary.
            v.summaryField.editor.setText("Change clocks soon")
            v.saveButton.performClick()
            idle()

            val data = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            assertEquals("todo.chores", data.getString("entity_id"))
            assertEquals("u_dst", data.getString("item"))
            assertEquals("Change clocks soon", data.getString("rename"))
            assertFalse("untouched status omitted", data.has("status"))
            assertFalse("untouched description omitted", data.has("description"))
            assertFalse("untouched due_date omitted", data.has("due_date"))
            assertFalse("untouched due_datetime omitted (no DST shift)", data.has("due_datetime"))

            // Edit ONLY the checkbox -> sends status alone.
            wsCalls.clear()
            descendants(card).filterIsInstance<TodoItemRow>().single().performClick()
            idle()
            val v2 = card.editDialog!!.view!!
            v2.checkboxSlot.performClick()
            v2.saveButton.performClick()
            idle()
            val statusData = wsCalls.single { it.optString("service") == "update_item" }.getJSONObject("service_data")
            assertEquals("completed", statusData.getString("status"))
            assertFalse("untouched rename omitted", statusData.has("rename"))
            assertFalse("untouched description omitted", statusData.has("description"))
            assertFalse("untouched due_date omitted", statusData.has("due_date"))
            assertFalse("untouched due_datetime omitted", statusData.has("due_datetime"))
        } finally {
            HaLocale.deviceTimeZone = prevTz
        }
    }

    @Test
    fun editDialogRespectsExactDueAndDescriptionFeatureFlags() {
        val prevTz = HaLocale.deviceTimeZone
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
        try {
            // Datetime-only list: UPDATE (4) | SET_DUE_DATETIME (32) = 36 (no SET_DUE_DATE, no SET_DESCRIPTION).
            val withDue = TodoItem("u_dt", "Call dentist", completed = false, due = "2026-11-30T12:00:00Z", description = "Server note")
            val undated = TodoItem("u_none", "Order filter", completed = false, due = null)
            val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", features = 4 or 32, items = listOf(withDue, undated))

            // 1. Renaming an item on a datetime-only list never sends due_date or description.
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            card.editDialog!!.view!!.summaryField.editor.setText("Call dentist today")
            card.editDialog!!.view!!.saveButton.performClick()
            idle()
            val renameData = wsCalls.single().getJSONObject("service_data")
            assertEquals("Call dentist today", renameData.getString("rename"))
            assertFalse("description omitted when SET_DESCRIPTION unsupported", renameData.has("description"))
            assertFalse("due_date omitted when SET_DUE_DATE unsupported", renameData.has("due_date"))
            assertFalse("due_datetime omitted when untouched", renameData.has("due_datetime"))

            // 2. Clearing due on a datetime-only list sends due_datetime: null, never due_date: null.
            wsCalls.clear()
            descendants(card).filterIsInstance<TodoItemRow>().first().performClick()
            idle()
            val dlgClear = card.editDialog!!
            dlgClear.view!!.dateField!!.performClick()
            idle()
            dlgClear.datePicker!!.view!!.buttons["ui.dialogs.date-picker.clear"]!!.performClick()
            idle()
            dlgClear.view!!.saveButton.performClick()
            idle()
            val clearData = wsCalls.single().getJSONObject("service_data")
            assertFalse("due_date never sent on datetime-only list", clearData.has("due_date"))
            assertTrue("due_datetime sent as JSON null on datetime-only list", clearData.has("due_datetime") && clearData.isNull("due_datetime"))

            // 3. Picking a date on a datetime-only list auto-populates a time and sends due_datetime (never date-only due_date).
            wsCalls.clear()
            descendants(card).filterIsInstance<TodoItemRow>().elementAt(1).performClick()
            idle()
            val dlgPick = card.editDialog!!
            dlgPick.view!!.dateField!!.performClick()
            idle()
            dlgPick.datePicker!!.view!!.month.cell(18).performClick()
            dlgPick.datePicker!!.view!!.buttons["ui.common.ok"]!!.performClick()
            idle()
            dlgPick.view!!.saveButton.performClick()
            idle()
            val pickData = wsCalls.single().getJSONObject("service_data")
            assertFalse("due_date never sent on datetime-only list", pickData.has("due_date"))
            assertEquals(
                TodoItemEditDialog.formatDueInstantUtc(LocalDate.of(2026, 11, 18), "00:00:00", ZoneId.of("UTC")),
                pickData.getString("due_datetime"),
            )
        } finally {
            HaLocale.deviceTimeZone = prevTz
        }
    }

    @Test
    fun clearCompletedRemovesOnlyConfirmedItemsEvenIfAnotherCompletesWhileDialogOpen() {
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""")
        val completedMenu = descendants(card).first { it.isShown && it.contentDescription == "Completed menu" }
        completedMenu.performClick()
        idle()
        activity.shownDropdown().dropdownRows().single().performClick()
        idle()

        // Dialog promises 2 items (u5, u6). Before confirm, a third item (u1) becomes completed.
        val updated = sampleItems().map { if (it.uid == "u1") it.copy(completed = true) else it }
        card.setItemsForTest(updated)

        HaConfirmDialog.lastView!!.confirmButton.performClick()
        idle(400)

        val call = wsCalls.single { it.optString("service") == "remove_item" }
        val data = call.getJSONObject("service_data")
        assertEquals("todo.chores", data.getString("entity_id"))
        assertEquals(JSONArray(listOf("u5", "u6")).toString(), data.getJSONArray("item").toString())
        assertTrue("newly completed item u1 stays in card", descendants(card).filterIsInstance<TodoItemRow>().any { it.summary.text.toString() == "Task 10" })
    }

    @Test
    fun sortAndEditHandleEpochAndPre1970DueDates() {
        val items = listOf(
            TodoItem("a", "Future", false, due = "2026-11-28"),
            TodoItem("b", "Undated", false, due = null),
            TodoItem("c", "Epoch", false, due = "1970-01-01T00:00:00Z"),
            TodoItem("d", "Pre1970", false, due = "1969-12-31T23:00:00Z"),
        )
        assertEquals(
            listOf("Pre1970", "Epoch", "Future", "Undated"),
            sortTodoItems(items, "duedate_asc").map { it.summary },
        )
        assertEquals(
            LocalDate.of(1970, 1, 1) to "00:00:00",
            TodoItemEditDialog.parseInitialDue("1970-01-01T00:00:00Z", ZoneId.of("UTC")),
        )
        assertEquals(
            LocalDate.of(1969, 12, 31) to "23:00:00",
            TodoItemEditDialog.parseInitialDue("1969-12-31T23:00:00Z", ZoneId.of("UTC")),
        )
    }

    @Test
    fun savingDescriptionAfterRemoteRenameKeepsNewTitleOnNextToggle() {
        val initial = listOf(
            TodoItem("u1", "Task A", completed = false, due = "2026-11-30", description = "Old note"),
        )
        val (_, card) = attachCard("""{"type":"todo-list","entity":"todo.chores"}""", items = initial)
        val row = descendants(card).filterIsInstance<TodoItemRow>().single()
        assertTrue(row.performClick())
        idle()

        val dlg = card.editDialog!!
        val v = dlg.view!!
        v.descriptionField!!.editor.setText("New note")
        idle()

        deferWs = true
        v.saveButton.performClick()
        idle()
        val saveCall = wsCalls.single { it.optString("service") == "update_item" }
        val saveData = saveCall.getJSONObject("service_data")
        assertFalse("description-only edit sends no rename", saveData.has("rename"))
        assertEquals("New note", saveData.getString("description"))

        // Before the save response arrives, another client renames Task A to Task B and changes due date.
        val sub = requireNotNull(onSubscribeEvent)
        sub(
            JSONObject().put(
                "items",
                JSONArray().put(
                    JSONObject()
                        .put("uid", "u1")
                        .put("summary", "Task B")
                        .put("status", "needs_action")
                        .put("due", "2026-12-01")
                        .put("description", "Old note"),
                ),
            ),
        )
        idle()

        // Save confirms: must merge only description, never restoring Task A or the old due date.
        pendingWs.removeAt(0)()
        idle()
        val updatedRow = descendants(card).filterIsInstance<TodoItemRow>().single()
        assertEquals("Task B", updatedRow.summary.text.toString())

        // Checking the box next must send rename = Task B, never Task A.
        wsCalls.clear()
        val checkbox = updatedRow.getChildAt(0) as HaCheckbox
        assertTrue(checkbox.performClick())
        idle()
        val toggleCall = wsCalls.single { it.optString("service") == "update_item" }
        assertEquals("Task B", toggleCall.getJSONObject("service_data").getString("rename"))
        assertEquals("completed", toggleCall.getJSONObject("service_data").getString("status"))
    }
}
