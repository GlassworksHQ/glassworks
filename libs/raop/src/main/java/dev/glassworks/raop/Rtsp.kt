package dev.glassworks.raop

import java.io.InputStream
import java.io.OutputStream
import java.util.TreeMap

/** One RTSP request from the sender. Header names are case-insensitive. [protocol] is `RTSP/1.0` or `HTTP/1.1`. */
internal class RtspRequest(
    val method: String,
    val uri: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val protocol: String = "RTSP/1.0",
) {
    fun header(name: String): String? = headers[name]
    val cseq: String? get() = headers["CSeq"]
    val contentType: String? get() = headers["Content-Type"]?.substringBefore(';')?.trim()
    val bodyText: String get() = String(body, Charsets.UTF_8)
}

internal class RtspResponse(var code: Int = 200, var reason: String = "OK") {
    val headers = linkedMapOf<String, String>()
    var body: ByteArray = ByteArray(0)
    operator fun set(name: String, value: String) { headers[name] = value }
}

/** RTSP/1.0 framing: request line, headers, blank line, then `Content-Length` bytes of body. */
internal object Rtsp {
    /** Longest header block or body we take: a cover image is the biggest thing a sender sends. */
    const val MAX_HEADER = 16 * 1024
    const val MAX_BODY = 4 * 1024 * 1024

    /**
     * Reads one request; null at end of stream. Throws [java.io.IOException] for a malformed one. With [allowHttp],
     * an `HTTP/1.x` request line is taken too: AirPlay 2 senders pair over HTTP/1.1 on the RTSP connection.
     */
    fun read(input: InputStream, allowHttp: Boolean = false): RtspRequest? {
        val head = readHead(input) ?: return null
        val lines = head.split("\r\n")
        // A lone CR or LF inside a line would reach the response, where CSeq is copied back.
        if (lines.any { l -> l.any { it == '\r' || it == '\n' } }) throw java.io.IOException("bare CR or LF")
        val parts = lines[0].split(' ')
        val http = allowHttp && parts.size >= 3 && (parts[2] == "HTTP/1.1" || parts[2] == "HTTP/1.0")
        if (parts.size < 3 || !(parts[2].startsWith("RTSP/") || http)) throw java.io.IOException("bad request line")
        val headers = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        for (l in lines.drop(1)) {
            if (l.isEmpty()) continue
            val c = l.indexOf(':')
            if (c <= 0) throw java.io.IOException("bad header")
            headers[l.substring(0, c).trim()] = l.substring(c + 1).trim()
        }
        // Absent means no body. A present one that isn't a number would leave the body to be read as a request.
        val len = headers["Content-Length"]?.let { it.toIntOrNull() ?: throw java.io.IOException("bad Content-Length") } ?: 0
        if (len < 0 || len > MAX_BODY) throw java.io.IOException("bad Content-Length $len")
        val body = ByteArray(len)
        var o = 0
        while (o < len) {
            val n = input.read(body, o, len - o)
            if (n < 0) throw java.io.EOFException()
            o += n
        }
        return RtspRequest(parts[0], parts[1], headers, body, if (http) parts[2] else "RTSP/1.0")
    }

    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) { if (sb.isEmpty()) return null else throw java.io.EOFException() }
            sb.append(b.toChar())
            if (sb.length > MAX_HEADER) throw java.io.IOException("header too long")
            if (sb.endsWith("\r\n\r\n")) return sb.substring(0, sb.length - 4)
            // Skip blank lines between requests.
            if (sb.length == 2 && sb.toString() == "\r\n") sb.setLength(0)
        }
    }

    /**
     * Writes [r], with [cseq] when the request had one, in the request's [protocol]. An empty body gets
     * `Content-Length: 0` over HTTP, where a response without one runs until the connection closes (RFC 9112 §6.3),
     * and nothing over RTSP, where an absent one means no body (RFC 2326 §12.14), as AirPlay 1 senders have always had.
     */
    fun write(out: OutputStream, cseq: String?, r: RtspResponse, protocol: String = "RTSP/1.0") {
        val sb = StringBuilder("$protocol ${r.code} ${r.reason}\r\n")
        if (cseq != null) sb.append("CSeq: ").append(cseq).append("\r\n")
        sb.append("Server: AirTunes/105.1\r\n")
        for ((k, v) in r.headers) sb.append(k).append(": ").append(v).append("\r\n")
        if (r.body.isNotEmpty() || protocol.startsWith("HTTP/")) sb.append("Content-Length: ").append(r.body.size).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (r.body.isNotEmpty()) out.write(r.body)
        out.flush()
    }
}

