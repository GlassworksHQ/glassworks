/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Least-privilege permissions for an enrolled local Manage API client (#4812).
 *
 * Scopes are additive and intentionally exclude physically-gated actions (reboot, factory reset, Wi-Fi, PIN, ADB,
 * third-party shard uploads, shard removal) and write-only credentials.
 */
enum class ManageScope(val wire: String) {
    /** Read-only capabilities, health, settings metadata/values (redacted), logs, diagnostics, shard diagnostics, backup. */
    DIAGNOSTICS("diagnostics"),

    /** Preview and apply allowed non-local-only settings changes through Core's shared validation and confirmation flow. */
    SETTINGS("settings"),

    /** Safe operational actions: reload dashboard, restart app, identify panel. Never reboot or factory reset. */
    ACTIONS("actions"),

    /** Check/install app updates and install/update official catalog shards. Never third-party uploads or removal. */
    SOFTWARE("software"),

    /** Capture screen snapshots (`POST /manage/api/screen`). Kept separate because dashboards may show private state. */
    SCREEN("screen"),
    ;

    companion object {
        val ALL: Set<ManageScope> = entries.toSet()

        fun fromWire(value: String): ManageScope? =
            entries.firstOrNull { it.wire == value.trim().lowercase() }

        /** Parses a list of scope names; returns null when empty or containing any unknown scope. */
        fun parse(values: Collection<String>): Set<ManageScope>? {
            if (values.isEmpty()) return null
            val out = LinkedHashSet<ManageScope>()
            for (v in values) {
                val scope = fromWire(v) ?: return null
                out += scope
            }
            return out.takeIf { it.isNotEmpty() }
        }
    }
}

/**
 * One enrolled local Manage API client, bound to this panel and its Home Assistant instance.
 *
 * Only the SHA-256 hash of its bearer token ([key]) is kept in memory and on disk — never the raw token.
 */
data class ManageClient(
    val key: String,
    val id: String,
    val name: String,
    val scopes: Set<ManageScope>,
    val service: String,
    val approvedBy: String,
    val createdMs: Long,
    val lastUsedMs: Long,
    val expiresMs: Long,
    val haBase: String?,
    /** Its tokens, when it signed in through [ManageOAuth]: they change while it stays the same client. Null for a lone token. */
    val oauth: OAuthGrant? = null,
) {
    fun has(scope: ManageScope): Boolean = scope in scopes

    fun json(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("scopes", JSONArray(scopes.map { it.wire }.sorted()))
        .put("service", service)
        .put("approved_by", approvedBy)
        .put("created_at", isoUtc(createdMs))
        .put("last_used_at", isoUtc(lastUsedMs))
        .put("expires_at", isoUtc(expiresMs))
}

/**
 * What a client that signed in through [ManageOAuth] holds: hashes only, never a token. Several access tokens may be
 * good at once, since two windows of one app can renew at the same moment. The last of [refresh] is the newest, the only
 * one that never runs out. [family]: what all its refresh tokens start with, so one that's no longer in [refresh] is
 * still known as this client's, however long ago it was replaced.
 */
data class OAuthGrant(val app: String, val family: String, val access: List<Token>, val refresh: List<Token>) {
    /** [untilMs]: when it runs out. A refresh token gets one shortly after its first use ([ClientStore.REUSE_MS]); until then it has none. */
    data class Token(val hash: String, val untilMs: Long)
}

/**
 * Persistent store of enrolled per-panel Manage API clients (`manage/clients.json`), modelled on [SessionStore].
 *
 * Tokens start with [TOKEN_PREFIX] so [ManageApi] verifies them locally without contacting Home Assistant (preserving
 * access during HA outages) and never forwards a panel client token to HA. Every client is bound to the panel's
 * normalized [haBase]: changing the panel's HA address invalidates clients created for the old address, and factory
 * reset ([revokeAll]) clears all clients. Thread-safe.
 */
class ClientStore(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val maxClients: Int = MAX_CLIENTS,
    /** The clock that no date change moves, for the short waits inside this process ([REUSE_MS]). */
    private val mono: () -> Long = clock,
) {
    sealed class Lookup {
        class Ok(val client: ManageClient) : Lookup()
        data object Expired : Lookup()
        data object Revoked : Lookup()
        data object AddressChanged : Lookup()
        class ServiceMismatch(val expected: String) : Lookup()
        data object Unknown : Lookup()
    }

    /** A new sign-in's or a renewal's tokens, handed out once. */
    class OAuthTokens(val access: String, val refresh: String, val client: ManageClient) {
        override fun toString() = "redacted"
    }

    /** How a renewal went. [Replayed]: the token had been used before, so the whole client is revoked. */
    sealed class Refreshed {
        class Ok(val tokens: OAuthTokens) : Refreshed()
        data object Refused : Refreshed()
        data object Replayed : Refreshed()
        data object NotSaved : Refreshed()
    }

    /** By the token's hash, or `oauth:<id>` for a client whose tokens change ([OAuthGrant]). */
    private val clients = LinkedHashMap<String, ManageClient>()
    /** Bounded sets of recently invalidated token hashes so retries keep returning distinct error codes. */
    private val recentlyRevoked = LinkedHashSet<String>()
    private val recentlyExpired = LinkedHashSet<String>()
    private val recentlyAddressChanged = LinkedHashSet<String>()
    /** Each client's newest refresh token and until when a replaced one still gets it ([refresh], on [mono]), by [ManageClient.key]. In RAM only. */
    private val newest = HashMap<String, Pair<String, Long>>()
    /** Until when each refresh token replaced in this process is still good, on [mono], by its hash. */
    private val replaced = HashMap<String, Long>()
    private var lastObservedHa: String? = null
    private var hasObservedHa = false

    init { load() }

    /**
     * Enrolls a new client for [haBase] and returns `(rawToken, client)`, or `null` if persisting to disk failed.
     * The raw token is returned once and never stored; only its SHA-256 hash is kept.
     */
    @Synchronized
    fun createOrNull(
        name: String,
        scopes: Set<ManageScope>,
        approvedBy: String,
        haBase: String?,
        ttlMs: Long = DEFAULT_TTL_MS,
        service: String = DEFAULT_SERVICE,
    ): Pair<String, ManageClient>? {
        val cleanName = sanitizeName(name)
        require(cleanName != null)
        require(scopes.isNotEmpty())
        val cleanService = sanitizeService(service)
        require(cleanService != null)
        val normalizedHa = normalizeHa(haBase)
        syncHaBase(normalizedHa)
        val now = clock()
        val boundedTtl = ttlMs.coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        val raw = TOKEN_PREFIX + randomToken(32)
        val client = ManageClient(
            key = SessionStore.hash(raw),
            id = randomToken(6),
            name = cleanName,
            scopes = scopes.toSet(),
            service = cleanService,
            approvedBy = approvedBy.trim().take(80).ifEmpty { "admin" },
            createdMs = now,
            lastUsedMs = now,
            expiresMs = now + boundedTtl,
            haBase = normalizedHa,
        )
        return if (add(client)) raw to client else null
    }

    /** Adds [client], the least recently used one going when there are too many. False, and nothing changed, when it couldn't be saved. */
    private fun add(client: ManageClient, instead: List<ManageClient> = emptyList()): Boolean {
        val before = LinkedHashMap(clients)
        for (c in instead) clients.remove(c.key)
        clients[client.key] = client
        while (clients.size > maxClients) clients.remove(clients.values.minByOrNull { it.lastUsedMs }!!.key)
        if (save()) return true
        clients.clear()
        clients.putAll(before)
        return false
    }

    /** A client that signed in through [ManageOAuth] as [app]: it takes the place of what that same app had before. Null when it couldn't be saved. */
    @Synchronized
    fun createOAuth(name: String, scopes: Set<ManageScope>, approvedBy: String, haBase: String?, service: String, app: String): OAuthTokens? {
        val normalizedHa = normalizeHa(haBase)
        syncHaBase(normalizedHa)
        val now = clock()
        val id = randomToken(6)
        val access = TOKEN_PREFIX + randomToken(32)
        val family = randomToken(FAMILY_BYTES)
        val refresh = REFRESH_PREFIX + family + randomToken(32)
        val client = ManageClient(
            key = "oauth:$id", id = id, name = name, scopes = scopes.toSet(), service = service, approvedBy = approvedBy.trim().take(80),
            createdMs = now, lastUsedMs = now, expiresMs = now + MAX_TTL_MS, haBase = normalizedHa,
            oauth = OAuthGrant(
                app, SessionStore.hash(family), listOf(OAuthGrant.Token(SessionStore.hash(access), now + ACCESS_TTL_MS)),
                listOf(OAuthGrant.Token(SessionStore.hash(refresh), Long.MAX_VALUE)),
            ),
        )
        val old = clients.values.filter { it.oauth?.app == app }
        if (!add(client, instead = old)) return null
        for (c in old) forgetTokens(c, recentlyRevoked)
        return OAuthTokens(access, refresh, client)
    }

    /**
     * New tokens for [app]'s [refresh] token, which then goes: it's good for [REUSE_MS] more, for another window that
     * renews at the same moment or an answer that got lost. That gets the same new refresh token, never one of its own: a
     * thief with one of its own could go on unnoticed for good. Used after that, someone else may have it, and the client
     * is revoked (OAuth 2.1, 4.3.1). A client in use never has to sign in again; one unused for [MAX_TTL_MS] does.
     */
    @Synchronized
    fun refresh(refresh: String, app: String, haBase: String?): Refreshed {
        if (!refresh.startsWith(REFRESH_PREFIX) || refresh.length != REFRESH_LENGTH) return Refreshed.Refused
        syncHaBase(normalizeHa(haBase))
        val hash = SessionStore.hash(refresh)
        val now = clock()
        val monoNow = mono()
        fun good(t: OAuthGrant.Token) = replaced[t.hash]?.let { monoNow < it } ?: (now < t.untilMs)
        val family = refresh.removePrefix(REFRESH_PREFIX).take(FAMILY_CHARS)
        val c = SessionStore.hash(family).let { f -> clients.values.firstOrNull { it.oauth?.family == f } } ?: return Refreshed.Refused
        val grant = c.oauth!!
        if (grant.app != app || now >= c.expiresMs) return Refreshed.Refused
        if (grant.refresh.none { it.hash == hash && good(it) }) {
            revoke(c.id)
            return Refreshed.Replayed
        }
        val access = TOKEN_PREFIX + randomToken(32)
        newest.values.removeAll { monoNow >= it.second }
        // Null for the newest itself, and for a replaced one when the app restarted since: that makes a new one too, and
        // the one it takes the place of has [REUSE_MS] left like any other.
        val same = newest[c.key]?.first?.takeIf { hash != grant.refresh.last().hash }
        val next = same ?: REFRESH_PREFIX + family + randomToken(32)
        val stillGood = grant.refresh.filter(::good)
        val live = grant.access.filter { now < it.untilMs } + OAuthGrant.Token(SessionStore.hash(access), now + ACCESS_TTL_MS)
        val renewed = c.copy(
            lastUsedMs = now, expiresMs = now + MAX_TTL_MS,
            oauth = grant.copy(
                access = live.takeLast(MAX_LIVE_TOKENS),
                // Past the limit the oldest goes, and counts as used too late.
                refresh = if (same != null) stillGood else
                    (stillGood.map { it.copy(untilMs = minOf(it.untilMs, now + REUSE_MS)) } + OAuthGrant.Token(SessionStore.hash(next), Long.MAX_VALUE)).takeLast(MAX_LIVE_TOKENS),
            ),
        )
        clients[c.key] = renewed
        if (!save()) {
            clients[c.key] = c
            return Refreshed.NotSaved
        }
        if (same == null) {
            val until = monoNow + REUSE_MS
            newest[c.key] = next to until
            for (t in stillGood) replaced[t.hash] = minOf(replaced[t.hash] ?: until, until)
        }
        for (t in grant.refresh) if (renewed.oauth!!.refresh.none { it.hash == t.hash }) replaced.remove(t.hash)
        for (t in live.dropLast(MAX_LIVE_TOKENS)) remember(recentlyExpired, t.hash)
        return Refreshed.Ok(OAuthTokens(access, next, renewed))
    }

    /** Every token hash of [c] goes to [set], so a retry still hears why. */
    private fun forgetTokens(c: ManageClient, set: LinkedHashSet<String>) {
        newest.remove(c.key)
        if (c.oauth == null) return remember(set, c.key)
        for (t in c.oauth.access) remember(set, t.hash)
        for (t in c.oauth.refresh) replaced.remove(t.hash)
    }

    /** Enrolls a new client for [haBase] (throws if persistence fails; API callers use [createOrNull]). */
    @Synchronized
    fun create(
        name: String,
        scopes: Set<ManageScope>,
        approvedBy: String,
        haBase: String?,
        ttlMs: Long = DEFAULT_TTL_MS,
        service: String = DEFAULT_SERVICE,
    ): Pair<String, ManageClient> =
        createOrNull(name, scopes, approvedBy, haBase, ttlMs, service) ?: error("Could not persist client")

    /** Observes [haBase] and invalidates any clients bound to a previous address. Returns true if the address changed. */
    @Synchronized
    fun syncHaBase(haBase: String?): Boolean {
        val normalized = normalizeHa(haBase)
        val changed = hasObservedHa && lastObservedHa != normalized
        hasObservedHa = true
        lastObservedHa = normalized
        val removed = endOthers(normalized)
        return changed || removed
    }

    /** Verifies a bearer [token] locally for [haBase] and optional [requiredService]. */
    @Synchronized
    fun lookup(token: String?, haBase: String?, requiredService: String? = null): Lookup {
        if (token.isNullOrEmpty() || !token.startsWith(TOKEN_PREFIX) || token.length > MAX_TOKEN_LENGTH) return Lookup.Unknown
        val hash = SessionStore.hash(token)
        val normalizedHa = normalizeHa(haBase)
        val existing = clients[hash] ?: clients.values.firstOrNull { c -> c.oauth?.access?.any { it.hash == hash } == true }
        if (existing != null && existing.haBase != normalizedHa) {
            syncHaBase(normalizedHa)
            return Lookup.AddressChanged
        }
        syncHaBase(normalizedHa)
        if (hash in recentlyRevoked) return Lookup.Revoked
        if (hash in recentlyAddressChanged) return Lookup.AddressChanged
        if (hash in recentlyExpired) return Lookup.Expired
        val client = existing ?: return Lookup.Unknown
        val now = clock()
        if (now >= client.expiresMs) {
            clients.remove(client.key)
            forgetTokens(client, recentlyExpired)
            save()
            return Lookup.Expired
        }
        // Only this access token ran out: the client renews it.
        if (client.oauth != null && now >= client.oauth.access.first { it.hash == hash }.untilMs) return Lookup.Expired
        if (requiredService != null && client.service != requiredService) {
            return Lookup.ServiceMismatch(client.service)
        }
        val updated = client.copy(lastUsedMs = now)
        clients[client.key] = updated
        if (now - client.lastUsedMs > LAST_USED_SAVE_MS) save()
        return Lookup.Ok(updated)
    }

    /** Active non-expired clients for [haBase], most recently used first. */
    @Synchronized
    fun list(haBase: String?): List<ManageClient> {
        val normalizedHa = normalizeHa(haBase)
        syncHaBase(normalizedHa)
        val now = clock()
        val expired = clients.values.filter { now >= it.expiresMs }
        if (expired.isNotEmpty()) {
            for (c in expired) {
                clients.remove(c.key)
                forgetTokens(c, recentlyExpired)
            }
            save()
        }
        return clients.values.sortedByDescending { it.lastUsedMs }
    }

    /** Revokes client [id] immediately in memory and on disk. */
    @Synchronized
    fun revoke(id: String): SessionStore.Revoked {
        val target = clients.values.firstOrNull { it.id == id } ?: return SessionStore.Revoked.NONE
        clients.remove(target.key)
        forgetTokens(target, recentlyRevoked)
        return if (saveOrDelete()) SessionStore.Revoked.DONE else SessionStore.Revoked.NOT_SAVED
    }

    /** Revokes every enrolled client (factory reset). */
    @Synchronized
    fun revokeAll(): Pair<Set<String>, SessionStore.Revoked> {
        val ids = clients.values.mapTo(HashSet()) { it.id }
        for (c in clients.values) forgetTokens(c, recentlyRevoked)
        clients.clear()
        return ids to if (saveOrDelete()) SessionStore.Revoked.DONE else SessionStore.Revoked.NOT_SAVED
    }

    private fun remember(set: LinkedHashSet<String>, hash: String) {
        set += hash
        while (set.size > MAX_REVOKED_MEMORY) set.remove(set.first())
    }

    private fun endOthers(normalizedHa: String?): Boolean {
        val removed = clients.values.filter { it.haBase != normalizedHa }
        if (removed.isEmpty()) return false
        for (c in removed) {
            clients.remove(c.key)
            forgetTokens(c, recentlyAddressChanged)
        }
        saveOrDelete()
        return true
    }

    private fun saveOrDelete(): Boolean {
        if (save()) return true
        val f = file ?: return true
        return runCatching { !f.exists() || f.delete() }.getOrDefault(false)
    }

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            val now = clock()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val rawScopes = o.optJSONArray("scopes") ?: continue
                val scopeNames = (0 until rawScopes.length()).mapNotNull { rawScopes.optString(it).ifEmpty { null } }
                val scopes = ManageScope.parse(scopeNames) ?: continue
                val client = ManageClient(
                    key = o.getString("key"),
                    id = o.getString("id"),
                    name = o.getString("name"),
                    scopes = scopes,
                    service = o.optString("service").ifEmpty { DEFAULT_SERVICE },
                    approvedBy = o.optString("approvedBy").ifEmpty { "admin" },
                    createdMs = o.getLong("created"),
                    lastUsedMs = o.getLong("used"),
                    expiresMs = o.getLong("expires"),
                    haBase = o.optString("ha").ifEmpty { null },
                    oauth = o.optJSONObject("oauth")?.let { g -> OAuthGrant(g.getString("app"), g.getString("family"), tokens(g.getJSONArray("access")), tokens(g.getJSONArray("refresh"))) },
                )
                if (now < client.expiresMs) clients[client.key] = client
            }
        } catch (_: Exception) {
            clients.clear()
        }
    }

    private fun json(tokens: List<OAuthGrant.Token>) = JSONArray(tokens.map { JSONObject().put("hash", it.hash).put("until", it.untilMs) })

    private fun tokens(a: JSONArray) = (0 until a.length()).map { i -> a.getJSONObject(i).let { OAuthGrant.Token(it.getString("hash"), it.getLong("until")) } }

    private fun save(): Boolean {
        if (!write()) return false
        // A client that's gone leaves no token behind in RAM. Only once that's saved: [add] brings it back otherwise.
        newest.keys.retainAll(clients.keys)
        return true
    }

    private fun write(): Boolean {
        val f = file ?: return true
        val arr = JSONArray()
        for (c in clients.values) {
            arr.put(
                JSONObject()
                    .put("key", c.key)
                    .put("id", c.id)
                    .put("name", c.name)
                    .put("scopes", JSONArray(c.scopes.map { it.wire }))
                    .put("service", c.service)
                    .put("approvedBy", c.approvedBy)
                    .put("created", c.createdMs)
                    .put("used", c.lastUsedMs)
                    .put("expires", c.expiresMs)
                    .put("ha", c.haBase ?: "")
                    .also { o -> c.oauth?.let { g -> o.put("oauth", JSONObject().put("app", g.app).put("family", g.family).put("access", json(g.access)).put("refresh", json(g.refresh))) } },
            )
        }
        return writeSynced(f, arr.toString().toByteArray())
    }

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    companion object {
        const val TOKEN_PREFIX = "gwc_"
        const val REFRESH_PREFIX = "gwr_"
        const val DEFAULT_SERVICE = "manage-api"
        const val MIN_TTL_MS = 5 * 60_000L
        const val DEFAULT_TTL_MS = 30L * 24 * 3600 * 1000
        const val MAX_TTL_MS = 90L * 24 * 3600 * 1000
        const val MAX_CLIENTS = 32

        /** How long an access token from [createOAuth] or [refresh] lasts, and a refresh token after its first use. */
        const val ACCESS_TTL_MS = 3600_000L
        const val REUSE_MS = 60_000L
        private const val MAX_LIVE_TOKENS = 8
        private const val FAMILY_BYTES = 16
        private const val FAMILY_CHARS = 22
        private const val REFRESH_LENGTH = REFRESH_PREFIX.length + FAMILY_CHARS + 43
        private const val MAX_TOKEN_LENGTH = 128
        private const val LAST_USED_SAVE_MS = 3600_000L
        private const val MAX_REVOKED_MEMORY = 64
        private val SERVICE = Regex("^[a-z][a-z0-9._-]{0,31}$")

        fun isClientToken(token: String?): Boolean = token != null && token.startsWith(TOKEN_PREFIX)

        fun normalizeHa(haBase: String?): String? = haBase?.trim()?.trimEnd('/')?.ifEmpty { null }

        fun sanitizeName(raw: String?): String? {
            val clean = raw.orEmpty().replace(Regex("\\s+"), " ").trim()
            if (clean.isEmpty() || clean.length > 64 || clean.any { it.isISOControl() }) return null
            return clean
        }

        fun sanitizeService(raw: String?): String? {
            val clean = raw?.trim()?.lowercase()?.ifEmpty { DEFAULT_SERVICE } ?: DEFAULT_SERVICE
            return clean.takeIf { SERVICE.matches(it) }
        }
    }
}

