package dev.glassworks.raop

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * The sender's remote control (DACP, the Digital Audio Control Protocol iTunes and iOS speak): how a speaker pauses
 * or skips the device that plays to it. The sender names it in every RTSP request (`DACP-ID` and `Active-Remote`) and
 * announces it over mDNS as [serviceName] under [SERVICE_TYPE]. Finding that announcement's port is the app's job, as
 * announcing the receiver is; [send] then asks the sender at that port.
 *
 * [send] only ever connects to [sender], the address the session's RTSP connection came from, as shairport-sync does:
 * the `Active-Remote` token is the session's credential, and an mDNS announcement anyone on the network can make
 * mustn't be able to send it elsewhere. Check a resolved address with [isSender] before using its port.
 *
 * @property dacpId The sender's DACP id, as its `DACP-ID` header gives it: 1 to 16 hex digits.
 * @property activeRemote The `Active-Remote` token the sender checks on each request: 1 to 10 digits. A credential
 *   for this session: don't log it.
 * @property sender The sender's address, where its RTSP connection came from (with its scope, if link-local IPv6).
 * @throws IllegalArgumentException if [dacpId] or [activeRemote] isn't one a sender could send.
 */
public class DacpRemote(public val dacpId: String, public val activeRemote: String, public val sender: InetAddress) {
    init {
        require(ID.matches(dacpId)) { "DACP-ID must be 1 to 16 hex digits" }
        require(TOKEN.matches(activeRemote)) { "Active-Remote must be 1 to 10 digits" }
    }

    /** The mDNS instance name the sender announces its remote under: `iTunes_Ctrl_` and the DACP id. */
    public val serviceName: String get() = "iTunes_Ctrl_$dacpId"

    /** What [send] can ask; each is the DACP command of that name under `/ctrl-int/1/`. */
    public enum class Command(
        /** The command's name in the request's path. */
        public val path: String,
    ) {
        /** Pause if it plays, play if it's paused. */
        PLAY_PAUSE("playpause"),
        /** Play. */
        PLAY("play"),
        /** Pause. */
        PAUSE("pause"),
        /** The next track. */
        NEXT("nextitem"),
        /** The previous track (a sender may restart the current one first). */
        PREVIOUS("previtem"),
    }

    /**
     * Whether an address mDNS resolved [serviceName] to can be the sender's own, so its port may be used. True for
     * [sender] itself (an IPv6 one in the same scope, when both name one), and for null or an address of the other
     * family, which can't be compared: [send] goes to [sender] either way. False for any other address of the same
     * family: another host announces the sender's remote, and its port isn't the sender's.
     */
    public fun isSender(resolved: InetAddress?): Boolean {
        if (resolved == null) return true
        return when {
            resolved is Inet4Address && sender is Inet4Address -> resolved.address.contentEquals(sender.address)
            resolved is Inet6Address && sender is Inet6Address ->
                resolved.address.contentEquals(sender.address) &&
                    (resolved.scopeId == 0 || sender.scopeId == 0 || resolved.scopeId == sender.scopeId)
            else -> true
        }
    }

    /**
     * Sends [command] to the remote at [port] on [sender]: an HTTP GET of `/ctrl-int/1/<command>` with the
     * `Active-Remote` header. True when the sender took it (any 2xx; iOS answers 204 No Content). False when it
     * refused, didn't answer or [port] can't be one; never throws for those. Blocking, at most [timeoutMs] in all
     * (connecting, asking and reading the answer, however slowly it comes): not on the main thread.
     */
    public fun send(command: Command, port: Int, timeoutMs: Int = TIMEOUT_MS): Boolean {
        if (port !in 1..65535 || timeoutMs <= 0) return false
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        return try {
            Socket().use { s ->
                // The sender's own address, scope and all: a link-local IPv6 sender needs its interface.
                s.connect(InetSocketAddress(sender, port), timeoutMs)
                s.tcpNoDelay = true
                val host = if (sender is Inet6Address) "[${sender.hostAddress?.substringBefore('%')}]" else sender.hostAddress
                val request = "GET /ctrl-int/1/${command.path} HTTP/1.1\r\n" +
                    "Host: $host:$port\r\nActive-Remote: $activeRemote\r\nConnection: close\r\n\r\n"
                s.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
                statusCode(s, deadline) in 200..299
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /** The status line's code, read by [deadline] (each read waits only for what's left), or -1. */
    private fun statusCode(s: Socket, deadline: Long): Int {
        val input = s.getInputStream()
        val line = StringBuilder()
        while (line.length < MAX_STATUS_LINE) {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            if (left <= 0) return -1
            s.soTimeout = left.toInt().coerceAtLeast(1)
            val b = try { input.read() } catch (_: SocketTimeoutException) { return -1 }
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) line.append(b.toChar())
        }
        // "HTTP/1.1 204 No Content"
        val parts = line.split(' ')
        if (parts.size < 2 || !parts[0].startsWith("HTTP/")) return -1
        return parts[1].toIntOrNull() ?: -1
    }

    /** The same sender's remote, for the same session. */
    override fun equals(other: Any?): Boolean =
        other is DacpRemote && other.dacpId == dacpId && other.activeRemote == activeRemote && other.sender == sender

    /** Agrees with [equals]. */
    override fun hashCode(): Int = (dacpId.hashCode() * 31 + activeRemote.hashCode()) * 31 + sender.hashCode()

    /** Leaves [activeRemote] out: it's a credential. */
    override fun toString(): String = "DacpRemote(dacpId=$dacpId, sender=${sender.hostAddress})"

    /** The service type and the timeout. */
    public companion object {
        /** The mDNS service type senders announce their remote under. */
        public const val SERVICE_TYPE: String = "_dacp._tcp"
        /** How long [send] may take in all: to connect, ask, and read the answer. */
        public const val TIMEOUT_MS: Int = 5_000

        /** The remote a request's headers name, or null without both, or with values that can't be a sender's. */
        internal fun of(dacpId: String?, activeRemote: String?, sender: InetAddress): DacpRemote? {
            val id = dacpId?.trim()?.takeIf { ID.matches(it) } ?: return null
            val token = activeRemote?.trim()?.takeIf { TOKEN.matches(it) } ?: return null
            return DacpRemote(id, token, sender)
        }

        private val ID = Regex("^[0-9A-Fa-f]{1,16}$")
        private val TOKEN = Regex("^[0-9]{1,10}$")
        /** Longer than any status line a sender sends: a remote that streams one forever is cut off here. */
        private const val MAX_STATUS_LINE = 512
    }
}
