/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.util.LruCache
import android.os.Looper
import android.view.View
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.GuardedHandler
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.max

/** Shared context passed to every Vitro card renderer on the active view. */
class VitroCardContext(
    val context: Context,
    val haBase: String,
    val store: EntityStore,
    val theme: ResolvedTheme,
    val resources: List<LovelaceResource>,
    val accessToken: () -> String?,
    val haConfig: () -> JSONObject = { JSONObject() },
    val callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit,
    /**
     * [callService] that reports whether Home Assistant accepted the call (false too when it never reached HA).
     * Without one (tests) it calls [callService] and reports nothing.
     */
    val callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit =
        { domain, service, data, target, _ -> callService(domain, service, data, target) },
    val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    val navigate: (path: String) -> Unit,
    val openMoreInfo: (entityId: String) -> Unit,
    val fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit,
    val subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit,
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
    /**
     * A web island looked up [entityId] at runtime: the entity subscription takes it in, so its changes reach the
     * island. Any thread. The default (tests, no engine) does nothing.
     */
    val watchEntity: (entityId: String) -> Unit = {},
    /**
     * A web island walked `hass.states` (`Object.values`, `for…in`): HA's frontend hands a card every state, so the
     * view it sits on follows every entity from now on. Any thread. The default (tests, no engine) does nothing.
     */
    val watchAllEntities: () -> Unit = {},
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
     * card, or one inside it): the card's view goes to HA's frontend
     * ([dev.glassworks.engine.vitro.compat.IslandFrontend]). Main thread. The default (tests, no engine) does nothing.
     */
    val needsFrontend: (card: CardConfig, tags: List<String>, owners: List<String>) -> Unit = { _, _, _ -> },
    /** An island's card answered `getCardSize()` with [size] (main thread): HA's masonry view weighs it by that. */
    val islandCardSize: (card: CardConfig, size: Double) -> Unit = { card, size ->
        dev.glassworks.engine.vitro.compat.IslandCardSizes.record(card.raw, size)
    },
    /**
     * A web island's [card] threw on something an island page doesn't have and drew nothing ([reason] names it): its
     * view goes to HA's frontend, as for [needsFrontend]. Main thread. The default (tests, no engine) does nothing.
     */
    val islandFailed: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
    /**
     * A native `custom:auto-entities` [card] matched a row (or card) Vitro doesn't draw natively ([reason] names it,
     * [dev.glassworks.engine.vitro.compat.WebFallback.matchedReason]): its view goes to HA's frontend, as for
     * [needsFrontend]. Main thread. The default (tests, no engine) does nothing.
     */
    val matchedNeedFrontend: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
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
     * Opens HA's own More Info dialog for an entity in HA's frontend, over the view on screen, on its `more-info-view`
     * ([view], null for its default), for what only HA's frontend has ([reason]): a logbook entry's detail dialog.
     * False when there's no page to open it in (tests, no engine): the caller does what it would without HA's frontend.
     */
    val moreInfoInFrontend: (entityId: String, view: String?, reason: String) -> Boolean = { _, _, _ -> false },
) {
    val dp: Float = context.resources.displayMetrics.density
    /** The main thread, for the card's own updates: one that throws is logged and dropped ([GuardedHandler]). */
    val main: Handler = GuardedHandler(Looper.getMainLooper())

    /**
     * CSS custom properties in force for the card being built: the ones its enclosing cards and its own `card_mod`
     * set on `ha-card` (names without `--`). The view sets them around each card's construction, so a card reads
     * them in its constructor, the way a browser inherits them through the card's shadow roots.
     */
    var cardVars: Map<String, String> = emptyMap()

    /**
     * HA's `layout` property on the card being built (hui-card's): `"grid"` for a card placed straight in a sections
     * view's grid section, null anywhere else (inside a stack, a grid card, masonry). Set around each card's
     * construction like [cardVars]; Mushroom 5 sizes its vertical info differently in a grid.
     */
    var cardLayout: String? = null

    /**
     * The type of the view being built (`masonry`, `sections`, `panel`, `sidebar`, a layout-card view's `custom:` type),
     * null outside a view (More Info, tests). Set once per view build; Bubble Card picks its layout from it.
     */
    var viewType: String? = null

    fun px(dpVal: Float): Int = (dpVal * dp).toInt()

    /**
     * This context for a card that sets its own `font-family` (card-mod): the same in every way, but its views are
     * built on a [VitroFontContext], so every text the card draws (and the cards inside it) uses [fontFamily].
     */
    fun withFontFamily(fontFamily: String): VitroCardContext = VitroCardContext(
        context = VitroFontContext(context, fontFamily),
        haBase = haBase,
        store = store,
        theme = theme,
        resources = resources,
        accessToken = accessToken,
        haConfig = haConfig,
        callService = callService,
        callServiceThen = callServiceThen,
        callWs = callWs,
        navigate = navigate,
        openMoreInfo = openMoreInfo,
        fetchHistory = fetchHistory,
        subscribeTemplate = subscribeTemplate,
        islandServer = islandServer,
        openIslandPage = openIslandPage,
        subscribeForecast = subscribeForecast,
        haUser = haUser,
        cameraPlayers = cameraPlayers,
        subscribeWs = subscribeWs,
        subscribeWsFresh = subscribeWsFresh,
        subscribeWsStarted = subscribeWsStarted,
        now = now,
        pageUrl = pageUrl,
        watchEntity = watchEntity,
        watchAllEntities = watchAllEntities,
        watchRegistries = watchRegistries,
        watchToken = watchToken,
        touch = touch,
        needsFrontend = needsFrontend,
        islandFailed = islandFailed,
        islandCardSize = islandCardSize,
        matchedNeedFrontend = matchedNeedFrontend,
        haConnected = haConnected,
        haConnectionEpoch = haConnectionEpoch,
        watchConnection = watchConnection,
        watchConfig = watchConfig,
        pageStorage = pageStorage,
        showToast = showToast,
        navigateReplace = navigateReplace,
        moreInfoInFrontend = moreInfoInFrontend,
    ).also {
        it.cardVars = cardVars
        it.cardLayout = cardLayout
        it.viewType = viewType
    }

    /** [sp] scaled by the theme's text size ([ResolvedTheme.fontScale]); pass the result to `setTextSize(SP, …)`. */
    fun scaledSp(sp: Float): Float = sp * theme.fontScale

    /**
     * Dispatches a standard HA Lovelace `tap_action` / `hold_action` / `double_tap_action`. When the action carries
     * a `confirmation`, a native dialog asks first and the action only runs on Confirm.
     */
    fun performAction(action: ActionConfig, defaultEntityId: String?) {
        // A tap runs in its own message, outside the card's guards: a throw here is logged, the tap does nothing.
        try {
            performActionNow(action, defaultEntityId)
        } catch (e: Exception) {
            VitroFailures.report("action", null, e)
        }
    }

    private fun performActionNow(action: ActionConfig, defaultEntityId: String?) {
        val prompt = action.confirmation
        if (prompt != null && action.action != "none") {
            // The dialog's button runs on its own message, outside [performAction]'s guard.
            confirmThen(prompt) {
                try {
                    runAction(action, defaultEntityId)
                } catch (e: Exception) {
                    VitroFailures.report("action", null, e)
                }
            }
            return
        }
        runAction(action, defaultEntityId)
    }

    private fun confirmThen(message: String, onConfirm: () -> Unit) {
        runCatching {
            AlertDialog.Builder(context)
                .setMessage(message)
                .setNegativeButton(HaText.ui("ui.common.cancel"), null)
                .setPositiveButton("Confirm") { _, _ -> onConfirm() }
                .show()
        }
    }

    private fun runAction(action: ActionConfig, defaultEntityId: String?) {
        // HA's handleAction tells in a toast when an action has nothing to act on.
        fun missing(key: String) = showToast(HaToast(HaText.ui(key)))
        when (action.action) {
            "none" -> Unit
            "toggle" -> defaultEntityId?.let(::toggleEntity) ?: missing("ui.panel.lovelace.cards.actions.no_entity_toggle")
            // HA's handleAction: the action's own `entity`, else the card's.
            "more-info" -> (action.entity ?: defaultEntityId)?.let(openMoreInfo) ?: missing("ui.panel.lovelace.cards.actions.no_entity_more_info")
            "navigate" -> action.navigationPath?.takeIf { it.isNotEmpty() }?.let(if (action.replace) navigateReplace else navigate)
                ?: missing("ui.panel.lovelace.cards.actions.no_navigation_path")
            "call-service", "perform-action" -> {
                val svc = action.service?.takeIf { it.isNotEmpty() } ?: return missing("ui.panel.lovelace.cards.actions.no_action")
                val domain = svc.substringBefore('.', "")
                val name = svc.substringAfter('.', "")
                if (domain.isNotEmpty() && name.isNotEmpty()) {
                    callService(domain, name, action.serviceData, action.target)
                }
            }
            "url" -> action.urlPath?.takeIf { it.isNotEmpty() }?.let(navigate) ?: missing("ui.panel.lovelace.cards.actions.no_url")
        }
    }

    /**
     * An optimistic write: shows [next] at once and calls the service. If HA turns the call down, the entity goes back
     * to its last confirmed state (what HA reported, or what it accepted since), unless a newer state replaced the
     * optimistic one meanwhile (that one is the truth): an entity HA didn't change sends no event that would correct
     * it. Overlapping writes to one entity share that confirmed state, so a refused write never restores another
     * write's refused value. With no [next] (nothing to show) it only calls. Main thread only.
     */
    fun callOptimistic(next: EntityState?, domain: String, service: String, data: JSONObject?, target: JSONObject? = null) {
        if (next == null) {
            callServiceThen(domain, service, data, target) {}
            return
        }
        val id = next.entityId
        val writes = optimisticWrites.getOrPut(store) { HashMap() }
        val current = store[id]
        val pending = writes[id] ?: current?.let { PendingWrites(it).also { p -> writes[id] = p } }
        val seq = pending?.let { p ->
            // The store holds something other than our last proposal: HA reported it meanwhile, so it is the
            // confirmed state now, newer than every write issued so far.
            if (current != null && p.latest != null && current !== p.latest) {
                p.confirmed = current
                p.confirmedSeq = p.issued
            }
            p.latest = next
            p.outstanding++
            ++p.issued
        } ?: 0
        store.putLocal(next)
        callServiceThen(domain, service, data, target) { ok ->
            main.post {
                val p = pending ?: return@post
                if (ok) {
                    // HA accepted it: this is what the entity becomes, the state a later refusal goes back to (unless
                    // HA has already reported something newer than this write).
                    if (seq > p.confirmedSeq) {
                        p.confirmed = next
                        p.confirmedSeq = seq
                    }
                } else if (p.latest === next && store[id] === next) {
                    // The newest write was refused and nothing newer replaced it: back to the confirmed state.
                    store.putLocal(p.confirmed)
                }
                if (--p.outstanding == 0) writes.remove(id)
            }
        }
    }

    /** HA's `toggle` for one entity: the domain's own service, with an optimistic flip for plain on/off states. */
    fun toggleEntity(entityId: String) {
        val domain = entityId.substringBefore('.')
        val cur = store[entityId]
        val (targetDomain, service) = when (domain) {
            "lock" -> "lock" to if (cur?.state == "locked") "unlock" else "lock"
            // HA's toggleEntity: a script that is off starts; one that's running (or in any other state) stops.
            "script" -> "script" to if (cur == null || cur.state == "off") "turn_on" else "turn_off"
            // HA's toggle on things that can only fire: press the button, activate the scene.
            "button", "input_button" -> domain to "press"
            "scene" -> "scene" to "turn_on"
            in TOGGLE_DOMAINS -> domain to "toggle"
            else -> "homeassistant" to "toggle"
        }
        // Optimistic local state flip for instant native responsiveness (undone if HA turns the call down).
        val flipped = if (cur != null && domain != "script" && cur.state in setOf("on", "off")) {
            cur.copy(state = if (cur.state == "on") "off" else "on")
        } else {
            null
        }
        callOptimistic(flipped, targetDomain, service, JSONObject().put("entity_id", entityId))
    }

    /**
     * Loads an HA-hosted image asynchronously on a shared daemon pool and delivers on the main thread.
     * Images are downsampled to at most [MAX_IMAGE_DIM] px on the long edge and decoded as RGB_565, and kept
     * in a shared 12 MB LRU cache. URLs carrying a `t=` query parameter (live camera polls) are never cached.
     * A [public] image (one of HA's static assets) goes without the panel's token. A [fullColor] one is decoded as
     * ARGB_8888 instead: RGB_565 keeps 5 or 6 bits a channel, which bands a smooth gradient (an album cover's sky
     * the media control card scales up and draws big) into steps a browser's picture doesn't have.
     */
    fun loadImage(rawUrl: String, owner: View? = null, public: Boolean = false, fullColor: Boolean = false, done: (Bitmap?) -> Unit) {
        if (owner == null) fetchImage(rawUrl, public, fullColor, done) else whenShown(owner) { fetchImage(rawUrl, public, fullColor, done) }
    }

    /**
     * Runs [action] once [view] is on screen, as HA's page never loads a hidden card's images: now when it's shown,
     * at the first frame that shows it when it's attached but hidden (its visibility conditions, a cached view that
     * isn't the current one). A view not attached yet decides on the next turn of the main loop (the build attaches
     * a card in the turn that creates it); one never attached (built on its own) runs it then.
     */
    private fun whenShown(view: View, action: () -> Unit) {
        fun decide() = if (view.isAttachedToWindow && !view.isShown) awaitShown(view, action) else action()
        if (view.isAttachedToWindow) decide() else main.post(::decide)
    }

    private fun awaitShown(view: View, action: () -> Unit) {
        val observer = view.viewTreeObserver
        lateinit var detach: View.OnAttachStateChangeListener
        val preDraw = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (view.isShown) {
                    stop()
                    action()
                }
                return true
            }

            fun stop() {
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                view.removeOnAttachStateChangeListener(detach)
            }
        }
        // A card taken off screen (its view rebuilt) never shows: its wait ends with it.
        detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = preDraw.stop()
        }
        observer.addOnPreDrawListener(preDraw)
        view.addOnAttachStateChangeListener(detach)
    }

    private fun fetchImage(rawUrl: String, public: Boolean, fullColor: Boolean, done: (Bitmap?) -> Unit) {
        val fullUrl = absoluteUrl(rawUrl)
        val cacheable = !LIVE_PARAM.containsMatchIn(fullUrl)
        // The same picture at the two depths is two cache entries.
        val cacheKey = if (fullColor) "$fullUrl#argb8888" else fullUrl
        pendingImageLoads.incrementAndGet()
        // The cache generation this load started under: a clear while it was in flight (another sign-in) keeps its
        // image out of the cache and off the card.
        val generation = cacheGeneration
        val deliver = { bmp: Bitmap? ->
            main.post {
                try {
                    done(bmp?.takeIf { generation == cacheGeneration })
                } finally {
                    pendingImageLoads.decrementAndGet()
                }
            }
        }
        if (cacheable) {
            IMAGE_CACHE.get(cacheKey)?.takeIf { !it.isRecycled }?.let { hit ->
                deliver(hit)
                return
            }
        }
        IMAGE_POOL.execute {
            val bmp = runCatching {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    if (!public) haToken(fullUrl)?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
                try {
                    // Bounded before decoding: a huge asset (with or without a Content-Length) fails, not the heap.
                    if (conn.responseCode in 200..299) decodeDownsampled(conn.inputStream.use { VitroIslandServer.readCapped(it, MAX_IMAGE_BYTES, expected = conn.contentLength.toLong()) }, fullColor) else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (bmp != null && cacheable) {
                synchronized(IMAGE_CACHE) { if (generation == cacheGeneration) IMAGE_CACHE.put(cacheKey, bmp) }
            }
            deliver(bmp)
        }
    }

    /**
     * Loads an SVG image (weather-card's icons, from its `icons:` folder or its CDN, as the browser would) and parses it
     * with [dev.glassworks.engine.vitro.cards.MdSvg]'s subset, delivering on the main thread: null when it can't be
     * fetched, is over 512 KB or isn't an SVG Vitro reads. Parsed images are kept, so a dashboard reads each once.
     * Only Home Assistant's own origin gets the panel's token.
     */
    fun loadSvg(rawUrl: String, done: (dev.glassworks.engine.vitro.cards.MdSvg?) -> Unit) {
        val fullUrl = absoluteUrl(rawUrl)
        synchronized(SVG_CACHE) { SVG_CACHE[fullUrl] }?.let { hit -> done(hit); return }
        pendingImageLoads.incrementAndGet()
        // A clear while it's in flight (another sign-in) keeps its image out of the cache and off the card.
        val generation = cacheGeneration
        IMAGE_POOL.execute {
            val svg = runCatching {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    haToken(fullUrl)?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
                try {
                    if (conn.responseCode in 200..299) {
                        dev.glassworks.engine.vitro.cards.MdSvg.parse(String(conn.inputStream.use { VitroIslandServer.readCapped(it, MAX_SVG_BYTES) }, Charsets.UTF_8))
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (svg != null) synchronized(SVG_CACHE) { if (generation == cacheGeneration) SVG_CACHE[fullUrl] = svg }
            main.post { try { done(svg?.takeIf { generation == cacheGeneration }) } finally { pendingImageLoads.decrementAndGet() } }
        }
    }

    /** An embedded picture: the decoded [bitmap] (maybe sampled down) and the image's own [width] and [height]. */
    class Embedded(val bitmap: Bitmap, val width: Int, val height: Int)

    /**
     * Decodes an embedded raster (`data:image/…;base64,…`) off the main thread and delivers it there, or null when it
     * isn't one, is too big to read ([MAX_EMBEDDED_CHARS]) or doesn't decode. It is sampled down to at most
     * [MAX_EMBEDDED_PIXELS], alpha kept (a small icon may carry a large source).
     */
    fun decodeEmbedded(dataUri: String, done: (Embedded?) -> Unit) {
        pendingImageLoads.incrementAndGet()
        IMAGE_POOL.execute {
            val out = runCatching { decodeEmbeddedRaster(dataUri) }.getOrNull()
            main.post { try { done(out) } finally { pendingImageLoads.decrementAndGet() } }
        }
    }

    /**
     * `GET`s an HA REST path (e.g. `/api/calendars/calendar.home?start=…&end=…`) with the panel's bearer token on
     * the shared daemon pool and delivers the parsed [JSONObject] / [JSONArray] on the main thread, or null on any
     * failure (network, non-2xx, bad JSON).
     */
    fun fetchJson(path: String, done: (Any?) -> Unit) {
        val fullUrl = absoluteUrl(path)
        IMAGE_POOL.execute {
            val parsed = runCatching {
                val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/json")
                    haToken(fullUrl)?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.use { VitroIslandServer.readCapped(it, MAX_JSON_BYTES) }
                        JSONTokener(String(body, Charsets.UTF_8)).nextValue()
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            main.post { done(parsed) }
        }
    }

    /** The panel's token for [url] on Home Assistant's own origin; an image on any other host gets no credentials. */
    private fun haToken(url: String): String? {
        if (!sameOrigin(url, haBase)) return null
        return accessToken()?.takeIf { it.isNotEmpty() }
    }

    private fun absoluteUrl(raw: String): String = when {
        raw.startsWith("http://") || raw.startsWith("https://") -> raw
        raw.startsWith("/") -> haBase.trimEnd('/') + raw
        else -> haBase.trimEnd('/') + "/" + raw
    }

    companion object {
        /**
         * [loadImage] calls whose bitmap hasn't reached its card yet. A testability hook: the parity harness waits
         * for zero before it draws (#793), so a late image can't leave a card half drawn.
         */
        internal val pendingImageLoads = java.util.concurrent.atomic.AtomicInteger()

        /**
         * The domains [toggleEntity] switches with their own `toggle` service once a `toggle` action runs. Only which
         * service a toggle calls: whether a tap toggles by default is HA's [ActionConfig.DOMAINS_TOGGLE].
         */
        val TOGGLE_DOMAINS = setOf(
            "light", "switch", "fan", "input_boolean", "cover", "lock",
            "automation", "script", "humidifier", "siren", "valve",
        )

        /** SVGs [loadSvg] parsed, by address (a few weather icons). */
        private val SVG_CACHE = object : LinkedHashMap<String, dev.glassworks.engine.vitro.cards.MdSvg>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, dev.glassworks.engine.vitro.cards.MdSvg>?) = size > 32
        }

        /** The largest SVG [loadSvg] reads. */
        private const val MAX_SVG_BYTES = 512 shl 10

        /** The largest encoded image [loadImage] reads; past it the load fails (null). */
        private const val MAX_IMAGE_BYTES = 12 shl 20

        /** The largest REST answer [fetchJson] reads (a calendar's events, statistics); past it, null. */
        private const val MAX_JSON_BYTES = 4 shl 20

        private val IMAGE_POOL = Executors.newFixedThreadPool(3) { r -> Thread(r, "vitro-img").apply { isDaemon = true } }

        /** Long-edge cap in px: plenty for a 1440x720 panel, 4x-8x less memory than full-size ARGB_8888. */
        private const val MAX_IMAGE_DIM = 720
        private const val IMAGE_CACHE_KB = 12 * 1024
        private val LIVE_PARAM = Regex("[?&]t=")

        private val IMAGE_CACHE = object : LruCache<String, Bitmap>(IMAGE_CACHE_KB) {
            override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.allocationByteCount / 1024)
        }

        /** Drops every cached image: they were fetched with a sign-in (or a Home Assistant) that no longer holds. */
        fun clearImageCache() = synchronized(IMAGE_CACHE) {
            // A load already on its way under the old sign-in doesn't put its image back afterwards.
            cacheGeneration++
            IMAGE_CACHE.evictAll()
            synchronized(SVG_CACHE) { SVG_CACHE.clear() }
        }

        @Volatile private var cacheGeneration = 0

        /** The optimistic writes still waiting for HA, per store and entity ([callOptimistic]); main thread only. */
        private class PendingWrites(var confirmed: EntityState) {
            var latest: EntityState? = null
            var outstanding = 0

            /** Writes issued so far (each gets the next number), and the newest one [confirmed] reflects. */
            var issued = 0
            var confirmedSeq = 0
        }

        private val optimisticWrites = java.util.WeakHashMap<EntityStore, HashMap<String, PendingWrites>>()

        /** Who the cached images were fetched as: the sign-in ([tokenSignIn]) of the last token used. */
        private var imageSignIn: String? = null

        /**
         * The panel is about to use [token]. When it belongs to another sign-in than the last one (another account on
         * the same Home Assistant, or the same one signed in again), images fetched with the old one go. A routine
         * refresh of the same sign-in keeps them.
         */
        fun noteToken(token: String) = synchronized(IMAGE_CACHE) {
            val who = tokenSignIn(token) ?: return@synchronized
            if (imageSignIn != null && imageSignIn != who) clearImageCache()
            imageSignIn = who
        }

        /**
         * The sign-in a Home Assistant access token belongs to: its JWT `iss`, the refresh token it was issued from
         * (the same across refreshes, new on every sign-in). Null when it isn't a JWT HA issued.
         */
        internal fun tokenSignIn(token: String): String? = runCatching {
            val parts = token.split('.')
            if (parts.size != 3) return null
            val payload = android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            JSONObject(String(payload, Charsets.UTF_8)).optString("iss").ifEmpty { null }
        }.getOrNull()

        /**
         * True when [a] and [b] are the same origin: scheme, host and effective port (RFC 6454), so
         * `https://homeassistant.local` and `https://homeassistant.local:443` match and other ports don't.
         */
        fun sameOrigin(a: String?, b: String?): Boolean {
            val x = canonicalOrigin(a) ?: return false
            return x == canonicalOrigin(b)
        }

        private fun canonicalOrigin(url: String?): String? {
            val origin = url?.let(OAuth::origin) ?: return null
            return when {
                origin.startsWith("https://") && origin.endsWith(":443") -> origin.removeSuffix(":443")
                origin.startsWith("http://") && origin.endsWith(":80") -> origin.removeSuffix(":80")
                else -> origin
            }
        }

        /** The longest embedded image text read (about 6 MiB of image). */
        private const val MAX_EMBEDDED_CHARS = 8 shl 20

        /** Decoded pixels an embedded image may take (4 MiB as ARGB). */
        private const val MAX_EMBEDDED_PIXELS = 1L shl 20

        internal fun decodeEmbeddedRaster(dataUri: String): Embedded? {
            val payload = dataUri.substringAfter(',', "")
            if (payload.isEmpty() || payload.length > MAX_EMBEDDED_CHARS) return null
            val bytes = android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while ((w / sample).toLong() * (h / sample) > MAX_EMBEDDED_PIXELS) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            return Embedded(bmp, w, h)
        }

        internal fun decodeDownsampled(bytes: ByteArray, fullColor: Boolean = false): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            var sample = 1
            while (longest / sample > MAX_IMAGE_DIM) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (fullColor) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    }
}
