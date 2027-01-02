/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.auth.HaSocket
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.ui.ImagePool
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPausedLooper
import org.robolectric.util.ReflectionHelpers
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Polls [cond] until it holds, running [tick] before each check (Robolectric tests pass a looper idle there).
 * Fails after [timeoutMs]. Background threads (the HA socket reader) are why this polls instead of joining.
 *
 * A timeout also says how long the longest pause between two checks was, and how long the JVM spent in garbage
 * collection meanwhile. Each check comes 10 ms after the last (plus what [tick] and [cond] take), so in a wait whose
 * checks are quick, a pause of seconds means the whole JVM stood still (a long GC, a starved runner), not the code the
 * test waits on.
 */
fun awaitCondition(
    message: String,
    timeoutMs: Long = 10_000,
    tick: () -> Unit = {},
    cond: () -> Boolean,
) {
    val start = System.nanoTime()
    val gcAtStart = gcMillis()
    val deadline = start + timeoutMs * 1_000_000L
    var last = start
    var longestPause = 0L
    while (true) {
        tick()
        if (cond()) return
        val now = System.nanoTime()
        longestPause = maxOf(longestPause, now - last)
        last = now
        if (now > deadline) {
            throw AssertionError(
                "Timed out after $timeoutMs ms waiting for: $message (longest pause between checks " +
                    "${longestPause / 1_000_000} ms, ${gcMillis() - gcAtStart} ms in GC)",
            )
        }
        Thread.sleep(10)
    }
}

/** The JVM's time in garbage collection so far, every collector together. */
private fun gcMillis(): Long =
    java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().sumOf { it.collectionTime.coerceAtLeast(0) }

/**
 * The state and stack of every thread an [dev.glassworks.engine.vitro.data.HaDashboardClient] runs (`vitro-ha-ws`, its
 * reader; `vitro-ha-send`, its writer; its timer and auth watchdog), for a timeout's message: a reader that died, hangs
 * or sleeps in its backoff shows here.
 */
fun haClientThreads(): String =
    Thread.getAllStackTraces().entries.filter { it.key.name.startsWith("vitro-ha-") }.sortedBy { it.key.name }
        .joinToString("\n") { (t, stack) -> "${t.name} ${t.state}\n    " + stack.take(25).joinToString("\n    ") }
        .ifEmpty { "none" }

/**
 * A clock for [dev.glassworks.engine.vitro.data.HaDashboardClient]'s timers (its `scheduler`) that moves only when a
 * test calls [advance]: what falls due then runs on the test's thread, in order, so a keep-alive tick or a pong check
 * can't land between a test's check and its assertion, however slow the machine is.
 */
class ManualClock {
    private class Task(val at: Long, val seq: Long, val block: () -> Unit)

    private val lock = Any()
    private var now = 0L
    private var seq = 0L
    private val tasks = java.util.PriorityQueue<Task>(compareBy<Task>({ it.at }, { it.seq }))

    fun schedule(delayMs: Long, block: () -> Unit): Boolean {
        synchronized(lock) { tasks += Task(now + delayMs, seq++, block) }
        return true
    }

    /** How many tasks wait for the clock. */
    fun waiting(): Int = synchronized(lock) { tasks.size }

    /** Whether a task is scheduled for exactly [delayMs] from the current time. */
    fun hasTaskDueIn(delayMs: Long): Boolean = synchronized(lock) { tasks.any { it.at == now + delayMs } }

    /** Moves the clock on by [ms], running every task due by then (a task scheduled on the way runs too if due). */
    fun advance(ms: Long) {
        val target = synchronized(lock) { now + ms }
        while (true) {
            val task = synchronized(lock) {
                tasks.peek()?.takeIf { it.at <= target }?.also {
                    tasks.poll()
                    now = it.at
                }
            } ?: break
            task.block()
        }
        synchronized(lock) { now = target }
    }
}

/**
 * One hardware frame of [v]'s window, as Android's renderer draws it (Robolectric's native graphics record real display
 * lists): pending messages run first (unless not [idle]: a frame before a posted swap runs), then [beforeFrame], then the root records again only if it was invalidated
 * itself. Otherwise each parent rebuilds just the display lists of the views that changed below it, straight from its
 * own list, without running its draw or `drawChild`. A throw comes out as it would on a panel.
 */
fun hardwareFrame(v: View, idle: Boolean = true, beforeFrame: () -> Unit = {}) {
    if (idle) org.robolectric.shadows.ShadowLooper.idleMainLooper()
    beforeFrame()
    val root = v.rootView
    val recreate = View::class.java.getDeclaredField("mRecreateDisplayList").apply { isAccessible = true }
    recreate.setBoolean(root, root.isInvalidated())
    privateFlags.setInt(root, privateFlags.getInt(root) and pflagInvalidated.inv())
    try {
        View::class.java.getDeclaredMethod("updateDisplayListIfDirty").apply { isAccessible = true }.invoke(root)
    } catch (e: java.lang.reflect.InvocationTargetException) {
        throw e.cause ?: e
    } finally {
        recreate.setBoolean(root, false)
    }
}

// Lazily: the file's other helpers run in plain JVM tests too, where View is a stub without these fields.
private val privateFlags by lazy { View::class.java.getDeclaredField("mPrivateFlags").apply { isAccessible = true } }
private val pflagInvalidated by lazy { View::class.java.getDeclaredField("PFLAG_INVALIDATED").apply { isAccessible = true }.getInt(null) }

/** The view asked to record its display list again ([View.invalidate]) and hasn't yet. */
fun View.isInvalidated(): Boolean = privateFlags.getInt(this) and pflagInvalidated != 0

/**
 * An in-memory Home Assistant WebSocket API, speaking just enough of the real protocol for [HaDashboardClient]:
 * `auth_required` -> `auth` -> `auth_ok` / `auth_invalid`, then request/`result` pairs and `event` pushes.
 *
 * Every message the client sends lands in [received] in order, so tests assert on the wire. [connect] has the
 * `(String) -> HaSocket` shape both [HaDashboardClient] and `VitroEngine` take. Addresses are RFC 5737.
 */
/**
 * Serves no HA frontend files (HaFrontend) or web fonts (WebFonts) for each test, and puts back the fetchers that
 * were there after it. Both are fetched over HTTP, not through [FakeHaServer]'s socket: without this a test's clients
 * would go to the network for them (192.0.2.10 only times out, on the shared frontend/font workers, and a late font
 * result posted as a test ends is dropped with Robolectric's looper, leaving [dev.glassworks.engine.vitro.fonts.WebFonts.pending]
 * stuck for every later parity render, #4889). A test that serves them sets [dev.glassworks.engine.vitro.data.HaFrontend.fetch]
 * or [dev.glassworks.engine.vitro.fonts.WebFonts.fetcher] itself, after this has run.
 */
class NoHaFrontendFetch : org.junit.rules.ExternalResource() {
    private var saved: ((String) -> ByteArray?)? = null
    private var savedFonts: dev.glassworks.engine.vitro.fonts.WebFonts.Fetcher? = null
    private var fontBefore = 0

    override fun before() {
        // First, so that nothing is stubbed if it fails. An earlier test's job that lands during this one isn't counted.
        fontBefore = fontWorkLeft()
        saved = dev.glassworks.engine.vitro.data.HaFrontend.fetch
        dev.glassworks.engine.vitro.data.HaFrontend.fetch = { null }
        savedFonts = dev.glassworks.engine.vitro.fonts.WebFonts.fetcher
        dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = dev.glassworks.engine.vitro.fonts.WebFonts.Fetcher { _, _, _ -> null }
    }

