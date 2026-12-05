package dev.glassworks.raop

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Inet6Address
import java.net.URL

/**
 * The sender's remote control (DACP, the Digital Audio Control Protocol iTunes and iOS speak): how a speaker pauses
 * or skips the device that plays to it. The sender names it in every RTSP request (`DACP-ID` and `Active-Remote`) and
 * announces it over mDNS as [serviceName] under [SERVICE_TYPE]. Finding that announcement is the app's job, as
 * announcing the receiver is; [send] then asks the sender at the port it gives.
 *
 * @property dacpId The sender's DACP id, as its `DACP-ID` header gives it (hex).
 * @property activeRemote The `Active-Remote` token the sender checks on each request. A credential for this session:
 *   don't log it.
 * @property sender The sender's address, where its RTSP connection came from.
 */
public class DacpRemote(public val dacpId: String, public val activeRemote: String, public val sender: InetAddress) {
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
     * Sends [command] to the remote at [port] on [host] (the address mDNS resolved, else [sender]): an HTTP GET of
     * `/ctrl-int/1/<command>` with the `Active-Remote` header. True when the sender took it (any 2xx; iOS answers 204
     * No Content). Blocking, at most [timeoutMs] to connect and as long again to read: not on the main thread.
     */
    public fun send(command: Command, port: Int, host: InetAddress = sender, timeoutMs: Int = TIMEOUT_MS): Boolean {
        require(port in 1..65535) { "port out of range" }
        val h = host.hostAddress?.let { if (host is Inet6Address) "[${it.substringBefore('%')}]" else it } ?: return false
        val c = try { URL("http://$h:$port/ctrl-int/1/${command.path}").openConnection() as HttpURLConnection } catch (_: IOException) { return false }
        return try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("Active-Remote", activeRemote)
            c.setRequestProperty("Connection", "close")
            c.responseCode in 200..299
        } catch (_: IOException) {
            false
        } finally {
            c.disconnect()
        }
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
        /** How long [send] waits to connect, and then for the answer. */
        public const val TIMEOUT_MS: Int = 3_000

        /** The remote a request's headers name, or null without both, or with values that can't be a sender's. */
        internal fun of(dacpId: String?, activeRemote: String?, sender: InetAddress): DacpRemote? {
            val id = dacpId?.trim()?.takeIf { ID.matches(it) } ?: return null
            val token = activeRemote?.trim()?.takeIf { TOKEN.matches(it) } ?: return null
            return DacpRemote(id, token, sender)
        }

        private val ID = Regex("^[0-9A-Fa-f]{1,16}$")
        private val TOKEN = Regex("^[0-9]{1,10}$")
    }
}
