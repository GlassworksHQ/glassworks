package dev.glassworks.manage

import dev.glassworks.manage.AdbComputers.Allowed
import dev.glassworks.manage.AdbComputers.Listed
import dev.glassworks.manage.AdbComputers.Removed
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * The computers a frame lets in over USB adb, kept by its frame agent in `adb_keys` (docs/frame-agent.md).
 * The app only reads what the agent publishes and hands it requests; it never names a key itself:
 * - [pub]`/adb-asking`: `<epoch> <fingerprint> <key line>`, the computer `system_server` logged asking.
 * - [pub]`/adb-keys`: `<installer|added> <fingerprint> <key line>` per key in `adb_keys`.
 * - [request]: `<id> allow|once|remove <fingerprint>`, answered in [pub]`/adb-result` as `<id> <ok|error> <detail>`.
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
    private val letIn: () -> Unit = {},
) : UsbComputers {
    override val listsInstaller get() = true

    override fun notice(): String? = if (agentStatus().isBlank()) AGENT_MISSING else when (authStatus().trim()) {
        "on" -> null
        "on after a restart" -> AUTH_AFTER_RESTART
        else -> AUTH_OFF
    }

    override fun asking(): AdbKey? = askingEntry()?.second

    /** Non-null `<epoch> <fingerprint>` while a computer is asking, so a re-plug of the same computer produces a fresh token. */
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
            event("$who tried to allow adb key $shown over USB: refused, no computer is asking now")
            return Allowed.NONE
        }
        if (key.fingerprint != shown) {
            event("$who tried to allow adb key $shown over USB: refused, adb key ${key.fingerprint} asked since")
            return Allowed.CHANGED
        }
        val (ok, detail) = ask(if (remember) "allow" else "once", shown) ?: run {
            event("$who tried to allow ${AdbComputers.label(key)} over USB: the panel's root side didn't answer")
            return Allowed.NO_ANSWER
        }
        if (!ok) {
            event("$who tried to allow ${AdbComputers.label(key)} over USB: refused, $detail")
            return when (detail) {
                "none-asking" -> Allowed.NONE
                "changed" -> Allowed.CHANGED
                else -> Allowed.FAILED
            }
        }
        if (detail == "once") {
            letIn()
            event("$who allowed ${AdbComputers.label(key)} over USB, for this connection")
            return Allowed.ONCE
        }
        if (detail != "already") note(key.fingerprint, who)
        letIn()
        event("$who allowed ${AdbComputers.label(key)} over USB, from now on")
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

    private data class Answer(val ok: Boolean, val detail: String)

    private fun ask(op: String, fingerprint: String): Answer? {
        val id = buildString { repeat(12) { append(ID[RANDOM.nextInt(ID.length)]) } }
        try {
            request.parentFile?.mkdirs()
            val tmp = File(request.parentFile, request.name + ".tmp")
            tmp.writeText("$id $op $fingerprint\n")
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
        const val AUTH_AFTER_RESTART = "The panel checks computers against this list from its next restart. Until then, any computer can connect over USB."
        const val AGENT_MISSING = "This panel isn't keeping the list yet. If this note stays, update the panel's frame software: until then, any computer can connect over USB."
        const val AUTH_OFF = "Right now any computer can connect over USB: this panel's key check is off. The list below takes effect once it's on."

        private const val ID = "0123456789abcdefghijklmnopqrstuvwxyz"
        private val RANDOM = SecureRandom()
        private const val MAX_FILE = 64L * 1024
    }
}
