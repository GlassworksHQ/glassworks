/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Looper
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.shard.Peer
import dev.glassworks.shard.PeerDirectory
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A shard's [PeerDirectory] (#2289): the states of Home Assistant sensors that start with `<shard id>-peer/`, read
 * through the panel's own sign-in as [HaPhotos] reads media, and nothing else of HA's states. Rate-limited like the
 * photos; never on the main thread.
 */
internal class HaPeers(
    shardId: String,
    private val rate: PhotoRate = PhotoRate(),
    private val read: (base: String, token: String, prefix: String) -> List<String>? = { base, token, prefix ->
        gateway.peerStates(base, token, prefix)
    },
) : PeerDirectory {
    override val prefix: String = "$shardId-peer/"

    override fun list(): List<Peer> {
        if (Looper.myLooper() == Looper.getMainLooper() || !rate.admit()) return emptyList()
        val auth = HaAuth.stored ?: return emptyList()
        val ready = CountDownLatch(1)
        var access: HaAuth.Access.Ok? = null
        HaAuth.accessToken(false) {
            access = it as? HaAuth.Access.Ok
            ready.countDown()
        }
        return try {
            if (!ready.await(10, TimeUnit.SECONDS)) return emptyList()
            val grant = access ?: return emptyList()
            if (auth != HaAuth.stored || grant.signIn != HaAuth.signInGeneration) return emptyList()
            read(auth.haBase, grant.accessToken, prefix).orEmpty().filter { it.startsWith(prefix) }.map(::Peer)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    }

    private companion object {
        val gateway by lazy { HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { WsHaSocket.connect(it) } }
    }
}
