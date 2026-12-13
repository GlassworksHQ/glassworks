/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell.esc

/**
 * "Allow a new computer" on the Security page (#435), where the app can answer "Allow USB debugging?" itself
 * ([AdbComputers]), or where a frame's root side keeps `adb_keys` (another [UsbComputers]): the computer asking now
 * with its fingerprint and Allow, and the allowed list with Remove.
 * Allowing and removing need a browser signed in with Home Assistant, which lets in administrators only; one
 * signed in with the panel's code sees the cards without their buttons. Each try goes to the Log with the
 * computer's fingerprint, never its key.
 */
class ManageUsbDebugging(
    private val computers: UsbComputers,
    /** A time as the Log shows it ([ManagePages.time]). */
    private val time: (Long) -> String,
    /** A line for the Log. */
    private val event: (String) -> Unit,
) {
    /** The two cards, after the Security page's own. [shown]: the `usb` mark of the last change ([Result]). */
    fun cards(v: ManagePages.Viewer, shown: String?): String {
        val result = Result.entries.firstOrNull { it.key == shown }
        val status = result?.let { """<div class="st${if (it.ok) "" else " bad"}"><i class="dot ${if (it.ok) "ok" else "bad"}"></i><span>${esc(it.text)}</span></div>""" }.orEmpty()
        val notice = computers.notice()?.let { """<div class="st bad"><i class="dot bad"></i><span>${esc(it)}</span></div>""" }.orEmpty()
        val asking = computers.asking()
        val ask = when {
            asking == null -> """<div class="row static note"><span>${esc(NONE_ASKING)}</span></div>"""
            !v.homeAssistant -> """<div class="row static"><div><b>${esc(manageText("manage.usb.asking"))}</b>${about(asking, null)}<span class="fix">${esc(NEEDS_HA)}</span></div></div>"""
            else -> """<form class="row usb" method="post" action="$ALLOW">${csrf(v)}<input type="hidden" name="fingerprint" value="${esc(asking.fingerprint)}">""" +
                """<div><b>${esc(manageText("manage.usb.asking"))}</b>${about(asking, null)}${remember()}</div>""" +
                """<button class="pill sm primary" type="submit">${esc(manageText("manage.usb.allow"))}</button></form>"""
        }
        val list = computers.list()
        val none = if (computers.listsInstaller) NONE_ALLOWED else NONE_LISTED
        val rows = if (list.isEmpty()) """<div class="row static note"><span>${esc(none)}</span></div>""" else list.joinToString("") { l ->
            val remove = if (v.homeAssistant) """<form method="post" action="$REMOVE">${csrf(v)}<input type="hidden" name="fingerprint" value="${esc(l.key.fingerprint)}"><button class="pill sm" type="submit">${esc(manageText("manage.usb.remove"))}</button></form>""" else ""
            val added = when {
                l.installer -> INSTALLED
                l.addedMs > 0 -> if (l.by.isNotEmpty()) manageText("manage.usb.addedBy", "time" to time(l.addedMs), "user" to l.by)
                    else manageText("manage.usb.added", "time" to time(l.addedMs))
                else -> ALLOWED_ELSEWHERE
            }
            val title = if (l.installer && l.key.name == KILN_KEY) "Kiln" else l.key.name ?: manageText("manage.usb.computer")
            """<div class="row static usb"><div><b>${esc(title)}</b>${about(l.key, added)}</div>$remove</div>"""
        }
        return """<section class="card list"><div class="lh"><b>${esc(manageText("manage.usb.new"))}</b><span>${esc(manageText("manage.usb.debug"))}</span></div>$notice$status$ask</section>""" +
            """<section class="card list"><div class="lh"><b>${esc(manageText("manage.usb.allowed"))}</b><span>${list.size}</span></div>$rows</section>$CSS"""
    }

    /** The "each time it connects" switch: off, Allow lets the computer in for this connection only. */
    private fun remember() =
        """<label class="sw"><input type="checkbox" name="remember" value="1" checked> ${esc(manageText("manage.usb.remember"))}</label>"""

    /** A computer's lines: [what] (or its name, when it gives one), then its fingerprint. */
    private fun about(key: AdbKey, what: String?): String {
        val line = what ?: key.name?.let { manageText("manage.usb.name", "it" to it) }
        return (line?.let { "<span>${esc(it)}</span>" }.orEmpty()) + """<span class="fp">${esc(manageText("manage.usb.fingerprint"))} ${esc(key.fingerprint).replace(":", ":<wbr>")}</span>"""
    }

    private fun csrf(v: ManagePages.Viewer) = """<input type="hidden" name="csrf" value="${esc(v.csrf)}">"""

    /**
     * A signed-in POST to [path], one of this card's, or null when it isn't. [who] made it; [homeAssistant]: it
     * signed in with Home Assistant. Answers with the Security page and what happened ([Result]).
     */
    fun post(path: String, form: Map<String, String>, who: String, homeAssistant: Boolean): HttpResponse? {
        if (path != ALLOW && path != REMOVE) return null
        val fingerprint = form["fingerprint"].orEmpty()
        if (!FINGERPRINT.matches(fingerprint)) return HttpResponse.text(400, manageText("manage.usb.invalid"))
        val what = if (path == ALLOW) "allow adb key $fingerprint over USB" else "remove adb key $fingerprint from the allowed list"
        if (!homeAssistant) {
            event(refusedWithoutHa(who, what))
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

    /** What the last allow or remove did, as the page says it. */
    enum class Result(val key: String, val ok: Boolean, private val message: () -> String) {
        // Stock Android 10's adbd can hand Android's answer to another connection (a listed computer already plugged in), so
        // the computer waiting gets in only when it connects again. The S1 patches that (adb-keys.md); other frames may not.
        ONCE("once", true, { manageText("manage.usb.once") }),
        FROM_NOW_ON("allowed", true, { manageText("manage.usb.always") }),
        REMOVED("removed", true, { manageText("manage.usb.removed") }),
        CHANGED("changed", false, { manageText("manage.usb.changed") }),
        NONE("none", false, { manageText("manage.usb.none") }),
        FULL("full", false, { manageText("manage.usb.full") }),
        GONE("gone", false, { manageText("manage.usb.gone") }),
        FAILED("failed", false, { manageText("manage.change.failed") }),
        UNCONFIRMED("unconfirmed", false, { manageText("manage.usb.unconfirmed") }),
        REFUSED_NONE_WAITING("notwaiting", false, { manageText("manage.usb.notWaiting") }),
        REFUSED("refused", false, { manageText("manage.usb.another") }),
        NOT_REMEMBERED("unsaved", false, { manageText("manage.usb.unsaved") }),
        NOT_REMOVED("notremoved", false, { manageText("manage.usb.notRemoved") }),
        NO_ANSWER("noanswer", false, { manageText("manage.usb.timeout") }),
        SIGN_IN("signin", false, { NEEDS_HA });

        val text: String get() = message()
    }

    companion object {
        /** The Log's line when someone signed in with the panel's code alone tried [what], which needs Home Assistant. */
        fun refusedWithoutHa(who: String, what: String) = "$who tried to $what: refused, that needs a Home Assistant sign-in"

        const val ALLOW = "/security/usb/allow"
        const val REMOVE = "/security/usb/remove"
        private val FINGERPRINT = Regex("(?:[0-9A-F]{2}:){15}[0-9A-F]{2}")
        val NEEDS_HA: String get() = manageText("manage.usb.admin")
        val NONE_ASKING: String get() = manageText("manage.usb.waiting")
        val NONE_LISTED: String get() = manageText("manage.usb.empty")
        /** The list's note where it holds the installer's computer too ([UsbComputers.listsInstaller]): truly empty. */
        val NONE_ALLOWED: String get() = manageText("manage.usb.noComputers")
        /** The computer that installed Glassworks, where the list holds it. */
        val INSTALLED: String get() = manageText("manage.usb.installer")
        /** The name Kiln gives its browser key (kiln/packages/adb, KEY_NAME). */
        const val KILN_KEY = "kiln@glassworks"
        /** A listed computer nobody recorded adding on this page: let in on the panel's own screen. */
        val ALLOWED_ELSEWHERE: String get() = manageText("manage.usb.local")
        private const val CSS = """<style>.row .fp{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:13px}
.row.usb{flex-wrap:wrap;row-gap:10px}.row.usb>div{flex:1 1 280px;min-width:0}.row.usb .sw{display:flex;justify-content:flex-start;align-items:center;gap:10px;margin-top:8px;color:var(--muted);font-size:15px}</style>"""
    }
}
