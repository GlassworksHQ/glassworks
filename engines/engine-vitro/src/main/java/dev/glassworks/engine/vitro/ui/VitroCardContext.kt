/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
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

/**
 * Shared context passed to every Vitro card renderer on the active view: the page's [session] (one per page and Home
 * Assistant) and the card's [scope] (where in the dashboard it is being built).
 *
 * Every property here reads through to one of the two; this class holds no state of its own (VitroCardContextShapeTest
 * fails on a field added here). A session-wide thing goes in [VitroSession], a per-card one in [CardScope], so a copy
 * for a card ([withFontFamily]) can't leave one behind.
 */
class VitroCardContext(val session: VitroSession, val scope: CardScope) {
    /**
     * Today's parameter list: a [VitroSession] and a [CardScope] made from it. The per-view hooks given here are
     * already bound to their view, so the session's ignore the [ViewBuildTag]. Each parameter is documented on
     * [VitroSession] (or [CardScope]). Superseded by `VitroCardContext(session, scope)`, which the engine uses (one
     * session per page); this constructor is deprecated once the tests that still call it have moved.
     */
    constructor(
        context: Context,
        haBase: String,
        store: EntityStore,
        theme: ResolvedTheme,
        resources: List<LovelaceResource>,
        accessToken: () -> String?,
        haConfig: () -> JSONObject = { JSONObject() },
        callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit,
        callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit =
            { domain, service, data, target, _ -> callService(domain, service, data, target) },
        callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
        navigate: (path: String) -> Unit,
        openMoreInfo: (entityId: String) -> Unit,
        fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit,
        subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit,
        islandServer: VitroIslandServer? = null,
        openIslandPage: ((url: String) -> Page?)? = null,
        subscribeForecast: (entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit) -> () -> Unit = { _, _, _ -> {} },
        haUser: () -> JSONObject = { JSONObject() },
        cameraPlayers: CameraPlayers? = null,
        subscribeWs: (msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit) -> () -> Unit = { _, _, _ -> {} },
        subscribeWsFresh: (
            message: () -> JSONObject,
            onEvent: (event: JSONObject, first: Boolean) -> Unit,
            onError: (JSONObject?) -> Unit,
        ) -> () -> Unit = { message, onEvent, onError -> subscribeWs(message(), { onEvent(it, false) }, onError) },
        subscribeWsStarted: (
            msg: JSONObject,
            onStarted: () -> Unit,
            onEvent: (JSONObject) -> Unit,
            onError: (JSONObject?) -> Unit,
        ) -> () -> Unit = { msg, onStarted, onEvent, onError ->
            var failed = false
            subscribeWs(msg, onEvent) { e -> failed = true; onError(e) }.also { if (!failed) onStarted() }
        },
        now: () -> Long = VitroClock::now,
        pageUrl: () -> String? = { null },
        watchEntity: (entityId: String) -> Unit = {},
        loadDisplay: (entityIds: Collection<String>) -> Boolean = { false },
        watchAllEntities: () -> Unit = {},
        watchRegistries: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
        watchToken: (onChange: () -> Unit) -> () -> Unit = { { } },
        touch: Boolean = true,
        needsFrontend: (card: CardConfig, tags: List<String>, owners: List<String>) -> Unit = { _, _, _ -> },
        islandCardSize: (card: CardConfig, size: Double) -> Unit = { card, size ->
            dev.glassworks.engine.vitro.compat.IslandCardSizes.record(card.raw, size)
        },
        islandFailed: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
        matchedNeedFrontend: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
        haConnected: () -> Boolean = { true },
        haConnectionEpoch: () -> Long = { 0L },
        watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit = { { } },
        watchConfig: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
        pageStorage: () -> JSONObject? = { null },
        showToast: (HaToast) -> Unit = {},
        navigateReplace: (path: String) -> Unit = navigate,
        moreInfoInFrontend: (entityId: String, view: String?, reason: String) -> Boolean = { _, _, _ -> false },
    ) : this(
        VitroSession(
            haBase = haBase,
            store = store,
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
            loadDisplay = loadDisplay,
            watchAllEntities = { _ -> watchAllEntities() },
            watchRegistries = watchRegistries,
            watchToken = watchToken,
            touch = touch,
            needsFrontend = { _, card, tags, owners -> needsFrontend(card, tags, owners) },
            islandCardSize = { _, card, size -> islandCardSize(card, size) },
            islandFailed = { _, card, reason -> islandFailed(card, reason) },
            matchedNeedFrontend = matchedNeedFrontend,
            haConnected = haConnected,
            haConnectionEpoch = haConnectionEpoch,
            watchConnection = watchConnection,
            watchConfig = watchConfig,
            pageStorage = pageStorage,
            showToast = showToast,
            navigateReplace = navigateReplace,
            moreInfoInFrontend = moreInfoInFrontend,
        ),
        CardScope(context = context, theme = theme, build = ViewBuildTag(resources)),
    )

