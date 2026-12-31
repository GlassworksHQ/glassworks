/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.DatePickerDialog
import dev.glassworks.engine.vitro.cards.FeatureTextButton
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.TextButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.atDay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** The timer, counter, button, date and update features (`hui-*-card-feature.ts`) on a tile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileActionFeaturesTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val replies = ArrayList<(Boolean) -> Unit>()
    private val opened = ArrayList<String>()
    private var registry: ((Boolean, Any?, JSONObject?) -> Unit)? = null
    private var services: ((Boolean, Any?, JSONObject?) -> Unit)? = null
    private var user: String? = null
    private var version = "2026.12.0"
    private var entries: ((JSONObject) -> Unit)? = null
    private var refused: ((JSONObject?) -> Unit)? = null
    private val session = testSession(
        store = store, haUser = { JSONObject().put("id", user) },
        haConfig = { JSONObject().put("version", version) },
        subscribeWs = { msg, event, error ->
            if (msg.optString("type") == "config/entity_registry/subscribe_entries") {
                assertEquals("""["timer.tea"]""", msg.getJSONArray("entity_ids").toString())
                entries = event
                refused = error
            }
            ({ })
        },
        openMoreInfo = { opened += it },
        callService = { d, s, data, _ -> calls += "$d.$s $data" },
        callServiceThen = { d, s, data, _, done ->
            calls += "$d.$s $data"
            replies += done
        },
        callWs = { msg, done ->
            when (msg.optString("type")) {
                "config/entity_registry/get" -> registry = done
                "get_services" -> services = done
                else -> done(false, null, null)
            }
        },
    )

    @After
    fun tearDown() = HaLocale.reset()

    private fun state(id: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, attributes.toMap()))
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mount(id: String, feature: String, width: Int = 360): View {
        val card = JSONObject("""{"type":"tile","entity":"$id","features":[$feature]}""")
        val tile = TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(card))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        layout(width)
        return all(tile).first { it.tag == "tile-feature:${JSONObject(feature).getString("type")}" }
    }

    private fun layout(width: Int = 360) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, width, root.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    /** The group's buttons as "name", or "(name)" for one that can't be pressed. */
    private fun ButtonGroup.shown(): List<String> =
        (0 until childCount).map(::getChildAt).map { if (it.isEnabled) "${it.contentDescription}" else "(${it.contentDescription})" }

    private fun ButtonGroup.icons(): List<String?> = all(this).filterIsInstance<MdiIconView>().map { it.icon }

    private fun View.press() {
        performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun TextButtonGroup.texts() = (0 until childCount).map { i -> all(at(i)).filterIsInstance<TextView>().single().text.toString() }

    @Test
    fun aTimersButtonsFollowIt() {
        state("timer.tea", "idle")
        val group = mount("timer.tea", """{"type":"timer-actions"}""") as ButtonGroup
        assertEquals(listOf("Start", "(Pause)", "(Cancel)"), group.shown())
        group.getChildAt(0).press()
        state("timer.tea", "active")
        assertEquals(listOf("Restart", "Pause", "Cancel"), group.shown())
        assertEquals(listOf("mdi:restart", "mdi:pause", "mdi:stop"), group.icons())
        for (i in 0..2) group.getChildAt(i).press()
        state("timer.tea", "paused")
        assertEquals(listOf("Start", "(Pause)", "Cancel"), group.shown())
        state("timer.tea", "unavailable")
        assertEquals(listOf("(Start)", "(Pause)", "(Cancel)"), group.shown())
        group.getChildAt(0).press()
        assertEquals(listOf("start", "start", "pause", "cancel").map { """timer.$it {"entity_id":"timer.tea"}""" }, calls)
    }

    @Test
    fun theActionsListedShowInTheirOrderAndUnknownOnesDont() {
        state("timer.tea", "active")
        val some = mount("timer.tea", """{"type":"timer-actions","actions":["finish","explode","start"]}""") as ButtonGroup
        assertEquals(listOf("Finish", "Restart"), some.shown())
        val none = mount("timer.tea", """{"type":"timer-actions","actions":[]}""") as ButtonGroup
        assertEquals(0, none.childCount)
        assertEquals(View.VISIBLE, none.visibility)
    }

    @Test
    fun aCounterStopsAtItsLimits() {
        state("counter.laps", "3", "minimum" to 0, "maximum" to 4)
        val group = mount("counter.laps", """{"type":"counter-actions"}""") as ButtonGroup
        assertEquals(listOf("Decrement", "Reset", "Increment"), group.shown())
        for (i in 0..2) group.getChildAt(i).press()
        assertEquals(listOf("decrement", "reset", "increment").map { """counter.$it {"entity_id":"counter.laps"}""" }, calls)
        state("counter.laps", "4", "minimum" to 0, "maximum" to 4)
        assertEquals(listOf("Decrement", "Reset", "(Increment)"), group.shown())
        state("counter.laps", "0", "minimum" to 0, "maximum" to null)
        assertEquals(listOf("(Decrement)", "Reset", "Increment"), group.shown())
    }

    @Test
    fun anUpdatesButtonsAreThoseItCanUse() {
        val can = 1 or 8
        state("update.router", "on", "supported_features" to can, "latest_version" to "2", "installed_version" to "1")
        val group = mount("update.router", """{"type":"update-actions"}""") as ButtonGroup
        assertEquals(listOf("Skip", "Install"), group.shown())
        for (i in 0..1) group.getChildAt(i).press()
        assertEquals(listOf("""update.skip {"entity_id":"update.router"}""", """update.install {"entity_id":"update.router","backup":false}"""), calls)
        state("update.router", "off", "supported_features" to can, "latest_version" to "2", "skipped_version" to "2")
        assertEquals("a skipped version can still go on", listOf("(Skip)", "Install"), group.shown())
        state("update.router", "off", "supported_features" to can, "latest_version" to "2", "skipped_version" to null)
        assertEquals(listOf("(Skip)", "(Install)"), group.shown())
        for (progress in listOf(true, 40)) {
            state("update.router", "on", "supported_features" to can, "latest_version" to "2", "in_progress" to progress)
            assertEquals("in progress: $progress", listOf("(Skip)", "(Install)"), group.shown())
        }
        state("update.router", "on", "supported_features" to 8)
        assertEquals("it can't install itself", View.GONE, group.visibility)
    }

    @Test
    fun anInstallTakesABackupOnlyWhenToldToAndAble() {
        for ((features, backup) in listOf(1 or 8 to true, 1 to false)) {
            calls.clear()
            state("update.router", "on", "supported_features" to features, "latest_version" to "2")
            (mount("update.router", """{"type":"update-actions","backup":"yes"}""") as ButtonGroup).getChildAt(1).press()
            assertEquals(listOf("""update.install {"entity_id":"update.router","backup":$backup}"""), calls)
        }
    }

    @Test
    fun aPressShowsHowItWent() {
        state("input_button.bell", "unknown")
        val button = (mount("input_button.bell", """{"type":"button"}""") as TextButtonGroup).also { assertEquals(listOf("Press"), it.texts()) }.at(0)
        val text = all(button).filterIsInstance<TextView>().single()
        button.press()
        button.press()
        assertEquals("one press at a time", listOf("""input_button.press {"entity_id":"input_button.bell"}"""), calls)
        assertTrue(all(button).none { it is HaSpinner })
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        assertTrue("a slow one shows a spinner", all(button).any { it is HaSpinner })
        assertEquals(0f, text.alpha, 0f)
        replies.removeAt(0)(true)
        ShadowLooper.idleMainLooper()
        assertEquals("mdi:check-bold", all(button).filterIsInstance<MdiIconView>().single().icon)
        ShadowLooper.idleMainLooper(2100, TimeUnit.MILLISECONDS)
        assertTrue(all(button).none { it is MdiIconView || it is HaSpinner })
        assertEquals(1f, text.alpha, 0f)
        button.press()
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals("mdi:alert-octagram", all(button).filterIsInstance<MdiIconView>().single().icon)
    }

    @Test
    fun aSceneTurnsOnWithItsOwnWordsAndData() {
        state("scene.movie", "unknown")
        val group = mount("scene.movie", """{"type":"button","action_name":"Dim","data":{"room":"Den"}}""") as TextButtonGroup
        assertEquals(listOf("Dim"), group.texts())
        group.at(0).press()
        assertEquals(listOf("""scene.turn_on {"entity_id":"scene.movie","variables":{"room":"Den"}}"""), calls)
        state("scene.movie", "unavailable")
        group.at(0).press()
        assertEquals(1, calls.size)
    }

    /** What a press of [name]'s button does, with [more] in the feature's config and the script's [fields] (null: they can't be read). */
    private fun script(name: String, more: String, fields: String?): List<String> {
        calls.clear()
        opened.clear()
        state("script.$name", "off")
        (mount("script.$name", """{"type":"button"$more}""") as TextButtonGroup).at(0).press()
        registry!!(true, JSONObject().put("unique_id", name), null)
        ShadowLooper.idleMainLooper()
        assertTrue("nothing runs before its fields are known", calls.isEmpty() && opened.isEmpty())
        val list = fields?.let { JSONObject("""{"script":{"$name":{"fields":$it}}}""") }
        services!!(list != null, list, null)
        ShadowLooper.idleMainLooper()
        return calls + opened.map { "more info $it" }
    }

    @Test
    fun aScriptThatNeedsAFieldOpensItsMoreInfo() {
        assertEquals(listOf("""script.turn_on {"entity_id":"script.a"}"""), script("a", "", "{}"))
        assertEquals(listOf("""script.turn_on {"entity_id":"script.b"}"""), script("b", "", """{"room":{"required":false}}"""))
        assertEquals(listOf("more info script.c"), script("c", "", """{"room":{"required":true}}"""))
        assertEquals(listOf("more info script.d"), script("d", ""","data":{"level":4}""", """{"room":{"required":true}}"""))
        assertEquals(listOf("""script.turn_on {"entity_id":"script.e","variables":{"room":"Den"}}"""),
            script("e", ""","data":{"room":"Den"}""", """{"room":{"required":true}}"""))
    }

    @Test
    fun onlyDeclaredTileFieldsReachTheFormAndNoServiceRuns() {
        var received = false
        session.scriptForms.open = { id, values ->
            val data = JSONObject(requireNotNull(values.take()))
            received = id == "script.ask" && data.length() == 1 && data.optInt("level") == 4
        }
        val result = script("ask", ""","data":{"level":4,"old":2}""", """{"room":{"required":true},"level":{}}""")
        assertTrue(result.isEmpty() && received)
    }

    private fun userDuringLookup(before: String?, after: String?, shouldOpen: Boolean) {
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, store, 0).also { it.useTestSession(session) }
        user = before
        view.currentUserId = { user }
        var received = false
        session.scriptForms.open = { _, values -> received = JSONObject(values.take()!!).optBoolean("flag") }
        state("script.ask", "off")
        (mount("script.ask", """{"type":"button","data":{"flag":true}}""") as TextButtonGroup).at(0).press()
        registry!!(true, JSONObject().put("unique_id", "announce"), null)
        ShadowLooper.idleMainLooper()
        user = after
        view.userChanged()
        services!!(true, JSONObject("""{"script":{"announce":{"fields":{"flag":{},"room":{"required":true}}}}}"""), null)
        ShadowLooper.idleMainLooper()
        assertEquals(shouldOpen, received)
        assertTrue(opened.isEmpty() && calls.isEmpty())
    }

    @Test fun firstUserArrivalKeepsThePendingForm() = userDuringLookup(null, "owner", true)

    @Test fun sameUserReconnectKeepsThePendingForm() = userDuringLookup("owner", "owner", true)

    @Test fun aDifferentUserDropsThePendingForm() = userDuringLookup("owner", "other", false)

    @Test fun signOutDropsThePendingForm() = userDuringLookup("owner", null, false)

    @Test fun dataWithNothingTheScriptStillTakesOpensTheOrdinaryFormWithItsDefaults() {
        session.scriptForms.open = { _, _ -> error("nothing to fill in") }
        val fields = """{"room":{"required":true}}"""
        for ((name, data) in listOf("absent" to "", "empty" to ""","data":{}""", "removed" to ""","data":{"old":true}""")) {
            assertEquals(listOf("more info script.$name"), script(name, data, fields))
        }
    }

    @Test
    fun closingMoreInfoBeforeTheTileLookupReturnsDiscardsTheForm() {
        val view = dev.glassworks.engine.vitro.ui.VitroView(activity, store, 0).also { it.useTestSession(session) }
        state("script.ask", "off")
        (mount("script.ask", """{"type":"button","data":{"message":"Hello"}}""") as TextButtonGroup).at(0).press()
        registry!!(true, JSONObject().put("unique_id", "announce"), null)
        ShadowLooper.idleMainLooper()
        view.closeMoreInfo()
        services!!(true, JSONObject("""{"script":{"announce":{"fields":{"message":{},"room":{"required":true}}}}}"""), null)
        ShadowLooper.idleMainLooper()
        assertTrue(opened.isEmpty() && calls.isEmpty())
    }

    @Test
    fun aCompleteButtonStillRunsIfAnotherFormOpensDuringTheRead() {
        state("script.run", "off")
        (mount("script.run", """{"type":"button","data":{"level":0}}""") as TextButtonGroup).at(0).press()
        registry!!(true, JSONObject().put("unique_id", "run"), null)
        ShadowLooper.idleMainLooper()
        val request = session.scriptForms.begin("script.next", JSONObject().put("room", "Den"))
        services!!(true, JSONObject("""{"script":{"run":{"fields":{"level":{"required":true}}}}}"""), null)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""script.turn_on {"entity_id":"script.run","variables":{"level":0}}"""), calls)
        var received = false
        session.scriptForms.finish(request, JSONObject().put("room", JSONObject())) { received = it?.take() != null }
        assertTrue(received)
    }

    @Test
    fun aScriptWhoseFieldsCantBeReadDoesntRun() = assertEquals(listOf("more info script.f"), script("f", "", null))

    @Test fun theTimerKeepsAnInertRowUntilItsPresetsArrive() {
        version = "2027.1.0b0"
        state("timer.tea", "idle")
        val row = mount("timer.tea", """{"type":"timer-presets"}""") as TextButtonGroup
        val height = row.height
        assertTrue(height > 0)
        assertEquals(View.INVISIBLE, row.visibility)
        assertTrue(calls.isEmpty())
        entries!!(JSONObject("""{"timer.tea":{"options":{"timer":{"presets":[300]}}}}"""))
        layout()
        assertEquals(height, row.height)
        assertEquals(View.VISIBLE, row.visibility)
        row.at(0).press()
        assertEquals(listOf("""timer.start {"entity_id":"timer.tea","duration":300}"""), calls)
        entries!!(JSONObject().put("timer.tea", JSONObject.NULL))
        layout()
        assertEquals(View.GONE, row.visibility)
    }

    @Test fun aFailedFallbackReleasesTheTimerRowAndALateRetryCanRestoreIt() {
        version = "2027.1.0b0"
        state("timer.tea", "idle")
        val row = mount("timer.tea", """{"type":"timer-presets"}""") as TextButtonGroup
        refused!!(JSONObject().put("code", "unknown_command"))
        layout()
        val first = registry!!
        first(false, null, JSONObject().put("code", "timeout"))
        ShadowLooper.idleMainLooper(1400, TimeUnit.MILLISECONDS)
        assertEquals(View.INVISIBLE, row.visibility)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(View.GONE, row.visibility)
        assertTrue(first !== registry)
        presets(listOf(120))
        assertEquals(View.VISIBLE, row.visibility)
        row.at(0).press()
        assertEquals(listOf("""timer.start {"entity_id":"timer.tea","duration":120}"""), calls)
    }

    @Test fun aRefusedSubscriptionKeepsTheDropdownSlotForTheOrdinaryRead() {
        version = "2027.1.0b0"
        state("timer.tea", "idle")
        val row = mount("timer.tea", """{"type":"timer-presets","style":"dropdown"}""")
        assertEquals(View.INVISIBLE, row.visibility)
        refused!!(JSONObject().put("code", "unknown_command"))
        layout()
        assertEquals(View.INVISIBLE, row.visibility)
        presets(listOf(300))
        assertEquals(View.VISIBLE, row.visibility)
        assertTrue(calls.isEmpty())
    }

    private fun presets(p: List<Int>) {
        registry!!(true, JSONObject("""{"entity_id":"timer.tea","options":{"timer":{"presets":[${p.joinToString(",")}]}}}"""), null)
        layout()
    }

    @Test
    fun aTimersPresetsAreItsRegistryEntrys() {
        state("timer.tea", "idle")
        val group = mount("timer.tea", """{"type":"timer-presets"}""") as TextButtonGroup
        assertEquals("none yet", View.GONE, group.visibility)
        presets(listOf(45, 300, 300, 0, 3600))
        assertEquals(View.VISIBLE, group.visibility)
        assertEquals(listOf("45 seconds", "5:00", "1:00:00"), group.texts())
        assertEquals("Start timer for 5:00", group.at(1).contentDescription)
        group.at(1).press()
        assertEquals(listOf("""timer.start {"entity_id":"timer.tea","duration":300}"""), calls)
        state("timer.tea", "unavailable")
        group.at(1).press()
        assertEquals(1, calls.size)
        presets(emptyList())
        assertEquals(View.GONE, group.visibility)
    }

    @Test
    fun presetsShareTheRowAndNoneIsNarrowerThanItsLongestWord() {
        state("timer.tea", "idle")
        val group = mount("timer.tea", """{"type":"timer-presets"}""") as TextButtonGroup
        presets(listOf(60, 120, 180))
        val b = (0..2).map(group::at)
        assertEquals(0, b[0].left)
        assertEquals(group.width, b[2].right)
        assertTrue(b.map { it.width }.let { it.max() - it.min() } <= 1)
        b.zipWithNext { x, y -> assertEquals(12.0, (y.left - x.right).toDouble(), 1.0) }
        presets((1..40).map { it * 3600 })
        for (i in 0 until 40) assertTrue(group.at(i).width + 1 >= group.at(i).longestWord())
        assertTrue("they run on past the row's end", group.at(39).right > group.width)
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        group.requestLayout()
        layout()
        assertEquals("right to left, the first is at the right", group.width, group.at(0).right)
        assertTrue(group.at(39).left < 0)
    }

    @Test
    fun presetsAsADropdownStartTheOnePicked() {
        state("timer.tea", "idle")
        val menu = mount("timer.tea", """{"type":"timer-presets","style":"dropdown"}""") as HaSelectMenuBox
        assertEquals(View.GONE, menu.visibility)
        presets(listOf(60, 300))
        assertEquals(View.VISIBLE, menu.visibility)
        assertEquals(listOf("Presets"), all(menu).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() })
        assertEquals("mdi:timer-outline", all(menu).filterIsInstance<MdiIconView>().first().icon)
        menu.press()
        activity.shownDropdown().dropdownRows()[1].press()
        assertEquals(listOf("""timer.start {"entity_id":"timer.tea","duration":300}"""), calls)
    }

    private fun pickDay(id: String, day: Int) {
        (mount(id, """{"type":"date-set"}""") as TextButtonGroup).also { assertEquals(listOf("Set date"), it.texts()) }.at(0).press()
        val view = all(ShadowDialog.getLatestDialog().window!!.decorView).filterIsInstance<DatePickerDialog.Layer>().single()
        all(view.month).filterIsInstance<TextView>().single { it.text.toString() == "$day" }.press()
        view.buttons.getValue("ui.common.ok").press()
    }

    @Test
    fun aPickedDateIsSetInItsDomainsOwnWay() {
        state("input_datetime.birthday", "2026-07-09", "has_date" to true)
        pickDay("input_datetime.birthday", 20)
        state("date.trip", "2026-07-09")
        pickDay("date.trip", 21)
        assertEquals(listOf("""input_datetime.set_datetime {"entity_id":"input_datetime.birthday","date":"2026-07-20"}""",
            """date.set_value {"entity_id":"date.trip","date":"2026-07-21"}"""), calls)
        state("input_datetime.bedtime", "22:15:00", "has_date" to false)
        assertEquals("a time alone has no date", View.GONE, mount("input_datetime.bedtime", """{"type":"date-set"}""").visibility)
        for (s in listOf("unknown", "unavailable")) {
            state("date.trip", s)
            assertEquals(s, false, (mount("date.trip", """{"type":"date-set"}""") as TextButtonGroup).at(0).isEnabled)
        }
    }

    /** Where Home Assistant 2026.12's page puts it, measured there: the button's top and bottom, the picker's height, the window's. */
    @Test
    fun onALargeWindowThePickerStandsBesideItsButton() {
        fun top(from: Int, height: Int, window: Int) = DatePickerDialog.popoverTop(from, from + 42, height, window, gap = 8, edge = 16)
        assertEquals("under it", 196, top(146, 527, 800))
        assertEquals("no room under it: over it", 123, top(658, 527, 800))
        assertEquals("room on neither side, more over it: from the window's top", 16, top(402, 527, 800))
        assertEquals("room on neither side, more under it", 196, top(146, 520, 600))
        assertEquals(16, top(402, 520, 600))
        assertEquals(452, top(402, 527, 1200))
    }

    @Test
    fun aDatetimeKeepsItsTimeOfDayHere() {
        val ny = ZoneId.of("America/New_York")
        // 23:30 the evening before in New York, moved to a day in summer time: 23:30 there still.
        assertEquals("2026-07-05T03:30:00.000Z", atDay("2026-01-10T04:30:00+00:00", LocalDate.of(2026, 7, 4), ny))
        // 2:30 doesn't exist the night the clocks go forward: JavaScript takes 3:30.
        assertEquals("2026-03-08T07:30:00.000Z", atDay("2026-01-10T07:30:00+00:00", LocalDate.of(2026, 3, 8), ny))
        assertNull(atDay("unknown", LocalDate.of(2026, 3, 8), ny))
    }
}
