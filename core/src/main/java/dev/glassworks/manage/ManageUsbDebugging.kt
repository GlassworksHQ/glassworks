/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell.esc

/**
 * ADB security controls on Manage → Security (#435):
 * - Opt-in Network ADB (ADB over TCP, port 5556) on rooted frames whose frame agent supports it ([NetworkAdb]).
 * - "Allow a new computer" & "Allowed computers", where the app can answer "Allow USB debugging?" itself
 *   ([AdbComputers]), or where a frame's root side keeps `adb_keys` ([AgentAdbComputers]): the computer asking now
 *   with its fingerprint and Allow, and the allowed list with Remove.
 * Allowing, removing, and changing Network ADB need a browser signed in with Home Assistant (administrators only);
 * one signed in with the panel's code sees the cards without their controls. Each action goes to the Log with the
 * administrator's name (and fingerprint for key actions, never the key itself).
 */
class ManageUsbDebugging(
    private val computers: UsbComputers,
    /** A time as the Log shows it ([ManagePages.time]). */
    private val time: (Long) -> String,
    /** A line for the Log. */
    private val event: (String) -> Unit,
    /** The panel's current LAN IPv4 address for Network ADB's `<panel-ip>:<port>` target. */
    private val panelAddress: () -> String? = { null },
) {
    /**
     * The ADB cards, after the Security page's own.
     * [shown]: the `usb` mark of the last computer allow/remove ([Result]).
     * [netShown]: the `net` mark of the last Network ADB change ([NetResult]).
     */
    fun cards(v: ManagePages.Viewer, shown: String?, netShown: String? = null): String {
        val net = computers.networkAdb
        val netCard = net?.let { networkCard(v, it, netShown) }.orEmpty()
        val result = Result.entries.firstOrNull { it.key == shown }
        val status = result?.let { """<div class="st${if (it.ok) "" else " bad"}"><i class="dot ${if (it.ok) "ok" else "bad"}"></i><span>${esc(it.text)}</span></div>""" }.orEmpty()
        val notice = computers.notice()?.let { """<div class="st bad"><i class="dot bad"></i><span>${esc(it)}</span></div>""" }.orEmpty()
        val asking = computers.asking()
        val noneAsking = if (net != null) NONE_ASKING_ADB else NONE_ASKING
        val ask = when {
            asking == null -> """<div class="row static note"><span>${esc(noneAsking)}</span></div>"""
            !v.homeAssistant -> """<div class="row static"><div><b>A computer is asking</b>${about(asking, null)}<span class="fix">${esc(NEEDS_HA)}</span></div></div>"""
            else -> """<form class="row usb" method="post" action="$ALLOW">${csrf(v)}<input type="hidden" name="fingerprint" value="${esc(asking.fingerprint)}">""" +
                """<div><b>A computer is asking</b>${about(asking, null)}${remember()}</div>""" +
                """<button class="pill sm primary" type="submit" data-working="Allowing…">Allow this computer</button></form>"""
        }
        val list = computers.list()
        val none = if (computers.listsInstaller) NONE_ALLOWED else NONE_LISTED
        val rows = if (list.isEmpty()) """<div class="row static note"><span>${esc(none)}</span></div>""" else list.joinToString("") { l ->
            val remove = if (v.homeAssistant) """<form method="post" action="$REMOVE">${csrf(v)}<input type="hidden" name="fingerprint" value="${esc(l.key.fingerprint)}"><button class="pill sm" type="submit" data-working="Removing…">Remove</button></form>""" else ""
            val added = when {
                l.installer -> INSTALLED
                l.addedMs > 0 -> "Added ${time(l.addedMs)}${if (l.by.isNotEmpty()) " by ${l.by}" else ""}"
                else -> ALLOWED_ELSEWHERE
            }
            val title = if (l.installer && l.key.name == KILN_KEY) "Kiln" else l.key.name ?: "A computer"
            """<div class="row static usb"><div><b>${esc(title)}</b>${about(l.key, added)}</div>$remove</div>"""
        }
        val subtitle = if (net != null) "USB or network ADB" else "USB debugging"
        return netCard +
            """<section class="card list"><div class="lh"><b>Allow a new computer</b><span>$subtitle</span></div>$notice$status$ask</section>""" +
            """<section class="card list"><div class="lh"><b>Allowed computers</b><span>${list.size}</span></div>$rows</section>$CSS""" +
            """<script src="${ManagePages.SECURITY_SCRIPT}" defer></script>"""
    }

    private fun networkCard(v: ManagePages.Viewer, net: NetworkAdb, shown: String?): String {
        val state = net.state()
        val result = NetResult.entries.firstOrNull { it.key == shown }
        val statusBanner = result?.let { """<div class="st${if (it.ok) "" else " bad"}"><i class="dot ${if (it.ok) "ok" else "bad"}"></i><span>${esc(it.text)}</span></div>""" }.orEmpty()
        val badge = when (state) {
            is NetworkAdb.State.Active -> """<span class="chip"><i class="dot ok"></i>Active</span>"""
            is NetworkAdb.State.Blocked -> """<span class="chip"><i class="dot bad"></i>Blocked</span>"""
            NetworkAdb.State.Unsupported -> "<span>Update needed</span>"
            NetworkAdb.State.Off -> "<span>Off</span>"
        }
        val body = when (state) {
            NetworkAdb.State.Unsupported ->
                """<div class="row static note"><span>${esc(NET_UNSUPPORTED)}</span></div>"""
            is NetworkAdb.State.Blocked ->
                """<div class="st bad"><i class="dot bad"></i><span>${esc("Network ADB stays off while ADB key authentication isn't active (${state.reason}).")}</span></div>""" +
                    """<div class="row static note"><span>${esc(NET_BLOCKED_NOTE)}</span></div>"""
            NetworkAdb.State.Off -> if (!v.homeAssistant) {
                """<div class="row static"><div><b>Off</b><span>${esc(NET_OFF_DETAIL)}</span><span class="fix">${esc(NET_NEEDS_HA)}</span></div></div>"""
            } else {
                val options = NetworkAdb.Duration.entries.joinToString("") { d ->
                    val checked = if (d == NetworkAdb.Duration.MIN_30) " checked" else ""
                    """<label class="net-opt"><input type="radio" name="duration" value="${esc(d.key)}"$checked><span>${esc(d.label)}</span></label>"""
                }
                """<form class="row usb net" method="post" action="$NET_ENABLE">${csrf(v)}<div><b>Enable Network ADB</b><span>${esc(NET_OFF_DETAIL)}</span>""" +
                    """<div class="net-durs" role="radiogroup" aria-label="Network ADB duration">$options</div></div>""" +
                    """<button class="pill sm primary" type="submit" data-working="Enabling…">Enable</button></form>"""
            }
            is NetworkAdb.State.Active -> {
                val ip = panelAddress()?.trim()?.takeIf { it.isNotEmpty() } ?: "<panel-ip>"
                val target = "$ip:${state.port}"
                val remaining = if (state.remainingSec == null) {
                    "Until disabled · stays on across reboots"
                } else {
                    val left = "${formatRemaining(state.remainingSec)} remaining"
                    val until = state.expiresEpochMs?.let { " · until ${time(it)}" }.orEmpty()
                    left + until
                }
                val action = if (v.homeAssistant) {
                    """<form method="post" action="$NET_DISABLE">${csrf(v)}<button class="pill sm danger" type="submit" data-working="Disabling…">Disable</button></form>"""
                } else ""
                val fix = if (!v.homeAssistant) """<span class="fix">${esc(NET_NEEDS_HA)}</span>""" else ""
                """<div class="row static usb"><div><b>Active on ${esc(target)}</b>""" +
                    """<span class="fp">adb connect ${esc(target)}</span><span>${esc(remaining)}</span>$fix</div>$action</div>"""
            }
        }
        return """<section class="card list"><div class="lh"><b>Network ADB</b>$badge</div>$statusBanner$body</section>"""
    }

    /** The "each time it connects" switch: off, Allow lets the computer in for this connection only. */
    private fun remember() =
        """<label class="sw"><input type="checkbox" name="remember" value="1" checked> Let it in each time it connects</label>"""

    /** A computer's lines: [what] (or its name, when it gives one), then its fingerprint. */
    private fun about(key: AdbKey, what: String?): String {
        val line = what ?: key.name?.let { "Reported name: $it" }
        return (line?.let { "<span>${esc(it)}</span>" }.orEmpty()) + """<span class="fp">Fingerprint ${esc(key.fingerprint).replace(":", ":<wbr>")}</span>"""
    }

    private fun csrf(v: ManagePages.Viewer) = """<input type="hidden" name="csrf" value="${esc(v.csrf)}">"""

    /**
     * A signed-in POST to [path], one of this card's, or null when it isn't. [who] made it; [homeAssistant]: it
     * signed in with Home Assistant. Answers with the Security page and what happened ([Result] or [NetResult]).
     */
    fun post(path: String, form: Map<String, String>, who: String, homeAssistant: Boolean): HttpResponse? {
        if (path == NET_ENABLE || path == NET_DISABLE) {
            val net = computers.networkAdb ?: return null
            if (path == NET_ENABLE) {
                val duration = NetworkAdb.Duration.fromKey(form["duration"])
                    ?: return HttpResponse.text(400, "That isn't a valid Network ADB duration.")
                if (!homeAssistant) {
                    event("$who tried to enable Network ADB (${duration.label}): refused, that needs a Home Assistant sign-in")
                    return netDone(NetResult.SIGN_IN)
                }
                return netDone(when (net.enable(duration, who)) {
                    NetworkAdb.Outcome.ENABLED -> NetResult.ENABLED
                    NetworkAdb.Outcome.DISABLED -> NetResult.DISABLED
                    NetworkAdb.Outcome.INSECURE -> NetResult.INSECURE
                    NetworkAdb.Outcome.UNSUPPORTED -> NetResult.UNSUPPORTED
                    NetworkAdb.Outcome.FAILED -> NetResult.FAILED
                    NetworkAdb.Outcome.NO_ANSWER -> NetResult.NO_ANSWER
                })
            }
            if (!homeAssistant) {
                event("$who tried to disable Network ADB: refused, that needs a Home Assistant sign-in")
                return netDone(NetResult.SIGN_IN)
            }
            return netDone(when (net.disable(who)) {
                NetworkAdb.Outcome.DISABLED -> NetResult.DISABLED
                NetworkAdb.Outcome.ENABLED -> NetResult.ENABLED
                NetworkAdb.Outcome.INSECURE -> NetResult.INSECURE
                NetworkAdb.Outcome.UNSUPPORTED -> NetResult.UNSUPPORTED
                NetworkAdb.Outcome.FAILED -> NetResult.FAILED
                NetworkAdb.Outcome.NO_ANSWER -> NetResult.NO_ANSWER
            })
        }
        if (path != ALLOW && path != REMOVE) return null
        val fingerprint = form["fingerprint"].orEmpty()
        if (!FINGERPRINT.matches(fingerprint)) return HttpResponse.text(400, "That isn't a computer's fingerprint.")
        val what = if (path == ALLOW) "allow adb key $fingerprint" else "remove adb key $fingerprint from the allowed list"
        if (!homeAssistant) {
            event("$who tried to $what: refused, that needs a Home Assistant sign-in")
            return done(Result.SIGN_IN)
        }
        if (path == REMOVE) return done(when (computers.remove(fingerprint, who)) {
            AdbComputers.Removed.DONE -> Result.REMOVED
            AdbComputers.Removed.NOT_LISTED -> Result.GONE
            AdbComputers.Removed.NOT_SAVED -> Result.NOT_REMOVED
            AdbComputers.Removed.NO_ANSWER -> Result.NO_ANSWER
        })
        return done(when (computers.allowAsking(fingerprint, form["remember"] == "1", who)) {
            AdbComputers.Allowed.ONCE -> Result.ONCE
            AdbComputers.Allowed.FROM_NOW_ON -> Result.FROM_NOW_ON
            AdbComputers.Allowed.CHANGED -> Result.CHANGED
            AdbComputers.Allowed.NONE -> Result.NONE
            AdbComputers.Allowed.FULL -> Result.FULL
            AdbComputers.Allowed.FAILED -> Result.FAILED
            AdbComputers.Allowed.REFUSED -> Result.REFUSED
            AdbComputers.Allowed.REFUSED_NONE_WAITING -> Result.REFUSED_NONE_WAITING
            AdbComputers.Allowed.UNCONFIRMED -> Result.UNCONFIRMED
            AdbComputers.Allowed.NOT_REMEMBERED -> Result.NOT_REMEMBERED
            AdbComputers.Allowed.NO_ANSWER -> Result.NO_ANSWER
        })
    }

    private fun done(r: Result) = HttpResponse.seeOther("/security?usb=${r.key}")

    private fun netDone(r: NetResult) = HttpResponse.seeOther("/security?net=${r.key}")

    /** What the last Network ADB change did, as the page says it. */
    enum class NetResult(val key: String, val ok: Boolean, val text: String) {
        ENABLED("enabled", true, "Network ADB is on. Connect with adb connect, then approve any new computer below."),
        DISABLED("disabled", true, "Network ADB is off. Active network ADB sessions have been closed."),
        INSECURE("insecure", false, "Network ADB can't be turned on while ADB key authentication is off."),
        UNSUPPORTED("unsupported", false, "This panel's frame agent doesn't support Network ADB yet. Update the panel's frame software first."),
        FAILED("failed", false, "That didn't work. The Log says why."),
        NO_ANSWER("noanswer", false, "The panel didn't answer in time. Reload this page in a moment to see whether it took."),
        SIGN_IN("signin", false, NET_NEEDS_HA),
    }

    /** What the last allow or remove did, as the page says it. */
    enum class Result(val key: String, val ok: Boolean, val text: String) {
        // Stock Android 10's adbd can hand Android's answer to another connection (a listed computer already connected), so
        // the computer waiting gets in only when it connects again. The S1 patches that (adb-keys.md); other frames may not.
        ONCE("once", true, "Allowed for this connection, and Android didn't refuse it. If the computer is still connected, it gets in within a few seconds. If adb still says unauthorized, reconnect it and allow it with Let it in each time it connects turned on."),
        FROM_NOW_ON("allowed", true, "Allowed, and Android didn't refuse it. If the computer is still connected, it gets in within a few seconds, and each time it connects. If adb still says unauthorized, reconnect it (unplug and plug it back in, or run adb disconnect and adb connect)."),
        REMOVED("removed", true, "Removed. That computer can't get in the next time it connects."),
        CHANGED("changed", false, "Another computer asked since this page showed. Check its fingerprint, then allow it again."),
        NONE("none", false, "No computer is asking now. Reconnect it, then reload this page."),
        FULL("full", false, "The list is full. Remove a computer first."),
        GONE("gone", false, "That computer isn't on the list."),
        FAILED("failed", false, "That didn't work. The Log says why."),
        UNCONFIRMED("unconfirmed", false, "The panel can't see Android's answer right now, so nothing was saved. Try again in a few seconds."),
        REFUSED_NONE_WAITING("notwaiting", false, "Android didn't let it in: no computer is waiting now. Reconnect it, then reload this page."),
        REFUSED("refused", false, "Android didn't let it in: another computer is the one waiting. Reconnect this one, then reload this page."),
        NOT_REMEMBERED("unsaved", false, "Allowed for this connection only: the panel couldn't save the list. The computer asks again next time."),
        NOT_REMOVED("notremoved", false, "Not removed: the panel couldn't save the list. The computer is still allowed. Try again."),
        NO_ANSWER("noanswer", false, "The panel didn't answer in time. Reload this page in a minute to see whether it took."),
        SIGN_IN("signin", false, NEEDS_HA),
    }

    companion object {
        const val ALLOW = "/security/usb/allow"
        const val REMOVE = "/security/usb/remove"
        const val NET_ENABLE = "/security/adb/network/enable"
        const val NET_DISABLE = "/security/adb/network/disable"
        private val FINGERPRINT = Regex("(?:[0-9A-F]{2}:){15}[0-9A-F]{2}")
        const val NEEDS_HA = "Allowing or removing a computer needs a Home Assistant administrator. Sign out, then sign in with Home Assistant."
        const val NET_NEEDS_HA = "Changing Network ADB needs a Home Assistant administrator. Sign out, then sign in with Home Assistant."
        const val NET_OFF_DETAIL = "Off by default. Lets approved computers connect over your local network on port ${NetworkAdb.PORT}."
        const val NET_UNSUPPORTED = "This panel's frame agent doesn't support Network ADB yet. Update the panel's frame software, then reload this page."
        const val NET_BLOCKED_NOTE = "Only panels enforcing ADB key authentication can enable Network ADB."
        const val NONE_ASKING = "No computer is asking. Plug one in with USB debugging on and run adb devices: it shows as unauthorized there, and here."
        const val NONE_ASKING_ADB = "No computer is asking. Plug one in over USB or run adb connect with Network ADB on, then reload this page: it shows as unauthorized there, and here."
        const val NONE_LISTED = "None yet. The computer that installed Glassworks always gets in."
        /** The list's note where it holds the installer's computer too ([UsbComputers.listsInstaller]): truly empty. */
        const val NONE_ALLOWED = "None. Connect a computer over USB or Network ADB, then allow it above."
        /** The computer that installed Glassworks, where the list holds it. */
        const val INSTALLED = "Installed Glassworks on this panel"
        /** The name Kiln gives its browser key (kiln/packages/adb, KEY_NAME). */
        const val KILN_KEY = "kiln@glassworks"
        /** A listed computer nobody recorded adding on this page: let in on the panel's own screen. */
        const val ALLOWED_ELSEWHERE = "Allowed on the panel itself"

        /** Formats remaining lease seconds in concise human words (e.g. `30 min`, `1 hr 15 min`, `1 day`). */
        fun formatRemaining(seconds: Long): String {
            if (seconds < 60L) return "Less than 1 min"
            val totalMin = (seconds + 59L) / 60L
            val hours = totalMin / 60L
            val remMin = totalMin % 60L
            return when {
                hours >= 24L && remMin == 0L && hours % 24L == 0L -> {
                    val days = hours / 24L
                    "$days day${if (days == 1L) "" else "s"}"
                }
                hours >= 1L && remMin == 0L -> "$hours hr${if (hours == 1L) "" else "s"}"
                hours >= 1L -> "$hours hr${if (hours == 1L) "" else "s"} $remMin min"
                else -> "$totalMin min"
            }
        }

        private const val CSS = """<style>.row .fp{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:13px}
.row.usb{flex-wrap:wrap;row-gap:10px}.row.usb>div{flex:1 1 280px;min-width:0}.row.usb .sw{display:flex;justify-content:flex-start;align-items:center;gap:10px;margin-top:8px;color:var(--muted);font-size:15px}
.net-durs{display:flex;flex-wrap:wrap;gap:8px;margin-top:12px}
.net-opt{position:relative;display:inline-flex;cursor:pointer}
.net-opt input{position:absolute;opacity:0;pointer-events:none}
.net-opt span{display:inline-block;padding:7px 14px;border-radius:999px;border:1px solid var(--edge);background:var(--glass);color:var(--muted);font-size:14px;font-weight:500}
.net-opt:hover span{background:var(--hover)}
.net-opt input:checked+span{background:linear-gradient(90deg,var(--sky),var(--violet));color:#0a0b0f;border-color:transparent}
.net-opt input:focus-visible+span{outline:2px solid var(--sky);outline-offset:3px}
@media (max-width:640px){.row.net>div{flex-basis:100%}}</style>"""
    }
}