    // The card's scope.
    val context: Context get() = scope.context
    val theme: ResolvedTheme get() = scope.theme
    val dp: Float get() = scope.dp
    /** The dashboard's resources when the card's view was built ([ViewBuildTag.resources]). */
    val resources: List<LovelaceResource> get() = scope.build.resources
    /** [CardScope.cardVars]: the custom properties in force for this card. Settable for tests only. */
    var cardVars: Map<String, String>
        get() = scope.cardVars
        set(value) { scope.cardVars = value }
    /** [CardScope.cardLayout]: HA's `layout` for this card. Settable for tests only. */
    var cardLayout: String?
        get() = scope.cardLayout
        set(value) { scope.cardLayout = value }
    /** [CardScope.viewType]: the type of the card's view. Settable for tests only. */
    var viewType: String?
        get() = scope.viewType
        set(value) { scope.viewType = value }

    // The page's session.
    val haBase: String get() = session.haBase
    val store: EntityStore get() = session.store
    val accessToken: () -> String? get() = session.accessToken
    val haConfig: () -> JSONObject get() = session.haConfig
    val callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit get() = session.callService
    val callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit
        get() = session.callServiceThen
    val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit get() = session.callWs
    val navigate: (path: String) -> Unit get() = session.navigate
    val openMoreInfo: (entityId: String) -> Unit get() = session.openMoreInfo
    val fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit get() = session.fetchHistory
    val subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit get() = session.subscribeTemplate
    val islandServer: VitroIslandServer? get() = session.islandServer
    val openIslandPage: ((url: String) -> Page?)? get() = session.openIslandPage
    val subscribeForecast: (entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit) -> () -> Unit
        get() = session.subscribeForecast
    val haUser: () -> JSONObject get() = session.haUser
    val cameraPlayers: CameraPlayers? get() = session.cameraPlayers
    val subscribeWs: (msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit) -> () -> Unit get() = session.subscribeWs
    val subscribeWsFresh: (
        message: () -> JSONObject,
        onEvent: (event: JSONObject, first: Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit get() = session.subscribeWsFresh
    val subscribeWsStarted: (
        msg: JSONObject,
        onStarted: () -> Unit,
        onEvent: (JSONObject) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit get() = session.subscribeWsStarted
    val now: () -> Long get() = session.now
    val pageUrl: () -> String? get() = session.pageUrl
    val watchEntity: (entityId: String) -> Unit get() = session.watchEntity
    val loadDisplay: (entityIds: Collection<String>) -> Boolean get() = session.loadDisplay
    val watchRegistries: (onChange: (JSONObject) -> Unit) -> () -> Unit get() = session.watchRegistries
    val watchToken: (onChange: () -> Unit) -> () -> Unit get() = session.watchToken
    val touch: Boolean get() = session.touch
    val matchedNeedFrontend: (card: CardConfig, reason: String) -> Unit get() = session.matchedNeedFrontend
    val haConnected: () -> Boolean get() = session.haConnected
    val haConnectionEpoch: () -> Long get() = session.haConnectionEpoch
    val watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit get() = session.watchConnection
    val watchConfig: (onChange: (JSONObject) -> Unit) -> () -> Unit get() = session.watchConfig
    val pageStorage: () -> JSONObject? get() = session.pageStorage
    val showToast: (HaToast) -> Unit get() = session.showToast
    val navigateReplace: (path: String) -> Unit get() = session.navigateReplace
    val moreInfoInFrontend: (entityId: String, view: String?, reason: String) -> Boolean get() = session.moreInfoInFrontend
    /** The main thread, for the card's own updates: one that throws is logged and dropped ([GuardedHandler]). */
    val main: Handler get() = session.main

    // The session's per-view hooks, for the view this card was built in ([CardScope.build]).
    val watchAllEntities: () -> Unit get() = { session.watchAllEntities(scope.build) }
    val needsFrontend: (card: CardConfig, tags: List<String>, owners: List<String>) -> Unit
        get() = { card, tags, owners -> session.needsFrontend(scope.build, card, tags, owners) }
    val islandCardSize: (card: CardConfig, size: Double) -> Unit get() = { card, size -> session.islandCardSize(scope.build, card, size) }
    val islandFailed: (card: CardConfig, reason: String) -> Unit get() = { card, reason -> session.islandFailed(scope.build, card, reason) }

    fun px(dpVal: Float): Int = (dpVal * dp).toInt()

    /**
     * This context for a card that sets its own `font-family` (card-mod): the same session and the same scope, but
     * its views are built on a [VitroFontContext], so every text the card draws (and the cards inside it) uses
     * [fontFamily].
     */
    fun withFontFamily(fontFamily: String): VitroCardContext {
        val font = scope.withFontFamily(fontFamily)
        return if (font === scope) this else VitroCardContext(session, font)
    }

    /** [sp] scaled by the theme's text size ([ResolvedTheme.fontScale]); pass the result to `setTextSize(SP, …)`. */
    fun scaledSp(sp: Float): Float = sp * theme.fontScale

    /**
     * Dispatches a standard HA Lovelace `tap_action` / `hold_action` / `double_tap_action`. When the action carries
     * a `confirmation` the signed-in user isn't exempt from, HA's confirmation dialog asks first
     * ([dev.glassworks.engine.vitro.cards.HaConfirmDialog]) and the action only runs on its OK.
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
        // HA's handleAction: `exemptions` lists the users it never asks (`e.user === hass.user?.id`).
        val userId = haUser().optString("id", "").ifEmpty { null }
        if (prompt != null && action.action != "none" && !prompt.exempts(userId)) {
            // The dialog's button runs on its own message, outside [performAction]'s guard.
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.ask(this, action, prompt) {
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
     * An optimistic write: shows [next] at once and calls the service. The store holds [next] until HA's own state for
     * the entity arrives (a `state_changed` diff, applied to HA's own last state behind the proposal, or a reconnect's
     * snapshot), which replaces it. Otherwise the entity goes back to the last state HA delivered
     * ([EntityStore.revertLocal], atomic with the socket's writes):
     * - at once, when HA turns the call down;
     * - [OPTIMISTIC_SETTLE_MS] after HA accepted it, when HA still hasn't reported the entity: a call HA takes but the
     *   device never acts on (a jammed cover, a number or select that doesn't report back, a device that clamps the
     *   value) sends no event that would correct it.
     * Overlapping writes to one entity share that delivered state, so neither a refused write nor an accepted one HA
     * never confirmed is ever what another write goes back to. Only the newest write settles; a newer write supersedes
     * an older one's wait. With no [next] (nothing to show) it only calls. Main thread only.
     */
    fun callOptimistic(next: EntityState?, domain: String, service: String, data: JSONObject?, target: JSONObject? = null) {
        if (next == null) {
            callServiceThen(domain, service, data, target) {}
            return
        }
        val id = next.entityId
        val store = store
        val writes = optimisticWrites.getOrPut(store) { HashMap() }
        val current = store[id]
        val pending = writes[id] ?: current?.let { PendingWrites(it).also { p -> writes[id] = p } }
        pending?.let { p ->
            p.noteDelivered(current)
            // A newer write takes over the wait: it settles on its own answer.
            p.settle?.let { main.removeCallbacks(it) }
            p.settle = null
            p.latest = next
            p.outstanding++
        }
        store.putLocal(next)
        callServiceThen(domain, service, data, target) { ok ->
            main.post {
                val p = pending ?: return@post
                p.noteDelivered(store[id])
                if (p.latest === next && store[id] === next) {
                    if (!ok) {
                        // The newest write was refused and nothing newer replaced it: back to what HA delivered.
                        store.revertLocal(id, next, p.confirmed)
                    } else {
                        // Accepted: HA's state for it should follow. If it doesn't, go back to what HA delivered.
                        val settle = Runnable {
                            p.settle = null
                            store.revertLocal(id, next, p.confirmed)
                            if (p.outstanding == 0 && writes[id] === p) writes.remove(id)
                        }
                        p.settle = settle
                        main.postDelayed(settle, OPTIMISTIC_SETTLE_MS)
                    }
                }
                if (--p.outstanding == 0 && p.settle == null && writes[id] === p) writes.remove(id)
            }
        }
    }

    /**
     * [entityId]'s state with [state] (when given) and [attributes] laid over its own: what a control shows through
     * [callOptimistic] while HA hasn't answered. Null for an entity the store doesn't have, so the write only calls.
     */
    fun proposed(entityId: String, state: String? = null, vararg attributes: Pair<String, Any?>): EntityState? =
        store[entityId]?.let { it.copy(state = state ?: it.state, attributes = it.attributes + attributes) }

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
            // Any other domain: HA's turnOnOffEntity, the entity's own domain (a group's `homeassistant`) and `turn_on`
            // from a state in STATES_OFF, else `turn_off` (frontend 20261125.1, turn-on-off-entity.ts).
            else -> (if (domain == "group") "homeassistant" else domain) to
                if (cur?.state in setOf("closed", "locked", "off")) "turn_on" else "turn_off"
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
        if (dev.glassworks.engine.vitro.compat.DataImages.isDataUri(rawUrl)) return fetchDataImage(rawUrl, fullColor, done)
        val fullUrl = absoluteUrl(rawUrl)
        val cacheable = !LIVE_PARAM.containsMatchIn(fullUrl)
        // The same picture at the two depths is two cache entries.
        val cacheKey = if (fullColor) "$fullUrl#argb8888" else fullUrl
        pendingImageLoads.incrementAndGet()
        // The cache generation this load started under: a clear while it was in flight (another sign-in) keeps its
        // image out of the cache and off the card; a critical memory trim keeps it out of the cache while delivering.
        val generation = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        val deliver: (Bitmap?) -> Unit = { bmp ->
            main.post {
                try {
                    done(bmp?.takeIf { generation == VitroImageCache.generation })
                } finally {
                    pendingImageLoads.decrementAndGet()
                }
            }
        }
        // A picture already on its way (ten cards with the same avatar on a cold view) isn't fetched or decoded again:
        // this load waits for that one, and each caller still gets its own delivery. A live picture is always fetched.
        val key = InFlight.Key(generation, cacheKey)
        if (cacheable) {
            val hit = synchronized(IMAGES_IN_FLIGHT) {
                VitroImageCache.getBitmap(cacheKey) ?: run {
                    if (!IMAGES_IN_FLIGHT.join(key, deliver)) return
                    null
                }
            }
            if (hit != null) {
                deliver(hit)
                return
            }
        }
        IMAGE_POOL.execute {
            var bmp: Bitmap? = null
            try {
                bmp = fetchBitmap(fullUrl, public, fullColor)
            } finally {
                if (cacheable) {
                    // The cache is filled under the same lock a new request checks it under: none starts a second fetch
                    // between the two. Each waiter (the first one too) gets the result; a failure gives them all null.
                    val got = bmp
                    val waiters = synchronized(IMAGES_IN_FLIGHT) {
                        if (got != null) VitroImageCache.putBitmap(cacheKey, got, generation, trimEpoch)
                        IMAGES_IN_FLIGHT.finish(key)
                    }
                    waiters.forEach { it(got) }
                } else {
                    deliver(bmp)
                }
            }
        }
    }

    /** A `data:` picture ([DataImageLoader]), counted and dropped across a sign-in change as a fetched one is. */
    private fun fetchDataImage(uri: String, fullColor: Boolean, done: (Bitmap?) -> Unit) {
        pendingImageLoads.incrementAndGet()
        val generation = VitroImageCache.generation
        DataImageLoader.load(uri, fullColor, IMAGE_POOL, main, context) { bmp ->
            try { done(bmp?.takeIf { generation == VitroImageCache.generation }) } finally { pendingImageLoads.decrementAndGet() }
        }
    }

    /** [fetchImage]'s request and decode, on the pool: the bitmap, or null on any failure. */
    private fun fetchBitmap(fullUrl: String, public: Boolean, fullColor: Boolean): Bitmap? =
        runCatching {
            val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 8_000
                if (!public) haToken(fullUrl)?.let { setRequestProperty("Authorization", "Bearer $it") }
            }
            try {
                // Bounded before decoding: a picture past [MAX_IMAGE_BYTES] is spooled to a file and decoded from it
                // ([decodeImageBody]), never held whole on the heap.
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { decodeImageBody(it, conn.contentLengthLong, context.cacheDir, fullColor = fullColor) }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()

    /**
     * Loads an SVG image (weather-card's icons, from its `icons:` folder or its CDN, as the browser would) and parses it
     * with [dev.glassworks.engine.vitro.cards.MdSvg]'s subset, delivering on the main thread: null when it can't be
     * fetched, is over 512 KB or isn't an SVG Vitro reads. Parsed images are kept, so a dashboard reads each once.
     * Only Home Assistant's own origin gets the panel's token.
     */
    fun loadSvg(rawUrl: String, done: (dev.glassworks.engine.vitro.cards.MdSvg?) -> Unit) {
        val fullUrl = absoluteUrl(rawUrl)
        // A clear while it's in flight (another sign-in) keeps its image out of the cache and off the card.
        val generation = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        val deliver: (dev.glassworks.engine.vitro.cards.MdSvg?) -> Unit = { svg ->
            main.post { try { done(svg?.takeIf { generation == VitroImageCache.generation }) } finally { pendingImageLoads.decrementAndGet() } }
        }
        // The same icon on its way for another forecast day waits for that request, as [fetchImage]'s pictures do.
        val key = InFlight.Key(generation, fullUrl)
        val hit = synchronized(SVG_IN_FLIGHT) {
            VitroImageCache.getSvg(fullUrl) ?: run {
                pendingImageLoads.incrementAndGet()
                if (!SVG_IN_FLIGHT.join(key, deliver)) return
                null
            }
        }
        if (hit != null) {
            done(hit)
            return
        }
        IMAGE_POOL.execute {
            var svg: dev.glassworks.engine.vitro.cards.MdSvg? = null
            try {
                svg = fetchSvg(fullUrl)
            } finally {
                val got = svg
                val waiters = synchronized(SVG_IN_FLIGHT) {
                    if (got != null) VitroImageCache.putSvg(fullUrl, got, generation, trimEpoch)
                    SVG_IN_FLIGHT.finish(key)
                }
                waiters.forEach { it(got) }
            }
        }
    }

    /** [loadSvg]'s request and parse, on the pool: the image, or null on any failure. */
    private fun fetchSvg(fullUrl: String): dev.glassworks.engine.vitro.cards.MdSvg? =
        runCatching {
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

    private fun absoluteUrl(rawUrl: String): String {
        val raw = browserUrl(rawUrl)
        return when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.startsWith("/") -> haBase.trimEnd('/') + raw
            else -> haBase.trimEnd('/') + "/" + raw
        }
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

        /** The largest SVG [loadSvg] reads. */
        private const val MAX_SVG_BYTES = 512 shl 10

        /**
         * The largest encoded image [loadImage] reads into memory. A larger one (HA's img shows a picture of any size,
         * #1783) is spooled to a file and decoded from there, up to [MAX_SPOOLED_IMAGE_BYTES].
         */
        internal const val MAX_IMAGE_BYTES = 12 shl 20

        /** The largest encoded image [loadImage] spools to a file and decodes; past it the load fails (null). */
        internal const val MAX_SPOOLED_IMAGE_BYTES = 64L shl 20

        /**
         * [raw] as the browser reads an `img`'s `src` (the URL standard's parser): without the ASCII whitespace and C0
         * controls around it, and without tabs and newlines in it. HA's `hassUrl` keeps them (#1783).
         */
        internal fun browserUrl(raw: String): String =
            raw.trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }

        /**
         * An image response's body ([expected] its declared length, or -1) decoded as [decodeDownsampled] does: held in
         * memory up to [max] bytes, else written to a temporary file in [spoolDir] up to [spoolMax] and decoded from it,
         * the file deleted after. Null when it's past [spoolMax], can't be read or isn't an image.
         */
        internal fun decodeImageBody(
            input: java.io.InputStream,
            expected: Long,
            spoolDir: java.io.File,
            max: Int = MAX_IMAGE_BYTES,
            spoolMax: Long = MAX_SPOOLED_IMAGE_BYTES,
            fullColor: Boolean,
        ): Bitmap? {
            if (expected > spoolMax) return null
            if (expected in 1..max.toLong()) {
                return runCatching { decodeDownsampled(VitroIslandServer.readCapped(input, max, expected = expected), fullColor) }.getOrNull()
            }
            val head = java.io.ByteArrayOutputStream(if (expected > 0) 0 else 64 shl 10)
            val buf = ByteArray(64 shl 10)
            if (expected <= max) {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) return decodeDownsampled(head.toByteArray(), fullColor)
                    if (head.size() + n > max) {
                        head.write(buf, 0, n)
                        break
                    }
                    head.write(buf, 0, n)
                }
            }
            val file = java.io.File.createTempFile("vitro-image", ".tmp", spoolDir)
            try {
                var written = head.size().toLong()
                file.outputStream().buffered().use { out ->
                    head.writeTo(out)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        written += n
                        if (written > spoolMax) return null
                        out.write(buf, 0, n)
                    }
                }
                return decodeDownsampledFile(file.path, fullColor)
            } finally {
                file.delete()
            }
        }

