/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HomeMoves
import dev.glassworks.secrets.SecretPrefs
import java.util.UUID

/**
 * Between the one Home Assistant a wall panel is set to, in [KioskPrefs]'s own settings, and Pocket's [Homes].
 *
 * A sign-in is in one of the two places at every moment, and for a moment in both: it's stored in the new one before the
 * old one lets go. So each step here can be cut off anywhere, and run again.
 */
internal object HomesMove {

    /**
     * [prefs]'s homes, ready to use, with the app in Pocket: what Pocket kept as the app's one Home Assistant is the first
     * home by then. Null while that can't be done, with the key store out: [prefs] answers from its own settings then.
     */
    fun ready(prefs: KioskPrefs): Homes? {
        val homes = prefs.homesFile
        if (homes.started && !prefs.signInFile.contains(REFRESH_TOKEN)) return homes
        return synchronized(Homes.lock) {
            // Meanwhile a wall panel again ([toPanel]): the sign-in in its settings is where it belongs.
            if (!prefs.pocket) return@synchronized null
            val token = prefs.refreshTokenSecret()
            if (!homes.started) {
                if (token == SecretPrefs.Secret.Unavailable) return@synchronized null
                val (home, auth) = panels(prefs)
                if (!homes.start(home, auth)) return@synchronized null
            } else if (token is SecretPrefs.Secret.Value) {
                val auth = signIn(prefs)
                // Cut off before, the home has it. Anything else is a sign-in nobody knows here: a home of its own.
                if (auth != null && homes.withSignIn(auth.refreshToken) == null && homes.add(auth.haBase, "", signIn = auth) == null) return@synchronized homes
            }
            if (token is SecretPrefs.Secret.Value || prefs.signInEnded) forgetSignIn(prefs)
            homes
        }
    }

    /** The app becomes Pocket: the panel's Home Assistant is the home that opens. False when it couldn't be saved. */
    fun toPocket(prefs: KioskPrefs): Boolean = synchronized(Homes.lock) {
        if (prefs.lentEnded && !endLent(prefs)) return false
        val token = prefs.refreshTokenSecret()
        val homes = prefs.homesFile
        if (token == SecretPrefs.Secret.Unavailable) {
            // The key store is out. The first time the panel's settings stay in use and move once it's back ([ready]). With
            // homes there already they'd be left behind: the panel stays one until its sign-in can be read.
            if (homes.started) return false
        } else {
            val (home, auth) = panels(prefs)
            prefs.settingsFile.edit().putString(PANELS_SIGN_IN, auth?.let { KioskPrefs.markOf(it.refreshToken) }.orEmpty()).commit()
            if (!(if (homes.started) takeBack(homes, home, auth) else homes.start(home, auth))) return false
        }
        prefs.pocket = true
        if (!prefs.pocket) return false // it couldn't be saved
        ready(prefs)
        true
    }

    /** The app becomes a wall panel, set to the home that's open. False, and still Pocket, when that couldn't be saved. */
    fun toPanel(prefs: KioskPrefs): Boolean = synchronized(Homes.lock) {
        val homes = ready(prefs)
        if (homes != null) {
            if (!homes.signInsReadable) return false
            val home = homes.current
            val auth = home?.let { homes.signInAt(it, homes.reach(it)) } // a panel has the one address
            val before = homes.lent
            val e = prefs.settingsFile.edit()
            whose(prefs, before, home, auth, e)
            fun put(key: String, value: String?) { if (value.isNullOrEmpty()) e.remove(key) else e.putString(key, value) }
            put(KioskPrefs.KEY_URL, home?.dashboard)
            put(HA_URL, home?.address?.url)
            put(HA_URL_SOURCE, home?.address?.source)
            // Never another one's left behind: the panel would follow the Home Assistant with that id (HaChoice).
            put(HA_URL_ID, home?.address?.id)
            e.putBoolean(HA_URL_CHOSEN, home?.address?.chosen == true)
            put(DASHBOARDS, home?.dashboards)
            put(KioskPrefs.KEY_NAME_IN_HOME, null)
            put(KioskPrefs.KEY_HA_COLORS, home?.colors)
            put(KioskPrefs.KEY_HA_ACCENT_CHOSEN, home?.accentChosen?.let(KioskPrefs::flagText))
            put(KioskPrefs.KEY_HA_DARK, home?.dark?.let(KioskPrefs::darkText))
            if (!e.commit()) return false
            if (!homes.lend(home?.id)) return false // after whose it is: cut off in between, the next try still knows the home before
            val saved = if (auth == null) forgetSignIn(prefs)
                else prefs.signInFile.edit().putString(REFRESH_TOKEN, auth.refreshToken).putString(HA_BASE, auth.haBase).putString(CLIENT_ID, auth.clientId).commit()
            if (!saved) return false
        }
        prefs.pocket = false
        !prefs.pocket
    }

