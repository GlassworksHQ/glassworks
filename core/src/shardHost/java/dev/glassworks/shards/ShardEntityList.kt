/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.esphome.EspHomeLog
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Home Assistant's entities, by id with their names, for a shard setting's entity picker (`Setting.EntityPicker`). The
 * settings pages read [now] on the main thread, so it never waits: it gives what it last read for the sign-in now
 * ([scope]), or null before that first answer, and asks again in the background, one read at a time, once the list is
 * [maxAgeMs] old, or [retryMs] after a read that failed. A different sign-in (another account, another Home Assistant)
 * never sees the last one's list: it's dropped as soon as [scope] changes, and a read that finishes after the change is
 * thrown away.
 */
class ShardEntityList(
    private val read: () -> List<Pair<String, String>>?,
    private val scope: () -> Any? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMs: Long = 60_000L,
    private val retryMs: Long = 10_000L,
    private val inBackground: (Runnable) -> Unit = { Thread(it, "shard-entities").start() },
) {
    private class Cache(val scope: Any?, val entities: List<Pair<String, String>>)

    @Volatile private var last: Cache? = null
    @Volatile private var nextAt = Long.MIN_VALUE / 2
    private val asking = AtomicBoolean(false)

    /** Whether a read is under way: the pages say "Reading…" rather than "can't" while there's nothing yet. */
    val reading: Boolean get() = asking.get()

    /** What it last read for this sign-in, sorted by name, or null; asks again when it's due. Any thread. */
    fun now(): List<Pair<String, String>>? {
        val s = scope()
        if (last != null && last?.scope != s) {
            last = null
            nextAt = Long.MIN_VALUE / 2
        }
        if (clock() >= nextAt && asking.compareAndSet(false, true)) inBackground(Runnable { ask(s) })
        return last?.takeIf { it.scope == s }?.entities
    }

    /** [now]'s entities in [domains], every one when [domains] is empty. */
    fun inDomains(domains: List<String>): List<Pair<String, String>>? =
        now()?.filter { (id, _) -> domains.isEmpty() || id.substringBefore('.') in domains }

    // A read on a thread of its own: whatever it throws is logged and retried later, never the panel's crash.
    @Suppress("TooGenericExceptionCaught")
    private fun ask(s: Any?) {
        var ok = false
        try {
            val got = read()
            if (got != null) {
                // The sign-in changed while it read: that list is the old one's, kept by no one, and the new one's is due soon.
                if (scope() == s) {
                    last = Cache(s, got.sortedWith(compareBy({ it.second.lowercase() }, { it.first })))
                    ok = true
                }
            }
        } catch (e: IOException) {
            EspHomeLog.w("shard settings: Home Assistant's entities couldn't be read: ${e.message}")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: RuntimeException) {
            EspHomeLog.w("shard settings: reading Home Assistant's entities failed: $e", e)
        } finally {
            nextAt = clock() + if (ok) maxAgeMs else retryMs
            asking.set(false)
        }
    }

    companion object {
        /** None: a panel without Home Assistant (tests, previews). */
        val NONE = ShardEntityList({ null }, inBackground = { it.run() })

        private val gateway by lazy { HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { WsHaSocket.connect(it) } }

        /** Through the panel's own Home Assistant sign-in, as [HaPeers] reads, scoped to that sign-in. */
        fun signedIn(): ShardEntityList = ShardEntityList(
            read = read@{
                val auth = HaAuth.stored ?: return@read null
                val ready = CountDownLatch(1)
                var token: String? = null
                HaAuth.accessToken(false) { token = (it as? HaAuth.Access.Ok)?.accessToken; ready.countDown() }
                if (!ready.await(10, TimeUnit.SECONDS)) throw IOException("no Home Assistant access token in time")
                gateway.entityNames(auth.haBase, token ?: throw IOException("no Home Assistant access token"))
            },
            scope = { HaAuth.stored?.let { it.haBase to HaAuth.signInGeneration } },
        )
    }
}
