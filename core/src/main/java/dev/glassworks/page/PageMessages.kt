/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.page

import android.content.Context
import android.util.Log
import dev.glassworks.KioskPrefs
import dev.glassworks.PageConnect
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.engine.PagePort
import dev.glassworks.theme.Themes
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.LocalName
import org.json.JSONObject

/**
 * What a page and the app tell each other (assets/extension/content.js, and Vitro's own page), for any activity that
 * shows one: the app's state and settings, the sign-in ([PageAuth]), and what Home Assistant's frontend reports about
 * itself. Called on the main thread.
 */
internal class PageMessages(context: Context, private val prefs: KioskPrefs, private val auth: PageAuth, private val host: Host) {

    /** The activity around the page. */
    interface Host {
        /** Runs [block] on the main thread, later. The activity may be gone by then. */
        fun post(block: () -> Unit)

        /** The app's state now, for the page (presence, light, screen, voice). */
        fun state(): JSONObject

        /** The settings the page follows (Full screen's header and sidebar, whether to copy HA's storage). */
        fun config(): JSONObject

        /** The engine uses a copy of the page's `localStorage` ([dev.glassworks.engine.Engine.keepsPageStorage]). */
        val keepsPageStorage: Boolean

        /** Home Assistant's own launch screen is up: the page is on its way. */
        fun launching()

        /**
         * The top-level page is drawn, for [why]; its frame is on the glass [settleMs] later. [signInPage]: it's Home
         * Assistant's sign-in page, so no dashboard.
         */
        fun ready(why: String, settleMs: Long, signInPage: Boolean)

        /** Someone tapped Home Assistant's own row for the app's settings. It has one only when [config] says so (`settingsScreen`). */
        fun openSettings() {}

        /** One of Home Assistant's dialogs opened on its page, or the last of them is gone ([open] false). */
        fun dialog(open: Boolean) {}
    }

    private val app = context.applicationContext

    fun onConnect(port: PagePort) = PageConnect.greet(port, host.state(), host.config())

    /**
     * Request/response over the native port (content.js `request()`): `{type, id, ...}` in,
     * `{type: "reply", id, ...}` out. Used instead of sendNativeMessage replies, which don't reach
     * the page in this GeckoView build ("Invalid event data for callback").
     */
    fun onMessage(m: JSONObject, port: PagePort) {
        if (m.optString("type") == "dashboards") { onDashboards(m, port); return }
        if (m.optString("type") == "haTheme") { onHaTheme(m, port); return }
        if (m.optString("type") == "pageStorage") { onPageStorage(m, port); return }
        if (m.optString("type") == "ready") { onReady(port, m.optString("why"), m.optLong("settleMs")); return }
        if (m.optString("type") == "launch") {
            if (port.topLevel) host.post(host::launching)
            return
        }
        if (m.optString("type") == "settings") {
            if (port.topLevel && FrontendUrls.sameOrigin(port.url, prefs.haBase)) host.post(host::openSettings)
            return
        }
        if (m.optString("type") == "dialog") {
            if (port.topLevel && FrontendUrls.sameOrigin(port.url, prefs.haBase)) host.post { host.dialog(m.optBoolean("open")) }
            return
        }
        val id = m.optInt("id", -1)
        if (id < 0) return
        val pageSignIn = auth.signInNumber
        fun reply(o: JSONObject?) {
            host.post {
                // The account can change at the same address while the main thread is busy.
                val stale = o?.has("access_token") == true && pageSignIn != HaAuth.signInGeneration
                val out = if (o == null || stale) JSONObject().put("success", false) else o
                out.put("type", "reply").put("id", id)
                runCatching { port.post(out) }
            }
        }
        when (m.optString("type")) {
            "config" -> reply(JSONObject().put("config", host.config()))
            "state" -> reply(JSONObject().put("state", host.state()))
            "getExternalAuth" -> auth.accessToken(port.url, port.topLevel, m.optBoolean("force"), ::reply)
            "revokeExternalAuth" -> auth.signOut(port.url, port.topLevel, ::reply)
            else -> reply(null)
        }
    }

