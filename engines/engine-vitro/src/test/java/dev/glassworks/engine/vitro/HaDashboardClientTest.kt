/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.vitro.data.ClientRequests
import dev.glassworks.engine.vitro.data.EnergyPanelRead
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.ViewSnapshotListener
import dev.glassworks.engine.vitro.data.COMPONENT_LOADED_DEBOUNCE_MS
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.REGISTRY_DEBOUNCE_MAX_MS
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.locked
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.DashboardSummary
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * [HaDashboardClient] against [FakeHaServer], an in-memory Home Assistant WebSocket API, over the whole protocol:
 * auth, config, themes, dashboards, resources, Lovelace config, view-scoped entity subscriptions, services,
 * generic commands, history and templates. The client runs its real reader thread; tests wait on the wire.
 */
class HaDashboardClientTest {
    /** The data layer's lock order, checked as the client runs ([LockOrderChecks]). */
    @get:Rule val lockOrder = LockOrderChecks()

    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()


    /** Records what the client tells its listener; [mark] puts connects and drops on the server's timeline too. */
    private class RecordingListener(private val mark: (String) -> Unit) : HaDashboardClient.Listener, ViewSnapshotListener {
        val acceptedSnapshots = CopyOnWriteArrayList<Set<String>>()
        override fun onViewSnapshot(ids: Set<String>) { acceptedSnapshots.add(ids) }
        val connected = CopyOnWriteArrayList<String>()
        val authRequired = AtomicInteger(0)
        val dashboards = CopyOnWriteArrayList<List<DashboardSummary>>()
        val resources = CopyOnWriteArrayList<List<LovelaceResource>>()
        val themes = CopyOnWriteArrayList<ThemeCatalog>()
        val configs = CopyOnWriteArrayList<Pair<String?, DashboardConfig>>()
        val disconnected = CopyOnWriteArrayList<String>()
        val userThemes = CopyOnWriteArrayList<Pair<String?, Boolean?>>()
        val failedConfigs = CopyOnWriteArrayList<Pair<String?, String>>()
        val users = CopyOnWriteArrayList<JSONObject>()
        val refused = CopyOnWriteArrayList<String?>()
        val sentHome = CopyOnWriteArrayList<String?>()

        /**
         * Runs inside onConnected (with the connection's number), on the reader thread: the connection is authenticated
         * and its startup hasn't run yet.
         */
        @Volatile var duringConnect: ((Int) -> Unit)? = null
        override fun onConnected(haVersion: String) {
            connected += haVersion
            mark("client connected (${connected.size})")
            duringConnect?.invoke(connected.size)
        }
        override fun onAuthRequired() { authRequired.incrementAndGet() }
        @Volatile var duringDevices: (() -> Unit)? = null
        val devices = AtomicInteger(0)
        override fun onDevices(devices: JSONArray) { duringDevices?.invoke(); this.devices.incrementAndGet() }
        override fun onDashboards(dashboards: List<DashboardSummary>) { this.dashboards += dashboards }
        override fun onResources(resources: List<LovelaceResource>) { this.resources += resources }
        override fun onThemes(catalog: ThemeCatalog) { themes += catalog }
        @Volatile var onConfigCallback: ((String?, DashboardConfig) -> Unit)? = null
        override fun onDashboardConfig(urlPath: String?, config: DashboardConfig) {
            configs += urlPath to config
            onConfigCallback?.invoke(urlPath, config)
        }
        override fun onDashboardConfigFailed(urlPath: String?, code: String) { failedConfigs += urlPath to code }
        override fun onSentToHomePanel(urlPath: String?) { sentHome += urlPath }
        /** Runs inside onDisconnected, on the reader thread, before the lost connection's state ends (failOutstanding). */
        @Volatile var duringDisconnect: (() -> Unit)? = null
        override fun onDisconnected(reason: String) {
            disconnected += reason
            mark("client disconnected: $reason")
            duringDisconnect?.also { duringDisconnect = null }?.invoke()
        }
        override fun onUserTheme(theme: ProfileTheme) { userThemes += theme.name to theme.dark }
        val localeChanges = AtomicInteger(0)
        override fun onLocaleChanged() { localeChanges.incrementAndGet() }
        override fun onCurrentUser(user: JSONObject) { users += user }
        override fun onDashboardRefused(urlPath: String?) { refused += urlPath }
        val serviceFailures = CopyOnWriteArrayList<String>()
        override fun onServiceCallFailed(message: String) { serviceFailures += message }
    }

    private val server = FakeHaServer()
    private val store = EntityStore()
    private val listener = RecordingListener(server::mark)
    private val clients = CopyOnWriteArrayList<HaDashboardClient>()
    private val tokenCalls = CopyOnWriteArrayList<Boolean>()

    @Before
    fun setUp() {
        HaDisplay.reset()
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        server.shutdown()
        HaDisplay.reset()
        VitroFailures.listener = null
    }

    /** Wraps a [FakeHaServer] socket to watch (and, with [after], answer or fail) each message the client writes. */
    private class SpySocket(
        private val inner: HaSocket,
        private val before: (JSONObject) -> Unit = {},
        private val after: (JSONObject) -> Unit = {},
        /** The server's close is read, and not yet told. */
        private val ending: () -> Unit = {},
    ) : HaSocket {
        override fun send(text: String) {
            val msg = JSONObject(text)
            before(msg)
            inner.send(text)
            after(msg)
        }

        override fun receive(): String? = inner.receive().also { if (it == null) ending() }
        override fun close() = inner.close()
        override val isClosed get() = inner.isClosed
    }

    private fun newClient(
        haBase: String = FakeHaServer.BASE,
        connect: (String) -> HaSocket = server::connect,
        tokens: (force: Boolean, done: (HaToken) -> Unit) -> Unit = { force, done ->
            tokenCalls += force
            done(HaToken.Ok(FakeHaServer.TOKEN))
        },
        authTimeoutMs: Long = HaDashboardClient.AUTH_TIMEOUT_MS,
        tokenWaitMs: Long = HaDashboardClient.TOKEN_WAIT_MS,
        keepAliveMs: Long = HaDashboardClient.KEEP_ALIVE_MS,
        pongTimeoutMs: Long = HaDashboardClient.PONG_TIMEOUT_MS,
        configRetryMs: LongArray = HaDashboardClient.CONFIG_RETRY_MS,
        /** Runs the client's timers (keep-alive pings and their checks) only when the test moves it. */
        clock: ManualClock? = null,
    ): HaDashboardClient {
        val c = HaDashboardClient(
            haBase = haBase,
            tokenProvider = tokens,
            store = store,
            connect = connect,
            listener = listener,
            authTimeoutMs = authTimeoutMs,
            tokenWaitMs = tokenWaitMs,
            keepAliveMs = keepAliveMs,
            pongTimeoutMs = pongTimeoutMs,
            configRetryMs = configRetryMs,
            scheduler = clock?.let { it::schedule },
        )
        clients += c
        return c
    }

    /**
     * A started client with the whole startup sequence done (the first entity subscription is on the wire). Its view
     * follows every entity, picked before the start, as a reconnect finds it.
     */
    private fun connected(
        dashboardPath: String? = null,
        connect: (String) -> HaSocket = server::connect,
        configRetryMs: LongArray = HaDashboardClient.CONFIG_RETRY_MS,
    ): HaDashboardClient {
        val c = newClient(connect = connect, configRetryMs = configRetryMs)
        c.subscribeViewEntities(null)
        c.start(dashboardPath)
        awaitCondition("startup sequence") {
            server.commands("subscribe_entities").isNotEmpty() && listener.configs.isNotEmpty() &&
                listener.resources.isNotEmpty() && listener.dashboards.isNotEmpty() && listener.themes.isNotEmpty()
        }
        return c
    }

    /**
     * Waits for the client's [n]th connection, and for [cond] ([what]) once it is made: what that connection should
     * have sent or delivered by then. Every reconnect wait in this class goes through here. A timeout says what the
     * client did instead: the server's timeline (each connect, `auth_ok`, drop and close, with its time), why each
     * connection ended, whether [cond] held, and where the client's threads are (a reader that died, hangs or still
     * sleeps in its backoff never reconnects).
     */
    private fun awaitConnection(n: Int, what: String = "", timeoutMs: Long = 15_000, cond: () -> Boolean = { true }) {
        val label = if (what.isEmpty()) "connection $n" else "connection $n, $what"
        try {
            awaitCondition(label, timeoutMs = timeoutMs) { listener.connected.size == n && cond() }
        } catch (e: AssertionError) {
            throw AssertionError(
                "${e.message}: ${listener.connected.size} connected, " +
                    (if (what.isEmpty()) "" else "$what: ${runCatching(cond).getOrElse { it.toString() }}, ") +
                    "dropped: ${listener.disconnected}, server: ${server.describe()}, threads:\n${haClientThreads()}",
                e,
            )
        }
    }

    // ---- Handshake ----

    @Test
    fun januaryConnectsWithoutReadingTheServiceCatalog() {
        server.haVersion = "2027.1.0b0"
        connected().roundTrip()
        assertTrue(server.commands("get_services").isEmpty())
        assertNull(server.eventSubscriptionId("service_registered"))
        assertNull(server.eventSubscriptionId("service_removed"))
    }

    @Test
    fun authenticatesWithTheTokenAndReportsTheHaVersion() {
        newClient().start(null)
        awaitCondition("connected") { listener.connected.isNotEmpty() }
        assertEquals(listOf("2026.11.0"), listener.connected.toList())
        assertEquals(listOf("ws://192.0.2.10:8123/api/websocket"), server.connectUrls.toList())
        val auth = server.received.first()
        assertEquals("auth", auth.getString("type"))
        assertEquals(FakeHaServer.TOKEN, auth.getString("access_token"))
        assertEquals(listOf(false), tokenCalls.toList()) // no forced refresh when the token works
        assertEquals(0, listener.authRequired.get())
    }

    @Test
    fun httpsBecomesWssAndAPortAndPathAreDropped() {
        newClient(haBase = "https://homeassistant.local:8443/dashboard/ignored").start(null)
        // The fake records the URL before it returns the socket. Let the client own it before teardown.
        awaitCondition("connected") { listener.connected.isNotEmpty() }
        assertEquals(listOf("wss://homeassistant.local:8443/api/websocket"), server.connectUrls.toList())
    }

    @Test
    fun startupSendsEachRequestInOrderWithIncreasingIds() {
        connected()
        // Wait for user theme subscription after subscribe_entities.
        awaitCondition("user theme subscribed") {
            server.commands("frontend/subscribe_user_data").any { it.optString("key") == "theme" }
        }
        val sent = server.received.toList().drop(1) // after `auth`
        // First language + components + config + themes, then auth/current_user + default panel + get_panels ahead of
        // subscribe_entities so slow links never queue those tiny access replies behind the entity snapshot.
        assertEquals(
            listOf(
                "frontend/subscribe_user_data", "subscribe_events", "subscribe_events", "get_config", "frontend/get_themes",
                "subscribe_events", "auth/current_user", "frontend/subscribe_user_data", "frontend/subscribe_system_data",
                "get_panels", "subscribe_events", "lovelace/dashboards/list", "lovelace/resources", "lovelace/config",
                "subscribe_events", "subscribe_entities",
            ),
            sent.take(16).map { it.getString("type") },
        )
        assertEquals("language", sent[0].getString("key"))
        assertEquals("component_loaded", sent[1].getString("event_type"))
        assertEquals("core_config_updated", sent[2].getString("event_type"))
        assertEquals(listOf("core", "core"), sent.drop(7).take(2).map { it.getString("key") })
        assertEquals("panels_updated", sent[10].getString("event_type"))
        assertEquals((1..16).toList(), sent.take(16).map { it.getInt("id") })
        // After subscribe_entities: user theme read and subscription.
        assertEquals(
            listOf("frontend/get_user_data", "frontend/subscribe_user_data"),
            sent.drop(16).take(2).map { it.getString("type") },
        )
        // Then the registries native cards draw with, followed on every connection.
        awaitCondition("registry events subscribed") { server.eventSubscriptionId("area_registry_updated") != null }
        assertEquals(
            listOf("component_loaded", "core_config_updated", "themes_updated", "panels_updated", "lovelace_updated", "entity_registry_updated", "device_registry_updated", "area_registry_updated"),
            server.commands("subscribe_events").map { it.getString("event_type") },
        )
    }

    @Test
    fun getConfigIsKeptForCustomCards() {
        val c = connected()
        awaitCondition("haConfig") { c.haConfig.optString("location_name") == "Test Home" }
        assertEquals("UTC", c.haConfig.getString("time_zone"))
        assertEquals("°C", c.haConfig.getJSONObject("unit_system").getString("temperature"))
    }

    /** `get_config`'s release, else the last one this server gave: an answer without one, or none, takes nothing away. */
    @Test
    fun anAnswerWithoutAReleaseKeepsTheOneAlreadyKnown() {
        fun january(c: HaDashboardClient) = dev.glassworks.engine.vitro.data.HaRelease.has(dev.glassworks.engine.vitro.data.HaChange.DURATION_SPLIT, c.haConfig)
        fun durations() = dev.glassworks.engine.vitro.data.HaLocale.splitDuration
        val named = JSONObject(server.haConfig.toString())
        server.haVersion = "2026.12.4"
        server.holdTypes += "get_config"
        val c = connected()
        assertEquals("as it signed in", listOf(false, false), listOf(january(c), durations()))
        assertEquals("nothing else is known yet", 0, c.haConfig.length())
        server.release("get_config")
        awaitCondition("a config without a release") { c.haConfig.has("location_name") }
        c.roundTrip()
        assertEquals("its keys are the server's own", named.toString(), JSONObject(c.haConfig.toString()).toString())
        assertEquals(listOf(false, false), listOf(january(c), durations()))
        fun next(config: JSONObject) {
            val before = c.haConfig
            server.haConfig = config
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
            awaitCondition("read again") { c.haConfig !== before }
            // The client publishes the config before it applies it. It handles one answer at a time, so a later one has to wait.
            c.roundTrip()
        }
        next(JSONObject(named.toString()).put("version", "2027.1.0"))
        assertEquals("the config's own wins", listOf(true, true), listOf(january(c), durations()))
        next(named)
        assertEquals("and is kept", listOf(true, true), listOf(january(c), durations()))
        // A refusal changes nothing either.
        val last = c.haConfig
        server.failGetConfig = true
        val asked = server.answered.count { it == "get_config" }
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("refused") { server.answered.count { it == "get_config" } > asked }
        c.roundTrip()
        assertTrue("a refusal keeps the config", last === c.haConfig)
        assertEquals("and its release", listOf(true, true), listOf(january(c), durations()))
        dev.glassworks.engine.vitro.data.HaLocale.reset()
    }

    @Test
    fun themesAreParsedIntoACatalog() {
        connected()
        val catalog = listener.themes[0]
        assertEquals("default", catalog.defaultTheme)
        assertEquals("glass_night", catalog.defaultDarkTheme)
        assertEquals("#ff5722", catalog.themes.getValue("glass_night").base["primary-color"])
        assertEquals("#ffffff", catalog.themes.getValue("night").dark["primary-text-color"])
    }

    @Test
    fun dashboardListSkipsEntriesWithoutAPath() {
        connected()
        assertEquals(
            listOf(
                DashboardSummary("wall-test", "Wall Test", "mdi:tablet", requireAdmin = false),
                DashboardSummary("admin-only", "admin-only", null, requireAdmin = true), // the title falls back to the path
            ),
            listener.dashboards.single(),
        )
    }

    @Test
    fun resourcesKeepUrlAndTypeAndDefaultToModule() {
        connected()
        assertEquals(
            listOf(
                LovelaceResource("/hacsfiles/acme/acme-card.js", "module"),
                LovelaceResource("/local/island.css", "css"),
                LovelaceResource("/local/legacy.js", "module"),
            ),
            listener.resources.single(), // the entry without a url is skipped
        )
    }

    // ---- Signed-in user and their selected theme ----

    /**
     * A socket that supplies scripted user data ahead of [FakeHaServer]: `auth/current_user`, then
     * `frontend/get_user_data` with [userData] (the `theme` value, or null for none) and `frontend/subscribe_user_data`.
     */
    private fun userDataConnect(currentUser: JSONObject, userData: JSONObject?): (String) -> HaSocket = { url ->
        val inner = server.connect(url)
        val socket = server.sockets.last()
        fun reply(id: Int, result: Any) {
            socket.push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", result))
        }
        // The answer is queued before the fake server's own "unknown_command" failure, which then finds no waiter.
        SpySocket(inner, before = { msg ->
            val id = msg.optInt("id", -1)
            when (msg.optString("type")) {
                "auth/current_user" -> reply(id, currentUser)
                "frontend/get_user_data" -> reply(id, JSONObject().put("value", userData ?: JSONObject.NULL))
                "frontend/subscribe_user_data" -> reply(id, JSONObject.NULL)
            }
        })
    }

    @Test
    fun registryUpdateNeedsAnAdministratorOnTheSameConnection() {
        val user = JSONObject().put("id", "demo").put("is_admin", true)
        val c = connected(connect = userDataConnect(user, null))
        awaitCondition("verified user") { c.knownUserId != null }
        val connection = HaDashboardClient.Connection(c, requireNotNull(c.connection))
        assertTrue(connection.verifiedAdmin)
        val type = "config/entity_registry/update"
        val message = JSONObject().put("type", type).put("entity_id", "sensor.cabin").put("disabled_by", JSONObject.NULL)
        connection.update(message) { _, _ -> }
        awaitCondition("one update") { server.commands(type).size == 1 }
        server.dropConnection()
        awaitConnection(2) { c.knownUserId != null }
        assertFalse(connection.verifiedAdmin)
        var refused = false
        connection.update(message) { outcome, _ -> refused = outcome == ServiceCallOutcome.REFUSED }
        assertTrue(refused)
        assertEquals(1, server.commands(type).size)
    }

    @Test
    fun currentUserIsStoredFromAuthCurrentUser() {
        val user = JSONObject("""{"id": "u1", "name": "Wall Panel", "is_admin": false, "is_owner": false}""")
        val c = connected(connect = userDataConnect(user, null))
        // The last user request on the wire: its reply can't be read before the command is recorded.
        awaitCondition("user data subscribed") { server.commands("frontend/subscribe_user_data").isNotEmpty() }
        awaitCondition("currentUser") { c.currentUser.optString("id") == "u1" }
        assertFalse(HaDashboardClient.Connection(c, requireNotNull(c.connection)).verifiedAdmin)
        assertEquals("Wall Panel", c.currentUser.getString("name"))
        assertFalse(c.currentUser.getBoolean("is_admin"))
        assertEquals(JSONObject().toString(), newClient().currentUser.toString()) // empty until it arrives
        assertEquals(1, server.commands("auth/current_user").size)
        // The page hears of it, so islands whose pages stay get the user as it arrives (just after it's stored).
        awaitCondition("the listener heard of the user") { listener.users.isNotEmpty() }
        assertEquals(listOf("u1"), listener.users.map { it.optString("id") })
    }

    @Test
    fun themeSettingsComeFromTheirOwnKey() {
        connected(connect = userDataConnect(JSONObject(), JSONObject("""{"theme":"glass_dusk","dark":true}""")))
        awaitCondition("user theme") { listener.userThemes.isNotEmpty() }
        assertEquals("theme", server.commands("frontend/get_user_data").single().getString("key"))
        assertEquals(listOf<Pair<String?, Boolean?>>("glass_dusk" to true), listener.userThemes.toList())
    }

    @Test
    fun aThemeEventBeforeTheSubscriptionAckBeatsTheInitialRead() {
        server.holdTypes += "frontend/get_user_data"
        server.themeUserData = JSONObject("""{"theme":"stale"}""")
        server.initialThemeEvent = JSONObject("""{"theme":"glass","dark":false}""")
        connected()
        awaitCondition("initial event") { listener.userThemes.isNotEmpty() }
        server.release("frontend/get_user_data")
        val id = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "theme" }.getInt("id")
        server.pushEvent(id, JSONObject("""{"value":{"theme":"night","dark":true}}"""))
        awaitCondition("later event") { listener.userThemes.lastOrNull()?.first == "night" }
        assertEquals(listOf("glass" to false, "night" to true), listener.userThemes.toList())
    }

    @Test
    fun aNullLiveThemeSupersedesAnOlderReadWithoutClearingTheLocalChoice() {
        server.holdTypes += "frontend/get_user_data"
        server.themeUserData = JSONObject("""{"theme":"stale"}""")
        connected()
        awaitCondition("theme subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "theme" } }
        val id = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "theme" }.getInt("id")
        server.pushEvent(id, JSONObject("""{"value":null}"""))
        server.release("frontend/get_user_data")
        // A later event on the same socket proves the held read has been processed.
        server.pushEvent(id, JSONObject("""{"value":{"theme":"fresh"}}"""))
        awaitCondition("live theme") { listener.userThemes.lastOrNull()?.first == "fresh" }
        assertEquals(listOf("fresh" to null), listener.userThemes.toList())
    }

    @Test
    fun aNullPreferenceKeepsTheCurrentChoiceAndAnEmptyObjectClearsIt() {
        connected(connect = userDataConnect(JSONObject(), null))
        awaitCondition("theme subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "theme" } }
        val id = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "theme" }.getInt("id")
        server.pushEvent(id, JSONObject("""{"value":{"theme":"night","dark":false}}"""))
        server.pushEvent(id, JSONObject("""{"value":null}"""))
        server.pushEvent(id, JSONObject("""{"value":{"theme":"glass"}}"""))
        server.pushEvent(id, JSONObject("""{"value":{}}"""))
        awaitCondition("cleared") { listener.userThemes.size >= 3 && listener.userThemes.last() == (null to null) }
        assertEquals(listOf("night" to false, "glass" to null, null to null), listener.userThemes.toList())
    }

    @Test
    fun aProfileChangeRedrawsAndAsksForTheWordsInTheNewLanguage() {
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("language subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "language" } }
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            // HA's frontend applies the profile live (translations-mixin's user-data subscription): so does Vitro.
            server.pushEvent(sub.getInt("id"), JSONObject("""{"value": {"language": "de", "number_format": "decimal_comma", "time_format": "24"}}"""))
            awaitCondition("locale changed") { listener.localeChanges.get() == 1 }
            assertEquals(dev.glassworks.engine.vitro.data.FrontendLocale(language = "de", numberFormat = "decimal_comma", timeFormat = "24"),
                dev.glassworks.engine.vitro.data.HaLocale.current)
            // The entities' words again, in German.
            awaitCondition("German translations") { server.commands("frontend/get_translations").any { it.optString("language") == "de" } }
            // A format alone redraws too.
            server.pushEvent(sub.getInt("id"), JSONObject("""{"value": {"language": "de", "number_format": "comma_decimal"}}"""))
            awaitCondition("format changed") { listener.localeChanges.get() == 2 }
            assertEquals("comma_decimal", dev.glassworks.engine.vitro.data.HaLocale.current.numberFormat)
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * More Info of an entity outside the dashboard asks for its words at once (#1744) and says while they're on their
     * way. A domain HA refuses (the fake refuses `entity_component` translations) is done with, not waited for: a
     * sheet holding its body for it would otherwise wait for nothing (#1743's review).
     */
    @Test
    fun wordsHaRefusesAreNotWaitedFor() {
        server.holdTypes += "frontend/get_translations"
        val c = connected()
        assertTrue("on their way", c.loadDisplayFor(listOf("update.hallway_display_firmware")))
        // Every component's words first (#1749), which the fake refuses; then the update domain's alone, refused too.
        awaitCondition("every component's words asked for") { componentWordsAsks().any { !it.has("integration") } }
        server.release("frontend/get_translations")
        awaitCondition("then the update domain's words") { componentWordsAsks().any { "update" in it.integrations() } }
        awaitCondition("refused, and so no longer on their way") { !c.loadDisplayFor(listOf("update.hallway_display_firmware")) }
        assertFalse("nothing to ask for an id with no domain", c.loadDisplayFor(listOf("nodomain")))
    }

    /**
     * #1748 review: HA refusing a domain's icons doesn't end the wait for its words, still on their way; and words
     * asked for already (reserved, the request out) count as on their way.
     */
    @Test
    fun anIconRefusalDoesntEndTheWaitForWords() {
        server.holdTypes += "frontend/get_translations"
        val c = connected()
        assertTrue(c.loadDisplayFor(listOf("update.hallway_display_firmware")))
        awaitCondition("the update domain's icons refused") {
            server.commands("frontend/get_icons").any { m -> m.optString("category") == "entity_component" && m.optJSONArray("integration")?.toString()?.contains("\"update\"") == true } &&
                server.answered.count { it == "frontend/get_icons" } >= server.commands("frontend/get_icons").size
        }
        // One more round trip: its answer is read after the icons' refusal, so that refusal has been applied by then.
        val after = java.util.concurrent.CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "get_config")) { ok, _, _ -> after.complete(ok) }
        after.get(10, TimeUnit.SECONDS)
        assertTrue("its words are still on their way, asked for already", c.loadDisplayFor(listOf("update.hallway_display_firmware")))
        server.release("frontend/get_translations")
        awaitCondition("and refused too: nothing on its way") { !c.loadDisplayFor(listOf("update.hallway_display_firmware")) }
    }

    private fun componentWordsAsks() = server.commands("frontend/get_translations").filter { it.optString("category") == "entity_component" }
    private fun JSONObject.integrations(): List<String> = optJSONArray("integration")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()

    /**
     * #1749: at connect, every loaded component's state words in one request with no `integration`, as HA's
     * `hassConnected` loads them: a domain the dashboard doesn't follow (an update's More Info) has its words then.
     */
    @Test
    fun everyComponentsWordsComeInOneRequestAtConnect() {
        server.componentTranslations = JSONObject()
            .put("component.update.entity_component._.state.on", "Update available")
            .put("component.light.entity_component._.state.on", "On")
        val c = connected()
        awaitCondition("the update domain's words in") { HaDisplay.hasWords("update") }
        assertTrue("one request with no integration", componentWordsAsks().any { !it.has("integration") })
        assertEquals("Update available", HaDisplay.stateLabel(dev.glassworks.engine.vitro.data.EntityState("update.x", "on", emptyMap())))
        assertFalse("nothing to wait for in More Info: its words are in, its icons don't hold it", c.loadDisplayFor(listOf("update.x")))
        assertTrue("never asked for one by one", componentWordsAsks().none { "update" in it.integrations() || "light" in it.integrations() })
    }

    /**
     * #1749: while the connect request is out, the per-domain path doesn't ask for words again; the domains it lacked
     * (when `get_config` didn't list them as loaded) are asked for one by one once it's answered.
     */
    @Test
    fun wordsWaitForTheConnectRequestAndWhatItLackedIsAskedFor() {
        server.componentTranslations = JSONObject().put("component.light.entity_component._.state.on", "On")
        server.holdTypes += "frontend/get_translations"
        connected()
        awaitCondition("the connect request out") { componentWordsAsks().any { !it.has("integration") } }
        awaitCondition("the dashboard's icons asked for") { server.commands("frontend/get_icons").isNotEmpty() }
        assertTrue("no words asked for one by one meanwhile", componentWordsAsks().all { !it.has("integration") })
        server.release("frontend/get_translations")
        awaitCondition("the sensor domain's words asked for after it") { componentWordsAsks().any { "sensor" in it.integrations() } }
        val after = componentWordsAsks().filter { it.has("integration") }.flatMap { it.integrations() }
        assertFalse("not light's, which it brought", "light" in after)
    }

    /**
     * Cold-start dedup: when `get_config` reports loaded components (as real HA and Clarity's fakeha do), a
     * successful unfiltered connect request marks those loaded components answered even when they have no
     * `entity_component` keys, so no duplicate per-domain `frontend/get_translations` is sent.
     */
    @Test
    fun loadedComponentsInGetConfigAreNotAskedAgainAfterUnfilteredConnectRequest() {
        server.haConfig = JSONObject(server.haConfig.toString())
            .put("state", "RUNNING")
            .put("components", org.json.JSONArray(listOf("light", "sensor", "switch", "camera", "binary_sensor", "climate")))
        server.componentTranslations = JSONObject() // e.g. Clarity fakeha or domains with no entity_component keys
        val c = connected()
        awaitCondition("loaded components marked answered") { HaDisplay.hasWords("light") && HaDisplay.hasWords("sensor") }
        assertFalse("More Info for a loaded keyless domain does not wait", c.loadDisplayFor(listOf("climate.hall")))
        c.roundTrip()
        assertEquals("only the single unfiltered connect request", 1, componentWordsAsks().size)
        assertFalse("no integration filter on that single request", componentWordsAsks().single().has("integration"))
    }

    /**
     * Panel and HA boot together: a domain NOT yet in `get_config.components` when the unfiltered connect request goes
     * out must NOT be marked translated (which would make `stateLabel` show raw `on`/`off` instead of Vitro's fallback
     * like `Open`/`Closed`). Once HA loads the component (`component_loaded`), its real translations arrive and show.
     */
    @Test
    fun domainLoadingAfterUnfilteredAnswerKeepsFallbackUntilComponentLoaded() {
        server.haConfig = JSONObject(server.haConfig.toString())
            .put("state", "NOT_RUNNING")
            .put("components", org.json.JSONArray(listOf("light", "sensor")))
        server.componentTranslations = JSONObject().put("component.light.entity_component._.state.on", "Lit")
        val clock = ManualClock()
        val c = newClient(clock = clock)
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"))
        c.start(null)
        awaitCondition("unfiltered connect request answered") {
            HaDisplay.hasWords("light") && HaDisplay.hasWords("sensor") && server.eventSubscriptionId("component_loaded") != null
        }
        c.roundTrip()
        assertEquals("loaded components are not asked a second time", 1, componentWordsAsks().size)

        val door = dev.glassworks.engine.vitro.data.EntityState(
            "binary_sensor.front_door", "on", mapOf("device_class" to "door"),
        )
        assertFalse("unloaded domain is not marked translated", HaDisplay.hasWords("binary_sensor"))
        assertEquals("user sees fallback 'Open', not raw 'on'", "Open", door.formattedState())

        // HA now finishes loading binary_sensor and emits component_loaded.
        server.componentTranslations = JSONObject()
            .put("component.light.entity_component._.state.on", "Lit")
            .put("component.binary_sensor.entity_component.door.state.on", "Geöffnet")
        componentLoaded("binary_sensor")
        c.roundTrip()
        clock.advance(COMPONENT_LOADED_DEBOUNCE_MS)
        awaitCondition("binary_sensor translations fetched after component_loaded") { HaDisplay.hasWords("binary_sensor") }
        assertEquals("real HA translation replaces fallback", "Geöffnet", door.formattedState())
    }

    /**
     * If HA refuses the unfiltered connect request, the domains deferred while it was in flight fall back to
     * per-domain `entity_component` requests once the refusal lands.
     */
    @Test
    fun refusedConnectRequestFallsBackToPerDomainWords() {
        server.componentTranslations = null // fake refuses unfiltered entity_component
        server.holdTypes += "frontend/get_translations"
        connected()
        awaitCondition("the connect request out") { componentWordsAsks().any { !it.has("integration") } }
        awaitCondition("the dashboard's icons asked for") { server.commands("frontend/get_icons").isNotEmpty() }
        assertTrue("no per-domain words while connect request is in flight", componentWordsAsks().all { !it.has("integration") })
        server.release("frontend/get_translations")
        awaitCondition("per-domain fallback sent after refusal") {
            componentWordsAsks().any { "light" in it.integrations() || "sensor" in it.integrations() }
        }
    }

    /**
     * #1793: a cold start whose user's language isn't the device's asks for every component's words once, in the user's
     * language: the connect request waits for the language subscription's first event, rather than going out in the
     * device's language and again once the user's arrives (its first answer dropped).
     */
    @Test
    fun aColdStartAsksForEveryComponentsWordsOnceInTheUsersLanguage() {
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("language subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "language" } }
            awaitCondition("the display data asked for") { server.commands("config/entity_registry/list_for_display").isNotEmpty() }
            assertTrue("none before the user's language is known", componentWordsAsks().none { !it.has("integration") })
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("every component's words in German") { componentWordsAsks().any { !it.has("integration") && it.optString("language") == "de" } }
            Thread.sleep(300) // a second request, if one were coming, would be sent at once
            assertEquals("one request, in German", listOf("de"), componentWordsAsks().filter { !it.has("integration") }.map { it.optString("language") })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1794 review: a language event that never comes holds back the connect request (for LANGUAGE_WAIT_MS, #1826), not
     * the domains' words. While that request is merely wanted (not sent), each domain's words are asked for one by one as
     * before #1785: they wait for it only once it's out (DisplayRequests.load).
     */
    @Test
    fun noLanguageEventLeavesEachDomainsWordsAskedForAsBefore() {
        connected(connect = userDataConnect(JSONObject(), null))
        awaitCondition("the display data asked for") { server.commands("config/entity_registry/list_for_display").isNotEmpty() }
        awaitCondition("the dashboard's words asked for one by one") { componentWordsAsks().any { "light" in it.integrations() } }
        assertTrue("no connect request without the user's language", componentWordsAsks().none { !it.has("integration") })
    }

    /** #1793: a user whose language is the device's: the first event changes nothing, and the request goes out then. */
    @Test
    fun aColdStartInTheDevicesLanguageAsksForEveryComponentsWordsOnTheFirstEvent() {
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("language subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "language" } }
            awaitCondition("the display data asked for") { server.commands("config/entity_registry/list_for_display").isNotEmpty() }
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            val language = dev.glassworks.engine.vitro.data.HaLocale.current.language
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", language)))
            awaitCondition("every component's words, once the language is known") { componentWordsAsks().any { !it.has("integration") } }
            assertEquals(listOf(language), componentWordsAsks().filter { !it.has("integration") }.map { it.optString("language") })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * A camera asks `camera/capabilities` once its state is in, whether its view was built before the connection (a kept
     * config) or after. HA's entity and device lists are asked for before that, so HA has answered them by the time a
     * landing page's camera picks its player (CameraDoorbell).
     */
    @Test
    fun theRegistriesAreAskedForBeforeAnythingAStateCanTrigger() {
        val client = newClient()
        val asked = java.util.concurrent.atomic.AtomicBoolean()
        store.subscribe("light.lounge_lamp") { state ->
            if (state != null && asked.compareAndSet(false, true)) client.callWs(JSONObject().put("type", "camera/capabilities")) { _, _, _ -> }
        }
        client.subscribeViewEntities(null)
        client.start(null)
        awaitCondition("the camera's question") { server.commands("camera/capabilities").isNotEmpty() }
        val order = server.received.map { it.optString("type") }
        for (list in listOf("config/entity_registry/list_for_display", "config/device_registry/list")) {
            assertTrue("$list first: $order", order.indexOf(list) in 0 until order.indexOf("camera/capabilities"))
        }
    }

    /** The fake's delay for the domains' words (`entity_component`), which then land after every other answer. */
    private fun componentWordsLate(msg: JSONObject): Long = if (msg.optString("category") == "entity_component") 300L else 0L

    private fun entityWordsAsks() = server.commands("frontend/get_translations").filter { it.optString("category") == "entity" }

    /**
     * One request sent and answered after everything the client sent before it: the fake reads one socket in order, so
     * whatever went out before has been received by then. Counting after it waits on the requests, not on a clock.
     */
    private fun HaDashboardClient.roundTrip() {
        val answered = java.util.concurrent.CompletableFuture<Boolean>()
        callWs(JSONObject().put("type", "get_config")) { ok, _, _ -> answered.complete(ok) }
        answered.get(10, TimeUnit.SECONDS)
    }

    /** A washer of an integration whose entities have a `translation_key`, and a lamp of one whose don't; neither followed. */
    private fun keyedRegistry() {
        server.entityRegistryDisplay = JSONObject().put("entities", org.json.JSONArray()
            .put(JSONObject().put("ei", "sensor.washer_operation").put("pl", "home_connect").put("tk", "operation_state"))
            .put(JSONObject().put("ei", "light.porch").put("pl", "hue")))
        server.entityTranslations = JSONObject()
            .put("component.home_connect.entity.sensor.operation_state.state.run", "Running")
            .put("component.hue.entity.light.scene.name", "Scene")
    }

    /**
     * #1793: at connect, the `entity` words of the integrations whose entities the registry gives a `translation_key`,
     * whether or not the dashboard follows them, and only theirs (HA's frontend loads the whole category, megabytes on a
     * large install): More Info of such an entity has its words.
     */
    @Test
    fun anIntegrationsWordsComeAtConnectForTheRegistrysTranslationKeys() {
        keyedRegistry()
        // The domains' words answer late (a busy HA, or CI): the integration's can be in while its domain's are out. The
        // registry later still: its domain's words can be in before the registry says the washer reads its integration's.
        server.answerDelayOf = ::componentWordsLate
        server.answerDelayMs = { type -> if (type == "config/entity_registry/list_for_display") 1_500L else 0L }
        val c = connected()
        // Its words: its integration's, and its domain's (the fake refuses `entity_component`, so the sensor domain's are
        // settled by their own request's refusal, which comes after the integration's answer here).
        // Its integration's too: an entity the registry doesn't hold yet has no integration words to miss.
        awaitCondition("the washer's words in") {
            HaDisplay.hasPlatformWords("home_connect") && !HaDisplay.wordsMissing(listOf("sensor.washer_operation"))
        }
        assertEquals("one request, for the keyed integration only", listOf(listOf("home_connect")), entityWordsAsks().map { it.integrations() })
        assertFalse("its More Info doesn't wait", c.loadDisplayFor(listOf("sensor.washer_operation")))
        c.roundTrip() // what that sent (its icons, and its words if it asked again) is in
        assertEquals("not asked again for it", 1, entityWordsAsks().size)
    }

    /**
     * #1798 review: an entity of a keyed integration the dashboard follows: its integration's words are asked for once on
     * a first connect, not by the view's per-domain path and again by the connect's request.
     */
    @Test
    fun aFollowedKeyedEntitysIntegrationWordsAreAskedForOnce() {
        keyedRegistry()
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.washer_operation", JSONObject("{\"s\": \"run\", \"a\": {}, \"lc\": 1700000000.0, \"lu\": 1700000000.0}"))
        val c = connected()
        awaitCondition("the washer's words in") { HaDisplay.hasPlatformWords("home_connect") }
        c.roundTrip() // everything the startup sent for it is in
        assertEquals(1, entityWordsAsks().count { "home_connect" in it.integrations() })
    }

    /** #1798 review: an integration the registry gains later (`entity_registry_updated`) has its words asked for then. */
    @Test
    fun anIntegrationTheRegistryGainsLaterHasItsWordsAskedFor() {
        keyedRegistry()
        server.entityTranslations!!.put("component.miele.entity.sensor.program_phase.state.drying", "Drying")
        connected()
        awaitCondition("the first integration's words") { HaDisplay.hasPlatformWords("home_connect") }
        server.entityRegistryDisplay!!.getJSONArray("entities")
            .put(JSONObject().put("ei", "sensor.dryer_phase").put("pl", "miele").put("tk", "program_phase"))
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("the new integration's words asked for") { entityWordsAsks().any { it.integrations() == listOf("miele") } }
    }

    /** #1798 review: HA refusing the integrations' words ends More Info's wait for them, as for a domain's. */
    @Test
    fun refusedIntegrationWordsArentWaitedFor() {
        keyedRegistry()
        server.entityTranslations = null // the fake refuses the category
        val c = connected()
        awaitCondition("asked for") { entityWordsAsks().any { "home_connect" in it.integrations() } }
        awaitCondition("refused: nothing on its way") { !c.loadDisplayFor(listOf("sensor.washer_operation")) }
    }

    /** #1798 review: a language change asks for the integrations' words again, in the new language. */
    @Test
    fun aLanguageChangeAsksForTheIntegrationsWordsAgain() {
        keyedRegistry()
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            // The registry is in before the language (this connect's), and nothing goes out until the language is known.
            awaitCondition("the registry in") { HaDisplay.keyedPlatforms().contains("home_connect") }
            assertTrue("nothing before the user's language is known", entityWordsAsks().isEmpty())
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("the integration's words in German") { entityWordsAsks().any { "home_connect" in it.integrations() && it.optString("language") == "de" } }
            assertEquals("once", 1, entityWordsAsks().count { "home_connect" in it.integrations() })
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "fr")))
            awaitCondition("and again in French") { entityWordsAsks().any { "home_connect" in it.integrations() && it.optString("language") == "fr" } }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1798 review, #1826: a followed keyed entity's integration words wait for the user's language, as the connect's
     * request does: the per-domain path asks for its icons before it's known (the registry in first), not its words. The
     * language then turns out to be the device's, and the connect's request asks for them once.
     */
    @Test
    fun aFollowedKeyedEntitysIntegrationWordsWaitForTheLanguageAndAreAskedForOnce() {
        keyedRegistry()
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.washer_operation", JSONObject("{\"s\": \"run\", \"a\": {}, \"lc\": 1700000000.0, \"lu\": 1700000000.0}"))
        try {
            val c = connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("the view's request for its icons") { integrationIconAsks("home_connect") > 0 }
            c.roundTrip() // and its words, had it asked for them
            assertTrue("its words wait for the language", entityWordsAsks().isEmpty())
            assertTrue("the connect's request waits for the language", componentWordsAsks().none { !it.has("integration") })
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            val language = dev.glassworks.engine.vitro.data.HaLocale.current.language
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", language)))
            awaitCondition("the connect's request out") { componentWordsAsks().any { !it.has("integration") } }
            awaitCondition("then in") { HaDisplay.hasPlatformWords("home_connect") }
            c.roundTrip()
            assertEquals(1, entityWordsAsks().count { "home_connect" in it.integrations() })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1826: a followed keyed entity's integration words, with a user whose language isn't the device's, go out once, in
     * theirs: not first in the device's by the per-domain path and again in theirs by the language change.
     */
    @Test
    fun aFollowedKeyedEntitysIntegrationWordsGoOnceInTheUsersLanguage() {
        keyedRegistry()
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.washer_operation", JSONObject("{\"s\": \"run\", \"a\": {}, \"lc\": 1700000000.0, \"lu\": 1700000000.0}"))
        try {
            val c = connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("the view's request for its icons") { integrationIconAsks("home_connect") > 0 }
            c.roundTrip()
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("asked for in German") { entityWordsAsks().any { "home_connect" in it.integrations() && it.optString("language") == "de" } }
            c.roundTrip()
            assertEquals("once, in German", listOf("de"), entityWordsAsks().filter { "home_connect" in it.integrations() }.map { it.optString("language") })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1826: a language event that never comes holds the integration words back for [LANGUAGE_WAIT_MS] only, as it does
     * the connect's request: then the language Vitro has stays (as when HA refuses the subscription), and both go in it.
     */
    @Test
    fun aLanguageEventThatNeverComesHoldsTheWordsBackForAWhileOnly() {
        keyedRegistry()
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.washer_operation", JSONObject("{\"s\": \"run\", \"a\": {}, \"lc\": 1700000000.0, \"lu\": 1700000000.0}"))
        val clock = ManualClock()
        val c = newClient(connect = userDataConnect(JSONObject(), null), clock = clock)
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("the view's request for its icons") { integrationIconAsks("home_connect") > 0 }
        c.roundTrip()
        clock.advance(dev.glassworks.engine.vitro.data.LANGUAGE_WAIT_MS - 1)
        c.roundTrip()
        assertTrue("not yet", entityWordsAsks().isEmpty() && componentWordsAsks().none { !it.has("integration") })
        clock.advance(1)
        awaitCondition("the integration's words asked for") { entityWordsAsks().any { "home_connect" in it.integrations() } }
        awaitCondition("and every component's") { componentWordsAsks().any { !it.has("integration") } }
        c.roundTrip()
        assertEquals("each once", listOf(1, 1), listOf(
            entityWordsAsks().count { "home_connect" in it.integrations() }, componentWordsAsks().count { !it.has("integration") }))
    }

    private fun integrationIconAsks(integration: String) =
        server.commands("frontend/get_icons").count { it.optString("category") == "entity" && integration in it.integrations() }

    /**
     * #1798 review: a language change with a followed keyed entity: while the words in the new language are on their way
     * (held), its More Info waits for them and doesn't ask again; once they're in, it doesn't wait.
     */
    @Test
    fun aFollowedEntitysWordsInTheNewLanguageOnTheirWayArentAskedForAgain() {
        keyedRegistry()
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put("sensor.washer_operation", JSONObject("{\"s\": \"run\", \"a\": {}, \"lc\": 1700000000.0, \"lu\": 1700000000.0}"))
        try {
            val c = connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("the view's request for its icons") { integrationIconAsks("home_connect") > 0 }
            c.roundTrip()
            server.holdTypes += "frontend/get_translations"
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            fun german() = entityWordsAsks().count { "home_connect" in it.integrations() && it.optString("language") == "de" }
            awaitCondition("asked for in German") { german() > 0 }
            assertTrue("on their way", c.loadDisplayFor(listOf("sensor.washer_operation")))
            c.roundTrip() // what that sent is in
            assertEquals("in German once", 1, german())
            server.release("frontend/get_translations")
            awaitCondition("then in") { !c.loadDisplayFor(listOf("sensor.washer_operation")) }
            c.roundTrip()
            assertEquals("and not asked for again", 1, german())
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /** #1793: while that request is out, More Info of such an entity doesn't ask for the integration's words again. */
    @Test
    fun anIntegrationsWordsOnTheirWayArentAskedForAgain() {
        keyedRegistry()
        server.holdTypes += "frontend/get_translations"
        val c = connected()
        awaitCondition("the integration's words asked for") { entityWordsAsks().any { "home_connect" in it.integrations() } }
        assertTrue("on their way", c.loadDisplayFor(listOf("sensor.washer_operation")))
        awaitCondition("its icons asked for") { server.commands("frontend/get_icons").any { it.optString("category") == "entity" } }
        c.roundTrip() // and its words, had it asked for them again
        assertEquals("its words once", 1, entityWordsAsks().count { "home_connect" in it.integrations() })
        server.release("frontend/get_translations")
        awaitCondition("then in") { !c.loadDisplayFor(listOf("sensor.washer_operation")) }
    }

    /**
     * #1793: a More Info sheet waiting for its entity's words ([EntityStore.wordsWaiters]) is told as they land, while
     * an icon request is still out (held): not once every display request is in. Not before: told with them in.
     */
    @Test
    fun aSheetWaitingForWordsIsToldAsTheyLandWhileAnIconIsHeld() {
        keyedRegistry()
        server.holdTypes += "frontend/get_icons"
        server.holdTypes += "frontend/get_translations"
        val c = connected()
        val washer = "sensor.washer_operation"
        awaitCondition("the integration's words asked for") { entityWordsAsks().any { "home_connect" in it.integrations() } }
        val told = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        store.subscribe(washer) { told += !HaDisplay.wordsMissing(listOf(washer)) }
        val unwait = store.wordsWaiters.waitFor(washer)
        try {
            assertTrue("its words on their way", c.loadDisplayFor(listOf(washer)))
            awaitCondition("its icons asked for") { server.commands("frontend/get_icons").any { it.optString("category") == "entity" } }
            assertTrue("nothing yet", told.isEmpty())
            server.release("frontend/get_translations")
            awaitCondition("told, its icons still out") { told.contains(true) }
            assertFalse("not before its words were in", told.contains(false))
        } finally {
            unwait()
            server.release("frontend/get_icons")
        }
    }

    private fun componentLoaded(component: String) = server.pushEvent(server.eventSubscriptionId("component_loaded")!!,
        JSONObject().put("event_type", "component_loaded").put("data", JSONObject().put("component", component)))

    /**
     * #1793: a panel connected while HA starts has the words of the components HA loads since asked for once their
     * burst of `component_loaded` events pauses for 500 ms (HA's frontend's debounce, each event waiting it again):
     * theirs only, in one request of each category, the `entity` words for the integrations with `translation_key`
     * entities. A platform's event (`hue.light`) adds none. The client's timers run on [ManualClock].
     */
    @Test
    fun componentsHaLoadsWhileStartingHaveTheirWordsAskedForOnceTheirBurstPauses() {
        keyedRegistry()
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        val clock = ManualClock()
        val c = newClient(clock = clock)
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("component_loaded followed") { server.eventSubscriptionId("component_loaded") != null }
        awaitCondition("the integration's words at connect") { HaDisplay.hasPlatformWords("home_connect") }
        c.roundTrip()
        val before = server.commands("frontend/get_translations").size
        fun asks() = server.commands("frontend/get_translations").drop(before).map { it.optString("category") to it.integrations() }
        componentLoaded("miele")
        componentLoaded("hue.light")
        c.roundTrip() // the events are in
        clock.advance(300)
        componentLoaded("home_connect")
        c.roundTrip()
        clock.advance(300) // 500 ms after the first event, 300 after the last
        c.roundTrip()
        assertEquals("not while the burst goes on", emptyList<Pair<String, List<String>>>(), asks())
        clock.advance(200)
        awaitCondition("asked for") { asks().size == 2 }
        c.roundTrip()
        assertEquals(listOf("entity_component" to listOf("miele", "home_connect"), "entity" to listOf("home_connect")), asks())
    }

    /** A client started on HA in [state] (`get_config`'s: still starting by default), its timers on [clock]. */
    private fun startingClient(clock: ManualClock, connect: (String) -> HaSocket = server::connect, state: String = "NOT_RUNNING"): HaDashboardClient {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", state)
        val c = newClient(connect = connect, clock = clock)
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("component_loaded followed") { server.eventSubscriptionId("component_loaded") != null }
        c.roundTrip()
        c.roundTrip()
        return c
    }

    private fun asksNaming(integration: String) = server.commands("frontend/get_translations").filter { integration in it.integrations() }

    /** #1808 review: a burst's refetch still waiting when its connection drops asks for nothing. */
    @Test
    fun aBurstWaitingWhenTheConnectionDropsAsksForNothing() {
        val clock = ManualClock()
        val c = startingClient(clock)
        componentLoaded("miele")
        c.roundTrip()
        server.dropConnection()
        awaitCondition("dropped") { listener.disconnected.isNotEmpty() }
        clock.advance(COMPONENT_LOADED_DEBOUNCE_MS + 100)
        Thread.sleep(200) // anything the timer sent would be on the wire by now (no connection to send it on)
        assertEquals(emptyList<JSONObject>(), asksNaming("miele"))
    }

    /**
     * #1808 review: a language change while a burst waits asks for every component's words in the new language, which
     * covers the burst's: the burst asks for nothing after it.
     */
    @Test
    fun aLanguageChangeTakesOverAWaitingBurst() {
        try {
            val clock = ManualClock()
            val c = startingClient(clock, userDataConnect(JSONObject(), null))
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            val language = dev.glassworks.engine.vitro.data.HaLocale.current.language
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", language)))
            awaitCondition("the connect request out") { componentWordsAsks().any { !it.has("integration") } }
            componentLoaded("miele")
            c.roundTrip()
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("every component's words in German") { componentWordsAsks().any { !it.has("integration") && it.optString("language") == "de" } }
            clock.advance(COMPONENT_LOADED_DEBOUNCE_MS + 100)
            c.roundTrip()
            assertEquals(emptyList<JSONObject>(), asksNaming("miele"))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /** #1808 review: a burst over before the connect request is out (the language not known yet) leaves it to that one. */
    @Test
    fun aBurstBeforeTheConnectRequestIsLeftToIt() {
        try {
            val clock = ManualClock()
            val c = startingClient(clock, userDataConnect(JSONObject(), null))
            componentLoaded("miele")
            c.roundTrip()
            clock.advance(COMPONENT_LOADED_DEBOUNCE_MS + 100)
            c.roundTrip()
            assertEquals(emptyList<JSONObject>(), asksNaming("miele"))
            assertTrue("the connect request still waits for the language", componentWordsAsks().none { !it.has("integration") })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1809: `component_loaded` is followed before any request for every component's words goes, the startup's and a
     * language change's: HA handles a connection's messages in order, so a component it loads after the subscription has
     * an event, and one before is in that request's answer. No request goes twice for it.
     */
    @Test
    fun componentsAreFollowedBeforeEveryComponentsWordsAreAskedFor() {
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("every component's words in German") { componentWordsAsks().any { !it.has("integration") && it.optString("language") == "de" } }
            val followed = server.commands("subscribe_events").single { it.optString("event_type") == "component_loaded" }.getInt("id")
            val all = componentWordsAsks().filter { !it.has("integration") }
            assertTrue("after the subscription: ${all.map { it.getInt("id") }} against $followed", all.all { it.getInt("id") > followed })
            assertEquals("once, in the user's language", listOf("de"), all.map { it.optString("language") })
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1809: an integration added to a running HA has its words asked for: its component's once its burst of events
     * pauses, and its entities' (`translation_key`) once the registry has them (#1798), each once. More Info of its
     * entity doesn't wait for them then.
     */
    @Test
    fun anIntegrationAddedToARunningHaHasItsWordsAskedFor() {
        keyedRegistry()
        server.entityTranslations!!.put("component.miele.entity.sensor.program_phase.state.drying", "Drying")
        val clock = ManualClock()
        val c = startingClient(clock, state = "RUNNING")
        awaitCondition("the integration's words at connect") { HaDisplay.hasPlatformWords("home_connect") }
        c.roundTrip()
        componentLoaded("miele")
        componentLoaded("miele.sensor")
        c.roundTrip()
        clock.advance(COMPONENT_LOADED_DEBOUNCE_MS)
        awaitCondition("its component's words") { asksNaming("miele").isNotEmpty() }
        registryGainsADryer()
        c.roundTrip()
        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS)
        awaitCondition("its entities' words") { HaDisplay.hasPlatformWords("miele") }
        c.roundTrip()
        assertEquals(listOf("entity_component" to listOf("miele"), "entity" to listOf("miele")),
            asksNaming("miele").map { it.optString("category") to it.integrations() })
        assertFalse("its More Info doesn't wait", c.loadDisplayFor(listOf("sensor.dryer_phase")))
    }

    /** A `miele` entity with a `translation_key` the registry gains, told by `entity_registry_updated`. */
    private fun registryGainsADryer() {
        server.entityRegistryDisplay!!.getJSONArray("entities")
            .put(JSONObject().put("ei", "sensor.dryer_phase").put("pl", "miele").put("tk", "program_phase"))
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
    }

    /**
     * #1824: as HA sends them, the registry's update comes before the integration's `component_loaded`: its entities'
     * words are asked for once the registry's refetch has them, and the burst that ends after it doesn't ask for them
     * again (one `pw:` reservation since it loaded), only for its component's.
     */
    @Test
    fun anIntegrationWhoseRegistryUpdateComesFirstHasItsWordsAskedForOnce() {
        keyedRegistry()
        server.entityTranslations!!.put("component.miele.entity.sensor.program_phase.state.drying", "Drying")
        val clock = ManualClock()
        val c = startingClient(clock, state = "RUNNING")
        awaitCondition("the integration's words at connect") { HaDisplay.hasPlatformWords("home_connect") }
        c.roundTrip()
        registryGainsADryer()
        c.roundTrip()
        clock.advance(100)
        componentLoaded("miele")
        componentLoaded("miele.sensor")
        c.roundTrip()
        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS - 100) // the registry's refetch, 400 ms into the burst
        awaitCondition("its entities' words") { HaDisplay.hasPlatformWords("miele") }
        c.roundTrip()
        clock.advance(100) // the burst's end
        awaitCondition("its component's words") { asksNaming("miele").any { it.optString("category") == "entity_component" } }
        c.roundTrip()
        assertEquals(listOf("entity" to listOf("miele"), "entity_component" to listOf("miele")),
            asksNaming("miele").map { it.optString("category") to it.integrations() })
        assertFalse("its More Info doesn't wait", c.loadDisplayFor(listOf("sensor.dryer_phase")))
    }

    /**
     * #1809: many components loading at once on a running HA (an integration's reload, a restart's tail) ask for their
     * words once, when the burst pauses, not once each: one request of each category, naming them all.
     */
    @Test
    fun aBurstOfManyComponentsAsksOnce() {
        val clock = ManualClock()
        val c = startingClient(clock, state = "RUNNING")
        c.roundTrip()
        val before = server.commands("frontend/get_translations").size
        val names = (1..40).map { "integration_$it" }
        for (n in names) {
            componentLoaded(n)
            c.roundTrip()
            clock.advance(COMPONENT_LOADED_DEBOUNCE_MS / 5) // a burst that never pauses for its 500 ms
        }
        c.roundTrip()
        assertEquals("none while it goes on", before, server.commands("frontend/get_translations").size)
        clock.advance(COMPONENT_LOADED_DEBOUNCE_MS)
        awaitCondition("asked for") { server.commands("frontend/get_translations").size > before }
        c.roundTrip()
        assertEquals(listOf("entity_component" to names), server.commands("frontend/get_translations").drop(before).map { it.optString("category") to it.integrations() })
    }

    /**
     * #1808 review: the answer that brings a waiting sheet's words and is the last display request out tells it once (the
     * settle's re-render), not once for the words and again for the settle.
     */
    @Test
    fun theLastAnswerOutTellsAWaitingSheetOnce() {
        keyedRegistry()
        server.holdTypes += "frontend/get_translations"
        val c = connected()
        val washer = "sensor.washer_operation"
        awaitCondition("the integration's words asked for") { entityWordsAsks().any { "home_connect" in it.integrations() } }
        c.roundTrip() // every other display request is in: the held words are what's out
        val told = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        store.subscribe(washer) { told += !HaDisplay.wordsMissing(listOf(washer)) }
        val unwait = store.wordsWaiters.waitFor(washer)
        try {
            server.release("frontend/get_translations")
            awaitCondition("told") { told.contains(true) }
            c.roundTrip()
            c.roundTrip()
            assertEquals(listOf(true), told.toList())
        } finally {
            unwait()
        }
    }

    /**
     * HA's frontend strings, whose read for the first connection waits until the gate this returns opens. Installing them
     * changes the language (as a profile or browser language matched again would), so their callback, on HaFrontend's
     * thread (`vitro-frontend`), asks for every word again in it: a language change off the reader thread, at the moment
     * the test opens the gate. The language it changes to.
     */
    private fun aLanguageChangeFromHasStrings(gate: java.util.concurrent.CountDownLatch): String {
        val origin = FakeHaServer.BASE
        val served = mapOf(
            "$origin/" to """<html><script type="module" crossorigin src="/frontend_latest/app.abc123.js"></script></html>""",
            "$origin/frontend_latest/app.abc123.js" to
                """const r=JSON.parse('{"fragments":[],"translations":{"en":{"nativeName":"English","hash":"e1"}}}');""",
            "$origin/static/translations/en-e1.json" to """{"state":{"default":{"unavailable":"Unavailable"}}}""",
        )
        dev.glassworks.engine.vitro.data.HaFrontend.fetch = { url -> gate.await(10, TimeUnit.SECONDS); served[url]?.toByteArray() }
        val language = if (dev.glassworks.engine.vitro.data.HaLocale.current.language == "de") "fr" else "de"
        dev.glassworks.engine.vitro.data.HaFrontend.beforeInstall = {
            dev.glassworks.engine.vitro.data.HaLocale.applyUserData(JSONObject().put("language", language))
        }
        return language
    }

    /**
     * The every-component words requests (no `integration`) the client sent on connection [n]: none before it's made, so
     * a wait can poll it from the start (#1848).
     */
    private fun everyComponentsWordsOn(n: Int) = server.sockets.getOrNull(n - 1)?.received.orEmpty()
        .filter { it.optString("type") == "frontend/get_translations" && it.optString("category") == "entity_component" && !it.has("integration") }

    /**
     * #1824: a language change on HaFrontend's thread just after a reconnect's `auth_ok`, before its startup has run, asks
     * for nothing on that connection then: not every component's words before `component_loaded` is followed, nor any
     * domain's. The startup asks for them, after the subscription, in the new language, once.
     */
    @Test
    fun aLanguageChangeBeforeAReconnectsStartupWaitsForIt() {
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            val language = aLanguageChangeFromHasStrings(gate)
            listener.duringConnect = { n ->
                if (n == 2) {
                    gate.countDown()
                    assertTrue("the strings' callback ran", dev.glassworks.engine.vitro.data.HaFrontend.awaitIdle())
                }
            }
            connected()
            awaitCondition("every component's words on connection 1") { everyComponentsWordsOn(1).isNotEmpty() }
            server.dropConnection()
            awaitConnection(2, "every component's words in the new language") { everyComponentsWordsOn(2).any { it.optString("language") == language } }
            val sock = server.sockets[1]
            awaitCondition("component_loaded followed") { server.eventSubscriptionId("component_loaded") != null }
            val followed = server.eventSubscriptionId("component_loaded")!!
            val display = sock.received.filter { it.optString("type") == "frontend/get_translations" || it.optString("type") == "frontend/get_icons" }
            assertTrue("none before the subscription ($followed): ${display.map { it.getInt("id") }}", display.all { it.getInt("id") > followed })
            assertEquals("once, in the new language", listOf(language), everyComponentsWordsOn(2).map { it.optString("language") })
        } finally {
            gate.countDown()
            listener.duringConnect = null
            dev.glassworks.engine.vitro.data.HaFrontend.beforeInstall = null
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1826: a language change on HaFrontend's thread between connections (the last one dropped, the next not signed in
     * yet) doesn't mark the next connection as having asked for every component's words: its startup asks for them.
     */
    @Test
    fun aLanguageChangeBetweenConnectionsLeavesTheNextOneItsRequest() {
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            val language = aLanguageChangeFromHasStrings(gate)
            val c = newClient(tokens = { _, done ->
                tokenCalls += false
                if (tokenCalls.size == 2) {
                    gate.countDown()
                    dev.glassworks.engine.vitro.data.HaFrontend.awaitIdle()
                }
                done(HaToken.Ok(FakeHaServer.TOKEN))
            })
            c.subscribeViewEntities(null)
            // #1848: what a wait polls before its connection is made (the race, every run): nothing yet, never a throw.
            assertEquals("no connection 1 yet", emptyList<JSONObject>(), everyComponentsWordsOn(1))
            c.start(null)
            awaitCondition("every component's words on connection 1") { everyComponentsWordsOn(1).isNotEmpty() }
            server.dropConnection()
            awaitConnection(2, "every component's words in the new language") { everyComponentsWordsOn(2).any { it.optString("language") == language } }
        } finally {
            gate.countDown()
            dev.glassworks.engine.vitro.data.HaFrontend.beforeInstall = null
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1834 review: a reconnect while a language change starts (on HaFrontend's thread, before it forgets the words in
     * the old language): the new connection's words, asked for and in, are forgotten only to be asked for again on it,
     * every component's included, never left missing until another refresh.
     */
    @Test
    fun aReconnectAsALanguageChangeStartsLeavesNoWordsMissing() {
        server.componentTranslations = JSONObject()
            .put("component.update.entity_component._.state.on", "Update available")
            .put("component.light.entity_component._.state.on", "On")
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            val language = aLanguageChangeFromHasStrings(gate)
            val c = connected()
            awaitCondition("every component's words on connection 1") { HaDisplay.hasWords("update") }
            dev.glassworks.engine.vitro.data.languageChangeSeamForTests = {
                dev.glassworks.engine.vitro.data.languageChangeSeamForTests = null
                server.dropConnection()
                awaitConnection(2, "every component's words asked for in the new language") {
                    everyComponentsWordsOn(2).any { it.optString("language") == language }
                }
                c.roundTrip() // and in
            }
            gate.countDown()
            assertTrue("the strings' callback ran", dev.glassworks.engine.vitro.data.HaFrontend.awaitIdle(20_000))
            awaitCondition("every component's words again, after the change forgot them", timeoutMs = 5_000) { HaDisplay.hasWords("update") }
            assertEquals("asked for again on connection 2", 2, everyComponentsWordsOn(2).size)
        } finally {
            gate.countDown()
            dev.glassworks.engine.vitro.data.languageChangeSeamForTests = null
            dev.glassworks.engine.vitro.data.HaFrontend.beforeInstall = null
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /**
     * #1826: the connect request's answer, the last display request out, brings a waiting sheet's words and leaves a
     * domain it lacked to ask for: the sheet is told then, not once that domain's words are in a round trip later.
     */
    @Test
    fun aSheetIsToldWhenTheLastAnswerOutBringsItsWordsAndAsksForMore() {
        server.componentTranslations = JSONObject().put("component.light.entity_component._.state.on", "On")
        server.holdTypes += "frontend/get_translations"
        // The domains it lacked: their words take long enough to tell a sheet told then from one told now.
        server.answerDelayOf = { m ->
            val lacked = m.optString("type") == "frontend/get_translations" && m.optString("category") == "entity_component" && m.has("integration")
            if (lacked) 10_000L else 0L
        }
        val c = connected()
        val lamp = "light.lounge_lamp"
        awaitCondition("the connect request out") { componentWordsAsks().any { !it.has("integration") } }
        c.roundTrip() // every other display request is in: the held words are what's out
        val told = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        store.subscribe(lamp) { told += !HaDisplay.wordsMissing(listOf(lamp)) }
        val unwait = store.wordsWaiters.waitFor(lamp)
        try {
            assertTrue("its words on their way", HaDisplay.wordsMissing(listOf(lamp)))
            server.release("frontend/get_translations")
            awaitCondition("the sensor domain's words asked for after it") { componentWordsAsks().any { "sensor" in it.integrations() } }
            awaitCondition("told, the sensor domain's words still out", timeoutMs = 5_000) { told.contains(true) }
            assertFalse("not before its words were in", told.contains(false))
        } finally {
            unwait()
        }
    }

    /** #1749: a language change asks for every component's words again, in the new language. */
    @Test
    fun aLanguageChangeAsksForEveryComponentsWordsAgain() {
        try {
            connected(connect = userDataConnect(JSONObject(), null))
            awaitCondition("language subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "language" } }
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
            awaitCondition("every component's words in German") { componentWordsAsks().any { !it.has("integration") && it.optString("language") == "de" } }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    /** #1748 review: what HA refused is asked for again on the next connection, as what it answered is. */
    @Test
    fun refusalsAreForgottenOnANewConnection() {
        HaDisplay.connectionTo("http://192.0.2.10:8123")
        HaDisplay.refused(component = true, icons = false, names = listOf("update"))
        HaDisplay.refused(component = true, icons = true, names = listOf("update"))
        assertTrue(HaDisplay.missingFor(listOf("update.x")).first.isEmpty())
        HaDisplay.connectionTo("http://192.0.2.10:8123")
        assertEquals(setOf("update"), HaDisplay.missingFor(listOf("update.x")).first)
    }

    @Test
    fun theUserRequestsComeAfterTheFirstElevenStartupRequests() {
        connected(connect = userDataConnect(JSONObject(), null))
        awaitCondition("user data asked") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "theme" } }
        val types = server.received.toList().drop(1).map { it.getString("type") }
        val userIdx = types.indexOf("auth/current_user")
        val subIdx = types.indexOf("subscribe_entities")
        assertTrue("auth/current_user precedes subscribe_entities ($userIdx < $subIdx)", userIdx in 0 until subIdx)
        assertEquals(
            listOf("frontend/get_user_data", "frontend/subscribe_user_data"),
            types.drop(subIdx + 1).take(2),
        )
    }

    // ---- Admin-only dashboards (#887) ----

    private val wallUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")

    private fun started(path: String?): HaDashboardClient = newClient().also {
        it.subscribeViewEntities(null)
        it.start(path)
    }

    @Test
    fun anAdminOnlyDashboardIsRefusedForAUserWhoIsntAnAdministrator() {
        server.currentUser = wallUser
        val c = started("admin-only")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        // HA answered its config (it does for anyone): its frontend is what refuses it, and so does Vitro.
        assertEquals("admin-only", server.commands("lovelace/config").single().getString("url_path"))
        assertEquals(listOf<String?>("admin-only"), listener.refused.toList())
        assertTrue(listener.configs.isEmpty())
        assertTrue(listener.failedConfigs.isEmpty())
        assertFalse(c.mayOpen("admin-only"))
        assertTrue(c.mayOpen("wall-test"))
        assertTrue("the default dashboard is never admin only", c.mayOpen(null))
        // A path that is none of the user's panels: HA's frontend routes it to the user's default panel.
        assertFalse(c.mayOpen("not-listed"))
        // The user's list leaves the admin-only dashboard out, as HA's frontend does.
        awaitCondition("dashboards") { listener.dashboards.isNotEmpty() }
        assertEquals(listOf("wall-test"), listener.dashboards.single().map { it.urlPath })
        // Another dashboard on the same connection is drawn.
        c.fetchDashboard("wall-test")
        awaitCondition("wall-test") { listener.configs.isNotEmpty() }
        assertEquals("wall-test", listener.configs.single().first)
        assertEquals(1, listener.refused.size)
    }

    @Test
    fun anAdministratorOpensAnAdminOnlyDashboard() {
        val c = started("admin-only")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertEquals("admin-only", listener.configs.single().first)
        assertTrue(listener.refused.isEmpty())
        assertTrue(c.mayOpen("admin-only"))
    }

    @Test
    fun aUserHomeAssistantWontNameIsNoAdministrator() {
        // auth/current_user refused: HA's frontend has no hass.user, so no administrator.
        server.currentUser = null
        val c = started("admin-only")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertTrue(listener.configs.isEmpty())
        assertFalse(c.mayOpen("admin-only"))
    }

    @Test
    fun noConfigOrDashboardListIsHandedOnBeforeTheUserIsKnown() {
        server.holdCurrentUser = true
        val c = started("wall-test")
        // The entity snapshot comes after the config's answer on the wire: by then the config has been read and held.
        awaitCondition("config answered, user not") {
            server.commands("auth/current_user").isNotEmpty() && store["sensor.kitchen_temp"] != null
        }
        assertTrue("no config before the user", listener.configs.isEmpty())
        assertTrue("no dashboard list before the user", listener.dashboards.isEmpty())
        val id = server.commands("auth/current_user").single().getInt("id")
        server.sockets.last().push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", wallUser))
        awaitCondition("config") { listener.configs.isNotEmpty() && listener.dashboards.isNotEmpty() }
        assertEquals("wall-test", listener.configs.single().first)
        assertEquals("wall-user", c.currentUser.getString("id"))
    }

    @Test
    fun aReconnectAsksAgainWhoTheUserIsBeforeHandingOnAConfig() {
        // An administrator first: the admin-only dashboard is drawn.
        val c = started("admin-only")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertEquals(c.currentUser.getString("id"), c.knownUserId)
        // The user loses the role in HA; the connection drops. The new one's config may answer before the user does.
        server.currentUser = wallUser
        server.holdCurrentUser = true
        server.dropConnection()
        awaitCondition("config asked again, user not answered") {
            server.commands("auth/current_user").size == 2 && server.commands("subscribe_entities").size == 2
        }
        assertEquals("nothing handed on with the last connection's user", 1, listener.configs.size)
        assertNull("nobody is exempt from a confirmation by the last connection's user", c.knownUserId)
        val id = server.commands("auth/current_user").last().getInt("id")
        server.sockets.last().push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", wallUser))
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals(1, listener.configs.size)
        assertEquals("wall-user", c.knownUserId)
    }

    @Test
    fun nobodyIsKnownOnceTheConnectionEnds() {
        val c = started("wall-test")
        awaitCondition("the user") { c.knownUserId != null }
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("nobody known while it's down") { c.knownUserId == null }
        assertTrue("the last record stays, for what may show it", c.currentUser.has("id"))
        assertFalse(c.mayOpen("not-in-panels"))
        assertFalse(c.accessKnown())
    }

    @Test
    fun aRefusedUserLookupAfterAnAdministratorsIsNoAdministrator() {
        val c = started("admin-only")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertTrue(c.currentUser.getBoolean("is_admin"))
        server.currentUser = null
        server.dropConnection()
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertFalse("the last user isn't kept", c.currentUser.has("is_admin"))
        assertFalse(c.mayOpen("admin-only"))
    }

    @Test
    fun withNoPanelsOnlyTheDefaultDashboardIsDrawnForANonAdmin() {
        // HA refused get_panels: which panels the user has is unknown.
        server.failPanels = true
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        // HA's frontend decides any named dashboard for a user who isn't an administrator.
        assertTrue(listener.configs.isEmpty())
        assertFalse(c.mayOpen("wall-test"))
        assertTrue(c.mayOpen(null))
        c.fetchDashboard(null)
        awaitCondition("default dashboard") { listener.configs.isNotEmpty() }
    }

    @Test
    fun withNoPanelsAnAdministratorOpensAnyDashboard() {
        server.failPanels = true
        val c = started("admin-only")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertTrue(listener.refused.isEmpty())
        assertTrue(c.mayOpen("admin-only"))
    }

    @Test
    fun aPanelOverrideMakesADashboardAdminOnlyThoughItsOwnConfigSaysNot() {
        // frontend/update_panel stored require_admin over wall-test, whose dashboard config says false: get_panels
        // leaves it out for a non-admin, and so does Vitro, its list included.
        server.panelRequireAdmin["wall-test"] = true
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertTrue(listener.configs.isEmpty())
        assertFalse(c.mayOpen("wall-test"))
        awaitCondition("dashboards") { listener.dashboards.isNotEmpty() }
        assertEquals(emptyList<String>(), listener.dashboards.single().map { it.urlPath })
        // The other way round: an admin-only dashboard opened to everyone.
        listener.refused.clear()
        server.panelRequireAdmin["admin-only"] = false
        awaitCondition("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        server.pushPanelsUpdated()
        c.fetchDashboard("admin-only")
        awaitCondition("admin-only, overridden open") { listener.configs.isNotEmpty() }
        assertEquals("admin-only", listener.configs.single().first)
    }

    @Test
    fun aDashboardMadeAdminOnlyWhileOnScreenIsRefusedWithoutAReconnect() {
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertTrue(listener.refused.isEmpty())
        awaitCondition("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        // An administrator makes it admin only in HA: HA fires panels_updated, and the dashboard on screen goes.
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals(listOf<String?>("wall-test"), listener.refused.toList())
        assertEquals("the same connection", 1, server.connectUrls.size)
        assertEquals(2, server.commands("get_panels").size)
        assertFalse(c.mayOpen("wall-test"))
        // The Dashboard select is told too.
        awaitCondition("dashboards again") { listener.dashboards.size == 2 }
        assertEquals(emptyList<String>(), listener.dashboards.last().map { it.urlPath })
    }

    @Test
    fun aDashboardRevokedWhileTheFallbackShowedIsRefusedOnItsCachedReturn() {
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        awaitCondition("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        // The page leaves for HA's frontend; meanwhile wall-test becomes admin only.
        c.releaseDashboard()
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        awaitCondition("panels asked again") { server.commands("get_panels").size == 2 }
        awaitCondition("dashboards again") { listener.dashboards.size == 2 }
        assertTrue("nothing on screen to refuse yet", listener.refused.isEmpty())
        // Back to it from the page's cache, no fetch: still checked, and refused.
        c.claimDashboard("wall-test")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals(listOf<String?>("wall-test"), listener.refused.toList())
        assertEquals("no new config asked", 1, server.commands("lovelace/config").size)
        // A dashboard the user may still open comes back as it was.
        listener.refused.clear()
        c.claimDashboard(null)
        Thread.sleep(200)
        assertTrue(listener.refused.isEmpty())
    }

    @Test
    fun aStaleAnswerLeavesTheNewerClaimToBeChecked() {
        // wall-test's config answers, but waits for the user; meanwhile the page claims the default dashboard back.
        server.currentUser = wallUser
        server.holdCurrentUser = true
        val c = started("wall-test")
        awaitCondition("config answered, user not") {
            server.commands("auth/current_user").isNotEmpty() && store["sensor.kitchen_temp"] != null
        }
        c.claimDashboard(null)
        val id = server.commands("auth/current_user").single().getInt("id")
        server.sockets.last().push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", wallUser))
        awaitCondition("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        awaitCondition("dashboards") { listener.dashboards.isNotEmpty() }
        // The stale wall-test answer is neither handed on nor taken as the claim.
        assertTrue(listener.configs.isEmpty())
        assertTrue(listener.refused.isEmpty())
        // The default dashboard is the claim: made admin only, it's refused.
        server.panelRequireAdmin["lovelace"] = true
        server.pushPanelsUpdated()
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals(listOf<String?>(null), listener.refused.toList())
    }

    @Test
    fun aConfigWaitsForThePanelsAHaChangeAsksForAgain() {
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        awaitCondition("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        // HA's panels change; the panels and the config are asked again, and HA now refuses the user wall-test.
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        c.fetchDashboard("wall-test")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals("the second config isn't handed on with the old panels", 1, listener.configs.size)
    }

    @Test
    fun aRefusedDashboardListLeavesAccessToThePanels() {
        // lovelace/dashboards/list only feeds the Dashboard select: its error changes nothing of who opens what.
        server.failDashboardList = true
        server.currentUser = wallUser
        val c = started("wall-test")
        awaitCondition("config") { listener.configs.isNotEmpty() }
        assertTrue(c.mayOpen("wall-test"))
        assertFalse(c.mayOpen("admin-only"))
        assertTrue("no list to report", listener.dashboards.isEmpty())
    }

    @Test
    fun theDefaultDashboardIsTheLovelacePanel() {
        // get_panels is the rule for the default dashboard too: an override can make it admin only.
        server.panelRequireAdmin["lovelace"] = true
        server.currentUser = wallUser
        val c = started(null)
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertEquals(listOf<String?>(null), listener.refused.toList())
        assertFalse(c.mayOpen(null))
    }

    @Test
    fun aRefusedDashboardThatHaHasNoConfigForIsStillRefused() {
        // HA's frontend never asks for it: no panel. Its missing config doesn't make it HA's frontend's to auto-generate.
        server.currentUser = wallUser
        server.missingDashboards = setOf("admin-only")
        started("admin-only")
        awaitCondition("refused") { listener.refused.isNotEmpty() }
        assertTrue(listener.failedConfigs.isEmpty())
    }

    // ---- Lovelace config ----

    @Test
    fun theDefaultDashboardIsRequestedWithoutAUrlPath() {
        connected(dashboardPath = null)
        val msg = server.commands("lovelace/config").single()
        assertFalse(msg.has("url_path"))
        val (path, config) = listener.configs[0]
        assertNull(path)
        assertEquals("Test Home", config.title)
        assertEquals(listOf("Living", "Wall"), config.views.map { it.title })
        assertEquals(listOf("sections", "panel"), config.views.map { it.type })
    }

    @Test
    fun aNamedDashboardIsRequestedByUrlPath() {
        connected(dashboardPath = "wall-test")
        assertEquals("wall-test", server.commands("lovelace/config").single().getString("url_path"))
        assertEquals("wall-test", listener.configs[0].first)
    }

    @Test
    fun fetchDashboardSwitchesOverTheLiveSocketAndFailuresAreSilent() {
        // "missing" is not among HA's panels (a deleted or nonexistent dashboard), so HA's config_not_found fails
        // instead of generating HA's default view (#1602). Wait for that failure to settle before switching to
        // "wall-test", so the test never races the two answers.
        server.missingDashboards = emptySet()
        val c = connected()
        server.missingDashboards = setOf("missing")
        c.fetchDashboard("missing")
        awaitCondition("missing failed") { listener.failedConfigs.size == 1 }
        assertEquals(listOf<Pair<String?, String>>("missing" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertEquals(listOf<String?>(null), listener.configs.map { it.first })
        c.fetchDashboard("wall-test")
        awaitCondition("second config") { listener.configs.size >= 2 }
        assertEquals(listOf<String?>(null, "wall-test"), listener.configs.map { it.first })
        assertEquals(
            listOf<String?>(null, "missing", "wall-test"),
            server.commands("lovelace/config").map { if (it.has("url_path")) it.getString("url_path") else null },
        )
        assertEquals(1, server.connectUrls.size) // same connection
    }

    @Test
    fun aSupersededDashboardFetchDropsItsLateAnswer() {
        val c = connected()
        server.holdTypes += "lovelace/config"
        c.fetchDashboard("missing")
        awaitCondition("missing requested") { server.commands("lovelace/config").size == 2 }
        c.fetchDashboard("wall-test")
        awaitCondition("wall-test requested") { server.commands("lovelace/config").size == 3 }
        // Both answers arrive after requestedDashboardPath moved to wall-test: missing's no-config answer is dropped.
        server.release("lovelace/config")
        awaitCondition("wall-test config") { listener.configs.any { it.first == "wall-test" } }
        assertEquals(listOf<String?>(null, "wall-test"), listener.configs.map { it.first })
        assertTrue(listener.failedConfigs.isEmpty())
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun lovelaceUpdatedEventRefetchesTheCurrentDashboard() {
        connected(dashboardPath = "wall-test")
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitCondition("refetched config") { listener.configs.size == 2 }
        val msgs = server.commands("lovelace/config")
        assertEquals(2, msgs.size)
        assertEquals("wall-test", msgs[1].getString("url_path"))
    }

    @Test
    fun themesUpdatedEventRefetchesThemes() {
        connected()
        server.pushEvent(server.eventSubscriptionId("themes_updated")!!, JSONObject().put("event_type", "themes_updated"))
        awaitCondition("refetched themes") { listener.themes.size == 2 }
        assertEquals(2, server.commands("frontend/get_themes").size)
    }

    // ---- Entities ----

    @Test
    fun withoutAViewFilterTheClientSubscribesToEveryEntity() {
        connected()
        assertFalse(server.commands("subscribe_entities").single().has("entity_ids"))
        awaitCondition("entities") { store.size() == 4 }
        assertEquals("on", store["light.lounge_lamp"]!!.state)
        assertEquals("21.5\u00A0°C", store["sensor.kitchen_temp"]!!.formattedState())
        assertEquals("Closed", store["binary_sensor.front_door"]!!.formattedState())
    }

    @Test
    fun nothingIsSubscribedUntilAViewPicksItsEntities() {
        // Every entity at once can outgrow the socket's message limit on a large HA: the view's scope comes first.
        val c = newClient()
        c.start(null)
        awaitCondition("startup sequence") { listener.dashboards.isNotEmpty() && listener.themes.isNotEmpty() }
        readerBarrier(c)
        assertTrue(server.commands("subscribe_entities").isEmpty())
        c.subscribeViewEntities(setOf("light.lounge_lamp"))
        awaitCondition("scoped subscription") { server.commands("subscribe_entities").isNotEmpty() }
        assertEquals("light.lounge_lamp", server.commands("subscribe_entities").single().getJSONArray("entity_ids").getString(0))
    }

    @Test
    fun aViewFilterSetBeforeConnectingScopesTheFirstSubscription() {
        val c = newClient()
        c.subscribeViewEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"))
        c.start(null)
        awaitCondition("subscription") { server.commands("subscribe_entities").isNotEmpty() }
        val ids = server.commands("subscribe_entities").single().getJSONArray("entity_ids")
        assertEquals(setOf("light.lounge_lamp", "sensor.kitchen_temp"), (0 until ids.length()).map { ids.getString(it) }.toSet())
        awaitCondition("scoped entities") { store.size() == 2 }
        assertEquals(setOf("light.lounge_lamp", "sensor.kitchen_temp"), store.all().keys)
        assertNull(store["sensor.unreferenced_power"]) // never asked for, never sent
    }

    @Test
    fun changingTheViewResubscribesAndDropsTheOldSubscription() {
        val c = connected()
        awaitCondition("first entities") { store.size() == 4 }
        val first = server.commands("subscribe_entities").single().getInt("id")

        c.subscribeViewEntities(setOf("sensor.kitchen_temp"))
        awaitCondition("resubscribed") { server.commands("subscribe_entities").size == 2 && server.commands("unsubscribe_events").isNotEmpty() }
        val unsub = server.commands("unsubscribe_events").single()
        assertEquals(first, unsub.getInt("subscription"))
        val subs = server.commands("subscribe_entities")
        assertEquals(2, subs.size)
        assertEquals(listOf("sensor.kitchen_temp"), subs[1].getJSONArray("entity_ids").let { a -> (0 until a.length()).map { a.getString(it) } })

        // The same view again is a no-op on the wire.
        c.subscribeViewEntities(setOf("sensor.kitchen_temp"))
        Thread.sleep(150) // writes are queued: give a wrongly sent one time to land
        assertEquals(2, server.commands("subscribe_entities").size)
        assertEquals(1, server.commands("unsubscribe_events").size)

        // Events for the dropped subscription no longer reach the store; the new one's do.
        server.pushEvent(first, JSONObject("""{"c": {"light.lounge_lamp": {"+": {"s": "off"}}}}"""))
        server.pushEvent(subs[1].getInt("id"), JSONObject("""{"c": {"sensor.kitchen_temp": {"+": {"s": "22.0"}}}}"""))
        awaitCondition("new subscription's diff") { store["sensor.kitchen_temp"]!!.state == "22.0" }
        assertEquals("on", store["light.lounge_lamp"]!!.state)
    }

    @Test
    fun changingTheViewNeverWaitsForTheSnapshotBeingApplied() {
        // The reader applies the first snapshot under the store's write lock; here a store listener holds it there.
        val inSnapshot = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        store.subscribe("light.lounge_lamp") { s ->
            if (s != null && inSnapshot.count > 0) {
                inSnapshot.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val c = newClient()
        val accepted = listener.acceptedSnapshots
        c.subscribeViewEntities(null)
        c.start(null)
        assertTrue("snapshot reached the store", inSnapshot.await(10, TimeUnit.SECONDS))
        try {
            // The UI thread switching views meanwhile returns at once instead of waiting for the lock.
            val switched = CompletableFuture.runAsync { c.subscribeViewEntities(setOf("sensor.kitchen_temp")) }
            switched.get(2, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        // The retired snapshot's mark doesn't land: the new subscription's own does, once its first event arrives.
        awaitCondition("resubscribed") { server.commands("subscribe_entities").size == 2 }
        awaitCondition("new snapshot") { store["sensor.kitchen_temp"] != null && store.isMissing("sensor.not_in_ha").not() }
        awaitCondition("the current snapshot reached the banner") { setOf("sensor.kitchen_temp") in accepted }
        assertEquals("the retired all-entities answer must not clear the banner", listOf(setOf("sensor.kitchen_temp")), accepted.toList())
        c.subscribeViewEntities(setOf("sensor.kitchen_temp", "sensor.not_in_ha"))
        awaitCondition("missing entity reported by the third subscription") { store.isMissing("sensor.not_in_ha") }
    }

    // ---- The dashboard's entities, once per connection (G-performance L3, fix B) ----

    private fun ids(m: JSONObject): Set<String> = m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()

    @Test
    fun theViewsOwnEntitiesAreAskedForFirstAndEachEntityOnce() {
        val c = newClient()
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door"), first = setOf("sensor.kitchen_temp"), additive = true)
        c.start(null)
        awaitCondition("both parts") { server.commands("subscribe_entities").size == 2 }
        val subs = server.commands("subscribe_entities")
        assertEquals(setOf("sensor.kitchen_temp"), ids(subs[0]))
        assertEquals(setOf("light.lounge_lamp", "binary_sensor.front_door"), ids(subs[1]))
        awaitCondition("every state") { store.size() == 3 }
        // Diffs of either part reach the store.
        server.pushEvent(subs[0].getInt("id"), JSONObject("""{"c": {"sensor.kitchen_temp": {"+": {"s": "22.0"}}}}"""))
        server.pushEvent(subs[1].getInt("id"), JSONObject("""{"c": {"binary_sensor.front_door": {"+": {"s": "on"}}}}"""))
        awaitCondition("both diffs") { store["sensor.kitchen_temp"]!!.state == "22.0" && store["binary_sensor.front_door"]!!.state == "on" }
    }

    @Test
    fun aDashboardThatGrowsSubscribesOnlyTheNewIds() {
        val c = newClient()
        val first = setOf("light.lounge_lamp", "sensor.kitchen_temp", "sensor.gone_early")
        c.followEntities(first, additive = true)
        c.start(null)
        awaitCondition("first subscription") { server.commands("subscribe_entities").size == 1 && store.isMissing("sensor.gone_early") }
        // A view switch on the same dashboard, with another view's entities first: nothing on the wire.
        c.followEntities(first, first = setOf("sensor.kitchen_temp"), additive = true)
        // A config change that adds a card: only its entity, and one HA doesn't have.
        val grown = first + setOf("binary_sensor.front_door", "sensor.not_in_ha")
        c.followEntities(grown, additive = true)
        awaitCondition("the new ids") { server.commands("subscribe_entities").size == 2 }
        assertEquals(setOf("binary_sensor.front_door", "sensor.not_in_ha"), ids(server.commands("subscribe_entities")[1]))
        assertTrue("nothing dropped", server.commands("unsubscribe_events").isEmpty())
        awaitCondition("the new part's answer") { store["binary_sensor.front_door"] != null && store.isMissing("sensor.not_in_ha") }
        // The first part's answer still counts: what it said doesn't exist still doesn't.
        assertTrue(store.isMissing("sensor.gone_early"))
        // Never asked for: unknown, not missing.
        assertFalse(store.isMissing("sensor.unreferenced_power"))
        // A card removed: it stays subscribed, as long as most of what's followed is still wanted.
        c.followEntities(grown - "sensor.not_in_ha", additive = true)
        readerBarrier(c)
        assertEquals(2, server.commands("subscribe_entities").size)
        assertTrue(server.commands("unsubscribe_events").isEmpty())
    }

    @Test
    fun aColdStartFollowsTheFirstViewAsTheConfigLandsAndThePagesOwnCallSendsNothingMore() {
        val c = newClient()
        c.start(null)
        awaitCondition("connected") { server.commands("lovelace/config").isNotEmpty() }
        val all = setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door")
        // The socket thread, as the config lands: nothing picked yet, so it follows the view's first.
        assertTrue(c.followEntitiesIfUnscoped(all, first = setOf("sensor.kitchen_temp")))
        awaitCondition("both parts") { server.commands("subscribe_entities").size == 2 }
        assertEquals(setOf("sensor.kitchen_temp"), ids(server.commands("subscribe_entities")[0]))
        awaitCondition("the view's states") { store["sensor.kitchen_temp"] != null }
        // The main thread's onViewSelected, later, for the same view: already followed.
        c.followEntities(all, first = setOf("sensor.kitchen_temp"), additive = true)
        readerBarrier(c)
        assertEquals(2, server.commands("subscribe_entities").size)
        // Once the page has picked, an early follow changes nothing (a view that follows every entity keeps that).
        c.followEntities(null)
        awaitCondition("every entity") { server.commands("subscribe_entities").size == 3 }
        assertFalse(c.followEntitiesIfUnscoped(all, first = emptySet()))
        readerBarrier(c)
        assertEquals(3, server.commands("subscribe_entities").size)
    }

    @Test
    fun aReconnectSubscribesTheWholeSetOnce() {
        val c = newClient()
        assertEquals("none to send on yet, so no number a later one could have", null, c.connection)
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"), first = setOf("light.lounge_lamp"), additive = true)
        c.start(null)
        awaitCondition("first connection's parts") { server.commands("subscribe_entities").size == 2 }
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door"), first = setOf("sensor.kitchen_temp"), additive = true)
        awaitCondition("the added id") { server.commands("subscribe_entities").size == 3 }
        val first = c.connection
        assertTrue("one to send on", first != null)
        server.dropConnection()
        awaitConnection(2, "both parts on it") {
            server.sockets.size == 2 && server.sockets[1].received.count { it.optString("type") == "subscribe_entities" } == 2
        }
        assertTrue("another connection", c.connection != first)
        readerBarrier(c)
        val again = server.sockets[1].received.filter { it.optString("type") == "subscribe_entities" }
        assertEquals("the view on screen first", setOf("sensor.kitchen_temp"), ids(again[0]))
        assertEquals(setOf("light.lounge_lamp", "binary_sensor.front_door"), ids(again[1]))
        // A view switch on the new connection asks for nothing.
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door"), first = setOf("light.lounge_lamp"), additive = true)
        readerBarrier(c)
        assertEquals(2, server.sockets[1].received.count { it.optString("type") == "subscribe_entities" })
    }

    @Test
    fun aMalformedIdIsNeverSentAndIsMissingAtOnce() {
        // HA's cv.entity_ids refuses the whole subscribe_entities for one malformed id: it's left out, and its card
        // shows it as not found, as HA's frontend does.
        assertTrue(HaDashboardClient.isValidEntityId("sensor.office_2"))
        for (bad in listOf("not-an-id", "Light.Lounge", "sensor.", ".x", "_sensor.x", "sensor.x_", "sensor.a__b", "sensor.x.y")) {
            assertFalse(bad, HaDashboardClient.isValidEntityId(bad))
        }
        val c = newClient()
        c.followEntities(setOf("light.lounge_lamp", "not-an-id", "sensor.kitchen_temp"), first = setOf("light.lounge_lamp"), additive = true)
        c.start(null)
        awaitCondition("both valid states") { store["light.lounge_lamp"] != null && store["sensor.kitchen_temp"] != null }
        assertTrue(server.commands("subscribe_entities").none { "not-an-id" in ids(it) })
        assertTrue(store.isMissing("not-an-id"))
        // Nothing but malformed ids follows nothing: never every entity.
        c.followEntities(setOf("not-an-id"))
        readerBarrier(c)
        assertTrue("every entity never asked for", server.commands("subscribe_entities").all { it.has("entity_ids") })
        assertTrue(store.isMissing("not-an-id"))
    }

    @Test
    fun aPageThatNamesNoEntityAsksForNoneNeverForAll() {
        val c = newClient()
        c.followEntities(emptySet())
        c.start(null)
        awaitCondition("connected") { server.commands("lovelace/config").isNotEmpty() }
        readerBarrier(c)
        assertTrue("nothing asked", server.commands("subscribe_entities").isEmpty())
        assertTrue("and nothing to wait for", store.anyAnswered)
        assertFalse(store.answeredAll || store.isMissing("light.lounge_lamp"))
        // One comes in (an island reads it), and it's asked for alone.
        c.followEntities(setOf("light.lounge_lamp"), additive = true)
        awaitCondition("its state") { store["light.lounge_lamp"] != null }
        assertEquals(setOf("light.lounge_lamp"), ids(server.commands("subscribe_entities").single()))
        // From every entity to none: that subscription ends.
        c.followEntities(null)
        awaitCondition("every entity") { store["sensor.unreferenced_power"] != null }
        c.followEntities(emptySet())
        val all = server.commands("subscribe_entities").last().getInt("id")
        awaitCondition("it ends") { server.commands("unsubscribe_events").any { it.getInt("subscription") == all } }
        readerBarrier(c)
        assertEquals(2, server.commands("subscribe_entities").size)
    }

    @Test
    fun aRefusedPartIsAskedForAgainOnTheNextFollow() = checkRefusedPart("2026.12.0", failed = false)

    @Test
    fun januarySeparatesFailedFromPendingUntilTheNextFollow() = checkRefusedPart("2027.1.0", failed = true)

    private fun checkRefusedPart(version: String, failed: Boolean) {
        server.haVersion = version
        val c = newClient()
        server.refuseEntityIds = setOf("binary_sensor.front_door")
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"), first = setOf("light.lounge_lamp"), additive = true)
        c.start(null)
        awaitCondition("the view's part answered") { server.commands("subscribe_entities").size == 2 && store["light.lounge_lamp"] != null }
        readerBarrier(c)
        assertEquals(failed, store.isFailed("binary_sensor.front_door"))
        assertFalse(store.isMissing("binary_sensor.front_door"))
        // HA is fine again: the next follow (a view switch) asks for the refused id, and only it.
        server.refuseEntityIds = emptySet()
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"), first = setOf("binary_sensor.front_door"), additive = true)
        awaitCondition("asked again") { server.commands("subscribe_entities").size == 3 }
        assertEquals(setOf("binary_sensor.front_door"), ids(server.commands("subscribe_entities")[2]))
        assertFalse(store.isFailed("binary_sensor.front_door"))
        awaitCondition("its state") { store["binary_sensor.front_door"] != null }
    }

    // ---- Entities followed for a while, beside the page's (#3701, #3702) ----

    /** A client whose page follows [page], and its first snapshot in. */
    private fun paged(vararg page: String): HaDashboardClient {
        val c = newClient()
        c.followEntities(page.toSet(), additive = true)
        c.start(null)
        awaitCondition("the page's states") { page.all { store[it] != null } && store.anyAnswered }
        return c
    }

    private fun subs() = server.commands("subscribe_entities")
    private fun ended() = server.commands("unsubscribe_events").map { it.getInt("subscription") }

    @Test
    fun aDialogFollowsOnlyWhatThePageDoesntInOneSubscriptionThatEndsWithIt() {
        val c = paged("light.lounge_lamp")
        val end = c.followWhile(setOf("light.lounge_lamp", "sensor.kitchen_temp", "binary_sensor.front_door", "sensor.not_in_ha"))
        awaitCondition("their states") { store["sensor.kitchen_temp"] != null && store["binary_sensor.front_door"] != null && store.isMissing("sensor.not_in_ha") }
        assertEquals(2, subs().size)
        assertEquals(setOf("sensor.kitchen_temp", "binary_sensor.front_door", "sensor.not_in_ha"), ids(subs()[1]))
        val id = subs()[1].getInt("id")
        server.pushEvent(id, JSONObject("""{"c": {"sensor.kitchen_temp": {"+": {"s": "23"}}}}"""))
        awaitCondition("they stay current") { store["sensor.kitchen_temp"]?.state == "23" }
        end()
        end()
        awaitCondition("it ends") { ended() == listOf(id) }
        assertNull("nothing keeps it current", store["sensor.kitchen_temp"])
        assertFalse("nor says it's gone", store.isMissing("sensor.kitchen_temp") || store.isMissing("sensor.not_in_ha"))
        assertEquals("the page's own stays", "on", store["light.lounge_lamp"]?.state)
        // A late event of the ended one changes nothing.
        server.pushEvent(id, JSONObject("""{"c": {"sensor.kitchen_temp": {"+": {"s": "24"}}}}"""))
        readerBarrier(c)
        assertNull(store["sensor.kitchen_temp"])
        assertEquals(2, subs().size)
    }

    @Test
    fun nothingIsAskedForWhatThePageOrEveryEntityFollows() {
        val c = paged("light.lounge_lamp")
        c.followWhile(setOf("light.lounge_lamp", "not an id"))()
        readerBarrier(c)
        assertEquals(1, subs().size)
        c.followEntities(null)
        awaitCondition("every entity") { subs().size == 2 && store["sensor.unreferenced_power"] != null }
        c.followWhile(setOf("sensor.unreferenced_power"))()
        readerBarrier(c)
        assertEquals(2, subs().size)
        assertNotNull(store["sensor.unreferenced_power"])
    }

    @Test
    fun whatThePageStartsToFollowMeanwhileStaysAndWhatItStopsIsAskedFor() {
        val c = paged("light.lounge_lamp", "binary_sensor.front_door")
        val end = c.followWhile(setOf("sensor.kitchen_temp", "binary_sensor.front_door"))
        awaitCondition("the dialog's") { store["sensor.kitchen_temp"] != null }
        // A card built meanwhile reads the sensor; and the page no longer needs the door.
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"))
        awaitCondition("both changes") { subs().size == 4 }
        assertEquals(setOf("light.lounge_lamp", "sensor.kitchen_temp"), ids(subs()[2]))
        assertEquals(setOf("binary_sensor.front_door"), ids(subs()[3]))
        readerBarrier(c)
        assertNotNull(store["binary_sensor.front_door"])
        end()
        readerBarrier(c)
        assertEquals("21.5", store["sensor.kitchen_temp"]?.state)
        assertNull(store["binary_sensor.front_door"])
    }

    @Test
    fun twoDialogsShareAnEntityAndTheSecondKeepsItWhenTheFirstEnds() {
        val c = paged("light.lounge_lamp")
        val one = c.followWhile(setOf("sensor.kitchen_temp"))
        val two = c.followWhile(setOf("sensor.kitchen_temp"))
        awaitCondition("its state") { store["sensor.kitchen_temp"] != null }
        readerBarrier(c)
        assertEquals("asked for once", 2, subs().size)
        one()
        awaitCondition("the second's own") { subs().size == 3 }
        assertEquals(setOf("sensor.kitchen_temp"), ids(subs()[2]))
        assertNotNull(store["sensor.kitchen_temp"])
        two()
        readerBarrier(c)
        assertNull(store["sensor.kitchen_temp"])
        assertEquals(2, ended().size)
    }

    @Test
    fun anEntityThePagesSubscriptionStillBringsKeepsItsStateWhenADialogEnds() {
        val c = paged("light.lounge_lamp", "binary_sensor.front_door", "sensor.kitchen_temp")
        // The page no longer wants the sensor (its card was removed), but its subscription stays as it is.
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"), additive = true)
        val before = store["sensor.kitchen_temp"]!!
        c.followWhile(setOf("sensor.kitchen_temp"))()
        readerBarrier(c)
        assertEquals("nothing asked for, nothing ended", listOf(1, 0), listOf(subs().size, ended().size))
        assertEquals(before, store["sensor.kitchen_temp"])
        server.pushEvent(subs()[0].getInt("id"), JSONObject("""{"c": {"sensor.kitchen_temp": {"+": {"s": "23"}}}}"""))
        awaitCondition("a change has its base") { store["sensor.kitchen_temp"]?.state == "23" }
        assertEquals("name, unit and all", before.attributes, store["sensor.kitchen_temp"]?.attributes)
        // A card wants it again: it's there already.
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door", "sensor.kitchen_temp"), additive = true)
        readerBarrier(c)
        assertEquals(1, subs().size)
        assertEquals("23", store["sensor.kitchen_temp"]?.state)
    }

    @Test
    fun aDialogClosedWhileTheConnectionIsDownTakesAStateThePageBrought() {
        val c = paged("light.lounge_lamp", "binary_sensor.front_door", "sensor.kitchen_temp")
        // The page no longer wants the sensor, but still brings it: the dialog asks for nothing itself.
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"), additive = true)
        val end = c.followWhile(setOf("sensor.kitchen_temp"))
        readerBarrier(c)
        assertEquals(1, subs().size)
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("down, and tried again") { server.timeline.any { "connect refused" in it } }
        assertNotNull(store["sensor.kitchen_temp"])
        end()
        assertNull("nobody will ask for it again", store["sensor.kitchen_temp"])
        assertNotNull("the page's stays", store["light.lounge_lamp"])
    }

    @Test
    fun aDialogClosedBeforeANewClientConnectsTakesTheLastOnesStateAlong() {
        val c = paged("light.lounge_lamp")
        c.followWhile(setOf("sensor.kitchen_temp"))
        awaitCondition("its state") { store["sensor.kitchen_temp"] != null }
        c.close()
        // As a page that restarts: the same store, and the open dialog follows on the new client.
        val next = newClient()
        next.followWhile(setOf("sensor.kitchen_temp", "light.lounge_lamp"))()
        next.followEntities(setOf("light.lounge_lamp"), additive = true)
        assertNull("nobody's", store["sensor.kitchen_temp"])
        assertNotNull("the page's", store["light.lounge_lamp"])
    }

    @Test
    fun aDialogClosedBeforeThePageSaysWhatItFollowsTakesOnlyWhatThePageDoesnt() {
        // A new client under an open dialog, as after a restart: the page's old view still shows the lamp.
        val c = newClient()
        val end = c.followWhile(setOf("light.lounge_lamp", "sensor.kitchen_temp"))
        c.start(null)
        awaitCondition("the dialog's states") { store["light.lounge_lamp"] != null && store["sensor.kitchen_temp"] != null }
        readerBarrier(c)
        end()
        assertNotNull("not known to be the dialog's alone yet", store["light.lounge_lamp"])
        c.followEntities(setOf("light.lounge_lamp"), additive = true)
        assertNotNull("the page's", store["light.lounge_lamp"])
        assertNull("nobody's", store["sensor.kitchen_temp"])
    }

    @Test
    fun aDialogsEntityIsAskedForOnceThePagesSubscriptionNoLongerBringsIt() {
        val c = paged("light.lounge_lamp", "binary_sensor.front_door", "sensor.kitchen_temp")
        c.followEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"), additive = true)
        val end = c.followWhile(setOf("sensor.kitchen_temp"))
        c.followEntities(setOf("light.lounge_lamp"))
        awaitCondition("the page's new one and the dialog's") { subs().size == 3 }
        assertEquals(setOf("sensor.kitchen_temp"), ids(subs()[2]))
        readerBarrier(c)
        end()
        readerBarrier(c)
        assertNull(store["sensor.kitchen_temp"])
    }

    @Test
    fun aDialogsEntitiesAreAskedForAgainAfterAReconnect() {
        val c = paged("light.lounge_lamp")
        val end = c.followWhile(setOf("sensor.kitchen_temp", "sensor.not_in_ha"))
        awaitCondition("its state") { store["sensor.kitchen_temp"] != null }
        server.dropConnection()
        awaitConnection(2, "both asked for again") { subs().size == 4 }
        assertEquals(setOf("light.lounge_lamp"), ids(subs()[2]))
        assertEquals(setOf("sensor.kitchen_temp", "sensor.not_in_ha"), ids(subs()[3]))
        awaitCondition("still known to be gone") { store.isMissing("sensor.not_in_ha") }
        end()
        awaitCondition("the new one ends") { ended() == listOf(subs()[3].getInt("id")) }
    }

    @Test
    fun anotherDashboardOrEveryEntityReplacesTheSubscription() {
        val c = newClient()
        c.followEntities(setOf("light.lounge_lamp", "sensor.kitchen_temp"), first = setOf("light.lounge_lamp"), additive = true)
        c.start(null)
        awaitCondition("two parts") { server.commands("subscribe_entities").size == 2 }
        val firstIds = server.commands("subscribe_entities").map { it.getInt("id") }
        // Another dashboard: most of what's followed isn't wanted any more, so both parts go.
        c.followEntities(setOf("binary_sensor.front_door"), additive = true)
        awaitCondition("replaced") { server.commands("subscribe_entities").size == 3 && server.commands("unsubscribe_events").size == 2 }
        assertEquals(firstIds.toSet(), server.commands("unsubscribe_events").map { it.getInt("subscription") }.toSet())
        assertEquals(setOf("binary_sensor.front_door"), ids(server.commands("subscribe_entities")[2]))
        // A view that follows every entity, and back: each a replacement.
        c.followEntities(null)
        awaitCondition("every entity") { server.commands("subscribe_entities").size == 4 }
        assertFalse(server.commands("subscribe_entities")[3].has("entity_ids"))
        c.followEntities(setOf("binary_sensor.front_door"), additive = true)
        awaitCondition("scoped again") { server.commands("subscribe_entities").size == 5 }
        assertEquals(setOf("binary_sensor.front_door"), ids(server.commands("subscribe_entities")[4]))
    }

    @Test
    fun compressedDiffEventsUpdateTheStoreAndWakeItsSubscribers() {
        // Counted: the notifications that carry the diff. A display re-render (renotifyAll, when a round of display
        // requests settles) tells every listener again, and a round can settle after the diff: the startup's display
        // data comes in several rounds (the registries, every component's words once the user's language is known, the
        // domains left to them, the snapshot's), and on a busy CI runner one landed after it, so the lamp heard "off"
        // twice. A re-render bumps the display generation before it tells anyone, so the listener tells one from the
        // diff's own notification: a call whose generation moved since its last is a re-render. Its baseline is read and
        // it subscribes before the client exists, so no re-render can fall between them; every one after reaches it.
        val woken = AtomicInteger(0)
        val sawRemovalFirst = java.util.concurrent.atomic.AtomicBoolean(true)
        val seenGeneration = AtomicInteger(store.displayGeneration)
        // One between the baseline and the subscription (#1818 review): the snapshot's own notification ("on") takes it.
        store.renotifyAll()
        store.subscribe("light.lounge_lamp") { s ->
            val generation = store.displayGeneration
            if (seenGeneration.getAndSet(generation) != generation) return@subscribe // a display re-render
            if (s?.state == "off") {
                // Recorded before the count: a reader that sees the count also sees this.
                if (store["sensor.unreferenced_power"] != null) sawRemovalFirst.set(false)
                woken.incrementAndGet()
            }
        }
        connected()
        awaitCondition("entities") { store.size() == 4 }
        val sub = server.commands("subscribe_entities").single().getInt("id")

        server.pushEvent(
            sub,
            JSONObject(
                """{"c": {"light.lounge_lamp": {"+": {"s": "off", "a": {"brightness": 0}}, "-": {"a": ["rgb_color"]}}}, "r": ["sensor.unreferenced_power"]}""",
            ),
        )
        // The whole event is applied, then subscribers are told once.
        awaitCondition("diff applied") {
            store["light.lounge_lamp"]!!.state == "off" && store["sensor.unreferenced_power"] == null && woken.get() == 1
        }
        // A display round that settles after it, as on CI: the re-render isn't the diff's.
        store.renotifyAll()
        val lamp = store["light.lounge_lamp"]!!
        assertFalse("rgb_color" in lamp.attributes)
        assertEquals(0, (lamp.attributes["brightness"] as Number).toInt())
        assertEquals("Lounge Lamp", lamp.friendlyName)
        assertEquals(1, woken.get())
        assertTrue("the whole event was applied before the listener heard", sawRemovalFirst.get())
    }

    // ---- Commands ----

    @Test
    fun callServiceSendsDomainServiceDataAndTarget() {
        val c = connected()
        val done = CompletableFuture<Boolean>()
        c.callService(
            "light", "turn_on",
            JSONObject().put("brightness", 128),
            JSONObject().put("entity_id", "light.lounge_lamp"),
        ) { done.complete(it) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
        val msg = server.commands("call_service").single()
        assertEquals("light", msg.getString("domain"))
        assertEquals("turn_on", msg.getString("service"))
        assertEquals(128, msg.getJSONObject("service_data").getInt("brightness"))
        assertEquals("light.lounge_lamp", msg.getJSONObject("target").getString("entity_id"))
    }

    @Test
    fun callServiceOmitsDataAndTargetWhenThereAreNone() {
        val c = connected()
        c.callService("homeassistant", "restart")
        awaitCondition("call_service") { server.commands("call_service").isNotEmpty() }
        val msg = server.commands("call_service").single()
        assertFalse(msg.has("service_data"))
        assertFalse(msg.has("target"))
    }

    @Test
    fun callWsRelaysAnyCommandAndReturnsTheResult() {
        val c = connected()
        val done = CompletableFuture<Triple<Boolean, Any?, JSONObject?>>()
        val request = JSONObject().put("type", "config/area_registry/list")
        c.callWs(request) { ok, result, err -> done.complete(Triple(ok, result, err)) }
        val (ok, result, err) = done.get(10, TimeUnit.SECONDS)
        assertTrue(ok)
        assertNull(err)
        assertEquals("Lounge", (result as JSONArray).getJSONObject(0).getString("name"))
        assertFalse("the caller's message is copied, not stamped with an id", request.has("id"))
        // The client asks for the areas itself too (the area card): every one carries an id.
        assertTrue(server.commands("config/area_registry/list").all { it.getInt("id") > 0 })
    }

    @Test
    fun callWsReportsAnErrorResult() {
        val c = connected()
        val done = CompletableFuture<Triple<Boolean, Any?, JSONObject?>>()
        c.callWs(JSONObject().put("type", "bogus/command")) { ok, result, err -> done.complete(Triple(ok, result, err)) }
        val (ok, result, err) = done.get(10, TimeUnit.SECONDS)
        assertFalse(ok)
        assertNull(result)
        assertEquals("unknown_command", err!!.getString("code"))
    }

    @Test
    fun callWsWithoutAConnectionReportsDisconnectedInsteadOfHanging() {
        // A card's hass.callWS() promise waits on this callback, so it must fire even when the socket is not up.
        val c = newClient() // never started: no socket
        val done = CompletableFuture<Triple<Boolean, Any?, JSONObject?>>()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { ok, result, err -> done.complete(Triple(ok, result, err)) }
        val (ok, result, err) = try {
            done.get(2, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            throw AssertionError(
                "callWs never called back on a client with no connection. HaDashboardClient.request() returns the " +
                    "new id even when send() failed, so callWs's `sent <= 0` check can never be true.",
            )
        }
        assertFalse(ok)
        assertNull(result)
        assertEquals("disconnected", err!!.getString("code"))
    }

    @Test
    fun aHistoryWindowCanEndAtALaterTime() {
        // mini-graph-card's `group_by: date`: the week that ends with today, not now.
        val c = connected()
        c.fetchHistoryUntil(listOf("sensor.kitchen_temp"), 168, Instant.parse("2026-11-13T06:00:00Z").toEpochMilli()) {}
        awaitCondition("history request") { server.commands("history/history_during_period").isNotEmpty() }
        val msg = server.commands("history/history_during_period").single()
        assertEquals(Instant.parse("2026-11-06T06:00:00Z"), Instant.parse(msg.getString("start_time")))
        assertEquals(Instant.parse("2026-11-13T06:00:00Z"), Instant.parse(msg.getString("end_time")))
    }

    @Test
    fun historyReturnsNumericPointsAndThenUnsubscribes() {
        server.history = JSONObject(
            """{"states": {
                 "sensor.kitchen_temp": [{"s": "20.5", "lu": 1700000000.0}, {"s": "unavailable", "lu": 1700000050.0}, {"s": "21.0", "lc": 1700000100.0}],
                 "sensor.other": [{"s": "unknown"}],
                 "sensor.not_a_list": "junk"}}""",
        )
        val c = connected()
        val done = CompletableFuture<Map<String, List<HistoryPoint>>>()
        c.fetchHistory(listOf("sensor.kitchen_temp", "sensor.other"), hoursToShow = 6) { done.complete(it) }
        val points = done.get(10, TimeUnit.SECONDS)

        assertEquals(setOf("sensor.kitchen_temp"), points.keys) // a series with no numbers is left out
        assertEquals(listOf(HistoryPoint(1700000000.0, 20.5), HistoryPoint(1700000100.0, 21.0)), points.getValue("sensor.kitchen_temp"))

        // One-shot: the whole window in one answer, nothing subscribed (a stream's first event can be incomplete).
        val msg = server.commands("history/history_during_period").single()
        assertEquals(listOf("sensor.kitchen_temp", "sensor.other"), msg.getJSONArray("entity_ids").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertTrue(msg.getBoolean("minimal_response"))
        assertTrue(msg.getBoolean("no_attributes"))
        assertFalse(msg.getBoolean("significant_changes_only"))
        val start = Instant.parse(msg.getString("start_time"))
        val expected = Instant.now().minusSeconds(6 * 3600L)
        assertTrue("start_time is 6 hours back: $start vs $expected", kotlin.math.abs(start.epochSecond - expected.epochSecond) < 120)
        val end = Instant.parse(msg.getString("end_time"))
        // A minute past now, for a panel whose clock is behind Home Assistant's: the newest change is still in it.
        val ahead = end.epochSecond - Instant.now().epochSecond
        assertTrue("end_time is a minute from now: $ahead s", ahead in 30..61)
        assertTrue(server.commands("history/stream").isEmpty())
        assertTrue(server.commands("unsubscribe_events").isEmpty())
    }

    @Test
    fun aFailedHistoryRequestCallsNothingBack() {
        server.failHistory = true
        val c = connected()
        val called = java.util.concurrent.atomic.AtomicBoolean(false)
        c.fetchHistory(listOf("sensor.kitchen_temp")) { called.set(true) }
        awaitCondition("history request") { server.commands("history/history_during_period").isNotEmpty() }
        val done = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { ok, _, _ -> done.complete(ok) }
        assertTrue(done.get(10, TimeUnit.SECONDS)) // the history answer came before this one
        assertFalse(called.get())
    }

    @Test
    fun subscribeWsDeliversEventsAndReportsARejectionOnce() {
        val c = connected()
        // Anything a callback wasn't expecting goes here, from the socket thread, and is asserted on this one.
        val unexpected = java.util.concurrent.ConcurrentLinkedQueue<String>()
        // Delivered: a subscription's events (the fake server streams render_template), until cancelled.
        val events = CompletableFuture<JSONObject>()
        val cancel = c.subscribeWs(
            JSONObject().put("type", "render_template").put("template", "{{ 1 }}"),
            { if (!events.complete(it)) unexpected += "a second event: $it" },
            { unexpected += "an error on a stream that delivered: $it" },
        )
        events.get(10, TimeUnit.SECONDS)
        cancel()
        // Rejected: the command's error reaches onError, once, and no event follows.
        val errors = java.util.concurrent.LinkedBlockingQueue<String>()
        c.subscribeWs(JSONObject().put("type", "bogus/stream"), { unexpected += "an event after a rejection: $it" }, { errors.put(it?.optString("code") ?: "null") })
        assertEquals("unknown_command", errors.poll(10, TimeUnit.SECONDS))
        assertNull(errors.poll(300, TimeUnit.MILLISECONDS))
        assertEquals(emptyList<String>(), unexpected.toList())
    }

    @Test
    fun historyAlsoReadsHomeAssistantsFullStateFormat() {
        server.history = JSONObject(
            """{"states": {"sensor.kitchen_temp": [
                 {"state": "20.5", "last_updated": "2026-11-23T17:00:00+00:00"},
                 {"state": "off", "last_updated": "2026-11-23T17:01:00+00:00"},
                 {"state": "21.0", "last_changed": "2026-11-23T17:02:00Z"},
                 {"state": "22.0", "last_updated": 1700000000.0}]}}""",
        )
        val c = connected()
        val done = CompletableFuture<Map<String, List<HistoryPoint>>>()
        c.fetchHistory(listOf("sensor.kitchen_temp")) { done.complete(it) }
        val pts = done.get(10, TimeUnit.SECONDS).getValue("sensor.kitchen_temp")
        assertEquals(listOf(1795453200.0, 1795453320.0, 1700000000.0), pts.map { it.epochSec })
        assertEquals(listOf(20.5, 21.0, 22.0), pts.map { it.value })
    }

    @Test
    fun socketWritesLeaveTheCallingThreadAndKeepTheirOrder() {
        // On Android the caller is the main thread, where a socket write throws NetworkOnMainThreadException.
        val writers = CopyOnWriteArrayList<Pair<String, String>>() // message type to writing thread
        val c = connected(connect = { url ->
            SpySocket(server.connect(url), before = { msg -> writers += msg.optString("type") to Thread.currentThread().name })
        })
        // auth + 11 startup requests + 3 user-data requests + the 2 default dashboards + the panels and their subscription
        awaitCondition("startup writes") { writers.size >= 19 }
        val caller = Thread.currentThread()

        c.callService("light", "turn_on")
        c.callService("light", "turn_off")
        c.fetchHistory(listOf("sensor.kitchen_temp"), 1) {}
        c.callService("light", "toggle")
        awaitCondition("queued writes") { server.commands("history/history_during_period").isNotEmpty() && server.commands("call_service").size == 3 }

        val sent = writers.drop(1) // everything after `auth`
        assertTrue("every post-auth write is on the writer thread: $sent", sent.all { it.second == "vitro-ha-send" })
        assertNotEquals("vitro-ha-send", caller.name)
        assertEquals("auth", writers[0].first)
        assertNotEquals("vitro-ha-send", writers[0].second) // the handshake itself is inline on the reader

        // FIFO: ids go out in the order the calls were made, across the reader's and the caller's requests.
        val ids = server.received.drop(1).map { it.getInt("id") }
        assertEquals(ids.sorted(), ids)
        // Display data (registry, icons, translations, the registries' update events) can interleave: it isn't what
        // this test orders.
        val display = setOf("config/entity_registry/list_for_display", "config/device_registry/list", "config/area_registry/list", "frontend/get_icons", "frontend/get_translations")
        val after = server.received.drop(1).filter {
            it.getInt("id") > 18 && it.getString("type") !in display && !it.optString("event_type").endsWith("_registry_updated")
        }.map {
            if (it.getString("type") == "call_service") it.getString("service") else it.getString("type")
        }
        assertEquals(listOf("turn_on", "turn_off", "history/history_during_period", "toggle"), after.take(4))
    }

    private fun failingCallServiceWrites(): HaDashboardClient = connected(connect = { url ->
        SpySocket(server.connect(url), before = { msg ->
            if (msg.optString("type") == "call_service") throw IOException("Broken pipe")
        })
    })

    @Test
    fun aServiceCallWhoseWriteFailsReportsFailure() {
        val c = failingCallServiceWrites()
        val done = CompletableFuture<Boolean>()
        c.callService("light", "turn_on") { done.complete(it) }
        assertFalse(done.get(10, TimeUnit.SECONDS))
        awaitCondition("disconnect reported") { listener.disconnected.isNotEmpty() }
        assertEquals("ours, not Home Assistant's doing", "Sending failed: IOException: Broken pipe", listener.disconnected[0])
    }

    @Test
    fun aWriteThatFailsBecauseHomeAssistantClosedIsntBlamedForIt() {
        val failed = CompletableFuture<Boolean>()
        lateinit var c: HaDashboardClient
        c = connected(connect = { url ->
            SpySocket(server.connect(url), ending = {
                if (!failed.isDone) {
                    c.callService("light", "turn_on") {}
                    // One after the other on the writer's thread: at this one's answer, the first is done with.
                    c.callService("light", "turn_off") { failed.complete(it) }
                    failed.get(10, TimeUnit.SECONDS)
                }
            })
        })
        server.dropConnection()
        awaitCondition("disconnect reported") { listener.disconnected.isNotEmpty() }
        assertFalse("the write came to nothing", failed.get())
        assertEquals("Closed by Home Assistant", listener.disconnected[0])
    }

    @Test
    fun aCallWsWhoseWriteFailsAnswersWithSendFailedInsteadOfHanging() {
        val c = failingCallServiceWrites()
        val done = CompletableFuture<Triple<Boolean, Any?, JSONObject?>>()
        c.callWs(JSONObject().put("type", "call_service").put("domain", "light").put("service", "x")) { ok, r, e -> done.complete(Triple(ok, r, e)) }
        val (ok, result, err) = done.get(10, TimeUnit.SECONDS)
        assertFalse(ok)
        assertNull(result)
        assertEquals("send_failed", err!!.getString("code"))
    }

    @Test
    fun historyWithNoEntitiesSendsNothing() {
        val c = connected()
        val called = java.util.concurrent.atomic.AtomicBoolean(false)
        c.fetchHistory(emptyList()) { called.set(true) }
        // A later command through the same writer: once its reply is back, anything queued before it went out.
        val done = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { ok, _, _ -> done.complete(ok) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
        assertTrue(server.commands("history/history_during_period").isEmpty())
        assertFalse(called.get())
    }

    @Test
    fun templatesStreamRenderedResultsUntilUnsubscribed() {
        val c = connected()
        val rendered = LinkedBlockingQueue<String>()
        val template = "{{ states('sensor.kitchen_temp') }} °C"
        val stop = c.subscribeTemplate(template) { rendered.put(it) }

        assertEquals("21.5 °C", rendered.poll(10, TimeUnit.SECONDS))
        val msg = server.commands("render_template").single()
        assertEquals(template, msg.getString("template"))
        val sub = msg.getInt("id")

        server.pushEvent(sub, JSONObject().put("result", 22.5))
        assertEquals("22.5", rendered.poll(10, TimeUnit.SECONDS))
        server.pushEvent(sub, JSONObject().put("result", JSONObject.NULL))
        assertEquals("", rendered.poll(10, TimeUnit.SECONDS))

        stop()
        awaitCondition("template unsubscribe") { server.commands("unsubscribe_events").isNotEmpty() }
        val unsub = server.commands("unsubscribe_events").single()
        assertEquals(sub, unsub.getInt("subscription"))
    }

    // ---- A failed service call: HA's toast (`hass.callService`'s `notifyOnError`) ----

    @Test
    fun aServiceCallHomeAssistantTurnsDownIsToldInHasWords() {
        server.callServiceError = JSONObject().put("code", "home_assistant_error").put("message", "Entity light.porch is unavailable")
        val c = connected()
        val done = CompletableFuture<Boolean>()
        c.callService("light", "turn_on", JSONObject().put("entity_id", "light.porch")) { done.complete(it) }
        assertFalse(done.get(10, TimeUnit.SECONDS))
        awaitCondition("the failure told") { listener.serviceFailures.isNotEmpty() }
        assertEquals(listOf("Failed to perform the action light/turn_on. Entity light.porch is unavailable"), listener.serviceFailures.toList())
    }

    @Test
    fun aDialogThatAsksGetsHasErrorBesideTheRefusal() {
        val refusal = JSONObject().put("code", "home_assistant_error").put("message", "The dustbin is full")
        server.callServiceError = refusal
        val c = connected()
        val done = CompletableFuture<Pair<ServiceCallOutcome, JSONObject?>>()
        c.callServiceWithError("vacuum", "clean_area", null, null) { outcome, error -> done.complete(outcome to error) }
        val (outcome, error) = done.get(10, TimeUnit.SECONDS)
        assertEquals(ServiceCallOutcome.REFUSED, outcome)
        assertEquals("The dustbin is full", error!!.getString("message"))
        // The toast is told as for any other call (`notifyOnError`).
        awaitCondition("the failure told") { listener.serviceFailures.isNotEmpty() }
    }

    @Test
    fun aServiceValidatedBeforeAReconnectCannotBeQueuedOnTheNextConnection() {
        val c = connected()
        val checked = requireNotNull(c.connection)
        server.dropConnection()
        awaitConnection(2)
        val done = CompletableFuture<ServiceCallOutcome>()
        c.callServiceWithError("alarm_control_panel", "alarm_disarm", null, null, expectedGen = checked) { outcome, _ ->
            done.complete(outcome)
        }
        assertEquals(ServiceCallOutcome.UNKNOWN, done.get(10, TimeUnit.SECONDS))
        assertTrue(server.commands("call_service").isEmpty())
        awaitCondition("the lost disarm is reported") { listener.serviceFailures.isNotEmpty() }
        assertTrue(listener.serviceFailures.single().contains("alarm_control_panel/alarm_disarm"))
    }

    @Test
    fun aFailureWithATranslationKeyIsToldInTheIntegrationsOwnWords() {
        server.callServiceError = JSONObject().put("code", "home_assistant_error").put("message", "Device offline")
            .put("translation_domain", "acme").put("translation_key", "offline")
            .put("translation_placeholders", JSONObject().put("name", "Porch light"))
        server.exceptionTranslations = JSONObject().put("component.acme.exceptions.offline.message", "{name} is not answering")
        val c = connected()
        c.callService("acme", "flash")
        awaitCondition("the failure told") { listener.serviceFailures.isNotEmpty() }
        assertEquals(listOf("Porch light is not answering"), listener.serviceFailures.toList())
        val ask = server.commands("frontend/get_translations").single { it.optString("category") == "exceptions" }
        assertEquals("acme", ask.getJSONArray("integration").getString(0))
    }

    @Test
    fun aFailureWhoseTranslationIsMissingFallsBackToHasMessage() {
        server.callServiceError = JSONObject().put("code", "home_assistant_error").put("message", "Device offline")
            .put("translation_domain", "acme").put("translation_key", "gone")
        val c = connected()
        c.callService("acme", "flash")
        awaitCondition("the failure told") { listener.serviceFailures.isNotEmpty() }
        assertEquals(listOf("Failed to perform the action acme/flash. Device offline"), listener.serviceFailures.toList())
    }

    @Test
    fun aCallWithNoConnectionIsToldAsConnectionLost() {
        val c = newClient()
        c.callService("light", "toggle", JSONObject().put("entity_id", "light.lounge_lamp"))
        assertEquals(listOf("Failed to perform the action light/toggle. connection lost"), listener.serviceFailures.toList())
    }

    @Test
    fun aRestartThatTakesTheConnectionWithItIsNoFailure() {
        // HA's `serviceCallWillDisconnect`: the call did what it was asked when the connection drops under it.
        val c = newClient()
        val done = CompletableFuture<Boolean>()
        c.callService("homeassistant", "restart") { done.complete(it) }
        assertTrue(done.get(1, TimeUnit.SECONDS))
        assertTrue(listener.serviceFailures.isEmpty())
    }

    @Test
    fun aServiceCallThatWorksTellsNothing() {
        val c = connected()
        val done = CompletableFuture<Boolean>()
        c.callService("light", "turn_on") { done.complete(it) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
        assertTrue(listener.serviceFailures.isEmpty())
    }

    // ---- A network that comes back wakes the reconnect ----

    @Test
    fun aNetworkThatComesBackWakesAReconnectWaitingOutItsBackoff() {
        server.refuseConnections = true
        val c = newClient()
        c.start(null)
        // Three refused attempts (after 1 s and 2 s): the client now waits 4 s before its fourth.
        awaitCondition("three refused attempts", timeoutMs = 10_000) { listener.disconnected.size >= 3 }
        server.refuseConnections = false
        val woken = System.nanoTime()
        c.networkAvailable()
        awaitConnection(1, timeoutMs = 3_500)
        val tookMs = (System.nanoTime() - woken) / 1_000_000
        assertTrue("reconnected ${tookMs} ms after the network came back, well before the 4 s backoff", tookMs < 3_000)
    }

    @Test
    fun aNetworkThatCameUpBeforeTheConnectionWasMadeDoesntSkipTheNextBackoff() {
        // Noted before the connection was made: the connection that follows forgets it (`auth_ok`), so a later
        // drop still waits its 1 s backoff rather than retrying at once.
        val c = newClient()
        c.networkAvailable()
        c.subscribeViewEntities(null)
        c.start(null)
        awaitConnection(1)
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("the drop") { listener.disconnected.isNotEmpty() }
        Thread.sleep(500)
        assertEquals("no retry before the backoff: ${listener.disconnected}", 1, listener.disconnected.size)
        server.refuseConnections = false
        awaitConnection(2)
    }

    // ---- Authentication problems ----

    @Test
    fun aRejectedTokenWhoseRefreshFindsNoSignInReportsAuthRequired() {
        server.acceptedTokens = emptySet()
        // HA refused the refresh token too (`invalid_grant`): the panel is signed out.
        newClient(tokens = { force, done ->
            tokenCalls += force
            done(if (force) HaToken.SignedOut("invalid_grant") else HaToken.Ok(FakeHaServer.TOKEN))
        }).start(null)
        awaitCondition("auth required") { listener.authRequired.get() == 1 }
        assertEquals(listOf(false, true), tokenCalls.toList()) // the second call forces a refresh
        assertTrue(listener.connected.isEmpty())
        assertEquals(1, server.connectUrls.size) // the same token is not retried
        assertEquals(1, server.commands("auth").size)
    }

    @Test
    fun aRejectedTokenWhoseRefreshGivesTheSameOneReportsAuthRequired() {
        server.acceptedTokens = emptySet()
        newClient().start(null) // the provider hands out the same token, forced or not
        awaitCondition("auth required") { listener.authRequired.get() == 1 }
        assertEquals(listOf(false, true), tokenCalls.toList())
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun aRejectedTokenWhoseRefreshFailsForAMomentReconnectsAfterABackoff() {
        // The cached token expired at HA (across an HA restart, or the clock stepped back), and the one forced refresh
        // fails on a network blip. The panel is still signed in: its sign-in screen never shows, so a hand-off would
        // leave the dashboard frozen for good. The client waits it out as a lost connection, and tries again.
        server.acceptedTokens = setOf("fresh-token")
        val forced = AtomicInteger(0)
        newClient(tokens = { force, done ->
            tokenCalls += force
            when {
                !force -> done(HaToken.Ok("expired-token"))
                forced.incrementAndGet() == 1 -> done(HaToken.Transient("timeout"))
                else -> done(HaToken.Ok("fresh-token"))
            }
        }).start(null)
        awaitCondition("connected with the fresh token") { listener.connected.isNotEmpty() }
        assertEquals("no hand-off", 0, listener.authRequired.get())
        assertTrue(listener.disconnected.toString(), listener.disconnected.single().contains("No Home Assistant token for now: timeout"))
        // The refused token isn't sent again: the retry asks for a refresh first.
        assertEquals(listOf("expired-token", "fresh-token"), server.commands("auth").map { it.getString("access_token") })
        assertEquals(listOf(false, true, false, true), tokenCalls.toList())
    }

    @Test
    fun aRefreshSlowerThanTheOldWaitIsWaitedFor() {
        // The core's token request may take 20 s (10 s to connect, 10 s to read); the handshake waited 15 s, then took
        // the missing answer for a failed sign-in.
        server.acceptedTokens = setOf("fresh-token")
        newClient(tokens = { force, done ->
            if (!force) done(HaToken.Ok("expired-token"))
            else Thread({ Thread.sleep(17_000); done(HaToken.Ok("fresh-token")) }, "slow-refresh").apply { isDaemon = true }.start()
        }).start(null)
        awaitCondition("connected with the slow refresh's token", timeoutMs = 30_000) { listener.connected.isNotEmpty() }
        assertEquals(0, listener.authRequired.get())
        assertTrue(listener.disconnected.toString(), listener.disconnected.isEmpty())
        assertEquals(listOf("expired-token", "fresh-token"), server.commands("auth").map { it.getString("access_token") })
    }

    @Test
    fun theTokenWaitOutlastsTheCoresTokenRequest() {
        // UrlConnectionPoster's 10 s connect and 10 s read, with one request ahead of it on the core's auth thread.
        assertTrue(HaDashboardClient.TOKEN_WAIT_MS > 2 * (10_000L + 10_000L))
    }

    @Test
    fun aTokenThatDoesNotComeInTimeIsTriedAgainNotHandedOff() {
        val asked = AtomicInteger(0)
        newClient(tokenWaitMs = 200, tokens = { _, done ->
            // The first answer never comes; the next is on time.
            if (asked.incrementAndGet() > 1) done(HaToken.Ok(FakeHaServer.TOKEN))
        }).start(null)
        awaitCondition("connected") { listener.connected.isNotEmpty() }
        assertEquals(0, listener.authRequired.get())
        assertTrue(listener.disconnected.toString(), listener.disconnected.single().contains("no token within"))
        assertEquals("nothing went to HA without a token", listOf(FakeHaServer.TOKEN), server.commands("auth").map { it.getString("access_token") })
    }

    @Test
    fun noSignInAtTheStartHandsOffWithoutSendingAnEmptyToken() {
        newClient(tokens = { _, done -> done(HaToken.SignedOut("not signed in")) }).start(null)
        awaitCondition("auth required") { listener.authRequired.get() == 1 }
        Thread.sleep(300)
        assertEquals("no login HA would count as a failed one", 0, server.connectUrls.size)
    }

    @Test
    fun aTokenThatCannotBeHadAtTheStartIsTriedAgain() {
        val asked = AtomicInteger(0)
        newClient(tokens = { _, done ->
            done(if (asked.incrementAndGet() == 1) HaToken.Transient("network") else HaToken.Ok(FakeHaServer.TOKEN))
        }).start(null)
        awaitCondition("connected") { listener.connected.isNotEmpty() }
        assertEquals(0, listener.authRequired.get())
        assertEquals(listOf(FakeHaServer.TOKEN), server.commands("auth").map { it.getString("access_token") })
    }

    @Test
    fun rejectedTokenWithAFreshOneReconnectsStraightAway() {
        server.acceptedTokens = setOf("new-token")
        var token = "old-token"
        val c = newClient(tokens = { force, done ->
            tokenCalls += force
            if (force) token = "new-token"
            done(HaToken.Ok(token))
        })
        c.start(null)
        awaitCondition("connected with the fresh token") { listener.connected.isNotEmpty() }
        assertEquals(listOf("old-token", "new-token"), server.commands("auth").map { it.getString("access_token") })
        assertEquals(2, server.connectUrls.size)
        assertEquals(0, listener.authRequired.get())
        // The refreshed token goes straight into the next handshake: no third call to the provider.
        assertEquals(listOf(false, true), tokenCalls.toList())
        assertTrue("the rejected socket was closed", server.sockets[0].closed)
    }

    @Test
    fun theRefreshedTokenIsUsedEvenWhenThePlainProviderStillHasTheOldOne() {
        server.acceptedTokens = setOf("new-token")
        newClient(tokens = { force, done -> done(HaToken.Ok(if (force) "new-token" else "old-token")) }).start(null)
        awaitCondition("connected with the refreshed token") { listener.connected.isNotEmpty() }
        assertEquals(listOf("old-token", "new-token"), server.commands("auth").map { it.getString("access_token") })
        assertEquals(0, listener.authRequired.get())
    }

    @Test
    fun aRejectedRefreshedTokenReportsAuthRequiredOnce() {
        server.acceptedTokens = emptySet()
        newClient(tokens = { force, done -> done(HaToken.Ok(if (force) "new-token" else "old-token")) }).start(null)
        awaitCondition("auth required") { listener.authRequired.get() == 1 }
        assertEquals(listOf("old-token", "new-token"), server.commands("auth").map { it.getString("access_token") })
        assertEquals(2, server.connectUrls.size)
    }

    @Test
    fun aServerThatNeverGreetsIsDroppedAndRetried() {
        server.greeting = { null }
        newClient(authTimeoutMs = 100).start(null)
        awaitCondition("reconnect after the greeting timed out") { server.connectUrls.size >= 2 }
        assertTrue(server.sockets[0].closed)
        assertTrue(listener.disconnected.isNotEmpty())
    }

    @Test
    fun aRequestStillWaitingWhenTheConnectionDropsFailsOnce() {
        // `test/hang` reaches the wire but HA never answers it before the connection ends.
        val withheld = java.util.concurrent.CountDownLatch(1)
        val c = connected(connect = { url ->
            val inner = server.connect(url)
            object : HaSocket by inner {
                override fun send(text: String) {
                    if (JSONObject(text).optString("type") != "test/hang") inner.send(text) else withheld.countDown()
                }
            }
        })
        val results = CopyOnWriteArrayList<Pair<Boolean, JSONObject?>>()
        c.callWs(JSONObject().put("type", "test/hang")) { ok, _, err -> results += ok to err }
        assertTrue("the writer put it on the wire", withheld.await(10, TimeUnit.SECONDS))
        server.dropConnection()
        awaitCondition("the hanging request failed") { results.isNotEmpty() }
        Thread.sleep(100)
        assertEquals(1, results.size)
        assertFalse(results[0].first)
        assertEquals("disconnected", results[0].second?.optString("code"))
    }

    @Test
    fun aDashboardRequestCutOffByADroppedConnectionIsAskedAgainNotReportedMissing() {
        // The first connection never answers `lovelace/config` for "slow"; it then drops.
        val firstSocket = java.util.concurrent.atomic.AtomicBoolean(true)
        val withheld = java.util.concurrent.CountDownLatch(1)
        val c = connected(connect = { url ->
            val inner = server.connect(url)
            val swallow = firstSocket.getAndSet(false)
            object : HaSocket by inner {
                override fun send(text: String) {
                    val m = JSONObject(text)
                    if (swallow && m.optString("type") == "lovelace/config" && m.optString("url_path") == "slow") {
                        withheld.countDown()
                        return
                    }
                    inner.send(text)
                }
            }
        })
        c.fetchDashboard("slow")
        assertTrue("the request for \"slow\" was withheld", withheld.await(10, TimeUnit.SECONDS))
        server.dropConnection()
        // The reconnect asks for the same dashboard and gets it; nothing reports it as missing.
        awaitCondition("config after reconnect") { listener.configs.any { it.first == "slow" } }
        assertTrue(listener.failedConfigs.toString(), listener.failedConfigs.isEmpty())
    }

    @Test
    fun theEntityRegistryAloneSucceedingStillReRendersOnce() {
        // Subscribed before connecting: the snapshot wakes it once, the display re-render once more.
        val woken = AtomicInteger(0)
        store.subscribe("light.lounge_lamp") { woken.incrementAndGet() }
        // HA answers the entity registry; the device registry, icons and translations are refused (the fake's default).
        connected(connect = { url ->
            val inner = server.connect(url) as FakeHaServer.Socket
            object : HaSocket by inner {
                override fun send(text: String) {
                    val m = JSONObject(text)
                    if (m.optString("type") == "config/entity_registry/list_for_display") {
                        inner.push(JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", true)
                            .put("result", JSONObject().put("entities", JSONArray())))
                    } else {
                        inner.send(text)
                    }
                }
            }
        })
        awaitCondition("snapshot and the one re-render") { woken.get() >= 2 }
        Thread.sleep(200)
        assertEquals(2, woken.get())
    }

    @Test
    fun aReleasedDashboardIsNotFetchedOnLovelaceUpdatedOrReconnect() {
        val c = connected()
        c.releaseDashboard()
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        // The reader has handled the update (and skipped it) before the connection goes.
        readerBarrier(c)
        assertEquals(1, server.commands("lovelace/config").size)
        server.dropConnection()
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        // Only the first connection's startup request: nothing for the fallback page's "dashboard".
        assertEquals(1, server.commands("lovelace/config").size)
        // Reclaiming the dashboard shown before fetches it, since refetches were skipped meanwhile.
        c.claimDashboard(null)
        awaitCondition("refetched on claim") { server.commands("lovelace/config").size == 2 }
        // The page puts it on screen (VitroEngine does this in onDashboardConfig).
        awaitCondition("config delivered") { listener.configs.size == 2 }
        c.dashboardShown()
        // A claim with nothing skipped stays instant (no request).
        c.claimDashboard(null)
        readerBarrier(c)
        assertEquals(2, server.commands("lovelace/config").size)
    }

    /** Returns once the reader has handled everything HA sent before: a request's answer comes after all of it. */
    private fun readerBarrier(c: HaDashboardClient) {
        val done = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { ok, _, _ -> done.complete(ok) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun aMissedRefetchSurvivesARequestWhoseAnswerIsDiscarded() {
        // While `swallow` is set, HA holds back its lovelace/config answer; the test delivers it late.
        val swallow = java.util.concurrent.atomic.AtomicBoolean(false)
        val swallowedId = java.util.concurrent.atomic.AtomicInteger(-1)
        var socket: FakeHaServer.Socket? = null
        val c = connected(connect = { url ->
            val inner = server.connect(url) as FakeHaServer.Socket
            socket = inner
            object : HaSocket by inner {
                override fun send(text: String) {
                    val m = JSONObject(text)
                    if (swallow.get() && m.optString("type") == "lovelace/config") {
                        // The id first: a test that sees the request also sees which id to answer.
                        swallowedId.set(m.getInt("id"))
                        server.received += m
                        return
                    }
                    inner.send(text)
                }
            }
        })
        c.releaseDashboard()
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        readerBarrier(c) // the update has been handled, while the dashboard is still released
        assertEquals(1, server.commands("lovelace/config").size) // skipped: the fallback shows
        swallow.set(true)
        c.claimDashboard(null) // asks, but the answer never comes
        awaitCondition("asked on claim") { server.commands("lovelace/config").size == 2 && swallowedId.get() >= 0 }
        c.releaseDashboard()
        swallow.set(false)
        // The answer arrives late, after the release: it is dropped, and it doesn't count as the refetch made up.
        val configsBefore = listener.configs.size
        socket!!.push(
            JSONObject().put("id", swallowedId.get()).put("type", "result").put("success", true)
                .put("result", JSONObject(FakeHaServer.DASHBOARD_JSON)),
        )
        readerBarrier(c)
        assertEquals(configsBefore, listener.configs.size)
        // The refetch was never made up: the next claim asks again and gets the dashboard.
        c.claimDashboard(null)
        awaitCondition("asked again") { server.commands("lovelace/config").size == 3 }
        awaitCondition("delivered on the new claim") { listener.configs.size == configsBefore + 1 }
    }

    @Test
    fun anIdleConnectionOutlivesTheUpgradeDeadline() {
        // The deadline bounds the upgrade only: no read timeout is left on the socket afterwards.
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val accepted = Thread {
                runCatching {
                    val s = server.accept()
                    val r = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    var key = ""
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) key = line.substringAfter(':').trim()
                    }
                    val accept = java.util.Base64.getEncoder().encodeToString(
                        java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                    )
                    s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                    Thread.sleep(900) // idle for three upgrade deadlines
                    s.getOutputStream().write(byteArrayOf(0x81.toByte(), 2, 'h'.code.toByte(), 'i'.code.toByte()))
                    Thread.sleep(500)
                    s.close()
                }
            }.apply { isDaemon = true; start() }
            val ws = HaDashboardClient.connectLongLived("ws://127.0.0.1:${server.localPort}/api/websocket", upgradeTimeoutMs = 300)
            assertEquals("hi", ws.receive())
            ws.close()
            accepted.join(5_000)
        }
    }

    @Test
    fun aServiceCallThatCannotBeQueuedFailsAtOnce() {
        // No connection: the caller hears `false` now, so an optimistic control rolls back instead of waiting.
        val c = newClient()
        val result = CompletableFuture<Boolean>()
        c.callService("light", "toggle", JSONObject().put("entity_id", "light.lounge_lamp")) { result.complete(it) }
        assertFalse(result.get(1, TimeUnit.SECONDS))
    }

    @Test
    fun aCleanCloseByHomeAssistantIsReportedAsADisconnect() {
        connected()
        assertTrue(listener.disconnected.isEmpty())
        server.dropConnection() // EOF, no error
        awaitCondition("disconnect reported") { listener.disconnected.isNotEmpty() }
        assertEquals("Closed by Home Assistant", listener.disconnected[0])
        awaitConnection(2)
    }

    @Test
    fun aPingThroughCallWsSettlesOnPong() {
        val c = connected()
        val done = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "ping")) { ok, _, _ -> done.complete(ok) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun aStalledUpgradeFailsInsteadOfHanging() {
        // A proxy that accepts TCP and then never answers the HTTP upgrade.
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val held = CopyOnWriteArrayList<java.net.Socket>()
            val acceptor = Thread { runCatching { while (true) held += server.accept() } }.apply { isDaemon = true; start() }
            try {
                // Bounded by the test itself: a client that stops enforcing its deadline fails here, not hangs.
                val call = CompletableFuture.supplyAsync {
                    runCatching { HaDashboardClient.connectLongLived("ws://127.0.0.1:${server.localPort}/api/websocket", upgradeTimeoutMs = 300) }
                }
                val outcome = call.get(5, TimeUnit.SECONDS)
                val e = outcome.exceptionOrNull()
                assertTrue("the upgrade timed out: $e", e is java.net.SocketTimeoutException && e.message == "upgrade took too long")
            } finally {
                runCatching { server.close() }
                held.forEach { runCatching { it.close() } }
                acceptor.interrupt()
            }
        }
    }

    @Test
    fun aDashboardWithNoConfigGetsHaDefaultViewNatively() {
        // HA's frontend shows a dashboard with no saved config as one sections view headed "New section".
        val c = connected()
        c.fetchDashboard("missing")
        awaitCondition("the default config") { listener.configs.any { it.first == "missing" } }
        val view = listener.configs.last { it.first == "missing" }.second.views.single()
        assertEquals("sections", view.type)
        assertEquals("heading", view.sections.single().cards.single().type)
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun anotherPanelOfHaIsNeverTheDefaultViewButHaFrontendsPage() {
        // Energy has no Lovelace config. HA's frontend handles it instead of the default view.
        server.otherPanels = mapOf("energy" to "energy")
        val c = connected()
        c.fetchDashboard("energy")
        awaitCondition("Energy handed to HA's frontend") { listener.failedConfigs.any { it.first == "energy" } }
        assertEquals(listOf("energy" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertEquals("only the dashboard at start", listOf<String?>(null), listener.configs.map { it.first })
        // A Lovelace dashboard with no config is still HA's default view, drawn natively.
        c.fetchDashboard("missing")
        awaitCondition("the default config") { listener.configs.any { it.first == "missing" } }
        assertEquals("sections", listener.configs.last().second.views.single().type)
        assertTrue("a kept config is only ever a dashboard's", c.isPanel("missing") && !c.isPanel("light") && !c.isPanel("climate") && c.isPanel(null))
    }

    private fun loungeLights(version: String) {
        server.haVersion = version
        server.haConfig.put("version", version)
        server.deviceRegistry = JSONArray()
        server.otherPanels = mapOf("light" to "light", "home" to "home")
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge"}]""")
        server.entityRegistryDisplay = JSONObject("""{"entity_categories":{},"entities":[
            {"ei":"light.lounge_lamp","ai":"lounge"},{"ei":"light.hidden","ai":"lounge"}]}""")
        server.initialEntities.put("light.hidden", JSONObject("""{"s":"on","a":{}}"""))
        server.systemData["light"] = JSONObject("""{"hidden":["light.hidden"]}""")
    }

    private fun roomCards(panel: String) = listener.configs.last { it.first == panel }.second.views
        .single { panel == "light" || it.path == "areas-lounge" }.sections.flatMap { it.cards }

    private fun assertLightCommands(panel: String, target: String) {
        val badges = roomCards(panel).first { it.type == "heading" && it.raw.has("badges") }.raw.getJSONArray("badges")
        assertEquals(2, badges.length())
        for ((i, service) in listOf("light.turn_on", "light.turn_off").withIndex()) {
            val tap = badges.getJSONObject(i).getJSONObject("tap_action")
            assertEquals("perform-action", tap.getString("action"))
            assertEquals(service, tap.getString("perform_action"))
            assertEquals(target, tap.getJSONObject("target").toString())
            assertEquals(3, tap.length())
        }
    }

    @Test fun januaryHomeRebuildsTheOverviewWhenThePanelListsChange() {
        loungeLights("2027.1.0")
        server.otherPanels = listOf("light", "home", "security", "climate", "maintenance").associateWith { it }
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge","temperature_entity_id":"sensor.kitchen_temp"}]""")
        server.initialEntities.put("sensor.remote", JSONObject("""{"s":"10","a":{"device_class":"battery"}}"""))
        server.initialEntities.put("lock.entry", JSONObject("""{"s":"locked","a":{}}"""))
        server.systemData["security"] = JSONObject("""{"hidden":["lock.entry","binary_sensor.front_door"]}""")
        server.systemData["climate"] = JSONObject("""{"hidden":["sensor.kitchen_temp"]}""")
        server.systemData["maintenance"] = JSONObject("""{"hidden":["sensor.remote"]}""")
        connected(dashboardPath = "home")
        fun summaries() = listener.configs.last().second.views.first().sections.flatMap { it.cards }
            .filter { it.type == "home-summary" }.associate { it.raw.getString("summary") to it.raw }
        val initial = summaries()
        assertEquals(setOf("light"), initial.keys)
        assertEquals("""["light.hidden"]""", initial.getValue("light").getJSONArray("hidden_entities").toString())
        fun edit(key: String, value: JSONObject) {
            val sub = server.commands("frontend/subscribe_system_data").last { it.optString("key") == key }
            server.systemData[key] = value
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", value))
        }
        edit("climate", JSONObject())
        edit("maintenance", JSONObject())
        edit("security", JSONObject())
        edit("light", JSONObject("""{"hidden":["light.hidden","light.lounge_lamp"]}"""))
        awaitCondition("updated summary lists") { summaries().keys == setOf("climate", "maintenance", "security") }
        assertTrue(roomCards("home").none { it.raw.toString().contains("light.turn_") })
    }

    @Test fun januaryLightsWaitForTheListAndTargetOnlyTheVisibleLightsInBothPanels() {
        loungeLights("2027.1.0b0")
        val c = connected()
        server.holdTypes += "frontend/subscribe_system_data"
        c.fetchDashboard("light")
        awaitCondition("light settings or a premature display") {
            server.commands("frontend/subscribe_system_data").any { it.optString("key") == "light" } ||
                listener.configs.any { it.first == "light" }
        }
        assertFalse(listener.configs.any { it.first == "light" })
        server.release("frontend/subscribe_system_data")
        awaitCondition("filtered lights") { listener.configs.any { it.first == "light" } }
        val target = """{"entity_id":["light.lounge_lamp"]}"""
        assertLightCommands("light", target)
        val group = roomCards("light").single { it.type == "toggle-group" }
        assertEquals("""["light.lounge_lamp"]""", group.raw.getJSONArray("entities").toString())
        c.fetchDashboard("home")
        awaitCondition("Home rooms") { listener.configs.any { it.first == "home" } }
        assertLightCommands("home", target)
        val sub = server.commands("frontend/subscribe_system_data").last { it.getString("key") == "light" }
        server.pushEvent(sub.getInt("id"), JSONObject("""{"value":{"hidden":["light.hidden","light.lounge_lamp"]}}"""))
        awaitCondition("no room power button for an empty list") {
            roomCards("home").none { it.raw.toString().contains("light.turn_") }
        }
    }

    @Test fun januaryLightsCannotSendAnOldRoomCommandWhileTheListReloadsOrAfterItChanges() {
        loungeLights("2027.1.0")
        val client = connected(dashboardPath = "light")
        var panel = "light"
        val messages = ArrayList<String>()
        val requests = ClientRequests({ client }, { panel }, {}, { domain, service -> messages += "$domain.$service" })
        val target = roomCards(panel).first { it.raw.has("badges") }.raw.getJSONArray("badges")
            .getJSONObject(1).getJSONObject("tap_action").getJSONObject("target")
        fun tap(data: JSONObject? = null, to: JSONObject? = target): ServiceCallOutcome {
            val result = CompletableFuture<ServiceCallOutcome>()
            requests.callService("light", "turn_off", data, to) { outcome, _ -> result.complete(outcome) }
            return result.get(10, TimeUnit.SECONDS)
        }
        assertEquals(ServiceCallOutcome.ACCEPTED, tap())
        val sent = server.commands("call_service").single()
        assertEquals("light", sent.getString("domain"))
        assertEquals("turn_off", sent.getString("service"))
        assertEquals("""{"entity_id":["light.lounge_lamp"]}""", sent.getJSONObject("target").toString())
        assertFalse(sent.has("service_data"))

        val type = "frontend/subscribe_system_data"
        server.holdTypes += type
        server.systemData["light"] = JSONObject("""{"hidden":["light.lounge_lamp"]}""")
        server.dropConnection()
        awaitConnection(2, "waiting for this connection's list") { server.systemDataFeed("light") != null }
        assertEquals(ServiceCallOutcome.REFUSED, tap())
        assertEquals(ServiceCallOutcome.REFUSED, tap(target, null))
        assertEquals(ServiceCallOutcome.REFUSED, tap(to = JSONObject().put("area_id", "lounge")))
        server.release(type)
        awaitCondition("the other lamp is now visible") { listener.configs.size > 1 }
        assertLightCommands(panel, """{"entity_id":["light.hidden"]}""")
        assertEquals(ServiceCallOutcome.REFUSED, tap())
        assertEquals(List(4) { "light.turn_off" }, messages)
        assertEquals(1, server.commands("call_service").size)
        panel = "lovelace"
        assertEquals("a user's own dashboard keeps its explicit action", ServiceCallOutcome.ACCEPTED, tap())
    }

    @Test fun januaryLightsWithoutSavedSettingsStillNameTheLights() {
        loungeLights("2027.1.0")
        server.systemData.clear()
        connected(dashboardPath = "light")
        assertLightCommands("light", """{"entity_id":["light.lounge_lamp","light.hidden"]}""")
    }

    /** Home Assistant's page tells an administrator that it couldn't load the settings (#5318). A member's page has no such word. */
    @Test fun januaryLightsRefusedToAnAdministratorAreHomeAssistantsPage() {
        loungeLights("2027.1.0")
        server.refuseSystemDataFeeds = setOf("light")
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("HA's page") { listener.failedConfigs.isNotEmpty() }
        assertEquals(listOf("light" to "home_assistant_error"), listener.failedConfigs.toList())
        assertTrue(listener.configs.none { it.first == "light" })
    }

    @Test fun januaryLightsKeepTheirTilesButRefuseRoomCommandsIfHaRejectsTheSubscription() {
        loungeLights("2027.1.0")
        server.currentUser = JSONObject().put("id", "wall").put("is_admin", false)
        val c = connected()
        val type = "frontend/subscribe_system_data"
        server.holdTypes += type
        c.fetchDashboard("light")
        awaitCondition("light subscription") { server.systemDataFeed("light") != null }
        server.sockets.last().push(JSONObject("""{"type":"result","success":false,"error":{"code":"unauthorized"}}""")
            .put("id", server.systemDataFeed("light")))
        awaitCondition("failed read") { listener.configs.any { it.first == "light" } }
        assertRefusedRoom(c, "light")
    }

    @Test fun decemberKeepsRoomTargetsOnHomeAndLights() {
        loungeLights("2026.12.2")
        val c = connected()
        for (panel in listOf("light", "home")) {
            c.fetchDashboard(panel)
            awaitCondition(panel) { listener.configs.any { it.first == panel } }
            assertLightCommands(panel, """{"area_id":"lounge"}""")
        }
        assertFalse(server.commands("frontend/subscribe_system_data").any { it.optString("key") == "light" })
        val requests = ClientRequests({ c }, { "home" }, {}, { _, _ -> fail("December still uses area_id") })
        requests.callService("light", "turn_on", null, JSONObject().put("area_id", "lounge")) { _, _ -> }
        awaitCondition("December room command") { server.commands("call_service").isNotEmpty() }
        assertEquals("""{"area_id":"lounge"}""", server.commands("call_service").single().getJSONObject("target").toString())
    }

    @Test fun januaryLightsWithUnreadableSettingsKeepTheirTilesButRefuseRoomCommands() {
        loungeLights("2027.1.0")
        server.systemData["light"] = JSONObject("""{"hidden":"bad"}""")
        val c = connected()
        for (panel in listOf("light", "home")) {
            c.fetchDashboard(panel)
            awaitCondition(panel) { listener.configs.any { it.first == panel } }
            assertRefusedRoom(c, panel)
        }
    }

    private fun assertRefusedRoom(client: HaDashboardClient, panel: String) {
        val target = JSONObject("""{"entity_id":["light.lounge_lamp","light.hidden"]}""")
        assertLightCommands(panel, target.toString())
        val tiles = roomCards(panel).filter { it.type == "tile" }.map { it.entity }
        assertTrue(tiles.toString(), tiles.containsAll(listOf("light.lounge_lamp", "light.hidden")))
        val messages = ArrayList<String>()
        val requests = ClientRequests({ client }, { panel }, {}, { domain, service -> messages += "$domain.$service" })
        requests.callService("light", "turn_off", null, target) { result, _ -> assertEquals(ServiceCallOutcome.REFUSED, result) }
        assertEquals(listOf("light.turn_off"), messages)
        assertTrue(server.commands("call_service").isEmpty())
    }

    @Test
    fun haLightsPanelIsGeneratedFromItsStrategyNeverAskedOfLovelace() {
        // `/light`: HA's Lights panel, drawn natively (#1893). It has no Lovelace config: its one view comes from HA's
        // `light` strategy over the states and registries, titled as the panel's header.
        server.otherPanels = mapOf("light" to "light", "home" to "home")
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("the Lights panel") { listener.configs.any { it.first == "light" } }
        val view = listener.configs.last { it.first == "light" }.second.views.single()
        assertTrue(view.subview)
        assertEquals("sections", view.type)
        assertTrue(view.sections.flatMap { it.cards }.any { it.type == "tile" && it.raw.optString("entity") == "light.lounge_lamp" })
        assertTrue("never asked of Lovelace", server.commands("lovelace/config").none { it.optString("url_path") == "light" })
        assertTrue(listener.failedConfigs.none { it.first == "light" })
    }

    private fun completePanelRegistries() {
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"light.lounge_lamp","ai":"lounge"}]}""")
        server.deviceRegistry = JSONArray()
        server.floorRegistry = JSONArray()
    }

    @Test
    fun generatedSwitchKeepsTheOnlyRegistryFeed() = countPanelReads(false)

    @Test
    fun generatedSwitchUsesTheSharedRegistryFeed() = countPanelReads(true)

    private fun countPanelReads(anotherWatcher: Boolean) {
        server.otherPanels = mapOf("light" to "light", "maintenance" to "maintenance")
        completePanelRegistries()
        val c = connected(dashboardPath = "light")
        val release = if (anotherWatcher) c.watchRegistries {} else null
        val commands = dev.glassworks.engine.vitro.data.HassRegistries.Kind.values().map { it.command }
        fun counts() = commands.map { server.commands(it).size }
        val before = counts()
        val states = server.commands("get_states").size
        server.initialEntities = JSONObject("""{"sensor.remote":{"s":"75","a":{"device_class":"battery"}}}""")
        c.fetchDashboard("maintenance")
        awaitCondition("Maintenance with fresh states") {
            listener.configs.any { (path, config) ->
                path == "maintenance" && config.views.single().sections.flatMap { it.cards }.any { it.entity == "sensor.remote" }
            }
        }
        release?.invoke()
        assertEquals(states + 1, server.commands("get_states").size)
        assertEquals(commands.toString(), listOf(0, 0, 0, 0), counts().zip(before) { now, old -> now - old })
    }

    @Test
    fun generatedSwitchChecksTheAreaAgainIfEditedWhileStatesArePending() {
        server.otherPanels = mapOf("light" to "light", "maintenance" to "maintenance")
        completePanelRegistries()
        val c = connected(dashboardPath = "maintenance")
        val before = server.commands("get_states").size
        server.holdStates = true
        c.fetchDashboard("light")
        awaitCondition("states pending") { server.commands("get_states").size > before }
        val areas = "config/area_registry/list"
        val floors = "config/floor_registry/list"
        val reads = server.commands(areas).size
        val floorReads = server.commands(floors).size
        server.holdTypes += areas
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Studio"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("area refresh outstanding") { server.commands(areas).size > reads }
        server.releaseStates()
        awaitCondition("both lists requested again") { server.commands(floors).size > floorReads }
        assertTrue(listener.configs.none { it.first == "light" })
        server.release(areas)
        awaitCondition("Lights ready") { listener.configs.any { it.first == "light" } }
        val first = listener.configs.first { it.first == "light" }.second
        assertTrue(first.views.single().sections.flatMap { it.cards }.any { it.raw.optString("heading") == "Studio" })
    }

    @Test
    fun generatedSwitchDoesNotReuseFloorsAfterARefusedRefresh() {
        server.otherPanels = mapOf("light" to "light")
        completePanelRegistries()
        connected(dashboardPath = "light")
        val floors = "config/floor_registry/list"
        val before = server.commands(floors).size
        server.floorRegistry = null
        server.floorRegistryError = "unauthorized"
        server.pushEvent(server.eventSubscriptionId("floor_registry_updated")!!, JSONObject().put("event_type", "floor_registry_updated"))
        awaitCondition("the refusal reaches the panel") { listener.failedConfigs.contains("light" to "unauthorized") }
        assertEquals("feed refresh and direct read", before + 2, server.commands(floors).size)
    }

    @Test
    fun generatedSwitchDoesNotReuseTheLastConnectionsAreas() {
        server.otherPanels = mapOf("light" to "light")
        completePanelRegistries()
        connected(dashboardPath = "light")
        val before = listener.configs.size
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"New room"}]""")
        server.dropConnection()
        awaitConnection(2, "the panel has the new area") { listener.configs.size > before }
        val first = listener.configs[before].second
        assertTrue(first.views.single().sections.flatMap { it.cards }.any { it.raw.optString("heading") == "New room" })
    }

    @Test
    fun haLightsPanelIsGeneratedAgainWhenARegistryOrHaPanelsChange() {
        // `ha-panel-light` generates its view again when the registries or `hass.panels` change (#1893).
        server.otherPanels = mapOf("light" to "light")
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "light.lounge_lamp", "ai": "lounge"}], "entity_categories": {}}""")
        val c = connected()
        c.fetchDashboard("light")
        fun headings() = listener.configs.last { it.first == "light" }.second.views.single().sections.flatMap { it.cards }
            .filter { it.type == "heading" }.map { it.raw.optString("heading") to it.raw.optJSONObject("tap_action")?.optString("navigation_path") }
        awaitCondition("the Lights panel") { listener.configs.any { it.first == "light" } }
        assertTrue(headings().toString(), "Lounge" to null in headings())
        // The area renamed: generated again, with its new name.
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Living room"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("the new name") { "Living room" to null in headings() }
        // HA's Home panel listed for the user now: the area's heading opens its view there.
        server.otherPanels = mapOf("light" to "light", "home" to "home")
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        awaitCondition("the heading's tap") { "Living room" to "/home/areas-lounge" in headings() }
    }

    @Test
    fun haLightsPanelWaitsForANewConnectionsPanelsBeforeDecidingItIsntListed() {
        // A new connection knows no panels until `get_panels` answers: a registry read that comes first regenerates
        // nothing, and the panel stays Vitro's instead of going to HA's frontend as one HA doesn't list.
        server.otherPanels = mapOf("light" to "light")
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("the Lights panel") { listener.configs.any { it.first == "light" } }
        server.holdPanels = true
        val registryReads = server.commands("config/area_registry/list").size
        server.dropConnection()
        awaitCondition("the registries read again on the new connection") { server.commands("config/area_registry/list").size > registryReads }
        Thread.sleep(500)
        assertTrue("never handed to HA's frontend: ${listener.failedConfigs}", listener.failedConfigs.none { it.first == "light" })
        val delivered = listener.configs.count { it.first == "light" }
        server.releasePanels()
        awaitCondition("the Lights panel again") { listener.configs.count { it.first == "light" } > delivered }
        assertTrue(listener.failedConfigs.none { it.first == "light" })
    }

    @Test
    fun haLightsPanelChangedWhilePanelsWereLoadingIsGeneratedOnceTheyAnswer() {
        // CodeRabbit on #1900: a registry change while `get_panels` was pending (`panels_updated`) generated nothing;
        // the panels' answer, the same as before, then ran nothing either, and the change never showed.
        server.otherPanels = mapOf("light" to "light")
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "light.lounge_lamp", "ai": "lounge"}], "entity_categories": {}}""")
        val c = connected()
        c.fetchDashboard("light")
        fun headings() = listener.configs.last { it.first == "light" }.second.views.single().sections.flatMap { it.cards }
            .filter { it.type == "heading" }.map { it.raw.optString("heading") }
        awaitCondition("the Lights panel") { listener.configs.any { it.first == "light" } }
        server.holdPanels = true
        val asked = server.commands("get_panels").size
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        awaitCondition("the panels asked again") { server.commands("get_panels").size > asked }
        val areas = server.commands("config/area_registry/list").size
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Living room"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("the areas read again") { server.commands("config/area_registry/list").size > areas }
        Thread.sleep(300)
        server.releasePanels()
        awaitCondition("the new name, once the panels answered") { "Living room" in headings() }
    }

    @Test
    fun haLightsPanelsAnswerArrivingAsItsGenerationFindsThemPendingStillRunsIt() {
        // CodeRabbit on #1900: the panels' answer arriving between the generation's finding them unanswered and its
        // waiting for them. Their answer ([GeneratedDashboards.configChanged]) then saw no wait, and nothing ran it.
        server.otherPanels = mapOf("light" to "light")
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "light.lounge_lamp", "ai": "lounge"}], "entity_categories": {}}""")
        val c = connected()
        c.fetchDashboard("light")
        fun headings() = listener.configs.last { it.first == "light" }.second.views.single().sections.flatMap { it.cards }
            .filter { it.type == "heading" }.map { it.raw.optString("heading") }
        awaitCondition("the Lights panel") { listener.configs.any { it.first == "light" } }
        server.holdPanels = true
        val asked = server.commands("get_panels").size
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        awaitCondition("the panels asked again") { server.commands("get_panels").size > asked }
        // The answer is handled on another thread right as the generation finds the panels unanswered: the panels known
        // (as `get_panels`' answer sets them), then its [GeneratedDashboards.configChanged].
        val gen = generatedOf(c)
        val metadata = HaDashboardClient::class.java.getDeclaredField("metadata").apply { isAccessible = true }.get(c)
        gen.betweenPanelsCheck = {
            gen.betweenPanelsCheck = null
            metadata.javaClass.getDeclaredField("panelsAnswered").apply { isAccessible = true }.setBoolean(metadata, true)
            Thread { gen.configChanged() }.apply { start() }.join(300)
        }
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Living room"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("the new name: the panels' answer ran the generation that waited for them") { "Living room" in headings() }
    }

    @Test
    fun haLightsPanelHaStopsListingWhileItsReadsArePendingIsHaFrontendsToAnswer() {
        // CodeRabbit on #1900: the panels are checked again as the reads end, not only as they start.
        server.otherPanels = mapOf("light" to "light")
        completePanelRegistries()
        server.holdStates = true
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("the Lights panel's states asked for") { server.commands("get_states").isNotEmpty() }
        server.otherPanels = emptyMap()
        val asked = server.commands("get_panels").size
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        awaitCondition("the panels answered") { server.commands("get_panels").size > asked }
        Thread.sleep(300)
        server.releaseStates()
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "light" } }
        assertEquals(listOf("light" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertTrue("never drawn natively", listener.configs.none { it.first == "light" })
    }

    @Test
    fun haLightsPanelIsGeneratedAgainWithHasNewStrings() {
        // CodeRabbit on #1900: `ha-panel-light` generates again when `hass.localize` changes. Vitro's generated panel
        // takes HA's strings as they are when it's made, so new ones (another language, or the first to arrive) make it again.
        server.otherPanels = mapOf("light" to "light")
        dev.glassworks.engine.vitro.data.HaText.reset() // no other test's strings: the panel's first are the classpath's
        dev.glassworks.engine.vitro.data.HaLocale.reset() // nor its formats
        try {
            // A connection that answers the user's language subscription, so its events reach the client.
            val c = connected(connect = userDataConnect(JSONObject().put("id", "u1").put("is_admin", true), null))
            awaitCondition("language subscribed") { server.commands("frontend/subscribe_user_data").any { it.optString("key") == "language" } }
            c.fetchDashboard("light")
            fun titles() = listener.configs.filter { it.first == "light" }.map { it.second.views.single().title }
            awaitCondition("the Lights panel") { titles().isNotEmpty() }
            // New strings, then a locale change that fetches none (a number format, not a language): only the strings
            // are new, and the panel is made again with them. A language would fetch its own strings, and their
            // install would make the panel again over this one.
            dev.glassworks.engine.vitro.data.HaText.install("en", mapOf("panel.light" to "Luces"))
            val sub = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
            // A format other than the one in force, whatever an earlier test left: an event that changes nothing does nothing.
            val format = if (dev.glassworks.engine.vitro.data.HaLocale.current.numberFormat == "decimal_comma") "comma_decimal" else "decimal_comma"
            server.pushEvent(sub.getInt("id"), JSONObject().put("value", JSONObject().put("number_format", format)))
            awaitCondition("generated again with HA's new strings: ${titles()}") { "Luces" in titles() }
        } finally {
            dev.glassworks.engine.vitro.data.HaText.reset()
            dev.glassworks.engine.vitro.data.HaLocale.reset()
        }
    }

    @Test
    fun haLightsPanelWhoseFloorsHaRefusesIsHaFrontendsToAnswer() {
        // Only a Home Assistant without floors (`unknown_command`) has none: any other refusal would drop their lights.
        server.otherPanels = mapOf("light" to "light")
        server.floorRegistryError = "unknown_error"
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "light" } }
        assertEquals(listOf("light" to "unknown_error"), listener.failedConfigs.toList())
    }

    @Test
    fun haLightsPanelNotListedForTheUserIsHaFrontendsToAnswer() {
        // HA lists no `light` panel of component `light` here:
        // HA's frontend answers the URL, as before Vitro drew the panel.
        val c = connected()
        c.fetchDashboard("light")
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "light" } }
        assertEquals(listOf("light" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertTrue(listener.configs.none { it.first == "light" })
    }

    @Test
    fun haClimatePanelIsGeneratedFromItsStrategyNeverAskedOfLovelace() {
        // `/climate`: HA's Climate panel, drawn natively (#1893), as the Lights panel is: its one view comes from HA's
        // `climate` strategy over the states (their attributes pick each tile's feature) and registries.
        server.otherPanels = mapOf("climate" to "climate")
        server.initialEntities = JSONObject(
            """{"climate.lounge": {"s": "heat", "a": {"supported_features": 1}}, "sensor.lounge_t": {"s": "21", "a": {"device_class": "temperature"}}}""",
        )
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "climate.lounge", "ai": "lounge"}, {"ei": "sensor.lounge_t", "ai": "lounge"}], "entity_categories": {}}""")
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge", "temperature_entity_id": "sensor.lounge_t"}]""")
        // The sensor class's name in the user's language (`hass.localize`'s `entity_component` words), not HA's English fallback.
        server.componentTranslations = JSONObject().put("component.sensor.entity_component.temperature.name", "Température")
        val c = connected()
        awaitCondition("the sensor words") { HaDisplay.deviceClassName("sensor", "temperature") == "Température" }
        c.fetchDashboard("climate")
        awaitCondition("the Climate panel") { listener.configs.any { it.first == "climate" } }
        val view = listener.configs.last { it.first == "climate" }.second.views.single()
        assertTrue(view.subview)
        assertEquals("Température", view.sections.flatMap { it.cards }.first { it.raw.optString("entity") == "sensor.lounge_t" }.raw.optString("name"))
        val tiles = view.sections.flatMap { it.cards }.filter { it.type == "tile" }
            .map { it.raw.optString("entity") to it.raw.optJSONArray("features")?.optJSONObject(0)?.optString("type") }
        assertEquals(listOf("sensor.lounge_t" to "trend-graph", "climate.lounge" to "target-temperature"), tiles)
        assertTrue("never asked of Lovelace", server.commands("lovelace/config").none { it.optString("url_path") == "climate" })
        assertTrue(listener.failedConfigs.none { it.first == "climate" })
    }

    @Test
    fun haClimatePanelIsGeneratedAgainWhenTheSensorWordsArriveAfterIt() {
        // CodeRabbit on #1940: HA's panel generates again when `hass.localize` changes, so an area's sensor named before
        // the integrations' words arrive takes their name once they do, not HA's English fallback for good.
        server.otherPanels = mapOf("climate" to "climate")
        server.initialEntities = JSONObject("""{"sensor.lounge_t": {"s": "21", "a": {"device_class": "temperature"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "sensor.lounge_t", "ai": "lounge"}], "entity_categories": {}}""")
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge", "temperature_entity_id": "sensor.lounge_t"}]""")
        server.componentTranslations = JSONObject().put("component.sensor.entity_component.temperature.name", "Température")
        server.holdComponentTranslations = true
        val c = connected()
        c.fetchDashboard("climate")
        fun name() = listener.configs.lastOrNull { it.first == "climate" }?.second?.views?.single()?.sections
            ?.flatMap { it.cards }?.firstOrNull { it.raw.optString("entity") == "sensor.lounge_t" }?.raw?.optString("name")
        awaitCondition("the Climate panel, its sensor named before the words") { name() == "Temperature" }
        server.releaseComponentTranslations()
        awaitCondition("the sensor's name in the words") { name() == "Température" }
    }

    private fun securityHome() {
        server.otherPanels = mapOf("security" to "security")
        server.initialEntities = JSONObject(
            """{"lock.front": {"s": "unlocked", "a": {}}, "binary_sensor.door": {"s": "off", "a": {"device_class": "door"}}, "light.hall": {"s": "on", "a": {}}}""",
        )
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "lock.front", "ai": "lounge"}, {"ei": "binary_sensor.door", "ai": "lounge"}], "entity_categories": {}}""")
        server.systemData["security"] = JSONObject("""{"alert_entities": [{"entity": "lock.front"}], "favorite_entities": ["lock.front", "light.hall"]}""")
    }

    private fun securityView() = listener.configs.last { it.first == "security" }.second.views.single()

    @Test
    fun haSecurityPanelIsGeneratedWithItsSystemDataNeverAskedOfLovelace() {
        // `/security`: HA's Security panel, drawn natively (#1893): its view from HA's
        // `security` strategy with the panel's `security` system data (its favorites and alerts).
        securityHome()
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        val c = connected()
        c.fetchDashboard("security")
        awaitCondition("the Security panel") { listener.configs.any { it.first == "security" } }
        val view = securityView()
        assertTrue(view.subview)
        val first = view.sections.first().cards
        assertEquals("the favorites first, a light left out", listOf("heading", "tile"), first.map { it.type })
        assertEquals("lock.front", first[1].raw.optString("entity"))
        val alerts = view.sidebar!!.sections.first().cards.filter { it.type == "alert" }
        assertEquals(listOf("lock.front"), alerts.map { it.raw.optString("entity") })
        assertTrue("never asked of Lovelace", server.commands("lovelace/config").none { it.optString("url_path") == "security" })
        assertTrue(listener.failedConfigs.none { it.first == "security" })
    }

    private fun security(admin: Boolean, before: () -> Unit = {}): HaDashboardClient {
        securityHome()
        if (!admin) server.currentUser = wallUser
        before()
        return connected().also { it.fetchDashboard("security") }
    }

    private fun securityFavorites() = securityView().sections.first().cards.mapNotNull { it.raw.opt("entity") }
    private fun securityAlerts() = securityView().sidebar?.sections.orEmpty().flatMap { it.cards }.filter { it.type == "alert" }.map { it.raw.opt("entity") }
    private fun securityReads() = server.commands("frontend/get_system_data").count { it.optString("key") == "security" }
    private fun securityFollows() = server.commands("frontend/subscribe_system_data").count { it.optString("key") == "security" }

    /** The panel is told its settings are [value] now, as HA's `subscribe_system_data` does. */
    private fun sendSecurity(value: JSONObject) {
        server.systemData["security"] = value
        server.pushEvent(server.systemDataFeed("security")!!, JSONObject().put("value", value))
    }

    @Test
    fun anAdminsSecurityPanelIsTheMembersAndAsksForNothingMore() {
        securityHome()
        fun open(admin: Boolean): Pair<String, Map<String, Int>> {
            server.currentUser = JSONObject(wallUser.toString()).put("is_admin", admin)
            val delivered = listener.configs.count { it.first == "security" }
            val follows = securityFollows()
            val c = newClient()
            c.start("security")
            awaitCondition("the Security panel") { listener.configs.count { it.first == "security" } > delivered && securityFollows() > follows }
            c.roundTrip()
            c.close()
            val asked = server.sockets.last().received.map { listOf(it.optString("type"), it.optString("key"), it.optString("event_type")).joinToString(" ") }
            return listener.configs.last { it.first == "security" }.second.source.orEmpty() to asked.groupingBy { it }.eachCount()
        }
        val member = open(admin = false)
        val admin = open(admin = true)
        assertTrue(listener.failedConfigs.isEmpty())
        assertTrue("lock.front" in admin.first)
        assertEquals(member.first, admin.first)
        assertEquals("nothing only an administrator's page asks", emptySet<String>(), admin.second.keys - member.second.keys)
        for (once in listOf("get_states  ", "auth/current_user  ", "frontend/get_system_data security ")) assertEquals(once, 1, admin.second[once])
    }

    @Test
    fun anAdminsSecurityPanelWhoseSettingsHaRefusesIsHaFrontendsToAnswer() {
        // HA's page says it couldn't load them. Vitro's would only miss the alerts and say nothing.
        security(admin = true) { server.failSystemDataKeys = setOf("security") }
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "security" } }
        assertEquals(listOf("security" to "home_assistant_error"), listener.failedConfigs.toList())
        assertTrue(listener.configs.none { it.first == "security" })
    }

    @Test
    fun anAdminsRefusedSecuritySettingsWaitForTheRoleBeforeAnythingIsDrawn() {
        securityHome()
        server.failSystemDataKeys = setOf("security")
        server.holdTypes += "auth/current_user"
        val c = newClient()
        c.start("security")
        awaitCondition("the panels, and still no user") { c.panels() != null && server.commands("auth/current_user").isNotEmpty() }
        Thread.sleep(200)
        assertTrue("nothing is decided without the role", listener.configs.isEmpty() && listener.failedConfigs.isEmpty())
        server.release("auth/current_user")
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.isNotEmpty() }
        assertEquals(listOf("security" to "home_assistant_error"), listener.failedConfigs.toList())
        assertTrue(listener.configs.isEmpty())
    }

    @Test
    fun anOpenSecurityPageWaitsForTheRoleAfterAReconnectBeforeItReadsAgain() {
        // The registries answer first on a new connection, and generate the open page again before HA has said who this is.
        val c = security(admin = true)
        awaitCondition("the page") { securityFollows() == 1 && listener.configs.any { it.first == "security" } }
        c.roundTrip()
        val drawn = listener.configs.count { it.first == "security" }
        server.holdTypes += "auth/current_user"
        server.failSystemDataKeys = setOf("security")
        val panels = server.answered.count { it == "get_panels" }
        val registries = server.answered.count { it == "config/entity_registry/list_for_display" }
        server.dropConnection()
        awaitCondition("everything but the user") {
            server.answered.count { it == "get_panels" } > panels && server.answered.count { it == "config/entity_registry/list_for_display" } > registries
        }
        Thread.sleep(300)
        assertEquals("not drawn as a member's, without its alerts", drawn, listener.configs.count { it.first == "security" })
        assertTrue(listener.failedConfigs.isEmpty())
        server.release("auth/current_user")
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "security" } }
        assertEquals(drawn, listener.configs.count { it.first == "security" })
    }

    @Test
    fun aMembersSecurityPanelWhoseSystemDataHaRefusesHasNoAlertsOrFavoritesUntilHaSendsThem() {
        // `_loadConfig` failing leaves `this._config` undefined: no alerts and no favorites.
        server.holdTypes += "frontend/subscribe_system_data"
        security(admin = false) { server.failSystemDataKeys = setOf("security") }
        awaitCondition("the Security panel") { listener.configs.any { it.first == "security" } }
        assertTrue("no favorites", securityView().sections.flatMap { it.cards }.none { it.raw.optJSONArray("state_content") != null })
        assertEquals(emptyList<Any>(), securityAlerts())
        awaitCondition("followed all the same") { securityFollows() == 1 }
        server.release("frontend/subscribe_system_data")
        awaitCondition("the alerts Home Assistant sent") { securityAlerts() == listOf("lock.front") }
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun securitySettingsThatComeLateDrawThePageOnceWithThem() {
        security(admin = true) { server.holdTypes += "frontend/get_system_data" }
        awaitCondition("asked for") { securityReads() == 1 }
        Thread.sleep(200)
        assertTrue("no page without its alerts", listener.configs.none { it.first == "security" })
        assertEquals("nothing followed before the page is there", 0, securityFollows())
        server.release("frontend/get_system_data")
        awaitCondition("the Security panel") { listener.configs.any { it.first == "security" } }
        assertEquals(listOf("lock.front"), securityAlerts())
        awaitCondition("followed") { securityFollows() == 1 }
        Thread.sleep(200)
        assertEquals("the first event is what the page has", 1, listener.configs.count { it.first == "security" })
        assertEquals(1, securityReads())
    }

    @Test
    fun securitySettingsChangedElsewhereReachTheOpenPage() {
        val c = security(admin = true)
        awaitCondition("followed") { securityFollows() == 1 && listener.configs.any { it.first == "security" } }
        c.roundTrip()
        val drawn = listener.configs.size
        sendSecurity(JSONObject(server.systemData.getValue("security").toString()))
        c.roundTrip()
        Thread.sleep(200)
        assertEquals("the same settings generate nothing", 1, securityReads())
        assertEquals(drawn, listener.configs.size)

        sendSecurity(JSONObject("""{"alert_entities": [{"entity": "binary_sensor.door"}], "favorite_entities": ["binary_sensor.door"]}"""))
        awaitCondition("the new alert and favorite") { securityAlerts() == listOf("binary_sensor.door") && securityFavorites() == listOf("binary_sensor.door") }
        assertEquals("one subscription for the connection", 1, securityFollows())

        server.dropConnection()
        awaitCondition("followed on the next connection") { securityFollows() == 2 }
        sendSecurity(JSONObject("""{"favorite_entities": ["lock.front"]}"""))
        awaitCondition("a change after the reconnect") { securityAlerts().isEmpty() && securityFavorites() == listOf("lock.front") }

        val sub = server.systemDataFeed("security")!!
        c.releaseDashboard()
        awaitCondition("ended with the page") { server.commands("unsubscribe_events").any { it.optInt("subscription") == sub } }
        assertTrue(listener.failedConfigs.isEmpty())
    }

    /** The newest page of [panel]: every entity on it, and what its activity follows. */
    private fun shownOn(panel: String): Pair<List<String>, String> {
        val view = listener.configs.last { it.first == panel }.second.views.single()
        val tiles = view.sections.flatMap { it.cards }.mapNotNull { it.raw.opt("entity") as? String }
        return tiles to view.sidebar?.sections.orEmpty().flatMap { it.cards }.firstOrNull { it.type == "logbook" }?.raw?.getJSONObject("target")?.toString().orEmpty()
    }

    private fun follows(panel: String) = server.commands("frontend/subscribe_system_data").filter { it.optString("key") == panel }

    private fun hiddenHome(version: String) {
        server.haVersion = version
        server.haConfig.put("components", JSONArray().put("logbook").put("energy"))
        server.otherPanels = mapOf("security" to "security", "climate" to "climate", "maintenance" to "maintenance")
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge","temperature_entity_id":"sensor.lounge_t"},{"area_id":"shed","name":"Shed"}]""")
        server.initialEntities = JSONObject("""{"lock.front":{"s":"locked","a":{}},"lock.shed":{"s":"locked","a":{}},"sensor.lounge_t":{"s":"21","a":{"device_class":"temperature"}},
            "climate.lounge":{"s":"heat","a":{}},"fan.shed":{"s":"off","a":{}},"sensor.remote":{"s":"80","a":{"device_class":"battery"}},"sensor.keypad":{"s":"70","a":{"device_class":"battery"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"lock.front","ai":"lounge"},{"ei":"lock.shed","ai":"shed"},{"ei":"sensor.lounge_t","ai":"lounge"},
            {"ei":"climate.lounge","ai":"lounge"},{"ei":"fan.shed","ai":"shed"},{"ei":"sensor.remote","ai":"shed"},{"ei":"sensor.keypad","ai":"lounge"}],"entity_categories":{}}""")
        server.systemData["security"] = JSONObject("""{"favorite_entities":["lock.shed"],"alert_entities":[{"entity":"lock.shed"}],"hidden":["lock.shed"]}""")
        server.systemData["climate"] = JSONObject("""{"hidden":["sensor.lounge_t","fan.shed"]}""")
        server.systemData["maintenance"] = JSONObject("""{"hidden":["sensor.remote"]}""")
    }

    @Test
    fun januarysHiddenDevicesAreGoneFromTheirPagesAndAChangeReachesTheOpenOne() {
        hiddenHome("2027.1.0")
        val c = connected()
        fun edit(panel: String, hidden: String) {
            val value = JSONObject(server.systemData.getValue(panel).toString()).put("hidden", JSONArray(hidden))
            server.systemData[panel] = value
            server.pushEvent(follows(panel).last().getInt("id"), JSONObject().put("value", value))
        }
        fun headings(panel: String) = listener.configs.last { it.first == panel }.second.views.single().sections.flatMap { it.cards }.mapNotNull { it.raw.opt("heading") }

        c.fetchDashboard("security")
        awaitCondition("Security") { listener.configs.any { it.first == "security" } && follows("security").isNotEmpty() }
        assertEquals("the favorite stays, its area doesn't", listOf("lock.shed", "lock.front"), shownOn("security").first)
        assertFalse("Shed" in headings("security"))
        assertEquals("""{"entity_id":["lock.front"]}""", shownOn("security").second)
        assertEquals(listOf("lock.shed"), securityAlerts())
        c.roundTrip()
        edit("security", """["lock.front"]""")
        awaitCondition("the other lock hidden") { shownOn("security") == listOf("lock.shed", "lock.shed") to """{"entity_id":["lock.shed"]}""" }

        c.fetchDashboard("climate")
        awaitCondition("Climate") { listener.configs.any { it.first == "climate" } }
        assertEquals(listOf("climate.lounge"), shownOn("climate").first)
        assertFalse("an area with nothing left has no heading", "Shed" in headings("climate"))
        edit("climate", "[]")
        awaitCondition("all of it back") { shownOn("climate").first == listOf("sensor.lounge_t", "climate.lounge", "fan.shed") }

        c.fetchDashboard("maintenance")
        awaitCondition("Maintenance") { listener.configs.any { it.first == "maintenance" } }
        assertEquals(listOf("sensor.keypad"), shownOn("maintenance").first)
        edit("maintenance", """["sensor.keypad"]""")
        awaitCondition("the other battery") { shownOn("maintenance").first == listOf("sensor.remote") }
        assertEquals("Climate's ended with its page", 1, follows("climate").count { sub -> server.commands("unsubscribe_events").any { it.optInt("subscription") == sub.getInt("id") } })
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun beforeJanuaryAHiddenListChangesNothingAndAsksForNothing() {
        hiddenHome("2026.12.2")
        val c = connected()
        val pages = mapOf("security" to listOf("lock.shed", "lock.front", "lock.shed"), "climate" to listOf("sensor.lounge_t", "climate.lounge", "fan.shed"),
            "maintenance" to listOf("sensor.keypad", "sensor.remote"))
        for ((panel, entities) in pages) {
            val reads = server.commands("energy/get_prefs").size
            c.fetchDashboard(panel)
            awaitCondition(panel) { listener.configs.any { it.first == panel } }
            assertEquals(panel, entities, shownOn(panel).first)
            assertEquals(reads, server.commands("energy/get_prefs").size)
        }
        assertTrue(follows("climate").isEmpty() && follows("maintenance").isEmpty())
    }

    /** Home Assistant's config answers while the page's first reads are out: the page needs its energy settings all the same. */
    @Test
    fun aConfigThatComesDuringMaintenancesFirstReadStillLeavesOutHomeBatteries() {
        hiddenHome("2027.1.0")
        server.energyPrefs = JSONObject("""{"sources":[{"type":"storage","resource":"electricity","stat_soc":"sensor.keypad"}],"devices":[],"fixed_costs":[]}""")
        server.systemData["maintenance"] = JSONObject()
        server.holdTypes += setOf("get_config", "get_states")
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("maintenance")
        awaitCondition("Maintenance reading") { server.commands("get_states").isNotEmpty() && server.commands("get_config").isNotEmpty() }
        assertTrue("not known to have energy yet", server.commands("energy/get_prefs").isEmpty())
        server.release("get_config")
        c.roundTrip()
        val before = server.commands("config/floor_registry/list").size
        server.release("get_states")
        awaitCondition("Maintenance") { listener.configs.any { it.first == "maintenance" } }
        assertEquals(listOf("sensor.remote"), shownOn("maintenance").first)
        c.roundTrip()
        assertEquals("one page, and only the missing read went out", listOf(1, 1, 1, before),
            listOf(listener.configs.size, server.commands("energy/get_prefs").size, server.commands("get_states").size, server.commands("config/floor_registry/list").size))
    }

    /** After the first read, a config that changes during another one starts the next. */
    @Test
    fun aConfigThatChangesDuringMaintenancesLaterReadIsReadAgain() {
        hiddenHome("2027.1.0")
        server.haConfig.put("components", JSONArray())
        server.energyPrefs = JSONObject("""{"sources":[{"type":"storage","resource":"electricity","stat_soc":"sensor.keypad"}],"devices":[],"fixed_costs":[]}""")
        server.systemData["maintenance"] = JSONObject()
        val c = connected(dashboardPath = "maintenance")
        assertEquals(listOf("sensor.keypad", "sensor.remote"), shownOn("maintenance").first)
        fun configUpdated() = server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        server.holdTypes += "get_states"
        server.haConfig = JSONObject(server.haConfig.toString()).put("location_name", "Elsewhere")
        configUpdated()
        awaitCondition("reading again") { server.commands("get_states").size == 2 }
        server.haConfig = JSONObject(server.haConfig.toString()).put("components", JSONArray().put("energy"))
        val asked = server.commands("get_config").size
        configUpdated()
        awaitCondition("the config with energy") { server.commands("get_config").size > asked }
        c.roundTrip()
        server.release("get_states")
        awaitCondition("without the home battery") { shownOn("maintenance").first == listOf("sensor.remote") }
    }

    private fun gridEnergy() {
        server.otherPanels = mapOf("energy" to "energy")
        server.haConfig.put("version", "2026.12.2").put("components", JSONArray().put("energy"))
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.import"}],"device_consumption":[]}""")
    }

    @Test fun energyGroupsNestedMetersFromTheFirstRegistrySnapshotBeforeDisplayCatchesUp() {
        gridEnergy()
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"sensor.parent","ai":"hall"},{"ei":"sensor.child","di":"plug"}]}""")
        server.deviceRegistry = JSONArray("""[{"id":"plug","area_id":"kitchen"}]""")
        server.energyPrefs!!.put("device_consumption", JSONArray("""[
            {"stat_consumption":"sensor.parent"},{"stat_consumption":"sensor.child","included_in_stat":"sensor.parent"}
        ]"""))
        // Leave the display read outstanding while the panel's registry feed gets a complete answer.
        val command = "config/device_registry/list"
        server.holdTypes += command
        val c = connected()
        c.roundTrip()
        assertEquals(1, server.commands(command).size)
        server.holdTypes -= command
        c.fetchDashboard("energy")
        awaitCondition("the device charts and flow") { listener.configs.any { it.first == "energy" } }
        assertNull(HaDisplay.areaOf("sensor.child"))
        server.release(command)
        c.roundTrip()
        assertEquals("kitchen", HaDisplay.areaOf("sensor.child"))
        fun flows() = listener.configs.filter { it.first == "energy" }.map { (_, config) ->
            val flow = config.views.single().sections.last().cards.single { it.type == "energy-sankey" }
            flow.raw.getBoolean("group_by_area") to flow.raw.getBoolean("group_by_floor")
        }
        assertEquals(listOf(false to false), flows())

        // Move the plug next to its parent meter. The display update and feed share one refetch.
        server.deviceRegistry = JSONArray("""[{"id":"plug","area_id":"hall"}]""")
        server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
        awaitCondition("the new room reaches the flow") { flows().size >= 2 }
        c.roundTrip()
        assertEquals(listOf(false to false, true to true), flows())
    }

    @Test fun coldEnergyWaitsForConfigBeforeDecidingWhetherItCanDraw() {
        gridEnergy()
        server.holdTypes += "get_config"
        val c = newClient()
        c.start("energy")
        awaitCondition("the panel list and registries") { c.panels() != null && server.commands("config/area_registry/list").isNotEmpty() }
        val answered = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "get_states")) { ok, _, _ -> answered.complete(ok) }
        assertTrue(answered.get(10, TimeUnit.SECONDS))
        assertTrue(listener.failedConfigs.isEmpty())
        assertTrue(listener.configs.isEmpty())
        server.release("get_config")
        awaitCondition("the config resumes generation") { listener.configs.isNotEmpty() }
        assertEquals("electricity", listener.configs.single().second.views.single().path)
        assertEquals(1, server.commands("get_config").size)
    }

    @Test fun aRefusedEnergyConfigHandsOverWithoutWaitingForever() {
        gridEnergy()
        server.failGetConfig = true
        newClient().start("energy")
        awaitCondition("configuration refused") { listener.failedConfigs.any { it.first == "energy" } }
        assertTrue(listener.configs.isEmpty())
    }

    @Test fun coldEnergyWaitsForTheFragmentMissingFromAnOlderCache() = delayedEnergyWords(true)
    @Test fun coldEnergyHandsOverAfterTheFragmentFetchFails() = delayedEnergyWords(false)

    private val DECEMBER = "dec12026" // the build's hash, as HA's own are
    private val JANUARY = "ada12027"
    private val NONE = "none"

    /** Home Assistant's frontend files: December's words, January's (which have heat's), or none while it's still starting. */
    private inner class Words(@Volatile var release: String) : AutoCloseable {
        private val cache = HaFrontend.cacheDir
        val asked = java.util.concurrent.atomic.AtomicInteger()

        /** Set: the energy words wait for it. */
        @Volatile var hold: java.util.concurrent.CountDownLatch? = null
        val held = java.util.concurrent.CountDownLatch(1)

        init {
            HaFrontend.cacheDir = null
            HaFrontend.fetch = { url ->
                val now = release
                when {
                    url.endsWith("/") -> "/frontend_latest/app.${now}.js".takeIf { now != NONE }.also { asked.incrementAndGet() }
                    url.endsWith(".js") -> """const r=JSON.parse('{"fragments":["energy"],"translations":{"en":{"hash":"${now.take(3)}1"},"de":{"hash":"${now.take(3)}2"}}}');"""
                    "/energy/en-" in url -> {
                        hold?.let { held.countDown(); it.await(15, TimeUnit.SECONDS) }
                        when (release) {
                            NONE -> null
                            JANUARY -> """{"ui":{"panel":{"energy":{"title":{"heat":"Heat"},"cards":{"energy_heat_graph_title":"Heat consumption"}}}}}"""
                            else -> "{}"
                        }
                    }
                    "/energy/de-" in url && now == JANUARY -> """{"ui":{"panel":{"energy":{"title":{"heat":"Wärme"},"cards":{"energy_heat_graph_title":"Wärmeverbrauch"}}}}}"""
                    else -> "{}"
                }?.toByteArray()
            }
        }

        override fun close() {
            hold?.countDown()
            HaFrontend.awaitIdle()
            HaFrontend.cacheDir = cache
            HaText.reset()
        }
    }

    private fun januaryServer(prefs: JSONObject) {
        gridEnergy()
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", "2027.1.0")
        server.energyPrefs = prefs
    }

    private fun energyViews() = listener.configs.filter { it.first == "energy" }.map { (_, config) -> config.views.map { it.path } }
    private fun decided() = energyViews().isNotEmpty() || listener.failedConfigs.isNotEmpty()

    /** The read at the reconnect failed, as Home Assistant was still starting: the panel asks for the words itself. */
    @Test fun aHomeWithHeatReadsJanuarysWordsAgainWhenTheReadAtTheReconnectFailed() = Words(DECEMBER).use { words ->
        gridEnergy()
        val c = connected()
        awaitCondition("December's words are in") { HaFrontend.appliedApp() == DECEMBER }
        words.release = NONE
        januaryServer(januaryWithHeat())
        val before = words.asked.get()
        server.dropConnection()
        server.awaitReconnect("back as 2027.1") { c.haVersion == "2027.1.0" && words.asked.get() > before }
        HaFrontend.awaitIdle()
        words.release = JANUARY
        c.fetchDashboard("energy")
        awaitCondition("a decision") { decided() }
        assertTrue(listener.failedConfigs.isEmpty())
        assertEquals("Heat", listener.configs.last { it.first == "energy" }.second.views.single { it.path == "heat" }.title)
    }

    /** Cold, with words that never come: Home Assistant's page, not the connecting screen, and Vitro's again at the next connection. */
    @Test fun aHomeWithHeatIsHandedOverForThisConnectionWhenJanuarysWordsCannotBeRead() = Words(NONE).use { words ->
        januaryServer(januaryWithHeat())
        val c = connected()
        c.fetchDashboard("energy")
        awaitCondition("a decision") { decided() }
        assertEquals(listOf("energy" to EnergyPanelRead.WORDS_UNREAD), listener.failedConfigs.toList())
        words.release = JANUARY
        c.fetchDashboard("energy")
        awaitCondition("the next try") { energyViews().isNotEmpty() }
        assertTrue("heat" in energyViews().last())
    }

    /** All the words are there and heat's isn't: another frontend than Vitro knows, whose page draws it. */
    @Test fun aWordHomeAssistantDoesNotHaveGivesItThePanelForGood() = Words(DECEMBER).use {
        januaryServer(januaryWithHeat())
        connected().fetchDashboard("energy")
        awaitCondition("a decision") { decided() }
        assertEquals(listOf("energy" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
    }

    /** What the last connection said is never drawn on the next one, whose settings may be others. */
    @Test fun aConnectionLostWhileTheWordsLoadDeliversNothingOfItsOwn() = Words(JANUARY).use { words ->
        val hold = java.util.concurrent.CountDownLatch(1)
        words.hold = hold
        januaryServer(januaryWithHeat())
        val c = connected()
        c.fetchDashboard("energy")
        assertTrue(words.held.await(10, TimeUnit.SECONDS))
        awaitCondition("the settings are in") { "frontend/get_system_data" in server.answered }
        c.roundTrip()
        assertFalse("it waits for the words", decided())
        server.energyPrefs = JSONObject("""{"devices":[],"fixed_costs":[],"sources":[{"resource":"heat","type":"meter","stat_energy_from":"sensor.heat"}]}""")
        // The next connection has nothing of its own yet as the words arrive.
        server.holdTypes += listOf("get_panels", "config/entity_registry/list_for_display", "energy/get_prefs")
        val panels = server.commands("get_panels").size
        server.dropConnection()
        server.awaitReconnect("the next connection") { server.commands("get_panels").size > panels }
        hold.countDown()
        assertTrue(HaFrontend.awaitIdle())
        c.roundTrip()
        assertFalse("the last connection's panel", decided())
        for (type in listOf("get_panels", "config/entity_registry/list_for_display", "energy/get_prefs")) server.release(type)
        awaitCondition("the next connection's panel") { decided() }
        assertTrue(listener.failedConfigs.isEmpty())
        assertEquals("only what this one said", listOf(listOf("heat")), energyViews().distinct())
    }

    /** The words on their way are of the language from before: the panel waits for the new one's, and isn't given up for lacking them. */
    @Test fun aLanguagePickedWhileTheWordsLoadIsWaitedFor() = Words(JANUARY).use { words ->
        val hold = java.util.concurrent.CountDownLatch(1)
        words.hold = hold
        januaryServer(januaryWithHeat())
        val c = connected(connect = userDataConnect(JSONObject(), null))
        c.fetchDashboard("energy")
        assertTrue(words.held.await(10, TimeUnit.SECONDS))
        awaitCondition("the settings are in") { "frontend/get_system_data" in server.answered }
        val language = server.commands("frontend/subscribe_user_data").first { it.optString("key") == "language" }
        server.pushEvent(language.getInt("id"), JSONObject().put("value", JSONObject().put("language", "de")))
        awaitCondition("German") { HaLocale.current.language == "de" }
        c.roundTrip()
        assertFalse("it waits for the words", decided())
        hold.countDown()
        awaitCondition("a decision") { decided() }
        assertTrue("given up: ${listener.failedConfigs}", listener.failedConfigs.isEmpty())
        assertEquals("Wärme", listener.configs.first { it.first == "energy" }.second.views.single { it.path == "heat" }.title)
    }

    /** None of its titles are new, but its device charts say things December had no words for. */
    @Test fun aHomeWithWaterDevicesWaitsForJanuarysWordsAndIsDrawnWithoutThem() {
        val water = JSONObject("""{"fixed_costs":[],"sources":[{"resource":"water","type":"meter","stat_energy_from":"sensor.water"}],
            "devices":[{"resource":"water","stat_consumption":"sensor.shower"}]}""")
        for (release in listOf(JANUARY, NONE)) Words(release).use { words ->
            listener.configs.clear()
            val hold = java.util.concurrent.CountDownLatch(1).takeIf { release == JANUARY }
            words.hold = hold
            januaryServer(water)
            val c = connected()
            val settings = server.answered.count { it == "frontend/get_system_data" }
            c.fetchDashboard("energy")
            if (hold != null) {
                assertTrue(words.held.await(10, TimeUnit.SECONDS))
                awaitCondition("the settings are in") { server.answered.count { it == "frontend/get_system_data" } > settings }
                c.roundTrip()
                assertFalse(decided())
                hold.countDown()
            }
            awaitCondition("drawn: $release") { decided() }
            assertTrue(listener.failedConfigs.isEmpty())
            assertEquals(listOf("water"), energyViews().last())
            c.close()
        }
    }

    private fun delayedEnergyWords(succeeds: Boolean) {
        gridEnergy()
        val release = java.util.concurrent.CountDownLatch(1)
        val pending = java.util.concurrent.CountDownLatch(1)
        val cache = HaFrontend.cacheDir
        HaFrontend.cacheDir = null
        HaFrontend.fetch = { url ->
            when {
                url.endsWith("/") -> "/frontend_latest/app.abc123.js"
                url.endsWith(".js") -> """const r=JSON.parse('{"fragments":["energy"],"translations":{"en":{"hash":"e1"}}}');"""
                url.endsWith("/energy/en-e1.json") -> {
                    pending.countDown()
                    release.await(15, TimeUnit.SECONDS)
                    if (succeeds) """{"ui":{"panel":{"energy":{"title":{"electricity":"Grid power"}}}}}""" else null
                }
                else -> """{"ui":{"panel":{"energy":{"title":{"electricity":""}}}}}"""
            }?.toByteArray()
        }
        try {
            val c = connected()
            assertTrue(pending.await(10, TimeUnit.SECONDS))
            // An explicit empty key also masks the English table provided only on the test classpath.
            HaText.install("en", mapOf("ui.panel.energy.title.electricity" to ""))
            c.fetchDashboard("energy")
            c.roundTrip()
            c.roundTrip()
            assertTrue(listener.failedConfigs.isEmpty())
            assertTrue(listener.configs.none { it.first == "energy" })
            release.countDown()
            awaitCondition("a decision after the fragment settles") {
                listener.configs.any { it.first == "energy" } || listener.failedConfigs.isNotEmpty()
            }
            if (succeeds) {
                assertTrue(listener.failedConfigs.isEmpty())
                assertEquals("Grid power", listener.configs.last().second.views.single().title)
            } else assertEquals("energy", listener.failedConfigs.single().first)
        } finally {
            release.countDown()
            HaFrontend.awaitIdle()
            HaFrontend.cacheDir = cache
            HaText.reset()
        }
    }

    @Test
    fun energyRechecksAccessAndNeverReusesPreferencesAfterARefusal() {
        gridEnergy()
        val c = connected()
        c.fetchDashboard("energy")
        awaitCondition("a single Electricity view") { listener.configs.any { it.first == "energy" } }
        assertEquals("electricity", listener.configs.last().second.views.single().path)
        assertTrue(server.commands("lovelace/config").none { it.opt("url_path") == "energy" })
        val grid = server.energyPrefs
        server.energyPrefs = null
        c.fetchDashboard("energy")
        awaitCondition("a refusal hands the whole panel to HA") { listener.failedConfigs.any { it.first == "energy" } }
        assertEquals(1, listener.configs.count { it.first == "energy" })
        val refused = listener.failedConfigs.size
        val previous = server.commands("energy/get_prefs").size
        server.energyPrefs = grid
        server.holdTypes += "energy/get_prefs"
        c.fetchDashboard("energy")
        awaitCondition("a fresh Energy read") { server.commands("energy/get_prefs").size > previous }
        server.otherPanels = emptyMap()
        server.pushPanelsUpdated()
        awaitCondition("the panel is no longer listed") { c.panels()?.components?.containsKey("energy") == false }
        server.release("energy/get_prefs")
        awaitCondition("access changed during the read") { listener.failedConfigs.size > refused }
        assertEquals(1, listener.configs.count { it.first == "energy" })
        val reads = server.commands("energy/get_prefs").size
        val failed = listener.failedConfigs.size
        c.fetchDashboard("energy")
        awaitCondition("only listed energy panels may open") { listener.failedConfigs.size > failed }
        assertEquals(reads, server.commands("energy/get_prefs").size)
    }

    @Test
    fun haMaintenancePanelRequiresTheListedMaintenanceComponent() {
        server.otherPanels = mapOf("maintenance" to "lovelace")
        val c = connected()
        c.fetchDashboard("maintenance")
        awaitCondition("the unlisted panel goes to HA") { listener.failedConfigs.any { it.first == "maintenance" } }
        assertEquals(listOf("maintenance" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertTrue(listener.configs.none { it.first == "maintenance" })
    }

    @Test
    fun haMaintenancePanelIncludesHealthyBatteriesAndResolvedProblems() {
        server.otherPanels = mapOf("maintenance" to "maintenance")
        server.initialEntities = JSONObject(
            """{"sensor.battery":{"s":"95","a":{"device_class":"battery"}},
                "binary_sensor.filter":{"s":"off","a":{"device_class":"problem"}},
                "sensor.voltage":{"s":"3","a":{"device_class":"voltage"}}}""",
        )
        server.entityRegistryDisplay = JSONObject(
            """{"entities":[{"ei":"sensor.battery","di":"fan"},{"ei":"binary_sensor.filter","di":"fan"}],"entity_categories":{}}""",
        )
        val c = connected()
        c.fetchDashboard("maintenance")
        awaitCondition("the Maintenance panel") { listener.configs.any { it.first == "maintenance" } }
        val view = listener.configs.last { it.first == "maintenance" }.second.views.single()
        assertTrue(view.subview)
        val tiles = view.sections.flatMap { it.cards }.filter { it.type == "tile" }.map { it.raw }
        assertEquals(listOf("sensor.battery", "binary_sensor.filter"), tiles.map { it.getString("entity") })
        assertEquals("device", tiles.first().getJSONObject("name").getString("type"))
        assertEquals("entity", tiles.last().getJSONArray("name").getJSONObject(1).getString("type"))
        assertTrue(server.commands("lovelace/config").none { it.optString("url_path") == "maintenance" })
    }

    @Test
    fun haMaintenanceRefreshesWhenHomeAssistantFinishesStarting() {
        server.otherPanels = mapOf("maintenance" to "maintenance")
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        server.initialEntities = JSONObject()
        connected(dashboardPath = "maintenance")
        fun tiles() = listener.configs.last().second.views.single().sections.flatMap { it.cards }
            .filter { it.type == "tile" }.map { it.raw.getString("entity") }
        assertTrue(tiles().isEmpty())
        // A battery discovered during startup is in HA's next get_states answer.
        server.initialEntities = JSONObject("""{"sensor.remote":{"s":"75","a":{"device_class":"battery"}}}""")
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("battery found on startup") { tiles() == listOf("sensor.remote") }
    }

    private fun openMaintenanceWithArea() {
        server.otherPanels = mapOf("maintenance" to "maintenance")
        server.initialEntities = JSONObject("""{"sensor.remote":{"s":"75","a":{"device_class":"battery"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"sensor.remote","ai":"lounge"}],"entity_categories":{}}""")
        connected(dashboardPath = "maintenance")
        assertEquals("Lounge" to null, maintenanceArea())
    }

    private fun maintenanceArea(): Pair<String, String?> {
        val heading = listener.configs.last().second.views.single().sections.flatMap { it.cards }
            .single { it.type == "heading" && it.raw.optString("heading_style") == "subtitle" }.raw
        return heading.getString("heading") to heading.optJSONObject("tap_action")?.optString("navigation_path")
    }

    @Test
    fun haMaintenanceRefreshesAnAreaRenamedInTheRegistry() {
        openMaintenanceWithArea()
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Living room"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("renamed area on the open page") { maintenanceArea().first == "Living room" }
    }

    @Test
    fun haMaintenanceRefreshesAreaLinksWhenHomeBecomesAvailable() {
        openMaintenanceWithArea()
        server.otherPanels = mapOf("maintenance" to "maintenance", "home" to "home")
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        awaitCondition("area heading now opens Home") { maintenanceArea().second == "/home/areas-lounge" }
    }

    @Test
    fun haClimatePanelNotListedForTheUserIsHaFrontendsToAnswer() {
        // HA lists the Lights panel here, not the Climate one: HA's frontend answers `/climate`.
        server.otherPanels = mapOf("light" to "light")
        val c = connected()
        c.fetchDashboard("climate")
        awaitCondition("handed to HA's frontend") { listener.failedConfigs.any { it.first == "climate" } }
        assertEquals(listOf("climate" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
        assertTrue(listener.configs.none { it.first == "climate" })
    }

    @Test
    fun theDefaultDashboardWithNoConfigGoesToHaHomePanelWhenHaHasNoLovelaceDashboard() {
        // `ha-panel-lovelace.ts`: no config and no dashboard called `lovelace` redirects to /home, HA's own panel.
        server.missingDashboards = setOf("lovelace")
        val c = connected(dashboardPath = "wall-test")
        c.fetchDashboard("lovelace")
        awaitCondition("sent to the Home panel") { listener.sentHome.isNotEmpty() }
        assertEquals(listOf<String?>("lovelace"), listener.sentHome.toList())
        assertTrue("no failure: Vitro draws the Home panel (#1855)", listener.failedConfigs.isEmpty())
        // With a `lovelace` dashboard, HA's frontend shows its default view, and so does Vitro.
        server.dashboards = org.json.JSONArray().put(JSONObject().put("url_path", "lovelace").put("title", "Overview"))
        c.fetchDashboard("lovelace")
        awaitCondition("the default config") { listener.configs.any { it.first == "lovelace" } }
        assertEquals("sections", listener.configs.last().second.views.single().type)
    }

    @Test
    fun anOriginalStatesDashboardIsGeneratedAndGeneratedAgainWhenARegistryChanges() {
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))
        server.entityRegistryDisplay = JSONObject().put("entities", org.json.JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = org.json.JSONArray()
        server.titleTranslations = JSONObject().put("component.light.title", "Light")
        val c = connected(dashboardPath = "wall-test")
        val first = listener.configs.last().second
        assertFalse(first.strategy)
        val cards = first.views.single().cards
        assertTrue("the lounge lamp in a generated card: $cards", cards.any { "light.lounge_lamp" in it.raw.toString() })
        assertTrue(server.commands("get_states").isNotEmpty())
        // The lamp moves to an area: HA's view is generated again, with an area card for it.
        server.entityRegistryDisplay = JSONObject().put("entity_categories", JSONObject())
            .put("entities", org.json.JSONArray().put(JSONObject().put("ei", "light.lounge_lamp").put("ai", "lounge")))
        val before = listener.configs.size
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("generated again") { listener.configs.size > before }
        val again = listener.configs.last().second.views.single().cards
        assertTrue("an area card titled Lounge: $again", again.any { it.raw.optString("title") == "Lounge" })

        // The page goes to HA's frontend (/history) and comes back from its cache: generated again, and kept up again.
        c.releaseDashboard()
        val asked = server.commands("lovelace/config").size
        val shown = listener.configs.size
        c.claimDashboard("wall-test")
        awaitCondition("fetched and generated again") { server.commands("lovelace/config").size > asked && listener.configs.size > shown }
        server.entityRegistryDisplay = JSONObject().put("entity_categories", JSONObject()).put("entities", org.json.JSONArray())
        val beforeMove = listener.configs.size
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("still generated on a registry change") { listener.configs.size > beforeMove }
        assertFalse(listener.configs.last().second.views.single().cards.any { it.raw.optString("title") == "Lounge" })
    }

    /**
     * HA's Home panel (`/home`) has no Lovelace config: its dashboard is its `home` strategy's, generated from the area
     * registry, Home Assistant's state and the panel's system data, and generated again when `ha-panel-home` does it.
     */
    @Test
    fun theHomePanelIsGeneratedFromItsStrategyAndGeneratedAgainAsHAsPanelDoes() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge"}]""")
        server.systemData["home"] = JSONObject().put("favorite_entities", org.json.JSONArray().put("light.lounge_lamp"))
        val c = connected(dashboardPath = "home")
        assertTrue("no Lovelace config asked for: ${server.commands("lovelace/config")}",
            server.commands("lovelace/config").none { it.optString("url_path") == "home" })
        fun paths() = listener.configs.last().second.views.map { it.path }
        /** The overview as Vitro generated it ([HomeOverviewRead]): its config's text. */
        fun overview() = listener.configs.last().second.views.first().raw.toString()
        // Home Assistant is starting: the starting card, alone.
        assertEquals("home", listener.configs.last().first)
        assertEquals("starting", listener.configs.last().second.views.single().sections.single().cards.single().type)

        // It has started (HA fires `core_config_updated`): the panel's views, each a view strategy of its own.
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("generated again once started") { paths() == listOf("overview", "areas-lounge", "media-players", "other-devices") }
        val views = listener.configs.last().second.views
        assertFalse("the overview generated: ${views.first().raw}", views.first().strategy)
        assertEquals("overview", views.first().path)
        assertEquals("every view generated", emptyList<String?>(), views.filter { it.strategy }.map { it.path })
        assertTrue("the home system data's favorite, pinned: ${overview()}", "\"entity\":\"light.lounge_lamp\"" in overview())

        // A registry change that leaves the views as they are: generated, and nothing delivered.
        val delivered = listener.configs.size
        val asked = server.commands("frontend/get_system_data").size
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("generated again") { server.commands("frontend/get_system_data").size > asked }
        Thread.sleep(300)
        assertEquals("the same dashboard isn't delivered again", delivered, listener.configs.size)

        // An area added: its subview.
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge"}, {"area_id": "kitchen", "name": "Kitchen"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("the kitchen's subview") { "areas-kitchen" in paths() }

        // A read Home Assistant refuses is no data: the area list it gave last, and its config, stay.
        server.failAreaRegistry = true
        server.failGetConfig = true
        val beforeFailures = listener.configs.size
        val configAsked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("asked again") { server.commands("get_config").size > configAsked }
        // A generation while the area list fails (the security system data's change starts one): the last list it gave.
        val areasAsked = server.commands("config/area_registry/list").size
        server.pushEvent(server.systemDataFeed("security")!!, JSONObject().put("value", JSONObject().put("alert_entities", org.json.JSONArray())))
        awaitCondition("generated while failing") { server.commands("config/area_registry/list").size > areasAsked }
        Thread.sleep(300)
        assertEquals("nothing generated from an error", beforeFailures, listener.configs.size)
        assertEquals("RUNNING", c.haConfig.optString("state"))
        assertTrue(listener.failedConfigs.isEmpty())
        server.failAreaRegistry = false
        server.failGetConfig = false

        // The security system data changes (its subscription's event): the overview's alert entities.
        val alerts = org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.front_door").put("severity", "alert"))
        server.systemData["security"] = JSONObject().put("alert_entities", alerts)
        server.pushEvent(server.systemDataFeed("security")!!, JSONObject().put("value", server.systemData["security"]))
        awaitCondition("the alerts summary for it") { "\"summary\":\"alerts\"" in overview() && "binary_sensor.front_door" in overview() }

        // The page leaves for HA's frontend: the panel's subscriptions end with it.
        val ends = { server.commands("unsubscribe_events").map { it.optInt("subscription") }.toSet() }
        c.releaseDashboard()
        awaitCondition("unsubscribed") { server.systemDataFeed("security")!! in ends() }
        assertFalse("the connection's own config feed stays", server.eventSubscriptionId("core_config_updated")!! in ends())
    }

    /** The client's [GeneratedDashboards] (its metadata's), for a test's hook. */
    private fun generatedOf(c: HaDashboardClient): dev.glassworks.engine.vitro.data.GeneratedDashboards {
        val metadata = HaDashboardClient::class.java.getDeclaredField("metadata").apply { isAccessible = true }.get(c)
        return metadata.javaClass.getDeclaredField("generated").apply { isAccessible = true }.get(metadata) as dev.glassworks.engine.vitro.data.GeneratedDashboards
    }

    /**
     * The Home panel's answer (on the transport's timer) checked that the page still asks for it, then the page asked
     * for another generated dashboard before the answer started its generation: the newer one's generation is the one
     * that stays (it's generated again on a registry change), not cancelled by the older answer arriving late.
     */
    @Test
    fun anOlderHomeAnswerNeverEndsTheNextDashboardsGeneration() {
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))
        server.entityRegistryDisplay = JSONObject().put("entities", org.json.JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = org.json.JSONArray()
        val c = connected(dashboardPath = "wall-test")
        val gen = generatedOf(c)
        val starts = java.util.concurrent.atomic.AtomicInteger()
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        gen.beforeStart = {
            if (starts.getAndIncrement() == 0) {
                entered.countDown()
                resume.await(10, TimeUnit.SECONDS)
            }
        }
        try {
            c.fetchDashboard("home")
            assertTrue("the Home answer reached its start", entered.await(10, TimeUnit.SECONDS))
            val shown = listener.configs.count { it.first == "wall-test" }
            c.fetchDashboard("wall-test")
            awaitCondition("the other dashboard generated") { listener.configs.count { it.first == "wall-test" } > shown }
        } finally {
            resume.countDown()
        }
        Thread.sleep(300)
        // Still generated: a registry change generates it again.
        val before = listener.configs.count { it.first == "wall-test" }
        server.entityRegistryDisplay = JSONObject().put("entity_categories", JSONObject())
            .put("entities", org.json.JSONArray().put(JSONObject().put("ei", "light.lounge_lamp").put("ai", "lounge")))
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("generated again") { listener.configs.count { it.first == "wall-test" } > before }
        assertTrue("never the Home panel's", listener.configs.none { it.first == "home" })
    }

    /** The same with a saved dashboard the page still has: it's shown again without a fetch, and nothing may be generated behind it. */
    @Test
    fun aHomeAnswerAfterASavedDashboardIsBackGeneratesNothing() {
        val c = connected(dashboardPath = "wall-test")
        awaitCondition("the saved dashboard") { listener.configs.any { it.first == "wall-test" } }
        val gen = generatedOf(c)
        val metadata = HaDashboardClient::class.java.getDeclaredField("metadata").apply { isAccessible = true }.get(c)!!
        // Counted down once the start has returned.
        val handoffs = metadata.javaClass.getDeclaredField("handoffs").apply { isAccessible = true }
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        gen.beforeStart = { entered.countDown(); resume.await(10, TimeUnit.SECONDS) }
        try {
            c.fetchDashboard("home")
            assertTrue("the Home answer reached its start", entered.await(10, TimeUnit.SECONDS))
            assertEquals("its start is running", 1, handoffs.getInt(metadata))
            c.claimDashboard("wall-test")
        } finally {
            resume.countDown()
        }
        awaitCondition("the start has returned") { handoffs.getInt(metadata) == 0 }
        val live = gen.javaClass.getDeclaredField("liveRun").apply { isAccessible = true }
        assertNull("no dashboard is generated", live.get(gen))
        gen.beforeStart = null
        c.claimDashboard("home")
        awaitCondition("back on Home, it's asked for again and comes") { listener.configs.any { it.first == "home" } }
    }

    /**
     * On the Home panel's starting card, the page asks for another dashboard and comes back from its cache before that
     * answers. Home Assistant started meanwhile (`core_config_updated`): the Home panel's running dashboard, made while
     * the page was away, comes once it's back, not the starting card forever.
     */
    @Test
    fun theHomePanelClaimedAgainFromTheCacheGetsWhatWasGeneratedWhileThePageWasAway() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        val c = connected(dashboardPath = "home")
        assertEquals("starting", listener.configs.last().second.views.single().sections.single().cards.single().type)
        server.holdTypes += "lovelace/config"
        val asked = server.commands("lovelace/config").size
        c.fetchDashboard("wall-test")
        awaitCondition("the other dashboard asked for") { server.commands("lovelace/config").size > asked }
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        val generated = server.commands("frontend/get_system_data").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("generated while away") { server.commands("frontend/get_system_data").size > generated }
        Thread.sleep(300)
        assertEquals("not delivered while away", "starting", listener.configs.last { it.first == "home" }.second.views.single().sections.single().cards.single().type)
        c.claimDashboard("home")
        awaitCondition("the running panel's views once back") {
            listener.configs.last().let { (path, cfg) -> path == "home" && cfg.views.firstOrNull()?.path == "overview" }
        }
    }

    /**
     * HA generates the overview again when an alert entity's severity changes (`shouldRegenerate`), not only on a
     * registry change: a smoke sensor whose state comes after the overview was made (Home Assistant restarting) brings
     * its red alerts summary.
     */
    @Test
    fun theHomeOverviewFollowsItsAlertEntitiesSeverities() {
        server.systemData["security"] = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        val c = connected(dashboardPath = "home")
        fun overview() = listener.configs.last().second.views.first().raw.toString()
        awaitCondition("the overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        assertFalse("no state yet: a warning, no alerts summary: ${overview()}", "\"summary\":\"alerts\"" in overview())
        // Followed: one subscription for the alert entities. It's queued as the overview is delivered, so it may reach
        // the server a moment after.
        fun smokeSub() = server.commands("subscribe_entities").lastOrNull { m ->
            m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } == listOf("binary_sensor.smoke")
        }
        awaitCondition("the alert entities followed") { smokeSub() != null }
        val sub = smokeSub()
        // A state that leaves its severity as it was (a door sensor's: a warning, as with none): not generated again.
        val asked = server.commands("get_states").size
        server.pushEvent(sub!!.getInt("id"), JSONObject().put("a", JSONObject().put("binary_sensor.smoke",
            JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "door")))))
        Thread.sleep(400)
        assertEquals("the same severity: nothing generated", asked, server.commands("get_states").size)
        // It becomes a smoke detector: an alert. No registry event.
        server.initialEntities.put("binary_sensor.smoke", JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "smoke")))
        server.pushEvent(sub.getInt("id"), JSONObject().put("c", JSONObject().put("binary_sensor.smoke",
            JSONObject().put("+", JSONObject().put("a", JSONObject().put("device_class", "smoke"))))))
        awaitCondition("the alerts summary") { "\"summary\":\"alerts\"" in overview() }
        // Another dashboard: the alert entities aren't followed any more.
        c.fetchDashboard("wall-test")
        awaitCondition("unsubscribed") { server.commands("unsubscribe_events").any { it.optInt("subscription") == sub.getInt("id") } }
    }

    /**
     * A Home generation that ends after the page left for another dashboard follows no alert entity: its subscription
     * would outlive it, and its changes would start the other dashboard's generation again and again.
     */
    @Test
    fun aHomeGenerationEndingAfterThePageLeftFollowsNoAlerts() {
        server.systemData["security"] = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        val c = connected(dashboardPath = "wall-test")
        server.holdTypes += "get_states"
        val asked = server.commands("get_states").size
        c.fetchDashboard("home")
        awaitCondition("the overview's states asked for") { server.commands("get_states").size > asked }
        val shown = listener.configs.count { it.first == "wall-test" }
        c.fetchDashboard("wall-test")
        awaitCondition("back on the other dashboard") { listener.configs.count { it.first == "wall-test" } > shown }
        server.release("get_states")
        Thread.sleep(500)
        fun smokeSubs() = server.commands("subscribe_entities").filter { m ->
            m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).any { a.getString(it) == "binary_sensor.smoke" } } == true
        }
        val ended = server.commands("unsubscribe_events").map { it.optInt("subscription") }.toSet()
        assertTrue("no alert subscription left: ${smokeSubs()} ended $ended", smokeSubs().all { it.getInt("id") in ended })
        val configs = listener.configs.size
        smokeSubs().forEach { server.pushEvent(it.getInt("id"), JSONObject().put("a", JSONObject().put("binary_sensor.smoke",
            JSONObject().put("s", "on").put("a", JSONObject().put("device_class", "smoke"))))) }
        Thread.sleep(400)
        assertEquals("the other dashboard isn't generated again", configs, listener.configs.size)
        assertTrue(listener.configs.none { it.first == "home" })
    }

    /**
     * A generation that follows the same alert entities as the last one checks its severities against the states it
     * already follows, which are newer than its own read: a smoke sensor its `get_states` still had, gone by the time it
     * finished (the removal came while it was being made, and changed nothing against the last generation's), doesn't
     * keep its alerts summary. HA's `shouldRegenerate` compares one `hass.states` against the next, so it never shows one.
     */
    @Test
    fun aGenerationFollowingTheSameAlertsIsCheckedAgainstTheStatesFollowedSinceItsRead() {
        server.systemData["security"] = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        val without = JSONObject(server.initialEntities.toString())
        val c = connected(dashboardPath = "home")
        fun overview() = listener.configs.last().second.views.first().raw.toString()
        awaitCondition("the overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        awaitCondition("the alert entities followed") { server.commands("subscribe_entities").any { m ->
            m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } == listOf("binary_sensor.smoke")
        } }
        Thread.sleep(300)
        assertFalse("no smoke sensor yet: ${overview()}", "\"summary\":\"alerts\"" in overview())
        // A registry change generates the overview again; its `get_states` answer still has the smoke sensor.
        server.holdTypes += "get_states"
        val asked = server.commands("get_states").size
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("the overview's states asked for") { server.commands("get_states").size > asked }
        server.initialEntities = JSONObject(without.toString())
            .put("binary_sensor.smoke", JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "smoke")))
        server.release("get_states")
        // Gone again: the alert subscription never saw it, so its states (none) are the newer ones.
        server.initialEntities = without
        awaitCondition("generated again from the states followed") { server.commands("get_states").size > asked + 1 }
        awaitCondition("no alerts summary for the smoke sensor that went: ${overview()}") { "\"summary\":\"alerts\"" !in overview() }
        c.releaseDashboard()
    }

    /**
     * The `security` system data's event that brings what the panel already has (its subscription's first event, the
     * value just read) changes nothing: HA's `ha-panel-home` skips it (`deepEqual(config, this._securityConfig)`), so
     * the overview isn't generated again. One that brings another value is.
     */
    @Test
    fun theSecuritySystemDataBringingWhatThePanelHasGeneratesNothing() {
        val alerts = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke").put("severity", "alert")))
        server.systemData["security"] = alerts
        connected(dashboardPath = "home")
        awaitCondition("the overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        val sub = server.systemDataFeed("security")!!
        Thread.sleep(500)
        val asked = server.commands("frontend/get_system_data").size
        // The same value, its keys in another order: no change.
        server.pushEvent(sub, JSONObject().put("value", JSONObject().put("alert_entities",
            org.json.JSONArray().put(JSONObject().put("severity", "alert").put("entity", "binary_sensor.smoke")))))
        Thread.sleep(400)
        assertEquals("the same security data: nothing generated", asked, server.commands("frontend/get_system_data").size)
        // Another value: generated again.
        server.pushEvent(sub, JSONObject().put("value", JSONObject().put("alert_entities", org.json.JSONArray())))
        awaitCondition("generated for the new value") { server.commands("frontend/get_system_data").size > asked }
    }

    /**
     * Home Assistant's config and panels answered again as they were (`core_config_updated`, `panels_updated` that
     * changed nothing) generate nothing: HA's `ha-panel-home` generates again when a registry it depends on, `hass.panels`
     * among them, is another one, or when Home Assistant starts (`config.state`), not on the same answer. A config that
     * changed is generated again.
     */
    @Test
    fun theHomePanelAnsweredTheSameConfigAndPanelsGeneratesNothing() {
        connected(dashboardPath = "home")
        awaitCondition("the overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        Thread.sleep(500)
        val asked = server.commands("frontend/get_system_data").size
        val panelsAsked = server.commands("get_panels").size
        val configAsked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("asked again") { server.commands("get_panels").size > panelsAsked && server.commands("get_config").size > configAsked }
        Thread.sleep(400)
        assertEquals("the same config and panels: nothing generated", asked, server.commands("frontend/get_system_data").size)
        // The config changes: generated again.
        server.haConfig = JSONObject(server.haConfig.toString()).put("location_name", "Elsewhere")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("generated for the new config") { server.commands("frontend/get_system_data").size > asked }
    }

    /** Home asks for what depends on the config only once its first reads are in, by the config it then has. */
    @Test
    fun aConfigThatComesDuringHomesFirstReadIsInThatHome() {
        homeWithEnergy()
        server.haConfig.put("version", "2026.12.2")
        server.holdTypes += setOf("get_config", "frontend/get_system_data")
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("Home reading") { server.commands("frontend/get_system_data").size >= 2 && server.commands("get_config").isNotEmpty() }
        assertTrue(server.commands("energy/get_prefs").isEmpty() && server.commands("usage_prediction/common_control").isEmpty())
        server.release("get_config")
        c.roundTrip()
        server.release("frontend/get_system_data")
        awaitCondition("Home with the grid") { listener.configs.lastOrNull()?.second?.source?.contains("/energy?") == true }
        c.roundTrip()
        assertEquals(listOf(1, 1, 1, 2), listOf("energy/get_prefs", "usage_prediction/common_control", "get_states", "frontend/get_system_data").map { server.commands(it).size })
    }

    /** Later than that, while the overview is being made: Home is made again with the new config. */
    @Test
    fun aConfigThatComesWhileHomesOverviewIsMadeStartsAnother() {
        homeWithEnergy()
        val whole = server.haConfig
        server.haConfig = JSONObject(whole.toString()).put("components", JSONArray().put("usage_prediction"))
        server.holdTypes += "usage_prediction/common_control"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("the overview being made") { server.commands("usage_prediction/common_control").isNotEmpty() }
        server.haConfig = whole
        val asked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("the config with energy") { server.commands("get_config").size > asked }
        c.roundTrip()
        assertTrue(server.commands("energy/get_prefs").isEmpty())
        server.release("usage_prediction/common_control")
        awaitCondition("Home with the grid") { listener.configs.lastOrNull()?.second?.source?.contains("/energy?") == true }
    }

    private fun homeWithEnergy() {
        server.haConfig.put("state", "RUNNING").put("components", JSONArray().put("energy").put("usage_prediction"))
        server.otherPanels = mapOf("home" to "home", "energy" to "energy")
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid"}]}""")
    }

    @Test fun aLateEnergyAnswerCannotOvertakeHomeOnTheTimer() = homeDeliveryOrder(regenerate = false)

    @Test fun aNewGenerationCannotOvertakeHomeOnTheTimer() = homeDeliveryOrder(regenerate = true)

    @Test fun aTimerFromTheOldConnectionCannotDeliverAfterDisconnect() = homeDeliveryOrder(regenerate = false, disconnect = true)

    private fun homeDeliveryOrder(regenerate: Boolean, disconnect: Boolean = false) {
        homeWithEnergy()
        server.holdTypes += "energy/get_prefs"
        server.holdTypes += "usage_prediction/common_control"
        val clock = ManualClock()
        val c = newClient(clock = clock)
        val gen = generatedOf(c)
        val entered = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        var timerThread: Thread? = null
        fun readerPastReply(): Thread {
            val seen = java.util.concurrent.CompletableFuture<Thread>()
            transportOf(c).request(JSONObject().put("type", "get_config")) { seen.complete(Thread.currentThread()) }
            return seen.get(10, TimeUnit.SECONDS)
        }
        gen.beforeHomeDelivery = {
            gen.beforeHomeDelivery = null
            timerThread = Thread.currentThread()
            entered.countDown()
            resume.await(15, TimeUnit.SECONDS)
        }
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("overview waiting for predictions", tick = { clock.advance(0) }) {
            server.commands("usage_prediction/common_control").isNotEmpty()
        }
        server.release("usage_prediction/common_control")
        readerPastReply()
        val timer = Thread { clock.advance(200) }
        timer.start()
        try {
            assertTrue("timer reached delivery", entered.await(10, TimeUnit.SECONDS))
            if (disconnect) {
                server.refuseConnections = true
                server.dropConnection()
                awaitCondition("disconnected during delivery") { c.connection == null }
                return
            }
            server.release("energy/get_prefs")
            if (regenerate) {
                server.holdTypes += "usage_prediction/common_control"
                val security = JSONObject().put("alert_entities", JSONArray())
                server.systemData["security"] = security
                server.pushEvent(server.systemDataFeed("security")!!, JSONObject().put("value", security))
                awaitCondition("second generation") { server.commands("usage_prediction/common_control").size == 2 }
                server.release("usage_prediction/common_control")
            }
            // A reply on the socket after the energy or prediction reply proves that the reader got past it.
            assertTrue(timerThread !== readerPastReply())
            assertTrue("nothing overtook the timer", listener.configs.isEmpty())
        } finally {
            resume.countDown()
            timer.join(10_000)
            if (disconnect) assertTrue("old timer discarded", listener.configs.isEmpty())
        }
        awaitCondition("Home including energy") { listener.configs.size == 2 }
        assertFalse(listener.configs.first().second.source!!.contains("/energy?"))
        assertTrue(listener.configs.last().second.source!!.contains("/energy?"))
    }

    @Test fun anAreaAddedAfterTheEarlyReadsIsInTheNextHome() {
        homeWithEnergy()
        server.holdTypes += "frontend/get_system_data"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("early reads answered") {
            "get_states" in server.answered && server.answered.count { it == "config/floor_registry/list" } >= 2
        }
        val before = server.commands("config/area_registry/list").size
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge"},{"area_id":"studio","name":"Studio"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated").put("data", JSONObject()))
        awaitCondition("registry refreshed while Home options are held") { server.commands("config/area_registry/list").size > before }
        server.release("frontend/get_system_data")
        awaitCondition("Home regenerated with Studio") {
            server.commands("get_states").size >= 2 && listener.configs.lastOrNull()?.second?.views?.any { it.path == "areas-studio" } == true
        }
    }

    @Test fun homeStartsIndependentReadsBeforeItsOptionsArrive() {
        homeWithEnergy()
        server.holdTypes += "frontend/get_system_data"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("both system data requests and all independent overview reads") {
            server.commands("frontend/get_system_data").size >= 2 && server.commands("get_states").isNotEmpty() &&
                server.commands("config/floor_registry/list").size >= 2 && server.commands("energy/get_prefs").isNotEmpty()
        }
        assertTrue(listener.configs.isEmpty())
        assertTrue(server.commands("usage_prediction/common_control").isEmpty())
        server.release("frontend/get_system_data")
        awaitCondition("overview including the grid") { listener.configs.firstOrNull()?.second?.source?.contains("/energy?") == true }
        assertEquals("registry feed plus one ordered overview list", 2, server.commands("config/floor_registry/list").size)
        for (cmd in listOf("get_states", "energy/get_prefs", "usage_prediction/common_control")) {
            assertEquals(cmd, 1, server.commands(cmd).size)
        }
        assertEquals(1, listener.configs.size)
    }

    @Test fun slowEnergyCannotBlockHomeAndItsLateAnswerAddsTheSummaryWithoutAnotherRead() {
        homeWithEnergy()
        server.systemData["home"] = JSONObject().put("hide_suggested_entities", true)
        server.holdTypes += "energy/get_prefs"
        connected(dashboardPath = "home")
        val first = listener.configs.single().second
        assertFalse(first.source!!.contains("/energy?"))
        assertTrue(server.commands("usage_prediction/common_control").isEmpty())
        server.release("energy/get_prefs")
        awaitCondition("grid summary on the later config") { listener.configs.last().second.source!!.contains("/energy?") }
        assertEquals(2, listener.configs.size)
        assertFalse(first.views.first().raw.toString().contains("/energy?"))
        assertEquals(1, server.commands("get_states").size)
        assertEquals(1, server.commands("energy/get_prefs").size)
    }

    @Test fun homeGivesEnergyOneRegenerationWindowAndIgnoresALateAnswerAfterLeaving() {
        homeWithEnergy()
        val clock = ManualClock()
        server.holdTypes += "energy/get_prefs"
        val c = newClient(clock = clock)
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("Home strategy ready to run", tick = { clock.advance(0) }) {
            "usage_prediction/common_control" in server.answered && clock.hasTaskDueIn(200L)
        }
        clock.advance(199L)
        assertTrue(listener.configs.isEmpty())
        clock.advance(1L)
        awaitCondition("Home without the slow answer") { listener.configs.size == 1 }
        c.fetchDashboard("wall-test")
        awaitCondition("other dashboard") { listener.configs.last().first == "wall-test" }
        server.release("energy/get_prefs")
        server.energyPrefs = JSONObject().put("energy_sources", JSONArray())
        c.fetchDashboard("home")
        awaitCondition("Home with fresh preferences", tick = { clock.advance(0) }) {
            listener.configs.last().first == "home"
        }
        assertFalse(listener.configs.last().second.source!!.contains("/energy?"))
        assertEquals(listOf("home", "wall-test", "home"), listener.configs.map { it.first })
        assertEquals(2, server.commands("energy/get_prefs").size)
    }

    @Test fun eachHomeGenerationConsumesItsOwnPreload() {
        homeWithEnergy()
        connected(dashboardPath = "home")
        assertTrue(listener.configs.single().second.source!!.contains("/energy?"))
        server.energyPrefs = JSONObject().put("energy_sources", JSONArray())
        server.haConfig = JSONObject(server.haConfig.toString()).put("location_name", "Elsewhere")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("regenerated without the grid") { !listener.configs.last().second.source!!.contains("/energy?") }
        assertEquals(2, server.commands("energy/get_prefs").size)
        assertEquals(2, listener.configs.size)
    }

    @Test fun refusedEnergyIsOptionalAndTheNextConnectionReadsItAgain() {
        homeWithEnergy()
        val prefs = server.energyPrefs
        server.energyPrefs = null
        connected(dashboardPath = "home")
        assertFalse(listener.configs.single().second.source!!.contains("/energy?"))
        server.energyPrefs = prefs
        server.dropConnection()
        awaitConnection(2, "grid summary from the new connection") { listener.configs.last().second.source!!.contains("/energy?") }
        assertEquals(2, server.commands("energy/get_prefs").size)
        assertEquals(2, server.commands("get_states").size)
    }

    @Test fun startingAndRecoveryHomeAskForNoOverviewInputs() {
        homeWithEnergy()
        server.haConfig.put("state", "NOT_RUNNING")
        connected(dashboardPath = "home")
        server.haConfig.put("state", "RUNNING").put("recovery_mode", true)
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("recovery") { listener.configs.last().second.source!!.contains("recovery-mode") }
        assertEquals("only the registry feed", 1, server.commands("config/floor_registry/list").size)
        for (cmd in listOf("get_states", "energy/get_prefs", "usage_prediction/common_control")) {
            assertTrue(cmd, server.commands(cmd).isEmpty())
        }
    }

    /**
     * The Home panel opening on a connection is generated once, as HA's `ha-panel-home` generates once from `_setup`
     * (after `_loadConfig`): the connection's first config and panels, the registry feed's first answer and the
     * `security` subscription's first event, which bring nothing new, don't each start one more.
     */
    @Test
    fun theHomePanelOpeningIsGeneratedOnce() {
        server.systemData["security"] = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        connected(dashboardPath = "home")
        awaitCondition("the overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        Thread.sleep(600)
        assertEquals("one generation: its home and security system data read once", 2, server.commands("frontend/get_system_data").size)
        assertEquals("its states read once", 1, server.commands("get_states").size)
    }

    /**
     * Home Assistant's config answered while the Home panel waits for its registries (before its first read) starts no
     * generation of its own: the one the registries start reads the config as it is then. HA's panel generates once.
     */
    @Test
    fun aConfigBeforeTheHomePanelsFirstReadStartsNoGenerationOfItsOwn() {
        server.holdTypes += "config/entity_registry/list_for_display"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("the Home panel started") { server.systemDataFeed("security") != null }
        assertEquals(1, server.commands(entityList).size)
        val configAsked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("the config asked again") { server.commands("get_config").size > configAsked }
        Thread.sleep(300)
        server.release("config/entity_registry/list_for_display")
        awaitCondition("the overview generated") {
            listener.configs.lastOrNull()?.let { (path, cfg) -> path == "home" && cfg.views.firstOrNull()?.strategy == false } == true
        }
        assertEquals("display and Home shared the entity list", 1, server.commands(entityList).size)
        Thread.sleep(600)
        assertEquals("one generation: its home and security system data read once", 2, server.commands("frontend/get_system_data").size)
    }

    /** A connection that drops while the overview is read sends nothing: the overview is made once it's back, never kept a strategy. */
    @Test
    fun aDroppedConnectionWhileTheOverviewIsReadDeliversNothingThenTheOverview() {
        server.holdTypes += "get_states"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("the overview's states asked for") { server.commands("get_states").isNotEmpty() }
        server.holdTypes -= "get_states"
        server.dropConnection()
        awaitCondition("the overview after the reconnect") {
            listener.configs.lastOrNull()?.let { (path, cfg) -> path == "home" && cfg.views.firstOrNull()?.strategy == false } == true
        }
        assertTrue("never the overview kept a strategy: ${listener.configs.map { it.first to it.second.views.firstOrNull()?.strategy }}",
            listener.configs.none { (path, cfg) -> path == "home" && cfg.views.firstOrNull()?.path == "overview" && cfg.views.first().strategy })
    }


    @Test
    fun homeOtherDevicesShowsOnlyUnassignedDevicesAndRefreshesAfterAssignment() {
        server.otherPanels = mapOf("home" to "home")
        server.currentUser = wallUser
        server.initialEntities = JSONObject("""{"sensor.temperature":{"s":"23","a":{"friendly_name":"Desk Temperature"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"sensor.temperature","di":"desk","en":"Temperature","pl":"demo"}],"entity_categories":{}}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","name":"Desk"}]""")
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"den","name":"Den"}]""")
        connected(dashboardPath = "home")
        fun devices() = listener.configs.last().second.views.single { it.path == "other-devices" }
        assertFalse("a member gets HA's device list", devices().strategy)
        val cards = devices().sections.single().cards
        assertEquals(listOf("heading", "entities"), cards.map { it.type })
        assertEquals("Desk", cards.first().raw.getString("heading"))
        assertEquals("none", cards.first().raw.getJSONObject("tap_action").getString("action"))
        assertEquals(0, cards.first().raw.getJSONArray("badges").length())
        assertEquals("sensor.temperature", cards.last().raw.getJSONArray("entities").getJSONObject(0).getString("entity"))
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","area_id":"den"}]""")
        server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
        awaitCondition("all devices assigned") { devices().type == "panel" }
        assertEquals("empty-state", devices().cards.single().type)
    }

    @Test
    fun homeOtherDevicesGivesAnAdminTheDevicesPageAndAssignArea() {
        server.otherPanels = mapOf("home" to "home")
        server.initialEntities = JSONObject("""{"sensor.temperature":{"s":"23","a":{}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"sensor.temperature","di":"desk"}],"entity_categories":{}}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","name":"Desk"}]""")
        connected(dashboardPath = "home")
        fun view() = listener.configs.last().second.views.single { it.path == "other-devices" }
        assertFalse(view().strategy)
        assertNull("drawn natively", dev.glassworks.engine.vitro.compat.WebFallback.viewReason(view()))
        val heading = view().sections.single().cards.first().raw
        assertEquals("/config/devices/device/desk", heading.getJSONObject("tap_action").getString("navigation_path"))
        val badge = heading.getJSONArray("badges").getJSONObject(0)
        assertEquals("Assign area", badge.getString("text"))
        assertEquals("desk", dev.glassworks.engine.vitro.model.ActionConfig.parse(badge.getJSONObject("tap_action")).homePanelDevice)
        assertEquals(1, server.commands("get_states").size)
    }

    @Test
    fun homeMediaPlayersFollowRegistryMovesAndResolveAreaLinksFromTheSubview() {
        server.initialEntities = JSONObject("""{"media_player.radio":{"s":"idle","a":{"friendly_name":"Radio"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"media_player.radio","di":"radio"}],"entity_categories":{}}""")
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"den","name":"Den"}]""")
        connected(dashboardPath = "home")
        fun players() = listener.configs.last().second.views.single { it.path == "media-players" }
        fun cards() = players().sections.flatMap { it.cards }
        assertFalse("the media players strategy was expanded", players().strategy)
        assertTrue(players().subview)
        assertEquals(listOf("heading", "media-control"), cards().map { it.type })
        assertEquals("media_player.radio", cards().last().raw.getString("entity"))
        server.deviceRegistry = org.json.JSONArray("""[{"id":"radio","area_id":"den"}]""")
        server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
        awaitCondition("the device's new area") { cards().any { it.raw.optString("heading") == "Den" } }
        assertEquals("/home/areas-den", cards()[1].raw.getJSONObject("tap_action").getString("navigation_path"))
    }

    @Test fun aLateUserReplyCannotReinstateAnAdministrator() {
        server.holdCurrentUser = true
        val c = started("home")
        awaitCondition("initial user read") { server.lastId("auth/current_user") != null }
        val oldId = server.lastId("auth/current_user")!!
        val admin = server.currentUser!!
        server.currentUser = wallUser
        server.holdCurrentUser = false
        server.dropConnection()
        awaitConnection(2, "member confirmed") { c.accessKnown() }
        server.sockets.last().push(JSONObject().put("id", oldId).put("type", "result").put("success", true).put("result", admin))
        c.roundTrip()
        assertFalse(c.currentUser.getBoolean("is_admin"))
        assertFalse(c.mayOpen("not-in-panels"))
        assertEquals(1, listener.users.size)
    }

    @Test fun aClosedClientCannotKeepItsUser() {
        val c = connected()
        assertTrue(c.currentUser.getBoolean("is_admin"))
        c.close()
        assertEquals(0, c.currentUser.length())
        assertNull(c.knownUserId)
        assertFalse(c.accessKnown())
    }

    @Test fun originalStatesDoesNotDeliverAMemberViewBeforeTheRoleAnswersOnReconnect() {
        server.initialEntities = JSONObject()
        server.entityRegistryDisplay = JSONObject().put("entities", JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = JSONArray()
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))
        val c = started("wall-test")
        awaitCondition("initial admin original-states") { listener.configs.size == 1 }
        c.roundTrip()
        assertEquals(1, listener.configs.single().second.views.single().cards.single().raw.getJSONArray("buttons").length())
        val beforeEntities = server.answered.count { it == "config/entity_registry/list_for_display" }
        val beforeDevices = server.answered.count { it == "config/device_registry/list" }
        val beforeAreas = server.answered.count { it == "config/area_registry/list" }
        val beforeStates = server.commands("get_states").size
        server.holdTypes += "auth/current_user"
        server.dropConnection()
        awaitCondition("reconnect's own registries answered before auth/current_user") {
            server.commands("auth/current_user").size == 2 &&
                server.answered.count { it == "config/entity_registry/list_for_display" } > beforeEntities &&
                server.answered.count { it == "config/device_registry/list" } > beforeDevices &&
                server.answered.count { it == "config/area_registry/list" } > beforeAreas
        }
        c.roundTrip()
        assertEquals("no member empty state before the new connection confirms the role", 1, listener.configs.size)
        assertEquals("get_states waits for the reconnect's role too", beforeStates, server.commands("get_states").size)
        server.release("auth/current_user")
        awaitCondition("admin original-states after role confirmed") { listener.configs.size == 2 }
        assertEquals(1, listener.configs.last().second.views.single().cards.single().raw.getJSONArray("buttons").length())
        assertEquals(true, listener.configs.last().second.homeAccess?.admin)
    }

    @Test fun aRenameWhileConnectingGeneratesHomeOnceWithTheNewRoom() {
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        server.holdTypes += "auth/current_user"
        val client = started("home")
        awaitCondition("connecting") { server.commands("auth/current_user").size == 1 && server.eventSubscriptionId("area_registry_updated") != null }
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Renamed"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        client.roundTrip()
        assertTrue(listener.configs.isEmpty())
        server.release("auth/current_user")
        awaitCondition("renamed room") { listener.configs.any { cfg -> cfg.second.views.any { it.title == "Renamed" } } }
        client.roundTrip()
        assertEquals(1, listener.configs.size)
        assertEquals(1, server.commands("get_states").size)
        assertNull(server.eventSubscriptionId("user_updated"))
    }

    @Test fun octoberRoomStripsTheAreaPrefixAndHasNoPowerBadgeLabels() {
        server.haConfig.put("version", "2026.10.4")
        server.otherPanels = mapOf("home" to "home")
        server.initialEntities = JSONObject("""{"light.desk":{"s":"on","a":{"friendly_name":"Lounge: desk light"}},
            "light.door":{"s":"off","a":{"friendly_name":"Door"}},"light.phone":{"s":"on","a":{"friendly_name":"Lounge iPhone"}},
            "light.lounge_null":{"s":"off","a":{"friendly_name":null}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"light.desk","ai":"lounge"},{"ei":"light.door","ai":"lounge"},
            {"ei":"light.phone","ai":"lounge"},{"ei":"light.lounge_null","ai":"lounge"}],"entity_categories":{}}""")
        connected(dashboardPath = "home")
        val room = listener.configs.last().second.views.single { it.path == "areas-lounge" }
        val cards = room.sections.single().cards
        val tiles = cards.drop(1).associateBy { it.raw.getString("entity") }
        assertEquals("Desk light", tiles.getValue("light.desk").raw.getString("name"))
        assertFalse(tiles.getValue("light.door").raw.has("name"))
        assertEquals("iPhone", tiles.getValue("light.phone").raw.getString("name"))
        assertFalse(tiles.getValue("light.lounge_null").raw.has("name"))
        val badges = cards.first().raw.getJSONArray("badges")
        assertFalse(badges.getJSONObject(0).has("label"))
        assertFalse(badges.getJSONObject(1).has("label"))
    }

    @Test fun adminRoomLinksOnlyRealDevicesAndOffersBothActionsWhenEmpty() {
        server.otherPanels = mapOf("home" to "home")
        server.initialEntities = JSONObject("""{"scene.calm":{"s":"on","a":{}},"switch.desk":{"s":"on","a":{}},
            "switch.loose":{"s":"off","a":{}},"automation.dusk":{"s":"on","a":{}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"scene.calm","ai":"lounge"},{"ei":"switch.desk","di":"desk"},
            {"ei":"switch.loose","ai":"lounge"},{"ei":"automation.dusk","ai":"lounge"}],"entity_categories":{}}""")
        server.deviceRegistry = JSONArray("""[{"id":"desk","name":"Desk","area_id":"lounge"}]""")
        connected(dashboardPath = "home")
        fun room() = listener.configs.last().second.views.single { it.path == "areas-lounge" }
        assertFalse(room().strategy)
        assertEquals(listOf("/config/scene/dashboard", null, "/config/devices/device/desk", null, "/config/automation/dashboard"),
            room().sections.map { it.cards.first().raw.optJSONObject("tap_action")?.getString("navigation_path") })
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitCondition("empty area") { listener.configs.last().second.views.any { it.path == "areas-empty" } }
        val card = listener.configs.last().second.views.single { it.path == "areas-empty" }.cards.single()
        val buttons = card.raw.getJSONArray("buttons")
        assertEquals(2, buttons.length())
        val add = buttons.getJSONObject(0).getJSONObject("tap_action")
        assertEquals("fire-dom-event", add.getString("action"))
        assertEquals("add_integration", add.getJSONObject("home_panel").getString("type"))
        assertEquals("/home/other-devices", buttons.getJSONObject(1).getJSONObject("tap_action").getString("navigation_path"))
    }

    @Test
    fun homeAreaResolvesPanelLinksAndFeaturesAndRegeneratesOnRegistryMoves() {
        server.currentUser = wallUser
        server.otherPanels = mapOf("home" to "home", "light" to "light")
        server.initialEntities = JSONObject("""{"light.lamp":{"s":"on","a":{"supported_color_modes":["brightness"]}},
            "camera.desk":{"s":"idle","a":{"supported_features":2}},"media_player.radio":{"s":"idle","a":{}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"light.lamp","di":"desk"},{"ei":"camera.desk","di":"desk"},
            {"ei":"media_player.radio","di":"desk"}],"entity_categories":{}}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","area_id":"lounge"}]""")
        connected(dashboardPath = "home")
        fun lounge() = listener.configs.last().second.views.single { it.path == "areas-lounge" }
        assertFalse("the area was expanded", lounge().strategy)
        val (lights, security, media) = lounge().sections.map { it.cards }
        assertEquals("/light?historyBack=1", lights.first().raw.getJSONObject("tap_action").getString("navigation_path"))
        assertEquals("light-brightness", lights.last().raw.getJSONArray("features").getJSONObject(0).getString("type"))
        assertFalse("no Security panel", security.first().raw.has("tap_action"))
        assertEquals("picture-entity", security.last().type)
        assertFalse("the camera stays a still", security.last().raw.has("camera_view"))
        assertEquals("/home/media-players?historyBack=1", media.first().raw.getJSONObject("tap_action").getString("navigation_path"))
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk"}]""")
        server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
        awaitCondition("empty area") { lounge().type == "panel" }
        assertEquals("empty-state", lounge().cards.single().type)
        assertFalse("members have no assignment controls", lounge().cards.single().raw.has("buttons"))
    }

    /** Without `hass.states` there's no overview to make: it keeps its strategy, and goes to HA's frontend whole. */
    @Test
    fun theHomePanelsOverviewWithoutTheStatesKeepsItsStrategy() {
        server.failStates = true
        connected(dashboardPath = "home")
        awaitCondition("the panel's views") { listener.configs.lastOrNull()?.second?.views?.firstOrNull()?.path == "overview" }
        assertTrue("the overview's strategy: ${listener.configs.last().second.views.first().raw}", listener.configs.last().second.views.first().strategy)
    }

    /**
     * The Home panel with no area list Home Assistant gave yet is no dashboard: HA's frontend shows it (the failure),
     * and the next connection generates it again.
     */
    @Test
    fun theHomePanelWithNoAreaListYetGoesToHAsFrontendUntilTheNextConnection() {
        server.failAreaRegistry = true
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("failed") { listener.failedConfigs.isNotEmpty() }
        assertEquals("home" to "unknown_error", listener.failedConfigs.last())
        assertTrue("nothing generated from an error: ${listener.configs}", listener.configs.none { it.first == "home" })
        server.failAreaRegistry = false
        server.dropConnection()
        awaitCondition("generated on the next connection") { listener.configs.any { it.first == "home" } }
        assertEquals("overview", listener.configs.last { it.first == "home" }.second.views.first().path)
    }

    @Test
    fun aConnectionLostWhileCheckingForTheLovelaceDashboardIsNoProofItIsMissing() {
        server.missingDashboards = setOf("lovelace")
        val c = connected(dashboardPath = "wall-test")
        server.holdTypes += "lovelace/dashboards/list"
        val listed = server.commands("lovelace/dashboards/list").size
        c.fetchDashboard("lovelace")
        awaitCondition("asked for the dashboards") { server.commands("lovelace/dashboards/list").size > listed }
        val configAsked = server.commands("lovelace/config").size
        server.dropConnection()
        // Reconnected, the dashboard is asked for again; HA's answer, not the lost connection, decides.
        awaitCondition("asked again after the reconnect") { server.commands("lovelace/config").size > configAsked }
        server.release("lovelace/dashboards/list")
        awaitCondition("HA's answer") { listener.sentHome.isNotEmpty() }
        Thread.sleep(200)
        assertEquals(listOf<String?>("lovelace"), listener.sentHome.toList())
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun aDashboardListHomeAssistantRefusedIsNoProofThereIsNoLovelaceDashboard() {
        // #1858 review: HA's error for the list isn't an empty list. Overview isn't sent to the Home panel on it; it
        // fails with HA's code, which the engine tries again on the next connection or Reload.
        server.missingDashboards = setOf("lovelace")
        val c = connected(dashboardPath = "wall-test")
        server.failDashboardList = true
        c.fetchDashboard("lovelace")
        awaitCondition("HA's answer") { listener.failedConfigs.isNotEmpty() || listener.sentHome.isNotEmpty() }
        Thread.sleep(200)
        assertTrue("not sent to the Home panel: ${listener.sentHome}", listener.sentHome.isEmpty())
        assertEquals(listOf<Pair<String?, String>>("lovelace" to "unknown_error"), listener.failedConfigs.toList())
        // A list that answers, with no `lovelace` dashboard on it: the Home panel.
        server.failDashboardList = false
        c.fetchDashboard("lovelace")
        awaitCondition("sent to the Home panel") { listener.sentHome.isNotEmpty() }
        assertEquals(listOf<String?>("lovelace"), listener.sentHome.toList())
    }

    @Test
    fun anOlderFetchsDashboardListAnswerDoesntSendANewerConfigToTheHomePanel() {
        // #1858 review: Overview had no config; its list answer comes late, after someone saved a config for it in HA
        // and `lovelace_updated` fetched it again. That answer is the older fetch's: the saved config stays.
        server.missingDashboards = setOf("lovelace")
        val c = connected(dashboardPath = "wall-test")
        server.holdTypes += "lovelace/dashboards/list"
        val listed = server.commands("lovelace/dashboards/list").size
        c.fetchDashboard("lovelace")
        awaitCondition("asked for the dashboards") { server.commands("lovelace/dashboards/list").size > listed }
        server.missingDashboards = emptySet()
        c.fetchDashboard("lovelace")
        awaitCondition("the saved config") { listener.configs.any { it.first == "lovelace" } }
        server.release("lovelace/dashboards/list")
        Thread.sleep(300)
        assertTrue("the older fetch's answer went nowhere: ${listener.sentHome}", listener.sentHome.isEmpty())
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun anEventThatIsAListReachesItsSubscriberAsItems() {
        // `config_entries/flow/subscribe` sends its flow messages as a list (HA's discovered-devices card reads them).
        val c = connected(dashboardPath = "wall-test")
        val got = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        c.subscribeWs(JSONObject().put("type", "config_entries/flow/subscribe"), { got += it }, {})
        awaitCondition("subscribed") { server.lastId("config_entries/flow/subscribe") != null }
        val id = server.lastId("config_entries/flow/subscribe")!!
        server.sockets.last().push(JSONObject().put("id", id).put("type", "event").put("event",
            org.json.JSONArray().put(JSONObject().put("type", JSONObject.NULL).put("flow_id", "1"))))
        awaitCondition("the list delivered") { got.isNotEmpty() }
        assertEquals("1", got.single().getJSONArray("items").getJSONObject(0).getString("flow_id"))
    }

    @Test
    fun aConfigErrorThatMayPassIsAskedAgainBeforeAnythingIsReported() {
        // A12: HA still starting answers `unknown_command` until Lovelace is loaded. Only `config_not_found` means HA
        // has no config; anything else is asked again, and the config that comes is drawn.
        server.configFailures += listOf("unknown_command", "home_assistant_error")
        connected(dashboardPath = "wall-test", configRetryMs = longArrayOf(50, 50, 50))
        assertEquals("wall-test", listener.configs.single().first)
        assertTrue(listener.failedConfigs.toString(), listener.failedConfigs.isEmpty())
        assertEquals(3, server.commands("lovelace/config").size)
    }

    @Test
    fun aConfigErrorThatLastsIsReportedOnceItsRetriesAreSpent() {
        server.configError = "error" // a YAML dashboard that doesn't load
        val c = newClient(configRetryMs = longArrayOf(50, 50))
        c.start("wall-test")
        awaitCondition("failure reported") { listener.failedConfigs.isNotEmpty() }
        Thread.sleep(300)
        assertEquals(listOf<Pair<String?, String>>("wall-test" to "error"), listener.failedConfigs.toList())
        assertEquals("the first ask and two retries", 3, server.commands("lovelace/config").size)
        assertTrue(listener.configs.isEmpty())
    }

    @Test
    fun aNewerFetchEndsTheRetriesOfAnOlderOne() {
        server.configError = "unknown_command"
        val c = newClient(configRetryMs = longArrayOf(300, 300, 300))
        c.start("wall-test")
        awaitCondition("the first answer") { server.commands("lovelace/config").isNotEmpty() }
        server.configError = null
        c.fetchDashboard("other")
        awaitCondition("the other config") { listener.configs.any { it.first == "other" } }
        Thread.sleep(1_200)
        assertEquals("wall-test is never asked again after the move", 1, server.commands("lovelace/config").count { it.optString("url_path") == "wall-test" })
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun aCallbackThatThrowsLeavesTheConnectionUp() {
        // A13: a throw in a result or event callback is that callback's alone, not a lost connection.
        val contained = CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, _, _ -> contained += where }
        val c = connected()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { _, _, _ -> throw IllegalStateException("a card's callback") }
        val templates = AtomicInteger(0)
        c.subscribeTemplate("{{ 1 }}") { templates.incrementAndGet(); throw IllegalStateException("a card's template callback") }
        awaitCondition("both contained") { contained.size >= 2 }
        // The same connection still answers.
        val done = CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", "config/area_registry/list")) { ok, _, _ -> done.complete(ok) }
        assertTrue(done.get(10, TimeUnit.SECONDS))
        assertTrue(listener.disconnected.toString(), listener.disconnected.isEmpty())
        assertEquals(1, listener.connected.size)
        assertEquals(1, server.connectUrls.size)
        assertTrue(contained.toString(), contained.containsAll(listOf("socket result", "socket event")))
    }

    @Test
    fun aNewEntitySubscriptionDropsEntitiesThatAreGone() {
        val c = connected()
        awaitCondition("snapshot applied") { store["binary_sensor.front_door"] != null }
        // The door sensor was deleted while the panel was away; the next subscription's snapshot lacks it.
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON).apply { remove("binary_sensor.front_door") }
        c.subscribeViewEntities(setOf("light.lounge_lamp", "binary_sensor.front_door"))
        awaitCondition("door removed") { store["binary_sensor.front_door"] == null }
        assertTrue(store["light.lounge_lamp"] != null)
    }

    @Test
    fun anUnexpectedGreetingIsReportedAsADisconnect() {
        server.greeting = { JSONObject().put("type", "hello") }
        newClient().start(null)
        awaitCondition("disconnect") { listener.disconnected.isNotEmpty() }
        assertTrue(listener.disconnected[0], listener.disconnected[0].contains("Unexpected greeting: hello"))
        assertTrue(listener.connected.isEmpty())
        assertTrue("nothing was sent to a server that did not greet", server.received.isEmpty())
    }

    @Test
    fun aServerThatNeverGreetsAndHangsUpIsReportedAsADisconnect() {
        server.greeting = { null }
        newClient().start(null)
        awaitCondition("socket") { server.sockets.isNotEmpty() }
        server.sockets[0].close()
        awaitCondition("disconnect") { listener.disconnected.isNotEmpty() }
        assertTrue(listener.disconnected[0], listener.disconnected[0].contains("Closed before greeting"))
    }

    @Test
    fun anInvalidHaUrlIsReportedAndNeverConnects() {
        newClient(haBase = "not a url").start(null)
        awaitCondition("disconnect") { listener.disconnected.isNotEmpty() }
        assertEquals("Invalid Home Assistant URL: not a url", listener.disconnected[0])
        assertTrue(server.connectUrls.isEmpty())
    }

    @Test
    fun anUnreachableServerIsReportedAndRetried() {
        server.refuseConnections = true
        newClient().start(null)
        awaitCondition("disconnect") { listener.disconnected.isNotEmpty() }
        assertTrue(listener.disconnected[0], listener.disconnected[0].contains("Connection refused"))
        // After the 1 s backoff it connects once the server is back.
        server.refuseConnections = false
        awaitConnection(1)
    }

    // ---- Registries for web islands ----

    private fun withRegistries() {
        server.entityRegistryDisplay = JSONObject(
            """{"entity_categories": {"0": "config", "1": "diagnostic"}, "entities": [
                 {"ei": "light.lounge_lamp", "di": "dev-1", "pl": "hue", "lb": ["evening"]},
                 {"ei": "sensor.lamp_signal", "di": "dev-1", "ec": 1, "hb": true}]}""",
        )
        server.deviceRegistry = JSONArray("""[{"id": "dev-1", "name": "Ball Lamp", "area_id": "lounge"}]""")
        server.floorRegistry = JSONArray("""[{"floor_id": "ground", "name": "Ground floor", "level": 0}]""")
    }

    private val entityList = "config/entity_registry/list_for_display"

    private fun displayPending(c: HaDashboardClient): Int =
        (c.javaClass.getDeclaredField("displayPending").apply { isAccessible = true }.get(c) as AtomicInteger).get()

    @Test
    fun overlappingEntityReadsShareTheDisplayReplyButALaterFeedReadsAgain() {
        withRegistries()
        server.holdTypes += entityList
        val c = connected()
        awaitCondition("display requested") { server.commands(entityList).size == 1 }
        val sets = CopyOnWriteArrayList<JSONObject>()
        val stop = c.watchRegistries { sets += it }
        awaitCondition("feed sent") { server.commands("config/floor_registry/list").isNotEmpty() }
        server.release(entityList)
        awaitCondition("display and feed") { sets.size == 1 && HaDisplay.platform("light.lounge_lamp") == "hue" }
        assertTrue(sets.single().getJSONObject("entities").has("light.lounge_lamp"))
        assertEquals(1, server.commands(entityList).size)
        stop()
        c.watchRegistries { sets += it }
        awaitCondition("fresh feed") { sets.size == 2 }
        assertEquals(2, server.commands(entityList).size)
    }

    @Test
    fun aFeedStartedDuringAuthenticationSharesEvenARefusedEntityList() {
        val c = newClient()
        val sets = CopyOnWriteArrayList<JSONObject>()
        listener.duringConnect = { c.watchRegistries { sets += it } }
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("refusal completed both reads") { sets.isNotEmpty() && c.pendingCount() == 0 }
        awaitCondition("refused display read settled") { displayPending(c) == 0 }
        assertEquals(0, sets.single().getJSONObject("entities").length())
        assertEquals(1, server.commands(entityList).size)
        assertTrue(server.eventSubscriptionId("entity_registry_updated")!! < server.commands(entityList).single().getInt("id"))
        withRegistries()
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject())
        awaitCondition("recovered after edit") { sets.size == 2 && HaDisplay.platform("light.lounge_lamp") == "hue" }
        assertTrue(sets.last().getJSONObject("entities").has("light.lounge_lamp"))
    }

    @Test
    fun anEditBetweenTheEntitySnapshotAndItsReplyReachesDisplayAndTheFeed() {
        withRegistries()
        server.holdTypes += entityList
        val sets = CopyOnWriteArrayList<JSONObject>()
        val c = newClient(connect = { url ->
            SpySocket(server.connect(url), after = { msg ->
                if (msg.optString("type") == entityList && server.commands(entityList).size == 1) {
                    // Still inside the first send. HA can only deliver an edit to a subscription already on the wire.
                    server.eventSubscriptionId("entity_registry_updated")?.let { server.pushEvent(it, JSONObject()) }
                    server.release(entityList) // The snapshot taken before the edit.
                    // The same writer handles the refetch, so it sees the edited list.
                    server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"light.lounge_lamp","pl":"demo"}]}""")
                }
            })
        })
        c.watchRegistries { sets += it }
        c.start(null)
        awaitCondition("the edit reached both consumers") {
            HaDisplay.platform("light.lounge_lamp") == "demo" &&
                sets.lastOrNull()?.optJSONObject("entities")?.optJSONObject("light.lounge_lamp")?.optString("platform") == "demo"
        }
        assertEquals(2, server.commands(entityList).size)
        assertEquals(1, server.commands("subscribe_events").count { it.optString("event_type") == "entity_registry_updated" })
        awaitCondition("the snapshot and refresh settled") { displayPending(c) == 0 }
    }

    @Test
    fun aRegistryEditOvertakesAnOutstandingSharedEntityRead() {
        withRegistries()
        server.holdTypes += entityList
        val sets = CopyOnWriteArrayList<JSONObject>()
        val c = newClient()
        c.watchRegistries { sets += it }
        c.start(null)
        awaitCondition("shared read held") { server.commands("config/floor_registry/list").isNotEmpty() }
        assertEquals(1, server.commands(entityList).size)
        server.holdTypes.remove(entityList)
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject())
        awaitCondition("refresh") { sets.isNotEmpty() && HaDisplay.platform("light.lounge_lamp") == "hue" }
        server.entityRegistryDisplay = JSONObject().put("entities", JSONArray())
        server.release(entityList)
        val barrier = AtomicInteger()
        c.callWs(JSONObject().put("type", "ping")) { _, _, _ -> barrier.incrementAndGet() }
        awaitCondition("older reply processed") { barrier.get() == 1 }
        awaitCondition("both display reads settled") { displayPending(c) == 0 }
        assertEquals("hue", HaDisplay.platform("light.lounge_lamp"))
        assertEquals(1, sets.size)
    }

    @Test
    fun aThrowingDisplayListenerCannotSwallowTheSharedRegistryReply() {
        withRegistries()
        server.holdTypes += entityList
        val c = newClient()
        val sets = CopyOnWriteArrayList<JSONObject>()
        c.watchRegistries { sets += it }
        c.start(null)
        awaitCondition("only the shared read remains") {
            server.commands("config/floor_registry/list").isNotEmpty() && c.pendingCount() == 1 && displayPending(c) == 1
        }
        // EntityStore already catches ordinary exceptions. Simulate a listener overflow that reaches the socket guard.
        val overflow = StackOverflowError()
        val caught = CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, _, error -> if (error === overflow) caught += where }
        store.subscribe(EntityStore.DISPLAY_KEY) { throw overflow }
        server.release(entityList)
        awaitCondition("the display listener failed and the feed still completed") { caught.isNotEmpty() && sets.isNotEmpty() }
        assertTrue(sets.single().getJSONObject("entities").has("light.lounge_lamp"))
        assertEquals(1, server.commands(entityList).size)
        assertEquals(0, displayPending(c))
        assertTrue(listener.disconnected.isEmpty())
    }

    @Test
    fun aFeedOnReconnectCannotJoinThePreviousConnectionsUnansweredDisplayRead() {
        withRegistries()
        server.holdTypes += entityList
        val c = newClient()
        val sets = CopyOnWriteArrayList<JSONObject>()
        listener.duringConnect = { n -> if (n == 2) c.watchRegistries { sets += it } }
        c.start(null)
        awaitCondition("display alone on the first connection") { server.commands(entityList).size == 1 }
        server.dropConnection()
        awaitConnection(2, "the feed starts before display") { server.commands("config/floor_registry/list").isNotEmpty() }
        server.release(entityList)
        awaitCondition("the new feed got its own answer") { sets.isNotEmpty() }
        assertTrue(sets.single().getJSONObject("entities").has("light.lounge_lamp"))
        assertEquals(2, server.commands(entityList).size)
    }

    @Test
    fun aReconnectDropsTheSharedEntityReadAndStartsOneOnTheNewConnection() {
        withRegistries()
        server.holdTypes += entityList
        val sets = CopyOnWriteArrayList<JSONObject>()
        val c = newClient()
        c.watchRegistries { sets += it }
        c.start(null)
        awaitCondition("first feed") { server.commands("config/floor_registry/list").isNotEmpty() }
        server.dropConnection()
        awaitConnection(2, "second feed") { server.commands("config/floor_registry/list").size == 2 }
        server.release(entityList)
        awaitCondition("new connection's set") { sets.isNotEmpty() }
        assertEquals(2, server.commands(entityList).size)
        assertTrue(sets.single().getJSONObject("entities").has("light.lounge_lamp"))
    }

    @Test
    fun registriesAreReadOnlyOnceSomeoneWatchesThem() {
        withRegistries()
        val c = connected()
        Thread.sleep(200)
        // The startup reads no floors and doesn't follow them: only islands need those. The entity, device and area
        // registries are followed on every connection, for the native cards.
        assertTrue(server.commands("config/floor_registry/list").isEmpty())
        assertNull(server.eventSubscriptionId("floor_registry_updated"))
        assertNotNull(server.eventSubscriptionId("device_registry_updated"))

        val sets = CopyOnWriteArrayList<JSONObject>()
        val release = c.watchRegistries { sets += it }
        awaitCondition("the registries") { sets.isNotEmpty() }
        val set = sets.single()
        assertEquals(setOf("entities", "devices", "areas", "floors"), set.keys().asSequence().toSet())
        assertEquals("dev-1", set.getJSONObject("entities").getJSONObject("light.lounge_lamp").getString("device_id"))
        assertEquals("diagnostic", set.getJSONObject("entities").getJSONObject("sensor.lamp_signal").getString("entity_category"))
        assertEquals("Ball Lamp", set.getJSONObject("devices").getJSONObject("dev-1").getString("name"))
        assertEquals("Lounge", set.getJSONObject("areas").getJSONObject("lounge").getString("name"))
        assertEquals(0, set.getJSONObject("floors").getJSONObject("ground").getInt("level"))
        // The islands' own: the floors. The other three are the native cards' too, and stay.
        val registrySubs = listOf("floor_registry_updated")
            .map { event -> server.eventSubscriptionId(event).also { assertNotNull(event, it) }!! }
        fun cancelled() = server.commands("unsubscribe_events").map { it.getInt("subscription") }.filter { it in registrySubs }

        // A second watcher shares the feed: nothing more is asked of Home Assistant, and it gets the set at once.
        val floorsAsked = server.commands("config/floor_registry/list").size
        val second = CopyOnWriteArrayList<JSONObject>()
        val releaseSecond = c.watchRegistries { second += it }
        assertEquals(1, second.size)
        Thread.sleep(100)
        assertEquals(floorsAsked, server.commands("config/floor_registry/list").size)

        // The last one to go ends the feed: its event subscriptions are cancelled.
        release()
        Thread.sleep(100)
        assertTrue(cancelled().isEmpty())
        releaseSecond()
        awaitCondition("registry events unsubscribed") { cancelled().toSet() == registrySubs.toSet() }
    }

    @Test
    fun aRegistryUpdateRereadsThatRegistryOnceItsBurstIsOver() {
        withRegistries()
        val c = connected()
        val sets = CopyOnWriteArrayList<JSONObject>()
        c.watchRegistries { sets += it }
        awaitCondition("the registries") { sets.size == 1 }
        val entitiesAsked = server.commands("config/entity_registry/list_for_display").size
        val devicesAsked = server.commands("config/device_registry/list").size

        server.deviceRegistry = JSONArray("""[{"id": "dev-1", "name": "Ball Lamp", "area_id": "lounge"}, {"id": "dev-2", "name": "Fan"}]""")
        val sub = server.eventSubscriptionId("device_registry_updated")!!
        repeat(5) { server.pushEvent(sub, JSONObject().put("event_type", "device_registry_updated").put("data", JSONObject())) }
        awaitCondition("the new devices") { sets.size == 2 }
        assertEquals(setOf("dev-1", "dev-2"), sets[1].getJSONObject("devices").keys().asSequence().toSet())
        assertEquals("one read for the burst", devicesAsked + 1, server.commands("config/device_registry/list").size)
        assertEquals("the other registries aren't read again", entitiesAsked, server.commands("config/entity_registry/list_for_display").size)
    }

    /** A started client on [clock] with its startup done and the registries read once: their first set, and [sets]. */
    private fun registriesOnClock(clock: ManualClock, sets: MutableList<JSONObject>): HaDashboardClient {
        withRegistries()
        val c = newClient(clock = clock)
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("startup sequence") { server.commands("subscribe_entities").isNotEmpty() && listener.configs.isNotEmpty() }
        c.watchRegistries { sets += it }
        awaitCondition("the registries") { sets.size == 1 }
        return c
    }

    /**
     * Sends one device registry update and waits until the client has taken it in: its burst counted the event, and every
     * timer it sets for it is on the clock (a burst's first event sets two, its debounce and its cap; a later one its
     * debounce). Waiting only for the clock's count to grow returned between a first event's two timers, so the next
     * update could be read before the client had handled this one, and the updates fell behind the clock: a debounce
     * then read mid-stream (CI on #1584, a loaded runner).
     */
    private fun deviceRegistryUpdated(c: HaDashboardClient, clock: ManualClock) {
        val before = registryBursts(c)
        val waiting = clock.waiting()
        server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated").put("data", JSONObject()))
        awaitCondition("the update is in") {
            val after = registryBursts(c)
            val changed = after.entries.firstOrNull { (k, v) -> before[k] != v } ?: return@awaitCondition false
            val newBurst = before[changed.key]?.first !== changed.value.first
            clock.waiting() >= waiting + if (newBurst) 2 else 1
        }
    }

    /** The client's registry bursts (HaBootstrapMetadata's RegistryBursts, behind it): each one, and how many events it counted. */
    private fun registryBursts(c: HaDashboardClient): Map<Any?, Pair<Any, Int>> {
        val field = burstsField(c)
        return (field("burstLock") as dev.glassworks.engine.vitro.data.OrderedLock).locked {
            (field("registryBursts") as Map<*, *>).entries.associate { (k, burst) ->
                k to (burst!! to burst.javaClass.getDeclaredField("events").apply { isAccessible = true }.getInt(burst))
            }
        }
    }

    /** A field of the client's RegistryBursts (HaBootstrapMetadata's `bursts`), by name. */
    private fun burstsField(c: HaDashboardClient): (String) -> Any? {
        val get = { o: Any, name: String -> o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o) }
        val bursts = get(get(c, "metadata")!!, "bursts")!!
        return { name -> get(bursts, name) }
    }

    @Test
    fun aRegistryBurstLongerThanTheDebounceIsReadOnceAfterItsLastEvent() {
        val clock = ManualClock()
        val sets = CopyOnWriteArrayList<JSONObject>()
        val c = registriesOnClock(clock, sets)
        val asked = server.commands("config/device_registry/list").size
        // An integration reload: an update every 300 ms for 1.2 s, longer than the 500 ms debounce. A leading window
        // read it at 500 ms, 1,100 ms and 1,700 ms; a trailing one waits for the burst to end.
        repeat(5) { i ->
            if (i > 0) clock.advance(300)
            deviceRegistryUpdated(c, clock)
        }
        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS - 1)
        Thread.sleep(200)
        assertEquals("nothing read while the burst goes on", asked, server.commands("config/device_registry/list").size)
        clock.advance(1)
        awaitCondition("read after the last update") { server.commands("config/device_registry/list").size == asked + 1 }
        awaitCondition("the new set") { sets.size == 2 }
        // The burst's cap comes after it ended: it reads nothing more.
        clock.advance(REGISTRY_DEBOUNCE_MAX_MS)
        Thread.sleep(200)
        assertEquals("one read for the burst", asked + 1, server.commands("config/device_registry/list").size)
    }

    @Test
    fun aRegistryUpdateStreamThatNeverPausesIsStillReadEveryTwoSeconds() {
        val clock = ManualClock()
        val sets = CopyOnWriteArrayList<JSONObject>()
        val c = registriesOnClock(clock, sets)
        val asked = server.commands("config/device_registry/list").size
        // An update every 300 ms for 3 s: never 500 ms apart.
        deviceRegistryUpdated(c, clock)
        repeat(10) {
            clock.advance(300)
            deviceRegistryUpdated(c, clock)
        }
        awaitCondition("read at the cap, 2 s after the stream started") { server.commands("config/device_registry/list").size == asked + 1 }
        clock.advance(HaDashboardClient.REGISTRY_DEBOUNCE_MS)
        awaitCondition("and once more after it ends") { server.commands("config/device_registry/list").size == asked + 2 }
    }

    @Test
    fun aRefetchStillWaitingWhenTheLastWatcherGoesIsNeverSent() {
        withRegistries()
        val c = connected()
        val sets = CopyOnWriteArrayList<JSONObject>()
        val release = c.watchRegistries { sets += it }
        awaitCondition("the registries") { sets.size == 1 }
        val floorsAsked = server.commands("config/floor_registry/list").size
        val sub = server.eventSubscriptionId("floor_registry_updated")!!
        server.pushEvent(sub, JSONObject().put("event_type", "floor_registry_updated").put("data", JSONObject()))
        // The registry feed is HaBootstrapMetadata's, behind the client.
        val field = burstsField(c)
        awaitCondition("the event is in") {
            (field("burstLock") as dev.glassworks.engine.vitro.data.OrderedLock).locked { (field("registryBursts") as Map<*, *>).isNotEmpty() }
        }
        release()
        Thread.sleep(HaDashboardClient.REGISTRY_DEBOUNCE_MS + 300)
        assertEquals(floorsAsked, server.commands("config/floor_registry/list").size)
        assertEquals(1, sets.size)
    }

    @Test
    fun aDeviceRenamedInHomeAssistantRedrawsTheNativeCardsWithoutAReconnect() {
        // A6: HA's frontend follows the entity, device and area registries all the time; so do the native cards.
        withRegistries()
        server.entityRegistryDisplay = JSONObject(
            """{"entities": [{"ei": "light.lounge_lamp", "di": "dev-1", "np": "device", "en": "Light"}, {"ei": "sensor.kitchen_temp", "dp": 1}]}""",
        )
        val c = connected()
        awaitCondition("the display data") { HaDisplay.deviceName("dev-1") == "Ball Lamp" && HaDisplay.areaName("lounge") == "Lounge" }
        val woken = AtomicInteger(0)
        store.subscribe("light.lounge_lamp") { woken.incrementAndGet() }

        // The device is renamed: one read of the device list for the burst, and every card draws again.
        server.deviceRegistry = JSONArray("""[{"id": "dev-1", "name": "Ball Lamp", "name_by_user": "Desk Lamp", "area_id": "lounge"}]""")
        val devicesAsked = server.commands("config/device_registry/list").size
        val devices = server.eventSubscriptionId("device_registry_updated")
        assertNotNull("the device registry is followed without any island", devices)
        repeat(3) { server.pushEvent(devices!!, JSONObject().put("event_type", "device_registry_updated").put("data", JSONObject())) }
        awaitCondition("the new name") { HaDisplay.deviceEntityName("light.lounge_lamp") == "Desk Lamp Light" }
        awaitCondition("the cards draw again") { woken.get() >= 1 }
        assertEquals("one read for the burst", devicesAsked + 1, server.commands("config/device_registry/list").size)

        // The sensor's display precision changes, and an area is renamed.
        server.entityRegistryDisplay = JSONObject(
            """{"entities": [{"ei": "light.lounge_lamp", "di": "dev-1", "np": "device", "en": "Light"}, {"ei": "sensor.kitchen_temp", "dp": 2}]}""",
        )
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated").put("data", JSONObject()))
        awaitCondition("the new precision") { HaDisplay.displayPrecision("sensor.kitchen_temp") == 2 }
        server.areaRegistry = JSONArray("""[{"area_id": "lounge", "name": "Living room"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated").put("data", JSONObject()))
        awaitCondition("the new area name") { HaDisplay.areaName("lounge") == "Living room" }
        // Nobody asked for floors: the native cards don't draw them.
        assertTrue(server.commands("config/floor_registry/list").isEmpty())
        assertTrue(listener.disconnected.isEmpty())
        c.close()
    }

    @Test
    fun anAreaPutOnAFloorLoadsItsNameAndFollowsTheFloors() {
        withRegistries()
        val c = connected()
        awaitCondition("the areas") { HaDisplay.areaName("lounge") == "Lounge" }
        assertTrue("no area on a floor: no floors", server.commands("config/floor_registry/list").isEmpty())
        // The area is put on a floor in HA: an area event, no floor event.
        server.areaRegistry = JSONArray("""[{"area_id": "lounge", "name": "Lounge", "floor_id": "ground"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated").put("data", JSONObject()))
        awaitCondition("the floor's name") { HaDisplay.floors["ground"] == "Ground floor" }
        // The floor is renamed: followed natively, with no island watching.
        val floors = server.eventSubscriptionId("floor_registry_updated")
        assertNotNull("the floors are followed once a name needs them", floors)
        server.floorRegistry = JSONArray("""[{"floor_id": "ground", "name": "Downstairs", "level": 0}]""")
        server.pushEvent(floors!!, JSONObject().put("event_type", "floor_registry_updated").put("data", JSONObject()))
        awaitCondition("the new floor name") { HaDisplay.floors["ground"] == "Downstairs" }
        c.close()
    }

    @Test
    fun aReconnectKeepsTheDisplayDataUntilTheNewConnectionsAnswersReplaceIt() {
        // A8: the new connection's entity snapshot draws every card before its registry answers are in. Until they
        // are, the cards keep the device names they had, not the plain friendly names.
        withRegistries()
        val atSnapshot = CopyOnWriteArrayList<String>()
        connected(connect = { url ->
            SpySocket(server.connect(url), before = { m ->
                if (m.optString("type") == "subscribe_entities") atSnapshot += HaDisplay.deviceName("dev-1") ?: "(none)"
            })
        })
        awaitCondition("the display data") { HaDisplay.deviceName("dev-1") == "Ball Lamp" }
        server.deviceRegistry = JSONArray("""[{"id": "dev-1", "name": "Ceiling Lamp"}]""")
        server.dropConnection()
        awaitConnection(2, "the second snapshot") { atSnapshot.size == 2 }
        assertEquals("the same Home Assistant's names stay while the snapshot draws", "Ball Lamp", atSnapshot[1])
        // Then the new connection's answer replaces them.
        awaitCondition("the new name") { HaDisplay.deviceName("dev-1") == "Ceiling Lamp" }
    }

    /**
     * A socket whose reader waits while [open] is false: answers pile up, to be read in one go. [atGate] says the reader
     * is waiting there; a close lets it through.
     */
    private class GatedSocket(private val inner: HaSocket) : HaSocket {
        @Volatile var open = true
        @Volatile var atGate = false
        @Volatile private var closed = false
        override fun send(text: String) = inner.send(text)
        override fun receive(): String? {
            while (!open && !closed) {
                atGate = true
                Thread.sleep(5)
            }
            atGate = false
            return inner.receive()
        }
        override fun close() {
            closed = true
            inner.close()
        }
    }

    @Test
    fun aFeedStartedAgainOnTheSameConnectionTakesNoReadOfTheOneBefore() {
        // D12: the islands' feed stops and starts again on one connection while the first feed's reads are on their way.
        // Their answers belong to the stopped feed: the new one's first set is its own reads', with today's devices.
        withRegistries()
        val sockets = CopyOnWriteArrayList<GatedSocket>()
        val c = connected(connect = { url -> GatedSocket(server.connect(url)).also { sockets += it } })
        awaitCondition("the startup's display data") { HaDisplay.deviceName("dev-1") == "Ball Lamp" }
        val gate = sockets.last()
        gate.open = false
        // The reader may be inside a read already: one answer more gets it out, and it then waits at the gate. (If it
        // is at the gate already, the answer waits there too, and is read with the rest.)
        c.callWs(JSONObject().put("type", "ping")) { _, _, _ -> }
        awaitCondition("the reader at the gate") { gate.atGate }
        val first = c.watchRegistries {}
        first() // stopped before any of its reads is answered
        server.deviceRegistry = JSONArray("""[{"id": "dev-1", "name": "Floor Lamp", "area_id": "lounge"}]""")
        val sets = CopyOnWriteArrayList<JSONObject>()
        c.watchRegistries { sets += it }
        gate.open = true
        awaitCondition("the new feed's set") { sets.isNotEmpty() }
        Thread.sleep(300)
        assertEquals("one set, from the new feed's reads", 1, sets.size)
        assertEquals("Floor Lamp", sets[0].getJSONObject("devices").getJSONObject("dev-1").getString("name"))
    }

    @Test
    fun theRegistryFeedStartsAgainOnANewConnection() {
        withRegistries()
        val c = connected()
        val sets = CopyOnWriteArrayList<JSONObject>()
        c.watchRegistries { sets += it }
        awaitCondition("the registries") { sets.size == 1 }
        server.floorRegistry = null // an older Home Assistant: no floors, the others still go out
        server.dropConnection()
        awaitConnection(2, "the registries again") { sets.size == 2 }
        assertEquals(0, sets[1].getJSONObject("floors").length())
        assertEquals("Ball Lamp", sets[1].getJSONObject("devices").getJSONObject("dev-1").getString("name"))
        assertNotNull(server.eventSubscriptionId("entity_registry_updated"))
    }

    // ---- Connection life ----

    @Test
    fun aDroppedConnectionReconnectsAndStartsOverOnTheNewSocket() {
        connected(dashboardPath = "wall-test")
        awaitCondition("entities") { store.size() == 4 }
        server.dropConnection()
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        assertEquals(2, server.connectUrls.size)
        assertEquals(2, server.commands("auth").size)
        awaitCondition("second config") { listener.configs.size == 2 }
        assertEquals("wall-test", listener.configs[1].first)
        // Ids keep counting up across connections, so a late reply can never match the wrong request.
        val ids = server.received.filter { it.has("id") }.map { it.getInt("id") }
        assertEquals(ids.size, ids.toSet().size)
    }

    /** The panel's name goes to the app under the close fence (#5463): a list of the old Home Assistant is told before [HaDashboardClient.close] returns, or never. */
    @Test
    fun aDeviceListIsToldBeforeCloseReturnsOrNever() {
        server.deviceRegistry = JSONArray("""[{"id":"panel","name":"Kitchen"}]""")
        val telling = CountDownLatch(1)
        val go = CountDownLatch(1)
        listener.duringDevices = { telling.countDown(); go.await(10, TimeUnit.SECONDS) }
        val c = newClient()
        c.start("wall-test")
        assertTrue(telling.await(10, TimeUnit.SECONDS))
        val toldAtClose = CompletableFuture<Int>()
        val closing = Thread { c.close(); toldAtClose.complete(listener.devices.get()) }.apply { start() }
        awaitCondition("close waits for it") { closing.state == Thread.State.WAITING || closing.state == Thread.State.BLOCKED || toldAtClose.isDone }
        assertFalse(toldAtClose.isDone)
        go.countDown()
        assertEquals(1, toldAtClose.get(10, TimeUnit.SECONDS))
    }

    /** An answer with nothing in it draws nothing again. */
    @Test
    fun aDeviceListWithoutAResultChangesNothing() {
        val command = "config/device_registry/list"
        server.deviceRegistry = JSONArray("""[{"id":"panel","name":"Kitchen"}]""")
        val c = connected()
        awaitCondition("the start-up's display data") { listener.devices.get() == 1 && store.displayGeneration > 0 }
        c.roundTrip()
        fun redrawsAfterAChange(): Int {
            val before = store.displayGeneration
            val reads = server.commands(command).size
            server.pushEvent(server.eventSubscriptionId("device_registry_updated")!!, JSONObject().put("event_type", "device_registry_updated"))
            awaitCondition("the list read again") { server.commands(command).size > reads }
            c.roundTrip()
            return store.displayGeneration - before
        }
        server.nullDeviceRegistry = true
        assertEquals(0, redrawsAfterAChange())
        assertEquals("nor is it told on", 1, listener.devices.get())
        server.nullDeviceRegistry = false
        assertEquals("one with a list does", 1, redrawsAfterAChange())
        assertEquals(2, listener.devices.get())
    }

    @Test
    fun closeShutsTheSocketAndStopsReconnecting() {
        val c = connected()
        c.close()
        awaitCondition("socket closed") { server.sockets.getOrNull(0)?.closed == true }
        Thread.sleep(1_500) // longer than the reconnect backoff
        assertEquals(1, server.connectUrls.size)
        c.start("wall-test") // a closed client does not start again
        Thread.sleep(200)
        assertEquals(1, server.connectUrls.size)
    }

    // ---- Cards' subscriptions across connections (A §2, §4) ----

    @Test
    fun theForecastStaysSubscribedAndEveryListTheIntegrationPushesArrives() {
        val c = connected()
        val lists = LinkedBlockingQueue<List<dev.glassworks.engine.vitro.data.ForecastDay>>()
        c.subscribeForecast("weather.home", "daily") { lists.put(it) }
        assertEquals(14.0, lists.poll(10, TimeUnit.SECONDS)!!.single().temperature)
        val sub = server.commands("weather/subscribe_forecast").single()
        assertEquals("weather.home", sub.getString("entity_id"))
        assertEquals("daily", sub.getString("forecast_type"))
        // The integration's next update (an hour later, a new day): the card hears it, the subscription stays.
        val next = JSONArray("""[{"datetime": "2026-11-26T12:00:00+00:00", "condition": "rainy", "temperature": 9.5}]""")
        server.pushEvent(sub.getInt("id"), JSONObject().put("type", "daily").put("forecast", next))
        val second = lists.poll(10, TimeUnit.SECONDS)!!.single()
        assertEquals("2026-11-26T12:00:00+00:00", second.datetime)
        assertEquals("rainy", second.condition)
        assertTrue("nothing unsubscribed it", server.commands("unsubscribe_events").none { it.optInt("subscription") == sub.getInt("id") })
    }

    @Test
    fun nullForecastEventDeliversEmptyListToClearForecast() {
        val c = connected()
        val lists = LinkedBlockingQueue<List<dev.glassworks.engine.vitro.data.ForecastDay>>()
        c.subscribeForecast("weather.home", "daily") { lists.put(it) }
        assertEquals(14.0, lists.poll(10, TimeUnit.SECONDS)!!.single().temperature)
        val sub = server.commands("weather/subscribe_forecast").single()

        // HA sends {"type": "daily", "forecast": null} when an integration's forecast clears.
        server.pushEvent(sub.getInt("id"), JSONObject().put("type", "daily").put("forecast", JSONObject.NULL))
        val cleared = lists.poll(2, TimeUnit.SECONDS)
        assertNotNull("null forecast event should reach onForecast instead of being dropped", cleared)
        assertTrue("null forecast event should deliver an empty list, got $cleared", cleared!!.isEmpty())
    }

    @Test
    fun everyHeldSubscriptionIsSentAgainAfterAReconnectAndKeepsDelivering() {
        val c = connected()
        val rendered = LinkedBlockingQueue<String>()
        val forecasts = LinkedBlockingQueue<List<dev.glassworks.engine.vitro.data.ForecastDay>>()
        val todos = LinkedBlockingQueue<JSONObject>()
        val errors = CopyOnWriteArrayList<JSONObject?>()
        c.subscribeTemplate("{{ now() }}") { rendered.put(it) }
        c.subscribeForecast("weather.home", "hourly") { forecasts.put(it) }
        val stopTodo = c.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", "todo.shopping"), { todos.put(it) }, { errors += it })
        assertNotNull(rendered.poll(10, TimeUnit.SECONDS))
        assertNotNull(forecasts.poll(10, TimeUnit.SECONDS))
        assertNotNull(todos.poll(10, TimeUnit.SECONDS))

        server.dropConnection()
        awaitConnection(2)
        // The new connection carries all three again, each under a new id, with the same request.
        awaitCondition("resubscribed") {
            server.sockets.last().received.map { it.optString("type") }
                .containsAll(listOf("render_template", "weather/subscribe_forecast", "todo/item/subscribe"))
        }
        assertEquals("{{ now() }}", server.sockets.last().received.single { it.optString("type") == "render_template" }.getString("template"))
        assertEquals("hourly", server.sockets.last().received.single { it.optString("type") == "weather/subscribe_forecast" }.getString("forecast_type"))
        assertNotNull("the template renders again", rendered.poll(10, TimeUnit.SECONDS))
        assertNotNull("the forecast comes again", forecasts.poll(10, TimeUnit.SECONDS))
        assertNotNull("the list comes again", todos.poll(10, TimeUnit.SECONDS))
        // And keeps following HA on the new connection.
        server.pushEvent(server.lastId("render_template")!!, JSONObject().put("result", "later"))
        assertEquals("later", rendered.poll(10, TimeUnit.SECONDS))
        assertTrue("a lost connection is no error", errors.isEmpty())

        // Its handle ends it on the connection it is on now.
        stopTodo()
        val todoId = server.lastId("todo/item/subscribe")!!
        awaitCondition("unsubscribed on the new connection") {
            server.sockets.last().received.any { it.optString("type") == "unsubscribe_events" && it.optInt("subscription") == todoId }
        }
        assertEquals(2, c.heldCount())
    }

    /** A history graph made during "Reconnecting…": its window starts when it's asked for, not when the card was made. */
    @Test
    fun aHistoryWindowAskedForWhileTheConnectionIsDownIsOfTheTimeItGoesOut() {
        val c = connected()
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("disconnected") { listener.disconnected.isNotEmpty() }
        var clock = "08:00"
        c.subscribeWsFresh({ JSONObject().put("type", "history/stream").put("start_time", clock) }, { _, _ -> }, {})
        clock = "08:10"
        server.refuseConnections = false
        awaitCondition("asked for") { server.commands("history/stream").isNotEmpty() }
        assertEquals("08:10", server.commands("history/stream").first().getString("start_time"))
    }

    @Test
    fun aSubscriptionAskedForWhileTheConnectionIsDownGoesOutOnceItIsBack() {
        val c = connected()
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("disconnected") { listener.disconnected.isNotEmpty() }
        // A card built during "Reconnecting…" (a tab tap): its template waits, it isn't refused.
        val rendered = LinkedBlockingQueue<String>()
        val errors = CopyOnWriteArrayList<JSONObject?>()
        c.subscribeTemplate("{{ 1 + 1 }}") { rendered.put(it) }
        c.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", "todo.shopping"), {}, { errors += it })
        Thread.sleep(200)
        assertTrue(errors.isEmpty())
        server.refuseConnections = false
        // The held template goes out at the end of the new connection's start-up (resendHeld), after onConnected: wait
        // for it on the wire, on the connection it went out on, before reading what it rendered.
        awaitConnection(2, "the held template sent") { server.sockets.last().received.any { it.optString("type") == "render_template" } }
        val socket = server.sockets.last()
        fun sent() = socket.received.count { it.optString("type") == "render_template" }
        assertEquals("21.5 °C", rendered.poll(10, TimeUnit.SECONDS))
        // Once: nothing else on this connection (the start-up's last steps, the todo list going out) sends it again.
        awaitConnection(2, "the held todo list sent") { socket.received.any { it.optString("type") == "todo/item/subscribe" } }
        Thread.sleep(200)
        assertEquals(1, sent())
        assertNull("rendered once", rendered.poll(200, TimeUnit.MILLISECONDS))
        assertTrue(errors.isEmpty())
    }

    @Test
    fun aSubscriptionAskedForAsTheConnectionDropsGoesOutOnceOnTheNextOne() {
        // The listener hears of the loss before the connection's state ends: a card asking in that moment still finds
        // it authenticated, and its send goes to the closed socket. It goes out again, once, on the next connection.
        val c = connected()
        val rendered = LinkedBlockingQueue<String>()
        listener.duringDisconnect = { c.subscribeTemplate("{{ 1 + 1 }}") { rendered.put(it) } }
        server.dropConnection()
        awaitConnection(2, "the held template sent") { server.sockets.last().received.any { it.optString("type") == "render_template" } }
        val socket = server.sockets.last()
        fun sent() = socket.received.count { it.optString("type") == "render_template" }
        assertEquals("21.5 °C", rendered.poll(10, TimeUnit.SECONDS))
        Thread.sleep(200)
        assertEquals("sent once on the new connection", 1, sent())
        assertEquals("and nowhere else", 1, server.commands("render_template").size)
        assertNull("rendered once", rendered.poll(200, TimeUnit.MILLISECONDS))
        assertEquals(1, c.heldCount())
    }

    @Test
    fun aThrowWhileTheConnectionEndsIsReportedAndTheClientStillReconnects() {
        // #1132: a throw as a connection ended (failOutstanding's copy of the pending requests, racing a failed send)
        // left the reader's loop and ended its thread, so the client never connected again. Whatever throws there is
        // reported, and the reader goes on to reconnect.
        val contained = CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, _, _ -> contained += where }
        connected()
        listener.duringDisconnect = { throw IllegalStateException("a bug while the connection ends") }
        server.dropConnection()
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        assertEquals(listOf("socket disconnect"), contained.toList())
    }

    @Test
    fun aHeldSubscriptionCancelledWhileTheConnectionIsDownIsNeverSent() {
        val c = connected()
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("disconnected") { listener.disconnected.isNotEmpty() }
        val stop = c.subscribeTemplate("{{ 1 + 1 }}") {}
        stop()
        server.refuseConnections = false
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        Thread.sleep(200)
        assertTrue(server.commands("render_template").isEmpty())
        assertEquals(0, c.heldCount())
    }

    @Test
    fun aHeldSubscriptionHomeAssistantRefusesIsReportedOnceAndNotSentAgain() {
        val c = connected()
        val errors = CopyOnWriteArrayList<JSONObject?>()
        c.subscribeWs(JSONObject().put("type", "acme/unknown_subscribe"), {}, { errors += it })
        awaitCondition("refused") { errors.size == 1 }
        assertEquals("unknown_command", errors.single()?.optString("code"))
        server.dropConnection()
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        Thread.sleep(200)
        assertEquals(1, server.commands("acme/unknown_subscribe").size)
        assertEquals(1, errors.size)
    }

    /** Home Assistant's config as it starts ([state]), with the integrations loaded so far. */
    private fun haStarts(state: String, vararg components: String) {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", state).put("components", JSONArray(components.toList()))
    }

    /** Home Assistant says its config changed; back once the client has read it. */
    private fun HaDashboardClient.configUpdated() {
        val asked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitCondition("the config read again") { server.commands("get_config").size > asked }
        roundTrip() // the config is in, and what it made the client send
        roundTrip() // is out
    }

    private val todoFeed = "todo/item/subscribe"

    /** What a to-do list's subscription heard: its events, and its refusals. */
    private class Heard { val events = AtomicInteger(); val errors = CopyOnWriteArrayList<String?>(); lateinit var stop: () -> Unit }

    private fun HaDashboardClient.followTodo() = Heard().also { h ->
        h.stop = subscribeWsFresh({ JSONObject().put("type", todoFeed).put("entity_id", "todo.shopping") },
            { _, _ -> h.events.incrementAndGet() }, { h.errors += it?.optString("code") })
    }

    /**
     * Home Assistant restarts under an open to-do list. Its web server starts with `frontend` (bootstrap.py, stage 0),
     * before `history`, `logbook`, `todo` and `weather` (stage 2): a panel that reconnects in between is told
     * `unknown_command`.
     */
    private fun restartedTooEarly(c: HaDashboardClient): Heard {
        val heard = c.followTodo()
        awaitCondition("the first answer") { heard.events.get() == 1 }
        haStarts("NOT_RUNNING")
        server.notLoaded = setOf(todoFeed)
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(todoFeed).size == 2 }
        c.roundTrip()
        return heard
    }

    @Test
    fun aHeldSubscriptionOutlivesARestartThatHasntLoadedItsIntegrationYet() {
        val c = connected()
        val heard = restartedTooEarly(c)
        haStarts("STARTING")
        c.configUpdated()
        assertEquals("not before it runs", 2, server.commands(todoFeed).size)
        server.notLoaded = emptySet()
        haStarts("RUNNING", "todo")
        c.configUpdated()
        awaitCondition("heard again once Home Assistant runs") { heard.events.get() == 2 }
        c.configUpdated()
        assertEquals("sent once", 3, server.commands(todoFeed).size)
        assertEquals("nobody hears of the early refusal", emptyList<String?>(), heard.errors.toList())
    }

    /** `RUNNING` waits for the slowest integration, up to minutes; one without an entity goes out once its own has loaded. */
    @Test
    fun aHeldSubscriptionGoesOutOnceItsIntegrationHasLoaded() {
        server.historyStream = JSONObject().put("states", JSONObject())
        val c = connected()
        val feed = "history/stream"
        val heard = Heard()
        heard.stop = c.subscribeWsFresh({ JSONObject().put("type", feed) }, { _, _ -> heard.events.incrementAndGet() },
            { heard.errors += it?.optString("code") })
        awaitCondition("the first answer") { heard.events.get() == 1 }
        haStarts("NOT_RUNNING")
        server.notLoaded = setOf(feed)
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(feed).size == 2 }
        c.roundTrip()
        componentLoaded("logbook")
        c.roundTrip()
        c.roundTrip()
        assertEquals("another integration's", 2, server.commands(feed).size)
        server.notLoaded = emptySet()
        componentLoaded("history")
        awaitCondition("heard again while the rest still loads") { heard.events.get() == 2 }
        haStarts("RUNNING", "history")
        c.configUpdated()
        assertEquals("sent once", 3, server.commands(feed).size)
        assertEquals(emptyList<String?>(), heard.errors.toList())
    }

    private fun todoState(state: String) = entityState("todo.shopping", state)

    private fun entityState(id: String, state: String) = server.pushEvent(server.lastId("subscribe_entities")!!,
        JSONObject().put("a", JSONObject().put(id, JSONObject().put("s", state).put("a", JSONObject()))))

    /** `todo` loads a moment before its lists: asked for in between, Home Assistant knows no such entity. */
    @Test
    fun aHeldListGoesOutOnceItsEntityHasAState() {
        val c = connected()
        val heard = restartedTooEarly(c)
        server.notLoaded = emptySet()
        componentLoaded("todo")
        todoState("unavailable")
        c.roundTrip()
        c.roundTrip()
        assertEquals("not set up yet", 2, server.commands(todoFeed).size)
        todoState("unknown")
        awaitCondition("heard again while the rest still loads") { heard.events.get() == 2 }
        todoState("3")
        haStarts("RUNNING", "todo")
        c.configUpdated()
        assertEquals("sent once", 3, server.commands(todoFeed).size)
        assertEquals(emptyList<String?>(), heard.errors.toList())
    }

    @Test
    fun aHeldListRefusedAgainWaitsUntilHomeAssistantRuns() {
        val c = connected()
        val heard = restartedTooEarly(c)
        for (count in 1..3) todoState("$count")
        c.roundTrip()
        todoState("4")
        c.roundTrip()
        c.roundTrip()
        assertEquals("once, not with every change", 3, server.commands(todoFeed).size)
        server.notLoaded = emptySet()
        haStarts("RUNNING", "todo")
        c.configUpdated()
        awaitCondition("heard again") { heard.events.get() == 2 }
        assertEquals(4, server.commands(todoFeed).size)
        assertEquals(emptyList<String?>(), heard.errors.toList())
    }

    @Test
    fun aHeldSubscriptionRefusedWhenHomeAssistantRunsIsReportedOnce() {
        val c = connected()
        val heard = restartedTooEarly(c)
        haStarts("RUNNING")
        c.configUpdated()
        awaitCondition("the integration is gone for good") { heard.errors.isNotEmpty() }
        c.configUpdated()
        assertEquals(listOf<String?>("unknown_command"), heard.errors.toList())
        assertEquals(3, server.commands(todoFeed).size)
        assertEquals(0, c.heldCount())
    }

    @Test
    fun aHeldSubscriptionStoppedWhileHomeAssistantStartsIsNeverSent() {
        val c = connected()
        val heard = restartedTooEarly(c)
        assertEquals("it waits", emptyList<String?>() to 1, heard.errors.toList() to c.heldCount())
        val unsubscribed = server.commands("unsubscribe_events").size
        heard.stop()
        server.notLoaded = emptySet()
        haStarts("RUNNING", "todo")
        c.configUpdated()
        assertEquals(2, server.commands(todoFeed).size)
        assertEquals("Home Assistant has nothing to unsubscribe", unsubscribed, server.commands("unsubscribe_events").size)
        assertEquals(0, c.heldCount())
        assertEquals(1, heard.events.get())
    }

    /** It never says it runs: nothing is asked in a loop, and the next connection asks again. */
    @Test
    fun aHeldSubscriptionWaitingForTheStartGoesOutOnTheNextConnection() {
        val c = connected()
        val heard = restartedTooEarly(c)
        Thread.sleep(300)
        assertEquals(2, server.commands(todoFeed).size)
        server.notLoaded = emptySet()
        server.dropConnection()
        awaitConnection(3, "heard on the next connection") { heard.events.get() == 2 }
        assertEquals(3, server.commands(todoFeed).size)
        assertEquals(emptyList<String?>(), heard.errors.toList())
    }

    /** Before the connection's first `get_config` has answered nobody knows whether it's starting. */
    @Test
    fun aHeldSubscriptionRefusedBeforeTheConfigIsKnownIsSentOnceMore() {
        val c = connected()
        val heard = c.followTodo()
        awaitCondition("the first answer") { heard.events.get() == 1 }
        server.holdTypes += "get_config"
        server.notLoaded = setOf(todoFeed)
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(todoFeed).size == 2 }
        val refused = java.util.concurrent.CompletableFuture<Boolean>()
        c.callWs(JSONObject().put("type", todoFeed)) { _, _, _ -> refused.complete(true) } // after the held one's refusal
        refused.get(10, TimeUnit.SECONDS)
        val sent = server.commands(todoFeed).size
        assertEquals(emptyList<String?>(), heard.errors.toList())
        server.notLoaded = emptySet()
        server.release("get_config")
        awaitCondition("heard again") { heard.events.get() == 2 }
        assertEquals(sent + 1, server.commands(todoFeed).size)
    }

    /**
     * `weather` is loaded and its entity not set up yet: `invalid_entity_id` (weather/websocket_api.py). Tiles and More Info
     * wouldn't ask again; HA's weather card does, after two seconds.
     */
    @Test
    fun aHeldForecastRefusedBeforeItsEntityIsSetUpGoesOutOnceItHasAState() {
        val feed = "weather/subscribe_forecast"
        val c = connected()
        val heard = AtomicInteger()
        c.subscribeForecast("weather.home", "daily") { heard.incrementAndGet() }
        awaitCondition("the first answer") { heard.get() == 1 }
        haStarts("NOT_RUNNING", "weather")
        server.noEntity = setOf(feed)
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(feed).size == 2 }
        c.roundTrip()
        entityState("light.lounge_lamp", "on")
        c.roundTrip()
        c.roundTrip()
        assertEquals("not for another entity", 2, server.commands(feed).size)
        server.noEntity = emptySet()
        entityState("weather.home", "sunny")
        awaitCondition("heard again while the rest still loads") { heard.get() == 2 }
        haStarts("RUNNING", "weather")
        c.configUpdated()
        assertEquals("sent once", 3, server.commands(feed).size)
        assertEquals(1, c.heldCount())
    }

    /** A list deleted during the restart: its card hears so once Home Assistant runs, and at once from then on. */
    @Test
    fun aHeldListWhoseEntityIsGoneIsReportedOnceHomeAssistantRuns() {
        val c = connected()
        val heard = c.followTodo()
        awaitCondition("the first answer") { heard.events.get() == 1 }
        haStarts("STARTING", "todo")
        server.noEntity = setOf(todoFeed)
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(todoFeed).size == 2 }
        c.roundTrip()
        assertEquals("it may still come", emptyList<String?>(), heard.errors.toList())
        haStarts("RUNNING", "todo")
        c.configUpdated()
        awaitCondition("gone for good") { heard.errors.isNotEmpty() }
        c.configUpdated()
        assertEquals(listOf<String?>("invalid_entity_id"), heard.errors.toList())
        assertEquals(3, server.commands(todoFeed).size)
        val again = c.followTodo()
        awaitCondition("a running Home Assistant's answer is final") { again.errors.isNotEmpty() }
        assertEquals(4, server.commands(todoFeed).size)
        assertEquals(0, c.heldCount())
    }

    /** The page's states come in two subscriptions: while only the first is in, the store has the old connection's of the second. */
    @Test
    fun aStateFromBeforeTheReconnectSendsNothingAgain() {
        val feed = "weather/subscribe_forecast"
        val lamp = "light.lounge_lamp"
        fun state(id: String, state: String) = JSONObject().put(id, JSONObject().put("s", state).put("a", JSONObject()))
        server.initialEntities = state("weather.home", "sunny").put(lamp, state(lamp, "on").getJSONObject(lamp))
        val c = newClient()
        c.followEntities(setOf(lamp, "weather.home"), first = setOf(lamp))
        c.start(null)
        awaitCondition("the weather") { store.get("weather.home") != null }
        val heard = AtomicInteger()
        c.subscribeForecast("weather.home", "daily") { heard.incrementAndGet() }
        awaitCondition("the first answer") { heard.get() == 1 }
        haStarts("NOT_RUNNING", "weather")
        server.noEntity = setOf(feed)
        server.holdEntitySnapshot = true
        server.dropConnection()
        awaitConnection(2, "asked too early") { server.commands(feed).size == 2 }
        c.roundTrip()
        val parts = server.sockets.last().received.filter { it.optString("type") == "subscribe_entities" }
        assertEquals(listOf(lamp, "weather.home"), parts.map { it.getJSONArray("entity_ids").getString(0) })
        server.pushEvent(parts[0].getInt("id"), JSONObject().put("a", state(lamp, "off")))
        c.roundTrip()
        c.roundTrip()
        assertEquals("the weather isn't back", 2, server.commands(feed).size)
        server.noEntity = emptySet()
        server.pushEvent(parts[1].getInt("id"), JSONObject().put("a", state("weather.home", "sunny")))
        awaitCondition("the same state, from this connection") { heard.get() == 2 }
        assertEquals(3, server.commands(feed).size)
    }

    /** Restarted again before it ran: each connection asks once, and what waited for the first start waits for the second. */
    @Test
    fun aHeldSubscriptionAndAnOpenPageOutliveTwoRestartsInARow() {
        val c = lightsPage("light.kept", "light.deleted")
        val heard = restartedTooEarly(c)
        haStarts("STARTING")
        c.configUpdated()
        server.initialEntities = lamps("light.deleted")
        haStarts("NOT_RUNNING")
        server.dropConnection()
        awaitConnection(3, "too early again") { server.commands(todoFeed).size == 3 && server.commands("get_panels").size == 3 }
        c.roundTrip()
        c.roundTrip()
        haStarts("STARTING")
        c.configUpdated()
        assertEquals("nothing until it runs", 3 to listOf(listOf("light.kept", "light.deleted")), server.commands(todoFeed).size to lampsShown())
        server.notLoaded = emptySet()
        server.initialEntities = lamps("light.kept")
        haStarts("RUNNING", "todo")
        c.configUpdated()
        awaitCondition("both are back") { heard.events.get() == 2 && lampsShown().size == 2 }
        c.roundTrip()
        assertEquals("once", 4 to listOf(listOf("light.kept", "light.deleted"), listOf("light.kept")), server.commands(todoFeed).size to lampsShown())
        assertEquals(emptyList<String?>(), heard.errors.toList())
        assertTrue(listener.failedConfigs.isEmpty())
    }

    private fun lamps(vararg ids: String) = JSONObject().apply { ids.forEach { put(it, JSONObject().put("s", "on").put("a", JSONObject())) } }

    /** The lamps on each Lights page delivered so far. */
    private fun lampsShown() = listener.configs.filter { it.first == "light" }.map { (_, page) ->
        page.views.toString().let { drawn -> listOf("light.kept", "light.deleted").filter { it in drawn } }
    }

    private fun lightsPage(vararg ids: String, connect: (String) -> HaSocket = server::connect): HaDashboardClient {
        server.otherPanels = mapOf("light" to "light")
        server.initialEntities = lamps(*ids)
        return connected(dashboardPath = "light", connect = connect)
    }

    /** `RUNNING` right after the answer that says it starts: Home Assistant tells it once, to those who listen by then. */
    @Test
    fun aHomeAssistantThatRunsRightAfterTheConfigsAnswerIsNoticed() {
        val answered = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        lightsPage("light.kept", "light.deleted", connect = { url ->
            SpySocket(server.connect(url), after = { if (it.optString("type") == "get_config") answered.getAndSet(null)?.invoke() })
        })
        assertEquals(listOf(listOf("light.kept", "light.deleted")), lampsShown())
        haStarts("NOT_RUNNING")
        server.initialEntities = lamps("light.kept")
        answered.set {
            haStarts("RUNNING")
            server.eventSubscriptionId("core_config_updated")?.let { server.pushEvent(it, JSONObject().put("event_type", "core_config_updated")) }
        }
        server.dropConnection()
        awaitConnection(2, "drawn again") { lampsShown().size > 1 }
        assertEquals(listOf("light.kept"), lampsShown().last())
    }

    /** A page opened while it starts, whose settings answer late: its states were read before it ran, and it has run by then. */
    @Test
    fun aSecurityPageReadWhileHomeAssistantStartsIsReadAgainWhenItRunsMeanwhile() {
        haStarts("STARTING")
        val c = connected()
        server.otherPanels = mapOf("security" to "security")
        server.initialEntities = lamps("lock.early")
        server.pushPanelsUpdated()
        awaitCondition("the page is listed") { c.panels()?.components?.containsKey("security") == true }
        val settings = "frontend/get_system_data"
        server.holdTypes += settings
        c.fetchDashboard("security")
        awaitCondition("its settings asked for") { server.commands(settings).isNotEmpty() && "get_states" in server.answered }
        c.roundTrip()
        server.initialEntities = lamps("lock.early", "lock.late")
        haStarts("RUNNING")
        c.configUpdated()
        fun pages() = listener.configs.filter { it.first == "security" }.map { (_, page) ->
            page.views.toString().let { drawn -> listOf("lock.early", "lock.late").filter { it in drawn } }
        }
        assertEquals("it waits for its settings", emptyList<List<String>>(), pages())
        server.release(settings)
        awaitCondition("the page") { pages().isNotEmpty() }
        c.roundTrip()
        c.roundTrip()
        assertEquals("one page, with every lock", listOf(listOf("lock.early", "lock.late")), pages())
        assertEquals("read once more", 2, server.commands("get_states").size)
    }

    /** Whatever the reason: only a running Home Assistant's refusal is an answer, and it's asked for that once. */
    private fun refusedWhileItStarts(mistake: Boolean) {
        haStarts("NOT_RUNNING")
        val c = connected()
        server.failTemplate = true
        val before = server.commands("render_template").size
        val rendered = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String?>()
        c.subscribeTemplate("{{ states('sensor.slow') | float }}", { rendered += it }, { errors += it?.optString("code") })
        c.roundTrip()
        c.configUpdated()
        assertEquals("still starting", before + 1, server.commands("render_template").size)
        assertEquals(emptyList<String?>(), errors.toList())
        server.failTemplate = mistake
        haStarts("RUNNING")
        c.configUpdated()
        awaitCondition("its answer") { rendered.isNotEmpty() || errors.isNotEmpty() }
        c.configUpdated()
        assertEquals(if (mistake) listOf<String?>("template_error") else emptyList(), errors.toList())
        assertEquals(before + 2, server.commands("render_template").size)
        assertEquals(if (mistake) 0 else 1, c.heldCount())
        c.close()
    }

    @Test fun aHeldSubscriptionRefusedForAnyReasonWhileHomeAssistantStartsIsAskedOnceMoreWhenItRuns() = refusedWhileItStarts(mistake = false)
    @Test fun aMistakeRefusedWhileHomeAssistantStartsIsReportedOnceItRuns() = refusedWhileItStarts(mistake = true)

    /** Home Assistant says it runs before it has answered what was asked while it started. */
    @Test
    fun aRefusalFromTheStartThatComesOnceHomeAssistantRunsIsntFinal() {
        haStarts("NOT_RUNNING")
        val c = connected()
        server.failTemplate = true
        server.holdTypes += "render_template"
        val errors = CopyOnWriteArrayList<String?>()
        c.subscribeTemplate("{{ states('sensor.slow') | float }}", {}, { errors += it?.optString("code") })
        c.roundTrip()
        haStarts("RUNNING")
        c.configUpdated()
        assertEquals("it's on its way", 1, server.commands("render_template").size)
        server.release("render_template")
        awaitCondition("the running one's answer") { errors.isNotEmpty() }
        c.configUpdated()
        assertEquals(listOf<String?>("template_error"), errors.toList())
        assertEquals("asked once more", 2, server.commands("render_template").size)
        assertEquals(0, c.heldCount())
    }

    /** The Energy page is open, and Home Assistant restarts: it's back with nothing of Energy loaded yet. */
    private fun energyWhileStarting(): HaDashboardClient {
        gridEnergy()
        val c = connected(dashboardPath = "energy")
        haStarts("NOT_RUNNING")
        server.otherPanels = emptyMap()
        server.dropConnection()
        awaitConnection(2, "Energy isn't loaded") { c.panels()?.components?.containsKey("energy") == false }
        return c
    }

    /** `energy` lists its panel as it loads (its `async_setup`), a moment before Home Assistant's config says it's loaded. */
    private fun energyListed(c: HaDashboardClient) {
        server.otherPanels = mapOf("energy" to "energy")
        server.pushPanelsUpdated()
        awaitCondition("Energy's panel is listed") { c.panels()?.components?.containsKey("energy") == true }
        c.roundTrip()
        c.roundTrip()
    }

    private val energyPages get() = listener.configs.count { it.first == "energy" }

    @Test
    fun theOpenEnergyPageStaysWhileHomeAssistantRestarts() {
        val c = energyWhileStarting()
        energyListed(c)
        haStarts("STARTING")
        c.configUpdated()
        assertEquals("handed to Home Assistant's page", emptyList<Pair<String?, String>>(), listener.failedConfigs.toList())
        val pages = energyPages
        haStarts("RUNNING", "energy")
        c.configUpdated()
        awaitCondition("read again once it runs") { energyPages > pages }
        assertEquals("electricity", listener.configs.last().second.views.single().path)
        assertEquals(emptyList<Pair<String?, String>>(), listener.failedConfigs.toList())
    }

    /** Home Assistant sends no new config when an integration has loaded, and `RUNNING` waits for the slowest one. */
    @Test
    fun theOpenEnergyPageGoesOnAsSoonAsEnergyIsLoaded() {
        val c = energyWhileStarting()
        energyListed(c)
        val pages = energyPages
        haStarts("NOT_RUNNING", "energy")
        val asked = server.commands("get_config").size
        componentLoaded("sensor")
        componentLoaded("energy")
        awaitCondition("read again while the rest still loads") { energyPages > pages }
        c.roundTrip()
        assertEquals("the config, once, besides the round trip's", asked + 2, server.commands("get_config").size)
        assertEquals(emptyList<Pair<String?, String>>(), listener.failedConfigs.toList())
    }

    @Test
    fun theOpenEnergyPageGoesToHomeAssistantWhenItRunsWithoutEnergy() {
        val c = energyWhileStarting()
        energyListed(c)
        assertEquals("not before it runs", emptyList<Pair<String?, String>>(), listener.failedConfigs.toList())
        haStarts("RUNNING")
        c.configUpdated()
        awaitCondition("Energy isn't set up any more") { listener.failedConfigs.isNotEmpty() }
        assertEquals(listOf("energy" to HaDashboardClient.CONFIG_NOT_FOUND), listener.failedConfigs.toList())
    }

    @Test
    fun energyOpenedWhileHomeAssistantStartsWaitsForIt() {
        gridEnergy()
        haStarts("NOT_RUNNING")
        val c = newClient()
        c.start("energy")
        awaitCondition("the panel list and registries") { c.panels() != null && server.commands("config/area_registry/list").isNotEmpty() }
        c.roundTrip()
        c.roundTrip()
        assertTrue("${listener.failedConfigs}", listener.failedConfigs.isEmpty() && listener.configs.isEmpty())
        haStarts("RUNNING", "energy")
        c.configUpdated()
        awaitCondition("the page") { energyPages == 1 }
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test fun theOpenLightsPageStaysWhileHomeAssistantRestarts() = summaryPageStays("light", "light.kept", "light.deleted", "{}")
    @Test fun theOpenClimatePageStaysWhileHomeAssistantRestarts() = summaryPageStays("climate", "climate.kept", "climate.deleted", "{}")
    @Test fun theOpenSecurityPageStaysWhileHomeAssistantRestarts() = summaryPageStays("security", "lock.kept", "lock.deleted", "{}")
    @Test fun theOpenMaintenancePageStaysWhileHomeAssistantRestarts() =
        summaryPageStays("maintenance", "sensor.kept", "sensor.deleted", """{"device_class":"battery"}""")

    /**
     * ha-home-summary-panel-base.ts sets its page up again only when Home Assistant runs: until then the states come
     * back an integration at a time.
     */
    private fun summaryPageStays(panel: String, kept: String, deleted: String, attributes: String) {
        fun states(vararg ids: String) = JSONObject().apply { ids.forEach { put(it, JSONObject().put("s", "50").put("a", JSONObject(attributes))) } }
        server.otherPanels = mapOf(panel to panel)
        server.initialEntities = states(kept, deleted)
        val c = connected(dashboardPath = panel)
        fun pages() = listener.configs.filter { it.first == panel }.map { (_, page) ->
            page.views.toString().let { drawn -> listOf(kept, deleted).filter { it in drawn } }
        }
        assertEquals(listOf(listOf(kept, deleted)), pages())

        server.initialEntities = JSONObject()
        haStarts("NOT_RUNNING")
        server.dropConnection()
        awaitConnection(2, "the panels are known") { server.commands("get_panels").size == 2 }
        c.roundTrip()
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        server.initialEntities = states(deleted)
        haStarts("STARTING")
        c.configUpdated()
        Thread.sleep(700) // past the registry's own wait
        c.roundTrip()
        assertEquals("nothing new until it runs", listOf(listOf(kept, deleted)), pages())

        server.initialEntities = states(kept)
        haStarts("RUNNING")
        c.configUpdated()
        awaitCondition("drawn again once it runs: ${pages()}") { pages().size > 1 }
        c.roundTrip()
        c.roundTrip()
        assertEquals("once, without the one deleted meanwhile", listOf(listOf(kept, deleted), listOf(kept)), pages())
        assertTrue(listener.failedConfigs.isEmpty())
    }

    @Test
    fun aRefusedTemplateSubscriptionReportsErrorOnceAndIsNotSentAgain() {
        val c = connected()
        val rendered = LinkedBlockingQueue<String>()
        val errors = CopyOnWriteArrayList<JSONObject?>()
        // A transient disconnect does not trigger onError.
        val stopGood = c.subscribeTemplate("{{ now() }}", { rendered.put(it) }, { errors += it })
        assertEquals("21.5 °C", rendered.poll(10, TimeUnit.SECONDS))
        server.dropConnection()
        awaitConnection(2)
        assertEquals("21.5 °C", rendered.poll(10, TimeUnit.SECONDS))
        assertTrue("disconnect is not a template error", errors.isEmpty())
        stopGood()
        // A server refusal reports onError once and is not resent after a later reconnect.
        server.failTemplate = true
        c.subscribeTemplate("{{ bad() }}", { rendered.put(it) }, { errors += it })
        awaitCondition("refused template") { errors.size == 1 }
        assertEquals("template_error", errors.single()?.optString("code"))
        server.dropConnection()
        awaitConnection(3, "entities subscribed again") { server.commands("subscribe_entities").size == 3 }
        Thread.sleep(200)
        assertEquals(1, server.commands("render_template").count { it.optString("template") == "{{ bad() }}" })
        assertEquals(1, errors.size)
    }

    @Test
    fun aFreshSubscriptionIsBuiltAgainForEachConnectionAndSaysWhenItStartsOver() {
        val c = connected()
        val built = AtomicInteger(0)
        val events = LinkedBlockingQueue<Pair<String, Boolean>>()
        c.subscribeWsFresh({
            // A history window that follows the clock: each connection asks for the one it has then.
            JSONObject().put("type", "render_template").put("template", "window ${built.incrementAndGet()}")
        }, { ev, first -> events.put(ev.optString("result") to first) }, {})
        assertEquals("21.5 °C" to true, events.poll(10, TimeUnit.SECONDS))
        server.pushEvent(server.lastId("render_template")!!, JSONObject().put("result", "more"))
        assertEquals("more" to false, events.poll(10, TimeUnit.SECONDS))
        server.dropConnection()
        awaitConnection(2)
        assertEquals("the new connection's first event starts the stream over", "21.5 °C" to true, events.poll(10, TimeUnit.SECONDS))
        assertEquals(2, built.get())
        assertEquals("window 2", server.sockets.last().received.single { it.optString("type") == "render_template" }.getString("template"))
    }

    @Test
    fun aOneOffSubscriptionIsNotSentAgainOnTheNextConnection() {
        // A camera's WebRTC offer belongs to its connection: it isn't replayed on the next one.
        val c = connected()
        c.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", "todo.once"), {}, {}, resubscribe = false)
        awaitCondition("sent") { server.commands("todo/item/subscribe").size == 1 }
        server.dropConnection()
        awaitConnection(2, "entities subscribed again") { server.commands("subscribe_entities").size == 2 }
        Thread.sleep(200)
        assertEquals(1, server.commands("todo/item/subscribe").size)
    }

    // ---- Liveness and the token on a live connection (A §1, §7) ----

    // The client's timers run on a [ManualClock] here: a keep-alive tick or a pong check happens only when the test
    // moves the clock, never between its check and its assertion on a slow machine.

    @Test
    fun aHalfOpenConnectionIsNoticedAndReconnected() {
        // Nothing comes back, not even a close: HA's host lost power, or a router dropped the connection's state.
        val clock = ManualClock()
        val c = newClient(keepAliveMs = 150, pongTimeoutMs = 150, clock = clock, connect = { url ->
            // What a real socket's read does when the socket is closed under it.
            SpySocket(server.connect(url), ending = { throw java.net.SocketException("Socket closed") })
        })
        c.subscribeViewEntities(null)
        c.start(null)
        awaitCondition("connected") { listener.connected.size == 1 && server.commands("subscribe_entities").isNotEmpty() }
        server.answerPings = false
        // A keep-alive period at a time until a ping's check finds nothing heard since it went out.
        awaitCondition("closed as silent", tick = { clock.advance(150) }) { server.sockets.getOrNull(0)?.closed == true }
        awaitCondition("dropped as silent") { listener.disconnected.isNotEmpty() }
        assertEquals(HaDashboardClient.NO_ANSWER, listener.disconnected.single())
        server.answerPings = true
        // The clock stands still from here: the new connection sends no ping, so nothing but the drop can end it.
        awaitConnection(2)
        assertEquals("dropped once", 1, listener.disconnected.size)
    }

    private fun startPinging(clock: ManualClock, keepAliveMs: Long, pongTimeoutMs: Long): HaDashboardClient {
        val c = newClient(keepAliveMs = keepAliveMs, pongTimeoutMs = pongTimeoutMs, clock = clock)
        c.start(null)
        // Startup can queue the language fallback before keepAlive. Advancing then delays the first ping by a period.
        awaitCondition("connected, its first ping due") { listener.connected.size == 1 && clock.hasTaskDueIn(keepAliveMs) }
        return c
    }

    @Test
    fun aConnectionThatAnswersItsPingsIsKept() {
        val clock = ManualClock()
        val c = startPinging(clock, keepAliveMs = 100, pongTimeoutMs = 300)
        // Six keep-alive periods, each ping answered before the next: on the way, the checks of the first three fall due
        // (each 300 ms after its ping), and each finds its pong.
        for (n in 1..6) {
            clock.advance(100)
            awaitCondition("ping $n answered") { server.commands("ping").size == n && c.pendingCount() == 0 }
        }
        assertFalse("kept", server.sockets[0].closed)
        assertTrue(listener.disconnected.isEmpty())
        assertEquals(1, server.connectUrls.size)
    }

    @Test
    fun aConnectionLivingOnOtherTrafficWithoutPongsLeavesNoPingBehind() {
        // HA streams events but never answers a ping: the connection lives, and no ping's callback piles up.
        val clock = ManualClock()
        val c = startPinging(clock, keepAliveMs = 50, pongTimeoutMs = 50)
        val heard = AtomicInteger(0)
        c.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", "todo.shopping"), { heard.incrementAndGet() }, {})
        awaitCondition("subscribed, everything answered") { heard.get() == 1 && c.pendingCount() == 0 }
        val subscription = server.lastId("todo/item/subscribe")!!
        server.answerPings = false
        for (n in 1..10) {
            // Ping n goes out, and ping n - 1's check runs (it heard the event that came after it).
            clock.advance(50)
            awaitCondition("ping $n sent") { server.commands("ping").size == n }
            server.pushEvent(subscription, JSONObject().put("items", JSONArray()))
            awaitCondition("the event after ping $n heard") { heard.get() == n + 1 }
        }
        // Ping 10's check, as ping 11 goes out.
        clock.advance(50)
        assertFalse("kept alive by the traffic", server.sockets[0].closed)
        assertTrue(listener.disconnected.isEmpty())
        // Only the ping just sent waits for its check: none of the ten checked is left behind.
        assertEquals(1, c.pendingCount())
    }

    @Test
    fun theTokenIsAskedForAgainWhileTheConnectionLasts() {
        // HA's access tokens last 30 minutes and an authenticated socket never asks again on its own: the client does,
        // so the provider (which caches until a minute before expiry) hands its consumers a fresh one in time.
        val given = CopyOnWriteArrayList<String?>()
        val clock = ManualClock()
        val c = newClient(keepAliveMs = 100, clock = clock, tokens = { force, done ->
            tokenCalls += force
            val t = if (tokenCalls.size > 2) "refreshed-token" else FakeHaServer.TOKEN
            given += t
            done(HaToken.Ok(t))
        })
        c.start(null)
        awaitCondition("asked again on the live connection", tick = { clock.advance(100) }) { given.contains("refreshed-token") }
        assertTrue("never forced: the provider decides when to refresh", tokenCalls.none { it })
        assertEquals("the connection stays", 1, server.connectUrls.size)
    }

    @Test
    fun aBadAlertEntityIdDoesNotSilenceValidAlertEntities() {
        // #1696 item 2: HA's subscribe_entities validates entity_ids with cv.entity_ids, so one malformed id rejects
        // the whole subscription. Valid ids must be filtered before subscribing.
        server.systemData["security"] = JSONObject().put("alert_entities", JSONArray()
            .put(JSONObject().put("entity", "binary_sensor.smoke"))
            .put(JSONObject().put("entity", "Bad Id")))
        val c = connected(dashboardPath = "home")
        fun overview() = listener.configs.last().second.views.first().raw.toString()
        awaitCondition("overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        fun alertSubs() = server.commands("subscribe_entities").filter { m ->
            m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).any { a.getString(it) == "binary_sensor.smoke" } } == true
        }
        awaitCondition("alert entities subscribed") { alertSubs().isNotEmpty() }
        val ids = alertSubs().last().getJSONArray("entity_ids").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals("only valid entity ids are subscribed", listOf("binary_sensor.smoke"), ids)
        val subId = alertSubs().last().getInt("id")
        server.initialEntities.put("binary_sensor.smoke", JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "smoke")))
        server.pushEvent(subId, JSONObject().put("a", JSONObject().put("binary_sensor.smoke",
            JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "smoke")))))
        awaitCondition("alerts summary appears after valid entity event") { "\"summary\":\"alerts\"" in overview() }
        c.releaseDashboard()
    }

    @Test
    fun disconnectClearsFollowedAlertStatesToAvoidReconnectBurst() {
        // #1696 item 4: when the connection drops, the transport drops subscriptions, so GeneratedDashboards must clear
        // alertsKnown / alertStates immediately rather than leaving stale state until start() runs after reconnect.
        server.systemData["security"] = JSONObject().put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        val c = connected(dashboardPath = "home")
        awaitCondition("overview generated") { listener.configs.last().second.views.firstOrNull()?.strategy == false }
        awaitCondition("alert entities subscribed") {
            server.commands("subscribe_entities").any { m ->
                m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } == listOf("binary_sensor.smoke")
            }
        }
        val sub = server.commands("subscribe_entities").last { m ->
            m.optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map { a.getString(it) } } == listOf("binary_sensor.smoke")
        }
        server.pushEvent(sub.getInt("id"), JSONObject().put("a", JSONObject().put("binary_sensor.smoke",
            JSONObject().put("s", "off").put("a", JSONObject().put("device_class", "door")))))
        val gen = generatedOf(c)
        val alertsKnownField = gen.javaClass.getDeclaredField("alertsKnown").apply { isAccessible = true }
        val alertIdsField = gen.javaClass.getDeclaredField("alertIds").apply { isAccessible = true }
        awaitCondition("alertsKnown set") { alertsKnownField.getBoolean(gen) }
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("onConnectionEnded cleared followed alerts") {
            !transportOf(c).isAuthenticated && !alertsKnownField.getBoolean(gen) && (alertIdsField.get(gen) as List<*>).isEmpty()
        }
    }

    private fun transportOf(c: HaDashboardClient): dev.glassworks.engine.vitro.data.HaWsTransport =
        HaDashboardClient::class.java.getDeclaredField("transport").apply { isAccessible = true }.get(c) as dev.glassworks.engine.vitro.data.HaWsTransport

    @Test
    fun aFailedSecurityReadStillGetsAlertsFromSubscriptionEvent() {
        // #1696 item 5 (case 1): when the initial security read fails (non-transport protocol error) before any event
        // arrives, the security feed records {} so the subscription's first event with alerts triggers regeneration, and even
        // if subsequent security reads keep failing, the overview generates from the recorded event's value.
        val alerts = JSONObject().put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke").put("severity", "alert")))
        server.systemData["security"] = alerts
        server.failSystemDataKeys = setOf("security")
        server.holdTypes += "frontend/subscribe_system_data"
        val c = connected(dashboardPath = "home")
        fun overview() = listener.configs.last { it.first == "home" }.second.views.first().raw.toString()
        awaitCondition("overview generated without alerts after failed read") {
            listener.configs.lastOrNull { it.first == "home" }?.second?.views?.firstOrNull()?.strategy == false
        }
        assertFalse("no alerts after failed read", "\"summary\":\"alerts\"" in overview())
        server.release("frontend/subscribe_system_data")
        awaitCondition("subscription event triggers regeneration with alerts even while security reads keep failing") {
            "\"summary\":\"alerts\"" in overview()
        }
        c.releaseDashboard()
    }

    @Test
    fun aFailedSecurityReadAfterAnEventAlreadyRecordedUsesRecordedValue() {
        // #1696 item 5 (case 2): when the subscription event arrives before a failing security read settles (even when
        // every security read fails), the overview generates from the recorded event's value without losing alerts.
        val alerts = JSONObject().put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke").put("severity", "alert")))
        server.systemData["security"] = alerts
        server.failSystemDataKeys = setOf("security")
        server.holdTypes += "frontend/get_system_data"
        val c = newClient()
        c.subscribeViewEntities(null)
        c.start("home")
        awaitCondition("subscribe_system_data answered and event pushed") {
            server.systemDataFeed("security") != null && server.commands("frontend/get_system_data").size >= 2
        }
        Thread.sleep(150)
        server.release("frontend/get_system_data")
        fun overview() = listener.configs.last { it.first == "home" }.second.views.first().raw.toString()
        awaitCondition("failed read after event uses recorded alerts value") {
            listener.configs.any { it.first == "home" && it.second.views.firstOrNull()?.strategy == false } && "\"summary\":\"alerts\"" in overview()
        }
        c.releaseDashboard()
    }

    @Test
    fun anUnqueuedHomePanelAreaReadSettlesWithSendFailed() {
        // #1680 item 2: when transport.request returns -1 in readHome with no cached areas, fail() must get SEND_FAILED,
        // not "unknown_error".
        val c = connected(dashboardPath = "home")
        awaitCondition("home generated") { listener.configs.any { it.first == "home" } }
        val gen = generatedOf(c)
        val liveRunField = gen.javaClass.getDeclaredField("liveRun").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val liveRun = liveRunField.get(gen) as () -> Unit
        // Clear lastAreas and disconnect so transport.request returns -1 synchronously inside readHome.
        gen.javaClass.getDeclaredField("lastAreas").apply { isAccessible = true }.set(gen, null)
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("transport marked unauthenticated in failOutstanding") { !transportOf(c).isAuthenticated }
        listener.failedConfigs.clear()
        liveRun.invoke()
        awaitCondition("settled with error") { listener.failedConfigs.isNotEmpty() }
        assertEquals("home" to HaDashboardClient.SEND_FAILED, listener.failedConfigs.last())
    }

    @Test
    fun generatesOnlyAcceptsHomeStrategyAtHomePathAndDeliveredTracksActualDelivery() {
        // #1680 item 3: generates(raw, urlPath) rejects home strategy at other paths, and delivered is set only when
        // stillShown() allows actual delivery.
        val c = connected(dashboardPath = "wall-test")
        val gen = generatedOf(c)
        val homeRaw = JSONObject().put("strategy", JSONObject().put("type", "home"))
        assertTrue("home strategy at /home is generated", gen.generates(homeRaw, "home"))
        assertFalse("home strategy at /mydash is not generated", gen.generates(homeRaw, "mydash"))
        assertFalse("home strategy at default null path is not generated", gen.generates(homeRaw, null))

        // Verify delivered is NOT set when stillShown() returns false, so a subsequent run delivers the same config.
        val delivered = CopyOnWriteArrayList<DashboardConfig>()
        // Shown as its answer comes, and left while it's made: one left before that isn't made at all.
        val asked = AtomicInteger()
        var shown = false
        gen.own(50)
        gen.start(50, "home", homeRaw, server.haVersion, { shown || asked.getAndIncrement() == 0 }, { delivered += it }, {})
        val droppedField = gen.javaClass.getDeclaredField("dropped").apply { isAccessible = true }
        val deliveredField = gen.javaClass.getDeclaredField("delivered").apply { isAccessible = true }
        awaitCondition("first run dropped because not shown") { droppedField.getBoolean(gen) }
        assertTrue("nothing delivered while hidden", delivered.isEmpty())
        assertNull("delivered stays null until an actual delivery", deliveredField.get(gen))
        shown = true
        c.claimDashboard("home")
        // Trigger a fresh run of the same config: it must deliver because delivered was not set while hidden.
        val liveRunField = gen.javaClass.getDeclaredField("liveRun").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (liveRunField.get(gen) as? () -> Unit)?.invoke()
        awaitCondition("delivered once shown") { delivered.isNotEmpty() }
        assertNotNull("delivered recorded after actual delivery", deliveredField.get(gen))
    }

    @Test
    fun reclaimWhileDisconnectedDoesNotRunCallbacksUnderPathLock() {
        // #1680 item 4: claimDashboard must not invoke generated.reclaim's rerun while holding pathLock (when the socket
        // is down, synchronous settlement into onDashboardConfig would take entitySubLock under pathLock and throw
        // under LockOrderChecks, and would build a Home dashboard without system data).
        val c = connected(dashboardPath = "home")
        awaitCondition("home overview delivered") { listener.configs.any { it.first == "home" } }
        server.holdTypes += "lovelace/config"
        val asked = server.commands("lovelace/config").size
        c.fetchDashboard("wall-test")
        awaitCondition("other dashboard asked") { server.commands("lovelace/config").size > asked }
        // The starting dashboard settles synchronously without reading Home options, even on reclaim.
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        val genCalls = server.commands("frontend/get_system_data").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        val gen = generatedOf(c)
        val droppedField = gen.javaClass.getDeclaredField("dropped").apply { isAccessible = true }
        awaitCondition("dropped set") { droppedField.getBoolean(gen) }
        assertEquals("starting Home needs no options", genCalls, server.commands("frontend/get_system_data").size)

        // Disconnect and attempt claimDashboard("home") while listener takes entitySubLock on delivery.
        server.refuseConnections = true
        server.dropConnection()
        awaitCondition("transport marked unauthenticated in failOutstanding") { !transportOf(c).isAuthenticated }
        val beforeConfigs = listener.configs.size
        listener.onConfigCallback = { _, _ -> c.subscribeViewEntities(setOf("light.lounge_lamp")) }
        c.claimDashboard("home")
        assertEquals("no synthetic Home delivery while disconnected", beforeConfigs, listener.configs.size)
    }

    @Test
    fun stopIgnoresStaleFetchAndReclaimRefetchesAfterStop() {
        // #1680 item 5: stop(staleFetch) with fetch != owner leaves the newer generation running, and claimDashboard
        // after a generation stopped for another dashboard triggers a fresh fetch.
        val c = connected(dashboardPath = "home")
        awaitCondition("home overview delivered") { listener.configs.any { it.first == "home" } }
        val gen = generatedOf(c)
        val ownerField = gen.javaClass.getDeclaredField("owner").apply { isAccessible = true }
        val livePathField = gen.javaClass.getDeclaredField("livePath").apply { isAccessible = true }
        val currentOwner = ownerField.getInt(gen)
        assertFalse("stop with stale fetch returns false", gen.stop(currentOwner - 1))
        assertEquals("newer generation stays live", "home", livePathField.get(gen))

        // Switch to another non-generated dashboard (stops home's generation), then reclaim "home" -> refetches.
        c.fetchDashboard("wall-test")
        awaitCondition("wall-test shown") { listener.configs.any { it.first == "wall-test" } }
        assertNull("home generation stopped", livePathField.get(gen))
        val beforeHomeConfigs = listener.configs.count { it.first == "home" }
        c.claimDashboard("home")
        awaitCondition("reclaiming stopped generated dashboard refetches and delivers home") {
            listener.configs.count { it.first == "home" } > beforeHomeConfigs
        }
    }

    @Test
    fun aThrowingSnapshotListenerStillSettlesPendingSnapshots() {
        server.holdEntitySnapshot = true
        val c = newClient()
        val settled = AtomicInteger(0)
        c.onEntitySnapshotsSettled = { settled.incrementAndGet() }
        c.followEntities(setOf("light.lounge_lamp"), first = setOf("light.lounge_lamp"), additive = true)
        c.start(null)
        awaitCondition("subscribe sent") { server.commands("subscribe_entities").isNotEmpty() }
        assertTrue("snapshot is pending before first event", c.hasPendingEntitySnapshots())

        val overflow = StackOverflowError()
        val caught = CopyOnWriteArrayList<String>()
        VitroFailures.listener = { where, _, error -> if (error === overflow) caught += where }
        store.subscribe("light.lounge_lamp") { throw overflow }

        val subId = server.commands("subscribe_entities").last().getInt("id")
        server.pushEvent(subId, JSONObject().put("a", JSONObject()
            .put("light.lounge_lamp", JSONObject(FakeHaServer.ENTITIES_JSON).getJSONObject("light.lounge_lamp"))))
        awaitCondition("throwing snapshot still settles pending counter and notifies") {
            caught.isNotEmpty() && !c.hasPendingEntitySnapshots() && settled.get() == 1
        }
    }

    @Test
    fun languageChangeRegeneratesOriginalStatesAndDefaultConfigWithoutDoubleRegenAtStart() {
        // 1. Security panel: profile language arriving before HaText must not double-regenerate,
        // and an in-flight old-language generation must not deliver after language changes mid-run.
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("security" to "security", "home" to "home")
        server.initialEntities = JSONObject()
        server.entityRegistryDisplay = JSONObject().put("entities", JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = JSONArray()
        server.areaRegistry = JSONArray()
        HaText.install("en", mapOf("panel.security" to "Security", "ui.panel.lovelace.editor.section.default_section_title" to "New section"))
        val admin = server.currentUser ?: JSONObject().put("id", "admin").put("is_admin", true)
        val c = newClient(connect = userDataConnect(admin, null)).also { it.start("security") }
        awaitCondition("initial security panel delivered") { listener.configs.count { it.first == "security" } == 1 }
        c.roundTrip()
        val beforeLang = listener.configs.count { it.first == "security" }
        // Profile language changes to Hebrew before HaText arrives: no wasted regeneration yet.
        val langSub = requireNotNull(
            server.sockets.last().received.lastOrNull {
                it.optString("type") == "frontend/subscribe_user_data" && it.optString("key") == "language"
            }?.getInt("id"),
        ) { "language subscription missing" }
        server.pushEvent(langSub, JSONObject().put("value", JSONObject().put("language", "he")))
        awaitCondition("profile language applied") { dev.glassworks.engine.vitro.data.HaLocale.current.language == "he" }
        c.roundTrip()
        assertEquals("no double regen before HaText arrives", beforeLang, listener.configs.count { it.first == "security" })
        // Once Hebrew strings arrive, exactly one regeneration runs with the Hebrew title.
        HaText.install("he", mapOf("panel.security" to "אבטחה", "ui.panel.lovelace.editor.section.default_section_title" to "מקטע חדש"))
        generatedOf(c).configChanged()
        awaitCondition("security panel regenerates once in Hebrew") { listener.configs.count { it.first == "security" } == beforeLang + 1 }
        assertEquals("אבטחה", listener.configs.last().second.views.single().title)
        c.close()

        // 2. Old-language generated answer is suppressed when language changes while generation is in flight.
        listener.configs.clear()
        HaText.install("en", mapOf("panel.security" to "Security"))
        val statesBeforeInFlight = server.commands("get_states").size
        server.holdTypes += "get_states"
        val inFlight = started("security")
        awaitCondition("first security get_states in flight") { server.commands("get_states").size > statesBeforeInFlight }
        // Switch language to Hebrew while the English generation is still waiting for get_states.
        HaText.install("he", mapOf("panel.security" to "אבטחה"))
        generatedOf(inFlight).configChanged()
        server.release("get_states")
        awaitCondition("Hebrew security panel delivered") { listener.configs.any { it.first == "security" && it.second.views.single().title == "אבטחה" } }
        inFlight.roundTrip()
        assertEquals("old English answer was not delivered once Hebrew rerun was queued", listOf("אבטחה"), listener.configs.map { it.second.views.single().title })
        inFlight.close()

        // 3. OriginalStates strategy dashboard regenerates when language strings change.
        listener.configs.clear()
        HaText.install("en", mapOf("ui.panel.lovelace.strategy.original-states.empty_state_title" to "No entities"))
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))
        val orig = started("wall-test")
        awaitCondition("initial original-states delivered") { listener.configs.count { it.first == "wall-test" } == 1 }
        HaText.install("he", mapOf("ui.panel.lovelace.strategy.original-states.empty_state_title" to "אין ישויות"))
        generatedOf(orig).configChanged()
        awaitCondition("original-states regenerated in Hebrew") { listener.configs.count { it.first == "wall-test" } == 2 }
        orig.close()

        // 4. No-config default dashboard: strings arriving AFTER config on first start do NOT double-deliver;
        // a real language change through ensureStrings refetches on the normal path and delivers in Hebrew.
        listener.configs.clear()
        HaText.reset()
        HaFrontend.reset()
        val wordsGate = java.util.concurrent.CountDownLatch(1)
        val origin = FakeHaServer.BASE
        val served = mapOf(
            "$origin/" to """<html><script type="module" crossorigin src="/frontend_latest/app.def123.js"></script></html>""",
            "$origin/frontend_latest/app.def123.js" to
                """const r=JSON.parse('{"fragments":[],"translations":{"en":{"nativeName":"English","hash":"e1"},"he":{"nativeName":"עברית","isRTL":true,"hash":"h1"}}}');""",
            "$origin/static/translations/en-e1.json" to """{"ui":{"panel":{"lovelace":{"editor":{"section":{"default_section_title":"New section"}}}}}}""",
            "$origin/static/translations/he-h1.json" to """{"ui":{"panel":{"lovelace":{"editor":{"section":{"default_section_title":"מקטע חדש"}}}}}}""",
        )
        HaFrontend.fetch = { url -> wordsGate.await(10, TimeUnit.SECONDS); served[url]?.toByteArray() }
        server.missingDashboards = setOf("wall-test")
        val def = newClient(connect = userDataConnect(admin, null)).also { it.start("wall-test") }
        awaitCondition("initial defaultConfig delivered before HaText arrives") { listener.configs.count { it.first == "wall-test" } == 1 }
        assertEquals("default", listener.configs.last().second.strategyPanel)
        val fetchesBeforeWords = server.commands("lovelace/config").size

        // Now English words arrive AFTER the config on first start: must NOT double-deliver.
        wordsGate.countDown()
        assertTrue("English strings installed", HaFrontend.awaitIdle())
        def.roundTrip()
        assertEquals("en", HaText.language)
        assertEquals("no double delivery when first-start words arrive after config", 1, listener.configs.count { it.first == "wall-test" })
        assertEquals("no extra lovelace/config fetch on first-start words", fetchesBeforeWords, server.commands("lovelace/config").size)

        // Real profile language change to Hebrew through subscribe_user_data + HaFrontend.ensure -> refetches on normal path!
        awaitCondition("default client subscribed to language") {
            server.sockets.last().received.any { it.optString("type") == "frontend/subscribe_user_data" && it.optString("key") == "language" }
        }
        val defLangSub = requireNotNull(
            server.sockets.last().received.lastOrNull {
                it.optString("type") == "frontend/subscribe_user_data" && it.optString("key") == "language"
            }?.getInt("id"),
        ) { "default client language subscription missing" }
        server.pushEvent(defLangSub, JSONObject().put("value", JSONObject().put("language", "he")))
        awaitCondition("defaultConfig refetched and delivered in Hebrew") {
            listener.configs.count { it.first == "wall-test" } == 2
        }
        assertEquals("refetched via normal lovelace/config path", fetchesBeforeWords + 1, server.commands("lovelace/config").size)
        assertEquals("מקטע חדש", listener.configs.last().second.views.single().sections.single().cards.single().raw.optString("heading"))
        def.close()
    }

    @Test
    fun originalStatesFirstLoadGeneratesOnceAcrossArrivalOrdersAndNoOpPanelsUpdated() {
        server.haConfig.put("state", "RUNNING")
        server.initialEntities = JSONObject()
        server.entityRegistryDisplay = JSONObject().put("entities", JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = JSONArray()
        server.areaRegistry = JSONArray()
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))

        // Order A: core config and panels arrive AFTER original-states has generated; still only 1 generation.
        HaText.install("en", mapOf("ui.panel.lovelace.strategy.original-states.empty_state_title" to "No entities"))
        server.holdTypes += "get_config"
        val first = started("wall-test")
        awaitCondition("order A initial original-states delivered") { listener.configs.count { it.first == "wall-test" } == 1 }
        val statesBeforeConfig = server.commands("get_states").size
        server.release("get_config")
        first.roundTrip()
        assertEquals("late get_config does not re-generate original-states", 1, listener.configs.count { it.first == "wall-test" })
        assertEquals("late get_config sends no extra get_states", statesBeforeConfig, server.commands("get_states").size)
        first.close()

        // Order B: config, panels, and strings arrive normally, then panels_updated without a change does nothing.
        listener.configs.clear()
        val statesAtStart = server.commands("get_states").size
        val second = started("wall-test")
        awaitCondition("order B initial original-states delivered") { listener.configs.count { it.first == "wall-test" } == 1 }
        awaitCondition("second client subscribed to panels_updated") { server.eventSubscriptionId("panels_updated") != null }
        second.roundTrip()
        val statesAfterFirst = server.commands("get_states").size
        assertEquals("exactly one get_states on first load", 1, statesAfterFirst - statesAtStart)
        val panelsSub = requireNotNull(server.eventSubscriptionId("panels_updated"))
        val panelsBefore = server.commands("get_panels").size
        server.pushEvent(panelsSub, JSONObject())
        awaitCondition("panels_updated triggered get_panels") { server.commands("get_panels").size > panelsBefore }
        second.roundTrip()
        assertEquals("no-op panels_updated delivers nothing", 1, listener.configs.count { it.first == "wall-test" })
        assertEquals("no-op panels_updated sends no extra get_states", statesAfterFirst, server.commands("get_states").size)

        // Language change later regenerates original-states once in Hebrew.
        HaText.install("he", mapOf("ui.panel.lovelace.strategy.original-states.empty_state_title" to "אין ישויות"))
        generatedOf(second).configChanged()
        awaitCondition("original-states regenerated in Hebrew (configs=${listener.configs.size}, states=${server.commands("get_states").size})") {
            listener.configs.count { it.first == "wall-test" } == 2
        }
        assertEquals("אין ישויות", listener.configs.last().second.views.single().cards.single().raw.optString("title"))
        second.close()
    }

    @Test
    fun defaultConfigRefetchesWhenWordsArriveAfterEmptyDeliveryWithoutClasspathEnglish() {
        HaText.useClasspathEnglish = false
        try {
            listener.configs.clear()
            HaText.reset()
            HaFrontend.reset()
            val wordsGate = java.util.concurrent.CountDownLatch(1)
            val origin = FakeHaServer.BASE
            val served = mapOf(
                "$origin/" to """<html><script type="module" crossorigin src="/frontend_latest/app.def123.js"></script></html>""",
                "$origin/frontend_latest/app.def123.js" to
                    """const r=JSON.parse('{"fragments":[],"translations":{"en":{"nativeName":"English","hash":"e1"},"he":{"nativeName":"עברית","isRTL":true,"hash":"h1"}}}');""",
                "$origin/static/translations/en-e1.json" to """{"ui":{"panel":{"lovelace":{"editor":{"section":{"default_section_title":"New section"}}}}}}""",
                "$origin/static/translations/he-h1.json" to """{"ui":{"panel":{"lovelace":{"editor":{"section":{"default_section_title":"מקטע חדש"}}}}}}""",
            )
            HaFrontend.fetch = { url -> wordsGate.await(10, TimeUnit.SECONDS); served[url]?.toByteArray() }
            server.missingDashboards = setOf("wall-test")
            val admin = server.currentUser ?: JSONObject().put("id", "admin").put("is_admin", true)
            val c = newClient(connect = userDataConnect(admin, null)).also { it.start("wall-test") }
            awaitCondition("initial empty-heading defaultConfig delivered") { listener.configs.count { it.first == "wall-test" } == 1 }
            assertEquals("no classpath English: initial heading is empty", "", listener.configs.last().second.views.single().sections.single().cards.single().raw.optString("heading"))

            // English words arrive for the same language ("en"): heading changed "" -> "New section", so it MUST refetch.
            wordsGate.countDown()
            assertTrue("English strings installed", HaFrontend.awaitIdle())
            awaitCondition("refetched defaultConfig with English heading") { listener.configs.count { it.first == "wall-test" } == 2 }
            assertEquals("New section", listener.configs.last().second.views.single().sections.single().cards.single().raw.optString("heading"))
            val fetchesAfterEnglish = server.commands("lovelace/config").size

            // Normal start when heading is already "New section": strings arriving unchanged do NOT double-deliver.
            c.roundTrip()
            assertEquals("no extra delivery once heading matches", 2, listener.configs.count { it.first == "wall-test" })
            assertEquals("no extra lovelace/config fetch once heading matches", fetchesAfterEnglish, server.commands("lovelace/config").size)

            // Real language change to Hebrew: refetches once and delivers Hebrew heading.
            awaitCondition("client subscribed to language") {
                server.sockets.last().received.any { it.optString("type") == "frontend/subscribe_user_data" && it.optString("key") == "language" }
            }
            val langSub = requireNotNull(
                server.sockets.last().received.lastOrNull {
                    it.optString("type") == "frontend/subscribe_user_data" && it.optString("key") == "language"
                }?.getInt("id"),
            ) { "language subscription missing" }
            server.pushEvent(langSub, JSONObject().put("value", JSONObject().put("language", "he")))
            awaitCondition("defaultConfig refetched in Hebrew") { listener.configs.count { it.first == "wall-test" } == 3 }
            assertEquals("מקטע חדש", listener.configs.last().second.views.single().sections.single().cards.single().raw.optString("heading"))
            c.close()
        } finally {
            HaText.useClasspathEnglish = true
        }
    }
}
