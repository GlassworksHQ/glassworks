/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.cards.WebIslandPage.islandUser
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ConfigEntities
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The island's half that speaks the bridge's protocol with its page ([WebIslandCardView] is the view on top of it): the
 * states it seeds and patches, the entities and registries it watches, the page's `hass.connection` subscriptions, its
 * sign-in, and the services, actions and navigation the page asks for. The bridge owns this state; the view reaches
 * what it needs of it (`protected`) as it did when both were one class, under [seedLock] where it says so.
 */
abstract class WebIslandBridge internal constructor(
    ctx: VitroCardContext,
    /** The card the island draws: its config, card_mod included, is what the island page receives. */
    internal val config: CardConfig,
    /**
     * The entities the page read at runtime under the card before this one, which handed it its page
     * ([WebIslandCardView.Island.watchedEntities]): seeded and followed from the start, so the page keeps them.
     */
    carriedEntities: Set<String> = emptySet(),
) : CardSurface(ctx) {
    /**
     * The entities the page holds and hears of: the card's own ([initialEntities]) and those it read at runtime
     * (`watch`). Read per changed entity on HA's event thread ([patchFor]): a hash set, never a scan.
     */
    private val watchedEntities: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** The senders of the bridge sockets open for this island (a replacement can connect before the old one closes). */
    protected val senders = CopyOnWriteArraySet<(JSONObject) -> Unit>()

    /**
     * Orders a connection's snapshot before any patch for it. Declared before `init`: the bridge may connect while
     * the constructor still runs (init registers the slot and loads the page).
     */
    protected val seedLock = Any()

    /**
     * Each open bridge's subscriptions, by the page's id for them, and what each bridge was told of the connection
     * last (`conn`). Under [seedLock]. Declared before `init` too: a page handed over runs already, and its bridge can
     * speak as soon as the slot answers to this card.
     */
    protected val pageSubs = HashMap<(JSONObject) -> Unit, HashMap<Int, PageSub>>()
    protected val sentConnected = HashMap<(JSONObject) -> Unit, Boolean>()

    /**
     * Sockets seeded before HA had answered for this card's entities: they're seeded again once it has. Under
     * [seedLock], and declared before `init` for the same reason as [pageSubs].
     */
    protected val incompleteSeeds = LinkedHashSet<(JSONObject) -> Unit>()

    /**
     * Sockets whose last snapshot held the whole store (the card follows or walks every entity): a `watchAll` from
     * them changes nothing. Under [seedLock]. Declared before `init`, whose [carryWatched] reads it.
     */
    private val fullSeeds = HashSet<(JSONObject) -> Unit>()

    /**
     * Per open socket: the last resolved icon ([islandIcon], or null) sent for each entity that socket holds.
     * Diffed on [dev.glassworks.engine.vitro.data.EntityStore.DISPLAY_KEY] ([sendChangedIcons]) so a registry burst
     * only sends entities whose icon actually changed, instead of serializing the whole store (#1719). Under [seedLock].
     */
    private val sentIcons = HashMap<(JSONObject) -> Unit, HashMap<String, String?>>()

    /**
     * Sockets whose page announced `caps.icons` (`{type: "caps", icons: true}`): they understand the compact
     * `{type: "icons", icons: {...}}` patch without `states`. Older pages get a minimal `patch` instead. Under [seedLock].
     */
    private val iconsCapable = HashSet<(JSONObject) -> Unit>()

    /** The connection watcher's handle: on for as long as the island is this card's, a move in the layout included. */
    @Volatile protected var connectionWatch: (() -> Unit)? = null

    /** The config watcher's handle ([VitroCardContext.watchConfig]), with the same lifetime. */
    @Volatile protected var configWatch: (() -> Unit)? = null

    /** Under [seedLock]: sockets seeded with no config before [configWatch] was on, and whether it has sent one since. */
    protected val seededWithoutConfig = HashSet<(JSONObject) -> Unit>()
    protected var configSent = false

    /**
     * Whether the card picks its entities at runtime (`auto-entities` filters, a card that names none up front): such
     * a card is seeded with and follows every entity in the store, not only the ones it read. A template that names
     * entities inside its text names them as the card's own ([ConfigEntities.templateEntities]).
     */
    internal val followsAllEntities: Boolean by lazy {
        config.raw.has("filter") || referencedEntities().isEmpty()
    }

    /** The card walked `hass.states` (`watchAll`): it follows every entity from then on, as [followsAllEntities]. */
    @Volatile protected var walksAllStates = false

    /** The page said once that the card needs HA's frontend (`needsFrontend`): later reports change nothing. */
    @Volatile private var needsFrontendSent = false

    /**
     * The page left this card (its island was handed to the next build of the card, or closed): what the page says
     * about its card no longer reaches the view from here. The page says it again to the card that took it. Main
     * thread. The page's actions (a tap's action, More Info, a navigation) still run: they're the user's.
     */
    protected open val pageLeft: Boolean get() = false

    /** The card read `hass.entities`, `devices`, `areas` or `floors`: the shared registry feed, until detached. */
    protected val registriesAsked = java.util.concurrent.atomic.AtomicBoolean(false)
    private val registriesRelease = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)
    @Volatile protected var detached = false

    /** The last registries the feed gave (under [seedLock]): a socket that connects later gets them after its snapshot. */
    protected var registries: JSONObject? = null

    /**
     * The icon HA's `ha-state-icon` draws for [state] with no icon of its own set: the registry's, the integration's
     * or device class's icon for this state, else the domain's ([MdiIcons.resolveIconName], HA's icon data as Vitro's
     * own cards draw it). The island's stand-in `ha-state-icon` reads it from the `icons` beside each state; null
     * when the state names its own `icon` attribute, which the stand-in reads first.
     */
    private fun islandIcon(state: dev.glassworks.engine.vitro.data.EntityState): String? =
        if (state.attributes["icon"] != null) null else dev.glassworks.engine.vitro.ui.MdiIcons.resolveIconName(null, state)

    /** The entities [config] names, worked out once: the config never changes for the bridge's life. */
    private val configEntities: Set<String> by lazy {
        CardRouter.referencedEntities(ViewConfig(0, "", null, null, "panel", null, null, 1, emptyList(), listOf(config), emptyList()))
    }

    private fun referencedEntities(): Set<String> = configEntities

    /** The card's config as the island server remembers a card that walked `hass.states` by ([VitroIslandServer.walkedCards]). */
    private val walkKey: String by lazy { config.raw.toString() }

    init {
        // A page of this card walked `hass.states` before: this one holds every state from its first render, as a card
        // that walks them once and keeps what it found needs. Its view follows every entity once the page is up
        // (WebIslandCardView, where a handed-over page's walk is kept up too).
        if (!followsAllEntities && ctx.islandServer?.walkedCards?.contains(walkKey) == true) walksAllStates = true
        carryWatched(carriedEntities)
    }

    /**
     * The entities the page read under the card before this one ([WebIslandCardView.Island.watchedEntities]): seeded
     * and followed by this one. Idempotent: called again once the slot answers to this card, for any the page read
     * while it waited for it. A socket that connected and was seeded in between (the swap ends the parked sockets, and
     * the page connects again at once) gets each new one's state now: its own `watch` for it would find it added.
     */
    internal fun carryWatched(ids: Set<String>) = synchronized(seedLock) {
        for (id in ids) if (watchedEntities.add(id)) {
            followBeyondConfig(id)
            sendNewlyWatched(id, senders)
        }
    }

    /**
     * Under [seedLock]: the state of [id], just added to [watchedEntities], to [to], less the sockets seeded with the
     * whole store, which hold it. Nothing for an entity the store lacks: HA's first state for it comes as a patch.
     */
    private fun sendNewlyWatched(id: String, to: Set<(JSONObject) -> Unit>) {
        val state = ctx.store[id] ?: return
        val icon = islandIcon(state)
        val patch = JSONObject().put("type", "patch").put("states", JSONObject().put(id, state.toHassJson()))
            .put("icons", JSONObject().put(id, icon ?: JSONObject.NULL))
        for (send in to) if (send !in fullSeeds) {
            sentIcons[send]?.put(id, icon)
            send(patch)
        }
    }

    /**
     * The page holds [id], which the card's config doesn't name: the entity subscription takes it in, so its state is
     * live. The store can hold states nobody follows any more (a view that followed every entity, an earlier
     * dashboard): a page seeded with one of those must not show it frozen. The engine follows each id once.
     */
    private fun followBeyondConfig(id: String) {
        if (!followsAllEntities && id !in configEntities) ctx.watchEntity(id)
    }

    /**
     * The entities the page is seeded with up front: the ones the card's config names (a template's included,
     * [ConfigEntities.templateEntities]), and the members of any of those that is a group (`entity_id`) the store has, which
     * a card that draws a group's members reads with it, one level deep.
     */
    internal fun initialEntities(): Set<String> {
        val out = LinkedHashSet(configEntities)
        for (id in configEntities) {
            val members = ctx.store[id]?.attributes?.get("entity_id") ?: continue
            val list = when (members) {
                is List<*> -> members
                is org.json.JSONArray -> (0 until members.length()).map { members.opt(it) }
                else -> continue
            }
            for (m in list) if (m is String && m.length <= 255 && ctx.store[m] != null) out += m
        }
        return out
    }

    /**
     * The `snapshot` an island gets when its socket connects, empty too: the states of the card's entities
     * ([initialEntities]) and of those its page read since (`watch`); every entity in the store, in HA's order, for a
     * card that follows or walks them all ([followsAllEntities], [walksAllStates]), as HA's own frontend hands every
     * card the whole `hass.states`. A lookup of any other entity is the page's `watch`, answered with a patch. It
     * replaces the island's states, so an entity removed while the bridge was down doesn't linger. Under [seedLock].
     */
    internal fun seedInitialStates(send: (JSONObject) -> Unit) {
        for (id in initialEntities()) if (watchedEntities.add(id)) followBeyondConfig(id)
        val all = followsAllEntities || walksAllStates
        val seed = JSONObject()
        val icons = JSONObject()
        val tracked = HashMap<String, String?>()
        // In HA's `hass.states` order: a card that walks it (auto-entities) lists what it finds in that order.
        for (state in ctx.store.ordered()) {
            if (!all && state.entityId !in watchedEntities) continue
            seed.put(state.entityId, state.toHassJson())
            val icon = islandIcon(state)
            if (icon != null) icons.put(state.entityId, icon)
            tracked[state.entityId] = icon
        }
        sentIcons[send] = tracked
        if (all) fullSeeds += send else fullSeeds -= send
        val complete = statesComplete()
        // Not HA's answer yet (the store fills as HA's snapshot lands): the page waits to make its card, and this
        // socket is seeded again once it is ([completeSeeds]).
        if (!complete) incompleteSeeds += send
        send(JSONObject().put("type", "snapshot").put("states", seed).put("icons", icons).put("complete", complete))
    }

    /** Under [seedLock]: a socket that closed is no longer seeded. */
    protected fun forgetSeed(send: (JSONObject) -> Unit) {
        incompleteSeeds -= send
        fullSeeds -= send
        sentIcons.remove(send)
        iconsCapable.remove(send)
    }

    /** The entities the page holds and hears of now: handed with the page to the card that takes it ([carriedEntities]). */
    protected fun watchedNow(): Set<String> = HashSet(watchedEntities)

    /**
     * True when HA has answered for every entity the card names (a state, or HA's word that it has none); for a card
     * that names none (a filter, a clock), once HA's answer is in at all. The snapshot the card may be made with, as HA's
     * frontend makes cards once `hass.states` is in.
     */
    internal fun statesComplete(): Boolean {
        val refs = referencedEntities()
        return if (refs.isEmpty()) ctx.store.anyAnswered else refs.all(ctx.store::isAnswered)
    }

    /** Under [seedLock]: the sockets still waiting for HA's answer get it once it's in. */
    protected fun completeSeeds() {
        if (incompleteSeeds.isEmpty() || !statesComplete()) return
        val waiting = incompleteSeeds.filter { it in senders }
        incompleteSeeds.clear()
        waiting.forEach { seedInitialStates(it) }
    }

    /**
     * The `patch` for a batch of [changed] entities, or null when none concern this island. A card that follows
     * every entity gets them all (a removed one as `null`); any other card only the ones it watches.
     */
    internal fun patchFor(changed: Set<String>): JSONObject? {
        val patch = JSONObject()
        val icons = JSONObject()
        for (eid in changed) {
            if (!followsAllEntities && !walksAllStates && eid !in watchedEntities) continue
            val state = ctx.store[eid]
            // A removed entity goes as null, for a watched one too, so the card doesn't keep a stale state.
            patch.put(eid, state?.toHassJson() ?: JSONObject.NULL)
            val icon = state?.let(::islandIcon)
            icons.put(eid, icon ?: JSONObject.NULL)
            for (s in senders) {
                val known = sentIcons[s] ?: continue
                if (state == null) known.remove(eid) else known[eid] = icon
            }
        }
        if (patch.length() == 0) return null
        return JSONObject().put("type", "patch").put("states", patch).put("icons", icons)
    }

    /**
     * Under [seedLock]: diffs each open socket's tracked icons against HA's current display data and sends only the
     * entities whose resolved icon actually changed (#1719). Sockets whose page announced `caps.icons` receive an
     * icons-only `{type: "icons", icons: {...}}` patch without serializing any states; older pages receive a minimal
     * `{type: "patch", states: {...}, icons: {...}}` containing only those changed entities.
     */
    protected fun sendChangedIcons() {
        for (send in senders) {
            val known = sentIcons[send] ?: continue
            val capable = send in iconsCapable
            var changedIcons: JSONObject? = null
            var changedStates: JSONObject? = null
            for (entry in known.entries) {
                val eid = entry.key
                val state = ctx.store[eid] ?: continue
                val nextIcon = islandIcon(state)
                if (nextIcon == entry.value) continue
                entry.setValue(nextIcon)
                (changedIcons ?: JSONObject().also { changedIcons = it }).put(eid, nextIcon ?: JSONObject.NULL)
                if (!capable) (changedStates ?: JSONObject().also { changedStates = it }).put(eid, state.toHassJson())
            }
            val icons = changedIcons ?: continue
            if (capable) {
                send(JSONObject().put("type", "icons").put("icons", icons))
            } else {
                send(JSONObject().put("type", "patch").put("states", changedStates).put("icons", icons))
            }
        }
    }

    internal fun handleIslandMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
        when (msg.optString("type")) {
            "caps" -> if (msg.optBoolean("icons", false)) {
                synchronized(seedLock) { if (send in senders) iconsCapable += send }
            }
            "watch" -> {
                val id = msg.optString("entity_id", "")
                if (id.isBlank()) return
                // Under the observer's lock: the value read here goes out before any newer patch for it, never after.
                // One the page holds already (seeded) gets no patch. A new one goes to every open socket of the slot
                // (two tabs, a hand-off), not only the one that asked: another's own `watch` for it finds it added.
                synchronized(seedLock) {
                    if (watchedEntities.add(id)) sendNewlyWatched(id, senders + send)
                }
                // Read at runtime, beyond what the config names: the entity subscription takes it in, a seeded one
                // too (the page asks once per bridge; the engine follows each id once).
                followBeyondConfig(id)
            }
            "watchAll" -> {
                // Every change reaches the card now, and its view follows every entity while it shows, so the
                // states it walks are all of HA's, as in HA's frontend. A page seeded with its card's entities only
                // gets the whole store now, in HA's order (under the lock: before any newer patch).
                synchronized(seedLock) {
                    walksAllStates = true
                    if (send in senders && send !in fullSeeds) seedInitialStates(send)
                }
                // The next page of this card holds every state from the start.
                ctx.islandServer?.walkedCards?.let { if (it.size < VitroIslandServer.MAX_WALKED_CARDS) it += walkKey }
                ctx.watchAllEntities()
            }
            "registries" -> askRegistries()
            // The card draws with elements of HA's frontend this page doesn't have (frontend-watch.js): its view
            // goes to HA's frontend, as a view with a built-in card Vitro doesn't draw does ([VitroCardContext.needsFrontend]).
            "needsFrontend" -> {
                val tags = frontendTags(msg.optJSONArray("tags"))
                if (tags.isEmpty() || needsFrontendSent) return
                needsFrontendSent = true
                // The custom cards that draw them (a stack's inner card, not the stack), as `custom:` types: only
                // ones this island's config holds, so a page can't name a card it doesn't draw.
                val mine = customTypes(config.raw)
                val owners = frontendTags(msg.optJSONArray("cards")).map { "custom:$it" }.filter { it in mine }
                ctx.main.post { if (!pageLeft) ctx.needsFrontend(config, tags, owners) }
            }
            "callService" -> {
                val domain = msg.optString("domain", "")
                val service = msg.optString("service", "")
                if (domain.isNotEmpty() && service.isNotEmpty()) {
                    ctx.callService(domain, service, msg.optJSONObject("data"), null)
                }
            }
            "callWs" -> {
                val callId = msg.optInt("id", -1)
                val inner = msg.optJSONObject("msg") ?: return
                ctx.callWs(inner) { ok, result, error ->
                    val reply = JSONObject().put("type", "wsReply").put("id", callId).put("ok", ok)
                    if (ok) reply.put("result", result ?: JSONObject.NULL)
                    else reply.put("error", error ?: JSONObject().put("message", "callWS failed"))
                    send(reply)
                }
            }
            "subscribe" -> {
                val sid = msg.optInt("sid", -1)
                val inner = msg.optJSONObject("msg") ?: return
                if (sid <= 0 || inner.optString("type").isEmpty()) return
                synchronized(seedLock) {
                    val mine = pageSubs.getOrPut(send) { HashMap() }
                    if (sid in mine) return
                    // One budget for the island, whatever number of bridges its page opens.
                    if (pageSubs.values.sumOf { it.size } >= MAX_PAGE_SUBSCRIPTIONS) {
                        send(subError(sid, JSONObject().put("code", "too_many_subscriptions").put("message", "Too many subscriptions")))
                        return
                    }
                    val sub = PageSub(send, sid, inner, msg.optBoolean("resubscribe", true))
                    mine[sid] = sub
                    startSub(sub)
                }
            }
            "unsubscribe" -> {
                val sid = msg.optInt("sid", -1)
                val sub = synchronized(seedLock) { pageSubs[send]?.remove(sid) } ?: return
                sub.cancel()
            }
            // The card threw on something this page lacks (a `hass` member, an HA element's method) and drew
            // nothing: its view goes to HA's frontend, as for `needsFrontend`, instead of an empty card.
            "cardBroken" -> {
                if (needsFrontendSent) return
                needsFrontendSent = true
                val member = msg.optString("member", "").takeIf { MEMBER_NAME.matches(it) }
                val reason = if (member != null) {
                    "a `${config.type}` card that stopped on `$member`, which an island page doesn't have"
                } else {
                    "a `${config.type}` card that failed in an island page and drew nothing"
                }
                ctx.main.post { if (!pageLeft) ctx.islandFailed(config, reason) }
            }
            // `hass.auth.refreshAccessToken()`: the page gets the sign-in the panel holds now. The panel's own client
            // renews the token (a reconnect, [VitroCardContext.watchToken]); a card can't make it renew one sooner.
            "refreshToken" -> synchronized(seedLock) {
                sendTokenIfChanged()
                // The reply names the request: an `auth` the page gets otherwise (a seed, a new token) settles nothing.
                send(
                    JSONObject().put("type", "auth").put("token", currentToken()).put("user", currentUser() ?: JSONObject.NULL)
                        .put("rid", msg.optInt("rid", 0)),
                )
            }
            "moreInfo" -> {
                val id = msg.optString("entity_id", "")
                if (id.isNotBlank()) ctx.main.post { ctx.openMoreInfo(id) }
            }
            "action" -> {
                // An action with a `confirmation`: the native dialog asks first, as it does for native cards.
                val action = msg.optJSONObject("action") ?: return
                val entity = msg.optString("entity", "").ifEmpty { null }
                ctx.main.post { ctx.performAction(ActionConfig.parse(action), entity) }
            }
            "navigate" -> {
                // A card's `navigate` action / `history.pushState` + `location-changed` inside the island:
                // the path is a dashboard path (`/lovelace/1`), handed to Vitro's own navigation. `replace`: HA's
                // `navigate(path, {replace: true})` (`navigation_replace`), no step in the history.
                // Never with the island server's capability: Home Assistant (and its page's address) never see it.
                val raw = msg.optString("path", "").trim()
                val path = ctx.islandServer?.withoutCap(raw) ?: raw
                val go = if (msg.optBoolean("replace", false)) ctx.navigateReplace else ctx.navigate
                if (path.isNotEmpty() && !path.startsWith("/__vitro/")) ctx.main.post { go(path) }
            }
            else -> handlePageMessage(msg, send)
        }
    }

    /**
     * The page's messages about the card's own view (its error card, its grid answer, its size, overflow and cover):
     * [WebIslandCardView] handles them. Any other message is the bridge's ([handleIslandMessage]).
     */
    protected abstract fun handlePageMessage(msg: JSONObject, send: (JSONObject) -> Unit)

    /** Holds the shared registry feed for the page, once, until the island leaves this card. */
    protected fun askRegistries() {
        if (!registriesAsked.compareAndSet(false, true)) return
        val release = ctx.watchRegistries { set ->
            synchronized(seedLock) {
                registries = set
                val msg = registriesMessage(set)
                senders.forEach { it(msg) }
            }
        }
        registriesRelease.set(release)
        // Gone while the feed was being asked for: give it back at once.
        if (detached) releaseRegistries()
    }

    protected fun releaseRegistries() {
        registriesRelease.getAndSet(null)?.invoke()
    }

    /**
     * One `hass.connection.subscribeMessage` of a page ([sid], its own id): the command, whether it starts again after
     * a reconnect (`resubscribe`, true unless the card said otherwise), and its subscription on HA's connection.
     */
    protected inner class PageSub(
        val send: (JSONObject) -> Unit,
        val sid: Int,
        val msg: JSONObject,
        val resubscribe: Boolean,
    ) {
        /** The subscription on HA's connection now; null while it waits for one (no connection yet, or it dropped). */
        var handle: (() -> Unit)? = null
        /** Bumped by every start, so an event or error of an earlier one is dropped. Under [seedLock]. */
        var generation = 0
        /** True once HA accepted it and the page was told (`subAck`), which happens once. */
        var acked = false

        /** Whether [generation] is this subscription's latest start and the page still has it. Under [seedLock]. */
        fun current(gen: Int) = gen == generation && pageSubs[send]?.get(sid) === this

        /** Ends its subscription on HA's connection, if it has one: its events and errors are dropped from now on. */
        fun cancel() {
            val h = synchronized(seedLock) { generation++; handle.also { handle = null } }
            h?.let { runCatching { it() } }
        }
    }

    /**
     * Starts [sub] on HA's connection. Its events go to its page as `subEvent`; the page hears `subAck` once HA
     * accepted it, or `subError` when HA refused it. One that can't start now (no connection, a failed write, or a
     * connection that dropped before HA answered) waits for the connection to come back ([connectionChanged]). Under
     * [seedLock].
     */
    private fun startSub(sub: PageSub) {
        val gen = ++sub.generation
        var waits = false
        var refused = false
        val handle = ctx.subscribeWsStarted(
            sub.msg,
            {
                synchronized(seedLock) {
                    if (sub.current(gen) && !sub.acked) {
                        sub.acked = true
                        sub.send(JSONObject().put("type", "subAck").put("sid", sub.sid))
                    }
                }
            },
            { ev ->
                synchronized(seedLock) {
                    if (sub.current(gen)) sub.send(JSONObject().put("type", "subEvent").put("sid", sub.sid).put("event", ev))
                }
            },
            { err ->
                synchronized(seedLock) {
                    if (!sub.current(gen)) return@synchronized
                    val code = err?.optString("code")
                    if (err == null || code == HaDashboardClient.DISCONNECTED || code == HaDashboardClient.SEND_FAILED) {
                        // HA never had it, or lost it with the connection: it starts when the connection is back.
                        sub.handle = null
                        waits = true
                    } else {
                        pageSubs[sub.send]?.remove(sub.sid)
                        sub.handle = null
                        refused = true
                        sub.send(subError(sub.sid, err))
                    }
                }
            },
        )
        if (refused || !sub.current(gen)) return
        if (waits) return
        // Kept while HA hasn't answered too: the page can still end it.
        sub.handle = handle
    }

    /**
     * The connection to HA is [up] or down: the pages hear of it (`conn`). Back up, the subscriptions HA dropped with
     * the old connection start on the new one: every one that waits, and those that resubscribe; the others end, as
     * in HA's own client. Each bridge that wasn't told this yet hears it. Under [seedLock].
     */
    protected fun connectionChanged(up: Boolean) {
        val ended = ArrayList<PageSub>()
        for (subs in pageSubs.values) {
            for (sub in subs.values.toList()) {
                if (!up) {
                    // HA drops a connection's subscriptions with it: nothing to cancel on the next one.
                    sub.generation++
                    sub.handle = null
                    continue
                }
                if (sub.handle != null) continue
                if (!sub.acked || sub.resubscribe) {
                    sub.handle?.let { old -> sub.handle = null; runCatching { old() } }
                    startSub(sub)
                } else {
                    subs.remove(sub.sid)
                    ended += sub
                    sub.send(JSONObject().put("type", "subEnd").put("sid", sub.sid))
                }
            }
        }
        ended.forEach { s -> s.handle?.let { runCatching { it() } }; s.handle = null }
        val msg = connMessage(up, ctx.haConnectionEpoch())
        for (send in senders) {
            if (sentConnected[send] == up) continue
            sentConnected[send] = up
            send(msg)
        }
    }

    /** Ends every page subscription of this island (it leaves its card): HA keeps none for a page nobody serves. */
    protected fun endPageSubs() {
        connectionWatch?.invoke()
        connectionWatch = null
        configWatch?.invoke()
        configWatch = null
        val all = synchronized(seedLock) {
            sentConnected.clear()
            pageSubs.values.flatMap { it.values }.also { pageSubs.clear() }
        }
        all.forEach { it.cancel() }
    }

    /** The token and the user (`hass.user`, as JSON text) sent to the page last (under [seedLock]). */
    private var sentToken: String? = null
    private var sentUser: String? = null

    protected fun currentToken(): String = ctx.accessToken().orEmpty()

    /** The signed-in user as the island's `hass.user` has it, or null while Home Assistant hasn't said. */
    protected fun currentUser(): JSONObject? = islandUser(ctx.haUser())

    /**
     * Sends the current sign-in to the open bridges if its token or its user isn't the one sent last: a page kept
     * across a reconnect, or a sign-in to another account, follows it. Under [seedLock].
     */
    protected fun sendTokenIfChanged() {
        if (senders.isEmpty()) return
        val token = currentToken()
        val user = currentUser()
        if (token != sentToken || user?.toString() != sentUser) {
            val msg = authMessage(token, user)
            senders.forEach { it(msg) }
        }
    }

    /** The bridge message with the sign-in the page's own requests use, and its user (null: not known yet). */
    protected fun authMessage(token: String, user: JSONObject?): JSONObject {
        sentToken = token
        sentUser = user?.toString()
        return JSONObject().put("type", "auth").put("token", token).put("user", user ?: JSONObject.NULL)
    }

    companion object {
        /** The most `hass.connection` subscriptions one page holds on HA's connection at once. */
        const val MAX_PAGE_SUBSCRIPTIONS = 64

        /** A member name a `cardBroken` report may name in the log: a JavaScript identifier, nothing more. */
        private val MEMBER_NAME = Regex("""^[A-Za-z_$][A-Za-z0-9_$]{0,63}$""")

        /** The most tags a `needsFrontend` report keeps: they only name the reason in the log. */
        const val MAX_FRONTEND_TAGS = 12

        /** The most entity ids a parked page's reads add ([parkedFor]). */
        private const val MAX_PARKED_WATCHES = 256

        /**
         * [parked] (a slot that answers to no card), keeping the ids of the entities the page asks for (`watch`) into
         * [watched]: the next build of the card seeds and follows them ([WebIslandCardView.Island.watchedEntities]).
         * Nothing else the page says reaches anything.
         */
        internal fun parkedFor(parked: VitroIslandServer.SlotHandler, watched: MutableSet<String>) =
            object : VitroIslandServer.SlotHandler by parked {
                override fun onMessage(msg: JSONObject, send: (JSONObject) -> Unit) {
                    if (msg.optString("type") != "watch") return
                    val id = msg.optString("entity_id", "")
                    if (CardRouter.isEntityId(id) && watched.size < MAX_PARKED_WATCHES) watched += id
                }
            }

        /** The bridge message with Home Assistant's config (`hass.config`). */
        internal fun configMessage(config: JSONObject): JSONObject = JSONObject().put("type", "config").put("config", config)

        /**
         * The card's slot in a sections grid ([IslandGrid]): its height in CSS px (null: as tall as the card), and
         * hui-grid-section's `--row-size` and `--column-size` on it (null: unset).
         */
        internal fun minContentMessage(): JSONObject = JSONObject().put("type", "minContent")

        /**
         * The bridge message that tells the page how far its view reaches past the card's end ([endPx] device px, as CSS
         * px): the page keeps its card the viewport's width less it ([ISLAND_OVERFLOW_JS]).
         */
        internal fun overflowMessage(endPx: Int, dp: Float): JSONObject =
            JSONObject().put("type", "overflow").put("end", if (endPx > 0) Math.round(endPx / dp * 100.0) / 100.0 else 0.0)

        /**
         * The bridge message that tells the page its card is [trimCss] CSS px narrower than the island's whole device px
         * ([exactTrimCss]): the page keeps its card the viewport's width less it, and less any overflow ([ISLAND_OVERFLOW_JS]).
         */
        internal fun trimMessage(trimCss: Float): JSONObject =
            JSONObject().put("type", "trim").put("trim", Math.round(trimCss * 1000.0) / 1000.0)

        internal fun gridMessage(slot: IslandGrid): JSONObject =
            // To a hundredth of a CSS px: a Float's 43.2 is 43.20000076… as a Double.
            JSONObject().put("type", "grid").put("height", slot.heightCss?.let { Math.round(it * 100.0) / 100.0 } ?: JSONObject.NULL)
                .put("rowSize", slot.rowSize ?: JSONObject.NULL).put("columns", slot.columns ?: JSONObject.NULL)

        /**
         * A page's `getGridOptions()` answer, kept to HA's `LovelaceGridOptions`: each key a finite number of at most
         * [MAX_GRID_VALUE], or `"full"` (columns) or `"auto"` (rows). Null when it isn't an object.
         */
        internal fun gridOptionsOf(raw: JSONObject?): JSONObject? {
            raw ?: return null
            val out = JSONObject()
            for (k in HaGridSize.GRID_KEYS) {
                when (val v = raw.opt(k)) {
                    is Number -> v.toDouble().takeIf { it.isFinite() && it >= 0 && it <= MAX_GRID_VALUE }?.let { out.put(k, if (it == Math.floor(it)) it.toInt() else it) }
                    is String -> if ((k == "columns" && v == "full") || (k == "rows" && v == "auto")) out.put(k, v)
                }
            }
            return out
        }

        /** The largest grid value a page's answer may give ([gridOptionsOf]): far past any grid's 48 columns or a screen of rows. */
        private const val MAX_GRID_VALUE = 1000.0

        /** The bridge message that says whether the connection to Home Assistant is up (`hass.connected`). */
        internal fun connMessage(up: Boolean, epoch: Long = 0L): JSONObject =
            JSONObject().put("type", "conn").put("connected", up).put("epoch", epoch)

        /** The bridge message that tells the page HA refused subscription [sid] (with HA's [error]). */
        internal fun subError(sid: Int, error: JSONObject): JSONObject =
            JSONObject().put("type", "subError").put("sid", sid).put("error", error)

        /** A custom element's name as the island reports it: lower case, with a hyphen, nothing a log can't hold. */
        private val ELEMENT_TAG = Regex("""^[a-z][a-z0-9]*(?:-[a-z0-9]+)+$""")

        /** The tags of a `needsFrontend` report that are element names, sorted and capped ([MAX_FRONTEND_TAGS]). */
        internal fun frontendTags(raw: org.json.JSONArray?): List<String> {
            if (raw == null) return emptyList()
            return (0 until raw.length()).mapNotNull { raw.opt(it) as? String }
                .filter { it.length <= 64 && ELEMENT_TAG.matches(it) }
                .distinct().sorted().take(MAX_FRONTEND_TAGS)
        }

        /** Every `custom:` card type in [raw], its nested cards' included (a stack's `cards`, a wrapper's `card`). */
        internal fun customTypes(raw: Any?): Set<String> {
            val out = HashSet<String>()
            fun walk(v: Any?) {
                when (v) {
                    is JSONObject -> {
                        v.optString("type").takeIf { it.startsWith("custom:") }?.let { out += it }
                        v.keys().forEach { walk(v.opt(it)) }
                    }
                    is org.json.JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                }
            }
            walk(raw)
            return out
        }

        /** The bridge message that replaces an island's `hass.entities`, `devices`, `areas` and `floors`. */
        internal fun registriesMessage(set: JSONObject): JSONObject =
            JSONObject().put("type", "registries").put("registries", set)

        /** The dashboard's window as the island's page is told it (`viewport`): CSS px, as [hostViewportScript] bakes in. */
        internal fun viewportMessage(widthCss: Float, heightCss: Float): JSONObject =
            JSONObject().put("type", "viewport").put("width", Math.round(widthCss * 1000.0) / 1000.0).put("height", Math.round(heightCss * 1000.0) / 1000.0)

        /**
         * A page's `cover` message as x, y, width, height and the four corners' radii (top left first, clockwise), CSS
         * px; null when it has no box, or any number isn't a finite one within a screen's reach.
         */
        internal fun coverOf(msg: JSONObject): FloatArray? {
            val r = msg.optJSONArray("r") ?: return null
            if (r.length() != 4) return null
            val out = FloatArray(8)
            val keys = arrayOf("x", "y", "w", "h")
            for (k in 0 until 8) {
                val v = if (k < 4) msg.optDouble(keys[k], Double.NaN) else r.optDouble(k - 4, Double.NaN)
                if (!v.isFinite() || v < -MAX_COVER_CSS || v > MAX_COVER_CSS || (k >= 2 && v < 0)) return null
                out[k] = v.toFloat()
            }
            return out
        }

        /** The farthest a page's card box may be said to reach, CSS px: past any screen. */
        private const val MAX_COVER_CSS = 100_000.0

        /**
         * The bridge line that gives the page what earlier cards spill onto the island ([IslandSpill]): [bitmap], the
         * part of the island at ([x], [y]) device px from its top left corner, as a PNG, its place and size in CSS px. The
         * page paints it over its backdrop and under its card (`#vitro-spill`), as HA paints an earlier card's spill under
         * a later card. Built as bytes, not as a [JSONObject]: base64 needs no JSON escape, so the PNG's text is written
         * once, not copied through a string, its escaped form and its UTF-8. Any thread (the spill's encoder).
         */
        internal fun spillLine(bitmap: android.graphics.Bitmap, x: Int, y: Int, dp: Float): VitroIslandServer.Line {
            val png = Bytes(bitmap.width * bitmap.height / 4 + 1024)
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) { "PNG encode failed" }
            val b64 = android.util.Base64.encode(png.buffer, 0, png.size(), android.util.Base64.NO_WRAP)
            fun css(v: Int) = Math.round(v / dp * 1000.0) / 1000.0
            val head = ("{\"type\":\"spill\",\"x\":${css(x)},\"y\":${css(y)},\"w\":${css(bitmap.width)},\"h\":${css(bitmap.height)}," +
                "\"url\":\"data:image/png;base64,").toByteArray(Charsets.US_ASCII)
            val tail = "\"}\n".toByteArray(Charsets.US_ASCII)
            val line = ByteArray(head.size + b64.size + tail.size)
            System.arraycopy(head, 0, line, 0, head.size)
            System.arraycopy(b64, 0, line, head.size, b64.size)
            System.arraycopy(tail, 0, line, head.size + b64.size, tail.size)
            return VitroIslandServer.Line("spill", line, coalesce = true)
        }

        /** The page has no spill: it clears its layer. It takes a spill's place in the bridge's queue ([spillLine]). */
        internal val NO_SPILL = VitroIslandServer.Line("spill", "{\"type\":\"spill\",\"url\":null}\n".toByteArray(Charsets.US_ASCII), coalesce = true)

        /** A byte stream whose buffer is read in place (the PNG goes into base64 without a copy). */
        private class Bytes(size: Int) : java.io.ByteArrayOutputStream(size) {
            val buffer: ByteArray get() = buf
        }

        /**
         * The bridge message that places the island on a view background its page paints ([themeCss]): the island's
         * offset ([dx], [dy] device px from the view's top left corner) and the view's size ([w] x [h]), in CSS px.
         */
        internal fun placeMessage(dx: Int, dy: Int, w: Int, h: Int, dp: Float): JSONObject {
            fun css(v: Int) = Math.round(v / dp * 100.0) / 100.0
            return JSONObject().put("type", "backdrop").put("x", -css(dx)).put("y", -css(dy)).put("w", css(w)).put("h", css(h))
        }
    }
}
