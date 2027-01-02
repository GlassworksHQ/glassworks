/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isValidEntityId
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Filters answered for the dashboard by the current subscription. Empty means every entity. */
internal interface ViewSnapshotListener {
    fun onViewSnapshot(ids: Set<String>)
}

/**
 * The entity states behind [HaDashboardClient]: which entities the page follows ([followEntities]), their
 * `subscribe_entities` on the wire ([HaWsTransport]), and the compressed snapshots and diffs those write into the
 * [EntityStore]. Asked for again on every connection ([connectionAuthenticated]), and dropped when one ends
 * ([connectionLost]). The client is the facade: it owns this, the transport and the close.
 *
 * ## Locks
 *
 * - [entitySubLock] guards every change to the subscriptions. Taken before the transport's queue lock (it subscribes
 *   and unsubscribes under it) and before the [EntityStore]'s own; never inside another lock of the client's. The
 *   client's close() drains it ([drain]) after setting `closed`, so no change lands after close() returns.
 * - [storeWriteLock] is the client's (its close sets `closed` under it): held while an entity event is written to the
 *   store, so no write lands after close() returns. Under it, a first snapshot asks for its display data
 *   ([onSnapshot]), which sends (the transport's queue lock) and takes no other lock of the client's.
 * - [connectionLost] takes no lock of its own: the client calls it under the registry lock
 *   ([HaBootstrapMetadata.registryLock]), as when dropping the subscriptions was one step with the generation bump
 *   (see [HaWsTransport]'s KDoc).
 *
 * So, after the split: `entitySubLock → queueLock`, `storeWriteLock → queueLock`, and neither is ever taken inside the
 * other or inside the queue lock.
 */