    override fun after() {
        try {
            // A read the test's clients queued may still be waiting on the shared thread: retire it first (reset drops the
            // owner, so a queued read skips its fetch) and let the thread drain while the stub is in, or it would reach
            // the network with the fetch put back.
            dev.glassworks.engine.vitro.data.HaFrontend.reset()
            dev.glassworks.engine.vitro.data.HaFrontend.awaitIdle()
            // WebFonts is the same: FakeHaServer carries a `type: css` resource, so a VitroView test starts stylesheet
            // jobs on the shared font worker. Drain this test's own jobs while the stub is still in and before
            // Robolectric discards its main looper (#4889).
            dev.glassworks.engine.vitro.fonts.WebFonts.reset()
            if (dev.glassworks.engine.vitro.fonts.WebFonts.pending.get() > fontBefore) {
                awaitWebFontJobs(fontBefore)
            }
        } finally {
            saved?.let { dev.glassworks.engine.vitro.data.HaFrontend.fetch = it }
            savedFonts?.let { dev.glassworks.engine.vitro.fonts.WebFonts.fetcher = it }
        }
    }
}

/**
 * For a test that signs in through [dev.glassworks.auth.HaAuth] itself: takes the stored sign-in away after it, once its
 * [org.junit.After] has run. HaAuth lives as long as the JVM, and so would the sign-in: Vitro then rightly keeps the
 * token from every other Home Assistant ([PanelOrigin.tokenAllowed]) in the test classes that come later.
 */
class NoSignInLeft : org.junit.rules.ExternalResource() {
    override fun after() {
        val auth = dev.glassworks.auth.HaAuth
        val prefs = auth.javaClass.getDeclaredField("prefs").apply { isAccessible = true }.get(auth) as? dev.glassworks.KioskPrefs
        prefs?.auth = null
        check(auth.signedInBase == null) { "this test's sign-in is still stored" }
    }
}

class FakeHaServer {
    companion object {
        const val TOKEN = "test-token"
        const val BASE = "http://192.0.2.10:8123"
        private const val CLOSED = "\u0000closed\u0000"

        /** Home Assistant's `subscribe_entities` initial `a` payload for a made-up home. */
        const val ENTITIES_JSON = """{
          "light.lounge_lamp": {"s": "on", "a": {"friendly_name": "Lounge Lamp", "brightness": 128, "rgb_color": [255, 180, 60]}, "lc": 1700000000.5, "lu": 1700000001.0},
          "sensor.kitchen_temp": {"s": "21.5", "a": {"friendly_name": "Kitchen Temperature", "unit_of_measurement": "°C", "device_class": "temperature"}, "lc": 1700000000.0, "lu": 1700000002.0},
          "binary_sensor.front_door": {"s": "off", "a": {"friendly_name": "Front Door", "device_class": "door"}, "lc": 1700000000.0, "lu": 1700000000.0},
          "sensor.unreferenced_power": {"s": "340", "a": {"unit_of_measurement": "W"}, "lc": 1700000000.0, "lu": 1700000000.0}
        }"""

        /** A dashboard with a Sections view and a Panel view holding one unknown custom card (a Tier 3 island). */
        const val DASHBOARD_JSON = """{
          "title": "Test Home",
          "views": [
            {"title": "Living", "path": "living", "type": "sections", "sections": [
              {"type": "grid", "cards": [
                {"type": "tile", "entity": "light.lounge_lamp"},
                {"type": "entities", "title": "Sensors", "entities": ["sensor.kitchen_temp", "binary_sensor.front_door"]},
                {"type": "custom:mushroom-entity-card", "entity": "light.lounge_lamp"}
              ]}
            ]},
            {"title": "Wall", "path": "wall", "type": "panel", "cards": [
              {"type": "custom:acme-wall-card", "rooms": [{"name": "Lounge", "lights": ["light.lounge_lamp"]}]}
            ]}
          ]
        }"""
    }

    /** Tokens `auth` accepts. Empty means every token is `auth_invalid`. */
    @Volatile var acceptedTokens: Set<String> = setOf(TOKEN)
    /** The release `auth_ok` names, unless [haConfig] has one: Home Assistant gives the same in both ([release]). */
    @Volatile var haVersion: String = "2026.11.0"
    private val release get() = haConfig.optString("version").ifEmpty { haVersion }

    /** What a new connection hears first. Null sends nothing (the client waits for a greeting). */
    @Volatile var greeting: () -> JSONObject? = { JSONObject().put("type", "auth_required").put("ha_version", release) }

    /** Makes [connect] throw, like an unreachable host. */
    @Volatile var refuseConnections: Boolean = false

    /** `call_service` answers with this error (HA's error object); null answers as usual. */
    @Volatile var callServiceError: JSONObject? = null

    /** `frontend/get_translations`'s `exceptions` resources (flat keys, as HA answers); other categories fail as before. */
    @Volatile var exceptionTranslations: JSONObject = JSONObject()

    /**
     * `frontend/get_translations`'s `entity_component` resources (flat keys, `component.<domain>.entity_component.…`):
     * all of them for a request with no `integration` (HA's every loaded component), else those of the domains it
     * names. Null refuses the category (`unknown_command`), as before.
     */
    @Volatile var componentTranslations: JSONObject? = null

    /** `frontend/get_translations`'s `entity` resources (`component.<integration>.entity.…`), as [componentTranslations]. */
    @Volatile var entityTranslations: JSONObject? = null

    /** `frontend/get_translations`'s `title` resources (`component.<domain>.title`). */
    @Volatile var titleTranslations: JSONObject = JSONObject()

    @Volatile var haConfig: JSONObject = JSONObject(
        """{"location_name": "Test Home", "time_zone": "UTC", "unit_system": {"temperature": "°C", "length": "km"}}""",
    )
    @Volatile var themes: JSONObject = JSONObject(
        """{"default_theme": "default", "default_dark_theme": "glass_night", "themes": {
             "glass_night": {"primary-color": "#ff5722", "primary-background-color": "#0a0a14"},
             "night": {"primary-color": "#123456", "modes": {"dark": {"primary-text-color": "#ffffff"}}}}}""",
    )
    @Volatile var dashboards: org.json.JSONArray = org.json.JSONArray(
        """[{"url_path": "wall-test", "title": "Wall Test", "icon": "mdi:tablet", "require_admin": false},
            {"url_path": "", "title": "No path, skipped"},
            {"url_path": "admin-only", "require_admin": true}]""",
    )
    @Volatile var resources: org.json.JSONArray = org.json.JSONArray(
        """[{"url": "/hacsfiles/acme/acme-card.js", "type": "module"},
            {"url": "/local/island.css", "type": "css"},
            {"url": "/local/legacy.js"},
            {"type": "module"}]""",
    )
    @Volatile var dashboardConfig: JSONObject = JSONObject(DASHBOARD_JSON)

    /** Configs of their own, by url path (`lovelace` for none): the others answer [dashboardConfig]. */
    @Volatile var dashboardConfigs: Map<String, JSONObject> = emptyMap()

    /** Dashboards HA has no saved config for: `lovelace/config` answers `config_not_found`. */
    @Volatile var missingDashboards: Set<String> = setOf("missing")

    /** Unlike [missingDashboards], these have lost the panel too. */
    @Volatile var deletedDashboards: Set<String> = emptySet()

    /**
     * HA's panels that are no Lovelace dashboard, url path to `component_name` (`light` to `light`, the Home panel's
     * summaries'): in `get_panels`, and `lovelace/config` answers `config_not_found` for them, as HA core does for a
     * url path that is no dashboard.
     */
    @Volatile var otherPanels: Map<String, String> = emptyMap()
    @Volatile var yamlPanels: Set<String> = emptySet()
    /** Overview is a dashboard of its own (`lovelace`), as Home Assistant moved an old one to. */
    @Volatile var overviewDashboard = false
    @Volatile var yamlResources = false
    @Volatile var panelTitles: Map<String, String> = emptyMap()

