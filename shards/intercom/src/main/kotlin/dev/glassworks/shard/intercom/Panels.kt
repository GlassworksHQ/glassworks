/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.SharedPreferences
import dev.glassworks.shard.Setting
import dev.glassworks.shard.Words
import org.json.JSONArray
import org.json.JSONObject

/**
 * Calls between panels, with no server (#2289): this panel as others find it, the panels it found (this network, Home
 * Assistant, paired by hand), who may call, the proofs each way, pairing, and the rows they make in the settings.
 * Everything but [rows] runs on the intercom's thread.
 */
class Panels(
    private val identity: PanelIdentity,
    private val prefs: SharedPreferences,
    private val words: () -> Words,
    private val myName: () -> String,
    private val sip: () -> Sip?,
    /** Seconds since the epoch: what proofs are dated with. */
    private val nowS: () -> Long,
    private val nowMs: () -> Long,
    private val ui: Pairing.Ui,
    private val log: (String) -> Unit = {},
) : PanelGate {
    val directory = PanelDirectory({ identity.id }, log)
    private val seen = SeenCalls(nowS)
    @Volatile private var addresses: List<String> = emptyList()

    val pairing = Pairing(
        identity, myName, PORT, nowMs,
        send = { address, port, body -> sip()?.message(uri(address, port), body) },
        ui = ui,
        isLocal = { directory.local(it) },
        pin = { p ->
            val ok = savePaired(loadPaired().filter { it.id != p.id } + p) && saveRevoked(loadRevoked() - p.id)
            log(if (ok) "paired with ${p.name}" else "pairing with ${p.name} couldn't be saved")
            ok
        },
        log = log,
    )

    init {
        directory.paired(loadPaired())
        directory.revoked(loadRevoked())
    }

    /** This panel as it publishes itself: the Home Assistant peer entity's value and the DNS-SD record. */
    fun me(): PeerRecord = PeerRecord(identity.id, myName(), addresses, PORT, identity.fingerprint)

    /** The panel's addresses changed ([NetworkWatch]). */
    fun addresses(ips: List<String>) {
        directory.own(ips)
        addresses = ips.filter(directory::local)
    }

    /** What this network's DNS-SD found now. */
    fun network(records: List<PeerRecord>) { directory.network(records); refreshPaired() }

    /** Home Assistant's peer entities, read again ([dev.glassworks.shard.PeerDirectory]). */
    fun homeAssistant(values: List<String>) {
        directory.homeAssistant(values.mapNotNull(PeerRecord::parse).filter { it.id != identity.id })
        refreshPaired()
    }

    private fun refreshPaired() {
        val changed = directory.pairedToRefresh()
        if (changed.isEmpty()) return
        val byId = changed.associateBy { it.id }
        savePaired(loadPaired().map { byId[it.id] ?: it })
    }

    /**
     * Forgets a paired panel: its key and its place in the allowlist and the Call list go at once, and it stays out
     * however it's found again (Home Assistant, this network) until it's paired again. False if that couldn't be saved:
     * nothing changes then, and the row stays.
     */
    fun remove(id: String): Boolean {
        val ok = saveRevoked(loadRevoked() + id) && savePaired(loadPaired().filter { it.id != id })
        log(if (ok) "removed a paired panel" else "removing a paired panel couldn't be saved")
        return ok
    }

    /** The SIP URI another panel answers at: an IPv4 address first, never an IPv6 link-local one. */
    fun uri(entry: PanelDirectory.Entry): String = uri(callAddress(entry.addresses), entry.port)

    /** The proof for a call this panel makes to [entry]: the INVITE's header, once the call has its id. */
    fun signer(entry: PanelDirectory.Entry): (String, String) -> String = { callId, fp ->
        CallSignature.header(identity, entry.id, callId, nowS(), fp)
    }

    // PanelGate

    override fun incoming(callId: String, call: PanelCall): PanelGate.Check {
        val (verdict, id) = CallSignature.verify(call.header, identity.id, callId, call.fingerprint, nowS(), directory::trustedFp, seen)
        if (verdict != CallSignature.Verdict.OK) return PanelGate.Check.Refused(verdict, id)
        // Signed by a panel we know: it must also come from one of that panel's local addresses.
        if (!directory.from(id!!, call.source)) return PanelGate.Check.Refused(CallSignature.Verdict.UNKNOWN_PANEL, id)
        val entry = directory.entries().first { it.id == id }
        return PanelGate.Check.Trusted(id, entry.name)
    }

    override fun answerHeader(callId: String, panelId: String): String? {
        val fp = sip()?.localFingerprint(callId) ?: return null
        return CallSignature.header(identity, panelId, callId, nowS(), fp)
    }

    override fun answered(callId: String, panelId: String, call: PanelCall): PanelGate.Check {
        val (verdict, id) = CallSignature.verify(call.header, identity.id, callId, call.fingerprint, nowS(), directory::trustedFp, seen)
        return when {
            verdict != CallSignature.Verdict.OK -> PanelGate.Check.Refused(verdict, id)
            id != panelId -> PanelGate.Check.Refused(CallSignature.Verdict.BAD_SIGNATURE, id)
            else -> PanelGate.Check.Trusted(id, directory.entries().firstOrNull { it.id == id }?.name ?: "")
        }
    }

    override fun message(source: String, body: String) = pairing.received(PanelDirectory.normal(source), body)

    override fun failed(name: String, reason: String, why: CallSignature.Verdict?): String {
        val w = words()
        val r = reason.lowercase()
        return when {
            // The other panel's 403 says "Clocks disagree" (intercom.c's nativeRefuse).
            why == CallSignature.Verdict.CLOCKS_DISAGREE || r.contains("clocks") -> w("intercom.panel.clocks", "name" to name)
            why != null -> w("intercom.panel.unverified", "name" to name)
            r.contains("403") || r.contains("forbidden") -> w("intercom.panel.refused", "name" to name)
            // Declined on the other panel, or it's on a call already: baresip says 486 Busy Here (603 from others).
            r.contains("486") || r.contains("603") || r.contains("busy") || r.contains("decline") -> w("intercom.panel.declined", "name" to name)
            r.contains("timeout") || r.contains("timed") || r.contains("408") || r.contains("unreachable") ->
                w("intercom.panel.unreachable", "name" to name, "port" to PORT)
            else -> w("intercom.panel.failed", "name" to name, "why" to reason.take(60))
        }
    }

    // Settings

    /**
     * The Panels rows: this panel, every other with Call, Remove for the paired ones, and Add a panel. [pairing] is
     * where a pairing stands, said under Add a panel, with Confirm and Decline when [askingHere]: a card can't show
     * above the settings, so the person who added a panel from them still sees how it went.
     */
    fun rows(pairing: String? = null, askingHere: Boolean = false): List<Setting> {
        val w = words()
        val here = PeerRecord.publishable(addresses).firstOrNull()?.let { "$it:$PORT" } ?: w("intercom.panels.no_address")
        val items = ArrayList<Setting>()
        items += Setting.Note(w("intercom.panels.this", "name" to myName(), "address" to here))
        val entries = directory.entries()
        if (entries.isEmpty()) items += Setting.Note(w("intercom.panels.none"))
        for (e in entries) {
            val via = when {
                PanelDirectory.Via.PAIRED in e.via -> w("intercom.panels.via_paired")
                PanelDirectory.Via.HOME_ASSISTANT in e.via -> w("intercom.panels.via_ha")
                else -> w("intercom.panels.via_network")
            }
            items += Setting.Button(CALL + key(e.id), e.name, via, w("intercom.panels.call"))
            if (PanelDirectory.Via.PAIRED in e.via) {
                items += Setting.Button(REMOVE + key(e.id), w("intercom.panels.remove_title", "name" to e.name),
                    w("intercom.panels.remove_detail"), w("intercom.panels.remove"))
            }
        }
        items += Setting.Text(ADD, w("intercom.panels.add_title"), w("intercom.panels.add_detail"), "", dev.glassworks.shard.SettingEntity.NONE)
        if (pairing != null) items += Setting.Note(pairing)
        if (pairing != null && askingHere) {
            items += Setting.Button(PAIR_YES, w("intercom.pair.confirm"), "", w("intercom.pair.confirm"))
            items += Setting.Button(PAIR_NO, w("intercom.pair.decline"), "", w("intercom.pair.decline"))
        }
        return items
    }

    /** Which panel a row's button is for: [CALL] or [REMOVE] and the panel, or null for another key. */
    fun button(key: String): Pair<String, PanelDirectory.Entry?>? {
        val kind = when {
            key.startsWith(CALL) -> CALL
            key.startsWith(REMOVE) -> REMOVE
            else -> return null
        }
        val short = key.removePrefix(kind)
        val entry = directory.entries().firstOrNull { key(it.id) == short }
            ?: loadPaired().firstOrNull { key(it.id) == short }?.let { PanelDirectory.Entry(it.id, it.name, it.addresses, it.port, it.fp, setOf(PanelDirectory.Via.PAIRED)) }
        return kind to entry
    }

    /** "Add a panel" was saved with [text]: an address, with an optional port. Starts pairing; false if it isn't one. */
    fun add(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val (host, port) = when {
            t.startsWith("[") && t.contains("]:") -> t.substring(1, t.indexOf(']')) to t.substringAfter("]:").toIntOrNull()
            t.count { it == ':' } == 1 -> t.substringBefore(':') to t.substringAfter(':').toIntOrNull()
            else -> t.removePrefix("[").removeSuffix("]") to PORT
        }
        val p = port?.takeIf { it in 1..65535 } ?: return false
        if (!directory.local(host)) return false
        pairing.start(PanelDirectory.normal(host), p)
        return true
    }

    // Paired panels, in the shard's prefs

    private fun loadPaired(): List<PanelDirectory.Paired> = runCatching {
        val a = JSONArray(prefs.getString(PAIRED, "[]"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val pk = Identity.unb64(o.optString("pk")) ?: return@mapNotNull null
            val addrs = o.optJSONArray("addresses")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()
            PanelDirectory.Paired(o.optString("id").takeIf(Identity.ID::matches) ?: return@mapNotNull null,
                o.optString("name"), pk, addrs, o.optInt("port", PORT))
        }
    }.getOrDefault(emptyList())

    /** Saves the paired panels, and only then puts them in the directory. False, with nothing changed, if it couldn't. */
    private fun savePaired(list: List<PanelDirectory.Paired>): Boolean {
        val a = JSONArray()
        for (p in list) a.put(JSONObject().put("id", p.id).put("name", p.name).put("pk", Identity.b64(p.publicKey))
            .put("addresses", JSONArray(p.addresses)).put("port", p.port))
        if (!prefs.edit().putString(PAIRED, a.toString()).commit()) return false
        directory.paired(list)
        return true
    }

    private fun loadRevoked(): Set<String> = runCatching {
        val a = JSONArray(prefs.getString(REVOKED, "[]"))
        (0 until a.length()).map { a.optString(it) }.filter(Identity.ID::matches).toSet()
    }.getOrDefault(emptySet())

    private fun saveRevoked(ids: Set<String>): Boolean {
        if (!prefs.edit().putString(REVOKED, JSONArray(ids.sorted()).toString()).commit()) return false
        directory.revoked(ids)
        return true
    }

    companion object {
        const val PORT = SipConfig.SIP_PORT
        const val CALL = "call_"
        const val REMOVE = "remove_"
        const val ADD = "add_panel"
        const val PAIR_YES = "pair_confirm"
        const val PAIR_NO = "pair_decline"
        private const val PAIRED = "paired_panels"
        private const val REVOKED = "removed_panels"

        /** A setting key's part for a panel: the first 12 of its id, within the 32-character key limit. */
        fun key(id: String) = id.take(12)

        /** Which of a panel's addresses to call: an IPv4 one first, an IPv6 link-local one never if there's another. */
        fun callAddress(addresses: List<String>): String {
            val usable = addresses.filterNot { ':' in it && it.lowercase().matches(Regex("^fe[89ab].*")) }
            return usable.firstOrNull { ':' !in it } ?: usable.firstOrNull() ?: addresses.first()
        }

        fun uri(address: String, port: Int): String {
            val host = if (':' in address) "[$address]" else address
            return "sip:" + SipConfig.PANEL_USER + "@" + host + ":" + port
        }
    }
}