/** The audio format and keys an ANNOUNCE's SDP body describes. */
internal data class SdpAudio(
    val codec: Codec,
    val alac: AlacConfig?,
    val sampleRate: Int,
    val channels: Int,
    val aesKey: ByteArray?,
    val aesIv: ByteArray?,
    /** The RTP payload type the audio packets carry, from `a=rtpmap` (AirPlay senders use 96). */
    val payloadType: Int = 96,
) {
    enum class Codec { ALAC, PCM }

    companion object {
        /** Sample rates the receiver takes: 0 or a wild value would break the timing math. */
        private val RATES = 8_000..192_000

        /** Reads AirPlay's SDP. Null for a format we don't play (AAC, for one) or broken keys. */
        fun parse(sdp: String): SdpAudio? {
            val attrs = HashMap<String, String>()
            var formats: List<Int>? = null // from `m=audio <port> RTP/AVP <formats>`, when there is one
            for (raw in sdp.lineSequence()) {
                val l = raw.trim()
                if (l.startsWith("m=audio ")) formats = l.split(Regex("\\s+")).drop(3).map { it.toIntOrNull() ?: -1 }
                if (!l.startsWith("a=")) continue
                val c = l.indexOf(':')
                if (c < 0) continue
                attrs[l.substring(2, c)] = l.substring(c + 1)
            }
            val map = attrs["rtpmap"]?.trim() ?: return null
            val pt = map.substringBefore(' ').toIntOrNull()?.takeIf { it in 0..127 } ?: return null
            // A broken media line (a format outside RTP's 0-127), or one that offers another payload type.
            if (formats != null && (formats.any { it !in 0..127 } || pt !in formats)) return null
            val rtpmap = map.substringAfter(' ', "").trim()
            val rsaKey = attrs["rsaaeskey"]?.let { Base64.decodeOrNull(it) ?: return null }
            val iv = attrs["aesiv"]?.let { Base64.decodeOrNull(it) ?: return null }
            if ((rsaKey == null) != (iv == null)) return null
            if (iv != null && iv.size != 16) return null
            val aesKey = rsaKey?.let { RaopCrypto.unwrapAesKey(it) ?: return null }
            if (aesKey != null && aesKey.size != 16) return null
            return when {
                rtpmap.equals("AppleLossless", ignoreCase = true) -> {
                    val fmtp = attrs["fmtp"]?.trim() ?: return null
                    if (fmtp.substringBefore(' ').toIntOrNull() != pt) return null // describes another format
                    val cfg = AlacConfig.fromFmtp(fmtp) ?: return null
                    // What AlacDecoder takes; anything else is refused (415) rather than thrown.
                    if (cfg.bitDepth != 16 || cfg.channels !in 1..2 || cfg.frameLength !in 1..65536 || cfg.sampleRate !in RATES) return null
                    SdpAudio(Codec.ALAC, cfg, cfg.sampleRate, cfg.channels, aesKey, iv, pt)
                }
                rtpmap.startsWith("L16/", ignoreCase = true) -> {
                    val p = rtpmap.split('/')
                    val rate = p.getOrNull(1)?.toIntOrNull() ?: return null
                    val ch = p.getOrNull(2)?.let { it.toIntOrNull() ?: return null } ?: 1 // mono when it's left out
                    if (ch !in 1..2 || rate !in RATES) return null
                    SdpAudio(Codec.PCM, null, rate, ch, aesKey, iv, pt)
                }
                else -> null
            }
        }
    }

    override fun equals(other: Any?) = other is SdpAudio && codec == other.codec && alac == other.alac &&
        sampleRate == other.sampleRate && channels == other.channels && payloadType == other.payloadType &&
        aesKey.contentEqualsNullable(other.aesKey) && aesIv.contentEqualsNullable(other.aesIv)

    override fun hashCode() = (codec.hashCode() * 31 + sampleRate) * 31 + channels
}

private fun ByteArray?.contentEqualsNullable(o: ByteArray?) = if (this == null) o == null else o != null && contentEquals(o)

/** Track details from a DMAP (`application/x-dmap-tagged`) SET_PARAMETER: an `mlit` list of tagged items. */
internal object Dmap {
    fun parse(b: ByteArray): RaopReceiver.Metadata {
        val items = HashMap<String, String>()
        // Track details sit in one mlit, maybe inside a list or two; deeper nesting is skipped, not followed.
        fun walk(off: Int, end: Int, depth: Int) {
            if (depth > MAX_DEPTH) return
            var p = off
            while (p + 8 <= end) {
                val tag = String(b, p, 4, Charsets.US_ASCII)
                val len = ((b[p + 4].toInt() and 0xFF) shl 24) or ((b[p + 5].toInt() and 0xFF) shl 16) or
                    ((b[p + 6].toInt() and 0xFF) shl 8) or (b[p + 7].toInt() and 0xFF)
                val start = p + 8
                if (len < 0 || len > end - start) return // checked without adding: start + len could overflow
                if (tag in CONTAINERS) walk(start, start + len, depth + 1)
                else if (tag in TEXT) items[tag] = String(b, start, len, Charsets.UTF_8)
                p = start + len
            }
        }
        walk(0, b.size, 0)
        return RaopReceiver.Metadata(title = items["minm"], artist = items["asar"], album = items["asal"])
    }

    private val TEXT = setOf("minm", "asar", "asal")
    private val CONTAINERS = setOf("mlit")
    private const val MAX_DEPTH = 4
}