    /**
     * Error codes the next `lovelace/config` requests answer with, one per request, before the config (HA still
     * starting answers `unknown_command`). Empty: every request is answered as usual.
     */
    val configFailures = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** `lovelace/config` answers every request with this error code; null answers as usual. */
    @Volatile var configError: String? = null
    @Volatile var initialEntities: JSONObject = JSONObject(ENTITIES_JSON)
    @Volatile var history: JSONObject = JSONObject("""{"states": {}}""")
    /** Commands of integrations Home Assistant hasn't loaded yet: `unknown_command`, as while it starts. */
    @Volatile var notLoaded: Set<String> = emptySet()

    /** Commands whose integration is loaded and whose entity isn't set up yet, or gone: `invalid_entity_id`. */
    @Volatile var noEntity: Set<String> = emptySet()

    /** `history/stream`'s first event; null: `unknown_command`. */
    @Volatile var historyStream: JSONObject? = null

    /** `history/history_during_period` answers with an error. */
    @Volatile var failHistory: Boolean = false
    @Volatile var templateResult: Any = "21.5 °C"
    @Volatile var failTemplate = false

    val todoItems = org.json.JSONArray()

    /** `media_player/browse_media`'s folders, by content id: "" is the root. */
    @Volatile var mediaFolders: Map<String, JSONObject> = emptyMap()

    /** `weather/subscribe_forecast`'s first event: the forecast list (HA's `forecast` array). */
    @Volatile var forecast: org.json.JSONArray = org.json.JSONArray(
        """[{"datetime": "2026-11-25T12:00:00+00:00", "condition": "sunny", "temperature": 14.0, "templow": 6.0}]""",
    )

    /**
     * False: a `ping` goes unanswered, as on a half-open connection (HA's host lost power, a router dropped it) where
     * nothing reaches the panel and nothing says so.
     */
    @Volatile var answerPings: Boolean = true

    /** Every calendar's events (`calendar/event/subscribe`). Null: this server knows no calendars. */
    @Volatile var calendarEvents: org.json.JSONArray? = null

