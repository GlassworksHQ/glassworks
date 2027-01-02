/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.GuardedHandler
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.cards.LockRequests
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyResources
import dev.glassworks.engine.vitro.energy.EnergyZones
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CoreRules
import dev.glassworks.engine.vitro.model.EnergyPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.scripts.CardScriptHost
import dev.glassworks.engine.vitro.scripts.ScriptCards
import org.json.JSONObject
import java.time.ZoneId

/**
 * What every card on a page shares, whatever view, theme or font it is built in: the Home Assistant it talks to
 * ([haBase], [store], the sign-in), the calls and subscriptions on its connection, the page's navigation, and the
 * island host. The engine holds one per page and Home Assistant origin ([VitroView.session]), made when the page's
 * origin changes and dropped with the page; a card reaches it through [VitroCardContext.session].
 *
 * The hooks a view build closes over ([watchAllEntities], [needsFrontend], [islandCardSize], [islandFailed]) take the
 * [ViewBuildTag] of the view the card was built for, so one session serves every view.
 */
class VitroSession(
    val haBase: String,
    val store: EntityStore,
    val accessToken: () -> String?,
    val haConfig: () -> JSONObject = { JSONObject() },
    callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit,
    callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit =
        { domain, service, data, target, _ -> callService(domain, service, data, target) },
    val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    /** Which connection [callWs] sends on now, null for none: never equal to an earlier one ([dev.glassworks.engine.vitro.data.ClientRequests.connection]). */
    val connection: () -> Any? = { null },
    val navigate: (path: String) -> Unit,
    val openMoreInfo: (entityId: String) -> Unit,
    /** [openMoreInfo] from a dialog over the page, not from the sheet: the sheet there now is no step back from it. */
    val replaceMoreInfo: (entityId: String) -> Unit = openMoreInfo,
    val fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit,
    /** [fetchHistory] for a window of `hours` that ends at `endMs` rather than now. Without one (tests) it ends now. */
    val fetchHistoryUntil: (entityIds: List<String>, hours: Int, endMs: Long, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit =
        { ids, hours, _, done -> fetchHistory(ids, hours, done) },
    /**
     * The history of one entity whose states `value` reads as numbers (null leaves one out), for the `hours` before `endMs`
     * or, with null, before now. The default (tests, no engine) never answers.
     */
    val fetchStateHistory: (entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, done: (List<HistoryPoint>) -> Unit) -> Unit =
        { _, _, _, _, _ -> },
    val subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit,
    /** [subscribeTemplate], calling `onError` once if Home Assistant refuses the template (or with null when there is no connection). */
    val subscribeTemplateWithError: (
        template: String,
        onRendered: (String) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit = { template, onRendered, _ -> subscribeTemplate(template, onRendered) },
    /** Loopback micro-host server + GeckoView [Page] factory for Tier 3 Custom Card Islands (zero WebView). */
    val islandServer: VitroIslandServer? = null,
    val openIslandPage: ((url: String) -> Page?)? = null,
    /**
     * `weather/subscribe_forecast` (`daily`, `hourly` or `twice_daily`), held open as HA's weather card holds it: every
     * list the integration pushes reaches `onForecast` (any thread), across reconnects, until the returned handle is
     * called. The default (tests, no engine) never delivers.
     */
    val subscribeForecast: (entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit) -> () -> Unit = { _, _, _ -> {} },
    /** HA's `auth/current_user` result (`id`, `name`, `is_admin`, `is_owner`), empty until it arrives. */
    val haUser: () -> JSONObject = { JSONObject() },
    /** The `id` of the user this connection has named, for what only some users may skip; null until it has. */
    val knownUserId: () -> String? = { null },
    /**
     * The players a live camera can use ([CameraPlayers]: HLS and MJPEG, and WebRTC once its player registers).
     * Null (tests, no engine): no player, so live cameras poll snapshots.
     */
    val cameraPlayers: CameraPlayers? = null,
    /**
     * A WebSocket subscription (`todo/item/subscribe`, say): every event of [msg]'s subscription reaches `onEvent`, on
     * any thread, until the returned handle is called. It is held across connections, as HA's frontend holds its own:
     * asked for while the connection is down it goes out once it is back, and a new connection sends it again.
     * `onError` runs once, on any thread, if Home Assistant rejects it, or with null when there is no connection to
     * Home Assistant at all. A delivery already under way when the handle is called may still finish, so a consumer
     * checks on its own thread that the subscription is still its current one before using an event. The default
     * (tests, no engine) never delivers anything.
     */
    val subscribeWs: (msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit) -> () -> Unit = { _, _, _ -> {} },
    /**
     * [subscribeWs] whose message is built again by `message` for every connection (a `history/stream` window that
     * follows the clock): `onEvent` hears with `first` the first event of each, after which a stream starts over. The
     * default hands the message built now to [subscribeWs].
     */
    val subscribeWsFresh: (
        message: () -> JSONObject,
        onEvent: (event: JSONObject, first: Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit = { message, onEvent, onError -> subscribeWs(message(), { onEvent(it, false) }, onError) },
    /**
     * A subscription on the connection of now only, which also says when Home Assistant accepted it (`onStarted`, on
     * any thread): what a web island's `subscribeMessage` resolves on. The island starts it again itself after a
     * reconnect. `onError` also runs (its `error`) if the connection drops before HA answered. The default (tests, no
     * engine) is [subscribeWs], and says it started as soon as it's asked.
     */
    val subscribeWsStarted: (
        msg: JSONObject,
        onStarted: () -> Unit,
        onEvent: (JSONObject) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit = { msg, onStarted, onEvent, onError ->
        var failed = false
        subscribeWs(msg, onEvent) { e -> failed = true; onError(e) }.also { if (!failed) onStarted() }
    },
    /** The wall clock, ms since the epoch: what HA's frontend reads as `new Date()` for its time windows. */
    val now: () -> Long = VitroClock::now,
    /** The dashboard's own URL (HA's page `location`), which relative links resolve against; null when unknown. */
    val pageUrl: () -> String? = { null },
    /** `onChange` runs (on any thread) each time [pageUrl] changes, its `#hash` too, until the returned handle is called. */
    val watchPage: (onChange: () -> Unit) -> () -> Unit = { { } },
    /** card-mod's `panel` variable for the view being built ([dev.glassworks.engine.vitro.data.CardModPanel]). Main thread. */
    val cardModPanel: (view: ViewBuildTag) -> JSONObject = { JSONObject() },
    /**
     * A web island looked up [entityId] at runtime: the entity subscription takes it in, so its changes reach the
     * island. Any thread. The default (tests, no engine) does nothing.
     */
    val watchEntity: (entityId: String) -> Unit = {},
    /** A cached card can read a state after another view has taken the screen. */
    val watchViewEntities: (ViewBuildTag, Collection<String>) -> Unit = { _, ids -> ids.forEach(watchEntity) },
    /**
     * Asks Home Assistant now for the display data (state words, icons) of [entityIds] that Vitro doesn't have yet,
     * rather than once a subscription's snapshot brings them (More Info of an entity outside the dashboard's, #1744).
     * True while some of it is on its way. Main thread. The default (tests, no engine) asks for nothing.
     */
    val loadDisplay: (entityIds: Collection<String>) -> Boolean = { false },
    /**
     * A web island on the view [ViewBuildTag] names walked `hass.states` (`Object.values`, `for…in`): HA's frontend
     * hands a card every state, so that view follows every entity from now on. Any thread. The default (tests, no
     * engine) does nothing.
     */
    val watchAllEntities: (view: ViewBuildTag) -> Unit = {},
    /**
     * HA's registries for a web island's `hass` ([dev.glassworks.engine.vitro.data.HassRegistries]), shared by every
     * island: `onChange` gets the whole set (now when one is known, again on each change) on any thread until the
     * returned handle is called. Any thread. The default (tests, no engine) never delivers.
     */
    val watchRegistries: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
    /**
     * [onChange] runs (on any thread) each time the page gets a new Home Assistant token or learns the signed-in user
     * ([haUser]), until the returned handle is called: a web island whose page stays sends it the new sign-in. The
     * default (tests, no engine) never calls it.
     */
    val watchToken: (onChange: () -> Unit) -> () -> Unit = { { } },
    /**
     * Whether the screen takes a tap (the frame's `input`), which is what HA's page reads as `(pointer: coarse)` in
     * the browser on that device. False on a frame without touch (the Mirror): HA there styles for a fine pointer.
     */
    val touch: Boolean = true,
    /**
     * A web island found its card drawing with elements of Home Assistant's frontend that an island page doesn't have
     * ([tags], e.g. `ha-control-circular-slider`), in the custom cards [owners] (`custom:` types; the island's own
     * card, or one inside it): the card's view (built with the [ViewBuildTag]'s resources) goes to HA's frontend
     * ([dev.glassworks.engine.vitro.compat.IslandFrontend]). Main thread. The default (tests, no engine) does nothing.
     */
    val needsFrontend: (view: ViewBuildTag, card: CardConfig, tags: List<String>, owners: List<String>) -> Unit = { _, _, _, _ -> },
    /**
     * An island's card answered `getCardSize()` with [size] (main thread): HA's masonry view weighs it by that. A size
     * from a view built for another Home Assistant ([ViewBuildTag.serverGen]) is the engine's to drop.
     */
    val islandCardSize: (view: ViewBuildTag, card: CardConfig, size: Double) -> Unit = { _, card, size ->
        dev.glassworks.engine.vitro.compat.IslandCardSizes.record(card.raw, size)
    },
    /**
     * A web island's [card] threw on something an island page doesn't have and drew nothing ([reason] names it): its
     * view goes to HA's frontend, as for [needsFrontend]. Main thread. The default (tests, no engine) does nothing.
     */
    val islandFailed: (view: ViewBuildTag, card: CardConfig, reason: String) -> Unit = { _, _, _ -> },
    /**
     * A native `custom:auto-entities` [card] matched a row (or card) Vitro doesn't draw natively ([reason] names it,
     * [dev.glassworks.engine.vitro.compat.WebFallback.matchedReason]): its view goes to HA's frontend, as for
     * [needsFrontend]. Main thread. The default (tests, no engine) does nothing.
     */
    val matchedNeedFrontend: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
    /**
     * The SVG picture at [url] (as a card's config gives it) is one Vitro doesn't draw as HA does ([reason]; #1804,
     * [dev.glassworks.engine.vitro.ui.SvgFallback]): the views holding it go to HA's frontend. Main thread. The
     * default (tests, no engine) does nothing.
     */
    val svgNeedsFrontend: (url: String, reason: String) -> Unit = { _, _ -> },
    /**
     * Whether the page's connection to Home Assistant is up now: what a web island's `hass.connected` says. The
     * default (tests, no engine) is up.
     */
    val haConnected: () -> Boolean = { true },
    /**
     * Counts the connections to Home Assistant that came up: a web island page whose bridge was down learns from it
     * whether HA's connection changed meanwhile (its `resubscribe: false` subscriptions then ended). The default
     * (tests, no engine) never changes.
     */
    val haConnectionEpoch: () -> Long = { 0L },
    /**
     * [onChange] runs (on any thread) each time the connection to Home Assistant goes down (false) or is up again
     * (true), until the returned handle is called: a web island's `hass.connection` fires `disconnected` and `ready`,
     * and its subscriptions start again. HA drops a connection's subscriptions with it. The default (tests, no engine)
     * never calls it.
     */
    val watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit = { { } },
    /**
     * [onChange] gets Home Assistant's config ([haConfig], `get_config`) each time a connection reads it, on any
     * thread, until the returned handle is called: a web island's `hass.config` follows it (a page made before it
     * arrived has none, and HA's cards read its `version`). The default (tests, no engine) never calls it.
     */
    val watchConfig: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
    /**
     * What Home Assistant's web UI keeps in `localStorage` on this panel ([dev.glassworks.web.HaPageStorage]), or null
     * when the panel has no copy for this Home Assistant: a web island starts its card's storage from it (#881).
     */
    val pageStorage: () -> JSONObject? = { null },
    /** The web context this page opened with ([dev.glassworks.web.WebContexts]): what it still says after a sign-out isn't the next one's. */
    val pageContext: String? = null,
    /**
     * HA's `showToast`: a toast over the page ([HaToast]), which outlives the card or sheet that showed it (an update
     * that failed after its dialog closed). Main thread. The default (tests, no engine) shows nothing.
     */
    val showToast: (HaToast) -> Unit = {},
    /**
     * [navigate] for a `navigate` action with `navigation_replace: true` (HA's `navigate(path, {replace: true})`): the
     * page it leaves is no step in the history. The default (tests, no engine) is [navigate].
     */
    val navigateReplace: (path: String) -> Unit = navigate,
    /**
     * The optional connection from [connection] pins a call to that socket through enqueue.
     * A lock must distinguish a lost response from an explicit refusal. Test sessions may supply just [callServiceThen].
     * More Info's own request for a lock goes out here and waits for the answer: it takes nothing back, itself included.
     */
    val callServiceWithOutcome: (String, String, JSONObject?, JSONObject?, Any?, (ServiceCallOutcome) -> Unit) -> Unit =
        { domain, service, data, target, _, done ->
            callServiceThen(domain, service, data, target) { ok ->
                done(if (ok) ServiceCallOutcome.ACCEPTED else ServiceCallOutcome.REFUSED)
            }
        },
    /** [callServiceWithOutcome] with HA's error object when it refuses the call, for a dialog that shows it in place. */
    val callServiceWithError: (String, String, JSONObject?, JSONObject?, (ServiceCallOutcome, JSONObject?) -> Unit) -> Unit =
        { domain, service, data, target, done -> callServiceWithOutcome(domain, service, data, target, null) { done(it, null) } },
    /**
     * Follows entities the dashboard may not, until the returned handle is called ([HaDashboardClient.followWhile]): what a
     * dialog shows while it's open. The default (tests, no engine) is [watchEntity] for each, which never ends.
     */
    val followWhile: (entityIds: Set<String>) -> () -> Unit = { ids -> ids.forEach(watchEntity); { } },
    /** Calendar details can hand off editing even when the read-only panel is native. */
    val openCalendarPage: () -> Unit = { navigate("/calendar") },
    val openAssist: (startListening: Boolean, pipelineId: String) -> Unit = { _, _ -> },
    /** Process-wide sign-in number (`HaAuth.signInGeneration`) this session was created for; null in standalone card tests. */
    val signIn: Long? = null,
) {
    /** The player whose media card opened the media page last: the only one that page is Vitro's to draw for. */
    internal var browsedPlayer: String? = null

    /** The page's window ([VitroView.viewport], which sets it here), which media queries, `vw` and `vh` ask for; null for a card outside a page (tests). */
    internal var viewport: HostViewport? = null

    /** Calls a service. A lock's takes back an earlier request for it that still waits ([LockRequests.called]). */
    val callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit = { domain, service, data, target ->
        LockRequests.called(store, domain, data, target)
        callService(domain, service, data, target)
    }

    /**
     * [callService] that reports whether Home Assistant accepted the call (false too when it never reached HA).
     * Without one (tests) it calls [callService] and reports nothing. The answer comes on the socket's thread: a card
     * asks through [VitroCardContext.callServiceThen], which passes it on to the main one.
     */
    val callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit =
        { domain, service, data, target, done ->
            LockRequests.called(store, domain, data, target)
            callServiceThen(domain, service, data, target, done)
        }

    internal var cameraTalk: dev.glassworks.engine.vitro.camera.CameraTalkPage? = null
    /** Unique per-session identifier used to scope unsigned `media-source://` bitmap cache keys without retaining the session. */
    internal val id: Long = nextSessionId.incrementAndGet()
    /** The text sizes this page's `card_mod` templates answered. */
    internal val cardModSizes = CardModSizes()
    /** The page the cards are on ([PageControls]), or null without one. */
    internal var page: PageControls? = null
    /** The pictures nothing answered for, asked for again when the connection is back. */
    internal val picturesAgain by lazy(LazyThreadSafetyMode.NONE) { PicturesAgain(this) }
    /** The JavaScript of this page's cards, once one has some Vitro runs; null while nothing here runs any. */
    private var scriptHost: CardScriptHost? = null

    internal fun cardScripts(context: android.content.Context): CardScriptHost? =
        scriptHost ?: ScriptCards.provider?.let { CardScriptHost(context, store, it) }?.also { scriptHost = it }

    /** Nobody is at the page any more: what its cards' JavaScript knows goes ([CardScriptHost.close]). */
    internal fun closeScripts() { scriptHost?.close() }

    /** The script files the web cards' pages couldn't load, asked for again (main thread). */
    internal val lateScripts by lazy(LazyThreadSafetyMode.NONE) { LateScripts(this) }
    /** Tests set their own limit. */
    internal var big: BigPictures? = null
    /** The pictures shown at the size they're drawn at, and their limit. */
    internal fun bigPictures(context: android.content.Context): BigPictures = big ?: BigPictures.limitFor(context).let { limit ->
        ImageBody.largestRead = BigPictures.largestRead(limit)
        BigPictures(limit).also { big = it }
    }
    internal val canTalk: Boolean get() = cameraTalk != null && cameraPlayers?.supportsTalk == true
    /** The main thread, for the cards' own updates: one that throws is logged and dropped ([GuardedHandler]). */
    val main: Handler = GuardedHandler(Looper.getMainLooper())
    internal val scriptForms = dev.glassworks.engine.vitro.ScriptForms(main) { haUser().optString("id", "").ifEmpty { null } }

    /** When the cards draw the states that come in ([StateDraws]). */
    internal val stateDraws = StateDraws(main)
    internal var loadingSlots: LoadingSlots? = null

    /** When its graphs draw the data that comes in ([GraphTurns]). */
    internal val graphTurns = GraphTurns(main)

    /** The image loader's GETs: redirects followed hop by hop, the panel's token on HA's own origin only ([HaFetch]). */
    internal val http: HaFetch by lazy { HaFetch({ haBase }, accessToken) }

    /** Shared live registry settings for the cards and their features. */
    internal val entityRegistryEntries: EntityRegistryEntries by lazy { EntityRegistryEntries(this) }

    /** Main thread. Only the most recent Bubble slider for an entity may finish a delayed command.
     * Opaque tokens keep the session from retaining a card or its views. */
    internal val pendingBubbleSliders = HashMap<String, Any>()

    /** HA's energy collections on this page's connection, by key (HA's `connection._energy_<key>`). Main thread. */
    private val energyCollections = HashMap<String, EnergyCollection>()

    /** By the view that asked: one beside the page (over the photos) has its own, and takes only that along. Main thread. */
    internal val energyChecks = LinkedHashMap<Any, () -> Unit>()
    /** Notified on the main thread when any EnergyCollection or Energy panel reads fresh [EnergyPrefs]. */
    internal var onEnergyPrefsChanged: ((EnergyPrefs?) -> Unit)? = null

    /** Per view beside the page: has it read again, when a card in it turned out to need a browser. */
    internal val viewReads = HashMap<VitroView, () -> Unit>()

    /**
     * The Energy settings as last read, kept when the collection that read them goes: Home Assistant still has them. Those of
     * another release don't count: the next card reads them again.
     */
    private var energyPrefs: EnergyPrefs? = null
    internal val energyResources get() = haConfig().let { config -> energyPrefs?.takeIf { it.fits(config) }?.let { EnergyResources.check(config, it) } }

    /**
     * The energy collection [key], made on first use: every card that reads it shares its fetches, as HA's do. Its
     * dates follow the user's `time_zone` setting, Home Assistant's zone (`get_config`) and the panel's. [savedPreset]
     * gives the period a new one starts from, today without one, and [savedCombine] whether it combines its sources. One there
     * already follows a choice made in HA's page since ([EnergyCollection.follow]); a card without them (the home summary, which
     * sets its own period) leaves it as it is. Main thread.
     */
    fun energyCollection(key: String, savedPreset: (() -> String?)? = null, savedCombine: () -> Boolean? = { null }): EnergyCollection = energyCollections[key]?.also { made -> if (savedPreset != null) made.follow(savedPreset(), savedCombine()) } ?:
        EnergyCollection(
            key, callWs, watchConnection,
            haConfig = haConfig,
            watchConfig = { changed -> watchConfig { changed() } },
            zones = {
                val local = HaLocale.deviceTimeZone().toZoneId()
                val server = (haConfig().optString("time_zone").ifEmpty { null } ?: HaLocale.serverTimeZone)
                    ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: local
                EnergyZones(HaLocale.current.timeZone, server, local)
            },
            now = now,
            scheduler = { delay, run ->
                val r = Runnable { run() }
                main.postDelayed(r, delay)
                ({ main.removeCallbacks(r) })
            },
            stateUnit = { id -> store[id]?.attributes?.get("unit_of_measurement") as? String },
            // `config.unit_system.length === "km"`: a config without one is HA's imperial default.
            metricLength = { haConfig().optJSONObject("unit_system")?.optString("length") == "km" },
            withStates = ::withStates,
            co2Entities = ::co2Entities,
            // HA counts from Sunday, java.time from Monday.
            firstWeekday = { java.time.DayOfWeek.of((HaFormat.firstWeekdayIndex() + 6) % 7 + 1) },
            savedPreset = savedPreset?.invoke(),
            knowsSaved = savedPreset != null,
            savedCombine = savedCombine(),
            midnightRollover = key == EnergyPanel.NOW && pageUrl()?.let { LovelaceParser.parseRoute(it).first } == EnergyPanel.PANEL,
        ).also { collection ->
            energyCollections[key] = collection
            collection.onPreferences = { read ->
                energyPrefs = read
                onEnergyPrefsChanged?.invoke(read)
                if (energyResources != null) energyChecks.values.toList().forEach { it() }
            }
        }

    private fun co2Entities() = HaDisplay.registry.filterValues { it.platform == "co2signal" }.keys.toList()

    /** Only the generated Energy panel owns all its runtime lookups. Its cards can stay mounted across a meter change. */
    internal fun updateEnergyPrefs(prefs: EnergyPrefs, retainRuntime: (Set<String>) -> Unit) {
        energyPrefs = prefs
        onEnergyPrefsChanged?.invoke(prefs)
        val collections = energyCollections.values
        val info = collections.firstNotNullOfOrNull { it.state?.info } ?: EnergyInfo.EMPTY
        retainRuntime(EnergyPanel.runtimeEntities(prefs, co2Entities(), info))
        collections.forEach { it.applyPrefs(prefs) }
    }

    /**
     * Runs [then] on the main thread once the store has each of [ids]' states, or Home Assistant has said it has none or failed to send it:
     * they join the entity subscription ([watchEntity]). A state that hasn't come in [STATES_WAIT_MS] is done without, and
     * [late] runs once they're all there after all. The returned handle ends the wait: neither runs after it. Main thread.
     */
    internal fun withStates(ids: Set<String>, then: () -> Unit, late: () -> Unit): () -> Unit {
        // External statistics such as source:meter never have a state or a missing-entity snapshot.
        val entities = ids.filter(CoreRules::isCoreEntityId)
        fun waiting() = !entities.all(store::isSettled)
        // Even those with a state: a dialog may have brought it, and takes it along when it closes.
        entities.forEach(watchEntity)
        if (!waiting()) {
            then()
            return { }
        }
        val handles = ArrayList<() -> Unit>()
        var ran = false
        var over = false
        fun end() {
            over = true
            handles.forEach { it() }
        }
        fun check(timedOut: Boolean) {
            if (over) return
            if (!waiting()) {
                end()
                if (ran) late() else then()
            } else if (timedOut) {
                ran = true
                then()
            }
        }
        handles += store.subscribeSnapshot { main.post { check(false) } }
        for (id in entities) handles += store.subscribe(id) { main.post { check(false) } }
        main.postDelayed({ check(true) }, STATES_WAIT_MS)
        main.post { check(false) }
        return ::end
    }

    private companion object {
        const val STATES_WAIT_MS = 3_000L
        val nextSessionId = java.util.concurrent.atomic.AtomicLong()
    }
}
