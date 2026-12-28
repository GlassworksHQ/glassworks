/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.SocketConnector
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * One decision to send to [base] on [on]. Every DNS lookup and every racing socket uses that Android Network.
 * A VPN can change routes or its underlying Wi-Fi without changing its handle, so check again after slow steps.
 */
class HomeConnection internal constructor(
    context: Context,
    private val base: String,
    private val on: HomeNetwork,
    private val preferred: Boolean = false,
    private val allowed: () -> Boolean = { true },
) : SocketConnector {
    private val app = context.applicationContext

    fun check() {
        if (!on.any || on != HomeNetwork.now(app) || !allowed()) throw IOException("Home or network changed")
    }

    internal fun checkHttp(url: String) {
        if (!FrontendUrls.sameOrigin(base, url)) throw IOException("Another Home Assistant address")
        check()
    }

    fun checkSocket(url: String) {
        if (url != HaThreadClient.websocketUrl(base)) throw IOException("Another Home Assistant socket")
        check()
    }

    /** Only DNS or TCP failed, before TLS and before anything was sent. Never retry a refusal or failed certificate over http. */
    internal class Unreachable : IOException()

    override fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val network = on.active ?: throw IOException("No active network")
        check()
        return try {
            // HappyEyeballs starts its timer after DNS. A short manifest check has one budget for both.
            val start = System.nanoTime()
            val found = if (preferred) quickLookup(minOf(LOOKUP_MS, timeoutMs.toLong())) {
                network.getAllByName(host.removeSurrounding("[", "]")).toList()
            } else null
            val left = timeoutMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start).toInt()
            if (preferred && left <= 0) throw SocketTimeoutException("Home address lookup timed out")
            val connector = HappyEyeballs(
                resolve = { name -> found ?: network.getAllByName(name).toList() },
                connectOne = { socket, address, remaining ->
                    try { network.bindSocket(socket) } catch (e: IOException) { throw IOException("Cannot bind to network", e) }
                    check()
                    socket.connect(address, remaining)
                },
            )
            connector.connect(host, port, if (preferred) minOf(left, CONNECT_MS) else timeoutMs)
        } catch (e: IOException) {
            if (preferred && (e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SocketTimeoutException)) {
                check()
                throw Unreachable()
            }
            throw e
        } catch (e: SecurityException) {
            throw IOException("Network access denied", e)
        }
    }

    /** Android's synchronous DNS lookup has no timeout parameter. Only the lookup can outlive this wait. */
    private fun quickLookup(timeoutMs: Long, lookup: () -> List<InetAddress>): List<InetAddress> {
        val task = FutureTask { lookup() }
        Thread(task, "pocket-dns").apply { isDaemon = true; start() }
        return try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw SocketTimeoutException("Home address lookup timed out")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Home address lookup interrupted")
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException("Home address lookup failed", e)
        } finally {
            task.cancel(true)
        }
    }

    private companion object {
        const val LOOKUP_MS = 1_500L
        const val CONNECT_MS = 1_500
    }
}