    /**
     * `auth/current_user`'s answer, the signed-in user: an administrator unless a test says otherwise; null refuses it
     * (`unknown_command`).
     */
    @Volatile var currentUser: JSONObject? = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": true}""")

    /** `frontend/get_user_data` with HA's profile key `theme`. Null means no synced preference yet. */
    @Volatile var themeUserData: JSONObject? = null

    /** When supplied, HA sends the initial subscription value before acknowledging the subscription. */
    @Volatile var initialThemeEvent: JSONObject? = null

    /** `lovelace/dashboards/list` answers with an error. */
    @Volatile var failDashboardList: Boolean = false

    /**
     * `frontend/update_panel`'s `require_admin` overrides, by panel: what `get_panels` applies over the dashboard's own
     * `require_admin` (HA core 2026.11's `websocket_get_panels`), and `lovelace/dashboards/list` doesn't show.
     */
    val panelRequireAdmin = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** `get_panels` answers with an error. */
    @Volatile var failPanels: Boolean = false

    /**
     * `get_panels` as HA core 2026.11 answers it for [currentUser]: the default dashboard (`lovelace`) and every listed
     * or config-less dashboard, each with its override over its own `require_admin`, an admin-only one only for an
     * administrator.
     */
    fun panels(): JSONObject {
        val admin = currentUser?.optBoolean("is_admin", false) == true
        val own = LinkedHashMap<String, Boolean>().apply { put("lovelace", false) }
        for (i in 0 until dashboards.length()) {
            val d = dashboards.optJSONObject(i) ?: continue
            val path = d.optString("url_path", "").ifEmpty { continue }
            own[path] = d.optBoolean("require_admin", false)
        }
        missingDashboards.forEach { own.putIfAbsent(it, false) }
        val out = JSONObject()
        for ((path, requireAdmin) in own) {
            if (path in deletedDashboards) continue
            val effective = panelRequireAdmin[path] ?: requireAdmin
            if (effective && !admin) continue
            out.put(path, JSONObject().put("component_name", "lovelace").put("url_path", path).put("require_admin", effective))
        }
        if (overviewDashboard) out.optJSONObject("lovelace")?.put("config", JSONObject().put("mode", "storage"))
        for (path in yamlPanels) out.optJSONObject(path)?.put("config", JSONObject().put("mode", "yaml"))
        for ((path, component) in otherPanels) out.put(path, JSONObject().put("component_name", component).put("url_path", path).put("require_admin", false))
        for ((path, title) in panelTitles) out.optJSONObject(path)?.put("title", title)
        return out
    }

    /**
     * HA changed its panels (`frontend/update_panel`, a dashboard added or removed): `panels_updated` on the newest connection.
     * The client subscribes just after its first `get_panels` answer, so this waits for that.
     */
    fun pushPanelsUpdated() {
        awaitCondition("panels_updated subscribed") { eventSubscriptionId("panels_updated") != null }
        pushEvent(eventSubscriptionId("panels_updated")!!, JSONObject().put("event_type", "panels_updated"))
    }

    /** `get_states` goes unanswered until [releaseStates], as from a busy Home Assistant. */
    @Volatile var holdStates: Boolean = false
    private val heldStates = ArrayList<Pair<Socket, Int>>()

    /** Answers the `get_states` [holdStates] held, and stops holding them. */
    fun releaseStates() {
        val held = synchronized(heldStates) { holdStates = false; heldStates.toList().also { heldStates.clear() } }
        held.forEach { (sock, id) -> ok(sock, id, statesList()) }
    }

    /** `entity_component` translations go unanswered until [releaseComponentTranslations], as on a slow connection. */
    @Volatile var holdComponentTranslations: Boolean = false
    private val heldComponentTranslations = ArrayList<Triple<Socket, Int, JSONObject>>()

    /** Answers the `entity_component` translations [holdComponentTranslations] held, and stops holding them. */
    fun releaseComponentTranslations() {
        val held = synchronized(heldComponentTranslations) {
            holdComponentTranslations = false
            heldComponentTranslations.toList().also { heldComponentTranslations.clear() }
        }
        held.forEach { (sock, id, m) -> answerComponentTranslations(sock, id, m) }
    }

    private fun answerComponentTranslations(sock: Socket, id: Int, m: JSONObject) {
        componentTranslations?.let { all ->
            val names = m.optJSONArray("integration")?.let { a -> (0 until a.length()).map { a.getString(it) } }
            val res = JSONObject()
            for (k in all.keys()) if (names == null || names.any { k.startsWith("component.$it.") }) res.put(k, all.get(k))
            ok(sock, id, JSONObject().put("resources", res))
        } ?: fail(sock, id, "unknown_command")
    }

    /** `get_states`' answer: `hass.states` as a list, from the same states `subscribe_entities` answers with. */
    private fun statesList() = org.json.JSONArray().apply {
        for (k in initialEntities.keys()) {
            val e = initialEntities.getJSONObject(k)
            put(JSONObject().put("entity_id", k).put("state", e.optString("s")).put("attributes", e.optJSONObject("a") ?: JSONObject()))
        }
    }

    /** `get_panels` goes unanswered until [releasePanels], as on a slow connection. */
    @Volatile var holdPanels: Boolean = false
    private val heldPanels = ArrayList<Pair<Socket, Int>>()

    /** Answers the `get_panels` [holdPanels] held, and stops holding them. */
    fun releasePanels() {
        val held = synchronized(heldPanels) { holdPanels = false; heldPanels.toList().also { heldPanels.clear() } }
        held.forEach { (sock, id) -> ok(sock, id, panels()) }
    }

    /** `auth/current_user` goes unanswered, for a test to answer it later (on [sockets]). */
    @Volatile var holdCurrentUser: Boolean = false

    /**
     * `subscribe_entities` is acknowledged but its first event (the snapshot) never comes, as from a Home Assistant
     * still gathering it: a view's first build keeps waiting for its states. (An empty snapshot ends that wait at once:
     * every entity is then known not to exist.)
     */
    @Volatile var holdEntitySnapshot: Boolean = false

    /** `subscribe_entities` asking for any of these ids is refused (`home_assistant_error`), as by an HA in trouble. */
    @Volatile var refuseEntityIds: Set<String> = emptySet()

    /** `config/entity_registry/list_for_display`'s answer; null refuses it (`unknown_command`). */
    @Volatile var entityRegistryDisplay: JSONObject? = null

    /** `config/device_registry/list`'s answer; null refuses it. */
    @Volatile var deviceRegistry: org.json.JSONArray? = null
    @Volatile var holdAssistDevices = false
    @Volatile var assistDevices: org.json.JSONArray? = null
    @Volatile var assistPipelines: JSONObject? = null

    /**
     * The frontend's system data (`frontend/get_system_data` and `frontend/subscribe_system_data`, whose first event is
     * the value), by key: none set is `value: null`, as HA answers.
     */
    val systemData = java.util.concurrent.ConcurrentHashMap<String, JSONObject>().apply {
        // Set up lately: a home from before 2026.2 has the welcome on Home ([HomeWelcomeTest]).
        put("core", JSONObject().put("onboarded_version", "2026.10.1"))
    }

    /** The signed-in user's data (`frontend/subscribe_user_data`), by key: one that isn't here is refused, as before. */
    val userData = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    /** The default dashboard of the user or the system ([scope]) becomes [path] (null: none), for every subscription on the newest connection. */
    fun pushDefaultPanel(scope: String, path: String?) {
        val value = JSONObject().putOpt("default_panel", path)
        (if (scope == "user") userData else systemData)["core"] = value
        sockets.last().received.filter { it.optString("type") == "frontend/subscribe_${scope}_data" && it.optString("key") == "core" }
            .forEach { pushEvent(it.getInt("id"), JSONObject().put("value", value)) }
    }

    /** `usage_prediction/common_control`'s entities (the Home overview's predicted common controls). */
    @Volatile var commonControls: List<String> = emptyList()

    /** `frontend/get_system_data` keys that fail (`home_assistant_error`) while set. */
    @Volatile var failSystemDataKeys: Set<String> = emptySet()

    /** `frontend/subscribe_system_data` keys that are refused (`home_assistant_error`) while set. */
    @Volatile var refuseSystemDataFeeds: Set<String> = emptySet()

    /** `config/area_registry/list` and `get_config` fail (`unknown_error`) while set. */
    @Volatile var failAreaRegistry: Boolean = false
    /** `config/device_registry/list` answers with success and no list. */
    @Volatile var nullDeviceRegistry: Boolean = false
    @Volatile var failGetConfig: Boolean = false

    /** `get_states` fails (`unknown_error`) while set. */
    @Volatile var failStates: Boolean = false

    /** `config/area_registry/list`'s answer. */
    @Volatile var areaRegistry: org.json.JSONArray = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge"}]""")

    /** `config/floor_registry/list`'s answer; null refuses it, as a Home Assistant without floors does. */
    @Volatile var floorRegistry: org.json.JSONArray? = null

    /** `get_services`' answer; null refuses it (`unknown_command`). */
    @Volatile var services: JSONObject? = null

    /** The code `config/floor_registry/list` fails with while [floorRegistry] is null (an older HA: `unknown_command`). */
    @Volatile var floorRegistryError: String = "unknown_command"

    @Volatile var energyPrefs: JSONObject? = null

    /**
     * Commands of these types aren't answered until [release]: they're recorded as they come, and answered in order
     * then, on the connection that sent them, as a Home Assistant slow to work them out would.
     */
    val holdTypes: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val holdLock = Any()
    private val heldCommands = ArrayList<Pair<Socket, JSONObject>>()

    /** Answers the commands of [type] held so far ([holdTypes]), and the ones after them at once. */
    fun release(type: String) {
        val ready = synchronized(holdLock) {
            holdTypes -= type
            heldCommands.filter { it.second.optString("type") == type }.also { heldCommands.removeAll(it.toSet()) }
        }
        ready.forEach { held ->
            if (!held.first.closed) answer(held.first, held.second)
        }
    }

    /**
     * How long each answer to a command of a type takes, as a real Home Assistant's round trip and work do: 0 answers
     * at once. The measurement's network ([WarmStartMeasureTest]); `auth` waits too.
     */
    @Volatile var answerDelayMs: (type: String) -> Long = { 0L }

    /** As [answerDelayMs], by the whole command ([JSONObject], its category say): the longer of the two applies. */
    @Volatile var answerDelayOf: (msg: JSONObject) -> Long = { 0L }
    private val delayer by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fake-ha-delay").apply { isDaemon = true } }
    }

    /** Everything the client sent, across every connection, in order. `auth` messages included. */
    val received = CopyOnWriteArrayList<JSONObject>()
    val sockets = CopyOnWriteArrayList<Socket>()
    val connectUrls = CopyOnWriteArrayList<String>()

    private val createdAt = System.nanoTime()

    /**
     * What happened to the connections, in order, each with the milliseconds since this server was made: every connect
     * (or refusal), `auth_ok`, drop and close. A test adds its own marks ([mark]), such as its listener's callbacks.
     * [describe] prints it for a timeout, so a slow reconnect shows which step took the time.
     */
    val timeline = CopyOnWriteArrayList<String>()

    fun mark(what: String) {
        timeline += "+${(System.nanoTime() - createdAt) / 1_000_000} ms $what"
    }

    /** The connections and their [timeline], for a timeout's message. */
    fun describe(): String =
        "${connectUrls.size} connections, ${sockets.count { it.closed }} closed; timeline: ${timeline.joinToString(", ")}"

    /** What each connection was sent, in order: the types only. */
    private fun commandsSeen(): String =
        sockets.joinToString("; ") { s -> "socket ${s.n}: ${s.received.joinToString { it.optString("type") }}" }

    /**
     * [awaitCondition] for a wait across a new connection (after [dropConnection], or to another server): a timeout adds
     * the connections' [timeline], the commands each one got and where the client's threads are, so it says which step of
     * the reconnect never came.
     */
    fun awaitReconnect(message: String, timeoutMs: Long = 10_000, tick: () -> Unit = {}, cond: () -> Boolean) {
        try {
            awaitCondition(message, timeoutMs, tick, cond)
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}: ${describe()}, commands: ${commandsSeen()}, threads:\n${haClientThreads()}", e)
        }
    }

    /** Orders a connection's registration against [shutdown]: shutdown can't miss a socket that is just opening. */
    private val socketsLock = Any()

    fun connect(url: String): HaSocket {
        val sock = synchronized(socketsLock) {
            if (refuseConnections) {
                mark("connect refused")
                throw IOException("Connection refused")
            }
            connectUrls += url
            Socket(sockets.size + 1).also { sockets += it }
        }
        mark("socket ${sock.n} opened")
        sock.greet() // outside the lock: a test's greeting may take its time
        return sock
    }

    fun commands(type: String): List<JSONObject> = received.filter { it.optString("type") == type }

    /** The id the client gave its `subscribe_events` for [eventType] on the newest connection ([pushEvent] uses it). */
    fun eventSubscriptionId(eventType: String): Int? =
        sockets.lastOrNull()?.received?.firstOrNull { it.optString("type") == "subscribe_events" && it.optString("event_type") == eventType }
            ?.optInt("id")

    /** The id of the newest connection's last command of [type] (a subscription's, for [pushEvent]). */
    fun lastId(type: String): Int? = sockets.lastOrNull()?.received?.lastOrNull { it.optString("type") == type }?.optInt("id")

    /**
     * The id of the newest connection's `frontend/subscribe_system_data` for [key], or null while it hasn't come. The last
     * one of any key isn't it: every connection follows `core` too, for the default dashboard.
     */
    fun systemDataFeed(key: String): Int? = sockets.lastOrNull()?.received
        ?.lastOrNull { it.optString("type") == "frontend/subscribe_system_data" && it.optString("key") == key }?.optInt("id")

    /** Pushes an `event` message for subscription [subscriptionId] over the newest connection. */
    fun pushEvent(subscriptionId: Int, event: JSONObject) {
        sockets.last().push(JSONObject().put("id", subscriptionId).put("type", "event").put("event", event))
    }

    /** The server hangs up on the newest connection. */
    fun dropConnection() {
        val sock = sockets.last()
        mark("server drops socket ${sock.n}")
        sock.close()
    }

    /**
     * Closes every connection and refuses new ones, so reader threads wind down after a test. Fails for a page or client that
     * is still connected: it would try again for as long as the process lives, and each try posts to the main thread that
     * later tests share (#4387). Gives sockets a short grace period ([graceMs]) so a client whose `close()` ran while its
     * reader thread was still inside [connect] can finish closing the socket in its `finally` (#4897). [onGrace] runs as
     * it starts to wait.
     */
    fun shutdown(graceMs: Long = 1_000, onGrace: () -> Unit = {}) {
        val open = synchronized(socketsLock) {
            refuseConnections = true
            sockets.toList()
        }
        if (open.any { !it.closed } && graceMs > 0) {
            onGrace()
            val deadline = System.nanoTime() + graceMs * 1_000_000L
            while (open.any { !it.closed } && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
        }
        val held = open.filter { !it.closed }.map { it.n }
        open.forEach { it.close() }
        if (held.isNotEmpty()) throw AssertionError("connection(s) $held still open as the test ends: close the page (or client) before the server")
    }

    /** Connection [n] (1 for the first). */
    inner class Socket(val n: Int) : HaSocket {
        private val inbox = LinkedBlockingQueue<String>()
        @Volatile var closed = false
            private set
        override val isClosed get() = closed

        /** What the client sent on this connection only ([FakeHaServer.received] has every connection's). */
        val received = CopyOnWriteArrayList<JSONObject>()

        internal fun greet() {
            greeting()?.let { inbox.offer(it.toString()) }
        }

        fun push(o: JSONObject) {
            inbox.offer(o.toString())
        }

        override fun send(text: String) {
            if (closed) throw IOException("Socket closed")
            handle(this, JSONObject(text))
        }

        override fun receive(): String? {
            val s = inbox.take()
            if (s == CLOSED) {
                inbox.offer(CLOSED) // every later receive() also sees the close
                return null
            }
            return s
        }

        override fun close() {
            if (!closed) mark("socket $n closed")
            closed = true
            inbox.offer(CLOSED)
        }
    }

    private fun handle(sock: Socket, m: JSONObject) {
        val type = m.optString("type")
        val held = synchronized(holdLock) {
            received += m
            sock.received += m
            if (type in holdTypes) {
                heldCommands += sock to m
                true
            } else {
                false
            }
        }
        if (held) return
        val delay = maxOf(answerDelayMs(type), answerDelayOf(m))
        if (delay > 0) {
            delayer.schedule({ if (!sock.closed) answer(sock, m) }, delay, java.util.concurrent.TimeUnit.MILLISECONDS)
            return
        }
        answer(sock, m)
    }

    /** The types of the commands answered so far, in order (a held or delayed one once it is). */
    val answered = CopyOnWriteArrayList<String>()

    private fun answer(sock: Socket, m: JSONObject) {
        answered += m.optString("type")
        val id = m.optInt("id", -1)
        if (m.optString("type") in notLoaded) return fail(sock, id, "unknown_command")
        if (m.optString("type") in noEntity) return fail(sock, id, "invalid_entity_id")
        when (m.optString("type")) {
            "auth" ->
                if (m.optString("access_token") in acceptedTokens) {
                    mark("socket ${sock.n} auth_ok")
                    sock.push(JSONObject().put("type", "auth_ok").put("ha_version", release))
                } else {
                    sock.push(JSONObject().put("type", "auth_invalid").put("message", "Invalid access token or password"))
                }
            "get_config" -> if (failGetConfig) fail(sock, id, "unknown_error") else ok(sock, id, haConfig)
            "frontend/get_themes" -> ok(sock, id, themes)
            "subscribe_events", "unsubscribe_events", "persistent_notification/subscribe" -> ok(sock, id, JSONObject.NULL)
            "lovelace/dashboards/list" -> if (failDashboardList) fail(sock, id, "unknown_error") else ok(sock, id, dashboards)
            "frontend/subscribe_user_data" -> if (m.optString("key") == "theme") {
                initialThemeEvent?.let { event(sock, id, JSONObject().put("value", it)) }
                ok(sock, id, JSONObject.NULL)
            } else userData[m.optString("key")]?.let {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject().put("value", it))
            } ?: fail(sock, id, "unknown_command")
            "frontend/get_user_data" -> if (m.optString("key") == "theme") {
                ok(sock, id, JSONObject().put("value", themeUserData ?: JSONObject.NULL))
            } else fail(sock, id, "unknown_command")
            "get_panels" -> when {
                failPanels -> fail(sock, id, "unknown_error")
                synchronized(heldPanels) { holdPanels.also { if (it) heldPanels += sock to id } } -> Unit
                else -> ok(sock, id, panels())
            }
            "auth/current_user" -> if (!holdCurrentUser) currentUser?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            "lovelace/info" -> ok(sock, id, JSONObject().put("resource_mode", if (yamlResources) "yaml" else "storage"))
            "lovelace/resources" -> ok(sock, id, resources)
            "lovelace/config" -> {
                val error = configError ?: configFailures.poll()
                when {
                    // No url_path is the default dashboard, `lovelace`.
                    m.optString("url_path").ifEmpty { "lovelace" }.let { it in missingDashboards || it in deletedDashboards || it in otherPanels } -> fail(sock, id, "config_not_found")
                    error != null -> fail(sock, id, error)
                    else -> ok(sock, id, dashboardConfigs[m.optString("url_path").ifEmpty { "lovelace" }] ?: dashboardConfig)
                }
            }
            "subscribe_entities" -> {
                val wanted = m.optJSONArray("entity_ids")?.let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() }
                // As HA's schema (`cv.entity_ids`): one malformed id fails the whole command.
                if (wanted?.any { !dev.glassworks.engine.vitro.data.HaDashboardClient.isValidEntityId(it) } == true) return fail(sock, id, "invalid_format")
                if (wanted?.any { it in refuseEntityIds } == true) return fail(sock, id, "home_assistant_error")
                ok(sock, id, JSONObject.NULL)
                if (holdEntitySnapshot) return
                val initial = JSONObject()
                val keys = initialEntities.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (wanted == null || k in wanted) initial.put(k, initialEntities.get(k))
                }
                event(sock, id, JSONObject().put("a", initial))
            }
            "call_service" -> callServiceError?.let { error ->
                sock.push(JSONObject().put("id", id).put("type", "result").put("success", false).put("error", error))
            } ?: ok(sock, id, JSONObject().put("context", JSONObject().put("id", "ctx-1")))
            "frontend/get_translations" -> when (m.optString("category")) {
                "exceptions" -> ok(sock, id, JSONObject().put("resources", exceptionTranslations))
                "title" -> ok(sock, id, JSONObject().put("resources", titleTranslations))
                "entity_component" -> when {
                    synchronized(heldComponentTranslations) {
                        holdComponentTranslations.also { if (it) heldComponentTranslations += Triple(sock, id, m) }
                    } -> Unit
                    else -> answerComponentTranslations(sock, id, m)
                }
                "entity" -> entityTranslations?.let { all ->
                    val names = m.optJSONArray("integration")?.let { a -> (0 until a.length()).map { a.getString(it) } }
                    val res = JSONObject()
                    for (k in all.keys()) if (names == null || names.any { k.startsWith("component.$it.") }) res.put(k, all.get(k))
                    ok(sock, id, JSONObject().put("resources", res))
                } ?: fail(sock, id, "unknown_command")
                else -> fail(sock, id, "unknown_command")
            }
            // `hass.states` as a list, from the same states `subscribe_entities` answers with.
            "get_states" -> when {
                failStates -> fail(sock, id, "unknown_error")
                synchronized(heldStates) { holdStates.also { if (it) heldStates += sock to id } } -> Unit
                else -> ok(sock, id, statesList())
            }
            // HA's config flows in progress: accepted; a test pushes the flow messages (a list) itself.
            "config_entries/flow/subscribe" -> ok(sock, id, JSONObject.NULL)
            "ping" -> if (answerPings) sock.push(JSONObject().put("id", id).put("type", "pong"))
            "weather/subscribe_forecast" -> {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject().put("type", m.optString("forecast_type")).put("forecast", forecast))
            }
            "media_player/browse_media" -> mediaFolders[m.optString("media_content_id")]?.let { ok(sock, id, it) } ?: fail(sock, id, "entity_not_found")
            "calendar/event/subscribe" -> calendarEvents?.let {
                ok(sock, id, JSONObject.NULL)
                sock.push(JSONObject().put("id", id).put("type", "event").put("event", JSONObject().put("events", it)))
            } ?: fail(sock, id, "unknown_command")
            "todo/item/subscribe" -> {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject().put("items", todoItems))
            }
            "history/stream" -> historyStream?.let {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject(it.toString()))
            } ?: fail(sock, id, "unknown_command")
            "history/history_during_period" ->
                if (failHistory) fail(sock, id, "unknown_error") else ok(sock, id, history.optJSONObject("states") ?: JSONObject())
            "render_template" -> if (failTemplate) fail(sock, id, "template_error") else {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject().put("result", templateResult))
            }
            "config/area_registry/list" -> if (failAreaRegistry) fail(sock, id, "unknown_error") else ok(sock, id, areaRegistry)
            "usage_prediction/common_control" -> ok(sock, id, JSONObject().put("entities", org.json.JSONArray(commonControls)))
            "energy/get_prefs" -> energyPrefs?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            "energy/info" -> ok(sock, id, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", org.json.JSONArray()))
            "recorder/get_statistics_metadata" -> ok(sock, id, org.json.JSONArray())
            "recorder/statistics_during_period" -> ok(sock, id, JSONObject())
            "frontend/get_system_data" -> {
                val key = m.optString("key")
                if (key in failSystemDataKeys) fail(sock, id, "home_assistant_error")
                else ok(sock, id, JSONObject().put("value", systemData[key] ?: JSONObject.NULL))
            }
            "frontend/subscribe_system_data" -> if (m.optString("key") in refuseSystemDataFeeds) fail(sock, id, "home_assistant_error") else {
                ok(sock, id, JSONObject.NULL)
                event(sock, id, JSONObject().put("value", systemData[m.optString("key")] ?: JSONObject.NULL))
            }
            "config/entity_registry/list_for_display" ->
                entityRegistryDisplay?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            "assist_pipeline/device/list" -> if (!holdAssistDevices) {
                assistDevices?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            }
            "assist_pipeline/pipeline/list" -> assistPipelines?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            "config/device_registry/list" -> if (nullDeviceRegistry) ok(sock, id, JSONObject.NULL) else deviceRegistry?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            "config/floor_registry/list" -> floorRegistry?.let { ok(sock, id, it) } ?: fail(sock, id, floorRegistryError)
            "config/entity_registry/get" -> if (services != null) fail(sock, id, "not_found") else fail(sock, id, "unknown_command")
            "get_services" -> services?.let { ok(sock, id, it) } ?: fail(sock, id, "unknown_command")
            else -> fail(sock, id, "unknown_command")
        }
    }

    private fun ok(sock: Socket, id: Int, result: Any) {
        sock.push(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", result))
    }

    private fun fail(sock: Socket, id: Int, code: String) {
        sock.push(
            JSONObject().put("id", id).put("type", "result").put("success", false)
                .put("error", JSONObject().put("code", code).put("message", "Failed: $code")),
        )
    }

    private fun event(sock: Socket, id: Int, ev: JSONObject) {
        sock.push(JSONObject().put("id", id).put("type", "event").put("event", ev))
    }
}