/**
 * In-memory pending client enrollment requests awaiting explicit owner approval on Manage → Security (#4812).
 *
 * Clients initiate a request with their display name and requested scopes, receive a short verification code and a
 * secret poll token, and poll until the owner approves or denies the request on the panel's Security page. Approved
 * tokens are delivered once and immediately cleared from memory.
 */
class PendingEnrollments(
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val ttlMs: Long = ENROLL_TTL_MS,
    private val pickupMs: Long = PICKUP_TTL_MS,
    private val maxPending: Int = MAX_PENDING,
) {
    enum class State { PENDING, APPROVED, DENIED }

    data class PublicRequest(
        val id: String,
        val name: String,
        val scopes: Set<ManageScope>,
        val service: String,
        val ttlMs: Long,
        val verificationCode: String,
        val remote: String,
        val createdMs: Long,
        val expiresMs: Long,
    )

    private class Entry(
        val id: String,
        val pollHash: String,
        val name: String,
        val scopes: Set<ManageScope>,
        val service: String,
        val ttlMs: Long,
        val verificationCode: String,
        val remote: String,
        val createdMs: Long,
        var expiresMs: Long,
        var state: State = State.PENDING,
        var issuedClient: ManageClient? = null,
        var issuedToken: String? = null,
        var revokeOrphan: (() -> Unit)? = null,
    )

    sealed class PollResult {
        class Pending(val expiresMs: Long) : PollResult()
        class Approved(val client: ManageClient, val token: String) : PollResult()
        data object Denied : PollResult()
        data object Expired : PollResult()
        data object Unauthorized : PollResult()
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** Starts a new pending enrollment request. Returns `(publicRequest, pollToken)`, or `null` if full of approved entries awaiting pickup. */
    @Synchronized
    fun start(
        name: String,
        scopes: Set<ManageScope>,
        ttlMs: Long,
        service: String,
        remote: String,
    ): Pair<PublicRequest, String>? {
        prune()
        while (entries.size >= maxPending) {
            // Never evict APPROVED entries awaiting one-shot token pickup: drop DENIED first, then oldest PENDING.
            val victim = entries.values.filter { it.state == State.DENIED }.minByOrNull { it.createdMs }
                ?: entries.values.filter { it.state == State.PENDING }.minByOrNull { it.createdMs }
                ?: return null
            entries.remove(victim.id)
        }
        val now = clock()
        val id = randomToken(12)
        val pollToken = randomToken(24)
        val code = verificationCode()
        val entry = Entry(
            id = id,
            pollHash = SessionStore.hash(pollToken),
            name = name,
            scopes = scopes.toSet(),
            service = service,
            ttlMs = ttlMs.coerceIn(ClientStore.MIN_TTL_MS, ClientStore.MAX_TTL_MS),
            verificationCode = code,
            remote = remote,
            createdMs = now,
            expiresMs = now + this.ttlMs,
        )
        entries[id] = entry
        return entry.toPublic() to pollToken
    }

    /** Pending requests awaiting owner decision on Manage → Security. */
    @Synchronized
    fun pending(): List<PublicRequest> {
        prune()
        return entries.values.filter { it.state == State.PENDING }.sortedByDescending { it.createdMs }.map { it.toPublic() }
    }

    /** Owner approved [requestId]; issues a scoped client in [store] and holds the raw token briefly for one-shot pickup. */
    @Synchronized
    fun approve(
        requestId: String,
        store: ClientStore,
        approvedBy: String,
        haBase: String?,
        scopesOverride: Set<ManageScope>? = null,
    ): ManageClient? {
        prune()
        val entry = entries[requestId]?.takeIf { it.state == State.PENDING } ?: return null
        val granted = scopesOverride?.takeIf { it.isNotEmpty() } ?: entry.scopes
        val (raw, client) = store.createOrNull(entry.name, granted, approvedBy, haBase, entry.ttlMs, entry.service) ?: return null
        entry.state = State.APPROVED
        entry.issuedClient = client
        entry.issuedToken = raw
        entry.revokeOrphan = { store.revoke(client.id) }
        entry.expiresMs = clock() + pickupMs
        return client
    }

    /** Owner denied [requestId]. */
    @Synchronized
    fun deny(requestId: String): PublicRequest? {
        prune()
        val entry = entries[requestId]?.takeIf { it.state == State.PENDING } ?: return null
        entry.state = State.DENIED
        entry.expiresMs = clock() + pickupMs
        return entry.toPublic()
    }

    /** Client polls for approval status using its secret [pollToken]. Approved token is delivered once and cleared. */
    @Synchronized
    fun poll(requestId: String, pollToken: String): PollResult {
        val now = clock()
        val entry = entries[requestId] ?: return PollResult.Expired
        if (!MessageDigest.isEqual(SessionStore.hash(pollToken).toByteArray(), entry.pollHash.toByteArray())) {
            return PollResult.Unauthorized
        }
        if (now >= entry.expiresMs) {
            entries.remove(requestId)
            if (entry.state == State.APPROVED) entry.revokeOrphan?.invoke()
            return PollResult.Expired
        }
        return when (entry.state) {
            State.PENDING -> PollResult.Pending(entry.expiresMs)
            State.DENIED -> {
                entries.remove(requestId)
                PollResult.Denied
            }
            State.APPROVED -> {
                val client = entry.issuedClient
                val token = entry.issuedToken
                entries.remove(requestId)
                if (client != null && token != null) PollResult.Approved(client, token) else PollResult.Expired
            }
        }
    }

    /** Clears all pending requests (on factory reset or HA address change), revoking any uncollected approved clients. */
    @Synchronized
    fun clear() {
        val orphans = entries.values.filter { it.state == State.APPROVED }.mapNotNull { it.revokeOrphan }
        entries.clear()
        orphans.forEach { it() }
    }

    private fun prune() {
        val now = clock()
        val expired = entries.values.filter { now >= it.expiresMs }
        for (e in expired) {
            entries.remove(e.id)
            if (e.state == State.APPROVED) e.revokeOrphan?.invoke()
        }
    }

    private fun Entry.toPublic() = PublicRequest(id, name, scopes, service, ttlMs, verificationCode, remote, createdMs, expiresMs)

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /** Six unambiguous uppercase characters (`ABC-DEF`) for human comparison between client and Manage → Security. */
    private fun verificationCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val out = CharArray(7)
        for (i in 0 until 6) out[if (i < 3) i else i + 1] = chars[random.nextInt(chars.length)]
        out[3] = '-'
        return String(out)
    }

    companion object {
        const val ENROLL_TTL_MS = 10 * 60_000L
        const val PICKUP_TTL_MS = 2 * 60_000L
        const val MAX_PENDING = 16
    }
}

internal fun isoUtc(ms: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).apply {
        timeZone = java.util.TimeZone.getTimeZone("UTC")
    }.format(java.util.Date(ms))
