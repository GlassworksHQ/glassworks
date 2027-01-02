/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * Checks a Home Assistant access token that a browser brings from another panel's Manage page (#466): the
 * panel asks its own Home Assistant who the token belongs to (`auth/current_user`), and takes it only from an
 * administrator. No panel trusts another: each one asks Home Assistant itself, at the address it uses, and
 * only when that address is on the local network ([HaSignIn.isLocal]), as its own sign-in does.
 *
 * An administrator's answer is kept for [ttlMs] per token, so a page that reads and then changes a panel doesn't
 * make it ask Home Assistant each time; a sign-in ([check] with `fresh`) always asks. A token Home Assistant didn't
 * confirm is kept as refused for [refusedTtlMs]. One it turned away isn't asked about again for [goneTtlMs], by a sign-in
 * neither: it's over for good, and Home Assistant counts each try as a failed sign-in from the panel's address, which it
 * can ban. At most [maxAsking] questions to Home Assistant run at once,
 * so made-up tokens can't hold the panel's few web workers while Home Assistant is slow or down (verifier on #487).
 * Whether the address is local is decided once per [ttlMs] for each address, behind the same limit: deciding can
 * mean a name lookup (CodeRabbit on #487).
 * Only the token's SHA-256 is kept, in memory. The token never goes in a log.
 */
class HaTokenCheck(
    private val gateway: HaGateway,
    private val haBase: () -> String?,
    private val isLocal: (String) -> Boolean,
    private val monoMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ttlMs: Long = 60_000,
    private val refusedTtlMs: Long = 10_000,
    /** As long as an access token lasts: after that nobody holds a page open with it. */
    private val goneTtlMs: Long = 30 * 60_000,
    private val maxAsking: Int = 2,
    private val max: Int = 32,
    /** Its [maxAsking] slots; the Manage server passes the ones its other Home Assistant calls share. */
    private val asking: java.util.concurrent.Semaphore = java.util.concurrent.Semaphore(maxAsking),
) {
    sealed class Result {
        /** [haBase]: the Home Assistant address that confirmed [user]. */
        class Ok(val user: HaUser, val haBase: String) : Result()
        class NotAdmin(val name: String) : Result()
        /** The panel has no Home Assistant address, or one that isn't on the local network. */
        object NoHa : Result()
        /** No token, or one Home Assistant didn't confirm (unknown, expired, or Home Assistant didn't answer). */
        object Refused : Result()
        /** Home Assistant itself turned the token away: it's over, and asking again changes nothing. */
        object Gone : Result()
        /** [maxAsking] questions to Home Assistant are running already: try again in a moment. */
        object Busy : Result()
    }

    /**
     * What Home Assistant said for a token at [haBase]: whose it is, that it doesn't take it, or nothing. [seq]: when its
     * question to Home Assistant started, in the order of [started].
     */
    private class Known(val haBase: String, val who: WhoIs, val atMs: Long, val seq: Long) {
        val gone get() = who == WhoIs.Refused
    }

    private fun lasts(k: Known) = when (k.who) { is WhoIs.Known -> ttlMs; WhoIs.Refused -> goneTtlMs; WhoIs.NoAnswer -> refusedTtlMs }

    private val started = java.util.concurrent.atomic.AtomicLong()

    private val known = LinkedHashMap<String, Known>()

    /** The last address [isLocal] decided on, its answer, and when. */
    private class Local(val haBase: String, val local: Boolean, val atMs: Long)

    @Volatile private var local: Local? = null

    /**
     * [token] as Home Assistant answers for it now, or as it answered in the last [ttlMs] ([refusedTtlMs] for a
     * refusal). [fresh]: no yes from before counts, so a token revoked since can't start a sign-in, and one Home
     * Assistant didn't answer about can sign in once it's back. One it turned away stays [Result.Gone]. Still under the [maxAsking] limit.
     */
    fun check(token: String?, fresh: Boolean = false): Result {
        val t = token?.trim()
        if (t.isNullOrEmpty() || t.length > MAX_TOKEN || t.any { it.code <= 0x20 || it.code >= 0x7f }) return Result.Refused
        val base = haBase()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return Result.NoHa
        val now = monoMs()
        when (isLocalNow(base, now)) {
            null -> return Result.Busy
            false -> return Result.NoHa
            true -> Unit
        }
        val key = SessionStore.hash(t)
        // Again: deciding can take a name lookup's time, and an answer must not outlive its minute by that much.
        val checkedAt = monoMs()
        val before = synchronized(known) {
            known.entries.removeAll { checkedAt - it.value.atMs >= lasts(it.value) }
            known[key]?.takeIf { it.haBase == base && (!fresh || it.gone) }
        }
        val who = if (before != null) before.who else {
            if (!asking.tryAcquire()) return Result.Busy
            val seq = started.incrementAndGet()
            val u = try { gateway.whoIs(base, t) } finally { asking.release() }
            synchronized(known) {
                // A slower, older question for the same token must not replace a newer answer: a token refused
                // since (revoked) would pass for a minute on the old "yes" (CodeRabbit on #487).
                if ((known[key]?.seq ?: 0L) < seq) known[key] = Known(base, u, monoMs(), seq)
                while (known.size > max) known.remove(known.keys.first())
            }
            u
        }
        return when (who) {
            WhoIs.Refused -> Result.Gone
            WhoIs.NoAnswer -> Result.Refused
            is WhoIs.Known -> if (who.user.isAdmin) Result.Ok(who.user, base) else Result.NotAdmin(who.user.name)
        }
    }

    /** Another Home Assistant answers now: nothing the one before said counts. */
    fun forget() = synchronized(known) { known.clear() }

    /** Whether Home Assistant at [haBase] turned [token] away when it was last asked. */
    fun gone(token: String, haBase: String): Boolean =
        synchronized(known) { known[SessionStore.hash(token)]?.let { it.gone && it.haBase == haBase && monoMs() - it.atMs < goneTtlMs } == true }

    /** [isLocal] for [base], from the last [ttlMs]; else decided now under the [maxAsking] limit, or null when that's full. */
    private fun isLocalNow(base: String, now: Long): Boolean? {
        local?.takeIf { it.haBase == base && now - it.atMs < ttlMs }?.let { return it.local }
        if (!asking.tryAcquire()) return null
        return try {
            isLocal(base).also { local = Local(base, it, now) }
        } finally {
            asking.release()
        }
    }

    companion object {
        /** HA's access tokens are JWTs of a few hundred characters; anything far longer isn't one. */
        const val MAX_TOKEN = 4096

        /** The token in an `Authorization: Bearer …` header, or null. */
        fun bearer(header: String?): String? =
            header?.trim()?.takeIf { it.length > 7 && it.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true) }?.substring(7)?.trim()
    }
}