        /** [decodeDownsampled] of the image in the file at [path], read from the file, never whole into memory. */
        private fun decodeDownsampledFile(path: String, fullColor: Boolean): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return null
            var sample = 1
            while (longest / sample > MAX_IMAGE_DIM) sample *= 2
            return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (fullColor) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
            })
        }

        /** The largest REST answer [fetchJson] reads (a calendar's events, statistics); past it, null. */
        private const val MAX_JSON_BYTES = 4 shl 20

        private val IMAGE_POOL = Executors.newFixedThreadPool(3) { r -> Thread(r, "vitro-img").apply { isDaemon = true } }

        /** Long-edge cap in px: plenty for a 1440x720 panel, 4x-8x less memory than full-size ARGB_8888. */
        internal const val MAX_IMAGE_DIM = 720
        private val LIVE_PARAM = Regex("[?&]t=")

        /** [fetchImage]'s cacheable loads on their way, by cache generation and cache key. */
        internal val IMAGES_IN_FLIGHT = InFlight<Bitmap>()

        /** [loadSvg]'s loads on their way, by cache generation and address. */
        internal val SVG_IN_FLIGHT = InFlight<dev.glassworks.engine.vitro.cards.MdSvg>()

        /** Drops every cached image: they were fetched with a sign-in (or a Home Assistant) that no longer holds. */
        fun clearImageCache() = VitroImageCache.clear()

        /** Trims or evicts cached images on Android memory pressure ([VitroImageCache.trim], #1549). */
        fun trimImageCache(level: Int) = VitroImageCache.trim(level)

        /**
         * How long an optimistic value HA accepted may stand without HA's state for the entity ([callOptimistic]):
         * long enough for a slow Zigbee, Z-Wave or cloud device to report back. One time for every control; HA's
         * select row waits 2 s, and its other controls keep the value in the control until the state changes.
         */
        const val OPTIMISTIC_SETTLE_MS = 5_000L

        /**
         * The optimistic writes to one entity still waiting for HA, per store ([callOptimistic]); main thread only.
         * Going back takes [EntityStore.delivered], what HA last delivered. [confirmed] is only the fallback for an entity
         * HA never delivered (one only ever put locally): the state seen before the writes, or one seen since that
         * wasn't ours. Never one of our proposals.
         */
        private class PendingWrites(var confirmed: EntityState) {
            /** The newest proposal shown. */
            var latest: EntityState? = null
            var outstanding = 0

            /** The newest write's settle check, while it waits ([OPTIMISTIC_SETTLE_MS]). */
            var settle: Runnable? = null

            /** [now] is what the store holds: anything but our newest proposal came from HA. */
            fun noteDelivered(now: EntityState?) {
                if (now != null && latest != null && now !== latest) confirmed = now
            }
        }

        private val optimisticWrites = java.util.WeakHashMap<EntityStore, HashMap<String, PendingWrites>>()

        /**
         * The panel is about to use [token]. When it belongs to another sign-in than the last one (another account on
         * the same Home Assistant, or the same one signed in again), images fetched with the old one go. A routine
         * refresh of the same sign-in keeps them.
         */
        fun noteToken(token: String) = VitroImageCache.noteToken(tokenSignIn(token))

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
