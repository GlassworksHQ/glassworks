package dev.glassworks.manage

import dev.glassworks.manage.AdbComputers.Allowed
import dev.glassworks.manage.AdbComputers.Listed
import dev.glassworks.manage.AdbComputers.Removed
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * The computers a frame lets in over USB or Network ADB, kept by its frame agent in `adb_keys` (docs/frame-agent.md),
 * plus opt-in Network ADB (port 5556) control.
 * The app only reads what the agent publishes and hands it requests; it never names a key itself:
 * - [pub]`/adb-asking`: `<epoch> <fingerprint> <key line>`, the computer `system_server` logged asking.
 * - [pub]`/adb-keys`: `<installer|added> <fingerprint> <key line>` per key in `adb_keys`.
 * - [pub]`/adb-net`: `<off|blocked|on> <port> <none|timed|forever> <mono_deadline> <expires_epoch> [reason]`.
 * - [request]: `<id> allow|once|remove <fingerprint>` or `<id> net-on <seconds>` or `<id> net-off`,
 *   answered in [pub]`/adb-result` as `<id> <ok|error> <detail>`.
 */
class AgentAdbComputers(
    private val pub: File,
    private val request: File,
    private val notes: File,
    private val event: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val askingMs: Long = 10 * 60_000L,
    private val answerMs: Long = 15_000L,
    private val pollMs: Long = 200L,
    private val authStatus: () -> String = { AppManage.prop(AUTH) },
    private val agentStatus: () -> String = { AppManage.prop(STATUS) },
    private val netStatus: () -> String = { AppManage.prop(NETWORK) },
    private val uptimeSec: () -> Long = ::defaultUptimeSec,
    private val letIn: () -> Unit = {},
) : UsbComputers, NetworkAdb {
    override val listsInstaller get() = true
    override val networkAdb: NetworkAdb get() = this

    override fun notice(): String? = if (agentStatus().isBlank()) AGENT_MISSING else when (authStatus().trim()) {
        "on" -> null
        "on after a restart" -> AUTH_AFTER_RESTART
        else -> AUTH_OFF
    }

    override fun asking(): AdbKey? = askingEntry()?.second

    /** Non-null `<epoch> <fingerprint>` while a computer is asking, so a reconnect produces a fresh token. */
    internal fun askingToken(): String? = askingEntry()?.let { (at, key) -> "$at ${key.fingerprint}" }

    private fun askingEntry(): Pair<Long, AdbKey>? {
        val line = read("adb-asking")?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        val parts = line.split(' ', limit = 3)
        if (parts.size < 3) return null
        val at = parts[0].toLongOrNull() ?: return null
        val key = AdbKey.parse(parts[2]) ?: return null
        if (key.fingerprint != parts[1]) return null
        return if (clock() - at * 1000 in 0..askingMs) at to key else null
    }

    override fun list(): List<Listed> {
        val noted = notes()
        return keys().sortedByDescending { it.first }.map { (installer, key) ->
            val n = noted.optJSONObject(key.fingerprint)
            Listed(key, n?.optLong("added") ?: 0L, n?.optString("by").orEmpty(), installer)
        }
    }

    private fun keys(): List<Pair<Boolean, AdbKey>> = read("adb-keys")?.lineSequence()?.mapNotNull { l ->
        val parts = l.trim().split(' ', limit = 3)
        if (parts.size < 3 || (parts[0] != "installer" && parts[0] != "added")) return@mapNotNull null
        val key = AdbKey.parse(parts[2])?.takeIf { it.fingerprint == parts[1] } ?: return@mapNotNull null
        (parts[0] == "installer") to key
    }?.toList().orEmpty()

    @Synchronized
    override fun allowAsking(shown: String, remember: Boolean, who: String): Allowed {
        val key = asking() ?: run {
            event("$who tried to allow adb key $shown over ADB: refused, no computer is asking now")
            return Allowed.NONE
        }
        if (key.fingerprint != shown) {
            event("$who tried to allow adb key $shown over ADB: refused, adb key ${key.fingerprint} asked since")
            return Allowed.CHANGED
        }
        val (ok, detail) = ask(if (remember) "allow" else "once", shown) ?: run {
            event("$who tried to allow ${AdbComputers.label(key)} over ADB: the panel's root side didn't answer")
            return Allowed.NO_ANSWER
        }
        if (!ok) {
            event("$who tried to allow ${AdbComputers.label(key)} over ADB: refused, $detail")
            return when (detail) {
                "none-asking" -> Allowed.NONE
                "changed" -> Allowed.CHANGED
                else -> Allowed.FAILED
            }
        }
        if (detail == "once") {
            letIn()
            event("$who allowed ${AdbComputers.label(key)} over ADB, for this connection")
            return Allowed.ONCE
        }
        if (detail != "already") note(key.fingerprint, who)
        letIn()
        event("$who allowed ${AdbComputers.label(key)} over ADB, from now on")
        return Allowed.FROM_NOW_ON
    }

    @Synchronized
    override fun remove(fingerprint: String, who: String): Removed {
        val listed = keys().firstOrNull { it.second.fingerprint == fingerprint } ?: return Removed.NOT_LISTED
        val label = AdbComputers.label(listed.second)
        val (ok, detail) = ask("remove", fingerprint) ?: run {
            event("$who tried to remove $label from the allowed list: the panel's root side didn't answer")
            return Removed.NO_ANSWER
        }
        if (!ok) {
            event("$who tried to remove $label from the allowed list: refused, $detail")
            return if (detail == "not-listed") Removed.NOT_LISTED else Removed.NOT_SAVED
        }
        note(fingerprint, null)
        event("$who removed $label from the allowed list")
        return Removed.DONE
    }

    override fun state(): NetworkAdb.State {
        // Discovery comes from this boot: require the volatile sys.* status property alongside the root-owned file.
        if (netStatus().isBlank()) return NetworkAdb.State.Unsupported
        val line = read("adb-net")?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        if (line.isEmpty()) return NetworkAdb.State.Unsupported
        val parts = line.split(' ', limit = 6)
        return when (parts[0]) {
            "off" -> NetworkAdb.State.Off
            "blocked" -> NetworkAdb.State.Blocked(
                parts.getOrNull(5)?.trim().orEmpty().ifEmpty { "ADB key authentication is not active" },
            )
            "on" -> {
                val port = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return NetworkAdb.State.Off
                when (parts.getOrNull(2)) {
                    "forever" -> NetworkAdb.State.Active(port, remainingSec = null, expiresEpochMs = null)
                    "timed" -> {
                        val monoDeadline = parts.getOrNull(3)?.toLongOrNull() ?: return NetworkAdb.State.Off
                        val expiresEpoch = parts.getOrNull(4)?.toLongOrNull() ?: 0L
                        val remaining = (monoDeadline - uptimeSec()).coerceAtLeast(0L)
                        if (remaining <= 0L) NetworkAdb.State.Off
                        else NetworkAdb.State.Active(
                            port = port,
                            remainingSec = remaining,
                            expiresEpochMs = if (expiresEpoch > 0L) expiresEpoch * 1000L else clock() + remaining * 1000L,
                        )
                    }
                    else -> NetworkAdb.State.Off
                }
            }
            else -> NetworkAdb.State.Unsupported
        }
    }

    @Synchronized
    override fun enable(duration: NetworkAdb.Duration, who: String): NetworkAdb.Outcome {
        val (ok, detail) = ask("net-on", duration.seconds.toString()) ?: run {
            event("$who tried to enable Network ADB (${duration.label}): the panel's root side didn't answer")
            return NetworkAdb.Outcome.NO_ANSWER
        }
        if (!ok) {
            event("$who tried to enable Network ADB (${duration.label}): refused, $detail")
            return when {
                detail.startsWith("insecure") -> NetworkAdb.Outcome.INSECURE
                detail == "not a fingerprint" || detail == "unknown request" -> NetworkAdb.Outcome.UNSUPPORTED
                else -> NetworkAdb.Outcome.FAILED
            }
        }
        val port = detail.split(' ').getOrNull(1)?.toIntOrNull() ?: NetworkAdb.PORT
        event("$who enabled Network ADB on port $port (${duration.label})")
        return NetworkAdb.Outcome.ENABLED
    }

    @Synchronized
    override fun disable(who: String): NetworkAdb.Outcome {
        val (ok, detail) = ask("net-off", null) ?: run {
            event("$who tried to disable Network ADB: the panel's root side didn't answer")
            return NetworkAdb.Outcome.NO_ANSWER
        }
        if (!ok) {
            event("$who tried to disable Network ADB: refused, $detail")
            return when {
                detail == "not a fingerprint" || detail == "unknown request" -> NetworkAdb.Outcome.UNSUPPORTED
                else -> NetworkAdb.Outcome.FAILED
            }
        }
        event("$who disabled Network ADB")
        return NetworkAdb.Outcome.DISABLED
    }

    private data class Answer(val ok: Boolean, val detail: String)

    private fun ask(op: String, arg: String?): Answer? {
        val id = buildString { repeat(12) { append(ID[RANDOM.nextInt(ID.length)]) } }
        try {
            request.parentFile?.mkdirs()
            val tmp = File(request.parentFile, request.name + ".tmp")
            val line = if (arg.isNullOrEmpty()) "$id $op\n" else "$id $op $arg\n"
            tmp.writeText(line)
            if (!tmp.renameTo(request)) return null
        } catch (_: Exception) {
            return null
        }
        val until = System.nanoTime() + answerMs * 1_000_000
        while (true) {
            val parts = read("adb-result")?.trim()?.split(' ', limit = 3)
            if (parts != null && parts.size >= 2 && parts[0] == id) return Answer(parts[1] == "ok", parts.getOrElse(2) { "" })
            if (System.nanoTime() >= until) break
            try {
                Thread.sleep(pollMs)
            } catch (_: InterruptedException) {
                break
            }
        }
        request.delete()
        return null
    }

    private fun read(name: String): String? = try {
        File(pub, name).takeIf { it.isFile && it.length() <= MAX_FILE }?.readText()
    } catch (_: Exception) {
        null
    }

    private fun notes(): JSONObject = try {
        if (notes.isFile) JSONObject(notes.readText()) else JSONObject()
    } catch (_: Exception) {
        JSONObject()
    }

    private fun note(fingerprint: String, who: String?) {
        try {
            val n = notes()
            if (who == null) n.remove(fingerprint) else n.put(fingerprint, JSONObject().put("added", clock()).put("by", who))
            notes.parentFile?.mkdirs()
            val tmp = File(notes.parentFile, notes.name + ".tmp")
            tmp.writeText(n.toString())
            if (!tmp.renameTo(notes)) tmp.delete()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val PUB = "/data/glassworks-pub"
        const val REQUEST = "adb/request"
        const val STATUS = "sys.glassworks.adb.status"
        const val AUTH = "sys.glassworks.adb.auth"
        const val NETWORK = "sys.glassworks.adb.network"
        const val AUTH_AFTER_RESTART = "The panel checks computers against this list from its next restart. Until then, any computer can connect over USB."
        const val AGENT_MISSING = "This panel isn't keeping the list yet. If this note stays, update the panel's frame software: until then, any computer can connect over USB."
        const val AUTH_OFF = "Right now any computer can connect over USB: this panel's key check is off. The list below takes effect once it's on."

        private const val ID = "0123456789abcdefghijklmnopqrstuvwxyz"
        private val RANDOM = SecureRandom()
        private const val MAX_FILE = 64L * 1024

        private fun defaultUptimeSec(): Long =
            runCatching { android.os.SystemClock.elapsedRealtime() / 1000L }.getOrElse { System.nanoTime() / 1_000_000_000L }
    }
}
