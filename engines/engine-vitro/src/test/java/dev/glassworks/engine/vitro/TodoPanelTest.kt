/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.PageFont
import dev.glassworks.engine.vitro.cards.TodoItemRow
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.panels.TodoPanelView
import dev.glassworks.engine.vitro.panels.TodoRoute
import dev.glassworks.engine.vitro.panels.todoChoices
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.WebContexts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TodoPanelTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val originalLocale = HaLocale.current
    private val moves = mutableListOf<String>()
    private val web = mutableListOf<String>()
    private val subscriptions = mutableListOf<String>()
    private val calls = mutableListOf<JSONObject>()
    private var events: ((JSONObject) -> Unit)? = null
    private var answer: ((Boolean, Any?, JSONObject?) -> Unit)? = null
    private val followed = linkedSetOf<String>()
    private var remembered: String? = null
    private var pageContext: String? = null
    private var admin = false
    private var version = "2026.12.0"
    private var haState: String? = "RUNNING"
    private var epoch = 1L
    private var configRead: ((JSONObject) -> Unit)? = null
    private var dark = true
    private lateinit var root: TodoPanelView
    private val card get() = all(root).filterIsInstance<TodoListCardView>().single()
    private val add get() = all(root).filterIsInstance<HaButton>().single { it.contentDescription == "Add item" }

    private fun list(id: String, name: String, state: String = "1", features: Int = 127) =
        store.putLocal(EntityState("todo.$id", state, mapOf("friendly_name" to name, "supported_features" to features)))

    @Before fun setup() {
        HaDisplay.reset()
        HaLocale.set(FrontendLocale(language = "en"), notify = false)
        list("garden", "Garden")
        list("chores", "Chores")
        store.markSnapshot(emptySet())
    }

    @After fun cleanup() {
        if (::root.isInitialized) (root.parent as? ViewGroup)?.removeView(root)
        HaDisplay.reset()
        HaLocale.set(originalLocale, notify = false)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun context() = VitroCardContext(
        context = activity, store = store, haBase = FakeHaServer.BASE,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(), accessToken = { null },
        haConfig = { JSONObject().put("version", version).putOpt("state", haState) }, haUser = { JSONObject().put("is_admin", admin) },
        pageStorage = { JSONObject().put("selectedTodoEntity", remembered?.let { JSONObject.quote(it) }) },
        pageContext = pageContext,
        haConnectionEpoch = { epoch }, watchConfig = { configRead = it; { configRead = null } },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callService = { _, _, _, _ -> error("Unexpected service") },
        callWs = { msg, done -> calls += msg; answer = done },
        watchEntity = { followed += it },
        subscribeWs = { msg, event, _ ->
            assertEquals("todo/item/subscribe", msg.getString("type"))
            val id = msg.getString("entity_id")
            subscriptions += id
            events = event
            event(JSONObject("""{"items":[{"uid":"one","summary":"Milk","status":"needs_action"}]}"""))
            ({ subscriptions.remove(id); Unit })
        },
    )

    private fun show(path: String = "/todo") {
        val ctx = context()
        root = TodoPanelView(ctx, checkNotNull(TodoRoute.parse(path)), { web += it }, { moves += it })
        activity.setContentView(FrameLayout(activity).apply { addView(root) })
        idle()
        layout(960)
    }

    private fun layout(width: Int) {
        val d = activity.resources.displayMetrics.density
        root.measure(View.MeasureSpec.makeMeasureSpec((width * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((480 * d).toInt(), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun click(label: String) {
        all(root).first { it.isShown && it.contentDescription == label }.performClick()
        idle()
    }

    @Test fun onlyListedAndPermittedTodoComponentsAndSupportedLinksAreNative() {
        fun panels(component: String, admin: Boolean) = HaPanels.parse(JSONObject().put("success", true)
            .put("result", JSONObject().put("todo", JSONObject().put("component_name", component).put("require_admin", admin))))!!
        assertFalse(panels("todo", true).allowsPanel("todo", false))
        assertTrue(panels("todo", true).allowsPanel("todo", true))
        assertTrue(panels("todo", false).allowsPanel("todo", false))
        assertFalse(panels("custom", false).allowsPanel("todo", true))
        assertTrue(panels("custom", false).frontendPanel("/todo"))
        assertFalse(panels("todo", false).frontendPanel("/todo"))
        assertEquals(TodoRoute("todo.chores", true), TodoRoute.parse("/todo/?entity_id=todo%2Echores&add_item=true"))
        assertNull(NativePanels.frontendReason("/todo", 480f))
        for (url in listOf("/todo/sub", "/todo?entity_id=light.lamp", "/todo?entity_id=todo.a&entity_id=todo.b",
            "/todo?more-info-entity-id=todo.a", "/todo#edit", "/todo?entity_id=%")) {
            assertTrue(url, NativePanels.frontendReason(url, 960f) != null)
        }
    }

    @Test fun pickerUsesRegistryNamesFromNovemberAndExcludesHiddenAndUnavailableOnly() {
        list("backlog", "Backlog", "unknown")
        list("offline", "Offline", "unavailable")
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"todo.garden","en":"Allotment"},{"ei":"todo.chores","hb":true}]}"""))
        for (month in 10..12) {
            version = "2026.$month.0"
            val expected = if (month == 10) listOf("Backlog", "Garden") else listOf("Allotment", "Backlog")
            assertEquals(expected, context().todoChoices().map { it.name })
        }
    }

    /** Signed out: the new context is saved a moment before this panel goes. */
    @Test fun aListPickedAfterTheSignOutIsNotTheNextSignInsChoice() {
        pageContext = WebContexts.current(activity, "")
        show()
        HaPageStorage.of(activity).put(FakeHaServer.BASE, """{"theme":"next"}""")
        fun picked() = HaPageStorage.of(activity).items(FakeHaServer.BASE)?.optString("selectedTodoEntity")
        click("Garden")
        awaitCondition("its own choice") { picked() == "\"todo.garden\"" }
        activity.getSharedPreferences("homes", 0).edit().putString("web_context:", "1:next").commit()
        HaPageStorage.of(activity).put(FakeHaServer.BASE, """{"theme":"next"}""")
        click("Chores")
        // Its writer takes one after the other: once this one is there, the panel's was dropped or written.
        HaPageStorage.changeLater(activity, FakeHaServer.BASE, "after", "1")
        awaitCondition("the writer") { HaPageStorage.of(activity).items(FakeHaServer.BASE)?.has("after") == true }
        assertEquals("", picked())
    }

    @Test fun oneSubscriptionPerSelectionDraftRestoredAndNoListenersLeft() {
        val before = store.anyListenerCount()
        remembered = "todo.garden"
        show()
        assertEquals(listOf("/todo?entity_id=todo.garden"), moves)
        assertEquals("todo", root.report.natives.single().path)
        card.draft = "Beans"
        click("Chores")
        assertEquals(listOf("todo.chores"), subscriptions)
        assertEquals("", card.draft)
        click("Garden")
        assertEquals("Beans", card.draft)
        val same = card
        list("garden", "Outdoor jobs", "unavailable")
        idle()
        assertSame(same, card)
        assertFalse(add.isEnabled)
        list("garden", "Outdoor jobs", features = 0)
        idle()
        assertFalse(card.addRowVisible)
        assertEquals(View.GONE, add.visibility)
        click("Menu")
        assertEquals(listOf("/todo?entity_id=todo.garden"), web)
        (root.parent as ViewGroup).removeView(root)
        idle()
        assertTrue(subscriptions.isEmpty())
        assertEquals(before, store.anyListenerCount())
        assertEquals(0, store.listenerCount("todo.garden"))
        assertEquals(0, store.listenerCount(EntityStore.DISPLAY_KEY))
        assertEquals(0, store.snapshotListenerCount())
    }

    @Test fun noListsLeavesAdminCreationAndNoItemControls() {
        store.clear()
        admin = true
        show()
        assertTrue(subscriptions.isEmpty())
        assertEquals(View.GONE, add.visibility)
        click("Create list")
        assertEquals(listOf("/todo"), web)
    }

    @Test fun deepLinkWinsAndOpensTheCreateEditorOnceEvenAcrossNewSnapshots() {
        remembered = "todo.garden"
        show("/todo?entity_id=todo.chores&add_item=true")
        assertEquals(listOf("/todo?entity_id=todo.chores"), moves)
        val editor = checkNotNull(card.editDialog).view!!
        assertNull(editor.deleteButton)
        assertFalse(editor.checkboxSlot.isEnabled)
        editor.summaryField.editor.setText("Bread")
        editor.descriptionField!!.editor.setText("Whole grain")
        idle()
        editor.saveButton.performClick()
        editor.saveButton.performClick()
        val call = calls.single()
        assertEquals("todo", call.getString("domain"))
        assertEquals("add_item", call.getString("service"))
        val data = call.getJSONObject("service_data")
        assertEquals(3, data.length())
        assertEquals("todo.chores", data.getString("entity_id"))
        assertEquals("Bread", data.getString("item"))
        assertEquals("Whole grain", data.getString("description"))
        answer!!(false, null, JSONObject().put("code", "disconnected"))
        store.renotifyAll()
        list("chores", "Tasks")
        idle()
        assertSame(editor, card.editDialog?.view)
        assertEquals("Bread", editor.summaryField.editor.text.toString())
        assertEquals(1, calls.size)
        assertTrue(web.isEmpty())
    }

    /** The dashboard follows only its lamp, and nothing of the entity registry is in. */
    private fun onlyTheLampFollowed() {
        store.clear()
        store.resetSnapshot()
        store.markSnapshot(setOf("light.lamp"))
    }

    /** Every entity followed, and Home Assistant has none. */
    private fun everythingFollowed() {
        store.clear()
        store.resetSnapshot()
        store.markSnapshot(emptySet())
    }

    private fun registry(vararg ids: String) {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(ids.map { JSONObject().put("ei", it) })))
        store.renotifyAll()
        idle()
    }

    /** Home Assistant, which has [lists], answers what the page asked: every state, then the ones it follows. */
    private fun answerStates(vararg lists: String) {
        if (asksStates()) {
            calls.clear()
            answer!!(true, JSONArray((lists.map { "todo.$it" } + "light.lamp").map { JSONObject().put("entity_id", it).put("state", "1") }), null)
            idle()
        }
        lists.filter { "todo.$it" in followed }.forEach { list(it, it.replaceFirstChar(Char::uppercase)) }
        store.markSnapshot(followed + "light.lamp")
        idle()
    }

    private fun asksStates() = calls.lastOrNull()?.optString("type") == "get_states"

    /** Home Assistant's config is in: on a new connection ([reconnected]), or because it changed. */
    private fun config(state: String = "RUNNING", reconnected: Boolean = false) {
        if (reconnected) epoch++
        haState = state
        configRead?.invoke(JSONObject().put("state", state))
        idle()
    }

    private fun shows(label: String) = all(root).any { it.isShown && it.contentDescription == label }

    @Test fun openedBeforeTheRegistryItStillOpensTheCreateEditor() {
        onlyTheLampFollowed()
        show("/todo?add_item=true")
        assertTrue(root.isLoading)
        registry("todo.garden", "todo.chores")
        answerStates("garden", "chores")
        assertEquals(listOf("/todo?entity_id=todo.chores"), moves)
        assertNotNull("the create editor", card.editDialog)
        assertTrue(web.isEmpty())
    }

    @Test fun withoutAnyAnswerHomeAssistantsPageTakesOver() {
        onlyTheLampFollowed()
        show("/todo?add_item=true")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
        assertEquals(listOf("/todo?add_item=true"), web)
    }

    @Test fun aListWithoutARegistryEntryIsInThePicker() {
        onlyTheLampFollowed()
        registry("todo.garden")
        show()
        answerStates("garden", "chores")
        assertTrue(shows("Garden"))
        assertTrue(shows("Chores"))
    }

    /** An earlier dashboard left it in the store, as the Calendar page's `gone`. */
    @Test fun aListHomeAssistantNoLongerHasIsNotOffered() {
        onlyTheLampFollowed()
        list("old", "Old")
        registry("todo.garden")
        remembered = "todo.old"
        show()
        answerStates("garden")
        assertFalse(shows("Old"))
        assertEquals(listOf("/todo?entity_id=todo.garden"), moves)
        show("/todo?entity_id=todo.old")
        answerStates("garden")
        assertEquals(listOf("/todo?entity_id=todo.old"), web)
    }

    @Test fun aLinkedListStillComesByItselfWhenEveryStateIsRefused() {
        onlyTheLampFollowed()
        show("/todo?entity_id=todo.chores")
        calls.clear()
        answer!!(false, null, null)
        idle()
        assertTrue(web.isEmpty())
        answerStates("chores")
        assertEquals(listOf("/todo?entity_id=todo.chores"), moves)
        assertTrue(card.isShown)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
        assertTrue(web.isEmpty())
    }

    @Test fun withoutALinkARefusalHandsOverAtOnceAndALostConnectionAsksAgain() {
        onlyTheLampFollowed()
        show()
        calls.clear()
        answer!!(false, null, JSONObject().put("code", "disconnected"))
        idle()
        assertTrue(web.isEmpty())
        config(reconnected = true)
        assertTrue(asksStates())
        answer!!(false, null, JSONObject().put("code", "unauthorized"))
        idle()
        assertEquals(listOf("/todo"), web)
    }

    @Test fun aListAddedWhileTheConnectionWasGoneComesWithTheNextOne() {
        onlyTheLampFollowed()
        registry("todo.garden")
        show()
        answerStates("garden")
        config(reconnected = true)
        answerStates("garden", "chores")
        assertTrue(shows("Garden"))
        assertTrue(shows("Chores"))
        assertEquals("the open list stays", listOf("/todo?entity_id=todo.garden"), moves)
        config()
        assertFalse("asked once a connection", asksStates())
    }

    @Test fun aListAddedWithNewEntitiesComesWhileThePageIsOpen() {
        onlyTheLampFollowed()
        registry("todo.garden")
        show()
        answerStates("garden")
        store.renotifyAll()
        idle()
        assertFalse("new names or icons ask nothing", asksStates())
        registry("todo.garden", "sensor.chores_left")
        answerStates("garden", "chores")
        assertTrue(shows("Chores"))
    }

    /** `get_states` leaves out what a starting Home Assistant hasn't loaded, so the lists shown stay until it has. */
    @Test fun aRestartKeepsTheListsUntilHomeAssistantHasStarted() {
        onlyTheLampFollowed()
        show()
        answerStates("garden", "chores")
        config("NOT_RUNNING", reconnected = true)
        assertFalse(asksStates())
        assertTrue(shows("Chores"))
        config("RUNNING")
        answerStates("garden", "chores", "shopping")
        assertTrue(shows("Garden"))
        assertTrue(shows("Shopping"))
        assertTrue(web.isEmpty())
    }

    @Test fun openedWhileHomeAssistantStartsItAsksAgainOnceItHas() {
        onlyTheLampFollowed()
        haState = "STARTING"
        show()
        answerStates("garden")
        config("RUNNING")
        answerStates("garden", "chores")
        assertTrue(shows("Chores"))
    }

    /** A starting Home Assistant that has no list yet says nothing about whether there's one to add to. */
    @Test fun openedToAddWhileHomeAssistantStartsItWaitsForAList() {
        onlyTheLampFollowed()
        haState = "STARTING"
        show("/todo?add_item=true")
        answerStates()
        assertTrue(root.isLoading)
        assertTrue(moves.isEmpty())
        config("RUNNING")
        answerStates("garden", "chores")
        assertEquals(listOf("/todo?entity_id=todo.chores"), moves)
        assertNotNull("the create editor", card.editDialog)
        assertTrue(web.isEmpty())
    }

    @Test fun aHomeAssistantStillWithoutAListTakesOverTheAddAfterFiveSeconds() {
        onlyTheLampFollowed()
        haState = "STARTING"
        show("/todo?add_item=true")
        answerStates()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
        assertEquals(listOf("/todo?add_item=true"), web)
        assertTrue(moves.isEmpty())
    }

    /** As above on a page that follows every entity: it asks for no states of its own. */
    @Test fun withEveryStateFollowedAddingWaitsForAListToo() {
        for (comes in listOf(true, false)) {
            everythingFollowed()
            haState = "STARTING"
            show("/todo?add_item=true")
            assertTrue(root.isLoading)
            if (comes) {
                list("chores", "Chores")
                idle()
                assertNotNull("the create editor", card.editDialog)
            } else {
                config("RUNNING")
                assertFalse("no list to wait for", root.isLoading)
            }
            assertTrue(web.isEmpty())
        }
    }

    @Test fun anAnswerBeforeHomeAssistantSaidItRunsIsAskedForAgain() {
        for (first in listOf(null, "RUNNING")) {
            onlyTheLampFollowed()
            // Nothing yet, or what the last connection's config said.
            haState = first
            show()
            answerStates("garden")
            if (first != null) config("STARTING")
            config("RUNNING")
            answerStates("garden", "chores")
            assertTrue("$first", shows("Chores"))
        }
    }

    @Test fun aStartBetweenTheQuestionAndItsAnswerAsksAgain() {
        onlyTheLampFollowed()
        haState = "STARTING"
        show()
        config("RUNNING")
        answerStates("garden")
        answerStates("garden", "chores")
        assertTrue(shows("Chores"))
        assertFalse("once", asksStates())
    }

    @Test fun newEntitiesBetweenTheQuestionAndItsAnswerAskAgain() {
        onlyTheLampFollowed()
        registry("todo.garden")
        show()
        registry("todo.garden", "sensor.chores_left")
        answerStates("garden")
        answerStates("garden", "chores")
        assertTrue(shows("Chores"))
        assertFalse("once", asksStates())
    }

    @Test fun aListTappedBeforeTheAnswerStaysTheOpenOne() {
        onlyTheLampFollowed()
        list("garden", "Garden")
        list("chores", "Chores")
        remembered = "todo.chores"
        show()
        click("Garden")
        val tapped = card
        answerStates("garden", "chores")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
        assertEquals(listOf("/todo?entity_id=todo.garden"), moves)
        assertSame(tapped, card)
        assertTrue(web.isEmpty())
    }

    @Test fun aTappedListStaysWhenAStartingHomeAssistantDoesNotHaveItYet() {
        onlyTheLampFollowed()
        list("garden", "Garden")
        haState = "STARTING"
        show()
        click("Garden")
        val tapped = card
        answerStates()
        assertSame(tapped, card)
        assertTrue(shows("Garden"))
        config("RUNNING")
        answerStates("garden")
        assertSame(tapped, card)
        assertTrue(web.isEmpty())
    }

    @Test fun aTappedListHomeAssistantNoLongerHasOpensOnItsPage() {
        for (state in listOf("RUNNING", "STARTING")) {
            onlyTheLampFollowed()
            list("garden", "Garden")
            haState = state
            web.clear()
            show()
            click("Garden")
            answerStates()
            if (state == "STARTING") {
                config("RUNNING")
                answerStates()
            }
            assertEquals(state, listOf("/todo?entity_id=todo.garden"), web)
        }
    }

    /** From 2027.1 Home Assistant's page looks for a list that takes items and names the one that doesn't, or says there's none. */
    @Test fun fromJanuaryAnAddTheListDoesNotTakeOpensOnHomeAssistantsPage() {
        for (path in listOf("/todo?entity_id=todo.garden&add_item=true", "/todo?add_item=true")) for (month in listOf("2026.12.0", "2027.1.0")) {
            everythingFollowed()
            if ("garden" in path) list("garden", "Garden", features = 0)
            version = month
            web.clear()
            moves.clear()
            show(path)
            val january = month == "2027.1.0"
            assertEquals("$month $path", if (january) listOf(path) else emptyList(), web)
            assertEquals("$month $path", if (january) emptyList() else listOf(path.substringBefore("&add").substringBefore("?add")), moves)
        }
    }

    @Test fun aListThatWasGoneIsOfferedOnceHomeAssistantSendsItAgain() {
        onlyTheLampFollowed()
        list("old", "Old")
        registry("todo.garden")
        show()
        answerStates("garden")
        assertFalse(shows("Old"))
        list("old", "Old", "2")
        idle()
        assertTrue(shows("Old"))
    }

    @Test fun anAnswerToAPageThatClosedDoesNotReachTheReopenedOne() {
        onlyTheLampFollowed()
        show()
        val late = answer!!
        val frame = root.parent as ViewGroup
        frame.removeView(root)
        idle()
        frame.addView(root)
        idle()
        late(true, JSONArray("""[{"entity_id":"todo.old","state":"1"}]"""), null)
        idle()
        assertFalse("todo.old" in followed)
        assertTrue(root.isLoading)
        answerStates("garden")
        layout(960)
        assertEquals(listOf("/todo?entity_id=todo.garden"), moves)
        assertTrue(shows("Garden"))
    }

    @Test fun theStatesAreReadOffTheMainThread() {
        onlyTheLampFollowed()
        show()
        val readers = mutableSetOf<Thread>()
        val states = object : JSONArray("""[{"entity_id":"todo.garden","state":"1"}]""") {
            override fun length(): Int { readers += Thread.currentThread(); return super.length() }
            override fun optJSONObject(index: Int): JSONObject? { readers += Thread.currentThread(); return super.optJSONObject(index) }
        }
        val socket = Thread { answer!!(true, states, null) }
        socket.start()
        socket.join()
        idle()
        assertEquals(setOf(socket), readers)
        assertTrue("todo.garden" in followed)
    }

    @Test fun editingWhileTheListChangesDoesNotResendOrOverwriteAnotherField() {
        show()
        all(card).filterIsInstance<TodoItemRow>().single().performClick()
        val editor = card.editDialog!!.view!!
        editor.summaryField.editor.setText("Oat milk")
        idle()
        editor.saveButton.performClick()
        events!!(JSONObject("""{"items":[{"uid":"one","summary":"Milk","status":"completed"}]}"""))
        list("chores", "Housework", "0")
        idle()
        answer!!(true, null, null)
        idle()
        val patch = calls.single().getJSONObject("service_data")
        assertEquals("one", patch.getString("item"))
        assertEquals("Oat milk", patch.getString("rename"))
        assertFalse(patch.has("status"))
        assertNull(card.editDialog)
        assertTrue(all(card).any { it.contentDescription == "Completed menu" && it.isShown })
    }

    @Test fun selectedUnavailableListStaysAndReadOnlyLinksNeverCreate() {
        list("garden", "Garden", "unavailable")
        show("/todo?entity_id=todo.garden&add_item=true")
        assertFalse(add.isEnabled)
        assertNull(card.editDialog)
        assertTrue(all(root).none { it.isShown && it.contentDescription == "Create list" })
        root.accessChanged(false)
        assertEquals(listOf("/todo?entity_id=todo.garden"), web)
    }

    @Test fun listIconsFollowTheReleaseAndTheAddFieldUsesItsOwnHintAndEndColors() {
        for (month in 10..12) for (night in listOf(false, true)) {
            version = "2026.$month.0"
            dark = night
            show("/todo?entity_id=todo.chores")
            val theme = context().theme
            fun icon(name: String) = all(all(root).single { it.isShown && it.contentDescription == name })
                .filterIsInstance<MdiIconView>().single().tintColor
            assertEquals(theme.primaryColor, icon("Chores"))
            assertEquals(if (month == 12) theme.primaryTextColor else theme.color("ha-color-on-neutral-normal"), icon("Garden"))
            val input = all(card).filterIsInstance<EditText>().single()
            assertEquals(theme.color("ha-color-neutral-60"), input.currentHintTextColor)
            val plus = all(input.parent as View).filterIsInstance<MdiIconView>().single()
            assertEquals(theme.color("ha-color-text-secondary"), plus.tintColor)
            assertEquals(0f, add.elevation, 0f)
        }
    }

    @Test fun paneUsesActualContentWidthAndMirrorsWithoutReplacingTheCard() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (scale in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (lang in listOf("en", "he")) {
                metrics.density = scale
                HaLocale.set(FrontendLocale(language = lang), notify = false)
                show()
                val same = card
                for (width in listOf(480, 750, 751, 870, 871, 1280)) {
                    layout(width)
                    assertSame(same, card)
                    val wide = width > 750
                    val bar = root.getChildAt(0) as ViewGroup
                    val title = bar.getChildAt(if (wide) 1 else 2)
                    val gap = ((if (width > 870) 24 else 8) * scale).toInt()
                    assertEquals(gap, if (lang == "he") title.paddingRight else title.paddingLeft)
                    if (wide) assertEquals(400, (title.getTag(R.id.vitro_page_font) as PageFont).weight)
                    else {
                        val picker = (title as ViewGroup).getChildAt(0) as ViewGroup
                        val name = picker.getChildAt(0)
                        val chevron = picker.getChildAt(1)
                        assertEquals((4 * scale).toInt(), if (lang == "he") name.left - chevron.right else chevron.left - name.right)
                    }
                    assertEquals(wide, all(root).any { it.isShown && it.contentDescription == "Garden" })
                    val room = width - (if (wide) 250 else 0) - 16
                    assertEquals(minOf(room, 500) * scale, card.width.toFloat(), 3f)
                    val frame = add.parent as View
                    assertEquals(lang == "he", add.left < frame.width / 2 - add.width / 2)
                    assertTrue(add.isFocusable)
                    assertTrue(add.bottom <= frame.height)
                }
            }
        } finally {
            metrics.density = original
        }
    }

    /** Home Assistant pushes the + out of a 150 px card. Vitro keeps it in reach (docs/vitro-differences.md, #4804). */
    @Test fun aNarrowAddFieldKeepsThePlusInsideTheCardInBothDirections() {
        for (lang in listOf("en", "he")) {
            HaLocale.set(FrontendLocale(language = lang), notify = false)
            show()
            val input = all(card).filterIsInstance<EditText>().single()
            val plus = all(input.parent as View).filterIsInstance<MdiIconView>().single().parent as View
            fun place(css: Int): android.graphics.Rect {
                val w = (css * activity.resources.displayMetrics.density).toInt()
                card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                card.layout(0, 0, w, card.measuredHeight)
                val box = android.graphics.Rect().also(plus::getDrawingRect)
                card.offsetDescendantRectToMyCoords(plus, box)
                assertTrue("$lang $css $box", android.graphics.Rect(0, 0, w, card.height).contains(box))
                assertEquals("$lang $css: at the end of the line", lang == "he", box.centerX() < w / 2)
                return box
            }
            place(150)
            place(324)
            assertTrue(input.width - input.paddingLeft - input.paddingRight > input.paint.measureText(input.hint.toString()))
        }
    }
}