/** A [PageHost] that records every call. Call it on the main thread, like the real host. */
class RecordingHost : PageHost {
    var typed = 0
    override fun onTyped() { typed++ }
    var assist: (Boolean) -> Boolean = { false }
    override var assistMicMuted = false
        set(value) {
            field = value
            if (value) muteWatchers.toList().forEach { it() }
        }
    val muteWatchers = mutableSetOf<() -> Unit>()
    override fun watchAssistMute(onMute: () -> Unit): () -> Unit {
        muteWatchers += onMute
        return { muteWatchers -= onMute }
    }
    override var hasAssistPane = false
    override fun isAssistDevice(device: JSONObject) = device.optString("id") == "panel"
    /** Each name with the origin it came from. */
    val ownDeviceNames = CopyOnWriteArrayList<Pair<String?, String>>()
    override fun onOwnDevice(name: String?, home: String) { ownDeviceNames += name to home }
    var typeInstead: (() -> Unit)? = null
    override fun openAssist(startListening: Boolean, typeInstead: () -> Unit): Boolean {
        this.typeInstead = typeInstead
        return assist(startListening)
    }
    val pageStarts = CopyOnWriteArrayList<String>()
    val pageStops = CopyOnWriteArrayList<Boolean>()
    val firstPaints = AtomicInteger(0)
    val locations = CopyOnWriteArrayList<String?>()
    val ports = CopyOnWriteArrayList<PagePort>()
    val portMessages = CopyOnWriteArrayList<JSONObject>()
    @Volatile var redirectTo: (String) -> String? = { null }