    /**
     * What it means for the panel's place that it comes back with [home], and not with what it was set to, which the settings
     * still have: the same as any other change of its address ([HomeMoves]), saved in [e] with that. [before] is the home it
     * became Pocket with. Its own sign-in goes along only with the same Home Assistant: then it has only moved.
     */
    private fun whose(prefs: KioskPrefs, before: Home?, home: Home?, auth: StoredAuth?, e: SharedPreferences.Editor) {
        val panel = prefs.asPanel()
        val mark = prefs.settingsFile.getString(PANELS_SIGN_IN, null)
        val own = if (mark == null) home?.id == before?.id else auth != null && mark == KioskPrefs.markOf(auth.refreshToken)
        val moves = HomeMoves(panel)
        val to = home?.let { panel.baseOf(it.dashboard, it.address?.url.orEmpty()) }
        val id = home?.address?.id ?: home?.haId
        when {
            to != null && FrontendUrls.sameOrigin(panel.haBase, to) -> moves.sameAddress(id, others = before != null && before.id != home.id)(e)
            own && mark != null -> Unit
            else -> moves.changed(to, id)(e)
        }
        if (auth != null && !own) panel.otherSignIn(e)
    }

    /** The panel's Home Assistant, [now] with [auth], back among [homes]: usually the one the panel was given ([toPanel]). */
    private fun takeBack(homes: Homes, now: Home?, auth: StoredAuth?): Boolean {
        if (now == null) return true
        val lent = homes.lent
        val same = auth?.let { homes.withSignIn(it.refreshToken) }
            ?: lent?.takeIf { OAuth.origin(it.base.orEmpty()) == OAuth.origin(now.base.orEmpty()) }
        val home = same ?: homes.add(now.address?.url.orEmpty(), now.address?.source.orEmpty(), signIn = auth) ?: return false
        val changed = homes.change(home.id) { previous ->
            val address = now.address?.let { a ->
                val kept = previous.address?.takeIf { it.url == a.url }
                if (kept == null) a else a.copy(checked = kept.checked, plain = kept.plain)
            }
            previous.copy(dashboard = now.dashboard, address = address, colors = now.colors, accentChosen = now.accentChosen, dark = now.dark, dashboards = now.dashboards)
        }
        // Signed in anew as a panel: the sign-in the home had is over at Home Assistant. With none, the home keeps its own: a
        // sign-out has ended it already ([signedOutAsPanel]), and a refusal may have been another house's Home Assistant's.
        if (!changed || !homes.signInsReadable) return false
        if (auth != null && homes.signIn(home.id) != auth) runCatching { homes.keepSignIn(home.id, auth) }.getOrElse { return false }
        return homes.open(home.id)
    }

    /**
     * Someone signed out of [auth] as a wall panel. The home the panel was given ([toPanel]) is signed out too, whether or not
     * Home Assistant could be told: it's the same sign-in, which the panel may have had for the home's other address, or a new
     * one at the same Home Assistant. False when that couldn't be saved. An app that was never Pocket has none.
     */
    fun signedOutAsPanel(prefs: KioskPrefs, auth: StoredAuth): Boolean = synchronized(Homes.lock) {
        val homes = prefs.homesFile
        val lent = homes.takeIf { it.started }?.lent ?: return true
        if (homes.signInsReadable && homes.signIn(lent.id)?.let { it.refreshToken == auth.refreshToken || it.isFor(auth.haBase) } != true) return true
        runCatching { homes.keepSignIn(lent.id, null) }.isSuccess
    }

