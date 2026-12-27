/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/** Response from Glassworks Core's loopback Manage API. */
internal class ManageResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val headers: Map<String, String> = emptyMap(),
) {
    fun text(): String = String(body, Charsets.UTF_8)
}

/** Outcome of a loopback call to Core's Manage API. */
internal sealed class ManageCallResult {
    class Ok(val response: ManageResponse) : ManageCallResult()
    data object Timeout : ManageCallResult()
    class Unreachable(val code: String) : ManageCallResult()
}

/** Bridge to Glassworks Core's local Manage API. Implemented by [ManageApiClient] and fakes in unit tests. */
internal interface ManageBridge {
    fun get(path: String, query: Map<String, String> = emptyMap(), token: String): ManageCallResult
    fun postJson(
        path: String,
        jsonBody: String,
        token: String,
        extraHeaders: Map<String, String> = emptyMap(),
        maxBytes: Int = ManageApiClient.MAX_JSON_BYTES,
    ): ManageCallResult
}

/**
 * Loopback-only HTTP client for Glassworks Core's Manage API (`http://127.0.0.1:<port>/manage/api/`).
 *
 * Always binds authentication to `service = "mcp"` via [SERVICE_HEADER] and only forwards `gwc_...` client tokens,
 * never Home Assistant admin tokens. Redirects are disabled so tokens can never leave loopback.
 */
internal class ManageApiClient(
    private val managePort: Int = DEFAULT_MANAGE_PORT,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) : ManageBridge {

    override fun get(path: String, query: Map<String, String>, token: String): ManageCallResult =
        execute("GET", withQuery(path, query), token, null, emptyMap(), MAX_JSON_BYTES)

    override fun postJson(
        path: String,
        jsonBody: String,
        token: String,
        extraHeaders: Map<String, String>,
        maxBytes: Int,
    ): ManageCallResult = execute("POST", path, token, jsonBody.toByteArray(Charsets.UTF_8), extraHeaders, maxBytes)

    private fun execute(
        method: String,
        target: String,
        token: String,
        body: ByteArray?,
        extraHeaders: Map<String, String>,
        maxBytes: Int,
    ): ManageCallResult {
        if (!isClientToken(token)) return ManageCallResult.Unreachable("token_refused")
        if (!target.startsWith("/manage/api/")) return ManageCallResult.Unreachable("invalid_path")
        val conn = try {
            val url = URL("http", LOOPBACK_HOST, managePort, target)
            (url.openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("authorization", "$BEARER_SCHEME $token")
                setRequestProperty(SERVICE_HEADER, MCP_SERVICE)
                setRequestProperty("accept", "application/json,image/jpeg")
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json;charset=utf-8")
                    setFixedLengthStreamingMode(body.size)
                }
            }
        } catch (_: IOException) {
            return ManageCallResult.Unreachable("manage_unreachable")
        }

        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty()
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bytes = if (stream != null) readBounded(stream, maxBytes) else ByteArray(0)
            val headers = LinkedHashMap<String, String>()
            for ((k, values) in conn.headerFields) {
                if (k != null && !values.isNullOrEmpty()) headers[k.lowercase()] = values.first()
            }
            ManageCallResult.Ok(ManageResponse(status, contentType, bytes, headers))
        } catch (_: SocketTimeoutException) {
            ManageCallResult.Timeout
        } catch (_: ResponseTooLarge) {
            ManageCallResult.Unreachable("response_too_large")
        } catch (_: IOException) {
            ManageCallResult.Unreachable("manage_unreachable")
        } finally {
            conn.disconnect()
        }
    }

    private class ResponseTooLarge : IOException()

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray = stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw ResponseTooLarge()
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    private fun withQuery(path: String, query: Map<String, String>): String {
        if (query.isEmpty()) return path
        val encoded = query.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        return "$path?$encoded"
    }

    companion object {
        const val DEFAULT_MANAGE_PORT = 8099
        const val DEFAULT_CONNECT_TIMEOUT_MS = 2_000
        const val DEFAULT_READ_TIMEOUT_MS = 10_000
        const val MAX_JSON_BYTES = 1024 * 1024
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        const val SERVICE_HEADER = "X-Glassworks-Service"
        const val MCP_SERVICE = "mcp"
        const val TOKEN_PREFIX = "gwc_"
        const val MAX_TOKEN_LENGTH = 128
        private const val LOOPBACK_HOST = "127.0.0.1"
        val BEARER_SCHEME: String = "bearer".replaceFirstChar { it.uppercase() }

        fun isClientToken(token: String?): Boolean =
            token != null && token.startsWith(TOKEN_PREFIX) && token.length in (TOKEN_PREFIX.length + 1)..MAX_TOKEN_LENGTH &&
                token.none { it.isWhitespace() || it.isISOControl() }
    }
}