    override fun onPageStart(url: String) { pageStarts += url }
    override fun onPageStop(success: Boolean) { pageStops += success }
    override fun onFirstPaint() { firstPaints.incrementAndGet() }
    override fun onLocationChange(url: String?) { locations += url }
    override fun redirect(url: String): String? = redirectTo(url)
    /** Every reason a load was blocked for, as the host was told it. */
    val blocked = CopyOnWriteArrayList<String>()
    override fun onBlocked(reason: String) { blocked += reason }
    /** Every [onContentGone] the host was told of. */
    val contentGone = CopyOnWriteArrayList<Boolean>()
    override fun onContentGone(killed: Boolean) { contentGone += killed }
    /** Which pages may have the microphone and camera without a prompt (#847). None, unless a test says so. */
    @Volatile var trust: (String) -> Boolean = { false }
    override fun trusts(url: String): Boolean = trust(url)
    /** Every Android permission request the host was asked (its prompt), and what it answers. */
    val androidPermissions = CopyOnWriteArrayList<List<String>>()
    @Volatile var androidAnswer: Boolean = true
    override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) {
        androidPermissions += permissions
        answer(androidAnswer)
    }
    /** What a page asked for that the app has no place for. Null, as a panel: nobody is told. */
    var unavailable: MutableList<PageHost.Unavailable>? = null
    override val onUnavailable: ((PageHost.Unavailable) -> Unit)? get() = unavailable?.let { all -> { what -> all += what } }
    /** Ends what has the whole screen. */
    var leaveFullScreen: (() -> Unit)? = null
    override fun onFullScreen(leave: (() -> Unit)?) { leaveFullScreen = leave }
    override fun onConnect(port: PagePort) { ports += port }
    override fun onPortMessage(port: PagePort, message: JSONObject) { if (port !is QuietDocument) portMessages += message }

    fun messages(type: String): List<JSONObject> = portMessages.filter { it.optString("type") == type }
}