    /**
     * Another Home Assistant has the place of the one the panel was with, at the same address ([KioskPrefs.lentEnded]): the home the
     * panel was given ([toPanel]) is signed out. Not where the panel has that very sign-in and keeps it, as then it's the next
     * one's. False when that can't be said or saved now.
     */
    fun endLent(prefs: KioskPrefs): Boolean = synchronized(Homes.lock) {
        val homes = prefs.homesFile
        val lent = homes.takeIf { it.started }?.lent
        if (lent != null) {
            if (!homes.signInsReadable) return false
            val had = homes.signIn(lent.id)
            val panels = prefs.refreshTokenSecret()
            if (panels == SecretPrefs.Secret.Unavailable) return false
            if (had != null && (panels as? SecretPrefs.Secret.Value)?.text != had.refreshToken &&
                runCatching { homes.keepSignIn(lent.id, null) }.isFailure) return false
        }
        prefs.lentEnded = false
        true
    }

    /** The panel's settings as a home, or null while it's set to none. */
    private fun panels(prefs: KioskPrefs): Pair<Home?, StoredAuth?> {
        val sp = prefs.settingsFile
        fun text(key: String, none: String? = null) = sp.getString(key, none)?.takeIf { it.isNotBlank() }
        val auth = signIn(prefs)
        val address = text(HA_URL, "")
        val dashboard = text(KioskPrefs.KEY_URL)
        if (address == null && dashboard.let { it == null || it.equals(KioskPrefs.AUTO, ignoreCase = true) } && auth == null) return null to null
        val home = Home(
            UUID.randomUUID().toString(), dashboard = dashboard ?: KioskPrefs.AUTO,
            address = (address ?: auth?.haBase?.takeIf { dashboard == null })?.let {
                HomeAddress(it, text(HA_URL_SOURCE, "").orEmpty(), text(HA_URL_ID).takeIf { address != null },
                    address != null && sp.getBoolean(HA_URL_CHOSEN, false))
            },
            vitro = sp.getBoolean(KioskPrefs.KEY_POCKET_VITRO_ENABLED, true).takeIf { sp.contains(KioskPrefs.KEY_POCKET_VITRO_ENABLED) },
            colors = text(KioskPrefs.KEY_HA_COLORS), accentChosen = KioskPrefs.flagOf(text(KioskPrefs.KEY_HA_ACCENT_CHOSEN)), dark = KioskPrefs.darkOf(text(KioskPrefs.KEY_HA_DARK)), dashboards = text(DASHBOARDS, "").orEmpty(),
            space = "", used = auth != null,
        )
        return home to auth
    }

    private fun signIn(prefs: KioskPrefs): StoredAuth? {
        val token = (prefs.refreshTokenSecret() as? SecretPrefs.Secret.Value)?.text ?: return null
        return StoredAuth(prefs.signInFile.getString(HA_BASE, null) ?: return null, prefs.signInFile.getString(CLIENT_ID, null) ?: return null, token)
    }

    private fun forgetSignIn(prefs: KioskPrefs): Boolean = prefs.signInFile.edit().remove(REFRESH_TOKEN).remove(HA_BASE).remove(CLIENT_ID).commit()

    private const val HA_URL = "ha_url"
    private const val HA_URL_SOURCE = "ha_url_source"
    private const val HA_URL_ID = "ha_url_id"
    private const val HA_URL_CHOSEN = "ha_url_chosen"
    private const val DASHBOARDS = "dashboards"
    private const val REFRESH_TOKEN = "refresh_token"
    private const val HA_BASE = "ha_base"
    private const val CLIENT_ID = "client_id"

    /** Which sign-in the panel had as it became Pocket ([KioskPrefs.markOf]), "" for none. */
    private const val PANELS_SIGN_IN = "pocket_panels_sign_in"
}
