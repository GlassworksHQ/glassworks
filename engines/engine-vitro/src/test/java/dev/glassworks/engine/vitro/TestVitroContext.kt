/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject

/*
 * The contexts tests build cards in: a page's session ([testSession]), a card's context on it ([testContext]), and a
 * test's VitroView on one ([useTestSession]). Each takes named arguments with a test's defaults (no Home Assistant
 * answers: no token, no history, no template), so a test names only what it's about.
 *
 *     val ctx = testContext(activity, store)                                           // a card's context
 *     val ctx = testContext(activity, store, session = testSession(store, haUser = { admin }))  // a hook of its own
 *     vv.useTestSession(accessToken = { FakeHaServer.TOKEN })      // the view's builds, More Info, the backdrop
 *     val inGrid = ctx.withCardLayout("grid")                      // one card's scope; the session is shared
 */

/** HA's default theme ([ThemeResolver.resolve]) in [dark] mode, or [catalog]'s theme [name]. */
fun testTheme(dark: Boolean = true, catalog: ThemeCatalog = ThemeCatalog(), name: String? = null): ResolvedTheme =
    ThemeResolver.resolve(catalog, dark, name)

/**
 * A page's [VitroSession] for a test: every hook [VitroSession] has, with a test's defaults (each one documented there).
 * What differs from [VitroSession]'s own: no token ([accessToken]), services that do nothing ([callService]) and that HA
 * accepts ([callServiceThen] reports true), history that never answers ([fetchHistory]), templates that never render
 * ([subscribeTemplate]), and nowhere to go ([navigate], [openMoreInfo]).
 */