    /**
     * `{type: "ready"}` from content.js: the top-level page is drawn (Home Assistant removed its own
     * launch screen), so the connecting screen cross-fades into it and the frontend's white splash never
     * shows (#63 round 2). [settleMs]: how much later its frame is on the glass. A frame's word doesn't count.
     */
    private fun onReady(sender: PagePort, why: String, settleMs: Long) {
        if (!sender.topLevel) { Log.i(TAG, "A frame said ready ($why): ignored"); return }
        if (!FrontendUrls.isAuthorizePage(sender.url, HaAuth.signedInBase)) auth.redirectGuard.reset()
        host.ready(why, settleMs, signInPage = FrontendUrls.isAuthorizePage(sender.url, prefs.haBase))
    }

    /** For the log: which page said it, but on a phone no address. */
    private fun from(sender: PagePort) = if (prefs.pocket) "" else " from ${sender.url?.let(LocalName::forLog) ?: "no page"}"

    /**
     * `{type: "dashboards", json: "[{url_path,title}]"}` from the HA frontend (content.js, the page's
     * own `lovelace/dashboards/list`), for the ESPHome "Dashboard" select. Only the top-level page on
     * the Home Assistant the panel uses is believed.
     */
    private fun onDashboards(m: JSONObject, sender: PagePort) {
        if (!sender.topLevel || !FrontendUrls.sameOrigin(sender.url, prefs.haBase)) {
            Log.w(TAG, "dashboard list${from(sender)} ignored (not the Home Assistant in use)")
            return
        }
        val page = auth.home
        val pageSignIn = auth.signInNumber
        if (!auth.stillUp(page) || pageSignIn != HaAuth.signInGeneration) return
        val list = DashboardOptions.parse(m.optString("json")) ?: return
        Log.d(TAG, "${list.size} dashboard(s) from the frontend")
        if (pageSignIn == HaAuth.signInGeneration) Dashboards.report(list)
    }

    /**
     * `{type: "pageStorage", json, at}` from the HA frontend (content.js: the page's `localStorage`, credentials left out),
     * kept for cards that run outside Home Assistant's origin, Vitro's web islands (#881, [HaPageStorage]). Only the
     * top-level page on the Home Assistant the panel uses is believed, as with the dashboards. Kept only while the
     * engine uses it (Vitro on): with Vitro off, the app keeps no copy of HA's storage.
     */
    private fun onPageStorage(m: JSONObject, sender: PagePort) {
        if (!host.keepsPageStorage || !auth.current || auth.signInNumber != HaAuth.signInGeneration) return
        val url = sender.url
        if (!sender.topLevel || url == null || !FrontendUrls.sameOrigin(url, prefs.haBase)) return
        val json = m.optString("json").ifEmpty { return }
        val at = m.optLong("at").takeIf { it > 0 } ?: System.currentTimeMillis()
        HaPageStorage.putLater(app, url, json, at, sender.storageContext)
    }

    /**
     * `{type: "haTheme", dark?, primary?, accent?, background?}` from the HA frontend (content.js: the page's
     * `hass.themes.darkMode` and its theme colors as `#rrggbb`), for the overlays that follow Home Assistant's dark mode
     * or take its colors (#691). Only the top-level page on the Home Assistant the panel uses is believed, as with the
     * dashboards; saved, so the overlays have them from the next start. A part that isn't one is left as it was.
     */
    private fun onHaTheme(m: JSONObject, sender: PagePort) {
        if (!sender.topLevel || !FrontendUrls.sameOrigin(sender.url, prefs.haBase)) {
            Log.w(TAG, "theme${from(sender)} ignored (not the Home Assistant in use)")
            return
        }
        val dark = m.opt("dark") as? Boolean
        fun colour(k: String) = (m.opt(k) as? String)?.let(Themes::colour)
        val primary = colour("primary"); val background = colour("background")
        val colors = if (primary != null && background != null) Themes.Palette(primary, colour("accent") ?: primary, background) else null
        val accentChosen = m.opt("accentChosen") as? Boolean
        val page = auth.home
        host.post {
            if (!auth.stillUp(page)) return@post
            if (dark != null && prefs.haDark != dark) { prefs.haDark = dark; Log.i(TAG, "Home Assistant is in ${if (dark) "dark" else "light"} mode") }
            if (colors != null && (prefs.haColors != colors || prefs.haAccentChosen != accentChosen)) {
                prefs.setHaColors(colors, accentChosen)
                Log.i(TAG, "Home Assistant's theme colors changed")
            }
        }
    }

    private companion object {
        const val TAG = "Glassworks"
    }
}
