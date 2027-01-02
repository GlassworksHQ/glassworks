/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.platform.HttpsTrust
import dev.glassworks.platform.Platform
import java.io.IOException
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.withLock

/**
 * One connection made before it's needed ([HomeConnection.startPreconnect]), with the same checks as any other and nothing sent
 * on it. It has one end: somebody takes it, or it closes. It closes by itself [keepMs] after it was made, as a token can get
 * lost on its way to whoever would connect with it.
 */
class EarlySocket internal constructor(
    internal val host: String,
    internal val port: Int,
    internal val secure: Boolean,
    private val keepMs: Long,
    private val connect: () -> Socket,
) {
    /** [tls] has done its handshake, over [plain]. */
    class Open(val plain: Socket, val tls: SSLSocket?) {
        fun close() {
            runCatching { tls?.close() }
            runCatching { plain.close() }
        }
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // Under [lock].
    private var open: Open? = null
    private var made = false
    private var over = false

    internal fun start(timeoutMs: Int) {
        Thread({
            made(runCatching { make(timeoutMs) }.getOrNull())
            lock.withLock {
                var left = TimeUnit.MILLISECONDS.toNanos(keepMs)
                while (!over && open != null && left > 0) left = changed.awaitNanos(left)
            }
            close()
        }, "pocket-ws-preconnect").apply { isDaemon = true }.start()
    }

    private fun made(socket: Open?) = lock.withLock {
        made = true
        if (over) socket?.close() else open = socket
        changed.signalAll()
    }

    /** The connection, once. Waits up to [timeoutMs] for it, and after that nobody gets it. */
    internal fun take(timeoutMs: Long): Open? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!made && !over && left > 0) left = changed.awaitNanos(left)
        over = true
        changed.signalAll()
        open.also { open = null }
    }

    internal fun close() = lock.withLock {
        over = true
        open?.close()
        open = null
        changed.signalAll()
    }

    private fun make(timeoutMs: Int): Open {
        val plain = connect()
        try {
            plain.tcpNoDelay = true
            return Open(plain, if (secure) handshake(plain, timeoutMs) else null)
        } catch (e: IOException) {
            runCatching { plain.close() }
            throw e
        }
    }

    /** As [dev.glassworks.sendspin.WsClient] does it: the same certificates, and the name checked on every Android. */
    private fun handshake(plain: Socket, timeoutMs: Int): SSLSocket {
        val factory = HttpsTrust.sockets ?: SSLSocketFactory.getDefault() as SSLSocketFactory
        val tls = factory.createSocket(plain, host, port, true) as SSLSocket
        Platform.checkHostInHandshake(tls)
        tls.soTimeout = timeoutMs
        tls.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) throw IOException("certificate doesn't match $host")
        return tls
    }

    internal companion object {
        /** Longer than a token request can take: its connect and its read ([dev.glassworks.auth.HaAuth.TOKEN_READ_TIMEOUT_MS]). */
        const val KEEP_MS = 30_000L
    }
}
