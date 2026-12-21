package dev.glassworks.auth

import dev.glassworks.net.HappyEyeballs
import java.io.IOException
import java.net.URI

/** One Home Assistant websocket connection, as the Home Assistant clients use it (a fake in tests). */
interface HaSocket {
    fun send(text: String)
    /** The next text message, or null when the connection closed. */
    fun receive(): String?
    fun close()
}

object HaWebSocket {
    /** `http://h:8123/x` becomes `ws://h:8123/api/websocket`, `https://...` becomes `wss://...`; null if not http(s). */
    fun url(haBase: String): String? {
        val origin = OAuth.origin(haBase) ?: return null
        val u = URI(origin)
        val scheme = if (u.scheme == "https") "wss" else "ws"
        return "$scheme://${u.rawAuthority}/api/websocket"
    }
}

/** [HaSocket] over the kiosk's own RFC 6455 client (ws:// and wss://). */
class WsHaSocket private constructor(private val ws: dev.glassworks.sendspin.WsClient) : HaSocket {
    override fun send(text: String) = ws.sendText(text)

    override fun receive(): String? {
        while (true) {
            val m = ws.receive() ?: return null
            if (m.text) return m.data.toString(Charsets.UTF_8)
        }
    }

    override fun close() = ws.close()

    companion object {
        /** Connects as a browser does ([HappyEyeballs]), so an IPv6 address the panel can't reach doesn't stall it. */
        @Throws(IOException::class)
        fun connect(
            url: String,
            connector: HappyEyeballs = HappyEyeballs(),
            connectTimeoutMs: Int = 8_000,
            readTimeoutMs: Int = 15_000,
        ): WsHaSocket =
            WsHaSocket(dev.glassworks.sendspin.WsClient.connect(url, connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs, openSocket = connector::connect))
    }
}