fun testSession(
    store: EntityStore = EntityStore(),
    haBase: String = FakeHaServer.BASE,
    accessToken: () -> String? = { null },
    haConfig: () -> JSONObject = { JSONObject() },
    haUser: () -> JSONObject = { JSONObject() },
    callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit = { _, _, _, _ -> },
    callServiceThen: (domain: String, service: String, data: JSONObject?, target: JSONObject?, done: (Boolean) -> Unit) -> Unit =
        { domain, service, data, target, done -> callService(domain, service, data, target); done(true) },
    callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    connection: () -> Any? = { null },
    navigate: (path: String) -> Unit = {},
    openMoreInfo: (entityId: String) -> Unit = {},
    fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit = { _, _, _ -> },
    fetchHistoryUntil: (entityIds: List<String>, hours: Int, endMs: Long, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit =
        { ids, hours, _, done -> fetchHistory(ids, hours, done) },
    fetchStateHistory: (entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, done: (List<HistoryPoint>) -> Unit) -> Unit = { _, _, _, _, _ -> },
    subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit = { _, _ -> {} },
    subscribeTemplateWithError: (
        template: String,
        onRendered: (String) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit = { template, onRendered, _ -> subscribeTemplate(template, onRendered) },
    islandServer: VitroIslandServer? = null,
    openIslandPage: ((url: String) -> Page?)? = null,
    cameraPlayers: CameraPlayers? = null,
    subscribeForecast: (entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit) -> () -> Unit = { _, _, _ -> {} },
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
    watchPage: (onChange: () -> Unit) -> () -> Unit = { { } },
    cardModPanel: (view: ViewBuildTag) -> JSONObject = { JSONObject() },
    watchEntity: (entityId: String) -> Unit = {},
    followWhile: (entityIds: Set<String>) -> () -> Unit = { ids -> ids.forEach(watchEntity); { } },
    watchAllEntities: (view: ViewBuildTag) -> Unit = {},
    watchRegistries: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
    watchToken: (onChange: () -> Unit) -> () -> Unit = { { } },
    touch: Boolean = true,
    needsFrontend: (view: ViewBuildTag, card: CardConfig, tags: List<String>, owners: List<String>) -> Unit = { _, _, _, _ -> },
    islandCardSize: (view: ViewBuildTag, card: CardConfig, size: Double) -> Unit = { _, card, size ->
        dev.glassworks.engine.vitro.compat.IslandCardSizes.record(card.raw, size)
    },
    islandFailed: (view: ViewBuildTag, card: CardConfig, reason: String) -> Unit = { _, _, _ -> },
    matchedNeedFrontend: (card: CardConfig, reason: String) -> Unit = { _, _ -> },
    haConnected: () -> Boolean = { true },
    haConnectionEpoch: () -> Long = { 0L },
    watchConnection: (onChange: (connected: Boolean) -> Unit) -> () -> Unit = { { } },
    watchConfig: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
    pageStorage: () -> JSONObject? = { null },
    showToast: (HaToast) -> Unit = {},
    navigateReplace: (path: String) -> Unit = navigate,
    callServiceWithError: ((String, String, JSONObject?, JSONObject?, (ServiceCallOutcome, JSONObject?) -> Unit) -> Unit)? = null,
    callServiceWithOutcome: (String, String, JSONObject?, JSONObject?, Any?, (ServiceCallOutcome) -> Unit) -> Unit =
        { domain, service, data, target, _, done ->
            callServiceThen(domain, service, data, target) { ok -> done(if (ok) ServiceCallOutcome.ACCEPTED else ServiceCallOutcome.REFUSED) }
        },
): VitroSession = VitroSession(
    haBase = haBase,
    store = store,
    accessToken = accessToken,
    haConfig = haConfig,
    callService = callService,
    callServiceThen = callServiceThen,
    callServiceWithOutcome = callServiceWithOutcome,
    callWs = callWs,
    connection = connection,
    navigate = navigate,
    openMoreInfo = openMoreInfo,
    fetchHistory = fetchHistory,
    fetchHistoryUntil = fetchHistoryUntil,
    fetchStateHistory = fetchStateHistory,
    subscribeTemplate = subscribeTemplate,
    subscribeTemplateWithError = subscribeTemplateWithError,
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
    watchPage = watchPage,
    cardModPanel = cardModPanel,
    watchEntity = watchEntity,
    followWhile = followWhile,
    watchAllEntities = watchAllEntities,
    watchRegistries = watchRegistries,
    watchToken = watchToken,
    touch = touch,
    needsFrontend = needsFrontend,
    islandCardSize = islandCardSize,
    islandFailed = islandFailed,
    matchedNeedFrontend = matchedNeedFrontend,
    haConnected = haConnected,
    haConnectionEpoch = haConnectionEpoch,
    watchConnection = watchConnection,
    watchConfig = watchConfig,
    pageStorage = pageStorage,
    showToast = showToast,
    navigateReplace = navigateReplace,
    callServiceWithError = callServiceWithError ?: { domain, service, data, target, done ->
        callServiceThen(domain, service, data, target) { ok -> done(if (ok) ServiceCallOutcome.ACCEPTED else ServiceCallOutcome.REFUSED, null) }
    },
)

/**
 * A card's context for a test, on [session] (by default a [testSession] on [store]; [store] makes only that default,
 * so a test that passes a session builds it on its store): built on [context] in [theme], for view [viewIndex] (0; -1
 * for none, as More Info's) of type [viewType], with the dashboard's [resources], and what enclosing cards would hand
 * down ([cardVars], [cardLayout]). A hook a test listens on is the session's:
 * `testContext(activity, session = testSession(store, callService = …))`.
 */
fun testContext(
    context: Context,
    store: EntityStore = EntityStore(),
    theme: ResolvedTheme = testTheme(),
    resources: List<LovelaceResource> = emptyList(),
    cardVars: Map<String, String> = emptyMap(),
    cardLayout: String? = null,
    viewType: String? = null,
    viewIndex: Int = 0,
    session: VitroSession = testSession(store = store),
): VitroCardContext = VitroCardContext(
    session,
    CardScope(context, theme, ViewBuildTag(resources, viewIndex), cardVars = cardVars, cardLayout = cardLayout, viewType = viewType),
)

/**
 * This view's builds (its views, More Info, the backdrop) on a [testSession] over the view's own store, as the engine
 * sets [VitroView.session] on a page. The arguments are the ones tests set most; for any other hook, pass a whole
 * session ([useTestSession] with one). Returns the session.
 */
fun VitroView.useTestSession(
    haBase: String = FakeHaServer.BASE,
    accessToken: () -> String? = { null },
    haConfig: () -> JSONObject = { JSONObject() },
    haUser: () -> JSONObject = { JSONObject() },
    callService: (domain: String, service: String, data: JSONObject?, target: JSONObject?) -> Unit = { _, _, _, _ -> },
    callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    navigate: (path: String) -> Unit = {},
    openMoreInfo: (entityId: String) -> Unit = {},
    fetchHistory: (entityIds: List<String>, hours: Int, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit = { _, _, _ -> },
    fetchHistoryUntil: (entityIds: List<String>, hours: Int, endMs: Long, done: (Map<String, List<HistoryPoint>>) -> Unit) -> Unit =
        { ids, hours, _, done -> fetchHistory(ids, hours, done) },
    fetchStateHistory: (entityId: String, hours: Int, endMs: Long?, value: (String) -> Double?, done: (List<HistoryPoint>) -> Unit) -> Unit = { _, _, _, _, _ -> },
    subscribeTemplate: (template: String, onRendered: (String) -> Unit) -> () -> Unit = { _, _ -> {} },
    subscribeTemplateWithError: (
        template: String,
        onRendered: (String) -> Unit,
        onError: (JSONObject?) -> Unit,
    ) -> () -> Unit = { template, onRendered, _ -> subscribeTemplate(template, onRendered) },
    now: () -> Long = VitroClock::now,
    islandServer: VitroIslandServer? = null,
    openIslandPage: ((url: String) -> Page?)? = null,
    cameraPlayers: CameraPlayers? = null,
): VitroSession = useTestSession(
    testSession(
        store = store,
        haBase = haBase,
        accessToken = accessToken,
        haConfig = haConfig,
        haUser = haUser,
        callService = callService,
        callWs = callWs,
        navigate = navigate,
        openMoreInfo = openMoreInfo,
        fetchHistory = fetchHistory,
        fetchHistoryUntil = fetchHistoryUntil,
        fetchStateHistory = fetchStateHistory,
        subscribeTemplate = subscribeTemplate,
    subscribeTemplateWithError = subscribeTemplateWithError,
        now = now,
        islandServer = islandServer,
        openIslandPage = openIslandPage,
        cameraPlayers = cameraPlayers,
    ),
)

/** This view's builds on [session], which must be over the view's own store (`testSession(store = vv.store, …)`). */
fun VitroView.useTestSession(session: VitroSession): VitroSession {
    require(session.store === store) { "useTestSession: the session's store must be the view's (testSession(store = vv.store, …))" }
    this.session = session
    return session
}

/** This context in [theme] (a card's own `theme:`): the same session and view build. */
fun VitroCardContext.withTheme(theme: ResolvedTheme): VitroCardContext = VitroCardContext(session, scope.withTheme(theme))

/** This context with the custom properties [cardVars] in force (what enclosing cards' card-mod set). */
fun VitroCardContext.withCardVars(cardVars: Map<String, String>): VitroCardContext = VitroCardContext(session, scope.copy(cardVars = cardVars))

/** This context for a card at HA's `layout` [cardLayout] (`"grid"`: straight in a sections grid). */
fun VitroCardContext.withCardLayout(cardLayout: String?): VitroCardContext = VitroCardContext(session, scope.copy(cardLayout = cardLayout))

/** This context in a view of type [viewType] (`sections`, `panel`, …). */
fun VitroCardContext.withViewType(viewType: String?): VitroCardContext = VitroCardContext(session, scope.copy(viewType = viewType))
