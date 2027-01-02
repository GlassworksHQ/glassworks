/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptRunner
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A dashboard view over the screensaver (#3923), asked of the engine's page as the panel does, over a scripted Home Assistant. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land")
class IdleBlockTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private lateinit var activity: Activity
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private val host = RecordingHost()

    /** Views whose layout isn't masonry, and cards that find their own entities or are pinned. */
    private val others = """{"views": [
        {"title": "Side", "path": "side", "type": "sidebar", "cards": [{"type": "entities", "entities": ["sensor.garden"]}, {"type": "entities", "entities": ["sensor.garden"], "view_layout": {"position": "sidebar"}}]},
        {"title": "Grid", "path": "grid", "type": "custom:grid-layout", "layout": {"grid-template-columns": "50% 50%"}, "cards": [{"type": "entities", "entities": ["sensor.garden"]}, {"type": "entities", "entities": ["sensor.garden"]}]},
        {"title": "Auto", "path": "auto", "cards": [{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}]},
        {"title": "Pinned", "path": "pinned", "cards": [{"type": "entities", "entities": ["sensor.garden"]},
            {"type": "entities", "entities": ["sensor.garden"], "card_mod": {"style": "ha-card { position: fixed; right: 24px; bottom: 24px; width: 160px; }"}}]},
        {"title": "Pinned panel", "path": "pinned-panel", "type": "panel", "cards": [{"type": "entities", "entities": ["sensor.garden"], "card_mod": {"style": "ha-card { position: fixed; right: 24px; bottom: 24px; width: 160px; }"}}]},
        {"title": "Panel", "path": "panel", "type": "panel", "cards": [{"type": "entities", "entities": ["sensor.garden"]}]},
        {"title": "Panel row", "path": "panel-row", "type": "panel", "cards": [{"type": "horizontal-stack", "cards": [{"type": "entities", "entities": ["sensor.garden"]}]}]},
        {"title": "Themed", "path": "themed", "cards": [{"type": "entities", "theme": "night", "entities": ["sensor.garden"]}]},
        {"title": "Scripted", "path": "scripted", "cards": [{"type": "custom:button-card", "entity": "sensor.garden", "name": "[[[ x ]]]"}]},
        {"title": "Counted", "path": "counted", "cards": [{"type": "custom:button-card", "entity": "sensor.garden", "name": "[[[ all ]]]"}]},
        {"title": "Made up", "path": "made-up", "strategy": {"type": "original-states"}}]}"""

    /** Every view of it hidden from the panel's user. */
    private val hidden = """{"views": [{"title": "Theirs", "path": "theirs", "visible": [{"user": "someone-else"}], "cards": [{"type": "entities", "entities": ["sensor.garden"]}]}]}"""

    private val idle = """{"views": [
        {"title": "Glance", "path": "glance", "cards": [{"type": "entities", "entities": ["sensor.garden"]}]},
        {"title": "Agenda", "path": "agenda", "cards": [{"type": "calendar", "entities": ["calendar.home"], "initial_view": "listWeek"}]},
        {"title": "Web", "path": "web", "cards": [{"type": "custom:acme-card"}, {"type": "entities", "entities": ["sensor.garden"]}]},
        {"title": "Gate", "path": "gate", "cards": [{"type": "picture-entity", "entity": "camera.gate", "camera_view": "live"}]},
        {"title": "When", "path": "when", "cards": [
            {"type": "markdown", "content": "{{ states('sensor.garden') }} outside", "visibility": [{"condition": "state", "entity": "input_boolean.guests", "state": "on"}]},
            {"type": "conditional", "conditions": [{"entity": "input_boolean.guests", "state": "on"}], "card": {"type": "vertical-stack", "cards": [{"type": "markdown", "content": "{{ states('sensor.garden') }} in the garden"}]}}]},
        {"title": "Gone", "path": "gone", "cards": [{"type": "entities", "entities": ["sensor.removed", "sensor.garden"]}]}]}"""

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboardConfigs = mapOf(
            "idle" to JSONObject(idle), "admin-only" to JSONObject(idle), "hidden" to JSONObject(hidden), "others" to JSONObject(others),
            // What the page shows: it follows this one's entity, and only a block asks for the garden's.
            "wall-test" to JSONObject("""{"views": [{"title": "Living", "path": "living", "cards": [{"type": "entities", "entities": ["sensor.living"]}]}]}"""),
        )
        server.dashboards = org.json.JSONArray("""[{"url_path": "wall-test", "title": "Wall", "require_admin": false}, {"url_path": "idle", "title": "Idle", "require_admin": false},
            {"url_path": "hidden", "title": "Hidden", "require_admin": false}, {"url_path": "others", "title": "Others", "require_admin": false}, {"url_path": "admin-only", "title": "Admin", "require_admin": true}]""")
        server.initialEntities.put("camera.gate", JSONObject("""{"s": "idle", "a": {"friendly_name": "Gate", "supported_features": 2}}"""))
        server.initialEntities.put("sensor.living", JSONObject("""{"s": "21.5", "a": {"friendly_name": "Living", "unit_of_measurement": "°C"}}"""))
        server.initialEntities.put("sensor.garden", JSONObject("""{"s": "8.5", "a": {"friendly_name": "Garden", "unit_of_measurement": "°C"}}"""))
        server.initialEntities.put("input_boolean.guests", JSONObject("""{"s": "off", "a": {"friendly_name": "Guests"}}"""))
        server.initialEntities.put("calendar.home", JSONObject("""{"s": "off", "a": {"friendly_name": "Home"}}"""))
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
        engine = VitroEngine(
            fallback = RecordingEngine(), settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(FrameLayout(activity).apply { addView(page.view) })
    }

    @After
    fun tearDown() {
        page.close()
        engine.islandServer.stop()
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun ready() {
        page.load("${FakeHaServer.BASE}/wall-test/living")
        awaitCondition("ready", tick = { idle() }) { host.messages("ready").isNotEmpty() }
    }

    private class Answer { var times = 0; var view: View? = null; var problem: ViewProblem? = null; lateinit var handle: AutoCloseable }

    private fun ask(view: String?, dashboard: String? = "idle", clear: Boolean = true): Answer = Answer().also { a ->
        a.handle = page.openBlock(ViewBlock(dashboard, view, 360, clear)) { v, p -> a.times++; a.view = v; a.problem = p }!!
    }
    private fun open(view: String?, dashboard: String? = "idle", clear: Boolean = true): Answer = ask(view, dashboard, clear).also { a ->
        awaitCondition("an answer", tick = { later(50) }) { a.times > 0 }
        later(3_000)
        assertEquals("one answer", 1, a.times)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).flatMap(::drawnWords)
    private val main get() = (page.view as ViewGroup).getChildAt(0) as VitroView

    @Test
    fun theViewShowsItsCardsBesideTheDashboardAndFollowsItsEntities() {
        ready()
        val before = main.dashboard
        val a = open("glance")
        assertNull(a.problem)
        val block = a.view!!
        (page.view.parent as ViewGroup).addView(block)
        assertTrue(texts(block).toString(), texts(block).any { "8.5" in it })
        assertTrue("the page keeps its dashboard", main.dashboard === before && main.dashboardShown)
        assertTrue("and the rebuilds for a template's text sizes (#5488)", main.session!!.cardModSizes.page === main)
        main.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.garden", "9.5", mapOf("friendly_name" to "Garden", "unit_of_measurement" to "°C")))
        later(500)
        assertTrue(texts(block).toString(), texts(block).any { "9.5" in it })
        (block.parent as ViewGroup).removeView(block)
        a.handle.close()
        a.handle.close()
        assertTrue(main.session!!.cardModSizes.page === main)
        awaitCondition("its entity is let go", tick = { later(50) }) { main.store["sensor.garden"] == null }
    }

    /** On a dashboard a panel view's card fills the view (#3904). Over the photos it's as tall as what's in it, however much room there is. */
    @Test
    fun aPanelViewsCardKeepsItsOwnHeight() {
        ready()
        for (view in listOf("panel", "panel-row")) {
            val block = open(view, dashboard = "others").view!!
            block.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
            assertTrue("$view: ${block.measuredHeight}", block.measuredHeight in 1..200)
        }
    }

    /** A read Home Assistant refuses ends the block's wait at once since 2027.1, not after the 1.5 s a late one gets. */
    @Test
    fun anEntityThatCannotBeReadDoesNotHoldTheBlock() {
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", "2027.1.0")
        server.refuseEntityIds = setOf("sensor.garden")
        ready()
        val a = ask("glance")
        val from = android.os.SystemClock.uptimeMillis()
        awaitCondition("an answer", tick = { later(50) }) { a.times > 0 }
        assertNull(a.problem)
        assertTrue(a.view != null && !main.store.isMissing("sensor.garden"))
        assertTrue("it waited ${android.os.SystemClock.uptimeMillis() - from} ms", android.os.SystemClock.uptimeMillis() - from < 1_000)
        a.handle.close()
    }

    /** 2027.1's Energy settings can hold what Vitro doesn't total: the block goes when they come, as a page's view does. */
    @Test
    fun aTableThatCannotReadTheEnergySettingsLeavesWithThem() {
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", "2027.1.0")
        server.energyPrefs = januaryWithAnUnknownSource()
        server.dashboardConfigs = server.dashboardConfigs + ("energy-idle" to JSONObject("""{"views": [
            {"title": "Table", "path": "table", "cards": [{"type": "energy-sources-table"}]},
            {"title": "Use", "path": "use", "cards": [{"type": "energy-date-selection"}]}]}"""))
        server.dashboards.put(JSONObject().put("url_path", "energy-idle").put("title", "Energy").put("require_admin", false))
        ready()
        for ((view, problem) in listOf("table" to ViewProblem.NEEDS_WEB, "use" to null)) {
            val a = ask(view, dashboard = "energy-idle")
            awaitCondition("an answer", tick = { later(50) }) { a.times > 0 }
            // Its card reads the settings once it's on screen.
            a.view?.let { (page.view.parent as ViewGroup).addView(it) }
            awaitCondition("$view: ${a.problem}", tick = { later(100) }) { a.problem == problem && main.session!!.energyResources != null }
            a.view?.let { (it.parent as? ViewGroup)?.removeView(it) }
            a.handle.close()
        }
    }

    @Test
    fun theCardsGoOnWhileTheDashboardUnderThemRests() {
        ready()
        page.setCovered(true)
        val block = open("glance").view!!
        (page.view.parent as ViewGroup).addView(block)
        main.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.garden", "9.5", mapOf("friendly_name" to "Garden", "unit_of_measurement" to "°C")))
        later(500)
        assertTrue(texts(block).any { "9.5" in it })
        assertTrue(main.cover.resting)
    }

    @Test
    fun noPathIsTheFirstViewAndANumberIsThatOne() {
        ready()
        assertTrue(all(open(null).view!!).any { it is EntitiesCardView })
        assertTrue(all(open("1").view!!).any { it is CalendarCardView })
    }

    @Test
    fun whatCantShowSaysWhy() {
        ready()
        fun problem(view: String?, dashboard: String? = "idle") = open(view, dashboard).also { assertNull(it.view) }.problem
        assertEquals("not the first view in its place", ViewProblem.MISSING, problem("kitchen"))
        assertEquals(ViewProblem.MISSING, problem(null, dashboard = "missing"))
        assertEquals(ViewProblem.NEEDS_WEB, problem("web"))
        server.configFailures += "unknown_command"
        assertEquals("Home Assistant is still starting", ViewProblem.OFFLINE, problem("glance"))
    }

    /** Home Assistant answers `lovelace/config` to anyone signed in; its own page is what keeps a dashboard to administrators. */
    @Test
    fun aDashboardForAdministratorsStaysClosedToOthers() {
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        ready()
        assertEquals(ViewProblem.MISSING, open("glance", dashboard = "admin-only").problem)
        assertNotNull("the others open", open("glance").view)
    }

    @Test
    fun aViewHiddenFromTheUserIsNeverTheFirstButOpensByItsAddress() {
        ready()
        assertEquals(ViewProblem.MISSING, open(null, dashboard = "hidden").problem)
        assertNotNull(open("theirs", dashboard = "hidden").view)
    }

    @Test
    fun aCardThatFindsItsEntitiesAndAMadeUpDashboardHaveReasonsOfTheirOwn() {
        ready()
        assertEquals(ViewProblem.PICKS_ENTITIES, open("auto", dashboard = "others").problem)
        assertEquals(ViewProblem.GENERATED, open("made-up", dashboard = "others").problem)
        // Home Assistant has no config for a default dashboard nobody took over: it makes one up as it's opened.
        server.missingDashboards += "lovelace"
        assertEquals(ViewProblem.GENERATED, open(null, dashboard = null).problem)
    }

    @Test
    fun aSidebarViewAndALayoutCardViewKeepTheirLayout() {
        ready()
        fun at(view: String): List<Int> {
            val block = open(view, dashboard = "others").view!!
            block.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            block.layout(0, 0, block.measuredWidth, block.measuredHeight)
            return all(block).filterIsInstance<EntitiesCardView>().map { it.width }
        }
        val grid = at("grid")
        assertEquals(2, grid.size)
        assertTrue("side by side: $grid", grid.all { it in 100..480 })
        assertEquals("both parts", 2, at("side").size)
        assertTrue(all(open("grid", dashboard = "others").view!!).any { it is dev.glassworks.engine.vitro.cards.LayoutCardView })
    }

    /** A web card isn't for there, and the setting lets a button-card with JavaScript in until its script turns out to need one. */
    @Test
    fun aCardWhoseScriptNeedsABrowserAfterAllSaysSoAndLeavesNoEmptyBox() {
        server.resources = org.json.JSONArray("""[{"id": "1", "type": "module", "url": "/hacsfiles/button-card/button-card.js"}]""")
        var say: (() -> Unit)? = null
        ScriptCards.provider = { _, _ -> object : CardScriptRunner {
            override fun space(name: String, source: ByteArray) = Unit
            override fun changed(ids: Collection<String>) = Unit
            override fun close() = Unit
            override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
                val all = "all" in args().decodeToString()
                // Nothing for a browser's, or a count of every state there is, which a view there never has.
                say = { answered(if (all) CardScriptAnswer("""[{"v":"1 on"}]""", listOf(CardScriptAnswer.EVERY)) else CardScriptAnswer(null, emptyList())) }
                return object : CardScriptUnit { override fun pause(paused: Boolean) = Unit; override fun end() = Unit }
            }
        } }
        ScriptCards.start(EngineSettings(listOf("192.0.2.10"), 1f, false, cardScripts = true))
        try {
            ready()
            for (view in listOf("scripted", "counted")) {
                say = null
                val a = open(view, "others")
                assertNotNull("it's there until then", a.view)
                activity.addContentView(a.view, ViewGroup.LayoutParams(400, 400)) // a card starts its scripts on a screen
                awaitCondition("$view asks", tick = { later(20) }) { say != null }
                say!!()
                awaitCondition("$view goes", tick = { later(50) }) { a.times > 1 }
                assertNull(a.view)
                assertEquals(ViewProblem.NEEDS_WEB, a.problem)
                a.handle.close()
            }
        } finally {
            ScriptCards.reset()
        }
    }

    @Test
    fun aPinnedCardIsLeftOut() {
        ready()
        assertEquals(1, all(open("pinned", dashboard = "others").view!!).count { it is EntitiesCardView })
        assertEquals("in a panel view too", 0, all(open("pinned-panel", dashboard = "others").view!!).count { it is EntitiesCardView })
    }

    /** The second line behind the frame's: a card that acts anyway reaches nothing. */
    @Test
    fun whatACardAsksForThereGoesNowhere() {
        ready()
        val card = all(open("glance").view!!).filterIsInstance<CardSurface>().first()
        val ctx = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.ui.VitroCardContext>(card, "ctx")
        val answers = ArrayList<Boolean>()
        val at = main.currentViewIndex
        ctx.callService("light", "turn_on", null, null)
        ctx.callServiceThen("light", "turn_on", null, null) { answers += it }
        ctx.callServiceWithOutcome("light", "turn_on", null, null) { answers += it == dev.glassworks.engine.vitro.data.ServiceCallOutcome.ACCEPTED }
        ctx.navigate("/idle/web")
        ctx.navigateReplace("/idle/web")
        ctx.openMoreInfo("sensor.garden")
        ctx.replaceMoreInfo("sensor.garden")
        ctx.performAction(dev.glassworks.engine.vitro.model.ActionConfig("toggle"), "light.desk")
        val details = dev.glassworks.engine.vitro.cards.LogbookDetails(ctx)
        details.show(dev.glassworks.engine.vitro.cards.LogbookEntry("light.desk", "Desk", null, "on", 1_794_499_680.0), dev.glassworks.engine.vitro.cards.HaLogbook.Users.NONE)
        later(1_000)
        assertEquals(emptyList<JSONObject>(), server.callsSent(main) { later(20) })
        assertEquals("told it didn't happen", listOf(false, false), answers)
        assertNull(main.openSheet)
        assertNull("no window of its own", details.shown)
        assertEquals(at, main.currentViewIndex)
    }

    @Test
    fun aLiveCameraIsAStillThere() {
        ready()
        val card = all(open("gate").view!!).single { it is dev.glassworks.engine.vitro.cards.PictureCardView }
        assertFalse(org.robolectric.util.ReflectionHelpers.getField<Boolean>(card, "stream"))
    }

    /** As on the page (#3834): a card its conditions hide has no subscription in Home Assistant, there all night. */
    @Test
    fun aCardItsConditionsHideAsksForNothingThereEither() {
        ready()
        fun asked() = server.commands("render_template").size
        fun ended() = server.commands("unsubscribe_events").size
        fun guests(on: Boolean) {
            main.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("input_boolean.guests", if (on) "on" else "off", mapOf("friendly_name" to "Guests")))
            later(500)
        }
        val a = open("when")
        (page.view.parent as ViewGroup).addView(a.view!!)
        later(3_000)
        assertEquals("hidden", 0, asked())
        guests(on = true)
        awaitCondition("both ask as they show", tick = { later(50) }) { asked() == 2 }
        val before = ended()
        guests(on = false)
        later(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS + 500)
        awaitCondition("both end once they're hidden", tick = { later(50) }) { ended() == before + 2 }
        // Closed, its conditions are let go: nothing asks any more, whatever they'd say.
        a.handle.close()
        (a.view!!.parent as ViewGroup).removeView(a.view)
        guests(on = true)
        later(3_000)
        assertEquals("closed", 2, asked())
    }

    @Test
    fun aPageThatIsntSignedInYetIsOffline() {
        assertEquals(ViewProblem.OFFLINE, open("glance").problem)
    }

    @Test
    fun anEntityHomeAssistantDoesntHaveHoldsNothingUp() {
        ready()
        assertTrue(texts(open("gone").view!!).any { "8.5" in it })
    }

    @Test
    fun closedBeforeTheAnswerNothingComes() {
        ready()
        val before = server.commands("lovelace/config").size
        server.holdTypes += "lovelace/config"
        val a = ask("glance")
        awaitCondition("it's asked", tick = { later(50) }) { server.commands("lovelace/config").size > before }
        a.handle.close()
        server.release("lovelace/config")
        assertNotNull("a later one is answered, so the first has been", open("glance").view)
        assertEquals(0, a.times)
    }

    @Test
    fun clearCardsHaveNoSurfaceAndTheOthersKeepTheirs() {
        ready()
        fun surface(a: Answer) = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.ui.VitroCardContext>(
            all(a.view!!).filterIsInstance<CardSurface>().first(), "ctx").theme.cardBackgroundColor
        assertEquals(Color.TRANSPARENT, surface(open("glance")))
        assertFalse(surface(open("glance", clear = false)) == Color.TRANSPARENT)
        assertEquals("a card with a theme of its own", Color.TRANSPARENT, surface(open("themed", dashboard = "others")))
        assertFalse(surface(open("themed", dashboard = "others", clear = false)) == Color.TRANSPARENT)
    }

    /** Read from across a room, on whatever photo comes: the brightest one there is. */
    @Test
    fun theTextReadsOnAWhitePhoto() {
        ready()
        val theme = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.ui.VitroCardContext>(
            all(open("glance").view!!).filterIsInstance<CardSurface>().first(), "ctx").theme
        val shade = Color.valueOf(dev.glassworks.engine.vitro.ui.IdleBlockFrame.SHADE)
        assertEquals("black, over white", 0f, shade.red() + shade.green() + shade.blue(), 0f)
        val behind = Color.rgb(1f - shade.alpha(), 1f - shade.alpha(), 1f - shade.alpha())
        for (text in listOf(theme.primaryTextColor, theme.secondaryTextColor)) {
            val contrast = (Color.luminance(text) + 0.05f) / (Color.luminance(behind) + 0.05f) // WCAG's
            assertTrue("%08x has %.1f to 1".format(text, contrast), contrast >= 4.5)
        }
    }

    /** Nobody can press them there. */
    @Test
    fun theCalendarHasItsTitleAndNoButtons() {
        ready()
        val calendar = all(open("agenda").view!!).single { it is CalendarCardView }
        val header = all(calendar).single { it.javaClass.simpleName == "CalendarHeader" } as ViewGroup
        assertEquals(1, header.childCount)
        calendar.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertTrue(header.getChildAt(0).measuredHeight in 1..header.measuredHeight)
        // As tall as its events, of which there are none here: not Home Assistant's 400 px.
        assertTrue("${calendar.measuredHeight}", calendar.measuredHeight < 400 * activity.resources.displayMetrics.density)
    }

    /** What waits for another number asks whether a sheet is open over the page, which the block must not answer for it. */
    @Test
    fun theDashboardsOpenSheetIsStillThePages() {
        ready()
        val a = open("glance")
        assertNotNull(a.view)
        val session = main.session!!
        assertFalse(session.stateDraws.sheetOpen())
        main.openMoreInfo(main.store.all().keys.first())
        idle()
        assertTrue(session.stateDraws.sheetOpen())
        a.handle.close()
        assertTrue(session.stateDraws.sheetOpen())
    }
}
