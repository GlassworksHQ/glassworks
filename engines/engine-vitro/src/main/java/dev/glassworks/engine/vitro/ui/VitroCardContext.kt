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
import dev.glassworks.engine.vitro.navigationPath
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.cards.ToggleCommands
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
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
        fetchHistoryUntil: (entityIds: List<String>, hours: Int, endMs: Long, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit =
            { ids, hours, _, done -> fetchHistory(ids, hours, done) },
        fetchStateHistory: (entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, done: (List<HistoryPoint>) -> Unit) -> Unit =
            { _, _, _, _, _ -> },
        subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit,
        islandServer: VitroIslandServer? = null,
        openIslandPage: ((url: String) -> Page?)? = null,
        subscribeForecast: (entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit) -> () -> Unit = { _, _, _ -> {} },
        haUser: () -> JSONObject = { JSONObject() },
        knownUserId: () -> String? = { null },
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
        svgNeedsFrontend: (url: String, reason: String) -> Unit = { _, _ -> },
        haConnected: () -> Boolean = { true },
        haConnectionEpoch: () -> Long = { 0L },
        watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit = { { } },
        watchConfig: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
        pageStorage: () -> JSONObject? = { null },
        showToast: (HaToast) -> Unit = {},
        navigateReplace: (path: String) -> Unit = navigate,
        replaceMoreInfo: (entityId: String) -> Unit = openMoreInfo,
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
            replaceMoreInfo = replaceMoreInfo,
            fetchHistory = fetchHistory,
            fetchHistoryUntil = fetchHistoryUntil,
            fetchStateHistory = fetchStateHistory,
            subscribeTemplate = subscribeTemplate,
            islandServer = islandServer,
            openIslandPage = openIslandPage,
            subscribeForecast = subscribeForecast,
            haUser = haUser,
            knownUserId = knownUserId,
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
            svgNeedsFrontend = svgNeedsFrontend,
            haConnected = haConnected,
            haConnectionEpoch = haConnectionEpoch,
            watchConnection = watchConnection,
            watchConfig = watchConfig,
            pageStorage = pageStorage,
            showToast = showToast,
            navigateReplace = navigateReplace,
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
    val callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit
        get() = if (scope.lookOnly) { domain, service, data, target -> if (scope.sends(domain, data, target, store)) session.callService(domain, service, data, target) }
        else session.callService

    /**
     * [VitroSession.callServiceThen], whose answer comes on the socket's thread: [done] hears it on the main one, on a
     * later turn. The card may be gone or have asked for something else by then, which is [done]'s to check.
     */
    fun callServiceThen(domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) =
        if (scope.lookOnly && !scope.sends(domain, data, target, store)) { main.post { done(false) }; Unit } else session.callServiceThen(domain, service, data, target) { ok -> main.post { done(ok) } }

    /** [VitroSession.callServiceWithOutcome] the same way. */
    internal fun callServiceWithOutcome(domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (ServiceCallOutcome) -> Unit) =
        if (scope.lookOnly && !scope.sends(domain, data, target, store)) { main.post { done(ServiceCallOutcome.REFUSED) }; Unit } else session.callServiceWithOutcome(domain, service, data, target) { outcome -> main.post { done(outcome) } }

    /** Answers on the socket's thread, where a large answer is read: a card posts to [main] before it touches a view. */
    val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit get() = session.callWs
    val connection: () -> Any? get() = session.connection
    val navigate: (path: String) -> Unit get() = if (scope.lookOnly) scope.wakes else scope.telling(CardScope.Opens.ADDRESS, session.navigate)
    val openMoreInfo: (entityId: String) -> Unit get() = if (scope.lookOnly) scope.wakes else scope.telling(CardScope.Opens.MORE_INFO, session.openMoreInfo)
    val replaceMoreInfo: (entityId: String) -> Unit get() = if (scope.lookOnly) scope.wakes else scope.telling(CardScope.Opens.MORE_INFO, session.replaceMoreInfo)
    val fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit get() = session.fetchHistory
    val fetchHistoryUntil: (entityIds: List<String>, hours: Int, endMs: Long, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit get() = session.fetchHistoryUntil
    val fetchStateHistory: (entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, done: (List<HistoryPoint>) -> Unit) -> Unit get() = session.fetchStateHistory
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
    val navigateReplace: (path: String) -> Unit get() = if (scope.lookOnly) scope.wakes else scope.telling(CardScope.Opens.ADDRESS, session.navigateReplace)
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

    /** This context for a dialog the card opens: in the page's theme ([CardScope.forDialog]). */
    internal fun forDialog(): VitroCardContext {
        val dialog = scope.forDialog()
        return if (dialog === scope) this else VitroCardContext(session, dialog)
    }

    /** [sp] scaled by the theme's text size ([ResolvedTheme.fontScale]); pass the result to `setTextSize(SP, …)`. */
    fun scaledSp(sp: Float): Float = sp * theme.fontScale

    /**
     * Dispatches a standard HA Lovelace `tap_action` / `hold_action` / `double_tap_action`. When the action carries
     * a `confirmation` the signed-in user isn't exempt from, HA's confirmation dialog asks first
     * ([dev.glassworks.engine.vitro.cards.HaConfirmDialog]) and the action only runs on its OK.
     */
    fun performAction(action: ActionConfig, defaultEntityId: String?) = guarded {
        val asks = action.action != "none" && asks(action.confirmation)
        if (!scope.lookOnly || scope.taps != null && !asks && action.action != "assist") performActionNow(action, defaultEntityId)
        else if (asks || action.action == "assist") scope.taps?.wake()
    }

    /**
     * Runs an action. A tap and a dialog's button run in their own messages, outside the card's guards: a throw here is
     * logged, and the action does nothing.
     */
    fun guarded(run: () -> Unit) {
        try {
            run()
        } catch (e: Exception) {
            VitroFailures.report("action", null, e)
        }
    }

    /** Whether [confirmation] asks the signed-in user. HA reads who that is at each press. */
    fun asks(confirmation: ActionConfirmation?): Boolean = confirmation != null && !confirmation.exempts(session.knownUserId())

    private fun performActionNow(action: ActionConfig, defaultEntityId: String?) {
        val prompt = action.confirmation
        // HA's handleAction: `exemptions` lists the users it never asks (`e.user === hass.user?.id`).
        if (prompt != null && action.action != "none" && asks(prompt)) {
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.ask(this, action, prompt) { guarded { runAction(action, defaultEntityId) } }
        } else runAction(action, defaultEntityId)
    }

    private fun runAction(action: ActionConfig, defaultEntityId: String?) {
        if (HomeDashboardStrategy.requiresAreaAdmin(action, pageUrl()) && !session.haUser().optBoolean("is_admin")) return
        // HA's handleAction tells in a toast when an action has nothing to act on.
        fun missing(key: String) = showToast(HaToast(HaText.ui(key)))
        when (action.action) {
            "none" -> Unit
            "toggle" -> defaultEntityId?.let(::toggleEntity) ?: missing("ui.panel.lovelace.cards.actions.no_entity_toggle")
            "assist" -> { scope.beside?.opens?.invoke(CardScope.Opens.ASSIST); session.openAssist(action.startListening, action.pipelineId) }
            // HA's handleAction: the action's own `entity`, else the card's.
            "more-info" -> (action.entity ?: defaultEntityId)?.let(openMoreInfo) ?: missing("ui.panel.lovelace.cards.actions.no_entity_more_info")
            "navigate" -> action.navigationPath?.let { navigationPath(it, pageUrl()) }
                ?.let(if (action.replace) navigateReplace else navigate)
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
            // The Home panel's own events go to HA's frontend (#1728); any other `fire-dom-event` has no listener here.
            "fire-dom-event" -> HomeDashboardStrategy.eventPath(action.homePanelEvent, pageUrl())?.let(navigate)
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
     * an older one's wait. With no [next] (nothing to show) it only calls. [answered] hears whether HA took the call,
     * after a refused write went back. Main thread only.
     */
    fun callOptimistic(
        next: EntityState?, domain: String, service: String, data: JSONObject?, target: JSONObject? = null, answered: (Boolean) -> Unit = {},
    ) {
        if (next == null) {
            callServiceThen(domain, service, data, target, answered)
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
            val p = pending ?: return@callServiceThen answered(ok)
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
            answered(ok)
        }
    }

    /**
     * [entityId]'s state with [state] (when given) and [attributes] laid over its own: what a control shows through
     * [callOptimistic] while HA hasn't answered. Null for an entity the store doesn't have, so the write only calls.
     */
    fun proposed(entityId: String, state: String? = null, vararg attributes: Pair<String, Any?>): EntityState? =
        store[entityId]?.let { it.copy(state = state ?: it.state, attributes = it.attributes + attributes) }

    /** HA's `toggle` for one entity: the domain's command for the other state, with an optimistic flip for plain on/off ones. */
    fun toggleEntity(entityId: String) {
        val domain = entityId.substringBefore('.')
        val cur = store[entityId]
        // HA reads the entity's state before anything else: one that isn't there is left alone, not closed or locked.
        if (cur == null && (domain in OPENING_DOMAINS || domain == "lock" || store.isMissing(entityId))) return
        // toggle-entity.ts: a state in STATES_OFF is turned on, any other off, an unknown one too, each with the domain's own
        // command (getToggleAction; a group's is `homeassistant`'s). A `<domain>.toggle` leaves it to HA core, which turns an
        // unknown light on. Only for an entity the page hasn't heard of yet is that all there is.
        val turnOn = cur?.state in ToggleCommands.STATES_OFF
        val service = if (cur == null && domain in TOGGLE_DOMAINS) "toggle" else ToggleCommands.toggleAction(domain, turnOn)
        val targetDomain = if (domain == "group") "homeassistant" else domain
        // Optimistic local state flip for instant native responsiveness (undone if HA turns the call down).
        val flipped = cur?.takeIf { domain != "script" && it.state in setOf("on", "off") }?.copy(state = if (turnOn) "on" else "off")
        callOptimistic(flipped, targetDomain, service, JSONObject().put("entity_id", entityId))
    }

    /**
     * Loads an HA-hosted image asynchronously on a shared daemon pool and delivers on the main thread.
     * Images are downsampled to at most [MAX_IMAGE_DIM] px on the long edge and decoded as RGB_565, and kept
     * in a shared 12 MB LRU cache. URLs carrying a `t=` query parameter (live camera polls) are never cached.
     * A [public] image (one of HA's static assets) goes without the panel's token. A [fullColor] one is decoded as
     * ARGB_8888 instead: RGB_565 keeps 5 or 6 bits a channel, which bands a smooth gradient (an album cover's sky
     * the media control card scales up and draws big) into steps a browser's picture doesn't have. [maxDim]: another cap on
     * the long edge, for a picture drawn larger than half of [MAX_IMAGE_DIM]. [box]: what the card shows it in, to read it as sharp
     * as it's drawn; whoever holds such a picture counts it ([BigPictures]).
     *
     * With an [owner], the picture is fetched once the view shows, and again when Home Assistant is back if nothing answered
     * ([PictureAsk]): [done] then runs a second time, with the picture. A card checks there that it still wants this one.
     * [refused] runs before it when there's no such picture ([LoadedPicture.refused]).
     */
    fun loadImage(
        rawUrl: String, owner: View? = null, public: Boolean = false, fullColor: Boolean = false, maxDim: Int = MAX_IMAGE_DIM,
        box: PictureBox? = null, refused: () -> Unit = {}, choose: ((Int, Int) -> Boolean)? = null, done: (Bitmap?) -> Unit,
    ) {
        val fetch = { got: (LoadedPicture) -> Unit -> fetchImage(rawUrl, public, fullColor, got, maxDim = maxDim, box = box, choose = choose) }
        if (owner == null) fetch { if (it.refused) refused(); done(it.bitmap) } else PictureAsk(rawUrl, owner, session.picturesAgain, main, fetch, done, box, refused).start()
    }

    /** Runs [action] at the first frame that shows [view], or [dropped] when it leaves the page before that. */
    internal fun awaitShown(view: View, dropped: (() -> Unit)?, action: () -> Unit) {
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
            override fun onViewDetachedFromWindow(v: View) { preDraw.stop(); dropped?.invoke() }
        }
        observer.addOnPreDrawListener(preDraw)
        view.addOnAttachStateChangeListener(detach)
    }

    /** A camera still owns its request and decoded bitmap, even when another card asks for the same URL. */
    internal fun loadSnapshot(rawUrl: String, request: SnapshotFetch, maxDim: Int = MAX_IMAGE_DIM, done: (Bitmap?) -> Unit) =
        fetchImage(rawUrl, public = false, fullColor = false, done = { done(it.bitmap) }, snapshot = request, maxDim = maxDim)

    private fun fetchImage(
        rawUrl: String, public: Boolean, fullColor: Boolean, done: (LoadedPicture) -> Unit, snapshot: SnapshotFetch? = null, maxDim: Int = MAX_IMAGE_DIM,
        box: PictureBox? = null, choose: ((Int, Int) -> Boolean)? = null, shared: ByteArray? = null,
    ) {
        // A `data:` picture with whitespace around it is one too: the browser trims `src` first (#1826).
        val trimmed = rawUrl.trim { it <= ' ' }
        if (MediaSourceResolver.isMediaSource(trimmed)) return MediaSourceResolver.loadCached(
            this, trimmed, maxDim, fullColor = fullColor || box?.small == true, snapshot = snapshot, box = box, done = done,
        )
        if (dev.glassworks.engine.vitro.compat.DataImages.isDataUri(trimmed)) return fetchDataImage(trimmed, fullColor, maxDim, box, done = done)
        // What the browser loads no picture from (another scheme, an empty src) is none, never a path on HA.
        val fullUrl = absoluteUrl(rawUrl) ?: run { main.post { done(LoadedPicture(null, refused = true)) }; return }
        // An SVG this session found Vitro doesn't draw (#1804), by its full URL whatever spelling named it: its view is
        // going to HA's frontend, nothing to fetch.
        if (SvgFallback.reason(fullUrl) != null) {
            main.post { done(LoadedPicture(null)) }
            return
        }
        val cacheable = snapshot == null && !LIVE_PARAM.containsMatchIn(fullUrl)
        // Public and signed-in fetches never share a response. Learn the source shape once per access mode.
        val accessKey = VitroImageCache.accessKey(fullUrl, public)
        val shape = if (box != null && cacheable) ShapeFirst(this, accessKey, accessKey, fullUrl) else null
        if (shape?.waits(again = { fetchImage(rawUrl, public, fullColor, done, maxDim = maxDim, box = box, choose = choose, shared = it) }, none = done, full = fullColor) == true) return
        val known = if (choose != null) VitroImageCache.dimensions(accessKey) else null
        val full = known?.let { choose!!(it.first, it.second) } ?: fullColor
        val card = if (shape != null && box?.small == false) CardRead(full, choose.takeIf { known == null }) else null
        fun depth(color: Boolean) = if (color || box?.small == true) "$accessKey#argb8888" else accessKey
        val depthKey = depth(full)
        val cacheKey = depthKey + VitroImageCache.sizeKey(accessKey, maxDim) + VitroImageCache.boxKey(accessKey, box, fullColor = full)
        val load = ImageLoads.start("image", fullUrl)
        // The cache generation this load started under: a clear while it was in flight (another sign-in) keeps its
        // image out of the cache and off the card; a critical memory trim keeps it out of the cache while delivering.
        val generation = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        val deliver: (LoadedPicture?) -> Unit = { got ->
            main.post {
                try {
                    // Share even a fast 404 with other sizes until delivery. It leaves no cached bitmap.
                    shape?.over(got ?: LoadedPicture(null))
                    if (got != null && generation == VitroImageCache.generation) done(got) else {
                        if (snapshot != null) got?.bitmap?.recycle()
                        done(LoadedPicture(null))
                    }
                } finally {
                    ImageLoads.end(load)
                }
            }
        }
        // A picture already on its way (ten cards with the same avatar on a cold view) isn't fetched or decoded again:
        // this load waits for that one, and each caller still gets its own delivery. A live picture is always fetched.
        val key = InFlight.Key(generation, cacheKey)
        if (cacheable) {
            val hit = synchronized(IMAGES_IN_FLIGHT) {
                VitroImageCache.forRequest(cacheKey, depthKey, accessKey, box) ?: run {
                    if (!IMAGES_IN_FLIGHT.join(key, deliver)) return
                    null
                }
            }
            if (hit != null) {
                deliver(LoadedPicture(hit))
                return
            }
        }
        var answered = true
        val finish = { got: Bitmap?, refused: Boolean ->
            val color = card?.full ?: full
            val end = LoadedPicture(got, answered, refused, card?.bytes, color.takeIf { got == null && card?.received == true })
            if (cacheable) {
                // The cache is filled under the same lock a new request checks it under: none starts a second fetch
                // between the two. Each waiter (the first one too) gets the result; a failure gives them all null.
                val waiters = synchronized(IMAGES_IN_FLIGHT) {
                    if (got != null && generation == VitroImageCache.generation) {
                        VitroImageCache.putBitmap(depth(color) + VitroImageCache.sizeKey(accessKey, maxDim, got) + VitroImageCache.boxKey(accessKey, box, got, fullColor = color), got, generation, trimEpoch)
                        card?.bytes?.let { VitroImageCache.keepEncoded(accessKey, it, card.expires, generation, trimEpoch) }
                    }
                    IMAGES_IN_FLIGHT.finish(key)
                }
                waiters.forEach { it(end) }
            } else {
                deliver(end)
            }
        }
        // [deadline]: set when the spool first turns it away, and kept across its turns ([ImageBody.whenSpoolFree]).
        fun fetch(deadline: Long?) {
            var bmp: Bitmap? = null
            var svg: (() -> Bitmap?)? = null
            var requeued = false
            try {
                val bytes = shared ?: if (card != null) VitroImageCache.encoded(accessKey) else null
                bmp = if (bytes != null) ImageBody.decodeBytes(bytes, full, maxDim = maxDim, box = box, card = card)
                else fetchBitmap(fullUrl, public, full, snapshot, maxDim, noAnswer = { answered = false }, box = box, card = card) { svg = it }
            } catch (_: ImageBody.SpoolBusy) {
                // Another picture past the cap is spooling: this one gives its thread back and asks again in its turn,
                // its waiters waiting on for that load, or gives up at its deadline (#1826).
                requeued = true
                val until = deadline ?: (System.nanoTime() + ImageBody.SPOOL_WAIT_MS * 1_000_000L)
                ImageBody.whenSpoolFree(until, giveUp = { finish(null, false) }, snapshot = snapshot) { fetch(until) }
            } finally {
                // A waiter's turn ends with its retry, whatever came of it: the next one's starts.
                if (deadline != null) ImageBody.endTurn()
                // An SVG is drawn on its own thread (#1811): this pool's threads go on fetching bitmaps meanwhile.
                val draw = svg
                when {
                    requeued -> Unit
                    bmp == null && draw != null -> SvgPicture.draw(fullUrl, draw, { finish(it, false) }) { url, why -> main.post { session.svgNeedsFrontend(url, why) } }
                    else -> finish(bmp, bmp == null && answered && SvgFallback.reason(fullUrl) == null)
                }
            }
        }
        if (snapshot == null) ImagePool.forBox(box?.takeUnless { it.small }).execute { fetch(null) }
        else snapshot.enqueue(onDrop = { finish(null, false) }) { fetch(null) }
    }

    /**
     * Loads an SVG image (weather-card's icons, from its `icons:` folder or its CDN, as the browser would) and parses it
     * with [dev.glassworks.engine.vitro.cards.MdSvg]'s subset, delivering on the main thread: null when it can't be
     * fetched, is over 512 KB or isn't an SVG Vitro reads. Parsed images are kept, so a dashboard reads each once.
     * Only Home Assistant's own origin gets the panel's token.
     */
    fun loadSvg(rawUrl: String, done: (dev.glassworks.engine.vitro.cards.MdSvg?) -> Unit) {
        val fullUrl = absoluteUrl(rawUrl) ?: run { main.post { done(null) }; return }
        // A clear while it's in flight (another sign-in) keeps its image out of the cache and off the card.
        val generation = VitroImageCache.generation
        val trimEpoch = VitroImageCache.trimEpoch
        // Counted in only on a cache miss, below: only then does [deliver] run.
        var load: ImageLoads.Load? = null
        val deliver: (dev.glassworks.engine.vitro.cards.MdSvg?) -> Unit = { svg ->
            main.post { try { done(svg?.takeIf { generation == VitroImageCache.generation }) } finally { load?.let(ImageLoads::end) } }
        }
        // The same icon on its way for another forecast day waits for that request, as [fetchImage]'s pictures do.
        val key = InFlight.Key(generation, fullUrl)
        val hit = synchronized(SVG_IN_FLIGHT) {
            VitroImageCache.getSvg(fullUrl) ?: run {
                load = ImageLoads.start("svg", fullUrl)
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
            val conn = session.http.open(fullUrl, withToken = true) ?: return@runCatching null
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
        val load = ImageLoads.start("embedded", dataUri)
        IMAGE_POOL.execute {
            val out = runCatching { decodeEmbeddedRaster(dataUri) }.getOrNull()
            main.post { try { done(out) } finally { ImageLoads.end(load) } }
        }
    }

    /**
     * `GET`s an HA REST path (e.g. `/api/calendars/calendar.home?start=…&end=…`) with the panel's bearer token on
     * the shared daemon pool and delivers the parsed [JSONObject] / [JSONArray] on the main thread, or null on any
     * failure (network, non-2xx, bad JSON).
     */
    fun fetchJson(path: String, done: (Any?) -> Unit) {
        val fullUrl = absoluteUrl(path) ?: run { main.post { done(null) }; return }
        IMAGE_POOL.execute {
            val parsed = runCatching {
                val conn = session.http.open(fullUrl, withToken = true) { setRequestProperty("Accept", "application/json") }
                    ?: return@runCatching null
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

    /** [rawUrl] as the browser resolves it on HA's page ([ImageBody.resolve]); null for none it would load. */
    internal fun absoluteUrl(rawUrl: String): String? = ImageBody.resolve(rawUrl, haBase)

    companion object {
        /**
         * [loadImage] calls whose bitmap hasn't reached its card yet. A testability hook: the parity harness waits
         * for zero before it draws (#793), so a late image can't leave a card half drawn. Counted in and out by
         * [ImageLoads], which names each load counted.
         */
        internal val pendingImageLoads = java.util.concurrent.atomic.AtomicInteger()

        /** The domains whose toggle opens and closes. */
        private val OPENING_DOMAINS = setOf("cover", "valve")

        /**
         * The domains whose own `toggle` service [toggleEntity] calls for an entity the page hasn't heard of yet. Whether a
         * tap toggles by default is HA's [ActionConfig.DOMAINS_TOGGLE].
         */
        val TOGGLE_DOMAINS = setOf(
            "light", "switch", "fan", "input_boolean", "cover", "lock",
            "automation", "script", "humidifier", "siren", "valve",
        )

        /** The largest SVG [loadSvg] reads. */
        private const val MAX_SVG_BYTES = 512 shl 10

        /** The largest REST answer [fetchJson] reads (a calendar's events, statistics); past it, null. */
        private const val MAX_JSON_BYTES = 4 shl 20

        private val IMAGE_POOL = ImagePool.executor

        /** Long-edge cap in px: plenty for a 1440x720 panel, 4x-8x less memory than full-size ARGB_8888. */
        internal const val MAX_IMAGE_DIM = 720
        private val LIVE_PARAM = Regex("[?&]t=")
        internal fun isLive(url: String) = LIVE_PARAM.containsMatchIn(url)

        /** [fetchImage]'s cacheable loads on their way, by cache generation and cache key. */
        internal val IMAGES_IN_FLIGHT = InFlight<LoadedPicture>()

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

        /** Each store's entities with writes on their way ([PendingWrites]), by entity id; main thread only. */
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
            val turn = if (bounds.outMimeType == "image/jpeg") PhotoTurn.of(bytes) else PhotoTurn.NONE
            val shown = turn.apply(bmp)
            return if (turn.swappedSides(bmp, shown)) Embedded(shown, h, w) else Embedded(shown, w, h)
        }

        internal fun decodeDownsampled(bytes: ByteArray, fullColor: Boolean = false): Bitmap? = ImageBody.decodeBytes(bytes, fullColor)
    }
}