/** A stand-in for the browser engine (GeckoView) that Vitro wraps. Records how it is used. */
class RecordingEngine(
    override val name: String = "FakeGecko 1.0",
    override val lockedDown: Boolean = false,
    /** Each page's view holds a [android.view.SurfaceView], as a GeckoView does. */
    private val surfaces: Boolean = false,
    /**
     * Each page paints its first screen and says it's ready as soon as a load starts, as a quick page does (posted to the
     * main looper): false for a page that does neither until the test says so (its host's onFirstPaint, [readyPage]).
     */
    private val paints: Boolean = true,
    /**
     * Each page's view is on screen at a size when it's made, and its surface ([surfaces]) is up, as a GeckoView already
     * showing is: Vitro loads into it at once. False for a view that has neither until the test says so (#2884).
     */
    private val sized: Boolean = true,
) : Engine {
    class Opened(val activity: Activity, val host: PageHost, val background: Int)

    @Volatile override var started: EngineSettings? = null

    /** What it answers when it's asked to take on a new address, and how often it was. */
    var takesAddress = true
    var readdressed = 0
    override fun readdress(context: android.content.Context, done: (Boolean) -> Unit) { readdressed++; done(takesAddress) }

    val opens = CopyOnWriteArrayList<Opened>()
    val pages = CopyOnWriteArrayList<RecordingPage>()

    /** Hidden recorder helper reads are separate from visible fallback pages and web islands. */
    val recorderReads = mutableListOf<String>()
    val recorderWrites = mutableListOf<JSONObject>()
    var recorderSender: ((String) -> String) = { it }
    var recorderTopLevel = true
    var recorderResponse: ((reply: (JSONObject?) -> Unit) -> Unit) = { it(JSONObject()) }

    private fun recorderPage(activity: Activity, host: PageHost): Page = object : Page by RecordingPage(activity) {
        override fun load(url: String) {
            host.onConnect(object : PagePort {
                override val url: String = recorderSender(url)
                override val topLevel = recorderTopLevel
                override fun post(message: JSONObject) {
                    when (message.optString("type")) {
                        "writeRecorder" -> recorderWrites += message
                        "readRecorder" -> recorderReads += url
                        else -> return
                    }
                    recorderResponse { values ->
                        val response = JSONObject().put("type", "recorder")
                        if (message.has("seq")) response.put("seq", message.getInt("seq")).put("written", true)
                        if (values != null) response.put("json", values.toString())
                        host.onPortMessage(this, response)
                    }
                }
            })
        }
    }

    override fun open(activity: Activity, host: PageHost, background: Int): Page {
        if (host is dev.glassworks.engine.vitro.panels.RecorderStorageHost) return recorderPage(activity, host)
        started = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false)
        opens += Opened(activity, host, background)
        return RecordingPage(activity, host.takeIf { paints }, helper = background == android.graphics.Color.BLACK).also { page ->
            if (surfaces) (page.view as FrameLayout).addView(RecordingSurfaceView(activity, sized))
            if (sized) page.view.layout(0, 0, 1080, 1920)
            pages += page
        }
    }

    override fun isContentProcess(processName: String): Boolean = processName.endsWith(":tab")
}

/**
 * The helper in the top document of a fake page at [url] (content.js), which only says the page can be used. That isn't
 * what a test counts, so [RecordingHost] leaves it out, and it never connects as a document: a test with something to ask
 * a page connects one of its own.
 */
class QuietDocument(override val url: String) : PagePort {
    override val topLevel = true
    override fun post(message: JSONObject) {}
}

/** The page at [url] starts and loads, as GeckoView reports of every document, then says it can be used (#3454). */
fun PageHost.readyPage(url: String) {
    onPageStart(url)
    onPageStop(true)
    onPortMessage(QuietDocument(url), JSONObject().put("type", "ready"))
}

/**
 * The services [view]'s page has called up to now. The client sends on a thread of its own, after the tap has returned, so a
 * marker goes out behind them on the same socket first. That also makes "none" mean none, not none yet.
 */
fun FakeHaServer.callsSent(view: dev.glassworks.engine.vitro.ui.VitroView, tick: () -> Unit): List<JSONObject> {
    val marker = "test/marker"
    val before = commands(marker).size
    view.session!!.callWs(JSONObject().put("type", marker)) { _, _, _ -> }
    awaitCondition("what was sent", tick = tick) { commands(marker).size > before }
    return commands("call_service")
}

/**
 * Runs the main looper on past the hand-off's fade (#1892): coming back from HA's frontend, the native view fades in over
 * HA's page, which goes once it's in ([HandoffCurtain.FADE_MS]).
 */
fun settleHandoff() {
    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        .idleFor(java.time.Duration.ofMillis(HandoffCurtain.FADE_MS + 2 * HandoffCurtain.FRAME_MS))
}

/**
 * GeckoView's [android.view.SurfaceView]. Robolectric's holder has no surface, so a [sized] one reports a valid
 * surface at a size, as a GeckoView already showing does; one that isn't waits for the test's `surfaceChanged`.
 */
class RecordingSurfaceView(activity: Activity, private val sized: Boolean) : android.view.SurfaceView(activity) {
    private val shown: android.view.Surface by lazy { android.view.Surface(android.graphics.SurfaceTexture(0)) }

    override fun getHolder(): android.view.SurfaceHolder = super.getHolder().let { fake ->
        if (!sized) fake else object : android.view.SurfaceHolder by fake {
            override fun getSurface(): android.view.Surface = shown
            override fun getSurfaceFrame(): android.graphics.Rect = android.graphics.Rect(0, 0, 1080, 1920)
        }
    }
}

class RecordingPage(activity: Activity, private val paintsTo: PageHost? = null, private val helper: Boolean = false) : Page {
    override val view: View = FrameLayout(activity)
    override var canReuseDocument = true
    val loads = CopyOnWriteArrayList<String>()
    val posted = CopyOnWriteArrayList<JSONObject>()
    var reloads = 0
    var backs = 0
    var restarts = 0
    override var canGoBack = false

    /** [close] ran; nothing after it is recorded. */
    @Volatile var closed = false

    /** Every [setActive], in order. */
    val actives = CopyOnWriteArrayList<Boolean>()

    /** The last [setActive], or true (a new page is active). */
    val active: Boolean get() = actives.lastOrNull() ?: true

    var surfaceFill: Int? = null
    override fun setSurfaceColor(color: Int?) { surfaceFill = color }
    override fun setActive(active: Boolean) { if (!closed) actives += active }
    override fun close() { closed = true }
    override fun load(url: String) {
        loads += url
        paintsTo?.let { h -> android.os.Handler(android.os.Looper.getMainLooper()).post { if (!closed) { h.onFirstPaint(); if (helper) h.readyPage(url) } } }
    }
    override fun reload() { reloads++ }
    override fun goBack() { backs++ }
    override fun restart() { restarts++ }
    override fun post(message: JSONObject) { posted += message }

    /** What [capture] answers (null: no picture). */
    var picture: android.graphics.Bitmap? = null
    var captures = 0
    override fun capture(done: (android.graphics.Bitmap?) -> Unit) { captures++; done(picture) }
}

/**
 * Run due messages through [ms] of virtual time. Robolectric's idle() drains everything due in one call,
 * so an animation that keeps posting frames can hold it forever, even inside a timed wait. Check the
 * real deadline between messages. Never advance to a timer beyond the requested interval.
 */
internal fun idleMainFor(ms: Long = 0, deadline: Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)) {
    val main = ShadowLooper.getShadowMainLooper()
    val start = android.os.SystemClock.uptimeMillis()
    val end = start + ms
    var messages = 0
    while (true) {
        val now = android.os.SystemClock.uptimeMillis()
        if (main.isIdle) {
            if (now >= end) return
            val next = main.nextScheduledTaskTime.toMillis()
            val to = if (next in (now + 1)..end) next else end
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(to - now))
        } else {
            if (System.nanoTime() >= deadline) {
                fail("Main looper still busy after $messages messages and ${now - start} ms of virtual time (requested $ms ms). Check for a repeating animation or callback.")
            }
            main.runOneTask()
            messages++
        }
    }
}

/**
 * GraphWork finishes a job in its main-thread callback. Let that callback run before Robolectric
 * discards this test's queue. Waiting for a message leaves the virtual minute timer alone.
 */
