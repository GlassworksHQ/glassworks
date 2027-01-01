/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.os.Build
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.SocketConnector
import dev.glassworks.platform.HttpsTrust
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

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

    /** A TCP (and for `https://`, TLS-handshaked) socket opened in parallel with `/auth/token`; zero application bytes sent. */
    class Preconnected(val plain: Socket, val tls: SSLSocket?) {
        fun close() {
            runCatching { tls?.close() }
            runCatching { plain.close() }
        }
    }

    private class PreconnectTask(
        val host: String,
        val port: Int,
        val secure: Boolean,
        val discarded: AtomicBoolean,
        val future: FutureTask<Preconnected?>,
    )

    private val preconnect = AtomicReference<PreconnectTask?>(null)

    /**
     * Opens TCP (and TLS for `https://`) to [base] in the background while `/auth/token` is in flight. Sends no HTTP or
     * WebSocket bytes; the socket stays bound to [on] and re-verifies [check] before use.
     */
    internal fun startPreconnect() {
        val uri = runCatching { URI(base) }.getOrNull() ?: return
        val secure = when (uri.scheme?.lowercase()) {
            "http" -> false
            "https" -> true
            else -> return
        }
        val host = uri.host?.removeSurrounding("[", "]") ?: return
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val discarded = AtomicBoolean(false)
        val future = FutureTask<Preconnected?> {
            if (discarded.get()) return@FutureTask null
            var plain: Socket? = null
            var ssl: SSLSocket? = null
            try {
                plain = connect(host, port, PRECONNECT_TIMEOUT_MS)
                plain.tcpNoDelay = true
                if (discarded.get()) { runCatching { plain.close() }; return@FutureTask null }
                if (secure) {
                    val factory = HttpsTrust.sockets ?: SSLSocketFactory.getDefault() as SSLSocketFactory
                    ssl = factory.createSocket(plain, host, port, true) as SSLSocket
                    if (Build.VERSION.SDK_INT >= 24) {
                        ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    }
                    ssl.soTimeout = PRECONNECT_TIMEOUT_MS
                    ssl.startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                        throw IOException("certificate doesn't match $host")
                    }
                }
                if (discarded.get()) {
                    runCatching { ssl?.close() }
                    runCatching { plain.close() }
                    return@FutureTask null
                }
                Preconnected(plain, ssl)
            } catch (_: Exception) {
                runCatching { ssl?.close() }
                runCatching { plain?.close() }
                null
            }
        }
        val task = PreconnectTask(host, port, secure, discarded, future)
        if (preconnect.compareAndSet(null, task)) {
            Thread(future, "pocket-ws-preconnect").apply { isDaemon = true; start() }
        }
    }

    /** Claims the one-shot preconnected socket for ([host], [port], [secure]), or null if unavailable or mismatched. */
    fun takePreconnected(host: String, port: Int, secure: Boolean, timeoutMs: Int): Preconnected? {
        val task = preconnect.getAndSet(null) ?: return null
        if (task.host != host || task.port != port || task.secure != secure) {
            discard(task)
            return null
        }
        val ready = try {
            task.future.get(timeoutMs.toLong().coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            discard(task)
            return null
        } ?: return null
        return try {
            check()
            if (ready.plain.isClosed || ready.tls?.isClosed == true) {
                ready.close()
                null
            } else ready
        } catch (e: IOException) {
            ready.close()
            throw e
        }
    }

    /** Cancels any unused preconnected socket so no TCP/TLS connection leaks when auth fails or closes early. */
    fun closePreconnected() {
        preconnect.getAndSet(null)?.let(::discard)
    }

    private fun discard(task: PreconnectTask) {
        task.discarded.set(true)
        if (task.future.isDone && !task.future.isCancelled) {
            runCatching { task.future.get(0, TimeUnit.MILLISECONDS)?.close() }
        } else {
            task.future.cancel(true)
        }
    }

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
        const val PRECONNECT_TIMEOUT_MS = 8_000
    }
}
