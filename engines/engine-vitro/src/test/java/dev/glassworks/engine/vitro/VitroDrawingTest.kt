/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.util.Log
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.configRoute
import android.view.ViewGroup
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What Vitro tells Settings → Labs about the page ([VitroEngine.drawing]): the view on screen with its islands and why,
 * HA's frontend and why when Vitro leaves the page to it, each view of the dashboard, and nothing while Vitro is off.
 * Over a scripted Home Assistant ([FakeHaServer]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroDrawingTest {
    /** Its clients never go to the network for HA's frontend files or web fonts ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val pendingImagesBefore = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        IslandFrontend.clear()
    }

    @After fun tearDown() {
        try {
            awaitImageLoads(pendingImagesBefore)
        } finally {
            IslandFrontend.clear()
            engines.forEach { runCatching { it.islandServer.stop() } }
            opened.forEach { page ->
                runCatching {
                    val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                    (f.get(page) as? HaDashboardClient)?.close()
                }
            }
            server.shutdown()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun engine(enabled: Boolean = true) = VitroEngine(
        fallback = fallback, settings = { settings }, enabled = { enabled },
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
    ).also { engines += it }

    private fun open(engine: VitroEngine): Page = engine.open(activity, host, Color.BLACK).also {
        opened += it
        activity.setContentView(it.view)
        idle()
    }

    private fun ready(page: Page, url: String) {
        val before = host.messages("ready").size
        page.load(url)
        awaitMain("ready") { host.messages("ready").size > before }
    }

    private fun views(vararg views: String) = JSONObject("""{"views": [${views.joinToString(",")}]}""")

    private val living = """{"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
    private val wall = """{"title": "Wall", "path": "wall", "cards": [
        {"type": "tile", "entity": "light.lounge_lamp"},
        {"type": "custom:acme-wall-card"},
        {"type": "vertical-stack", "cards": [{"type": "custom:acme-clock-card"}]}]}"""
    private val map = """{"title": "Map", "path": "map", "cards": [{"type": "map", "entities": ["light.lounge_lamp"]}]}"""
    private val web = """{"title": "Web", "path": "web", "type": "panel", "cards": [{"type": "iframe", "url": "https://example.com/"}]}"""

    @Test fun nothingWhileVitroIsOff() {
        val engine = engine(enabled = false)
        assertNull("before the first page: the engine isn't Vitro yet", engine.drawing())
        open(engine).load("$base/wall-test/living")
        idle()
        assertNull("the browser draws the dashboard: Labs shows nothing of Vitro's", engine.drawing())
    }

    @Test fun nothingOnScreenUntilTheFirstViewIsBuilt() {
        val engine = engine()
        open(engine)
        val d = need(engine.drawing())
        assertNull(d.shown)
        assertTrue(d.views.isEmpty())
    }

    @Test fun theViewOnScreenCountsItsIslandsWithWhereAndWhy() {
        server.dashboardConfig = views(living, wall)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        val first = need(engine.drawing()?.shown)
        assertEquals("Living", first.name)
        assertNull(first.frontend)
        assertTrue("a tile is native", first.islands.isEmpty())

        ready(page, "$base/wall-test/wall")
        val d = need(engine.drawing())
        val shown = need(d.shown)
        assertEquals("Wall", shown.name)
        assertNull(shown.frontend)
        // Each island is one card, with its place and type; the native tile isn't one.
        assertEquals(
            listOf("wall › card 2 (custom:acme-wall-card)", "wall › card 3 (vertical-stack) › card 1 (custom:acme-clock-card)"),
            shown.islands.map { it.where },
        )
        assertTrue(shown.islands.toString(), shown.islands.all { it.why.isNotBlank() })
        // The same count the build logs (`islands=` is its routed tier count).
        assertEquals(2, shown.islands.size)
        // Each view of the dashboard, the one on screen as it was built.
        assertEquals(listOf("Living", "Wall"), d.views.map { it.name })
        assertSame(shown, d.views[1])
        assertTrue(d.views[0].islands.isEmpty())
    }

    @Test fun eachViewIsListedFromItsConfigBeforeItOpens() {
        server.dashboardConfig = views(living, wall, map, web)
        val engine = engine()
        ready(open(engine), "$base/wall-test/living")
        val v = engine.drawing()!!.views
        assertEquals(listOf("Living", "Wall", "Map", "Web"), v.map { it.name })
        assertEquals(2, v[1].islands.size)
        // The map card sends its whole view to HA's frontend: no islands are counted for it.
        assertEquals("Labs shows the reason without Markdown", "the built-in map card", v[2].frontend)
        assertTrue(v[2].islands.isEmpty())
        // An iframe card is drawn natively, but its page takes an island of its own.
        assertNull(v[3].frontend)
        assertEquals(listOf(CompatChecker.IFRAME_ISLAND.replace("`", "")), v[3].islands.map { it.why })
    }

    @Test fun aViewLeftToHomeAssistantsFrontendSaysWhyAndCountsNoIslands() {
        server.dashboardConfig = views(living, map)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        page.load("$base/wall-test/map")
        idle()
        val d = engine.drawing()!!
        val shown = need(d.shown)
        assertEquals("Map", shown.name)
        assertEquals("the built-in map card", shown.frontend)
        assertTrue(shown.islands.isEmpty())
        assertSame("the view list shows it in its place", shown, d.views[1])

        // Back to a view Vitro draws: native again.
        ready(page, "$base/wall-test/living")
        assertEquals("Living", engine.drawing()!!.shown!!.name)
        assertNull(engine.drawing()!!.shown!!.frontend)
    }

    @Test fun aPageThatIsNotADashboardIsHomeAssistantsWithNoViews() {
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        page.load("$base/config/devices/dashboard")
        idle()
        val d = engine.drawing()!!
        assertEquals(VitroDrawing.NOT_A_DASHBOARD_PAGE, d.shown)
        assertTrue(d.views.isEmpty())
    }

    @Test fun overviewWithNoConfigIsTheHomePanelDrawnByVitro() {
        // Overview with no config and no `lovelace` dashboard: HA's frontend sends it to its Home panel, which Vitro
        // draws (#1855: it was HA's page, "a dashboard Home Assistant has no saved config for").
        server.missingDashboards = setOf("lovelace")
        val engine = engine()
        val page = open(engine)
        page.load("$base/lovelace")
        awaitMain("the Home panel's overview") { engine.drawing()?.shown != null }
        val shown = engine.drawing()!!.shown!!
        assertNull("drawn natively: ${shown.frontend}", shown.frontend)
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(engine.drawing()!!.views.isNotEmpty())
    }

    @Test fun aStrategyDashboardIsHomeAssistantsWhole() {
        // A strategy Vitro doesn't generate (it generates `original-states` itself).
        server.dashboardConfig = JSONObject("""{"strategy": {"type": "areas"}}""")
        val engine = engine()
        open(engine).load("$base/wall-test")
        awaitMain("fallback") { engine.drawing()?.shown != null }
        val shown = engine.drawing()!!.shown!!
        assertEquals(VitroDrawing.THIS_DASHBOARD, shown.name)
        org.junit.Assert.assertNotNull(shown.frontend)
        assertTrue(shown.islands.isEmpty())
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** The host the page's own fallback reports to (islands open theirs transparent). */
    private fun frontendHost() = fallback.opens.single { it.background == Color.BLACK }.host

    @Test fun whenHomeAssistantsFrontendMovesOnLabsFollowsIt() {
        server.dashboardConfig = views(living, map)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        page.load("$base/wall-test/map")
        idle()
        assertEquals("Map", engine.drawing()!!.shown!!.name)
        // A dialog over the same view: what Labs says stays.
        frontendHost().onLocationChange("$base/wall-test/map?more-info-entity-id=light.lounge_lamp")
        assertEquals("Map", engine.drawing()!!.shown!!.name)
        // Into HA's settings, which never hand the page back to Vitro.
        frontendHost().onLocationChange("$base/config/areas/dashboard")
        idle()
        val d = engine.drawing()!!
        assertEquals(VitroDrawing.NOT_A_DASHBOARD_PAGE, d.shown)
        assertTrue(d.views.isEmpty())
        // Back to the map view, still HA's.
        frontendHost().onLocationChange("$base/wall-test/map")
        idle()
        assertEquals("Map", engine.drawing()!!.shown!!.name)
        assertEquals(2, engine.drawing()!!.views.size)
    }

    @Test fun eachViewCountsWhatIslandsLearnedThisSession() {
        val kitchen = """{"title": "Kitchen", "path": "kitchen", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        server.dashboardConfig = views(living, wall, kitchen)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        assertNull(engine.drawing()!!.views[1].frontend)
        // An island found the wall card drawing with HA's own elements: its view goes to HA's frontend from now on.
        IslandFrontend.recordReason(vitroView(page).resourcesList, "custom:acme-wall-card", "it draws with `ha-big-number`")
        ready(page, "$base/wall-test/kitchen")
        val wallNow = engine.drawing()!!.views[1]
        org.junit.Assert.assertNotNull(wallNow.frontend)
        assertTrue(wallNow.islands.isEmpty())
    }

    @Test fun aViewWithAnSvgPictureVitroCantDrawGoesToHomeAssistantsFrontend() {
        // #1804: the picture loaded, and its SVG uses what AndroidSVG doesn't draw: its view goes to HA's frontend, the
        // other views stay Vitro's.
        val plan = """{"title": "Plan", "path": "plan", "cards": [{"type": "picture", "image": "/local/plan.svg"}]}"""
        val kitchen = """{"title": "Kitchen", "path": "kitchen", "cards": [{"type": "picture", "image": "/local/other.svg"}]}"""
        server.dashboardConfig = views(living, plan, kitchen)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        try {
            assertNull(engine.drawing()!!.views[1].frontend)
            dev.glassworks.engine.vitro.ui.SvgFallback.record("$base/local/plan.svg", "a filter")
            ready(page, "$base/wall-test/kitchen")
            val why = engine.drawing()!!.views[1].frontend
            assertTrue("$why", why?.contains("is an SVG with a filter") == true)
            assertNull("another picture's view stays", engine.drawing()!!.views[2].frontend)
        } finally {
            dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        }
    }

    @Test fun aRefusedInlineDrawingSendsOnlyViewsThatUseItToHa() {
        val uri = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 10 10'%3E%3Crect width='10' height='10'/%3E%3C/svg%3E"
        val plan = """{"title":"Plan","path":"plan","cards":[{"type":"picture","image":"$uri"}]}"""
        val backdrop = """{"title":"Wall","path":"wall","background":{"image":"$uri"},"cards":[]}"""
        server.dashboardConfig = views(living, plan, backdrop)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/plan")
        try {
            assertNull(engine.drawing()!!.views[1].frontend)
            assertNull(engine.drawing()!!.views[2].frontend)
            val key = dev.glassworks.engine.vitro.ui.SvgFallback.inlineKey(uri)
            dev.glassworks.engine.vitro.ui.SvgFallback.record(key, "a slow draw")
            vitroView(page).session!!.svgNeedsFrontend(key, "a slow draw")
            awaitMain("the plan went to HA's frontend") { engine.drawing()?.shown?.frontend != null }
            val views = engine.drawing()!!.views
            assertNull(views[0].frontend)
            assertTrue(views[1].frontend.orEmpty().contains("a slow draw"))
            assertTrue(views[2].frontend.orEmpty().contains("a slow draw"))
            assertTrue(views.none { it.frontend.orEmpty().contains("data:") })
        } finally {
            dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        }
    }

    @Test fun theEnginesSvgHookSendsTheViewOnScreenToHomeAssistantsFrontend() {
        // The loader's report goes through the engine's session (VitroEngine's svgNeedsFrontend), which leaves the view
        // on screen at once: no other view is opened to get there.
        val plan = """{"title": "Plan", "path": "plan", "cards": [{"type": "picture", "image": "/local/plan.svg?token=s3cr3t"}]}"""
        server.dashboardConfig = views(living, plan)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/plan")
        try {
            assertNull(engine.drawing()!!.shown!!.frontend)
            ShadowLog.clear()
            dev.glassworks.engine.vitro.ui.SvgFallback.record("$base/local/plan.svg?token=s3cr3t", "a filter")
            // Neither the credentials nor the configured picture path belong in logcat.
            vitroView(page).session!!.svgNeedsFrontend("http://u:s3cr3t@192.0.2.10:8123/local/plan.svg?token=s3cr3t", "a filter")
            awaitMain("the view on screen went to HA's frontend") { engine.drawing()?.shown?.frontend != null }
            assertTrue(engine.drawing()!!.shown!!.frontend!!.contains("is an SVG with a filter"))
            val logged = ShadowLog.getLogs().map { it.msg }
            assertTrue(logged.toString(), logged.any { "SVG picture" in it } &&
                logged.none { "plan.svg" in it || "s3cr3t" in it || "wall-test" in it })
        } finally {
            dev.glassworks.engine.vitro.ui.SvgFallback.clear()
        }
    }

    private fun plan(): List<String> {
        // Queue behind the diagnostic so that absence and duplicate counts are deterministic too.
        CompatWarmup.afterWarmup {}.get(10, TimeUnit.SECONDS)
        return ShadowLog.getLogsForTag(VitroView.TAG).map { it.msg }.filter { it.startsWith("Config view ") }
    }

    @Test fun debugPlanIncludesUnopenedViewsAndTheFirstBlockerWithoutPrivateValues() {
        ShadowLog.setLoggable(VitroView.TAG, Log.DEBUG)
        val hidden = """{"visible":false,"title":"Private","path":"private","type":"sections","sections":[
            {"type":"grid","cards":[{"type":"tile","entity":"light.secret"}]},
            {"type":"grid","cards":[{"type":"tile","entity":"light.secret"},
              {"type":"vertical-stack","cards":[{"type":"map"}]},{"type":"unknown"}]}]}"""
        val detail = """{"subview":true,"title":"Detail","cards":[{"type":"entities",
            "entities":[{"type":"custom:private-row","entity":"light.secret"}]}]}"""
        server.dashboardConfig = views(living, wall, hidden, detail, map)
        val engine = engine()
        ready(open(engine), "$base/wall-test/living")
        assertEquals(
            listOf(
                "Config view 1 native islands=0",
                "Config view 2 native islands=2",
                "Config view 3 frontend rule=unsupported-card section 2 › card 2 type=unknown",
                "Config view 4 subview frontend rule=card-options card 1 type=entities",
                "Config view 5 frontend rule=unsupported-card card 1 type=unknown",
            ),
            plan(),
        )
        val listed = engine.drawing()!!.views
        assertEquals(listOf("Living", "Wall", "Private", "Detail", "Map"), listed.map { it.name })
        assertTrue("the unopened hidden view is marked and explains its fallback", listed[2].hidden && !listed[2].frontend.isNullOrBlank())
        assertTrue("the unopened subview is marked and explains its fallback", listed[3].subview && !listed[3].frontend.isNullOrBlank())
    }

    @Test fun debugPlanRunsOnlyWhenEnabledAndOnlyOncePerConfigAndResourceChange() {
        val bubble = """{"cards":[{"type":"custom:bubble-card","card_type":"climate","entity":"climate.hall"}]}"""
        server.dashboardConfig = views(living, bubble)
        ShadowLog.setLoggable(VitroView.TAG, Log.INFO)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        assertEquals(emptyList<String>(), plan())
        ShadowLog.setLoggable(VitroView.TAG, Log.DEBUG)
        val view = vitroView(page)
        view.resourcesList = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module"))
        val initial = listOf("Config view 1 native islands=0", "Config view 2 native islands=1")
        assertEquals(initial, plan())
        view.navigateToView("living")
        view.resourcesList = view.resourcesList.toList()
        assertEquals(initial, plan())
        view.resourcesList = emptyList()
        assertEquals(initial + listOf(initial.first(), "Config view 2 frontend rule=bubble-resource card 1 type=custom:bubble-card"), plan())
    }

    private fun expectQueuedPlanCancelled(cancel: (Page, VitroView) -> Unit) {
        ShadowLog.setLoggable(VitroView.TAG, Log.INFO)
        server.dashboardConfig = views(living)
        val page = open(engine())
        ready(page, "$base/wall-test/living")
        val view = vitroView(page)
        val release = CountDownLatch(1)
        CompatWarmup.afterWarmup { check(release.await(10, TimeUnit.SECONDS)) }
        try {
            ShadowLog.setLoggable(VitroView.TAG, Log.DEBUG)
            view.resourcesList = listOf(LovelaceResource("/local/example.js", "module"))
            cancel(page, view)
        } finally {
            release.countDown()
        }
        assertEquals(emptyList<String>(), plan())
    }

    @Test fun debugPlanStopsWhenThePageCancelsPendingBuilds() = expectQueuedPlanCancelled { _, view ->
        view.cancelPendingBuilds()
    }

    @Test fun debugPlanStopsWhenTheViewDetaches() = expectQueuedPlanCancelled { _, view ->
        (view.parent as ViewGroup).removeView(view)
    }

    @Test fun debugPlanStopsWhenResourcesAreDiscarded() = expectQueuedPlanCancelled { _, view ->
        view.awaitFreshResources()
    }

    @Test fun debugPlanStopsWhenAnotherDashboardIsRequested() = expectQueuedPlanCancelled { page, _ ->
        page.load("$base/wall-other/living")
    }

    @Test fun debugPlanDistinguishesIframeOptionsFromHomeAssistantPages() {
        fun route(card: String) = configRoute(
            LovelaceParser.parseView(0, JSONObject("""{"cards":[$card]}""")),
            IslandScripts.ANY, 3, "https://homeassistant.local",
        )
        assertEquals("frontend rule=card-options card 1 type=iframe",
            route("""{"type":"iframe","url":"https://example.org/","hide_background":"false"}"""))
        assertEquals("frontend rule=ha-iframe card 1 type=iframe", route("""{"type":"iframe","url":"/local/page"}"""))
    }

    @Test fun debugPlanUsesExplicitAutoEntitiesRowsWithABlankCardParam() {
        fun route(inner: String, outer: String): String {
            val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[{
                "type":"custom:auto-entities","card_param":null,"entities":[$outer],
                "card":{"type":"entities","entities":[$inner]},"filter":{"include":[{"domain":"light"}]}
            }]}"""))
            return configRoute(view, IslandScripts.ANY, 3, "https://homeassistant.local")
        }
        val light = "\"light.porch\""
        val banner = """{"type":"custom:banner-row","view":"tv"}"""
        // The explicit card's own rows decide: a custom row
        // sends it to the frontend, the filter's light doesn't, and the other way round it stays native.
        assertEquals("frontend rule=card-options card 1 type=entities", route(banner, light))
        assertEquals("native islands=0", route(light, banner))
    }

    @Test fun debugPlanHandlesOriginAndBudgetAndNeverPrintsArbitraryConfig() {
        fun route(raw: String, budget: Int = 3) =
            configRoute(LovelaceParser.parseView(0, JSONObject(raw)), IslandScripts.ANY, budget, "https://homeassistant.local")
        assertEquals("frontend rule=ha-iframe card 1 type=iframe",
            route("""{"cards":[{"type":"iframe","url":"https://homeassistant.local/hidden"}]}"""))
        assertEquals("frontend rule=island-budget card 2 type=custom:other",
            route("""{"cards":[{"type":"custom:first"},{"type":"custom:john-smith-192-0-2-7"}]}""", budget = 1))
        assertEquals("frontend rule=island-budget card 1 type=custom:bubble-card",
            route("""{"cards":[{"type":"custom:bubble-card","card_type":"climate"}]}""", budget = 0))
        assertEquals("a card HA has and Vitro doesn't", "frontend rule=unsupported-card card 1 type=unknown", route("""{"cards":[{"type":"map"}]}"""))
        assertEquals("one HA doesn't have is an error card, and no island: it takes nothing of the budget",
            "native islands=0", route("""{"cards":[{"type":"named-room"}]}""", budget = 0))
        assertEquals("frontend rule=view-config", route("""{"type":"private-view"}"""))
        assertEquals("native islands=0", route("""{"cards":[{"type":"light.private"}]}"""))
    }

    @Test fun labsPlansSubviewsButKeepsViewsHiddenFromThisUserOffTheListUntilShown() {
        val secret = """{"title": "Secret", "path": "secret", "visible": [{"user": "another-user"}], "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        val sub = """{"title": "Detail", "path": "detail", "subview": true, "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        val restricted = """{"title":"Restricted","subview":true,"visible":[{"user":"another-user"}],"cards":[]}"""
        server.dashboardConfig = views(living, secret, sub, restricted)
        val engine = engine()
        val page = open(engine)
        ready(page, "$base/wall-test/living")
        val initial = engine.drawing()!!.views
        assertEquals(listOf("Living", "Detail"), initial.map { it.name })
        assertEquals(listOf(false to false, true to false), initial.map { it.subview to it.hidden })
        ready(page, "$base/wall-test/detail")
        val detail = engine.drawing()!!
        assertEquals(listOf("Living", "Detail"), detail.views.map { it.name })
        assertSame(detail.shown, detail.views[1])
        assertTrue(detail.views[1].subview && !detail.views[1].hidden)
        ready(page, "$base/wall-test/secret")
        val shown = engine.drawing()!!
        assertEquals(listOf("Living", "Secret", "Detail"), shown.views.map { it.name })
        assertSame(shown.shown, shown.views[1])
        assertTrue("a view hidden from this user gets the hidden mark while on screen", !shown.views[1].subview && shown.views[1].hidden)
    }

    @Test fun labsListsVisibleFalseViewsBeforeTheyOpen() {
        val hidden = """{"title": "Maintenance", "path": "maintenance", "visible": false, "cards": [{"type": "map", "entities": ["light.lounge_lamp"]}]}"""
        val sub = """{"title": "Detail", "path": "detail", "subview": true, "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        val both = """{"title": "Debug", "path": "debug", "subview": true, "visible": false, "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        server.dashboardConfig = views(living, sub, hidden, both)
        val engine = engine()
        ready(open(engine), "$base/wall-test/living")
        val listed = engine.drawing()!!.views
        assertEquals(listOf("Living", "Detail", "Maintenance", "Debug"), listed.map { it.name })
        assertEquals(
            listOf(false to false, true to false, false to true, true to true),
            listed.map { it.subview to it.hidden },
        )
        assertEquals("the built-in map card", listed[2].frontend)
    }

    /** [value], failing the test when it's null. */
    private fun <T> need(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return value!!
    }
}
