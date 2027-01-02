/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.clarity.ClarityHttp
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Vitro as a Glassworks [dev.glassworks.engine.Engine]: when it is off it is the fallback engine, and when it is
 * on it draws Lovelace itself over a scripted HA ([FakeHaServer]) and opens the fallback only for pages that
 * are not dashboards. Also the Tier 3 island's HTML.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroEngineTest {
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()

    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()


    private val base = FakeHaServer.BASE
    /** What the panel is set to: a test that moves it to another Home Assistant replaces it. */
    private var settings = EngineSettings(
        secureHosts = listOf("192.0.2.10"),
        zoom = 1f,
        remoteDebugging = false,
        dashboard = "$base/wall-test/living",
    )

    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private val opened = ArrayList<Page>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    /** Every engine a test made: their island servers (real loopback listeners) stop in [tearDown]. */
    private val engines = ArrayList<VitroEngine>()

    @After
    fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        // Stop the page's reader thread, then hang up on it, so nothing keeps reconnecting after the test.
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client")
                f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun vitro(
        fb: RecordingEngine = fallback,
        enabled: (Context) -> Boolean = { true },
        onSettings: () -> Unit = {},
        testDashboard: (Context) -> String? = { null },
    ) = VitroEngine(
        fallback = fb,
        settings = { onSettings(); settings },
        enabled = enabled,
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
        socketFactory = server::connect,
        testDashboard = testDashboard,
    ).also { engines += it }

    private fun checkStreamClosed(end: (Page) -> Unit) {
        SilentMedia().use { media ->
            settings = settings.copy(dashboard = media.origin + "/wall-test/living")
            val engine = vitro()
            val page = openPage(engine)
            media.start(engine.islandServer)
            end(page)
            media.assertClosed()
        }
    }

    @Test fun signingOutClosesThePagesSilentStream() = checkStreamClosed { it.onSignedOut() }
    @Test fun closingPageClosesItsSilentStream() = checkStreamClosed { it.close() }

    private fun openPage(engine: VitroEngine): Page =
        engine.open(activity, host, Color.BLACK).also { opened += it; idle() }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** A page showing the test dashboard's first view, ready. */
    private fun readyPage(engine: VitroEngine = vitro()): Page {
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        return page
    }

    /** The engine's own listener ([VitroPageCallbacks]): the days and times on the page are the new zone's, and a closed page hears nothing. */
    @Test fun theDevicesNewTimeZoneBuildsTheOpenPageAgain() {
        try {
            HaLocale.deviceZoneChanged("UTC")
            val page = readyPage()
            val view = vitroView(page)
            val before = view.localeRebuilds
            HaLocale.deviceZoneChanged("Asia/Tokyo")
            idle()
            assertEquals(before + 1, view.localeRebuilds)
            val listeners = HaLocale.listenerCount
            page.close()
            assertEquals(listeners - 1, HaLocale.listenerCount)
        } finally {
            HaLocale.deviceZoneChanged(null)
        }
    }

    /** Its OK would act over whatever is there next. At once: the dashboard before stays on screen until the next one's config is here. */
    @Test fun anotherPageOrASleepUnderBlackCancelsAnOpenConfirmation() {
        val page = readyPage()
        val ctx = testContext(activity, session = testSession())
        val ways = mapOf<String, () -> Unit>(
            "another dashboard" to { page.load("$base/clarity-ref/typical") },
            "a page of HA's" to { page.load("$base/config/areas") },
            "asleep under black" to { host.portMessages.clear(); page.load("$base/wall-test/living"); awaitMain("back") { host.messages("ready").isNotEmpty() }; page.setDark(true) },
        )
        for ((how, away) in ways) {
            val did = ArrayList<String>()
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.forget()
            if (how == "asleep under black") away().also { page.setDark(false); idle() }
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.ask(
                ctx, dev.glassworks.engine.vitro.cards.HaConfirmDialog.Words("Sure?", "Unlock?", "Cancel", "OK"), onConfirm = { did += "confirmed" }, onDismiss = { did += "cancelled" },
            )
            idle()
            val dialog = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown!!
            val ok = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastView!!.confirmButton
            assertTrue("$how: open", dialog.isShowing)
            if (how == "asleep under black") page.setDark(true) else away()
            assertFalse("$how: closed", dialog.isShowing)
            ok.performClick(); idle()
            assertEquals(how, listOf("cancelled"), did)
            if (how == "another dashboard") awaitMain("it's there") { server.commands("lovelace/config").size == 2 && host.messages("ready").size == 2 }
        }
    }

    /** The panel can sleep under black with its photos up, and either can go first. */
    @Test fun aCamerasSoundWaitsUnderThePhotosAndUnderTheBlack() {
        val page = openPage(vitro())
        val talk = page.javaClass.getDeclaredField("cameraTalk").apply { isAccessible = true }.get(page) as dev.glassworks.engine.vitro.camera.CameraTalkPage
        fun after(what: () -> Unit): Boolean { what(); idle(); return talk.quiet }
        assertFalse("on screen", talk.quiet)
        assertTrue("the photos", after { page.setCovered(true) })
        assertTrue("and the black", after { page.setDark(true) })
        assertTrue("the black alone", after { page.setCovered(false) })
        assertFalse("awake", after { page.setDark(false) })
        assertTrue("the black first", after { page.setDark(true) })
        assertTrue("then the photos", after { page.setCovered(true) })
        assertTrue("the photos alone", after { page.setDark(false) })
        assertFalse("neither", after { page.setCovered(false) })
    }

    /** The old dashboard can still be tapped until the next one's config is here, and a page can go while the panel sleeps. */
    @Test fun aWindowOpenedWhileTheNextDashboardLoadsGoesWithTheOldOneAndNoneOutlivesThePage() {
        val page = readyPage()
        val ctx = testContext(activity, session = testSession())
        fun date(): android.app.Dialog {
            assertTrue(dev.glassworks.engine.vitro.cards.DatePickerDialog(ctx, null, {}).show())
            return org.robolectric.shadows.ShadowDialog.getLatestDialog()
        }
        page.load("$base/clarity-ref/typical")
        val gap = date()
        assertTrue("on the old dashboard, still there", gap.isShowing)
        awaitMain("the next one") { host.messages("ready").size == 2 }
        assertFalse("not over the next", gap.isShowing)
        val last = date()
        page.setDark(true)
        page.close(); idle()
        assertTrue("dismissed with the page, hidden as it was", shadowOf(last).hasBeenDismissed())
    }

    /** [dev.glassworks.engine.vitro.ui.OpenWindows.page] takes the newest for the page on screen: so no older one may be left. */
    @Test fun aNewPageEndsTheOneBeforeAndOpensWindowsOfItsOwn() {
        val engine = vitro()
        val before = vitroView(readyPage(engine))
        assertNotNull(before.session)
        host.portMessages.clear()
        val now = readyPage(engine)
        assertNull("the one before has ended", before.session)
        assertTrue(vitroView(now) !== before && vitroView(now).session != null)
        assertTrue(dev.glassworks.engine.vitro.cards.DatePickerDialog(testContext(activity, session = testSession()), null, {}).show())
        assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
    }

    @Test fun theScreensaverOverThePageRestsTheDashboardAndLeavesThePageInUse() {
        val page = readyPage()
        val view = vitroView(page)
        page.setCovered(true)
        assertTrue(view.cover.resting)
        assertTrue("the dashboard is still the page's", view.dashboardShown && view.activityShown && view.visibility == View.VISIBLE)
        page.setCovered(false)
        assertFalse(view.cover.resting)
    }

    private enum class TalkStage { PERMISSION, GRANT, ON }

    @Test fun blackoutStopsTheRecorderBeforeReleasingAssistAndWakeDoesNotResume() = checkSleep(TalkStage.ON)
    @Test fun blackoutCancelsAPendingGrantEvenWhenTheAnswerComesAfterWake() = checkSleep(TalkStage.GRANT)
    @Test fun blackoutCancelsAndroidPermissionEvenWhenTheAnswerComesAfterWake() = checkSleep(TalkStage.PERMISSION)

    private fun checkSleep(stage: TalkStage) {
        val log = mutableListOf<String>()
        var prompts = 0
        lateinit var permission: (Boolean) -> Unit
        lateinit var grant: (Boolean) -> Unit
        lateinit var acknowledgeStop: () -> Unit
        val cameraHost = object : PageHost by host {
            override fun trusts(url: String) = url == base
            override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) {
                prompts++
                permission = answer
            }
            override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
                grant = ready
                log += "acquire"
                return { log += "release" }
            }
        }
        val page = vitro().open(activity, cameraHost, Color.BLACK).also { opened += it }
        page.load("$base/wall-test/living")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        var shown = CameraMicrophone.State.OFF
        val talk = requireNotNull(vitroView(page).session?.cameraTalk).open(base) { state, _ -> shown = state }
        talk.attach(object : CameraMicrophone {
            override fun start(state: (CameraMicrophone.State) -> Unit, level: (Float) -> Unit) {
                log += "record"
                state(CameraMicrophone.State.ON)
            }
            override fun stop(stopped: () -> Unit) {
                log += "stop"
                acknowledgeStop = stopped
            }
        })
        fun screen(on: Boolean) {
            // MainActivity.pushState after ScreenPolicy.startBlackout or ACTION_SCREEN_OFF.
            page.post(JSONObject().put("type", "state").put("state", JSONObject().put("screenOn", on)))
        }
        talk.toggle()
        if (stage != TalkStage.PERMISSION) permission(true)
        if (stage == TalkStage.ON) grant(true)
        screen(false)
        assertEquals(CameraMicrophone.State.OFF, shown)
        if (stage == TalkStage.ON) {
            assertEquals(listOf("acquire", "record", "stop"), log)
            acknowledgeStop()
        }
        val expected = when (stage) {
            TalkStage.PERMISSION -> emptyList()
            TalkStage.GRANT -> listOf("acquire", "release")
            TalkStage.ON -> listOf("acquire", "record", "stop", "release")
        }
        assertEquals(expected, log)
        // A second tap would cancel a pending request and mask a missed blackout.
        if (stage == TalkStage.ON) {
            talk.toggle()
            assertEquals("blackout blocks a fresh request", 1, prompts)
        }
        screen(true)
        if (stage == TalkStage.PERMISSION) permission(true)
        if (stage == TalkStage.GRANT) grant(true)
        idle()
        assertEquals(expected, log)
    }

    // ---- Off: the fallback engine, untouched ----

    @Test
    fun disabledOpensTheFallbackPageDirectlyWithTheSameHost() {
        var settingsCalls = 0
        val engine = vitro(enabled = { false }, onSettings = { settingsCalls++ })
        val page = engine.open(activity, host, Color.BLACK)
        idle()

        assertEquals(1, fallback.opens.size)
        assertSame(fallback.pages.single(), page)
        assertSame(activity, fallback.opens[0].activity)
        assertSame(host, fallback.opens[0].host)
        assertEquals(Color.BLACK, fallback.opens[0].background)
        assertEquals("Vitro never reads its settings when it is off", 0, settingsCalls)
        assertTrue("no port was connected: no Vitro page exists", host.ports.isEmpty())
    }

    @Test
    fun disabledDelegatesNameStartedLockedDownAndContentProcesses() {
        val legacy = RecordingEngine(name = "Legacy Gecko 1.0", lockedDown = true)
        val engine = vitro(fb = legacy, enabled = { false })
        assertEquals("Legacy Gecko 1.0", engine.name)
        assertNull(engine.started)
        assertTrue(engine.lockedDown)
        assertTrue(engine.isContentProcess("sh.edm.s1kiosk:tab"))
        assertFalse(engine.isContentProcess("sh.edm.s1kiosk"))

        engine.open(activity, host, Color.BLACK)
        assertNotNull(legacy.started)
        assertSame(legacy.started, engine.started)
        assertEquals("Legacy Gecko 1.0", engine.name)
        assertFalse("off: the app keeps no copy of HA's localStorage", engine.keepsPageStorage)
    }

    @Test
    fun theDecisionToUseVitroIsMadeOnceForTheProcess() {
        var asked = 0
        val engine = vitro(enabled = { asked++ > 0 }) // false the first time, true after
        engine.open(activity, host, Color.BLACK)
        engine.open(activity, host, Color.BLACK)
        assertEquals("a second open() keeps the first answer", 2, fallback.opens.size)
        assertEquals(1, asked)
        assertTrue(host.ports.isEmpty())
    }

    @Test
    fun enabledIsAskedWithTheApplicationContext() {
        var seen: Context? = null
        vitro(enabled = { seen = it; false }).open(activity, host, Color.BLACK)
        assertSame(activity.applicationContext, seen)
    }

    // ---- On: native rendering ----

    @Test
    fun enabledReportsItsOwnNameAndSettingsAfterOpen() {
        val engine = vitro()
        assertEquals("before the first open it is still the fallback's", "FakeGecko 1.0", engine.name)
        assertNull(engine.started)
        assertFalse(engine.keepsPageStorage)
        openPage(engine)
        assertTrue("on: the islands start from HA's localStorage", engine.keepsPageStorage)
        assertEquals(VitroEngine.VERSION_NAME, engine.name)
        assertSame(settings, engine.started)
        assertEquals("the content-process question is still the fallback's", true, engine.isContentProcess("x:tab"))
        assertTrue("it never opened the fallback", fallback.opens.isEmpty())
    }

    /** Vitro reads the dashboard's address as it goes; the browser under it has to be told, and [started] is what that one has. */
    @Test
    fun aNewAddressIsTheBrowsersToTakeOn() {
        val engine = vitro()
        openPage(engine)
        val first = settings
        settings = settings.copy(secureHosts = listOf("192.0.2.77"), dashboard = "http://192.0.2.77:8123/lovelace/0")
        openPage(engine)
        assertEquals("another page tells the browser nothing", first.secureHosts, engine.started!!.secureHosts)
        val said = mutableListOf<Boolean>()
        fallback.takesAddress = false
        engine.readdress(activity) { said += it }
        assertEquals(first.secureHosts, engine.started!!.secureHosts)
        fallback.takesAddress = true
        engine.readdress(activity) { said += it }
        assertEquals(listOf(false, true), said)
        assertEquals(2, fallback.readdressed)
        assertEquals(settings.secureHosts to settings.dashboard, engine.started!!.run { secureHosts to dashboard })
    }

    @Test
    fun enabledConnectsAPortAndRendersWithoutEverOpeningTheFallback() {
        val engine = vitro()
        val page = readyPage(engine)

        assertEquals(1, host.ports.size)
        assertTrue(host.ports[0].topLevel)
        assertEquals("$base/wall-test/living", host.ports[0].url)
        assertTrue("never calls fallback.open(...)", fallback.opens.isEmpty())
        assertTrue(fallback.pages.isEmpty())
        assertEquals(1, (page.view as ViewGroup).childCount) // just Vitro's own view

        val vv = vitroView(page)
        assertNotNull(vv.dashboard)
        assertEquals(listOf("Living", "Wall"), vv.dashboard!!.views.map { it.title })
        assertEquals(0, vv.currentViewIndex)
    }

    @Test
    @Config(qualifiers = "night")
    fun enabledReportsReadyDashboardsAndTheHaThemeOverThePort() {
        val engine = vitro()
        val page = readyPage(engine)
        awaitMain("dashboards and theme") { host.messages("dashboards").isNotEmpty() && host.messages("haTheme").isNotEmpty() }

        val url = "$base/wall-test/living"
        assertEquals(listOf(url), host.pageStarts.toList())
        assertEquals(url, host.locations.first())

        val ready = host.messages("ready").single()
        assertEquals("vitro", ready.getString("why"))
        assertEquals(1, host.firstPaints.get())
        assertEquals(listOf(true), host.pageStops.toList())

        val dashboards = JSONArray(host.messages("dashboards").single().getString("json"))
        assertEquals(listOf("wall-test", "admin-only"), (0 until dashboards.length()).map { dashboards.getJSONObject(it).getString("url_path") })
        assertEquals("Wall Test", dashboards.getJSONObject(0).getString("title"))

        // Android night selects glass_night. It has no modes, so HA sets darkMode=false
        // (themes-mixin.ts:129-130) even though its background calls for dark overlays.
        assertFalse(vitroView(page).darkMode)
        val theme = host.messages("haTheme").first()
        assertTrue(theme.getBoolean("dark"))
        assertEquals("#ff5722", theme.getString("primary"))
        assertEquals("#ff9800", theme.getString("accent"))
        assertEquals("#0a0a14", theme.getString("background"))

        // What the first view cost: two core cards, one mushroom card, no island, three entities.
        val m = engine.lastMetrics
        assertEquals("Living", m.viewTitle)
        assertEquals("sections", m.viewType)
        assertEquals(2, m.nativeCoreCards)
        assertEquals(1, m.nativeHacsCards)
        assertEquals(0, m.webIslandCards)
        assertEquals(3, m.subscribedEntities)
    }

    @Test
    @Config(qualifiers = "night")
    fun overlayModeFollowsALightModelessBackgroundEvenAtNight() {
        server.themes.getJSONObject("themes").getJSONObject("glass_night").put("primary-background-color", "#fafafa")
        val page = readyPage()
        awaitMain("light ground") { host.messages("haTheme").any { it.optString("background") == "#fafafa" } }
        assertFalse(vitroView(page).darkMode)
        assertFalse(host.messages("haTheme").last().getBoolean("dark"))
    }

    @Test
    @Config(qualifiers = "night")
    fun overlayModeRespectsAnExplicitLightModeEvenOnADarkBackground() {
        server.themes.getJSONObject("themes").getJSONObject("glass_night").put("modes", JSONObject("""{"light":{}}"""))
        val page = readyPage()
        awaitMain("dark ground") { host.messages("haTheme").any { it.optString("background") == "#0a0a14" } }
        assertFalse(vitroView(page).darkMode)
        assertFalse(host.messages("haTheme").last().getBoolean("dark"))
    }

    @Test
    @Config(qualifiers = "night")
    fun aViewsOwnThemeDoesNotReplaceTheHomesThemeReportedToHost() {
        server.themes.getJSONObject("themes").put(
            "ViewOnly",
            JSONObject("""{"primary-color":"#ef4444","accent-color":"#22c55e","primary-background-color":"#200000"}"""),
        )
        server.dashboardConfig.getJSONArray("views").getJSONObject(0).put("theme", "ViewOnly")
        readyPage()
        awaitMain("haTheme reported") { host.messages("haTheme").isNotEmpty() }
        val reported = host.messages("haTheme").last()
        assertEquals("#ff5722", reported.getString("primary"))
        assertEquals("#ff9800", reported.getString("accent"))
        assertEquals("#0a0a14", reported.getString("background"))
    }

    /** The dashboard's entities (both views'), and nothing else HA has. */
    @Test
    fun theDashboardsEntitiesAreSubscribedToAlone() {
        readyPage()
        awaitMain("dashboard-scoped subscription") {
            server.commands("subscribe_entities").any { it.has("entity_ids") }
        }
        val scoped = server.commands("subscribe_entities").last { it.has("entity_ids") }.getJSONArray("entity_ids")
        assertEquals(
            setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door"),
            (0 until scoped.length()).map { scoped.getString(it) }.toSet(),
        )
    }

    /**
     * #1744: More Info of an entity outside the dashboard asks for its domain's words as it opens, through the page's
     * session (VitroSession.loadDisplay), not once the entity's snapshot is in; and the entity is asked for then, too.
     */
    @Test
    fun moreInfoOfAnEntityOutsideTheDashboardAsksForItsWordsAsItOpens() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        val follows = server.commands("subscribe_entities").size
        vitroView(page).openMoreInfo("update.hallway_display_firmware")
        // No main-thread idling: neither waits for a later turn of it.
        awaitCondition("the update domain's words asked for") {
            server.commands("frontend/get_translations").any { it.optString("category") == "entity_component" && it.optJSONArray("integration")?.toString()?.contains("\"update\"") == true }
        }
        awaitCondition("the entity asked for, by itself") { server.commands("subscribe_entities").size == follows + 1 }
        assertEquals("""["update.hallway_display_firmware"]""", server.commands("subscribe_entities").last().getJSONArray("entity_ids").toString())
    }

    @Test
    fun anEntityAnIslandLooksUpAtRuntimeJoinsTheViewsSubscription() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        val before = server.commands("subscribe_entities").size
        val watch = page.javaClass.getDeclaredMethod("watchRuntimeEntity", String::class.java).apply { isAccessible = true }
        watch.invoke(page, "sensor.outdoor_temp")
        watch.invoke(page, "sensor.indoor_temp") // batched with the first: one more subscription
        watch.invoke(page, "light.lounge_lamp") // the dashboard's own: followed already
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        awaitMain("subscribed to the runtime entities") { server.commands("subscribe_entities").size == before + 1 }
        // Only the new ids: what's followed already stays subscribed.
        val ids = server.commands("subscribe_entities").last().getJSONArray("entity_ids")
        assertEquals(setOf("sensor.outdoor_temp", "sensor.indoor_temp"), (0 until ids.length()).map { ids.getString(it) }.toSet())
        assertTrue(server.commands("unsubscribe_events").none { it.optInt("subscription") in server.commands("subscribe_entities").map { s -> s.getInt("id") } })
    }

    /** A plant card's sensors join its view's subscription: the view names only the plant. */
    @Test
    fun aPlantCardsSensorsJoinTheViewsSubscription() {
        server.dashboardConfig = JSONObject("""{"views": [{"title": "Living", "path": "living", "cards": [
            {"type": "plant-status", "entity": "plant.fern"}]}]}""")
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("plant.fern", JSONObject("""{"s": "ok", "a": {"friendly_name": "Fern", "moisture": 40, "problem": "none",
                "sensors": {"moisture": "sensor.fern_moisture"}}, "lc": 1700000000.0, "lu": 1700000000.0}"""))
            .put("sensor.fern_moisture", JSONObject("""{"s": "35", "a": {"friendly_name": "Fern moisture", "unit_of_measurement": "%"},
                "lc": 1700000000.0, "lu": 1700000000.0}"""))
        readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        awaitMain("subscribed to the plant's sensor") {
            server.commands("subscribe_entities").last().let { m ->
                m.optJSONArray("entity_ids")?.let { arr -> (0 until arr.length()).any { arr.getString(it) == "sensor.fern_moisture" } } == true
            }
        }
        // The plant was followed already: only its sensor is asked for.
        val ids = server.commands("subscribe_entities").last().getJSONArray("entity_ids")
        assertEquals(setOf("sensor.fern_moisture"), (0 until ids.length()).map { ids.getString(it) }.toSet())
    }

    /** #838: an island that walked `hass.states` makes its view follow every entity, when shown again from the cache too. */
    @Test
    fun aViewWhoseIslandWalksTheStatesFollowsEveryEntity() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        val followAll = page.javaClass.getDeclaredMethod("followAllForIsland", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val gen = page.javaClass.getDeclaredField("walkGeneration").apply { isAccessible = true }.getInt(page)
        val before = server.commands("subscribe_entities").size
        followAll.invoke(page, 0, gen - 1) // an island of an earlier dashboard config, reporting late: nothing
        idle()
        assertEquals(before, server.commands("subscribe_entities").size)
        followAll.invoke(page, 0, gen)
        followAll.invoke(page, 0, gen) // once is enough
        awaitMain("every entity") { !server.commands("subscribe_entities").last().has("entity_ids") }
        val all = server.commands("subscribe_entities").size

        // Another view is scoped again; back on this one, it follows every entity without being asked again.
        page.load("$base/wall-test/wall")
        awaitMain("the wall view's own") { server.commands("subscribe_entities").size > all }
        page.load("$base/wall-test/living")
        awaitMain("every entity again") { !server.commands("subscribe_entities").last().has("entity_ids") }
    }

    /** #838: every island shares one registry feed on the client, started by the first and ended by the last. */
    @Test
    fun islandsShareOneRegistryFeed() {
        server.floorRegistry = org.json.JSONArray("""[{"floor_id": "ground", "name": "Ground floor"}]""")
        val page = readyPage()
        // The page's feed for its islands (IslandRegistryFeed), as the islands' sessions reach it.
        val feed = page.javaClass.getDeclaredField("registryFeed").apply { isAccessible = true }.get(page) as IslandRegistryFeed
        val a = CopyOnWriteArrayList<JSONObject>()
        val b = CopyOnWriteArrayList<JSONObject>()
        val releaseA = feed.watch { set -> a += set }
        awaitMain("the first island's registries") { a.isNotEmpty() }
        val releaseB = feed.watch { set -> b += set }
        awaitMain("the second island's, from the same feed") { b.isNotEmpty() }
        assertEquals("ground", b.single().getJSONObject("floors").getJSONObject("ground").getString("floor_id"))
        assertEquals(1, server.commands("config/floor_registry/list").size)
        assertEquals(1, server.received.count { it.optString("type") == "subscribe_events" && it.optString("event_type") == "floor_registry_updated" })

        val floorSub = server.eventSubscriptionId("floor_registry_updated")!!
        fun cancelled() = server.commands("unsubscribe_events").any { it.getInt("subscription") == floorSub }
        releaseA()
        idle()
        Thread.sleep(100)
        assertFalse(cancelled())
        releaseB()
        awaitMain("the feed ends with the last island") { cancelled() }
    }

    @Test
    fun aViewlessUrlAnnouncesTheFirstViewsAddress() {
        val page = openPage(vitro())
        page.load("$base/wall-test")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertTrue(host.locations.toString(), host.locations.contains("$base/wall-test/living"))
    }

    @Test
    fun switchingToAnotherViewOfTheSameDashboardIsInstantAndOffline() {
        val engine = vitro()
        val page = readyPage(engine)

        page.load("$base/wall-test/wall")
        // Synchronous: no request, no waiting on the socket.
        val ready = host.messages("ready")
        assertEquals(2, ready.size)
        assertEquals("view", ready[1].getString("why"))
        assertEquals("Wall", engine.lastMetrics.viewTitle)
        assertEquals("panel", engine.lastMetrics.viewType)
        assertEquals("the unknown custom card is the one island", 1, engine.lastMetrics.webIslandCards)
        assertEquals(1, vitroView(page).currentViewIndex)
        assertEquals(1, server.commands("lovelace/config").size)
        assertEquals(1, server.connectUrls.size)
        assertEquals(1, host.firstPaints.get())
        assertTrue(host.pageStarts.contains("$base/wall-test/wall"))
        // The Tier 3 custom card opens one GeckoView Micro-Island on the loopback server (never HA's SPA).
        assertEquals(1, fallback.opens.size)
        val islandLoad = fallback.pages.single().loads.single()
        assertTrue("expected loopback island URL, got $islandLoad", "/__vitro/island/" in islandLoad)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w498dp-h400dp-land-mdpi")
    fun dashboardSwitchKeepsTheCurrentViewUntilTheNextIsReady() {
        val page = readyPage()
        val view = vitroView(page)
        val current = view.viewCache[view.currentViewIndex]!!
        val next = "$base/next-test/next"
        server.dashboardConfigs = mapOf("next-test" to JSONObject(
            """{"views":[{"path":"next","title":"Upstairs","cards":[{"type":"tile","entity":"sensor.kitchen_temp"}]}]}""",
        ))
        server.holdTypes += "lovelace/config"
        val ready = host.messages("ready").size
        val stops = host.pageStops.size
        activity.setContentView(page.view)
        page.load(next)
        awaitMain("the new dashboard request") { server.commands("lovelace/config").size == 2 }
        assertEquals(next, host.pageStarts.last())
        assertEquals(stops, host.pageStops.size)
        assertEquals(ready, host.messages("ready").size)
        assertSame(current, view.viewCache[view.currentViewIndex])
        assertTrue(current.isShown)
        switchMockup(page.view)
        assertFalse("the core's loading bar is the only progress indicator", view.statusShowing)
        server.release("lovelace/config")
        awaitMain("the new dashboard ready") { host.messages("ready").size > ready }
        assertEquals("Upstairs", view.dashboard!!.views[view.currentViewIndex].title)
        assertTrue(host.pageStops.last())
        assertFalse(view.statusShowing)
    }

    @Test
    fun dashboardSwitchHandsAnErrorToHomeAssistantAfterRetries() {
        val page = readyPage(vitro().also { it.configRetryMs = longArrayOf(20) })
        server.configError = "error"
        val target = "$base/next-test/next"
        page.load(target)
        awaitMain("HA's dashboard error") { fallback.pages.any { target in it.loads } }
        assertEquals(2, server.commands("lovelace/config").count { it.optString("url_path") == "next-test" })
        assertEquals(View.VISIBLE, fallback.pages.single { target in it.loads }.view.visibility)
    }

    @Test
    fun dashboardSwitchToAnotherServerShowsConnectingAndDropsTheOldView() {
        val page = readyPage()
        val view = vitroView(page)
        val target = "http://192.0.2.20:8123/wall-test/living"
        settings = settings.copy(dashboard = target)
        server.holdTypes += "lovelace/config"
        page.load(target)
        server.awaitReconnect("the new origin's request", tick = { idle() }) { server.commands("lovelace/config").size == 2 }
        assertTrue(view.statusShowing)
        assertNull(view.dashboard)
        assertTrue(view.allViews().filterIsInstance<TextView>().any {
            it.visibility == View.VISIBLE && it.text.toString() == "Connecting to Home Assistant…"
        })
    }

    /** The page during the held request, with the core's loading bar held midway through its sweep. */
    private fun switchMockup(root: View) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val width = 498
        val height = 400
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        root.measure(exact(width), exact(height))
        root.layout(0, 0, width, height)
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(image)
        root.draw(canvas)
        val bar = dev.glassworks.setup.LoadingBar(activity)
        val h = dev.glassworks.setup.LoadingBar.HEIGHT_DP.toInt()
        bar.measure(exact(width), exact(h))
        bar.layout(0, 0, width, h)
        bar.previewAt(.5f)
        bar.measure(exact(width), exact(h))
        bar.layout(0, 0, width, h)
        bar.draw(canvas)
        java.io.File(dir, "dashboard-switch.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun anotherDashboardOnTheSameOriginRefetchesOverTheSameSocket() {
        val page = readyPage()
        page.load("$base/clarity-ref/typical")
        awaitMain("second config") { server.commands("lovelace/config").size == 2 }
        assertEquals("clarity-ref", server.commands("lovelace/config")[1].getString("url_path"))
        assertEquals(1, server.connectUrls.size)
        assertTrue(fallback.opens.isEmpty())
    }

    /**
     * #1905: a notification's view on the panel's own Home Assistant, as the core opens it (MainActivity.openInPage):
     * posted as `navigate` (replacing the page) when the page is on that origin, else loaded with the `external_auth=1`
     * flag (`externalize`). Neither is another Home Assistant: the one connection stays, a view of the dashboard on
     * screen switches in place, and another dashboard is fetched over the same socket.
     */
    @Test
    fun aNotificationsViewOnThePanelsHomeAssistantKeepsTheOneConnection() {
        val page = readyPage()
        page.post(JSONObject().put("type", "navigate").put("url", "$base/wall-test/wall").put("replace", true))
        idle()
        assertEquals("in place", 1, vitroView(page).currentViewIndex)
        page.load("$base/wall-test/living?external_auth=1")
        idle()
        assertEquals("in place, the flag notwithstanding", 0, vitroView(page).currentViewIndex)
        page.load("$base/clarity-ref/typical?external_auth=1")
        awaitMain("another dashboard's config") { server.commands("lovelace/config").size == 2 }
        assertEquals("clarity-ref", server.commands("lovelace/config")[1].getString("url_path"))
        assertEquals("one connection: ${server.describe()}", 1, server.connectUrls.size)
        assertEquals(1, server.commands("auth").size)
    }

    @Test
    fun clarityMeasuresOnlyTheReferenceDashboardOnTheTestHoldsOrigin() {
        // docs/perf.md "Vitro": the native harness runs only while the test hold shows Clarity's reference dashboard.
        var test: String? = null
        // The harness's own requests go nowhere: a fake transport that records them and answers 404 (its worker keeps
        // asking for the config), so the test touches no network.
        val asked = CopyOnWriteArrayList<String>()
        val engine = vitro(testDashboard = { test }).also { it.clarityHttp = ClarityHttp { url, _ -> asked += url; 404 to null } }
        val page = readyPage(engine)
        val view = vitroView(page)
        assertNull("no test hold: nothing measures", view.clarity)
        page.load("$base/clarity-ref/start")
        assertNull("the reference dashboard alone isn't a Clarity run", view.clarity)
        test = "$base/clarity-ref/start"
        page.load("$base/clarity-ref/typical")
        val harness = view.clarity
        assertNotNull(harness)
        assertEquals(base, harness!!.fake)
        page.load("$base/clarity-ref/light")
        assertSame("one harness for the run's views", harness, view.clarity)
        page.load("$base/wall-test/living")
        assertNull("another dashboard: the harness stops", view.clarity)
        test = "http://127.0.0.1:8089/clarity-ref/start"
        page.load("$base/clarity-ref/start")
        assertNull("the test hold's dashboard is on another origin", view.clarity)
        // The test hold moved to another fake (another port): a new harness polls that one, never the old.
        test = "$base/clarity-ref/start"
        page.load("$base/clarity-ref/start")
        val first = view.clarity!!
        val moved = "http://192.0.2.20:8123"
        test = "$moved/clarity-ref/start"
        page.load("$moved/clarity-ref/start")
        val second = view.clarity
        assertNotNull(second)
        assertEquals(moved, second!!.fake)
        assertTrue("the old harness was replaced", first !== second)
        awaitMain("the harness asks its fake for the config") { asked.any { it.startsWith("$moved/clarity/config.json") } }
        // The hold ends with no page load after it (a panel with no saved dashboard): the harness stops by itself.
        test = null
        awaitMain("the harness stopped when the hold ended") { view.clarity == null }
        assertTrue("only the fakes were asked: $asked", asked.all { it.startsWith("$base/clarity/") || it.startsWith("$moved/clarity/") })
    }

    /** The main looper with its clock moving (the harness checks the hold every 500 ms with postDelayed). */
    private fun awaitClock(message: String, cond: () -> Boolean) =
        awaitCondition(message, tick = { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }, cond = cond)

    private fun clarityLines() = org.robolectric.shadows.ShadowLog.getLogsForTag("Glassworks.Clarity").map { it.msg }

    @Test
    fun aHoldThatEndsStopsTheHarnessWithItsConfigInFlightAndMidRun() {
        // CodeRabbit on #835: the hold's end must cancel what is under way, not only what comes next, with no page load.
        var test: String? = "$base/clarity-ref/start"
        val asked = CopyOnWriteArrayList<String>()
        val release = java.util.concurrent.CountDownLatch(1)
        val answered = java.util.concurrent.atomic.AtomicInteger(0)
        // The worker's next main-thread step after its second config: the moment to end the hold mid-run.
        val queued = java.util.concurrent.CountDownLatch(1)
        val secondConfigBack = java.util.concurrent.atomic.AtomicBoolean(false)
        val holdConfig = java.util.concurrent.atomic.AtomicBoolean(true)
        val engine = vitro(testDashboard = { test }).also {
            it.clarityHttp = ClarityHttp { url, _ ->
                asked += url
                if (url.endsWith("/clarity/config.json")) {
                    // The first: held until the test lets it go, even through the stop's interrupt, so its 200 really
                    // comes after the hold ended. The second: a moment late, so the test stops idling the main thread
                    // before the harness's next step is queued there.
                    if (holdConfig.get()) {
                        var interrupted = false
                        while (true) {
                            try {
                                if (release.await(10, java.util.concurrent.TimeUnit.SECONDS)) break
                            } catch (_: InterruptedException) {
                                interrupted = true
                            }
                        }
                        if (interrupted) Thread.currentThread().interrupt()
                    } else {
                        Thread.sleep(300)
                        secondConfigBack.set(true)
                    }
                    answered.incrementAndGet()
                    200 to """{"VIEWS":["start","light"],"HEAD_CARDS":10}"""
                } else {
                    204 to null
                }
            }
        }
        val page = openPage(engine)
        org.robolectric.shadows.ShadowLog.clear()
        page.load("$base/clarity-ref/start")
        val view = vitroView(page)

        // 1. The config request is in flight when the hold ends; it then answers 200: nothing starts.
        val first = view.clarity!!
        awaitClock("the config asked for") { asked.any { it.endsWith("/clarity/config.json") } }
        test = null
        awaitClock("the harness stopped with the hold") { view.clarity == null }
        release.countDown()
        awaitClock("its worker ended after the config came") { !first.workerAlive }
        assertEquals("the config answered 200 after the hold ended", 1, answered.get())

        // 2. A harness mid-run (its config read, its next step queued for the main thread) when the hold ends: the
        // watcher's own check, on the main thread, ends it, and the queued step never runs. (Robolectric's paused looper
        // runs a frame callback that asks for the next one again at once, so a ticking harness can't be idled here.)
        holdConfig.set(false)
        test = "$base/clarity-ref/start"
        page.load("$base/clarity-ref/light")
        val second = view.clarity!!
        second.onPosted = { if (secondConfigBack.get()) queued.countDown() }
        assertTrue(first !== second)
        // Idled until the second config is asked (its hold check runs on the main thread), then not again.
        awaitMain("the second config asked for") { asked.count { it.endsWith("/clarity/config.json") } >= 2 }
        assertTrue("its next step queued for the main thread", queued.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("mid-run: waiting on the main thread", second.workerAlive)
        test = null
        assertFalse("the hold's end is seen", second.checkHold())
        assertNull("and the page let it go", view.clarity)
        awaitCondition("its worker ended mid-run") { !second.workerAlive }
        idle()

        assertEquals("nothing measured or logged after the hold ended", emptyList<String>(), clarityLines())
        assertFalse("no command asked for", asked.any { "/clarity/next" in it })
    }

    @Test
    fun aNewOriginStartsANewConnection() {
        val page = readyPage()
        // The panel was moved to another Home Assistant: its dashboard loads there.
        settings = settings.copy(dashboard = "http://192.0.2.20:8123/wall-test/living")
        page.load("http://192.0.2.20:8123/wall-test/living")
        awaitMain("second connection") { server.connectUrls.size == 2 }
        assertEquals(
            listOf("ws://192.0.2.10:8123/api/websocket", "ws://192.0.2.20:8123/api/websocket"),
            server.connectUrls.toList(),
        )
        assertTrue(fallback.opens.isEmpty())
    }

    // ---- On: pages that are not dashboards ----

    @Test
    fun aViewStillWaitingForItsStatesSignalsNothingOnceTheFallbackHasThePage() {
        // HA never answers for the view's entities: the first build waits its whole second.
        server.holdEntitySnapshot = true
        val page = openPage(vitro())
        page.load("$base/wall-test/living")
        awaitMain("dashboard shown") { vitroView(page).dashboard != null }
        assertTrue("not ready while the view waits", host.messages("ready").isEmpty())
        // The fallback takes the page during the wait; the wait's build then happens behind it and says nothing.
        page.load("$base/auth/authorize?client_id=abc&redirect_uri=def")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        assertTrue("no ready behind the fallback", host.messages("ready").isEmpty())
        assertEquals("only the fallback's own page stopped", 1, host.pageStops.size)
        // Back to the dashboard: its view is built, so it's ready at once.
        page.load("$base/wall-test/living")
        assertEquals("view", host.messages("ready").single().getString("why"))
    }

    @Test
    fun aDisposedPageBuildsNothingWhenItsWaitEnds() {
        // HA hasn't answered for the view's entities yet, so the first build waits.
        server.holdEntitySnapshot = true
        val engine = vitro()
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        awaitMain("dashboard shown") { vitroView(page).dashboard != null }
        assertFalse(vitroView(page).currentViewBuilt)
        // A new page replaces it (the old one is disposed) while its view waits for states.
        openPage(engine)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        assertFalse("the wait was cancelled: nothing built for a page that's gone", vitroView(page).currentViewBuilt)
    }

    @Test
    fun aDashboardWithNoViewsIsReady() {
        server.dashboardConfig = JSONObject("""{"views": []}""")
        val page = openPage(vitro())
        // On screen, as the panel shows it: a detached view is never shown, so the check below would hold vacuously.
        activity.setContentView(page.view)
        page.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertEquals("vitro", host.messages("ready").single().getString("why"))
        assertEquals(listOf(true), host.pageStops.toList())
        assertTrue("the page is on screen", vitroView(page).isAttachedToWindow && vitroView(page).isShown)
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        assertFalse(
            "no \"Connecting…\" left on a ready page",
            all(vitroView(page)).any { it is TextView && it.isShown && it.text.startsWith("Connecting") },
        )
    }

    @Test
    fun onlyANonDashboardUrlOpensTheFallbackAndItIsReusedAfterwards() {
        val page = readyPage()
        assertTrue("a dashboard alone never opens the fallback", fallback.opens.isEmpty())
        val vv = vitroView(page)

        val signIn = "$base/auth/authorize?client_id=abc&redirect_uri=def"
        page.load(signIn)
        // Its page paints (the fake's right away): the native view that covered it while it loaded goes (#1892).
        idle()
        assertEquals(1, fallback.opens.size)
        assertSame(activity, fallback.opens[0].activity)
        val fp = fallback.pages.single()
        assertEquals(listOf(signIn), fp.loads.toList())
        assertEquals(View.VISIBLE, fp.view.visibility)
        assertEquals(View.GONE, vv.visibility)
        assertEquals(2, (page.view as ViewGroup).childCount)
        assertEquals("the fallback reports its own page starts, and Vitro none for it", 1, host.pageStarts.count { it == signIn })

        // A second non-dashboard page reuses the one fallback page.
        val blueprint = "$base/config/blueprint/import"
        page.load(blueprint)
        assertEquals(1, fallback.opens.size)
        assertEquals(listOf(signIn, blueprint), fp.loads.toList())
        assertEquals("the second page starts with no history", 1, fp.restarts)

        // Back to the native dashboard view: Vitro's view returns without reloading or opening another fallback.
        page.load("$base/wall-test/living")
        settleHandoff()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(View.GONE, fp.view.visibility)
        assertEquals(2, fp.loads.size)
        assertEquals("view", host.messages("ready").last().getString("why"))
        assertEquals(1, fallback.opens.size)
    }

    /**
     * The Mirror's legacy engine under Vitro (2026-11-25): HA's pages sat on "Connecting" through the loopback proxy (no
     * WebSocket, no external auth, integrations' paths refused). They load from Home Assistant itself now, as with Vitro
     * off; the loopback origin is only the islands' ([VitroEngine.islandOrigin]).
     */
    /**
     * The island page's Inter is the copy Vitro's own cards' typefaces read ([dev.glassworks.ui.Inter.fileBytes]): the
     * font file (about 800 KB) is read once, not again for the island server (batch 7 review).
     */
    @Test
    fun theIslandsInterIsTheCopyTheCardsTypefacesRead() {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val bytes = byteArrayOf(0, 1, 0, 0, 9, 9, 9)
        val load = dev.glassworks.ui.Inter.load
        dev.glassworks.ui.Inter.load = { reads.incrementAndGet(); bytes }
        val engine = vitro()
        try {
            // What a card's typeface reads (Robolectric has no Font.Builder to build one with).
            assertTrue(dev.glassworks.ui.Inter.fileBytes(activity).contentEquals(bytes))
            val origin = engine.islandOrigin(activity)
            val conn = java.net.URL("$origin/__vitro/font/inter.ttf").openConnection() as java.net.HttpURLConnection
            val body = try { conn.inputStream.use { it.readBytes() } } finally { conn.disconnect() }
            assertTrue(body.contentEquals(bytes))
            assertEquals("the file read once", 1, reads.get())
        } finally {
            engine.islandServer.stop()
            dev.glassworks.ui.Inter.load = load
        }
    }

    @Test
    fun aLockedDownFallbackLoadsHomeAssistantsPagesFromHomeAssistant() {
        val legacy = RecordingEngine(name = "Legacy Gecko 1.0", lockedDown = true)
        val engine = vitro(fb = legacy)
        try {
            val page = readyPage(engine)
            val loopback = engine.islandOrigin()
            assertTrue(loopback, loopback.startsWith("http://127.0.0.1:"))

            // All activity opens natively. Area targets still need HA's registry resolution.
            legacy.started = settings
            page.load("$base/logbook")
            idle()
            assertTrue(NativePanels.isOpen(vitroView(page)))
            val pages = listOf(
                "$base/auth/authorize?client_id=abc&redirect_uri=def", "$base/todo", "$base/logbook?area_id=kitchen",
                "$base/profile/general", "$base/config/dashboard", "https://example.com/config/blueprint/import",
            )
            pages.forEach(page::load)
            assertEquals("as asked, never through the loopback server", pages, legacy.pages.single().loads.toList())
            assertTrue(legacy.pages.single().loads.none { it.startsWith(loopback) })
        } finally {
            engine.islandServer.stop()
        }
    }

    /**
     * The Mirror's Android 6 doesn't hide a SurfaceView when an ancestor goes GONE: an island's GeckoView drew over the
     * fallback page. Its surfaces go while the fallback shows a page, and come back with the dashboard.
     */
    @Test
    fun theIslandsSurfacesHideWhileTheFallbackShowsAPage() {
        val page = readyPage()
        val vv = vitroView(page)
        val island = android.widget.FrameLayout(vv.context)
        val surface = android.view.SurfaceView(vv.context)
        val alreadyGone = android.view.SurfaceView(vv.context).apply { visibility = View.GONE }
        island.addView(surface)
        island.addView(alreadyGone)
        vv.addView(island)

        page.load("$base/todo")
        idle()
        assertEquals(View.INVISIBLE, surface.visibility)
        assertEquals("one hidden by its own card stays as it was", View.GONE, alreadyGone.visibility)
        page.load("$base/logbook?area_id=kitchen")
        idle()
        assertEquals(View.INVISIBLE, surface.visibility)

        page.load("$base/wall-test/living")
        // The islands' surfaces come back once the native view has faded in over HA's page (#1892).
        settleHandoff()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(View.VISIBLE, surface.visibility)
        assertEquals(View.GONE, alreadyGone.visibility)
        vv.removeView(island)
    }

    @Test
    fun onlyThePanelsHomeAssistantHasDashboardsAnyOtherAddressOpensAsAPage() {
        // A card's link to a web page whose path looks like a view's (`url_path: https://example.com/events/1`) isn't
        // a dashboard of that host: HA's frontend opens it as a page, so the fallback shows it as it is.
        val page = readyPage()
        val vv = vitroView(page)
        // The fallback's own page, not an island's (the view's custom cards each have one).
        fun shown() = fallback.pages.filter { p -> p.loads.none { "/__vitro/" in it } }.single().loads
        for (u in listOf(
            "https://example.com/events/1",
            "http://192.0.2.20:8123/wall-test/living",
            // The same host on another port is another origin.
            "http://192.0.2.10:8124/wall-test/living",
        )) {
            page.load(u)
            idle()
            assertEquals(u, shown().last())
            assertEquals("$u: the fallback is in front", View.GONE, vv.visibility)
        }
        Thread.sleep(150)
        idle()
        assertEquals("no connection to an outside host", listOf("ws://192.0.2.10:8123/api/websocket"), server.connectUrls.toList())
        // The panel's own Home Assistant still draws natively, on its one connection.
        page.load("$base/wall-test/wall")
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(3, shown().size)
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun aCardsUrlActionToAnOutsidePageOpensItInTheFallback() {
        // The native card's `url` action goes through the page's navigation (VitroCardContext.navigate).
        val page = readyPage()
        val vv = vitroView(page)
        val ctx = vv.cardContext(testTheme(), viewIndex = 0)!!
        ctx.navigate("https://example.com/events/1")
        idle()
        assertEquals(listOf("https://example.com/events/1"), fallback.pages.filter { p -> p.loads.none { "/__vitro/" in it } }.single().loads.toList())
        assertEquals(View.GONE, vv.visibility)
        // A path stays on the panel's Home Assistant, drawn natively.
        ctx.navigate("/wall-test/wall")
        idle()
        assertEquals(View.VISIBLE, vv.visibility)
    }

    @Test
    fun aNonDashboardFirstLoadNeverStartsTheDataPlane() {
        val page = openPage(vitro())
        page.load("$base/auth/authorize?client_id=abc")
        assertEquals(1, fallback.opens.size)
        Thread.sleep(150)
        idle()
        assertTrue(server.connectUrls.isEmpty())
        assertTrue(host.messages("ready").isEmpty())
    }

    @Test
    fun theFallbackPageGetsBackWithinItsHistoryAndPostsWhileItIsShowing() {
        // Reload and Back past its own history return to the native view (VitroFallbackReturnTest).
        val page = readyPage()
        page.load("$base/config/dashboard")
        val fp = fallback.pages.single()
        idle()

        fallback.pages.single().canGoBack = true
        page.goBack()
        val msg = JSONObject().put("type", "config").put("config", JSONObject().put("hideHeader", false))
        page.post(msg)
        assertEquals(1, fp.backs)
        assertEquals(listOf(msg), fp.posted.toList())
    }

    /** A live activity's badge asks for More Info: the native sheet opens, and HA's hidden page is not asked to open a dialog too. */
    @Test
    fun moreInfoFromTheHostOpensTheNativeSheetAndIsNotForwarded() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        val follows = server.commands("subscribe_entities").size
        page.post(JSONObject().put("type", "moreInfo").put("entityId", "update.hallway_display_firmware"))
        awaitMain("the entity asked for, by the sheet") { server.commands("subscribe_entities").size == follows + 1 }
        assertEquals("""["update.hallway_display_firmware"]""", server.commands("subscribe_entities").last().getJSONArray("entity_ids").toString())
        assertTrue(fallback.pages.all { it.posted.isEmpty() })
    }

    @Test
    fun moreInfoFromTheHostGoesToHomeAssistantsPageWhileItIsInFront() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        page.load("$base/config/dashboard")
        val fp = fallback.pages.single()
        idle()
        val follows = server.commands("subscribe_entities").size
        val msg = JSONObject().put("type", "moreInfo").put("entityId", "update.hallway_display_firmware")
        page.post(msg)
        idle()
        assertEquals(listOf(msg), fp.posted.toList())
        assertEquals("no second sheet over it", follows, server.commands("subscribe_entities").size)
    }

    /** Asked while the native dashboard still shows, with the change to Home Assistant's page already queued. */
    @Test
    fun moreInfoFromTheHostGoesToThePageInFrontAsItOpens() {
        val page = readyPage()
        awaitMain("entity subscription") { server.commands("subscribe_entities").any { it.has("entity_ids") } }
        idle()
        val follows = server.commands("subscribe_entities").size
        val msg = JSONObject().put("type", "moreInfo").put("entityId", "update.hallway_display_firmware")
        page.post(JSONObject().put("type", "navigate").put("url", "$base/config/dashboard"))
        page.post(msg)
        idle()
        assertEquals(1, fallback.pages.single().posted.count { it === msg })
        assertEquals("no native sheet over it", follows, server.commands("subscribe_entities").size)
    }

    @Test
    fun anAddressTheHostRedirectsIsLoadedInsteadAndAboutBlankIsDropped() {
        val page = openPage(vitro())
        host.redirectTo = { url ->
            when {
                url.endsWith("/old") -> "$base/wall-test/living"
                url == "$base/blank" -> "about:blank"
                else -> null
            }
        }
        page.load("$base/blank")
        assertTrue(host.pageStarts.isEmpty())
        assertTrue(fallback.opens.isEmpty())

        page.load("$base/old")
        awaitMain("ready via redirect") { host.messages("ready").isNotEmpty() }
        assertEquals(listOf("$base/wall-test/living"), host.pageStarts.toList())
    }

    // ---- On: sign-in and failures ----

    @Test
    fun aRejectedTokenHandsOverToTheSignInAddress() {
        server.acceptedTokens = emptySet()
        val page = openPage(vitro())
        page.load("$base/wall-test/living")
        awaitMain("sign-in handoff") { host.locations.contains("$base/auth/authorize") }
        assertTrue(host.messages("ready").isEmpty())
        assertTrue("the host decides what shows the sign-in", fallback.opens.isEmpty())
    }

    @Test
    fun theLoadAfterSignInConnectsANewClientNotTheOneAuthClosed() {
        // The page drops the client whose token was refused: the dashboard loaded after sign-in, on the same Home
        // Assistant, connects again instead of asking the closed one (whose reader has stopped) and never answering.
        server.acceptedTokens = emptySet()
        val page = openPage(vitro())
        page.load("$base/wall-test/living")
        awaitMain("sign-in handoff") { host.locations.contains("$base/auth/authorize") }
        server.acceptedTokens = setOf(FakeHaServer.TOKEN)
        page.load("$base/wall-test/living")
        awaitMain("ready after sign-in") { host.messages("ready").isNotEmpty() }
    }

    /** The panel is set to another Home Assistant than the test hold's dashboard (Clarity's fake, here [base]). */
    private fun dashboardOnAnotherOrigin(): VitroEngine {
        settings = settings.copy(dashboard = "http://192.0.2.20:8123/wall-test/living")
        return vitro(testDashboard = { "$base/wall-test/living" })
    }

    @Test
    fun aDashboardOnAnotherOriginConnectsWithoutThePanelsTokenAndLoadsWhenItsServerLetsItIn() {
        // Clarity's fake lets in a connection with no token: the panel's token is withheld, which isn't a sign-out.
        server.acceptedTokens = setOf("")
        val page = openPage(dashboardOnAnotherOrigin())
        page.load("$base/wall-test/living")
        awaitMain("ready on the other origin: ${server.describe()}") { host.messages("ready").isNotEmpty() }
        assertFalse("no hand-off to the sign-in", host.locations.any { it?.endsWith("/auth/authorize") == true })
        val sent = server.commands("auth").map { it.optString("access_token") }
        assertTrue("the panel's token never goes to another origin: $sent", sent.isNotEmpty() && sent.all { it.isEmpty() })
    }

    @Test
    fun aTestDashboardThatRefusesNoTokenGetsNoLoginPageAndNoSecondTry() {
        // A real Home Assistant refuses a connection with no token. The test's isn't the panel's to sign in to.
        refusesNoToken(openPage(dashboardOnAnotherOrigin()))
    }

    /** Set to a new address and not signed in there yet: no token goes to the old one, a test's dashboard there or not. */
    @Test
    fun aTestDashboardOnTheHomeAssistantThePanelMovedAwayFromGetsNoLoginPage() {
        test = "$base/wall-test/living"
        refusesNoToken(panel(saved = "$elsewhere/lovelace/0", signedIn = base))
    }

    private fun refusesNoToken(page: Page) {
        server.acceptedTokens = emptySet()
        page.load("$base/wall-test/living")
        awaitMain("refused: ${server.describe()}") { server.commands("auth").isNotEmpty() }
        // Past the hand-off's first retry wait (VitroSignIn): none comes for a Home Assistant that isn't the panel's.
        repeat(2) {
            Thread.sleep(200)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(VitroSignIn.FIRST_RETRY_MS))
        }
        assertEquals("one connection: ${server.describe()}", 1, server.connectUrls.size)
        assertEquals(listOf(""), server.commands("auth").map { it.optString("access_token") })
        assertFalse("no login page: ${host.locations}", host.locations.any { it?.endsWith("/auth/authorize") == true })
        assertTrue(host.messages("ready").isEmpty())
    }

    // ---- who gets the panel's token while a test holds the screen (#4895)

    private var test: String? = null

    /** A panel with [saved] as its dashboard, signed in at [signedIn] or nowhere; the test hold's dashboard is [test]. */
    private fun panel(saved: String?, signedIn: String?): Page {
        settings = settings.copy(dashboard = saved)
        server.acceptedTokens = setOf("", FakeHaServer.TOKEN)
        return openPage(VitroEngine(
            fallback = fallback,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(if (signedIn != null) HaToken.Ok(FakeHaServer.TOKEN) else HaToken.SignedOut("not signed in")) },
            socketFactory = server::connect,
            testDashboard = { test },
            signedInBase = { signedIn },
        ).also { engines += it })
    }

    /** [url] loads, or goes to the login page: the tokens that were sent for it. */
    private fun Page.tokensFor(url: String): List<String> {
        val (ready, sent, login) = Triple(host.messages("ready").size, server.commands("auth").size, "${url.removeSuffix("/wall-test/living")}/auth/authorize")
        load(url)
        awaitMain("ready or at the login page: ${host.locations}, ${server.describe()}") { host.messages("ready").size > ready || login in host.locations }
        assertFalse("no login page: ${host.locations}", login in host.locations)
        return server.commands("auth").drop(sent).map { it.optString("access_token") }
    }

    private val elsewhere = "http://192.0.2.20:8123"

    @Test
    fun aTestDashboardOnASignedOutPanelWithNoAddressLoadsWithoutAToken() {
        test = "$base/wall-test/living"
        for (blank in listOf(null, "")) assertEquals("saved: $blank", listOf(""), panel(saved = blank, signedIn = null).tokensFor(test!!))
    }

    @Test
    fun aTestDashboardOnAPanelSignedInElsewhereWithNoAddressGetsNoToken() {
        test = "$base/wall-test/living"
        assertEquals(listOf(""), panel(saved = null, signedIn = elsewhere).tokensFor(test!!))
    }

    /** The legacy build has the test's dashboard as the panel's own while it lasts ([EngineSettings.dashboard]). */
    @Test
    fun aTestDashboardThatReadsAsTheSavedOneGetsNoTokenOnASignedOutPanel() {
        test = "$base/wall-test/living"
        assertEquals(listOf(""), panel(saved = test, signedIn = null).tokensFor(test!!))
    }

    @Test
    fun aTestDashboardOnTheHomeAssistantThePanelIsSignedInToGetsItsToken() {
        test = "$base/wall-test/living"
        for (saved in listOf(null, "$base/lovelace/0")) assertEquals("saved: $saved", listOf(FakeHaServer.TOKEN), panel(saved, signedIn = base).tokensFor(test!!))
    }

    @Test
    fun aDashboardOnAPanelWithNoAddressGetsTheTokenWithoutATest() {
        assertEquals(listOf(FakeHaServer.TOKEN), panel(saved = null, signedIn = base).tokensFor("$base/wall-test/living"))
    }

    @Test
    fun afterTheTestThePanelsOwnDashboardHasItsSignInAgain() {
        test = "$elsewhere/wall-test/living"
        val page = panel(saved = "$base/wall-test/living", signedIn = base)
        assertEquals("the test's", listOf(""), page.tokensFor(test!!))
        test = null
        assertEquals("the panel's own", listOf(FakeHaServer.TOKEN), page.tokensFor("$base/wall-test/living"))
    }

    /** Signed out and with no address, the panel asks for a sign-in again once the test is over. */
    @Test
    fun afterTheTestASignedOutPanelGoesToItsLoginPageAgain() {
        test = "$base/wall-test/living"
        val page = panel(saved = null, signedIn = null)
        assertEquals(listOf(""), page.tokensFor(test!!))
        test = null
        page.load("$elsewhere/wall-test/living")
        awaitMain("its login page: ${host.locations}") { "$elsewhere/auth/authorize" in host.locations }
    }

    /**
     * A panel set to a host java.net.URI reads no host from (`home_assistant`, an underscore) is still set to that Home
     * Assistant. It read as "set to none" before, and a panel set to none gives its token to any origin: a dashboard on
     * another origin (here the test hold's, which Vitro draws) got the panel's access token in its `auth`.
     */
    @Test
    fun aPanelOnAnUnderscoreHostNeverSendsItsTokenToAnotherOrigin() {
        settings = settings.copy(dashboard = "http://home_assistant:8123/lovelace/0")
        // The other origin lets in a connection with no token: the token is withheld, as for any other origin.
        server.acceptedTokens = setOf("")
        val page = openPage(vitro(testDashboard = { "$base/wall-test/living" }))
        page.load("$base/wall-test/living")
        val tokens = { server.commands("auth").map { it.optString("access_token") } }
        awaitMain("ready on the other origin, or a token sent: ${server.describe()}, fallback ${fallback.opens.size}, ${host.locations}") {
            host.messages("ready").isNotEmpty() || tokens().any { it.isNotEmpty() }
        }
        val sent = tokens()
        assertTrue("the panel's token never goes to another origin: $sent", sent.isNotEmpty() && sent.all { it.isEmpty() })
    }

    /** Without a test hold, another origin's dashboard isn't the panel's: HA's frontend shows it, and nothing connects. */
    @Test
    fun aPanelOnAnUnderscoreHostOpensAnotherOriginsDashboardAsAPageWithoutConnecting() {
        settings = settings.copy(dashboard = "http://home_assistant:8123/lovelace/0")
        val page = openPage(vitro())
        page.load("$base/wall-test/living")
        idle()
        Thread.sleep(300)
        idle()
        assertTrue("no connection to another origin: ${server.describe()}", server.connectUrls.isEmpty())
        val fp = fallback.pages[fallback.opens.indexOfFirst { it.background == Color.BLACK }]
        assertEquals(listOf("$base/wall-test/living"), fp.loads.toList())
    }

    @Test
    fun thePanelsTokenGoesOnlyToTheOriginOfTheDashboardItIsSetTo() {
        assertTrue(PanelOrigin.tokenAllowed(null, "http://192.0.2.20:8123"))
        assertTrue(PanelOrigin.tokenAllowed("", "http://192.0.2.20:8123"))
        assertTrue(PanelOrigin.tokenAllowed("http://192.0.2.10:8123/lovelace/0", "http://192.0.2.10:8123"))
        assertTrue(PanelOrigin.tokenAllowed("https://ha.example/lovelace/0", "https://ha.example:443"))
        assertFalse(PanelOrigin.tokenAllowed("http://192.0.2.10:8123/lovelace/0", "http://192.0.2.10:8124"))
        assertTrue(PanelOrigin.tokenAllowed("http://home_assistant:8123/lovelace/0", "http://home_assistant:8123"))
        assertFalse(PanelOrigin.tokenAllowed("http://home_assistant:8123/lovelace/0", "http://192.0.2.20:8123"))
        // A dashboard whose origin can't be read at all gives the token to nobody (fail closed).
        assertFalse(PanelOrigin.tokenAllowed("http://user@ha_x:8123/lovelace/0", "http://192.0.2.20:8123"))
        assertFalse(PanelOrigin.tokenAllowed("not a url", "http://192.0.2.20:8123"))
    }

    /**
     * The legacy generic build (GenericApp.engineSettings) gives Vitro the test hold's dashboard (Clarity's fake) as the
     * panel's while a hold lasts, so the dashboard check alone let the token go to the fake. The token is the sign-in's,
     * and goes only to the Home Assistant the sign-in is for ([HaAuth.signedInBase]): withheld here, as on the S1.
     */
    @Test
    fun theTokenGoesOnlyToTheHomeAssistantThePanelIsSignedInTo() {
        settings = settings.copy(dashboard = "$base/wall-test/living")
        server.acceptedTokens = setOf("")
        val engine = VitroEngine(
            fallback = fallback,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { "$base/wall-test/living" },
            signedInBase = { "http://192.0.2.20:8123" },
        ).also { engines += it }
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        val tokens = { server.commands("auth").map { it.optString("access_token") } }
        awaitMain("ready, or a token sent: ${server.describe()}") {
            host.messages("ready").isNotEmpty() || tokens().any { it.isNotEmpty() }
        }
        assertTrue("the sign-in's token never goes to another Home Assistant: ${tokens()}", tokens().all { it.isEmpty() })
    }

    /**
     * The dashboard as typed (an IDN host) and the sign-in's base are written apart: the token goes only where both
     * agree, whichever spelling (Unicode or punycode) a card's link uses.
     */
    @Test
    fun anIdnDashboardsTokenGoesWhereTheSignInAndTheDashboardAgree() {
        val dashboard = "http://hä.local:8123/lovelace/0"
        val puny = "http://" + java.net.IDN.toASCII("hä.local") + ":8123"
        // Signed in there (as HA answered it, in punycode): either spelling of the dashboard's host gets the token.
        assertTrue(PanelOrigin.tokenAllowed(dashboard, puny, signedInBase = puny))
        assertTrue(PanelOrigin.tokenAllowed(dashboard, "http://hä.local:8123", signedInBase = "$puny/"))
        // Signed in to another Home Assistant: the dashboard's origin alone doesn't let the token go.
        assertFalse(PanelOrigin.tokenAllowed(dashboard, puny, signedInBase = "http://192.0.2.30:8123"))
        assertFalse(PanelOrigin.tokenAllowed("http://192.0.2.30:8123/lovelace/0", "http://192.0.2.30:8123", signedInBase = puny))
        // Not signed in: no token to give, the dashboard decides as before.
        assertTrue(PanelOrigin.tokenAllowed(dashboard, puny, signedInBase = null))
    }

    /**
     * A sign-in retry (VitroSignIn.afterHandoff) makes a new client, whose transport remembers no refusal: it sent the
     * token HA had just refused again (the provider still had it cached), then a refreshed one, each a refused login for
     * HA's ip_ban. Now a retry never sends a refused token, and sends one fresh one.
     */
    @Test
    fun aSignInRetryNeverSendsATokenHomeAssistantRefused() {
        server.acceptedTokens = emptySet()
        // As the panel's sign-in: a forced refresh gives a new token, which the plain request then gives too.
        var latest = FakeHaServer.TOKEN
        var refreshes = 0
        val engine = VitroEngine(
            fallback = fallback,
            settings = { settings },
            enabled = { true },
            tokenProvider = { force, done ->
                val t = synchronized(this) { if (force) "refreshed-${++refreshes}".also { latest = it } else latest }
                done(HaToken.Ok(t))
            },
            socketFactory = server::connect,
        ).also { engines += it }
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        awaitMain("first hand-off: ${server.describe()}") { host.locations.count { it == "$base/auth/authorize" } == 1 }
        for (retry in 2..3) {
            // The retry's wait (VitroSignIn: 15 s, then twice that).
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(VitroSignIn.FIRST_RETRY_MS shl (retry - 2)))
            awaitMain("hand-off $retry: ${server.describe()}") { host.locations.count { it == "$base/auth/authorize" } == retry }
        }
        val sent = server.commands("auth").map { it.optString("access_token") }
        assertEquals("no token sent twice: $sent", sent.distinct(), sent)
        // The first client's two (the cached token, then its refresh), then one per retry.
        assertEquals(sent.toString(), 4, sent.size)
    }

    /** The page going away lets go of the islands' surfaces it hid, and closes a code dialog it shows. */
    @Test
    fun disposeForgetsHiddenSurfacesAndClosesACodeDialog() {
        val page = readyPage()
        val root = FrameLayout(activity).apply { addView(android.view.SurfaceView(activity)) }
        val hidden = page.javaClass.getDeclaredField("islandSurfaces").apply { isAccessible = true }.get(page) as IslandSurfaces
        hidden.hide(root)
        assertEquals(1, hidden.count)
        dev.glassworks.engine.vitro.cards.HaCodeDialog.ask(vitroView(page).cardContext(testTheme(), viewIndex = 0)!!, "number", "Disarm") {}
        idle()
        val dialog = dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown!!
        assertTrue(dialog.isShowing)

        page.close()
        idle()
        assertEquals("no surface kept", 0, hidden.count)
        assertFalse("the code dialog went with the page", dialog.isShowing)
    }

    private fun listenToDashboard(changes: MutableList<Boolean>): Page {
        val listening = object : PageHost by host {
            override fun onDashboardConnection(connected: Boolean) { changes += connected }
        }
        val page = vitro().open(activity, listening, Color.BLACK).also { opened += it; idle() }
        page.load("$base/wall-test/living")
        awaitMain("the dashboard is on screen") { host.messages("ready").isNotEmpty() }
        return page
    }

    @Test
    fun aLiveDashboardReportsItsSocketLossAndRecoveryWithoutFailingThePage() {
        val changes = mutableListOf<Boolean>()
        listenToDashboard(changes)
        assertTrue(changes.isEmpty())
        server.dropConnection()
        server.awaitReconnect("the live page reconnected", tick = ::idle) { changes.lastOrNull() == true }
        assertEquals(listOf(false, true), changes)
        assertFalse(host.pageStops.contains(false))
        assertEquals(1, host.pageStarts.size)
    }

    /** What keeps Wi-Fi setup off a dashboard that works, where Android reports no network: the socket as it is now. */
    @Test
    fun thePageSaysWhichHomeAssistantAnswersOnlyWhileItsSocketIsUp() {
        val page = openPage(vitro())
        assertEquals(null, page.homeAnswering)
        page.load("$base/wall-test/living")
        awaitMain("the dashboard is on screen") { host.messages("ready").isNotEmpty() }
        assertEquals(base, page.homeAnswering)
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("the loss is heard") { page.homeAnswering == null }
        server.refuseConnections = false
        server.awaitReconnect("reconnected", timeoutMs = 20_000, tick = ::idle) { page.homeAnswering == base }
        page.close()
        assertEquals(null, page.homeAnswering)
    }

    /** The connection goes while the first view waits for its states, then [then] runs before the view is drawn without them (#5400). */
    private fun lostBeforeTheFirstPaint(changes: MutableList<Boolean>, then: () -> Unit): Page {
        val listening = object : PageHost by host {
            override fun onDashboardConnection(connected: Boolean) { changes += connected }
        }
        server.holdEntitySnapshot = true
        val page = vitro().open(activity, listening, Color.BLACK).also { opened += it; idle() }
        activity.setContentView(page.view) // the toast is timed by the view, on screen
        page.load("$base/wall-test/living")
        awaitMain("the dashboard is in") { vitroView(page).dashboard != null }
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("the loss is heard") { host.pageStops.contains(false) }
        assertTrue("nothing is drawn yet", host.messages("ready").isEmpty())
        then()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        awaitMain("the dashboard is drawn") { host.messages("ready").isNotEmpty() }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_100)) // the toast waits a second
        return page
    }

    private val lostBanner = "Connection lost. Reconnecting…"

    @Test
    fun aLossBeforeTheFirstPaintIsSaidWithIt() {
        val changes = mutableListOf<Boolean>()
        val page = lostBeforeTheFirstPaint(changes) {}
        assertEquals(listOf(false), changes)
        assertTrue(lostBanner in vitroView(page).toastMessages)
        server.refuseConnections = false
        server.awaitReconnect("reconnected", timeoutMs = 20_000, tick = ::idle) { changes.lastOrNull() == true }
        assertEquals(listOf(false, true), changes)
    }

    @Test
    fun aLossThatIsOverBeforeTheFirstPaintIsNotSaid() {
        val changes = mutableListOf<Boolean>()
        val page = lostBeforeTheFirstPaint(changes) {
            val before = server.commands("get_config").size
            server.refuseConnections = false
            server.awaitReconnect("reconnected", timeoutMs = 20_000, tick = ::idle) { server.commands("get_config").size > before }
            repeat(5) { Thread.sleep(20); idle() }
        }
        assertFalse(false in changes)
        assertFalse(lostBanner in vitroView(page).toastMessages)
    }

    /** Waits until Home Assistant has refused [n] more tries, and the page has heard of the last. */
    private fun refusedTries(n: Int) {
        fun refused() = server.timeline.count { "connect refused" in it }
        val before = refused()
        server.awaitReconnect("$n more refused tries", timeoutMs = 20_000, tick = ::idle) { refused() >= before + n }
        repeat(5) { Thread.sleep(20); idle() }
    }

    @Test
    fun aLossIsReportedOnceHoweverManyTriesFail() {
        val changes = mutableListOf<Boolean>()
        listenToDashboard(changes)
        server.refuseConnections = true
        server.dropConnection()
        refusedTries(2)
        assertEquals(listOf(false), changes)
        server.refuseConnections = false
        server.awaitReconnect("the live page reconnected", timeoutMs = 20_000, tick = ::idle) { changes.lastOrNull() == true }
        assertEquals(listOf(false, true), changes)
        // The next loss is a new one.
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("lost again") { changes.size > 2 }
        assertEquals(listOf(false, true, false), changes)
    }

    @Test
    fun returningToACachedDashboardReportsAReconnectBehindTheBrowser() {
        val changes = mutableListOf<Boolean>()
        val page = listenToDashboard(changes)
        val cached = requireNotNull(vitroView(page).dashboard)
        // On return HA can confirm the configuration again, independently of the cached view.
        server.holdTypes += "lovelace/config"
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("disconnected") { changes.lastOrNull() == false }
        page.load("$base/config/blueprint/import")
        idle()
        assertTrue(fallback.opens.isNotEmpty())
        server.refuseConnections = false
        server.awaitReconnect("reconnected behind the browser", tick = ::idle) { server.commands("get_config").size >= 2 }
        idle()
        assertEquals("the browser owns the page", listOf(false), changes)
        page.goBack()
        settleHandoff()
        assertSame(cached, vitroView(page).dashboard)
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        assertEquals(View.GONE, fallback.pages.single().view.visibility)
        assertEquals(listOf(false, true), changes)
    }

    @Test
    fun returningToACachedDashboardReportsALossBehindTheBrowser() {
        val changes = mutableListOf<Boolean>()
        val page = listenToDashboard(changes)
        val cached = requireNotNull(vitroView(page).dashboard)
        page.load("$base/config/blueprint/import")
        idle()
        server.refuseConnections = true
        server.dropConnection()
        server.awaitReconnect("a reconnect attempt while the browser is up", tick = ::idle) {
            server.timeline.any { "connect refused" in it }
        }
        assertTrue(changes.isEmpty())
        page.goBack()
        settleHandoff()
        assertSame(cached, vitroView(page).dashboard)
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        assertEquals(View.GONE, fallback.pages.single().view.visibility)
        assertEquals(listOf(false), changes)
        refusedTries(1)
        assertEquals("the next try that fails is the same loss", listOf(false), changes)
    }

    @Test
    fun aLossKnownBeforeTheBrowserIsReportedAgainOnTheWayBack() {
        // The browser speaks for the connection while it's in front, so the panel may have heard otherwise since.
        val changes = mutableListOf<Boolean>()
        val page = listenToDashboard(changes)
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("lost") { changes.isNotEmpty() }
        page.load("$base/config/blueprint/import")
        idle()
        assertEquals(listOf(false), changes)
        page.goBack()
        settleHandoff()
        assertEquals(listOf(false, false), changes)
    }

    @Test
    fun anUnreachableServerStopsThePageAsFailed() {
        server.refuseConnections = true
        val page = openPage(vitro())
        page.load("$base/wall-test/living")
        awaitMain("failed stop") { host.pageStops.contains(false) }
        assertTrue(host.messages("ready").isEmpty())
        assertEquals(0, host.firstPaints.get())
    }

    @Test
    fun aLostConnectionAfterTheFallbackTookOverDoesNotFailItsPage() {
        // The dashboard's connection fails only after the page moved on to a fallback page: that page isn't failed.
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val engine = VitroEngine(
            fallback = fallback,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = { attempts.incrementAndGet(); throw java.io.IOException("Connection refused") },
        ).also { engines += it }
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        page.load("$base/config/blueprint/import") // before the main thread hears of the failure
        awaitMain("the connection was tried") { attempts.get() >= 1 }
        Thread.sleep(100)
        idle()
        assertFalse(host.pageStops.toString(), host.pageStops.contains(false))
    }

    @Test
    fun aNavigationQueuedBeforeTheActivityWentAwayStartsNothing() {
        val page = openPage(vitro())
        page.close()
        page.load("$base/wall-test/living")
        idle()
        assertTrue("no connection for a disposed page", server.connectUrls.isEmpty())
        val client = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page)
        assertNull(client)
    }

    // ---- Messages from the host and Page API ----

    @Test
    fun hostMessagesConfigureTheHeaderAndNavigate() {
        val page = readyPage()
        val vv = vitroView(page)

        page.post(JSONObject().put("type", "config").put("config", JSONObject().put("hideHeader", false)))
        idle()
        assertFalse(vv.hideHeader)

        // The port's own post() takes the same messages (the web extension side).
        host.ports[0].post(JSONObject().put("type", "navigate").put("url", "$base/wall-test/wall"))
        idle()
        assertEquals(1, vv.currentViewIndex)
        assertEquals("view", host.messages("ready").last().getString("why"))

        host.ports[0].post(JSONObject().put("type", "unknown"))
        host.ports[0].post(JSONObject().put("type", "navigate")) // no url
        idle()
        assertEquals(1, vv.currentViewIndex)
    }

    @Test
    fun reloadFetchesTheDashboardAgain() {
        val page = readyPage()
        page.reload()
        awaitMain("refetch") { server.commands("lovelace/config").size == 2 }
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun goBackReturnsToThePreviousViewAddress() {
        val page = readyPage()
        page.load("$base/wall-test/wall")
        host.pageStarts.clear()

        page.goBack()
        assertEquals(listOf("$base/wall-test/living"), host.pageStarts.toList())
        assertEquals(0, vitroView(page).currentViewIndex)
    }

    @Test
    fun aNavigateActionWithNavigationReplaceLeavesNoStepInTheHistory() {
        // HA's navigate(path, {replace: true}): back skips the view the action left (#799 review).
        val page = readyPage()
        val vv = vitroView(page)
        page.load("$base/wall-test/wall")
        idle()
        val ctx = vv.cardContext(testTheme(), viewIndex = 0)!!
        val replace = ActionConfig.parse(JSONObject("""{"action": "navigate", "navigation_path": "/wall-test/living", "navigation_replace": true}"""))
        assertTrue(replace.replace)
        ctx.performAction(replace, null)
        idle()
        assertEquals(0, vv.currentViewIndex)
        host.pageStarts.clear()
        page.goBack()
        idle()
        // The view before it is the one on screen (the replace landed there), so Back has nothing to load (#1001). HA's
        // browser history is [living, living] then: its Back lands on the same URL, and the view doesn't change either.
        assertEquals("back goes past the replaced view; the one before it is on screen already", emptyList<String>(), host.pageStarts.toList())
        assertEquals(0, vv.currentViewIndex)
        assertFalse("nothing older", page.canGoBack)

        // Without it, the view left is a step back.
        page.load("$base/wall-test/wall")
        idle()
        ctx.performAction(ActionConfig.parse(JSONObject("""{"action": "navigate", "navigation_path": "/wall-test/living"}""")), null)
        idle()
        host.pageStarts.clear()
        page.goBack()
        idle()
        assertEquals(listOf("$base/wall-test/wall"), host.pageStarts.toList())
    }

    @Test
    fun viewsHiddenFromTheSignedInUserHaveNoTabUnlessOnScreen() {
        // HA's hui-root: `visible: false` and a `visible` list without this user hide the tab (not the view: its path
        // still opens it, and then its tab shows), and a dashboard with no view path opens the first visible view.
        server.dashboardConfig = JSONObject(
            """{"views": [
              {"title": "Secret", "path": "secret", "visible": false, "cards": [{"type": "markdown", "content": "s"}]},
              {"title": "Theirs", "path": "theirs", "visible": [{"user": "someone-else"}], "cards": [{"type": "markdown", "content": "t"}]},
              {"title": "Living", "path": "living", "cards": [{"type": "markdown", "content": "l"}]},
              {"title": "Mine", "path": "mine", "visible": [{"user": "wall-user"}], "cards": [{"type": "markdown", "content": "m"}]},
              {"title": "Detail", "path": "detail", "subview": true, "cards": [{"type": "markdown", "content": "d"}]}
            ]}""",
        )
        val page = openPage(vitro())
        page.load("$base/wall-test")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(page)
        assertEquals("the first view visible to this user", 2, vv.currentViewIndex)
        vv.hideHeader = false
        idle()
        fun tab(index: Int): View? = (0 until vv.childCount).asSequence()
            .flatMap { vv.getChildAt(it).let { c -> if (c is android.view.ViewGroup) c.allViews() else sequenceOf(c) } }
            .firstOrNull { it.tag == index && it.isClickable }
        assertEquals(View.GONE, tab(0)!!.visibility)
        assertEquals(View.GONE, tab(1)!!.visibility)
        assertEquals(View.VISIBLE, tab(2)!!.visibility)
        assertEquals(View.VISIBLE, tab(3)!!.visibility)
        assertNull("a subview never has a tab", tab(4))

        // Its path still opens a hidden view, and its tab shows while it's on screen.
        page.load("$base/wall-test/secret")
        idle()
        assertEquals(0, vv.currentViewIndex)
        assertEquals(View.VISIBLE, tab(0)!!.visibility)
        tab(2)!!.performClick()
        idle()
        assertEquals(View.GONE, tab(0)!!.visibility)
    }

    @Test
    fun aViewWithoutATitleFollowsThePanelsTitleWhenItChanges() {
        server.dashboardConfig = JSONObject("""{"title":"Old title","views":[{"path":"living","cards":[]}]}""")
        server.panelTitles = mapOf("wall-test" to "Family room")
        val vv = vitroView(readyPage())
        vv.hideHeader = false
        fun shown(title: String) = vv.allViews().filterIsInstance<android.widget.TextView>().any { it.text == title }
        awaitMain("the panel title from get_panels") { shown("Family room") }
        val built = vv.viewCache[vv.currentViewIndex]
        server.panelTitles = mapOf("wall-test" to "Upstairs")
        server.pushPanelsUpdated()
        awaitMain("the new panel title") { shown("Upstairs") }
        assertSame(built, vv.viewCache[vv.currentViewIndex])
    }

    @Test
    fun viewTabsShowTheIconAloneUnlessTheViewAsksForItsTitleToo() {
        // HA's hui-root: a view with an icon has an icon-only tab (the title is its label), `show_icon_and_title` adds
        // the title, and a view with neither shows "Unnamed view".
        server.dashboardConfig = JSONObject(
            """{"views": [
              {"title": "Home", "path": "home", "icon": "mdi:home", "cards": [{"type": "markdown", "content": "h"}]},
              {"title": "Lights", "path": "lights", "icon": "mdi:lightbulb", "show_icon_and_title": true, "cards": [{"type": "markdown", "content": "l"}]},
              {"title": "Garden", "path": "garden", "cards": [{"type": "markdown", "content": "g"}]},
              {"path": "nameless", "cards": [{"type": "markdown", "content": "n"}]}
            ]}""",
        )
        val page = openPage(vitro())
        page.load("$base/wall-test")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(page)
        vv.hideHeader = false
        idle()
        fun tab(index: Int): android.view.ViewGroup = (0 until vv.childCount).asSequence()
            .flatMap { vv.getChildAt(it).let { c -> if (c is android.view.ViewGroup) c.allViews() else sequenceOf(c) } }
            .first { it.tag == index && it.isClickable } as android.view.ViewGroup
        fun shown(index: Int): List<String> = tab(index).allViews().filter { it.visibility == View.VISIBLE }.mapNotNull {
            when (it) {
                is dev.glassworks.engine.vitro.ui.MdiIconView -> "icon"
                is android.widget.TextView -> it.text.toString()
                else -> null
            }
        }.toList()
        assertEquals(listOf("icon"), shown(0))
        assertEquals("the icon-only tab is named for TalkBack", "Home", tab(0).contentDescription)
        assertEquals(listOf("icon", "Lights"), shown(1))
        assertEquals(listOf("Garden"), shown(2))
        assertEquals(listOf("Unnamed view"), shown(3))
    }

    @Test
    fun logLinesLeaveOutQueriesAndProxiedPaths() {
        assertEquals("http://…/auth/…?…", forLog("http://192.0.2.10:8123/auth/authorize?client_id=a&state=secret"))
        // No Home Assistant address either: an origin, a host or an IP a connection error names.
        assertEquals("Unable to resolve host \"…\": No address", forLog("Unable to resolve host \"homeassistant.local\": No address"))
        assertEquals("failed to connect to …/… (port 8123)", forLog("failed to connect to ha.example/192.0.2.10 (port 8123)"))
        assertEquals("connect to … refused", forLog("connect to fd00::12:8123 refused"))
        assertEquals("Closed by Home Assistant", forLog("Closed by Home Assistant"))
        assertEquals("Starting Vitro 0.0.1", forLog("Starting Vitro 0.0.1"))
        assertEquals("[3] GET /api/… -> 200", forLog("[3] GET /api/states/sensor.private_thing -> 200"))
        assertEquals("GET /__vitro/island/… -> 200", forLog("GET /__vitro/island/s0123abcd -> 200"))
        // Never the island server's capability, wherever it is in a line.
        assertEquals("GET /…/__vitro/island/… -> 200", forLog("GET /0123456789abcdef0123456789abcdef/__vitro/island/s0123abcd -> 200"))
        assertEquals("refused: /…/local/… (x)", forLog("refused: /0123456789ABCDEF0123456789abcdef/local/card.js (x)"))
        assertEquals("Connection reset", forLog("Connection reset"))
    }

    @Test
    fun backFollowsTabTapsAndLoadsInTheOrderTheyHappened() {
        val page = readyPage()
        val vv = vitroView(page)
        vv.hideHeader = false
        // A tab tap after the load: back returns to the tab's previous view first, not the older load.
        val wallTab = vv.allViews().first { it.tag == 1 && it.isClickable }
        wallTab.performClick()
        idle()
        assertEquals(1, vv.currentViewIndex)
        page.goBack()
        idle()
        assertEquals(0, vv.currentViewIndex)
        // A reload keeps the tab now shown, not the one the route was loaded with.
        wallTab.performClick()
        idle()
        val readies = host.messages("ready").size
        page.reload()
        awaitMain("the reloaded config is on screen") { host.messages("ready").size > readies }
        assertEquals(1, vv.currentViewIndex)
    }

    private fun android.view.ViewGroup.allViews(): Sequence<View> = sequence {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            yield(c)
            if (c is android.view.ViewGroup) yieldAll(c.allViews())
        }
    }

    @Test
    fun captureWithoutALayoutGivesNull() {
        val page = readyPage()
        var called = false
        var bitmap: Bitmap? = null
        page.capture { called = true; bitmap = it }
        idle()
        assertTrue(called)
        assertNull(bitmap) // the view has no size here
    }

    /**
     * #1905: a doorbell notification's view that Vitro leaves to Home Assistant's frontend, opened over the native
     * dashboard. The core asks the page for a picture as the change starts (MainActivity.holdPage) and keeps it on screen,
     * with its loading bar, until the new page says it's ready. Vitro had already put the fallback in front, which hadn't
     * painted, so it answered null, and the core covered the panel with its full "Connecting to Home Assistant" screen
     * for as long as HA's frontend took to load in the fallback's fresh session (the emulator: 1.1–1.7 s; a panel, more).
     * The picture is the native dashboard as it was, until the fallback paints; then the fallback's own.
     */
    @Test
    fun aPageHandedToTheFallbackIsCapturedAsTheDashboardItLeftUntilItPaints() {
        // A page that hasn't painted (the fake's paint is the test's to send): the native view covers it till then (#1892).
        val unpainted = RecordingEngine(paints = false)
        val page = readyPage(vitro(unpainted))
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        page.view.layout(0, 0, 800, 600)
        idle()

        page.load("$base/todo")
        idle()
        val fp = unpainted.pages.single()
        assertEquals("the fallback is in front", View.VISIBLE, fp.view.visibility)
        assertEquals("under the native view, still covering it", View.VISIBLE, vitroView(page).visibility)
        var asked = 0
        var held: Bitmap? = null
        page.capture { asked++; held = it }
        idle()
        assertEquals(1, asked)
        assertNotNull("a picture of the dashboard the page left, not null (the core's connecting screen)", held)
        assertEquals(800, held!!.width)
        assertEquals(600, held!!.height)

        // Once HA's page has painted, its own picture.
        val painted = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        fp.picture = painted
        unpainted.opens.single().host.run { onFirstPaint(); readyPage("$base/todo") }
        idle()
        var after: Bitmap? = null
        page.capture { after = it }
        idle()
        assertSame(painted, after)
    }

    @Test
    fun aPageTheFallbackShowsAfterAnotherIsNotCapturedAsTheDashboard() {
        // Fallback to fallback: no native dashboard was on screen, so no picture of one (the fallback hasn't painted).
        val page = readyPage()
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        page.view.layout(0, 0, 800, 600)
        page.load("$base/todo")
        idle()
        page.capture { }
        idle()
        page.load("$base/logbook?area_id=kitchen")
        idle()
        var called = false
        var pic: Bitmap? = null
        page.capture { called = true; pic = it }
        idle()
        assertTrue(called)
        assertNull("no stale picture of the dashboard for a second page", pic)
    }

    @Test
    fun restartReconnectsToTheCurrentAddress() {
        val page = readyPage()
        val session = vitroView(page).session!!
        val before = session.connection()
        assertTrue("the same while it lasts", before != null && before == session.connection())
        page.restart()
        awaitMain("second connection") { server.commands("auth").size == 2 }
        assertEquals(2, server.connectUrls.size)
        assertTrue("another one for whoever asked on the first", session.connection() != before)
    }

    @Test fun aPageKnowsTheWebContextItOpenedWith() {
        val file = activity.getSharedPreferences("homes", 0)
        file.edit().putString("web_context:", "1:made-up").commit()
        val session = vitroView(readyPage()).session!!
        file.edit().putString("web_context:", "2:next").commit()
        assertEquals("made-up", session.pageContext)
    }

    /** The same Home Assistant after a restart: its release is known again as it signs in, and nothing is drawn again for it. */
    @Test
    fun aRestartKeepsTheViewAndItsDialogOnEveryRelease() {
        for (version in listOf("2026.12.4", "2027.1.0")) {
            server.haVersion = version
            server.haConfig.put("version", version)
            val connected = server.commands("auth").size
            host.portMessages.clear() // [readyPage] waits for this page's own, not the round's before
            val page = readyPage()
            val view = vitroView(page)
            view.openMoreInfo("light.lounge_lamp")
            idle()
            val sheet = view.openSheet
            val rebuilds = view.localeRebuilds
            server.holdTypes += "get_config"
            page.restart()
            awaitMain("second connection") { server.commands("auth").size == connected + 2 }
            idle()
            server.release("get_config")
            awaitMain("the config") { view.session!!.haConfig().has("version") }
            idle()
            assertEquals(version, rebuilds, view.localeRebuilds)
            assertTrue("$version: the same dialog", sheet != null && sheet === view.openSheet)
            page.close()
        }
    }

    @Test
    fun aDialogOpenThroughARestartIsFollowedOnTheNewConnection() {
        val page = readyPage()
        val power = "sensor.unreferenced_power"
        fun asked() = server.commands("subscribe_entities").count { m -> m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).any { a.getString(it) == power } } == true }
        vitroView(page).openMoreInfo(power)
        awaitMain("followed") { asked() == 1 }
        page.restart()
        awaitMain("second connection") { server.commands("auth").size == 2 }
        assertNotNull("the dialog stays", vitroView(page).openSheet)
        awaitMain("followed on it") { asked() == 2 }
    }

    /** A dialog of [id], open while the page restarts, and closed (off the screen, and its follow over) once [then]. */
    private fun closedAfterARestart(id: String, before: () -> Unit, then: (VitroView) -> Unit): VitroView {
        val page = readyPage(vitro().also { it.configRetryMs = longArrayOf(2_000, 2_000, 2_000) })
        val view = vitroView(page)
        view.openMoreInfo(id)
        awaitMain("its state") { view.store[id] != null }
        before()
        page.restart()
        then(view)
        assertNotNull(view.openSheet)
        view.closeMoreInfo()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNull(view.openSheet)
        return view
    }

    private fun asksFor(id: String) = server.commands("subscribe_entities").count { m -> m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).any { a.getString(it) == id } } == true }

    @Test
    fun aDialogClosedBeforeTheRestartedConnectionIsUpLeavesNothingFollowed() {
        val power = "sensor.unreferenced_power"
        val view = closedAfterARestart(power, before = { server.refuseConnections = true }) { idle() }
        server.refuseConnections = false
        awaitMain("the dashboard again") { view.store["light.lounge_lamp"] != null && server.commands("auth").size == 2 }
        idle()
        assertEquals("only before the restart", 1, asksFor(power))
        assertNull(view.store[power])
    }

    @Test
    fun aDialogClosedBeforeTheRestartedDashboardIsThereLeavesItsLightAlone() {
        val lamp = "light.lounge_lamp"
        val view = closedAfterARestart(lamp, before = { server.configError = "home_assistant_error" }) { shown ->
            awaitMain("the dialog's own answer") { server.commands("auth").size == 2 && asksFor(lamp) == 2 && shown.store[lamp] != null }
        }
        assertNotNull("its card still shows it", view.store[lamp])
        server.configError = null
        awaitMain("the dashboard's own") { asksFor(lamp) >= 3 }
        idle()
        assertNotNull(view.store[lamp])
    }

    @Test
    fun aRestartTellsTheIslandsTheOldConnectionWentBeforeTheNewOneIsUp() {
        val page = readyPage()
        awaitMain("connected") { server.commands("auth").size == 1 }
        // A web island's view of the connection (VitroCardContext.watchConnection), as a card built now gets it.
        val ctx = vitroView(page).cardContext(testTheme(), viewIndex = 0)!!
        val heard = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        ctx.watchConnection { heard += it }
        assertTrue("up before the restart", ctx.haConnected())
        page.restart()
        // The old client's own disconnect is dropped as stale: the restart itself says the connection went.
        // The new client may already be up by now (the fake answers at once): the first edge is the down one.
        assertEquals(false, heard.first())
        awaitMain("second connection") { server.commands("auth").size == 2 && heard.size == 2 }
        assertEquals("then up on the new client, where the islands start their subscriptions again", listOf(false, true), heard.toList())
        assertTrue(ctx.haConnected())
    }

    @Test
    fun viewAddressesJoinOriginDashboardAndView() {
        assertEquals("$base/wall-test/living", buildViewUrl("$base/", "wall-test", "living"))
        for (path in listOf("Küche plan", "K%C3%BCche%20plan")) {
            val url = buildViewUrl(base, "wall-test", path)!!
            assertEquals("$base/wall-test/K%C3%BCche%20plan", url)
            assertEquals("wall-test" to "Küche plan", LovelaceParser.parseRoute(url))
        }
        assertEquals("wall-test" to "Upper%20floor", LovelaceParser.parseRoute("$base/wall-test/Upper%2520floor"))
        assertEquals("$base/lovelace/0", buildViewUrl(base, null, "0"))
        assertEquals("$base/lovelace/0", buildViewUrl(base, "  ", "0"))
        // Single-view summary panels have no view path and preserve their original query string as HA does.
        assertEquals("$base/light", buildViewUrl("$base/", "light", "0"))
        assertEquals("$base/light", buildViewUrl("$base/", "light", "0", "$base/light"))
        assertEquals("$base/light?historyBack=1", buildViewUrl("$base/", "light", "0", "$base/light?historyBack=1"))
        assertEquals("$base/climate?historyBack", buildViewUrl("$base/", "climate", "0", "$base/climate?historyBack"))
        assertEquals("$base/energy/electricity", buildViewUrl("$base/", "energy", "electricity", "$base/energy"))
        assertEquals("$base/energy/electricity?historyBack=1&backPath=/home",
            buildViewUrl("$base/", "energy", "electricity", "$base/energy?historyBack=1&backPath=/home"))
        // The rest of an address under the view it opens stays; another view's doesn't.
        assertEquals("$base/wall-test/living/logs", buildViewUrl(base, "wall-test", "living", "$base/wall-test/living/logs?x=1#a"))
        assertEquals("$base/wall-test/K%C3%BCche%20plan/a%20b", buildViewUrl(base, "wall-test", "Küche plan", "$base/wall-test/K%C3%BCche%20plan/a%20b"))
        assertEquals("$base/wall-test/kitchen", buildViewUrl(base, "wall-test", "kitchen", "$base/wall-test/living/logs"))
        assertEquals("$base/wall-test/living", buildViewUrl(base, "wall-test", "living", "$base/other/living/logs"))
        assertEquals("$base/wall-test/living", buildViewUrl(base, "wall-test", "living", "http://192.0.2.7:8123/wall-test/living/logs"))
        assertEquals("$base/light", buildViewUrl(base, "light", "0", "$base/light/0/x"))
        assertNull(buildViewUrl(null, "wall-test", "living"))
        assertNull(buildViewUrl("", "wall-test", "living"))
        // And the parser reads it back.
        assertEquals("wall-test" to "living", LovelaceParser.parseRoute(buildViewUrl(base, "wall-test", "living")!!))
    }

    // ---- WebIslandCardView ----

    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun cardContext(
        dark: Boolean = true,
        resources: List<LovelaceResource> = emptyList(),
        token: String? = FakeHaServer.TOKEN,
        navigate: (String) -> Unit = {},
        navigateReplace: (String) -> Unit = navigate,
        store: EntityStore = EntityStore(),
        user: JSONObject = JSONObject(),
        needsFrontend: (CardConfig, List<String>, List<String>) -> Unit = { _, _, _ -> },
    ) = VitroCardContext(
        context = activity,
        haBase = base,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark),
        resources = resources,
        accessToken = { token },
        haConfig = { JSONObject().put("location_name", "Test Home") },
        callService = { _, _, _, _ -> },
        navigate = navigate,
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        haUser = { user },
        needsFrontend = needsFrontend,
        navigateReplace = navigateReplace,
    )

    private fun islandCard() = LovelaceParser.parseCard(
        JSONObject("""{"type": "custom:acme-floorplan-card", "rooms": [{"name": "Lounge", "lights": ["light.lounge_lamp"]}]}"""),
    )

    @Test
    fun decodeInlineModuleReadsABase64DataUri() {
        val src = "export const hi = () => 'héllo ✓';"
        assertEquals(src, WebIslandCardView.decodeInlineModule("data:text/javascript;base64," + b64(src)))
        assertEquals(src, WebIslandCardView.decodeInlineModule("data:text/javascript;charset=utf-8;base64," + b64(src)))
        // The scheme and the base64 marker are case-insensitive.
        assertEquals(src, WebIslandCardView.decodeInlineModule("DATA:text/javascript;BASE64," + b64(src)))
        // A base64 body wrapped over several lines still decodes.
        assertEquals(src, WebIslandCardView.decodeInlineModule("data:text/javascript;base64," + b64(src).chunked(8).joinToString("\n")))
    }

    @Test
    fun decodeInlineModuleReadsAPercentEncodedDataUri() {
        assertEquals("console.log('hi');", WebIslandCardView.decodeInlineModule("data:text/javascript,console.log(%27hi%27)%3B"))
    }

    @Test
    fun decodeInlineModuleIgnoresNormalUrlsAndBrokenOnes() {
        assertNull(WebIslandCardView.decodeInlineModule("/hacsfiles/acme/acme-card.js"))
        assertNull(WebIslandCardView.decodeInlineModule("$base/local/card.js"))
        assertNull(WebIslandCardView.decodeInlineModule(""))
        assertNull(WebIslandCardView.decodeInlineModule("data:text/javascript;base64")) // no comma
        assertNull(WebIslandCardView.decodeInlineModule("data:text/javascript;base64,@@@@")) // not base64
    }

    @Test
    fun islandHtmlCarriesTheThemeTheBridgeAndTheConfig() {
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())

        assertTrue(html.startsWith("<!DOCTYPE html>"))
        // The theme as CSS variables, declared as HA's page declares them (its own, then the theme's), so a web card
        // matches the native ones: the island's browser resolves them as HA's does.
        assertTrue(html.contains(":root {"))
        assertTrue(html.contains("--primary-color: var(--ha-color-primary-40);"))
        assertTrue(html.contains("--primary-background-color: #111;"))
        assertTrue(html.contains("--rgb-primary-color: 0, 154, 199;"))
        assertTrue(html.contains("--mdc-theme-primary: var(--primary-color);"))
        // hass.callWS goes over the loopback WebSocket bridge, and states are watched through a proxy.
        assertTrue(html.contains("callWS(msg)"))
        assertTrue(html.contains("sendBridge({ type: 'callWs', id, msg: msg || {} }, id)"))
        // A call that can't go out soon is rejected and leaves the queue, never sent much later.
        assertTrue(html.contains("reject(new Error('Not connected'));"))
        assertTrue(html.contains("const QUEUED_CALL_MS = 5000;"))
        // A new states object (a proxy over a copy) after every change, as HA's frontend hands cards (#885).
        assertTrue(html.contains("if (!statesView) statesView = new Proxy(Object.assign({}, rawStates), statesHandler);"))
        assertTrue(html.contains("const h = Object.assign({}, hassBase, { states: currentStates(), connected: haConnected });"))
        assertEquals("snapshot, patch and icons each start a new states object", 3, Regex("^\\s+statesView = null;", RegexOption.MULTILINE).findAll(html).count())
        assertTrue(html.contains("sendBridge({ type: 'watch', entity_id: prop })"))
        // hass.callService is HA's call_service over the same bridge, so its promise carries HA's answer.
        assertTrue(html.contains("const msg = { type: 'call_service', domain, service, service_data: data || {} };"))
        // A call that went out on a socket that closed is rejected, not left hanging.
        assertTrue(html.contains("entry.reject(new Error('Connection lost'))"))
        // An action with a confirmation is asked natively.
        assertTrue(html.contains("sendBridge({ type: 'action', action, entity: entity || '' })"))
        assertTrue(html.contains("/__vitro/ws/"))
        assertTrue(html.contains("m.type === 'patch'"))
        assertTrue(html.contains("m.type === 'wsReply'"))
        assertTrue(html.contains("sendBridge({ type: 'moreInfo', entity_id: id })"))
        // With the card's min-content once a container asks for it (a layout-card grid's `1fr` column).
        assertTrue(html.contains("const msg = minW >= 0 ? { type: 'resize', height: h, minWidth: minW } : { type: 'resize', height: h };"))
        // And how far the card runs past its end (#1296), which the island's view reaches.
        assertTrue(html.contains("msg.overflowEnd = end;"))
        // And past the bottom of a fixed grid slot, which the island's view reaches below it.
        assertTrue(html.contains("msg.overflowBottom = bottom;"))
        // The card element, its config, hass.config and the token.
        assertTrue(html.contains("const tag = \"acme-floorplan-card\";"))
        assertTrue(html.contains("const cfg = {"))
        assertTrue(html.contains("\"rooms\""))
        assertTrue(html.contains("let haConfig = {\"location_name\":\"Test Home\"};"))
        assertTrue(html.contains("let accessToken = \"test-token\";"))
        assertTrue(html.contains("themes: { darkMode: true, default_theme: "))
        // The HA shims, instead of HA's frontend.
        assertTrue(html.contains("customElements.define('ha-card'"))
        assertTrue(html.contains("customElements.define('ha-icon'"))
        assertTrue(html.contains("window.loadCardHelpers"))
    }

    @Test
    fun islandHtmlFollowsTheLightTheme() {
        val html = WebIslandCardView.buildIslandHtml(cardContext(dark = false), islandCard())
        assertTrue(html.contains("--primary-background-color: #fafafa;"))
        assertTrue(html.contains("themes: { darkMode: false, default_theme: "))
    }

    @Test
    fun islandHtmlWithoutATokenHasAnEmptyOne() {
        val html = WebIslandCardView.buildIslandHtml(cardContext(token = null), islandCard())
        assertTrue(html.contains("let accessToken = \"\";"))
    }

    @Test
    fun islandHtmlInlinesDecodedModulesAndEscapesAScriptEnd() {
        val inline = "console.log(\"</script>\"); export const marker = \"inline-island-test\";"
        val resources = listOf(
            LovelaceResource("data:text/javascript;base64," + b64(inline), "module"),
            LovelaceResource("/local/island.css", "css"),
            LovelaceResource("/hacsfiles/acme/acme-card.js", "module"),
            LovelaceResource("/local/legacy.js", "js"),
        )
        val html = WebIslandCardView.buildIslandHtml(cardContext(resources = resources), islandCard())

        // The decoded module is in the page, in its own module script.
        assertTrue(html.contains("<script type=\"module\">\nconsole.log("))
        assertTrue(html.contains("export const marker = \"inline-island-test\";"))
        assertFalse("the base64 itself is not left in the page", html.contains(b64(inline)))
        // A `</script>` inside it cannot end the script early.
        assertTrue(html.contains("console.log(\"<\\/script>\")"))
        assertFalse(html.contains("console.log(\"</script>\")"))
        // Normal resources keep their kind.
        assertTrue(html.contains("rel=\"stylesheet\" href="))
        assertTrue(html.contains("island.css"))
        assertTrue(html.contains("<script type=\"module\" async src="))
        assertTrue(html.contains("acme-card.js"))
        assertTrue(html.contains("<script src="))
        assertTrue(html.contains("legacy.js"))
    }

    @Test
    fun islandResourceUrlsAreHtmlAttributesNotJsonStrings() {
        val resources = listOf(
            LovelaceResource("/local/custom-card.js", "module"),
            LovelaceResource("/local/legacy.js", "js"),
            LovelaceResource("/local/a.css?v=1&b=\"x\"", "css"),
        )
        val html = WebIslandCardView.buildIslandHtml(cardContext(resources = resources), islandCard())
        assertTrue(html.contains("<script type=\"module\" async src=\"/local/custom-card.js\"></script>"))
        assertTrue(html.contains("<script src=\"/local/legacy.js\"></script>"))
        assertTrue(html.contains("href=\"/local/a.css?v=1&amp;b=&quot;x&quot;\""))
        assertFalse(html.contains("\\/local\\/"))
    }

    /**
     * #799 (Greptile): the island server's capability is a path, so every address the page builds for the proxy and
     * the bridge starts with it; a resource on another site, or on HA's own origin, is as written. The page never names
     * its own address to another origin, and a card's `navigate` or link never hands HA a path with the capability.
     */
    @Test
    fun theIslandPageBuildsItsAddressesUnderTheCapability() {
        val cap = "/0123456789abcdef0123456789abcdef"
        val resources = listOf(
            LovelaceResource("/local/custom-card.js", "module"),
            LovelaceResource("/hacsfiles/acme/acme-card.js?hacstag=1", "module"),
            LovelaceResource("/local/legacy.js", "js"),
            LovelaceResource("/local/island.css", "css"),
            LovelaceResource("https://cdn.example/card.js", "module"),
            LovelaceResource("//cdn.example/other.js", "module"),
        )
        val html = WebIslandCardView.buildIslandHtml(cardContext(resources = resources), islandCard(), slotId = "s1", base = cap)
        assertTrue(html.contains("<meta name=\"referrer\" content=\"same-origin\">"))
        assertTrue(html.contains("const VITRO_BASE = \"$cap\";"))
        // Card resources on Home Assistant: under the capability.
        assertTrue(html.contains("<script type=\"module\" async src=\"$cap/local/custom-card.js\"></script>"))
        assertTrue(html.contains("<script type=\"module\" async src=\"$cap/hacsfiles/acme/acme-card.js?hacstag=1\"></script>"))
        assertTrue(html.contains("<script src=\"$cap/local/legacy.js\"></script>"))
        assertTrue(html.contains("<link rel=\"stylesheet\" href=\"$cap/local/island.css\">"))
        // On another site: as written (the capability never goes there).
        assertTrue(html.contains("src=\"https://cdn.example/card.js\""))
        assertTrue(html.contains("src=\"//cdn.example/other.js\""))
        // hass.callApi, fetchWithAuth and the bridge (and its retry) go under it too.
        assertTrue(html.contains("return fetch(VITRO_BASE + '/api/' + "))
        assertTrue(html.contains("path.startsWith('/') && !path.startsWith('//') ? VITRO_BASE + path : path"))
        assertTrue(html.contains("location.host + VITRO_BASE + '/__vitro/ws/' + \"s1\""))
        assertTrue(html.contains("fetch(VITRO_BASE + '/__vitro/ws/' + \"s1\""))
        // Every address the page writes for the island server: under VITRO_BASE, or HA's public files that need no
        // capability (icons, strings: kept across app starts in the browser's cache).
        for (m in Regex("""['"](/(?:api|local|hacsfiles|static|frontend_latest|media|__vitro/ws|__vitro/island)/)""").findAll(html)) {
            val before = html.substring(maxOf(0, m.range.first - 16), m.range.first)
            assertTrue("an address outside the capability: …$before${m.value}", before.endsWith("VITRO_BASE + ") || before.endsWith("startsWith(") ||
                before.endsWith("!path.startsWith("))
        }
        assertTrue(html.contains("fetch('/__vitro/icon/' + "))
        // A card's link or navigate never hands Home Assistant the capability, and the page keeps its own address.
        assertTrue(html.contains("vitroHaPath(u.pathname) + u.search + u.hash"))
        assertTrue(html.contains("history.replaceState(history.state, '', VITRO_PAGE)"))
        assertTrue(html.contains("navigateTo(vitroHaPath(p), "))

        // Without a server (tests, the page before it starts): the paths as they were.
        val plain = WebIslandCardView.buildIslandHtml(cardContext(resources = resources), islandCard())
        assertTrue(plain.contains("const VITRO_BASE = \"\";"))
        assertTrue(plain.contains("<script type=\"module\" async src=\"/local/custom-card.js\"></script>"))
    }

    @Test
    fun aFullViewportIslandFillsTheScreen() {
        val full = WebIslandCardView.buildIslandHtml(cardContext(), islandCard(), fillViewport = true)
        assertTrue(full.contains("height: 100vh; width: 100vw;"))
        assertTrue(full.contains("#mount { width: 100%; height: 100vh; }"))
        val inline = WebIslandCardView.buildIslandHtml(cardContext(), islandCard(), fillViewport = false)
        assertFalse(inline.contains("100vh"))
        assertFalse(inline.contains("100vw"))
    }

    /**
     * #839: a panel card sized as `calc(100vh - var(--header-height))` filled the screen but for 56 px, over white. In
     * the kiosk's HA the header is hidden and its height 0 (the GeckoView extension's `--header-height: 0px`), and the
     * view's background shows under a short card.
     */
    @Test
    fun anIslandHasNoHeaderHeightAndAFullViewportOneTheViewsBackground() {
        for (fill in listOf(true, false)) {
            val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard(), fillViewport = fill)
            val root = html.indexOf(":root { --header-height: 0px; }")
            assertTrue("fill=$fill", root > 0)
            // After the theme's own variables, so a theme that sets one doesn't put the strip back.
            assertTrue(root > html.indexOf("--primary-background-color: #111111;"))
        }
        val full = WebIslandCardView.buildIslandHtml(cardContext(), islandCard(), fillViewport = true)
        // In the theme's block, so a theme change restyles it; `html:root` outranks the page's later
        // `html, body { background: transparent }`, which it would otherwise lose to.
        val bg = full.indexOf("html:root { background-color: #111111; }")
        assertTrue(bg > 0)
        assertTrue(bg < full.indexOf("html, body { margin: 0; padding: 0; background: transparent;"))
        assertTrue(WebIslandCardView.buildIslandHtml(cardContext(dark = false), islandCard(), fillViewport = true)
            .contains("html:root { background-color: #fafafa; }"))
        val inline = WebIslandCardView.buildIslandHtml(cardContext(), islandCard(), fillViewport = false)
        // An inline one on a plain view paints the view's color (never half-transparent edges), before the page's own
        // transparent rule, which it outranks.
        val inlineBg = inline.indexOf("html:root { background-color: #111111; }")
        assertTrue("an inline island on a plain view paints its color", inlineBg > 0)
        assertTrue(inlineBg < inline.indexOf("html, body { margin: 0; padding: 0; background: transparent;"))
    }

    @Test
    fun anIslandViewHoldsOneChildAndSurvivesWithoutAWebView() {
        val island = WebIslandCardView(cardContext(), islandCard(), fillViewport = true)
        assertEquals(1, island.childCount)
        val child = island.getChildAt(0)
        // No island server or page opener in this fixture: the note naming the card.
        assertTrue(child is TextView && child.text.toString().contains("custom:acme-floorplan-card"))
    }

    @Test
    fun islandHtmlCarriesTheCustomCardRuntime() {
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        // loadCardHelpers for stack-in-card, auto-entities, mod-card and friends.
        assertTrue(html.contains("window.loadCardHelpers = () => Promise.resolve({"))
        assertTrue(html.contains("createCardElement: (c) => vitroCreateCardElement(c, 'card')"))
        assertTrue(html.contains("createHuiElement: (c) => vitroCreateCardElement(c, 'element')"))
        assertTrue(html.contains("importMoreInfoControl: () => Promise.resolve()"))
        assertFalse("built-in cards never render as fallback summaries in an island", html.contains("vitroFallbackCard"))
        assertTrue(html.contains("function vitroHaCardTag(type, suffix)"))
        assertTrue(html.contains("customElements.whenDefined(t)"))
        // The hass surface real cards read.
        assertTrue(html.contains("callApi: vitroCallApi"))
        assertTrue(html.contains("fetch(VITRO_BASE + '/api/' + String(path || '').replace(/^\\/+/, ''), init)"))
        assertTrue(html.contains("fetchWithAuth(path, init) {"))
        assertTrue(html.contains("localize: makeLocalize(),"))
        assertTrue(html.contains("formatEntityState: vitroFormatState"))
        assertTrue(html.contains("formatEntityAttributeValue: vitroFormatAttribute"))
        // hass.locale and hass.language are the user's (HaLocale): English and HA's defaults here.
        assertTrue(html.contains("""const haLocale = {"language":"en","number_format":"language","time_format":"language","date_format":"language","first_weekday":"language","time_zone":"local"};"""))
        assertTrue(html.contains("locale: haLocale,"))
        assertTrue(html.contains("language: haLocale.language,"))
        assertTrue(html.contains("<html lang=\"en\" dir=\"ltr\">"))
        assertTrue(html.contains("themes: {} },"))
        assertTrue(html.contains("const ANON_USER = { id: 'vitro', name: 'Panel', is_admin: false, is_owner: false };"))
        assertTrue(html.contains("user: ANON_USER,"))
        // HA's registries, asked for on a card's first read of one; and every state once a card walks them.
        assertTrue(html.contains("const registries = { entities: {}, devices: {}, areas: {}, floors: {} };"))
        // Each hass keeps the registries it was made with: a card comparing old and new sees a change.
        assertTrue(html.contains("const snapshot = Object.assign({}, registries);"))
        assertTrue(html.contains("return snapshot[key];"))
        assertTrue(html.contains("sendIfOpen({ type: 'registries' });"))
        assertTrue(html.contains("m.type === 'registries' && m.registries"))
        assertTrue(html.contains("ownKeys(target) {"))
        assertTrue(html.contains("sendIfOpen({ type: 'watchAll' });"))
        assertTrue("no lookup watch once it follows all", html.contains("if (walksAll || typeof prop !== 'string' || !prop.includes('.') || watchedSent.has(prop)) return;"))
        assertTrue(html.contains("data: { get access_token() { return accessToken; }, hassUrl: location.origin },"))
        // Navigation and actions go back over the bridge.
        assertTrue(html.contains("window.addEventListener('location-changed'"))
        assertTrue(html.contains("window.addEventListener('hass-navigate'"))
        assertTrue(html.contains("window.addEventListener('hass-action'"))
        assertTrue(html.contains("sendBridge({ type: 'navigate', path, replace: replace === true })"))
        // Resizes are debounced, and a 0 px measurement is sent only once the card rendered (island-hass.test.mjs).
        assertTrue(html.contains("timer = setTimeout(reportSize, Math.min(50, deadline - now));"))
        assertTrue(html.contains("if (h === 0 && !cardSettled) return;"))
        assertTrue(html.contains("if (h === lastH && minW === lastMin && end === lastEnd && bottom === lastBottom) return;"))
    }

    @Test
    fun anIslandNavigateWithReplaceLeavesNoStepInTheHistory() {
        val paths = mutableListOf<String>()
        val island = WebIslandCardView(cardContext(navigate = { paths += "push $it" }, navigateReplace = { paths += "replace $it" }), islandCard())
        val noReply: (JSONObject) -> Unit = { throw AssertionError("navigate needs no reply") }
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "/lovelace/energy").put("replace", true), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "/lovelace/1").put("replace", false), noReply)
        idle()
        assertEquals(listOf("replace /lovelace/energy", "push /lovelace/1"), paths)
    }

    @Test
    fun anIslandNavigateMessageGoesToVitrosNavigation() {
        val paths = mutableListOf<String>()
        val island = WebIslandCardView(cardContext(navigate = { paths += it }), islandCard())
        val noReply: (JSONObject) -> Unit = { throw AssertionError("navigate needs no reply") }
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "/lovelace/energy"), noReply)
        // Never the island's own page, and never an empty path.
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", "/__vitro/island/s1"), noReply)
        island.handleIslandMessage(JSONObject().put("type", "navigate").put("path", ""), noReply)
        idle()
        assertEquals(listOf("/lovelace/energy"), paths)
    }

    @Test
    fun anIslandThatCantMakeItsCardBecomesHasErrorCard() {
        // #885: a type its script no longer defines (better-thermostat-ui-card's old name) drew an empty page; HA's
        // createCardElement shows its error card. The page reports it, and the card becomes that error card.
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        assertTrue(html.contains("if (!customElements.get(tag)) {"))
        assertTrue(html.contains("vitroSay({ type: 'cardError', message: \"Custom element doesn't exist: \" + tag + '.', waiting: true });"))
        assertTrue("a setConfig that throws is reported too", html.contains("vitroSay({ type: 'cardError', message: String((e && e.message) || e) });"))

        // An administrator: HA's error card is titled for one.
        val island = WebIslandCardView(cardContext(user = JSONObject().put("id", "u1").put("is_admin", true)), islandCard())
        activity.setContentView(island)
        island.handleIslandMessage(
            JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: acme-floorplan-card."),
        ) { throw AssertionError("cardError needs no reply") }
        idle()
        val failure = island.failure
        assertTrue("the card failed with the page's error: $failure", failure is dev.glassworks.engine.vitro.cards.IslandCardError)
        assertEquals("Custom element doesn't exist: acme-floorplan-card.", failure?.message)
        val texts = ArrayList<String>()
        fun walk(v: View) {
            if (v is TextView) texts += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(island)
        assertTrue("HA's error card is in place: $texts", dev.glassworks.engine.vitro.ui.ErrorCardView.TITLE in texts)
    }

    private fun islandWithPage(user: JSONObject = JSONObject()): WebIslandCardView {
        val session = testSession(haUser = { user }, islandServer = vitro().islandServer, openIslandPage = { RecordingPage(activity) })
        return WebIslandCardView(testContext(activity, session = session), islandCard())
    }

    @Test
    fun anIslandWhoseScriptIsLateIsHasErrorCardUntilItComesAndTheCardAfter() {
        // #799 D6: HA's createCardElement shows its error card and rebuilds the card when the script defines it. The
        // island used to close its page at the first 4 s, so a slow first load stayed an error card.
        val island = islandWithPage(JSONObject().put("id", "u1").put("is_admin", true))
        activity.setContentView(island)
        val noReply: (JSONObject) -> Unit = { throw AssertionError("no reply") }
        island.handleIslandMessage(
            JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: acme-floorplan-card.").put("waiting", true), noReply,
        )
        idle()
        assertNull("not failed: the page waits for the script", island.failure)
        assertTrue(island.waitingForScript)
        assertTrue("HA's error card shows meanwhile", dev.glassworks.engine.vitro.ui.ErrorCardView.TITLE in texts(island))

        island.handleIslandMessage(JSONObject().put("type", "cardDefined"), noReply)
        idle()
        assertFalse(island.waitingForScript)
        assertFalse("the error card went", dev.glassworks.engine.vitro.ui.ErrorCardView.TITLE in texts(island))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(WebIslandCardView.SCRIPT_WAIT_MS + 1000))
        assertNull("the card it became stays", island.failure)
    }

    @Test
    fun anIslandWhoseScriptNeverComesIsHasErrorCardForGood() {
        val island = islandWithPage()
        activity.setContentView(island)
        island.handleIslandMessage(
            JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: acme-floorplan-card.").put("waiting", true),
        ) { throw AssertionError("no reply") }
        idle()
        assertNull(island.failure)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(WebIslandCardView.SCRIPT_WAIT_MS + 1000))
        val failure = island.failure
        assertTrue("given up: $failure", failure is dev.glassworks.engine.vitro.cards.IslandCardError)
        assertEquals("Custom element doesn't exist: acme-floorplan-card.", failure?.message)
    }

    @Test
    fun anEmptyIslandCardHasNoHeightAndALongOneGrowsToThreeScreens() {
        // #799 D8: a card that drew nothing kept 48 px (160 before it reported), and a long one was cut at 1200 CSS px.
        val ctx = cardContext()
        val island = WebIslandCardView(ctx, islandCard())
        assertEquals("nothing drawn: one pixel, so the page still reports", 1, island.islandHeightPx(0))
        assertEquals(ctx.px(10f), island.islandHeightPx(10))
        val screenCss = activity.resources.displayMetrics.heightPixels / ctx.dp
        val cap = maxOf(WebIslandCardView.MIN_CAP_CSS.toFloat(), screenCss * WebIslandCardView.MAX_SCREENS).toInt()
        assertEquals(Math.round(cap * ctx.dp), island.islandHeightPx(100_000))
        assertTrue("past the old 1200 px cap where the screen allows", island.islandHeightPx(cap) >= ctx.px(1200f))
    }

    private fun texts(root: View): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test
    fun anInlineIslandOnAPlainViewPaintsTheViewsColorAndOnAPicturePaintsThePicture() {
        // A transparent island's half-transparent edges came out light on the panel (Bubble Card's slider ends), and on
        // a picture the page showed Gecko's white canvas: it paints what lies under it itself.
        val plain = WebIslandCardView.themeCss(cardContext(), fillViewport = false)
        assertTrue(plain, plain.contains("html:root { background-color: #111111; }"))
        val picture = VitroCardContext(
            context = activity, haBase = base, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true, viewBackground = "center / cover no-repeat url('/local/wall.jpg') fixed"),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val css = WebIslandCardView.themeCss(picture, fillViewport = false)
        assertTrue(css, css.contains("background: center / cover no-repeat url('/local/wall.jpg') fixed; background-attachment: scroll;"))
    }

    @Test
    fun anIslandWatchesForHasElementsItLacksAndReportsThemOnce() {
        // A card that draws with HA's own elements (Better Thermostat's dial) is found by the page itself, never by a
        // list of cards: frontend-watch.js is inlined, as a classic script, before the card's own scripts.
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        assertTrue(html.contains("function vitroWatchFrontend(card, env) {"))
        assertTrue(html.contains("const VITRO_FRONTEND_TAG = /^(?:ha|hui|state|more-info)-"))
        // The report goes over the bridge, and the page says so on `window.__vitroIsland` (the parity harness's shot
        // waits for it there).
        assertTrue(html.contains("stopFrontendWatch = vitroWatchFrontend(cardEl, { report: (tags, cards) => vitroReportNeedsFrontend(tags, cards) });"))
        assertTrue(html.contains("vitroIslandState.needsFrontend = true;"))
        assertTrue(html.contains("vitroSay({ type: 'needsFrontend', tags, cards: cards || [] });"))
        assertTrue(html.contains("window.__vitroFrontendElement = (haTag, el) => {"))
        assertTrue(html.contains("const vitroIslandState = window.__vitroIsland = {"))
        assertTrue("the watch is defined before the card's scripts run", html.indexOf("function vitroWatchFrontend") < html.indexOf("<div id=\"mount\">"))
        assertFalse("nothing in it ends the script element", WebIslandCardView.FRONTEND_WATCH_JS.contains("</script", ignoreCase = true))

        // The native side keeps element names only, sorted and capped, and passes them on once.
        val reports = ArrayList<Triple<String, List<String>, List<String>>>()
        val ctx = cardContext(needsFrontend = { card, tags, owners -> reports += Triple(card.type, tags, owners) })
        val island = WebIslandCardView(ctx, islandCard())
        activity.setContentView(island)
        val msg = JSONObject().put("type", "needsFrontend")
            .put("tags", JSONArray(listOf("ha-control-circular-slider", "ha-big-number", "</script>", 7)))
            .put("cards", JSONArray(listOf("better-thermostat-normal-climate-card")))
        island.handleIslandMessage(msg) { throw AssertionError("needsFrontend needs no reply") }
        island.handleIslandMessage(msg) { throw AssertionError("needsFrontend needs no reply") }
        idle()
        assertEquals(
            "a card the island's config doesn't hold is never named",
            listOf(Triple(islandCard().type, listOf("ha-big-number", "ha-control-circular-slider"), emptyList<String>())),
            reports,
        )
        // A stack's inner card is named: it's in the island's config.
        reports.clear()
        val stack = LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:acme-stack-card", "cards": [{"type": "custom:better-thermostat-normal-climate-card", "entity": "climate.study"}]}""",
        ))
        val stacked = WebIslandCardView(ctx, stack)
        activity.setContentView(stacked)
        stacked.handleIslandMessage(msg) { throw AssertionError("needsFrontend needs no reply") }
        idle()
        assertEquals(listOf("custom:better-thermostat-normal-climate-card"), reports.single().third)
        assertEquals(WebIslandCardView.MAX_FRONTEND_TAGS, WebIslandCardView.frontendTags(JSONArray((1..40).map { "ha-x$it" })).size)
    }

    @Test
    fun theIslandsActionHandlerDropsGesturesItsBindingOrAScrollCancelled() {
        // #897's last round, checked in Chromium on the dumped page (a rebind to disabled leaves no tap behind; a hold
        // cancelled by a wheel fires nothing; a plain hold and tap still fire). Here: the lines that do it.
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        assertTrue(html.contains("if (prev && prev.pendingTaps) {"))
        assertTrue("every pending tap of the binding, not the last one", html.contains("handler.pendingTaps.add(id);"))
        assertTrue(html.contains("if (type !== 'mouseup' && type !== 'mouseout' && type !== 'touchcancel') this.scrolled = true;"))
        assertTrue(html.contains("if (ev.type === 'click' && this.scrolled) { this.scrolled = false; return; }"))
    }

    @Test
    fun islandHtmlShimsTheHaElementsUpstreamCardsUse() {
        val html = WebIslandCardView.buildIslandHtml(
            cardContext(resources = listOf(LovelaceResource("/hacsfiles/button-card/button-card.js", "module"))),
            islandCard(),
        )
        for (name in listOf(
            "ha-state-icon", "iron-icon", "ha-icon-button", "paper-icon-button", "ha-slider", "paper-slider",
            "ha-switch", "ha-relative-time", "ha-ripple", "ha-spinner", "ha-formfield", "ha-input", "mwc-menu",
            "mwc-list-item", "wa-tooltip",
        )) {
            assertTrue("defines $name", html.contains("vitroDefine('$name'"))
        }
        // wa-tooltip's content stays out of the drawing at rest: a shadow root with no slot.
        val tooltip = html.substring(html.indexOf("vitroDefine('wa-tooltip'")).substringBefore("\n});")
        assertTrue(tooltip, tooltip.contains("attachShadow") && !tooltip.contains("<slot"))
        // Defined only when the card bundle didn't bring its own, and before any card bundle loads:
        // mini-media-player extends customElements.get('paper-slider') at import time.
        assertTrue(html.contains("if (!customElements.get(name)) customElements.define(name, cls);"))
        assertTrue(html.indexOf("vitroDefine('paper-slider'") < html.indexOf("button-card.js"))
        assertTrue(html.indexOf("vitroDefine('paper-icon-button'") < html.indexOf("button-card.js"))
        // ha-slider and ha-icon-button are HA's (Web Awesome's slider and button in a shadow root), not a browser
        // <input type=range> or a light-DOM button; island-detect.e2e.test.mjs checks how they draw.
        assertTrue(html.contains("vitroDefine('ha-slider', VitroHaSlider);"))
        assertTrue(html.contains("vitroDefine('ha-icon-button', VitroHaIconButton);"))
        // ha-state-icon: explicit icon, then the entity's, then the domain's (HA's DEFAULT_DOMAIN_ICON for one it has
        // none for); with neither an icon nor a state object, nothing, as HA's.
        assertTrue(html.contains("if (!st) return '';"))
        assertTrue(html.contains("if (st.attributes && st.attributes.icon) return st.attributes.icon;"))
        assertTrue(html.contains("light: 'mdi:lightbulb'"))
        assertTrue(html.contains("return VITRO_DOMAIN_ICONS[domain] || 'mdi:bookmark';"))
        // ha-card carries HA's look in its own shadow root, so it holds inside a card's shadow root too.
        assertTrue(html.contains("root.innerHTML = '<slot></slot><style>' + HA_CARD_CSS + '</style>';"))
        assertFalse("no page rule for ha-card: it can't reach a card's shadow root", html.contains("ha-card { display: block;"))
        // Icon buttons draw an mdi path or an ha-icon in a plain round button.
        assertTrue(html.contains("border:0;background:transparent;color:inherit;cursor:pointer;padding:6px;display:inline-flex;align-items:center;justify-content:center;border-radius:50%"))
        assertTrue(html.contains("svg.setAttribute('viewBox', '0 0 24 24');"))
        // Sliders and switches wrap native inputs and bubble their events.
        assertTrue(html.contains("i.type = 'range';"))
        assertTrue(html.contains("i.type = 'checkbox';"))
        assertTrue(html.contains("new Event(type, { bubbles: true, composed: true })"))
        assertTrue(html.contains("new Event('change', { bubbles: true, composed: true })"))
        assertTrue(html.contains("if (abs < 45) return 'just now';"))
        // The original shims stay.
        assertTrue(html.contains("customElements.define('ha-card'"))
        assertTrue(html.contains("customElements.define('ha-icon'"))
    }

    @Test
    fun loadCardHelpersHandsOffNativeCardsThroughNeedsFrontend() {
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        assertFalse("vitroFallbackCard is removed", html.contains("vitroFallbackCard"))
        assertTrue(html.contains("function vitroHaCardTag(type, suffix)"))
        assertTrue(html.contains("const haTag = vitroHaCardTag(type, kind || 'card');"))
        assertTrue(html.contains("window.__vitroFrontendElement(haTag, el)"))
        // card-mod v4 bind_template awaits `hc-main $ hc-lovelace` matching location.pathname.
        assertTrue(html.contains("document.createElement('hc-lovelace')"))
        assertTrue(html.contains("lovelace.route = { prefix: '', path: (location.pathname || '').replace(/^\\/+/, '') }"))
    }

    private fun storeWith(vararg ids: String) = EntityStore().apply {
        val arr = org.json.JSONArray()
        for (id in ids) arr.put(JSONObject().put("entity_id", id).put("state", "on").put("attributes", JSONObject()))
        applyStatesArray(arr)
    }

    private fun islandWith(store: EntityStore, card: String) =
        WebIslandCardView(cardContext(store = store), LovelaceParser.parseCard(JSONObject(card)))

    @Test
    fun patchesReachEverySocketStillOpenForAnIslandAndRuntimeLookupsJoinTheSubscription() {
        val store = storeWith("light.lounge_lamp", "light.kitchen")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val watched = CopyOnWriteArrayList<String>()
            val ctx = VitroCardContext(
                context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                islandServer = server, openIslandPage = { RecordingPage(activity) }, watchEntity = { watched += it },
            )
            val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "light.lounge_lamp"}""")))
            @Suppress("UNCHECKED_CAST")
            val handler = (server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>).values.single()
            val older = CopyOnWriteArrayList<JSONObject>()
            val newer = CopyOnWriteArrayList<JSONObject>()
            val sendOlder: (JSONObject) -> Unit = { older += it }
            val sendNewer: (JSONObject) -> Unit = { newer += it }
            handler.onConnected(sendOlder)
            handler.onConnected(sendNewer) // a replacement connects before the old socket closes
            handler.onDisconnected(sendOlder)
            older.clear(); newer.clear()
            store.putLocal(EntityState("light.lounge_lamp", "off", emptyMap()))
            assertEquals("patch", newer.single().getString("type"))
            assertTrue("the closed socket gets nothing", older.isEmpty())

            // A lookup beyond the config joins the view's subscription; one the config names doesn't need to.
            island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen")) {}
            island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen")) {}
            assertEquals("asked twice, followed: the engine follows each id once", setOf("light.kitchen"), watched.toSet())
        } finally {
            server.stop()
        }
    }

    @Test
    fun anIslandsIconsFollowHaDisplayDataThatArrivesAfterItsSnapshot() {
        // #1131 / #1719: HA's registry (or icon data) can land after an island's first snapshot. An older page that
        // never announced `caps.icons` still receives a minimal `patch` (only entities whose icon changed, not the
        // whole store), and a second renotify with no icon change sends nothing.
        val store = storeWith("switch.heater", "light.unchanged")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val ctx = VitroCardContext(
                context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                islandServer = server, openIslandPage = { RecordingPage(activity) },
            )
            // Follow-all island (no entity in config) so unchanged entities would be flooded if the whole store went out.
            WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:auto-entities", "filter": {"include": []}}""")))
            @Suppress("UNCHECKED_CAST")
            val handler = (server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>).values.single()
            val page = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { page += it }
            val seeded = page.first { it.getString("type") == "snapshot" }.getJSONObject("icons").getString("switch.heater")
            assertEquals("mdi:toggle-switch-variant", seeded)
            page.clear()
            // HA's registry answers late, with a custom icon on switch.heater only.
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))))
            store.renotifyAll()
            val patch = page.singleOrNull { it.getString("type") == "patch" }
            assertNotNull("legacy page gets a backwards-safe patch: ${page.map { it.getString("type") }}", patch)
            assertEquals("mdi:radiator", patch!!.getJSONObject("icons").getString("switch.heater"))
            assertEquals(setOf("switch.heater"), patch.getJSONObject("states").keys().asSequence().toSet())
            assertEquals(setOf("switch.heater"), patch.getJSONObject("icons").keys().asSequence().toSet())
            // A subsequent registry burst that changes no icon sends nothing at all.
            page.clear()
            store.renotifyAll()
            assertTrue("unchanged icons send nothing: $page", page.isEmpty())
        } finally {
            server.stop()
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
        }
    }

    @Test
    fun anIconsCapableIslandGetsIconsOnlyPatchesWithoutStoreRenotifyingAnyListeners() {
        // #1719: a page that announces `caps.icons` gets a tiny `icons`-only message (no `states` serialization) for
        // only the entities whose icon changed, and `renotifyAll()` does not fire `subscribeAny` listeners twice.
        val store = storeWith("switch.heater", "light.unchanged")
        var anyCalls = 0
        var displayCalls = 0
        store.subscribeAny { anyCalls++ }
        store.subscribe(EntityStore.DISPLAY_KEY) { displayCalls++ }
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val ctx = VitroCardContext(
                context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                islandServer = server, openIslandPage = { RecordingPage(activity) },
            )
            WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:auto-entities", "filter": {"include": []}}""")))
            @Suppress("UNCHECKED_CAST")
            val handler = (server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>).values.single()
            val page = CopyOnWriteArrayList<JSONObject>()
            val send: (JSONObject) -> Unit = { page += it }
            handler.onConnected(send)
            handler.onMessage(JSONObject().put("type", "caps").put("icons", true), send)
            page.clear()
            // Unchanged display burst: zero messages sent to the island, DISPLAY_KEY fires once, subscribeAny never fires.
            store.renotifyAll()
            assertTrue("no icon changed -> no message: $page", page.isEmpty())
            assertEquals(1, displayCalls)
            assertEquals(0, anyCalls)
            // Registry gives switch.heater a custom icon: icons-only message, no `states`, unchanged entity omitted.
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))))
            store.renotifyAll()
            val iconsMsg = page.singleOrNull()
            assertNotNull("icons-only message sent", iconsMsg)
            assertEquals("icons", iconsMsg!!.getString("type"))
            assertFalse("icons-only patch has no states payload", iconsMsg.has("states"))
            assertEquals(setOf("switch.heater"), iconsMsg.getJSONObject("icons").keys().asSequence().toSet())
            assertEquals("mdi:radiator", iconsMsg.getJSONObject("icons").getString("switch.heater"))
            assertEquals(2, displayCalls)
            assertEquals(0, anyCalls)
            // Clearing the custom icon sends the fallback icon in another icons-only message.
            page.clear()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray()))
            store.renotifyAll()
            val reverted = page.singleOrNull()
            assertNotNull(reverted)
            assertEquals("icons", reverted!!.getString("type"))
            assertEquals("mdi:toggle-switch-variant", reverted.getJSONObject("icons").getString("switch.heater"))
        } finally {
            server.stop()
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
        }
    }

    @Test
    fun singleEntityWatchedLateStateAndDetachedIslandsAllReceiveLateIconUpdates() {
        // #1716 / #1719 review: cover single-entity button-card, runtime `watch` entities (`sendNewlyWatched`),
        // states arriving after the seed (`patchFor`), and display updates that land while the island is detached.
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        fun makeCtx(store: EntityStore) = VitroCardContext(
            context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            islandServer = server, openIslandPage = { RecordingPage(activity) },
        )
        val seenSlots = HashSet<String>()
        @Suppress("UNCHECKED_CAST")
        fun latestHandler(): VitroIslandServer.SlotHandler {
            val slots = server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>
            val key = (slots.keys - seenSlots).single()
            seenSlots += key
            return slots.getValue(key)
        }
        try {
            // 1. Single-entity button-card (#1716) + runtime `watch` entity (`sendNewlyWatched`), icons-capable page.
            val store1 = storeWith("switch.heater", "switch.watched")
            WebIslandCardView(makeCtx(store1), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "switch.heater"}""")))
            val h1 = latestHandler()
            val p1 = CopyOnWriteArrayList<JSONObject>()
            val s1: (JSONObject) -> Unit = { p1 += it }
            h1.onConnected(s1)
            h1.onMessage(JSONObject().put("type", "caps").put("icons", true), s1)
            h1.onMessage(JSONObject().put("type", "watch").put("entity_id", "switch.watched"), s1)
            assertEquals("mdi:toggle-switch-variant", p1.last { it.getString("type") == "patch" }.getJSONObject("icons").getString("switch.watched"))
            p1.clear()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray()
                .put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))
                .put(JSONObject().put("ei", "switch.watched").put("ic", "mdi:fan"))))
            store1.renotifyAll()
            val m1 = p1.singleOrNull()
            assertNotNull("both config entity and watched entity receive late icons: $p1", m1)
            assertEquals("icons", m1!!.getString("type"))
            assertEquals("mdi:radiator", m1.getJSONObject("icons").getString("switch.heater"))
            assertEquals("mdi:fan", m1.getJSONObject("icons").getString("switch.watched"))

            // 1b. Older-page `patch` fallback on #1716's single-entity button-card (no `caps.icons` announced; #1771).
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
            val store1b = storeWith("switch.heater")
            WebIslandCardView(makeCtx(store1b), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "switch.heater"}""")))
            val h1b = latestHandler()
            val p1b = CopyOnWriteArrayList<JSONObject>()
            h1b.onConnected { p1b += it }
            p1b.clear()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))))
            store1b.renotifyAll()
            val m1b = p1b.singleOrNull { it.getString("type") == "patch" }
            assertNotNull("older button-card page gets minimal patch: $p1b", m1b)
            assertEquals(setOf("switch.heater"), m1b!!.getJSONObject("states").keys().asSequence().toSet())
            assertEquals("mdi:radiator", m1b.getJSONObject("icons").getString("switch.heater"))
            p1b.clear()
            store1b.renotifyAll()
            assertTrue("unchanged renotify on older button-card sends nothing: $p1b", p1b.isEmpty())

            // 2. State lands after the seed (`patchFor`), then HA's display data gives it a custom icon.
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
            val store2 = EntityStore()
            WebIslandCardView(makeCtx(store2), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "switch.late"}""")))
            val h2 = latestHandler()
            val p2 = CopyOnWriteArrayList<JSONObject>()
            val s2: (JSONObject) -> Unit = { p2 += it }
            h2.onConnected(s2)
            h2.onMessage(JSONObject().put("type", "caps").put("icons", true), s2)
            store2.putLocal(EntityState("switch.late", "on", emptyMap()))
            p2.clear()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.late").put("ic", "mdi:boiler"))))
            store2.renotifyAll()
            val m2 = p2.singleOrNull()
            assertNotNull("late-arriving entity receives late icon update: $p2", m2)
            assertEquals("icons", m2!!.getString("type"))
            assertEquals("mdi:boiler", m2.getJSONObject("icons").getString("switch.late"))

            // 3. Entity state AND state-dependent icon change while detached: re-attach resyncs both together in a
            // `snapshot` without sending a stale-state `icons`-only message ahead of the updated state (Codacy #1767),
            // even if `renotifyAll()` fires in the gap after `DISPLAY_KEY` re-subscribes and before the reseed (#1771).
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
            val store3 = EntityStore().apply {
                putLocal(EntityState("switch.heater", "off", emptyMap()))
                markSnapshot(setOf("switch.heater"))
            }
            val view3 = WebIslandCardView(makeCtx(store3), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "switch.heater"}""")))
            val host = android.widget.FrameLayout(activity).apply { addView(view3) }
            activity.setContentView(host)
            val h3 = latestHandler()
            val p3 = CopyOnWriteArrayList<JSONObject>()
            val s3: (JSONObject) -> Unit = { p3 += it }
            h3.onConnected(s3)
            h3.onMessage(JSONObject().put("type", "caps").put("icons", true), s3)
            assertEquals("mdi:toggle-switch-variant-off", p3.first { it.getString("type") == "snapshot" }.getJSONObject("icons").getString("switch.heater"))
            p3.clear()
            host.removeView(view3) // detaches, sets resyncPending, and unsubscribes both subscribeAny and DISPLAY_KEY
            assertEquals(listOf("discardActions"), p3.map { it.getString("type") })
            p3.clear()
            store3.putLocal(EntityState("switch.heater", "on", emptyMap()))
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:fire"))))
            store3.renotifyAll()
            assertTrue("nothing sent while detached: $p3", p3.isEmpty())
            // Simulate a display burst landing after DISPLAY_KEY re-subscribes in super.onAttachedToWindow() and before
            // the reseed block runs (#1771 item 1): resyncPending must suppress both catchUp and onDisplay.
            val subscribeDisplay = dev.glassworks.engine.vitro.cards.WebIslandBridge::class.java.getDeclaredMethod("subscribeDisplayIcons").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val gapUnsub = subscribeDisplay.invoke(view3) as () -> Unit
            try {
                store3.renotifyAll()
                assertTrue("no stale-state icon frame sent while reattach resync is pending: $p3", p3.isEmpty())
            } finally {
                gapUnsub()
            }
            host.addView(view3) // re-attaches: snapshot delivers both updated state ("on") and new icon ("mdi:fire") atomically
            assertTrue("no icon-only message sent ahead of snapshot on re-attach: $p3", p3.none { it.getString("type") == "icons" })
            val snap3 = p3.singleOrNull { it.getString("type") == "snapshot" }
            assertNotNull("re-attach sends resynchronized snapshot: $p3", snap3)
            assertEquals("on", snap3!!.getJSONObject("states").getJSONObject("switch.heater").getString("state"))
            assertEquals("mdi:fire", snap3.getJSONObject("icons").getString("switch.heater"))
            // A second display change after the reattach reseed delivers a normal icons-only update (#1771).
            p3.clear()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))))
            store3.renotifyAll()
            val afterReattach = p3.singleOrNull()
            assertNotNull("second display change after reattach sends icons update: $p3", afterReattach)
            assertEquals("icons", afterReattach!!.getString("type"))
            assertEquals("mdi:radiator", afterReattach.getJSONObject("icons").getString("switch.heater"))

            // 4. First attach after build-time subscriptions were dropped (resyncPending == false) catches up via
            // `subscribeDisplayIcons()` when `displayGeneration` moved, and skips when unchanged.
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
            val store4 = storeWith("switch.heater").apply { markSnapshot(setOf("switch.heater")) }
            val view4 = WebIslandCardView(makeCtx(store4), LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "switch.heater"}""")))
            val h4 = latestHandler()
            val p4 = CopyOnWriteArrayList<JSONObject>()
            val s4: (JSONObject) -> Unit = { p4 += it }
            h4.onConnected(s4)
            h4.onMessage(JSONObject().put("type", "caps").put("icons", true), s4)
            p4.clear()
            view4.endSubscriptions()
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "switch.heater").put("ic", "mdi:radiator"))))
            store4.renotifyAll()
            assertTrue("nothing sent while subscriptions ended: $p4", p4.isEmpty())
            host.addView(view4) // first attach (wasDetached == false): catch-up delivers missed icon
            val m4 = p4.singleOrNull { it.getString("type") == "icons" }
            assertNotNull("first-attach catch-up delivers missed icon: $p4", m4)
            assertEquals("mdi:radiator", m4!!.getJSONObject("icons").getString("switch.heater"))

            // 5. `clearSenders` on release empties the icon tracker so no socket or capability lingers (#1771).
            val iconsField = dev.glassworks.engine.vitro.cards.WebIslandBridge::class.java.getDeclaredField("icons").apply { isAccessible = true }
            val tracker4 = iconsField.get(view4) as dev.glassworks.engine.vitro.cards.IslandIconTracker
            val sentIconsField = dev.glassworks.engine.vitro.cards.IslandIconTracker::class.java.getDeclaredField("sentIcons").apply { isAccessible = true }
            val capableField = dev.glassworks.engine.vitro.cards.IslandIconTracker::class.java.getDeclaredField("iconsCapable").apply { isAccessible = true }
            assertEquals(1, (sentIconsField.get(tracker4) as Map<*, *>).size)
            assertEquals(1, (capableField.get(tracker4) as Set<*>).size)
            view4.release()
            assertTrue("release clears sentIcons", (sentIconsField.get(tracker4) as Map<*, *>).isEmpty())
            assertTrue("release clears iconsCapable", (capableField.get(tracker4) as Set<*>).isEmpty())
        } finally {
            server.stop()
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
        }
    }

    @Test
    fun islandIconTrackerGenerationGateNoteDisplaySyncedAndClear() {
        // #1771: directly test the generation gate in catchUp(), noteDisplayGen() advancing lastDisplayGen, and clear().
        val store = storeWith("switch.heater")
        val tracker = dev.glassworks.engine.vitro.cards.IslandIconTracker(store.displayGeneration)
        val sent = ArrayList<JSONObject>()
        val send: (JSONObject) -> Unit = { sent += it }
        tracker.seed(send, hashMapOf("switch.heater" to "mdi:old"))
        tracker.markCapable(send)

        // Generation gate: displayGeneration has not moved -> catchUp skips sendChanged (iconOf never called).
        var lookups = 0
        tracker.catchUp(listOf(send), store) { lookups++; "mdi:new" }
        assertEquals("unchanged displayGeneration skips catchUp scan", 0, lookups)
        assertTrue(sent.isEmpty())

        // noteDisplayGen: after displayGeneration advances (e.g. reattach reseed), catchUp sees gen == lastDisplayGen
        // and skips rather than rescanning.
        store.renotifyAll()
        tracker.noteDisplayGen(store.displayGeneration)
        tracker.catchUp(listOf(send), store) { lookups++; "mdi:new" }
        assertEquals("noteDisplayGen keeps catchUp from rescanning synced generation", 0, lookups)
        assertTrue(sent.isEmpty())

        // Once displayGeneration moves past lastDisplayGen, catchUp diffs and emits the changed icon.
        store.renotifyAll()
        tracker.catchUp(listOf(send), store) { lookups++; "mdi:new" }
        assertEquals(1, lookups)
        assertEquals("mdi:new", sent.single().getJSONObject("icons").getString("switch.heater"))

        // clear() drops both sentIcons and iconsCapable.
        sent.clear()
        tracker.clear()
        store.renotifyAll()
        tracker.onDisplay(listOf(send), store) { "mdi:after-clear" }
        assertTrue("cleared tracker sends nothing for old sockets", sent.isEmpty())
    }

    @Test
    fun aFilterIslandGetsEveryEntityAndFollowsThemAll() {
        val store = storeWith("light.kitchen", "light.porch", "sensor.studio_power")
        val island = islandWith(store, """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}""")
        assertTrue(island.followsAllEntities)

        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        assertEquals(1, sent.size)
        val seed = sent.single().getJSONObject("states")
        assertEquals("snapshot", sent.single().getString("type"))
        assertEquals(setOf("light.kitchen", "light.porch", "sensor.studio_power"), seed.keys().asSequence().toSet())
        assertEquals("on", seed.getJSONObject("light.kitchen").getString("state"))

        // A change to any entity reaches it, and a removed one goes out as null.
        val patch = island.patchFor(setOf("light.porch", "light.gone"))!!.getJSONObject("states")
        assertEquals("on", patch.getJSONObject("light.porch").getString("state"))
        assertTrue(patch.isNull("light.gone"))
    }

    @Test
    fun anIslandIsSeededInHassStatesOrder() {
        // auto-entities in an island lists its matches in `Object.keys(hass.states)` order: HA's, not the ids'.
        val store = storeWith("sensor.studio_power", "light.porch", "light.kitchen")
        val island = islandWith(store, """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}""")
        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        val seed = sent.single().getJSONObject("states")
        assertEquals(listOf("sensor.studio_power", "light.porch", "light.kitchen"), seed.keys().asSequence().toList())
        assertEquals(
            listOf("sensor.studio_power", "light.porch", "light.kitchen"),
            JSONObject(sent.single().toString()).getJSONObject("states").keys().asSequence().toList(),
        )
    }

    @Test
    fun anIslandSeededBeforeHasAnswerWaitsAndGetsTheStoreAgainOnceItIs() {
        // HA's snapshot slower than the view's first build: the island's page is seeded from a store without its entity.
        val store = EntityStore()
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val ctx = VitroCardContext(
                context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                islandServer = server, openIslandPage = { RecordingPage(activity) },
            )
            WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:button-card", "entity": "light.lounge_lamp"}""")))
            @Suppress("UNCHECKED_CAST")
            val handler = (server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>).values.single()
            val sent = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { sent += it }
            val first = sent.last { it.getString("type") == "snapshot" }
            assertFalse("not HA's answer yet: the page doesn't make its card", first.getBoolean("complete"))
            sent.clear()
            // HA's answer lands: its state, then the mark that the part is answered.
            val owner = Any()
            store.resetSnapshot(owner)
            store.applyCompressedEvent(JSONObject("""{"a": {"light.lounge_lamp": {"s": "on", "a": {}}}}"""), snapshotScope = setOf("light.lounge_lamp"))
            store.markSnapshot(setOf("light.lounge_lamp"), owner)
            val again = sent.last { it.getString("type") == "snapshot" }
            assertTrue(again.getBoolean("complete"))
            assertEquals("on", again.getJSONObject("states").getJSONObject("light.lounge_lamp").getString("state"))
            // A card whose entity HA says doesn't exist is complete too: HA's card draws its warning.
            val missing = islandWith(store, """{"type": "custom:button-card", "entity": "light.gone"}""")
            store.markSnapshot(setOf("light.gone"), owner)
            assertTrue(missing.statesComplete())
            // One Home Assistant couldn't send ends the wait as well (2027.1), without a word that it's gone.
            val failed = islandWith(store, """{"type": "custom:button-card", "entity": "sensor.giant"}""")
            assertFalse(failed.statesComplete())
            store.recordFailure(setOf("sensor.giant"), owner)!!.invoke()
            assertTrue(failed.statesComplete())
            assertFalse(store.isMissing("sensor.giant"))
            // Nor does a card without entities wait for a page whose only read failed.
            val clock = islandWith(store, """{"type": "custom:clock-card"}""")
            val retried = Any()
            store.resetSnapshot(retried)
            assertFalse(clock.statesComplete())
            store.recordFailure(setOf("sensor.giant"), retried)!!.invoke()
            assertTrue(clock.statesComplete())
        } finally {
            server.stop()
        }
    }

    /**
     * HA's `ha-state-icon` draws the icon HA's icon data gives each state (a number's `mdi:ray-vertex`, an on switch's
     * `mdi:toggle-switch-variant`): the island's stand-in gets the one Vitro's own cards draw, beside each state, and
     * none for a state that names its own `icon` (the stand-in reads that first) (#1089, #1092).
     */
    @Test
    fun anIslandGetsTheIconHaGivesEachStateBesideIt() {
        val store = EntityStore().apply {
            applyStatesArray(org.json.JSONArray()
                .put(JSONObject().put("entity_id", "number.level").put("state", "40").put("attributes", JSONObject()))
                .put(JSONObject().put("entity_id", "switch.heater").put("state", "on").put("attributes", JSONObject()))
                .put(JSONObject().put("entity_id", "light.lamp").put("state", "on").put("attributes", JSONObject().put("icon", "mdi:lamp"))))
        }
        val island = islandWith(store, """{"type": "custom:button-card", "entity": "switch.heater", "custom_fields": {"level": "number.level", "lamp": "light.lamp"}}""")
        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        val icons = sent.single().getJSONObject("icons")
        assertEquals("mdi:ray-vertex", icons.getString("number.level"))
        assertEquals("mdi:toggle-switch-variant", icons.getString("switch.heater"))
        assertFalse(icons.has("light.lamp"))
        // A patch carries the new state's icon, and a removed entity's goes as null.
        store.putLocal(EntityState("switch.heater", "off", emptyMap()))
        assertEquals("mdi:toggle-switch-variant-off", island.patchFor(setOf("switch.heater"))!!.getJSONObject("icons").getString("switch.heater"))
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "switch.gone")) {}
        assertTrue(island.patchFor(setOf("switch.gone"))!!.getJSONObject("icons").isNull("switch.gone"))
    }

    @Test
    fun anIslandNamingItsEntitiesIsSeededWithThemAndFollowsOnlyThoseAndWhatItReads() {
        val store = storeWith("light.lounge_lamp", "light.kitchen")
        val island = islandWith(store, """{"type": "custom:button-card", "entity": "light.lounge_lamp"}""")
        assertFalse(island.followsAllEntities)

        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        assertEquals("the card's own entity, not the store", setOf("light.lounge_lamp"), sent.single().getJSONObject("states").keys().asSequence().toSet())

        assertNull(island.patchFor(setOf("light.kitchen")))
        assertEquals(setOf("light.lounge_lamp"), island.patchFor(setOf("light.lounge_lamp", "light.kitchen"))!!.getJSONObject("states").keys().asSequence().toSet())
        // A card that read another entity through hass.states gets its state at once (a patch), and follows it.
        val reply = mutableListOf<JSONObject>()
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen")) { reply += it }
        assertEquals("patch", reply.single().getString("type"))
        assertEquals(setOf("light.kitchen"), reply.single().getJSONObject("states").keys().asSequence().toSet())
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen")) { reply += it }
        assertEquals("asked again: nothing new", 1, reply.size)
        assertTrue(island.patchFor(setOf("light.kitchen"))!!.getJSONObject("states").has("light.kitchen"))
        // A later seed (a reconnect, a move in the layout) holds it too.
        sent.clear()
        island.seedInitialStates { sent += it }
        assertEquals(setOf("light.lounge_lamp", "light.kitchen"), sent.single().getJSONObject("states").keys().asSequence().toSet())
        // A watched entity that is removed goes out as null too.
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.gone")) {}
        assertTrue(island.patchFor(setOf("light.gone"))!!.getJSONObject("states").isNull("light.gone"))
    }

    /**
     * A button-card's JS template, an apexcharts `data_generator` and a Jinja template name entities inside longer
     * strings: they are the card's own, so the dashboard's subscription follows them from the start and the page holds
     * them from its first render. A template's own names (`this._config`, `entity.attributes`) are no entities.
     */
    @Test
    fun anIslandIsSeededWithTheEntitiesItsTemplatesNameAndTheDashboardFollowsThem() {
        val store = storeWith("light.lounge_lamp", "sensor.studio_power", "light.porch", "sensor.outside", "light.kitchen")
        val watched = CopyOnWriteArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, watchEntity = { watched += it },
        )
        val json = """{
            "type": "custom:button-card", "entity": "light.lounge_lamp",
            "name": "[[[ return this._config.entity + ' ' + states['sensor.studio_power'].state + states[\"sensor.gone\"]; ]]]",
            "label": "{{ states('light.porch') }} / {{ states.sensor.outside.state }}",
            "custom_fields": {"chart": {"data_generator": "return entity.attributes.history.map(x => [x.t, hass.states['light.porch'].state])"}}
        }"""
        val card = LovelaceParser.parseCard(JSONObject(json))
        val subscribed = CardRouter.referencedEntities(LovelaceParser.parseView(0, JSONObject().put("cards", org.json.JSONArray().put(JSONObject(json)))))
        assertEquals(
            "the dashboard's subscription has them (one HA lacks too: HA says it has none)",
            setOf("light.lounge_lamp", "sensor.studio_power", "sensor.gone", "light.porch", "sensor.outside"), subscribed,
        )
        val island = WebIslandCardView(ctx, card)
        assertFalse(island.followsAllEntities)
        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        assertEquals(
            "in HA's order, without the kitchen nobody named",
            listOf("light.lounge_lamp", "sensor.studio_power", "light.porch", "sensor.outside"),
            sent.single().getJSONObject("states").keys().asSequence().toList(),
        )
        idle()
        assertTrue("the dashboard follows them: no runtime subscription", watched.isEmpty())
        assertNotNull(island.patchFor(setOf("sensor.studio_power")))
        assertNull(island.patchFor(setOf("light.kitchen")))
    }

    /**
     * The store holds states nobody follows any more (a view that followed every entity, an earlier dashboard): a card
     * that reads one at runtime (`states['sensor.' + x]`), or a group's member seeded with its group, joins the entity
     * subscription, so its state never stays frozen. A page asks once per bridge; the engine follows each id once.
     */
    @Test
    fun anIslandFollowsEveryStateItHoldsBeyondItsConfigSoNoneFreezes() {
        val store = EntityStore().apply {
            applyStatesArray(org.json.JSONArray()
                .put(JSONObject().put("entity_id", "group.downstairs").put("state", "on").put("attributes", JSONObject().put("entity_id", org.json.JSONArray().put("light.hall").put("light.not_here"))))
                .put(JSONObject().put("entity_id", "light.hall").put("state", "on").put("attributes", JSONObject()))
                .put(JSONObject().put("entity_id", "sensor.outside_temp").put("state", "4").put("attributes", JSONObject())))
        }
        val watched = CopyOnWriteArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, watchEntity = { watched += it },
        )
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:group-card", "entity": "group.downstairs"}""")))
        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        assertEquals("the group and its member the store has", listOf("group.downstairs", "light.hall"), sent.single().getJSONObject("states").keys().asSequence().toList())
        assertEquals("the seeded member is followed", listOf("light.hall"), watched.toList())
        assertNotNull(island.patchFor(setOf("light.hall")))

        // A runtime read of a state the store kept but nobody follows: its state now, and the subscription takes it in.
        val reply = mutableListOf<JSONObject>()
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "sensor.outside_temp")) { reply += it }
        assertEquals("4", reply.single().getJSONObject("states").getJSONObject("sensor.outside_temp").getString("state"))
        assertEquals(setOf("light.hall", "sensor.outside_temp"), watched.toSet())
        // The page asks again on its next bridge, for one it holds: followed again (the engine dedupes), no patch.
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "light.hall")) { reply += it }
        assertEquals(1, reply.size)
        assertEquals(setOf("light.hall", "sensor.outside_temp"), watched.toSet())
        // The card's own entity is the dashboard's to follow.
        island.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "group.downstairs")) {}
        assertFalse("group.downstairs" in watched)
    }

    /**
     * A 2,000-entity store (a big home's dashboard): a card that names its entities is seeded with those, a card that
     * follows or walks them all with the whole store, as before.
     */
    @Test
    fun aBigStoreSeedsAnIslandWithItsOwnEntitiesOnly() {
        val ids = (0 until 2000).map { "sensor.big_home_$it" }
        val store = storeWith(*ids.toTypedArray())
        val own = islandWith(store, """{"type": "custom:button-card", "entity": "sensor.big_home_7", "label": "[[[ return states['sensor.big_home_1999'].state ]]]"}""")
        val all = islandWith(store, """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "sensor"}]}}""")
        val ownSeed = mutableListOf<JSONObject>().also { out -> own.seedInitialStates { out += it } }.single()
        val allSeed = mutableListOf<JSONObject>().also { out -> all.seedInitialStates { out += it } }.single()
        assertEquals(setOf("sensor.big_home_7", "sensor.big_home_1999"), ownSeed.getJSONObject("states").keys().asSequence().toSet())
        assertEquals(2000, allSeed.getJSONObject("states").length())
        val ownBytes = ownSeed.toString().toByteArray().size
        val allBytes = allSeed.toString().toByteArray().size
        println("island snapshot bytes, 2000-entity store: own entities $ownBytes, whole store $allBytes")
        assertTrue("$ownBytes vs $allBytes", ownBytes * 100 < allBytes)
    }

    /** An island on a real slot of [server], its context reporting what the island asks of the engine. */
    private fun liveIsland(
        server: VitroIslandServer,
        store: EntityStore,
        card: String,
        watchAll: () -> Unit = {},
        watchRegistries: ((JSONObject) -> Unit) -> () -> Unit = { { } },
    ): Pair<WebIslandCardView, VitroIslandServer.SlotHandler> {
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            islandServer = server, openIslandPage = { RecordingPage(activity) },
            watchAllEntities = watchAll, watchRegistries = watchRegistries,
        )
        @Suppress("UNCHECKED_CAST")
        val slots = server.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<String, VitroIslandServer.SlotHandler>
        val before = slots.keys.toSet()
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject(card)))
        // The slot this island registered: the server's map is keyed by random ids, so its last value is any island's
        // (with several islands on one server, a test could get another card's slot).
        val handler = slots.getValue((slots.keys - before).single())
        return island to handler
    }

    /** #838: a card that walks `hass.states` (the tablet's to-do summary) gets every state, as in HA's frontend. */
    @Test
    fun anIslandThatWalksTheStatesFollowsEveryEntity() {
        val store = storeWith("light.lounge_lamp", "sensor.oil_boards")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            var asked = 0
            val (island, handler) = liveIsland(server, store, """{"type": "custom:tablet-home-card", "entity": "light.lounge_lamp"}""", watchAll = { asked++ })
            assertFalse(island.followsAllEntities)
            val sent = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { sent += it }
            sent.clear()
            assertNull("before it walks them, only its own entities", island.patchFor(setOf("sensor.oil_boards")))

            handler.onMessage(JSONObject().put("type", "watchAll")) {}
            assertEquals("the engine widens the view's subscription", 1, asked)
            store.putLocal(EntityState("sensor.oil_boards", "overdue", emptyMap()))
            assertEquals("overdue", sent.single().getJSONObject("states").getJSONObject("sensor.oil_boards").getString("state"))
        } finally {
            server.stop()
        }
    }

    /**
     * A page seeded with its card's entities that walks `hass.states` gets the whole store at once, in HA's order and
     * complete, before any newer patch: the card lists every entity HA has on its next render, as in HA's frontend.
     */
    @Test
    fun aWalkingIslandGetsTheWholeStoreInHaOrderWhenItAsks() {
        val store = storeWith("sensor.oil_boards", "light.lounge_lamp", "light.kitchen")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            var asked = 0
            val (_, handler) = liveIsland(server, store, """{"type": "custom:tablet-home-card", "entity": "light.lounge_lamp"}""", watchAll = { asked++ })
            val sent = CopyOnWriteArrayList<JSONObject>()
            val send: (JSONObject) -> Unit = { sent += it }
            handler.onConnected(send)
            assertEquals(setOf("light.lounge_lamp"), sent.single { it.getString("type") == "snapshot" }.getJSONObject("states").keys().asSequence().toSet())
            sent.clear()

            handler.onMessage(JSONObject().put("type", "watchAll"), send)
            assertEquals(1, asked)
            val whole = sent.single()
            assertEquals("snapshot", whole.getString("type"))
            assertTrue(whole.getBoolean("complete"))
            assertEquals(listOf("sensor.oil_boards", "light.lounge_lamp", "light.kitchen"), whole.getJSONObject("states").keys().asSequence().toList())
            sent.clear()
            // Asked again (every new bridge says it again): the page holds the whole store already.
            handler.onMessage(JSONObject().put("type", "watchAll"), send)
            assertTrue(sent.toString(), sent.none { it.getString("type") == "snapshot" })
            // A later seed is the whole store too.
            val again = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { again += it }
            assertEquals(3, again.single { it.getString("type") == "snapshot" }.getJSONObject("states").length())
        } finally {
            server.stop()
        }
    }

    /**
     * Two sockets on one slot (two tabs, a hand-off's new bridge before the old one closes), both seeded with the card's
     * own entities: an entity one of them reads at runtime reaches the other too, whose own `watch` for it then finds it
     * added already. Sent once each.
     */
    @Test
    fun anEntityOneSocketWatchesReachesEveryOpenSocketOfTheSlot() {
        val store = storeWith("light.lounge_lamp", "light.kitchen")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val (_, handler) = liveIsland(server, store, """{"type": "custom:button-card", "entity": "light.lounge_lamp"}""")
            val first = CopyOnWriteArrayList<JSONObject>()
            val second = CopyOnWriteArrayList<JSONObject>()
            val sendFirst: (JSONObject) -> Unit = { first += it }
            val sendSecond: (JSONObject) -> Unit = { second += it }
            handler.onConnected(sendFirst)
            handler.onConnected(sendSecond)
            first.clear()
            second.clear()
            val kitchen = { sent: List<JSONObject> -> sent.filter { it.getString("type") == "patch" && it.getJSONObject("states").has("light.kitchen") } }

            handler.onMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen"), sendFirst)
            handler.onMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen"), sendSecond)
            assertEquals(1, kitchen(first).size)
            assertEquals("the socket that didn't ask first has it too", 1, kitchen(second).size)
        } finally {
            server.stop()
        }
    }

    /**
     * A card that walks `hass.states` once and keeps what it found (a list built on its first render) would keep the
     * seeded few: a later page of the same card holds every state from its first render, and its view follows them all.
     */
    @Test
    fun aLaterPageOfACardThatWalkedHoldsEveryStateFromTheStart() {
        val store = storeWith("sensor.oil_boards", "light.lounge_lamp", "light.kitchen")
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val card = """{"type": "custom:tablet-home-card", "entity": "light.lounge_lamp"}"""
            val (first, handler) = liveIsland(server, store, card)
            val send: (JSONObject) -> Unit = {}
            handler.onConnected(send)
            handler.onMessage(JSONObject().put("type", "watchAll"), send)
            first.release()

            var asked = 0
            val (_, later) = liveIsland(server, store, card, watchAll = { asked++ })
            assertEquals("its view follows every entity", 1, asked)
            val sent = CopyOnWriteArrayList<JSONObject>()
            later.onConnected { sent += it }
            assertEquals(
                listOf("sensor.oil_boards", "light.lounge_lamp", "light.kitchen"),
                sent.single { it.getString("type") == "snapshot" }.getJSONObject("states").keys().asSequence().toList(),
            )
            // Another card on the same server isn't one that walked.
            val (_, other) = liveIsland(server, store, """{"type": "custom:acme-card", "entity": "light.lounge_lamp"}""")
            val otherSent = CopyOnWriteArrayList<JSONObject>()
            other.onConnected { otherSent += it }
            assertEquals(1, otherSent.single { it.getString("type") == "snapshot" }.getJSONObject("states").length())
        } finally {
            server.stop()
        }
    }

    /** #838: `hass.entities`, `devices`, `areas` and `floors` come from the shared feed, asked for on first read. */
    @Test
    fun anIslandGetsTheRegistriesOnceItReadsOne() {
        val server = VitroIslandServer(haBase = { base }, accessToken = { null })
        try {
            val feeds = CopyOnWriteArrayList<(JSONObject) -> Unit>()
            var released = 0
            val (island, handler) = liveIsland(server, storeWith(), """{"type": "custom:tablet-home-card"}""", watchRegistries = { cb ->
                feeds += cb
                ({ released++ })
            })
            val first = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { first += it }
            assertTrue("nothing asked before a card reads one", feeds.isEmpty())

            handler.onMessage(JSONObject().put("type", "registries")) {}
            handler.onMessage(JSONObject().put("type", "registries")) {} // a second read asks nothing more
            assertEquals(1, feeds.size)
            val set = JSONObject().put("entities", JSONObject().put("light.ball_lamp", JSONObject().put("device_id", "dev-1")))
                .put("devices", JSONObject()).put("areas", JSONObject()).put("floors", JSONObject())
            feeds.single()(set)
            val msg = first.last()
            assertEquals("registries", msg.getString("type"))
            assertEquals("dev-1", msg.getJSONObject("registries").getJSONObject("entities").getJSONObject("light.ball_lamp").getString("device_id"))

            // A socket that connects later (a reconnect) gets them right after its snapshot.
            val later = CopyOnWriteArrayList<JSONObject>()
            handler.onConnected { later += it }
            // The island's window size (`viewport`) comes right after auth, as every connect sends it.
            assertEquals(listOf("theme", "auth", "viewport", "conn", "snapshot", "registries"), later.map { it.getString("type") })

            // Gone with the island.
            val parent = FrameLayout(activity)
            activity.setContentView(parent)
            parent.addView(island)
            parent.removeView(island)
            // Released on the next turn of the main loop, once it's clear the card isn't coming back.
            idle()
            assertEquals(1, released)
        } finally {
            server.stop()
        }
    }

    @Test
    fun aConnectGetsASnapshotEvenWhenTheStoreIsEmpty() {
        // The island replaces its states with it: an entity removed while the bridge was down doesn't linger.
        val island = islandWith(storeWith(), """{"type": "custom:button-card", "entity": "light.gone"}""")
        val sent = mutableListOf<JSONObject>()
        island.seedInitialStates { sent += it }
        assertEquals("snapshot", sent.single().getString("type"))
        assertEquals(0, sent.single().getJSONObject("states").length())
        val html = WebIslandCardView.buildIslandHtml(cardContext(), islandCard())
        assertTrue("the page replaces its states on a snapshot", html.contains("m.type === 'snapshot'"))
    }

    @Test
    fun anInlineModuleWithAMixedCaseScriptEndStaysOneScript() {
        val inline = "const a = \"</SCRIPT>\"; const b = \"</Script >\"; export const marker = \"mixed-case-end\";"
        val resources = listOf(LovelaceResource("data:text/javascript;base64," + b64(inline), "module"))
        val html = WebIslandCardView.buildIslandHtml(cardContext(resources = resources), islandCard())
        // Where an HTML parser ends the module's script: the first `</script` in any case after its start.
        val start = html.indexOf("<script type=\"module\">\n")
        assertTrue(start >= 0)
        val end = html.indexOf("</script", start, ignoreCase = true)
        val body = html.substring(start, end)
        assertTrue("the whole module is inside its script element", body.contains("export const marker = \"mixed-case-end\";"))
        assertTrue(body.contains("<\\/SCRIPT>") && body.contains("<\\/Script >"))
    }

    @Test
    fun anInlineModuleKeepsItsPlusSigns() {
        assertEquals("a + b", WebIslandCardView.decodeInlineModule("data:text/javascript,a%20+%20b"))
    }

    @Test
    fun originsCompareByTheirEffectivePort() {
        val same = dev.glassworks.engine.vitro.ui.VitroCardContext.Companion::sameOrigin
        assertTrue(same("https://homeassistant.local/api/image/x", "https://homeassistant.local:443"))
        assertTrue(same("http://homeassistant.local:80/local/a.png", "http://homeassistant.local"))
        assertTrue(same("http://192.0.2.10:8123/a", "http://192.0.2.10:8123"))
        assertFalse(same("https://homeassistant.local:8443/a", "https://homeassistant.local"))
        assertFalse(same("http://homeassistant.local/a", "https://homeassistant.local"))
        assertFalse(same("https://images.example/a.png", "https://homeassistant.local"))
    }

    @Test
    fun aTokenThatArrivesAfterThePanelMovedIsNotDeliveredOrKept() {
        // The panel is set to this HA when the token is asked for, and to another one by the time it arrives.
        var current = settings
        val engine = VitroEngine(
            fallback = fallback,
            settings = { current },
            enabled = { true },
            tokenProvider = { _, done ->
                current = settings.copy(dashboard = "http://192.0.2.99:8123/lovelace/0")
                done(HaToken.Ok(FakeHaServer.TOKEN))
            },
            socketFactory = server::connect,
        ).also { engines += it }
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        // The client got no token: it hands off without a login at either Home Assistant, and nothing serves the token
        // to images or the island proxy.
        awaitMain("handed off") { host.locations.contains("$base/auth/authorize") }
        assertTrue("no login: ${server.commands("auth")}", server.commands("auth").isEmpty())
        assertEquals(null, engine.islandServer.let { _ ->
            val f = page.javaClass.getDeclaredMethod("tokenFor", String::class.java)
            f.invoke(page, base) as String?
        })
    }

    @Test
    fun theImageAndStreamTokenIsOnlyTheOneIssuedForTheirOrigin() {
        val engine = vitro()
        val page = openPage(engine)
        page.load("$base/wall-test/living")
        awaitMain("connected") { server.commands("subscribe_entities").isNotEmpty() }
        val tokenFor = page.javaClass.getDeclaredMethod("tokenFor", String::class.java)
        assertEquals(FakeHaServer.TOKEN, tokenFor.invoke(page, base))
        assertEquals(FakeHaServer.TOKEN, tokenFor.invoke(page, "$base/"))
        // A request still queued for another Home Assistant gets nothing.
        assertEquals(null, tokenFor.invoke(page, "http://192.0.2.99:8123"))
    }
}