internal fun withGraphWork(test: () -> Unit) {
    val before = graphWorkLeft()
    try {
        test()
    } finally {
        val main = ShadowLooper.getShadowMainLooper() as ShadowPausedLooper
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (GraphWork.pending.get() > before) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) break
            main.poll(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1))
            idleMainFor(deadline = deadline)
        }
        assertTrue("Unfinished graph work at test teardown: ${GraphWork.pending.get()} jobs, $before before the test", GraphWork.pending.get() <= before)
    }
}

/**
 * The graph jobs earlier tests left behind for good, for [awaitGraphWork]: taken as a test starts. [GraphWork.pending] is one
 * count for the whole test process, and Robolectric drops what a test left on its looper, a job's last step too: then the
 * count stays up for all the tests after it, and one that waits for 0 waits forever (#4577).
 *
 * A slow job isn't a lost one, however long it takes: every thread that runs them is asked to get through what it has, and what
 * they hand to the main looper lands, until nothing more comes. What's still counted then never will be counted down.
 */
internal fun graphWorkLeft(): Int {
    val main = ShadowLooper.getShadowMainLooper()
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (GraphWork.pending.get() > graphJobsLost) {
        if (System.nanoTime() > until) fail("an earlier test's graph jobs have been starting new ones for 30 s")
        getThrough(ReflectionHelpers.getField(GraphWork, "executor"), 1, until)
        getThrough(GraphWork.lines, 1, until)
        getThrough(GraphWork.labels, 1, until)
        getThrough(ImagePool.executor, ImagePool.THREADS, until)
        if (main.isIdle) { graphJobsLost = GraphWork.pending.get(); break }
        idleMainFor(deadline = until)
    }
    return GraphWork.pending.get()
}

/** Waits until [on], [threads] threads that take their jobs in order, is done with all it had: each of them holds an empty job at once then. */
private fun getThrough(on: Executor, threads: Int, until: Long) {
    val all = CountDownLatch(threads)
    // Only the caller can release a worker. Otherwise a worker that times out could take a second
    // place at the barrier while another thread is still busy with an earlier test.
    val release = CountDownLatch(1)
    try {
        repeat(threads) { on.execute { all.countDown(); release.await() } }
        val remaining = until - System.nanoTime()
        if (remaining <= 0 || !all.await(remaining, TimeUnit.NANOSECONDS)) {
            fail("an earlier test's graph or picture jobs have not finished within 30 s")
        }
    } finally {
        release.countDown()
    }
}

/** Those known to be lost, so that only the first test after one asks the threads. */
@Volatile internal var graphJobsLost = 0

/** Runs the main looper until the graph jobs started since [before] ([graphWorkLeft]) are all back on it, and fails after [timeoutMs]. */
internal fun awaitGraphWork(before: Int, timeoutMs: Long = 30_000) {
    val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (true) {
        idleMainFor(deadline = until)
        if (GraphWork.pending.get() <= before) return
        if (System.nanoTime() > until) fail("${GraphWork.pending.get()} graph jobs after ${timeoutMs} ms, $before before the test")
        Thread.sleep(2)
    }
}

/**
 * Records [graphWorkLeft] before each test and drains any [GraphWork] jobs it started before Robolectric resets the
 * main looper. With [failOnLeak], fails naming the test when jobs were still pending at teardown (after draining them
 * so later tests in the same process are not poisoned, #4577).
 */
class GraphWorkDrainRule(private val failOnLeak: Boolean = false) : org.junit.rules.TestWatcher() {
    var before: Int = 0
        private set

    /** A graph result can request layout, and the next frame can start more graph work. */
    fun awaitFrame(ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        fun drain() = awaitGraphWork(before, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0))
        do {
            drain()
            idleMainFor(20, deadline)
            drain()
            if (ready()) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        error("Graph did not reach the expected state within 10 seconds")
    }

    override fun starting(description: org.junit.runner.Description) {
        before = graphWorkLeft()
    }

    override fun finished(description: org.junit.runner.Description) {
        idleMainFor()
        val leftover = GraphWork.pending.get() - before
        if (leftover > 0) {
            awaitGraphWork(before)
            if (failOnLeak) {
                fail("${description.className}.${description.methodName} left $leftover GraphWork job(s) un-drained")
            }
        }
    }
}

/**
 * Runs the main looper until the picture loads a test started are all back on it (the shared count is [before]
 * again), or [timeoutMs] pass, and fails if they aren't: a load still in flight when a test ends lands in a later
 * test's looper, and leaves the count the parity harness waits on off by one (D28). Robolectric shares that count
 * between the test classes of one sandbox, so a test passes the count it started with.
 */
fun awaitImageLoads(before: Int, timeoutMs: Long = 10_000) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
    while (dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get() != before && System.nanoTime() < deadline) {
        idleMainFor(20, deadline)
        Thread.sleep(5)
    }
    idleMainFor()
    org.junit.Assert.assertEquals(
        "every picture load this test started has finished (${dev.glassworks.engine.vitro.ui.ImageLoads.describe()})", before,
        dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get(),
    )
}

/**
 * The font jobs earlier tests left behind for good, for [awaitWebFontJobs] and `ParityRenderer`: taken as a test or
 * render starts. [dev.glassworks.engine.vitro.fonts.WebFonts.pending] is one count for the whole test process, and
 * Robolectric drops what a test left on its looper, a font job's last step too: then the count stays up for all tests
 * after it, and one that waits for 0 times out (#4889).
 *
 * A slow job isn't a lost one: both single-thread font workers (`executor` and `checkExecutor`) finish what they have,
 * and what they hand to the main looper lands, until nothing more comes. What's still counted then never will be
 * counted down.
 */
internal fun fontWorkLeft(): Int {
    val count = dev.glassworks.engine.vitro.fonts.WebFonts.pending
    if (count.get() < fontJobsLost) fontJobsLost = count.get().coerceAtLeast(0)
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (count.get() > fontJobsLost) {
        val main = ShadowLooper.getShadowMainLooper() // only here: a test without Robolectric has none, and no font jobs
        if (System.nanoTime() > until) fail("an earlier test's font jobs have been starting new ones for 30 s")
        getThrough(dev.glassworks.engine.vitro.fonts.WebFonts.executor, 1, until)
        getThrough(dev.glassworks.engine.vitro.fonts.WebFonts.checkExecutor, 1, until)
        if (main.isIdle) { fontJobsLost = count.get().coerceAtLeast(0); break }
        idleMainFor(deadline = until)
    }
    return count.get()
}

/** Those known to be lost, so that only the first test or render after one asks the font workers. */
@Volatile internal var fontJobsLost = 0

/**
 * Runs the main looper until every [dev.glassworks.engine.vitro.fonts.WebFonts] job started since [before] has
 * finished on the main thread, so none is dropped when Robolectric tears down this test's looper (#4889).
 */
internal fun awaitWebFontJobs(before: Int, timeoutMs: Long = 10_000) {
    val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (true) {
        idleMainFor(deadline = until)
        if (dev.glassworks.engine.vitro.fonts.WebFonts.pending.get() <= before) return
        if (System.nanoTime() > until) {
            fail(
                "${dev.glassworks.engine.vitro.fonts.WebFonts.pending.get()} font job(s) still pending after $timeoutMs ms, " +
                    "$before before the test (${dev.glassworks.engine.vitro.fonts.WebFonts.describe()})",
            )
        }
        Thread.sleep(5)
    }
}

/**
 * A [JSONObject] whose [optString] returns `"null"` for JSON `null` values, matching Android's platform `org.json`
 * (whereas `org.json:json` on the host JVM returns the fallback). Use this in unit tests that guard against JSON
 * `null` leaking as the literal string `"null"`.
 */
class AndroidJson : JSONObject {
    constructor() : super()
    constructor(json: String) : super(json)

    override fun optString(key: String): String = optString(key, "")

    override fun optString(key: String, defaultValue: String): String =
        if (has(key) && isNull(key)) "null" else super.optString(key, defaultValue)
}
