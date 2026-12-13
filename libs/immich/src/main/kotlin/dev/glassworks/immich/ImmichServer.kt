/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * An Immich server's address as someone typed it, checked: `https://` anywhere, and plain `http://` only to a server on
 * the local network (a private or link-local address, or a `.local` name), where an API key over plain HTTP stays on
 * that network. Its API is at [api] (`<base>/api`).
 *
 * [parse] takes what people paste: `https://photos.example.com`, `https://photos.example.com/`, the same with `/api`
 * at the end, or `http://192.168.1.20:2283`.
 */
public class ImmichServer private constructor(
    /** The server's address without a trailing `/` or `/api`, as the Immich web app is at. */
    public val base: String,
    /** The host, lowercase: a redirect to any other host is refused ([ImmichClient]). */
    public val host: String,
    /** Plain HTTP: the API key travels unencrypted on the local network, and a settings page says so. */
    public val plainHttp: Boolean,
) {
    /** The API's root, `<base>/api`. */
    public val api: String get() = "$base/api"

    /** [base]. */
    override fun toString(): String = base

    /** Parsing and checking addresses. */
    public companion object {
        /** The longest address taken. */
        public const val MAX_LENGTH: Int = 2048

        /**
         * [raw] as a server address, or null when it isn't one this library talks to: not `http(s)`, no host, a user
         * name or password in it, a query or fragment, or plain `http` to a host that isn't local ([isLocal]).
         * [resolve] looks up a name's addresses; only a `.local` name is local without one.
         */
        public fun parse(raw: String, resolve: (String) -> List<InetAddress> = { emptyList() }): ImmichServer? {
            val text = raw.trim()
            if (text.isEmpty() || text.length > MAX_LENGTH || text.any { it.isWhitespace() || it.code < 0x20 }) return null
            val uri = try { URI(text) } catch (_: Exception) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http") return null
            val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() } ?: return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            if (scheme == "http" && !isLocal(host, resolve)) return null
            val path = (uri.rawPath ?: "").trimEnd('/').removeSuffix("/api").trimEnd('/')
            val port = if (uri.port == -1) "" else ":${uri.port}"
            val hostPart = if (':' in host) "[$host]" else host
            return ImmichServer("$scheme://$hostPart$port$path", host, plainHttp = scheme == "http")
        }

        /**
         * Whether [host] is on the local network: a `.local` name, `localhost`, or an address (written, or every one [resolve]
         * gives) that is private, link-local or loopback.
         */
        public fun isLocal(host: String, resolve: (String) -> List<InetAddress> = { emptyList() }): Boolean {
            val h = host.lowercase().trimEnd('.')
            // `localhost` is loopback by definition (RFC 6761), as `.local` names are local by theirs.
            if (h.endsWith(".local") || h == "localhost" || h.endsWith(".localhost")) return true
            val written = literal(h)
            if (written != null) return local(written)
            val all = try { resolve(h) } catch (_: Exception) { emptyList() }
            return all.isNotEmpty() && all.all(::local)
        }

        /** [host] as an IP address when it's written as one; never a lookup. */
        private fun literal(host: String): InetAddress? {
            val v4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host)
            if (v4 != null) {
                val bytes = v4.groupValues.drop(1).map { it.toInt() }
                if (bytes.any { it > 255 }) return null
                return InetAddress.getByAddress(bytes.map { it.toByte() }.toByteArray())
            }
            if (':' !in host || !host.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' || it == '%' }) return null
            return try { InetAddress.getByName(host) } catch (_: Exception) { null }
        }

        private fun local(a: InetAddress): Boolean = when (a) {
            is Inet4Address -> a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress ||
                // 100.64.0.0/10, shared address space (carrier-grade NAT, Tailscale): not the internet either.
                (a.address[0].toInt() and 0xFF == 100 && (a.address[1].toInt() and 0xC0) == 64)
            // fc00::/7, unique local; fe80::/10, link-local.
            is Inet6Address -> a.isLinkLocalAddress || a.isLoopbackAddress || (a.address[0].toInt() and 0xFE) == 0xFC
            else -> false
        }
    }
}