internal class HaEntitySync(
    private val store: EntityStore,
    private val transport: HaWsTransport,
    /** The client's: true once it is closed. */
    private val closed: AtomicBoolean,
    /** The client's close fence ([HaDashboardClient]'s `storeWriteLock`). */
    private val storeWriteLock: OrderedLock,
    /** The authenticated release is known before the first subscription, even while get_config is pending. */
    private val separateFailures: () -> Boolean,
    /** A subscription's first snapshot landed for these entity ids: the client loads their display data. Under [storeWriteLock]. */
    private val onSnapshot: (Collection<String>) -> Unit,
    /** [everyEntityTooLarge] just became true. On the reader thread, under no lock. */
    private val onEveryEntityTooLarge: () -> Unit = {},
    /** Every live `subscribe_entities` part of the current owner has received its first snapshot or been refused. Under no lock. */
    private val onSnapshotsSettled: () -> Unit = {},
    /** Only the dashboard's own subscriptions, never a guest's. Posts to the UI under the store lock. */
    private val viewSnapshots: ViewSnapshotListener? = null,
    /** After each event of the page's or a guest's subscriptions, written to the store or not. On the reader thread, under no lock. */
    private val onStates: () -> Unit = {},
) {
    /**
     * The entity subscriptions allowed to write to the store: every part of one [EntitySubs] shares it, and a
     * replacement ([replaceEntitySubs]) makes a new one. Tracks how many parts are still awaiting their first snapshot
     * (or refusal) on connection [gen].
     */
    private class Owner(val gen: Int) {
        val pending = AtomicInteger(0)
    }

    @Volatile private var entityOwner: Owner? = null

    /** Guards every change to the entity subscriptions (startup, view changes and config changes race otherwise). */
    private val entitySubLock = OrderedLock(OrderedLock.CLIENT, "entitySubLock")

    /**
     * The `subscribe_entities` live on connection [gen]: their [ids] on the wire, and the entity ids they [cover]
     * together (empty: every entity). Replaced as a whole under [entitySubLock]; a lost connection's no longer counts.
     */
    private class EntitySubs(val gen: Int, val ids: List<Int>, val cover: Set<String>)

    @Volatile private var entitySubs: EntitySubs? = null

    /** The entities the page follows, asked for again on every connection. None of them and not [everyEntity]: nothing. */
    @Volatile private var activeEntityFilter: Set<String> = emptySet()

    /** The page follows every entity (auto-entities), and [activeEntityFilter] is empty. */
    @Volatile private var everyEntity = false

    /** Of [activeEntityFilter], the ones the view on screen needs: a new subscription asks for them first. */
    @Volatile private var priorityEntities: Set<String> = emptySet()

    /**
     * Ids the page follows that aren't entity ids HA accepts ([isValidEntityId]): never sent, as one fails HA's whole
     * `subscribe_entities`, and marked missing at once (HA's frontend shows them as not found).
     */
    @Volatile private var invalidEntities: Set<String> = emptySet()

    /**
     * True once the page has said which entities it follows. Until then nothing is subscribed: following
     * every entity meanwhile could outgrow the socket's message limit on a large Home Assistant. Kept across reconnects.
     */
    @Volatile private var scopeSelected = false

    /**
     * True once every entity's snapshot came over the socket's message limit ([HaOversize]): this Home Assistant's states
     * are too large to follow at once. A wish to follow every entity then changes nothing, and the views that need every
     * entity go to HA's frontend. Kept for the client's life: a home doesn't shrink between reconnects.
     */
    @Volatile var everyEntityTooLarge = false
        private set

    /** The last entities the page followed when it didn't follow every one, and its view's: followed again if every one is too large. */
    @Volatile private var lastScope: Set<String> = emptySet()
    @Volatile private var lastPriority: Set<String> = emptySet()

    /**
     * Entities followed for a while beside the page's ([followWhile]): a More Info dialog's. Each has its own
     * `subscribe_entities`, for those nothing else follows. Changed under [entitySubLock].
     */
    private class Guest(val ids: Set<String>) {
        @Volatile var open = true
        var gen = -1
        val subs = ArrayList<Int>()
        val cover = HashSet<String>()

        /** The ones Home Assistant has answered for. */
        val answered = java.util.concurrent.CopyOnWriteArraySet<String>()
    }

    private val guests = java.util.concurrent.CopyOnWriteArrayList<Guest>()

    /** What guests followed that were released before the page said what it follows: theirs or the page's, not known yet. */
    private val unclaimed = HashSet<String>()

    /** The page follows every entity (or will, once connected). */
    private fun followsAll() = scopeSelected && everyEntity

    /**
     * The page wants [id], or its live subscriptions still bring it: an id it no longer wants can stay on the wire
     * ([followPage], additive), and would be left without a state its changes apply to if a guest's end took that.
     */
    private fun pageFollows(id: String): Boolean {
        if (id in activeEntityFilter) return true
        val live = entitySubs?.takeIf { it.gen == transport.generation } ?: return false
        return live.cover.isEmpty() || id in live.cover
    }

    /** See [HaDashboardClient.followWhile]. */
    fun followWhile(entityIds: Set<String>): () -> Unit {
        val guest = Guest(entityIds.filterTo(LinkedHashSet(), ::isValidEntityId))
        entitySubLock.locked {
            guests += guest
            followGuests()
        }
        return { release(guest) }
    }

    /** Asks for what each guest still lacks: the page or another guest may have stopped following it. Under [entitySubLock]. */
    private fun followGuests() {
        if (!transport.hasSocket || followsAll()) return
        val gen = transport.generation
        for (guest in guests) if (guest.gen != gen) {
            guest.gen = gen
            guest.subs.clear()
            guest.cover.clear()
        }
        for (guest in guests) {
            val need = guest.ids.filterTo(LinkedHashSet()) { id -> !pageFollows(id) && guests.none { id in it.cover } }
            if (need.isNotEmpty()) subscribeGuest(guest, need, gen)
        }
    }

    private fun subscribeGuest(guest: Guest, filter: Set<String>, gen: Int): Boolean {
        val msg = JSONObject().put("type", "subscribe_entities").put("entity_ids", JSONArray(filter.toList()))
        val first = AtomicBoolean(true)
        store.retry(filter, entityOwner)
        val id = transport.subscribeWithId(msg, onError = { error ->
            entitySubLock.locked {
                if (guest.gen == gen) guest.cover -= filter
                if (error != null && !closed.get() && guest.open && separateFailures()) recordFailure(filter, entityOwner) else null
            }?.invoke()
        }) { subId, ev ->
            if (HaOversize.isStandIn(ev)) return@subscribeWithId oversizedGuest(guest, filter, gen, subId, first.get())
            storeWriteLock.locked {
                if (closed.get() || !guest.open) return@subscribeWithId
                val isFirst = first.getAndSet(false)
                store.applyCompressedEvent(ev, snapshotScope = if (isFirst) filter else null)
                if (isFirst) {
                    answered(guest, filter)
                    onSnapshot(filter)
                }
                // Released while this was being applied: what it wrote goes with the rest.
                if (!guest.open) store.forget(notFollowed(filter))
            }
            onStates()
        }
        // Not sent: the connection is going, and the next one asks for everything again.
        if (id <= 0) return false
        guest.subs += id
        guest.cover += filter
        return true
    }

    /** A guest's earlier answer can't vouch for [filter] any more: a sibling's snapshot would count it as answered again. */
    private fun recordFailure(filter: Set<String>, owner: Owner?): (() -> Unit)? {
        for (guest in guests) if (filter.isEmpty()) guest.answered.clear() else guest.answered -= filter
        return store.recordFailure(filter, owner)
    }

    private fun answered(guest: Guest, filter: Set<String>) {
        guest.answered += filter
        // Before the page's own first answer, that one says it ([subscribeEntityPart]): views wait for it.
        if (store.anyAnswered) store.markSnapshot(filter, entityOwner)
    }

    /** [oversized], for a guest's: asked for in two halves, and one entity no message carries failed (missing before 2027.1). */
    private fun oversizedGuest(guest: Guest, filter: Set<String>, gen: Int, subId: Int, snapshot: Boolean) {
        entitySubLock.locked {
            if (closed.get() || !guest.open || guest.gen != gen || !guest.subs.remove(subId)) return
            transport.unsubscribe(subId)
            guest.cover -= filter
            val n = filter.size
            val parts = if (!snapshot) listOf(filter.toList()) else if (n == 1) emptyList() else listOf(filter.take(n / 2), filter.drop(n / 2))
            for (part in parts) if (!subscribeGuest(guest, part.toCollection(LinkedHashSet()), gen)) return
            if (parts.isNotEmpty()) return
            // Kept as covered, so it isn't asked for again.
            guest.cover += filter
        }
        storeWriteLock.locked {
            if (closed.get() || !guest.open) return
            val failed = separateFailures()
            val notifyFailure = if (failed) recordFailure(filter, entityOwner) else null
            store.applyCompressedEvent(JSONObject().put("r", JSONArray(filter.toList())))
            if (failed) notifyFailure?.invoke() else answered(guest, filter)
            if (!guest.open) store.forget(notFollowed(filter))
        }
    }

    /** Of [ids], the ones neither the page nor a guest follows. None until the page has said what it follows ([unclaimed]). */
    private fun notFollowed(ids: Collection<String>): Set<String> =
        if (!scopeSelected || followsAll()) emptySet() else ids.filterTo(LinkedHashSet()) { id -> !pageFollows(id) && guests.none { id in it.ids } }

    /**
     * [guest] is done: its subscriptions end, and the states of what only it followed leave the store, where nothing would
     * keep them current: one an earlier connection or client brought, too. Called on the main thread, so it never waits for [storeWriteLock] ([replaceEntitySubs]).
     */
    private fun release(guest: Guest) {
        entitySubLock.locked {
            if (!guest.open) return
            guest.open = false
            guests -= guest
            if (guest.gen == transport.generation) guest.subs.forEach { transport.unsubscribe(it) }
            // Another guest may have counted on this one's.
            followGuests()
            if (!scopeSelected) unclaimed += guest.ids
        }
        if (!closed.get()) store.forget(notFollowed(guest.ids))
    }

    /** See [HaDashboardClient.followEntities]. */
    fun followEntities(wanted: Set<String>?, first: Set<String>, additive: Boolean) {
        followPage(wanted, first, additive)
        val left = entitySubLock.locked {
            followGuests()
            if (unclaimed.isEmpty() || !scopeSelected) return
            unclaimed.toSet().also { unclaimed.clear() }
        }
        if (!closed.get()) store.forget(notFollowed(left))
    }

    private fun followPage(wanted: Set<String>?, first: Set<String>, additive: Boolean) {
        // HA validates every id of a subscribe_entities (`cv.entity_ids`): one malformed id anywhere on the dashboard
        // would fail the whole command, the view on screen's entities with it. Only valid ones go on the wire; a list
        // of nothing but invalid ids follows nothing, as an empty one does, never every entity.
        val (valid, invalid) = wanted.orEmpty().partition(::isValidEntityId)
        entitySubLock.locked {
            // Every entity is more than one message carries on this Home Assistant: what is followed stays.
            if (wanted == null && everyEntityTooLarge) return
            everyEntity = wanted == null
            activeEntityFilter = valid.toCollection(LinkedHashSet())
            priorityEntities = first.filterTo(LinkedHashSet(), ::isValidEntityId)
            invalidEntities = invalid.toSet()
            scopeSelected = true
            if (activeEntityFilter.isNotEmpty()) {
                lastScope = activeEntityFilter
                lastPriority = priorityEntities
            }
            if (!transport.hasSocket) return
            val live = entitySubs?.takeIf { it.gen == transport.generation }
            if (live == null) return replaceEntitySubs()
            val cover = live.cover
            markInvalidMissing(entityOwner)
            if (followsNothing()) return replaceEntitySubs()
            val entityIds = activeEntityFilter
            when {
                // Every entity is followed already.
                cover.isEmpty() && entityIds.isEmpty() -> Unit
                // From every entity to some, or the other way: one new subscription.
                cover.isEmpty() || entityIds.isEmpty() -> replaceEntitySubs()
                !additive -> if (cover != entityIds) replaceEntitySubs()
                else -> {
                    val added = entityIds.filterTo(LinkedHashSet()) { it !in cover }
                    val stale = cover.count { it !in entityIds }
                    when {
                        stale > cover.size - stale -> replaceEntitySubs()
                        added.isNotEmpty() -> {
                            // If a caller prioritizes part of the added set (e.g. tapping another view while the
                            // rest of the dashboard was deferred), ask for its entities first so its build doesn't wait.
                            val head = priorityEntities.filterTo(LinkedHashSet()) { it in added }
                            val parts = if (head.isEmpty() || head.size == added.size) listOf(added)
                            else listOf(head, added.filterTo(LinkedHashSet()) { it !in head })
                            val ids = ArrayList(live.ids)
                            var covered = cover
                            for (part in parts) {
                                val id = subscribeEntityPart(part, entityOwner, live.gen)
                                if (id <= 0) {
                                    entitySubs = null
                                    return
                                }
                                ids += id
                                covered = covered + part
                            }
                            entitySubs = EntitySubs(live.gen, ids, covered)
                        }
                    }
                }
            }
        }
    }

    /** See [HaDashboardClient.followEntitiesIfUnscoped]. */
    fun followEntitiesIfUnscoped(wanted: Set<String>?, first: Set<String>): Boolean = entitySubLock.locked {
        if (scopeSelected) return false
        followEntities(wanted, first, additive = true)
        true
    }

    /** Whether the client's current scope already follows [id] (live on this connection, or queued for reconnect). */
    fun coversEntity(id: String): Boolean = entitySubLock.locked { coversLocked(id) }

    /** Whether the client's current scope already follows any entity in [ids]. */
    fun coversAny(ids: Set<String>): Boolean = entitySubLock.locked {
        scopeSelected && (everyEntity || ids.any(::coversLocked))
    }

    /**
     * True while the page's current entity scope still has a `subscribe_entities` awaiting its first snapshot on this
     * connection (or has not yet been subscribed on an authenticated connection). Refused parts do not keep this true,
     * and stale states left in [EntityStore] from an earlier subscription do not clear it prematurely.
     */
    fun hasPendingSnapshots(): Boolean = entitySubLock.locked {
        if (!scopeSelected || followsNothing()) return@locked false
        val owner = entityOwner
        owner == null || owner.gen != transport.generation || owner.pending.get() > 0
    }

    private fun coversLocked(id: String): Boolean {
        if (!scopeSelected) return false
        if (everyEntity) return true
        val live = entitySubs?.takeIf { it.gen == transport.generation }
        return if (live != null) live.cover.isEmpty() || id in live.cover else id in activeEntityFilter
    }

    /** The entities whose display data the client loads: the ones followed, or every one in the store. */
    fun displayIds(): Collection<String> =
        if (everyEntity || !scopeSelected) store.all().keys else activeEntityFilter + guests.flatMap { it.ids }

    /** A new connection: the entity subscription, once a view has picked its entities (on a reconnect, the last view's). */
    fun connectionAuthenticated() {
        if (scopeSelected) resubscribeEntities()
        entitySubLock.locked { followGuests() }
    }

    /**
     * The connection ended: its entity subscriptions no longer count. The client calls this on the reader thread, under
     * the registry lock ([HaBootstrapMetadata.registryLock]), before the requests the connection left waiting fail
     * ([HaWsTransport.Events.onGenerationEnded]).
     */
    fun connectionLost() {
        entitySubs = null
        store.connectionLost()
    }

    /** True when the page names no entity, or only ids HA can't accept: nothing to subscribe. */
    private fun followsNothing() = activeEntityFilter.isEmpty() && !everyEntity

    /** The invalid ids the page follows: HA will never have them, so they're missing now (under [entitySubLock]). */
    private fun markInvalidMissing(owner: Any?) {
        val invalid = invalidEntities
        if (invalid.isNotEmpty()) store.markSnapshot(invalid, owner)
    }

    /** A new connection: everything the page follows, asked for again ([replaceEntitySubs]). */
    private fun resubscribeEntities() = entitySubLock.locked { replaceEntitySubs() }

    /**
     * Replaces the entity subscriptions with new ones for [activeEntityFilter]: the view's own entities
     * ([priorityEntities]) first when they are fewer than the whole, then the rest. Under [entitySubLock].
     */
    private fun replaceEntitySubs() {
        val gen = transport.generation
        entitySubs?.takeIf { it.gen == gen }?.ids?.forEach { transport.unsubscribe(it) }
        entitySubs = null
        val filter = activeEntityFilter
        // These subscriptions own the store's entity writes from now on; a retired one's events (one the reader
        // already picked up when it was replaced) are dropped, even before subscribe() returns. Switched without the
        // write lock: this runs on the UI thread when the view changes, and the reader can hold that lock for the
        // whole first snapshot (hundreds of ms on a panel). An old event mid-commit finishes its write, and its
        // snapshot mark, keyed to its owner, no longer lands.
        val owner = Owner(gen)
        entityOwner = owner
        store.resetSnapshot(owner)
        markInvalidMissing(owner)
        // Nothing to ask HA for (no filter would ask for every entity), and so nothing to wait for either.
        if (followsNothing()) {
            store.markSnapshot(EntityStore.NOTHING, owner)
            return
        }
        val head = if (filter.isEmpty()) emptySet() else priorityEntities.filterTo(LinkedHashSet()) { it in filter }
        val parts = if (head.isEmpty() || head.size == filter.size) listOf(filter) else listOf(head, filter.filterTo(LinkedHashSet()) { it !in head })
        val ids = ArrayList<Int>(parts.size)
        for (part in parts) {
            val id = subscribeEntityPart(part, owner, gen)
            // Not sent: the connection is going, and the next one asks for everything again.
            if (id <= 0) {
                entityOwner = null
                return
            }
            ids += id
        }
        entitySubs = EntitySubs(gen, ids, filter)
    }

    /**
     * One `subscribe_entities` for [filter] (empty: every entity), writing to the store while [owner] owns it. Its
     * first event is its snapshot: an entity of [filter] missing from it is gone (deleted while the panel was offline)
     * and leaves the store. Later events are diffs. The wire id, or -1 when it wasn't sent.
     */
    private fun subscribeEntityPart(filter: Set<String>, owner: Owner?, gen: Int): Int {
        val msg = JSONObject().put("type", "subscribe_entities")
        if (filter.isNotEmpty()) msg.put("entity_ids", JSONArray(filter.toList()))
        val first = AtomicBoolean(true)
        val settled = AtomicBoolean(false)
        owner?.pending?.incrementAndGet()
        fun settlePart() {
            if (settled.compareAndSet(false, true) && owner != null &&
                owner.pending.decrementAndGet() == 0 && entityOwner === owner
            ) onSnapshotsSettled()
        }
        // Refused by HA: its ids are no longer counted as followed, so the next followEntities asks for them again.
        val onError: (JSONObject?) -> Unit = { error ->
            val notifyFailure = entitySubLock.locked {
                val live = entitySubs
                if (closed.get() || entityOwner !== owner || live == null || live.gen != gen) return@locked null
                val failed = error != null && separateFailures()
                if (live.cover.isNotEmpty() && filter.isNotEmpty()) {
                    val left = live.cover - filter
                    // Nothing left followed: the next followEntities subscribes anew (an empty cover reads as every entity).
                    entitySubs = if (left.isEmpty()) null else EntitySubs(live.gen, live.ids, left)
                } else if (failed && filter.isEmpty()) entitySubs = null
                if (failed) recordFailure(filter, owner) else null
            }
            notifyFailure?.invoke()
            settlePart()
        }
        store.retry(filter, owner)
        val wireId = transport.subscribeWithId(msg, onError = onError) { subId, ev ->
            // An event over the socket's limit, never held: a stand-in came instead ([HaOversize]).
            if (HaOversize.isStandIn(ev)) return@subscribeWithId oversized(filter, owner, gen, subId, snapshot = first.get(), settleParent = ::settlePart)
            var didFirst = false
            try {
                storeWriteLock.locked {
                    // Checked under the lock close() takes: a closed client never writes to the (shared) store again.
                    if (closed.get() || entityOwner !== owner) return@subscribeWithId
                    val isFirst = first.getAndSet(false)
                    didFirst = isFirst
                    store.applyCompressedEvent(ev, snapshotScope = if (isFirst) filter else null)
                    if (isFirst) {
                        // A new subscription forgot what was answered: the guests' still is.
                        val theirs = guests.flatMapTo(LinkedHashSet()) { it.answered }
                        val accepted = store.markSnapshot(if (filter.isEmpty()) filter else filter + theirs, owner)
                        // One released since it was read: nobody follows it, so nothing is known of it.
                        store.forget(notFollowed(theirs))
                        if (accepted) viewSnapshots?.onViewSnapshot(filter)
                        onSnapshot(filter.ifEmpty { store.all().keys })
                    }
                }
            } finally {
                if (didFirst) settlePart()
            }
            onStates()
        }
        if (wireId <= 0 && settled.compareAndSet(false, true)) owner?.pending?.decrementAndGet()
        return wireId
    }

    /**
     * An event of subscription [subId], for [filter], came over the socket's limit ([HaOversize]). Home Assistant would
     * go on sending it every change, so it ends.
     *
     * A live change ([snapshot] false) leaves the store behind HA: the same entities are asked for again, and a new
     * snapshot puts it right (or comes over the limit itself). A first snapshot would come as large if asked again, so it
     * isn't:
     *
     * - Every entity: this Home Assistant's states are too large to follow at once ([everyEntityTooLarge]). The page
     *   follows what it followed before (the dashboard's entities, or none), and the client's listener sends the views
     *   that need every entity to HA's frontend ([onEveryEntityTooLarge]).
     * - Some (heavy attributes): asked for in two halves, each split again if it is still too large.
     * - One: no message carries it. Clear the stale reading. Since January the read failed. Older releases
     *   treated it as a missing entity.
     *
     * On the reader thread, as its event. Its subscriptions change under [entitySubLock], which close() drains ([drain]);
     * the store's write under [storeWriteLock] after it, never inside it.
     */
    private fun oversized(filter: Set<String>, owner: Owner?, gen: Int, subId: Int, snapshot: Boolean, settleParent: () -> Unit) {
        var tooLarge = false
        var missing = false
        var replacedWithParts = false
        entitySubLock.locked {
            val live = entitySubs
            // Replaced since, or the connection went: whatever followed it already unsubscribed it, or never will need to.
            if (closed.get() || entityOwner !== owner || live == null || live.gen != gen || subId !in live.ids) return
            transport.unsubscribe(subId)
            val left = live.ids - subId
            entitySubs = EntitySubs(gen, left, live.cover)
            val parts: List<Collection<String>> = when {
                !snapshot -> listOf(filter)
                filter.isEmpty() -> {
                    everyEntityTooLarge = true
                    tooLarge = true
                    everyEntity = false
                    activeEntityFilter = lastScope
                    priorityEntities = lastPriority
                    replaceEntitySubs()
                    followGuests()
                    emptyList()
                }
                filter.size == 1 -> {
                    missing = true
                    emptyList()
                }
                else -> filter.size.let { n -> listOf(filter.take(n / 2), filter.drop(n / 2)) }
            }
            if (parts.isNotEmpty()) {
                val ids = ArrayList(left)
                for (part in parts) {
                    val id = subscribeEntityPart(part.toCollection(LinkedHashSet()), owner, gen)
                    // Not sent: the connection is going, and the next one asks for everything again.
                    if (id <= 0) {
                        entitySubs = null
                        entityOwner = null
                        return
                    }
                    ids += id
                }
                entitySubs = EntitySubs(gen, ids, live.cover)
                replacedWithParts = true
            }
        }
        if (replacedWithParts) settleParent()
        if (missing) {
            storeWriteLock.locked {
                if (closed.get() || entityOwner !== owner) return
                // Retire the previous answer before a listener sees the state disappear.
                val failed = separateFailures()
                val notifyFailure = if (failed) recordFailure(filter, owner) else null
                store.applyCompressedEvent(JSONObject().put("r", JSONArray(filter.toList())))
                if (failed) notifyFailure?.invoke() else store.markSnapshot(filter, owner)
            }
            settleParent()
        }
        if (tooLarge) onEveryEntityTooLarge()
    }

    /**
     * Waits out a change to the subscriptions in progress ([oversized] on the reader thread). The client's close() calls
     * it once `closed` is set, outside [storeWriteLock]: none lands after close() returns, and none starts after it.
     */
    fun drain() = entitySubLock.locked {}
}
