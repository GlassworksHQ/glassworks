/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell.esc

/**
 * ADB security controls on Manage → Security (#435):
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
     */
    fun cards(v: ManagePages.Viewer, shown: String?, netShown: String? = null): String {
        val result = Result.entries.firstOrNull { it.key == shown }
        val status = result?.let { status(it.ok, it.text) }.orEmpty()
        val notice = computers.notice()?.let { status(false, it) }.orEmpty()
        val asking = computers.asking()
        val noneAsking = NONE_ASKING
        val ask = when {
            asking == null -> HTML.fill("note", "text" to noneAsking)
            !v.homeAssistant -> HTML.fill("asking", "title" to manageText("manage.usb.asking"), "about_html" to about(asking, null), "fix" to NEEDS_HA)
            else -> HTML.fill("allow", "action" to ALLOW, "csrf_html" to csrf(v), "fingerprint" to asking.fingerprint,
                "title" to manageText("manage.usb.asking"), "about_html" to about(asking, null), "remember_html" to remember(),
                "working" to manageText("manage.usb.allowing"), "label" to manageText("manage.usb.allow"))
        }
        val list = computers.list()
        val none = if (computers.listsInstaller) NONE_ALLOWED else NONE_LISTED
        val rows = if (list.isEmpty()) HTML.fill("note", "text" to none) else list.joinToString("") { l ->
            val remove = if (v.homeAssistant) HTML.fill("remove", "action" to REMOVE, "csrf_html" to csrf(v), "fingerprint" to l.key.fingerprint,
                "working" to manageText("manage.usb.removing"), "label" to manageText("manage.usb.remove")) else ""
            val added = when {
                l.installer -> INSTALLED
                l.addedMs > 0 -> if (l.by.isNotEmpty()) manageText("manage.usb.addedBy", "time" to time(l.addedMs), "user" to l.by)
                    else manageText("manage.usb.added", "time" to time(l.addedMs))
                else -> ALLOWED_ELSEWHERE
            }
            val title = if (l.installer && l.key.name == KILN_KEY) "Kiln" else l.key.name ?: manageText("manage.usb.computer")
            HTML.fill("listed", "title" to title, "about_html" to about(l.key, added), "remove_html" to remove)
        }
        val subtitle = manageText("manage.usb.debug")
        return HTML.fill("card", "title" to manageText("manage.usb.new"), "side_html" to HTML.fill("line", "text" to subtitle), "body_html" to notice + status + ask) +
            HTML.fill("card", "title" to manageText("manage.usb.allowed"), "side_html" to HTML.fill("line", "text" to list.size.toString()), "body_html" to rows) +
            HTML.fill("style") + HTML.fill("script", "src" to ManagePages.SECURITY_SCRIPT)
    }

    /** A status line: a green dot when [ok], else red. */
    private fun status(ok: Boolean, text: String) =
        HTML.fill("status", "bad" to (if (ok) "" else " bad"), "dot" to (if (ok) "ok" else "bad"), "text" to text)

    /** The "each time it connects" switch: off, Allow lets the computer in for this connection only. */
    private fun remember() = HTML.fill("remember", "text" to manageText("manage.usb.remember"))

    /** A computer's lines: [what] (or its name, when it gives one), then its fingerprint. */
    private fun about(key: AdbKey, what: String?): String {
        val line = what ?: key.name?.let { manageText("manage.usb.name", "it" to it) }
        return line?.let { HTML.fill("line", "text" to it) }.orEmpty() +
            HTML.fill("fingerprint", "label" to manageText("manage.usb.fingerprint"), "fingerprint_html" to esc(key.fingerprint).replace(":", ":<wbr>"))
    }

    private fun csrf(v: ManagePages.Viewer) = HTML.fill("csrf", "csrf" to v.csrf)

    /**
     * A signed-in POST to [path], one of this card's, or null when it isn't. [who] made it; [homeAssistant]: it
     * signed in with Home Assistant. Answers with the Security page and what happened ([Result]).
     */
    fun post(path: String, form: Map<String, String>, who: String, homeAssistant: Boolean): HttpResponse? {
        if (path != ALLOW && path != REMOVE) return null
        val fingerprint = form["fingerprint"].orEmpty()
        if (!FINGERPRINT.matches(fingerprint)) return HttpResponse.text(400, manageText("manage.usb.invalid"))
        val what = if (path == ALLOW) "allow adb key $fingerprint" else "remove adb key $fingerprint from the allowed list"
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
        // Stock Android 10's adbd can hand Android's answer to another connection (a listed computer already connected), so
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

        /** A lease's time left in short words, in the panel's language (`30 min`, `1 hr 15 min`, `1 day`). */
        fun formatRemaining(seconds: Long): String {
            if (seconds < 60L) return manageText("manage.net.underMin")
            val totalMin = (seconds + 59L) / 60L
            val hours = totalMin / 60L
            val remMin = totalMin % 60L
            return when {
                hours >= 24L && remMin == 0L && hours % 24L == 0L -> manageText("manage.net.days", "n" to hours / 24L)
                hours >= 1L && remMin == 0L -> manageText("manage.net.hours", "n" to hours)
                hours >= 1L -> manageText("manage.net.hoursMin", "h" to hours, "m" to remMin)
                else -> manageText("manage.net.min", "m" to totalMin)
            }
        }

        /** The Security page's ADB markup ([Fragments]): no words in it, they come from the catalog. */
        private val HTML = Fragments("/dev/glassworks/manage/usb.html")
    }
}
