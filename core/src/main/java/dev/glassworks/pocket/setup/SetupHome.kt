/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.TokenResult
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.Home
import dev.glassworks.pocket.HomeAddress
import dev.glassworks.pocket.HomeConnection
import dev.glassworks.pocket.HomeNear
import dev.glassworks.pocket.HomeTokens
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.Homes
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.secrets.SecretPrefs

/**
 * What [PocketSetupActivity] ends with: a home, and how the app gets in. This is the one place that writes it down. On a
 * first run there are no homes yet, and it goes into the app's own settings ([save]), which become the first home once the
 * app is Glassworks Pocket ([becomePocket]). After that a home joins the others as someone signs in to it ([add]).
 */
internal class SetupHome(
    /** Its origin: "http://homeassistant.local:8123". */
    val url: String,
    /** How it was found: [HaDiscovery.SOURCE_MDNS] or [HaDiscovery.SOURCE_MANUAL]. */
    val source: String,
    /** Its own name, "" while nobody has said. */
    val name: String = "",
    /** The sign-in made in the setup, or null before that. */
    val auth: StoredAuth? = null,
    /** The dashboard that opens, by its path. Null: Home Assistant's default. */
    val dashboard: String? = null,
    /** Which of the app's homes it is, once it's one of them ([add]). */
    val id: String? = null,
    /** Someone typed its "http://" ([dev.glassworks.pocket.HomeAddress.plain]). */
    val plain: Boolean = false,
    /** The network the sign-in was made on: the home's, if it was made at its address there. */
    val on: HomeNetwork? = null,
) {
    fun with(name: String = this.name, auth: StoredAuth? = this.auth, dashboard: String? = this.dashboard, id: String? = this.id, on: HomeNetwork? = this.on) = SetupHome(url, source, name, auth, dashboard, id, plain, on)

    private val opensWith get() = dashboard?.let { "$url/$it" } ?: KioskPrefs.AUTO

    companion object {
        /**
         * Pocket: [home], signed in, is one of the app's homes from here on. It isn't open yet, and until it is it counts as
         * unfinished ([Home.adding]). [space] has the storage its login page used ([Homes.newSpace]). Null when it couldn't
         * be saved.
         */
        fun add(context: Context, home: SetupHome, space: String?): SetupHome? =
            KioskPrefs(context).homes?.add(home.url, home.source, home.name.ifEmpty { null }, home.opensWith, home.auth, space, adding = true, plain = home.plain, on = home.on)?.let { home.with(id = it.id) }

        /** Pocket: the home that was [add]ed and never opened, or null. Also null while the key store can't open its sign-in. */
        fun unfinished(context: Context): SetupHome? {
            val homes = KioskPrefs(context).homes ?: return null
            val home = homes.all.firstOrNull { it.adding } ?: return null
            return SetupHome(home.base ?: return null, home.address?.source.orEmpty(), home.name.orEmpty(), homes.signIn(home.id) ?: return null, id = home.id, plain = home.address?.plain == true)
        }

        /** Nobody wants [home], which was [add]ed: it goes, and its sign-in ends. Not once it has been opened. False when it couldn't be removed. */
        fun drop(context: Context, home: SetupHome): Boolean =
            home.id == null || KioskPrefs(context).homes?.get(home.id)?.adding != true || HaAuth.removeHome(home.id)

        /** Pocket: opens [home], which was [add]ed, with its dashboard. Close the last home's page first. False when it couldn't be saved. */
        fun open(context: Context, home: SetupHome): Boolean {
            val homes = KioskPrefs(context).homes ?: return false
            val id = home.id ?: return false
            return homes.change(id) { it.copy(name = home.name.ifEmpty { null } ?: it.name, dashboard = home.opensWith) } && open(context, id)
        }

        /** [open] for a home as it is. One that was open and that nobody ever signed in to goes, as it does in [PocketActivity]. */
        fun open(context: Context, id: String): Boolean {
            HaAuth.init(context)
            val before = KioskPrefs(context).homes?.current
            if (!HaAuth.openHome(id)) return false
            KioskPrefs(context).homes?.let { HomeNear.chosen(context, it) } // also on another home's Wi-Fi
            if (before != null && before.id != id && !before.used) HaAuth.removeHome(before.id)
            return true
        }

        /** Ends a first run: the app is Glassworks Pocket, and [home] its only home. False when that couldn't be saved. */
        fun becomePocket(context: Context, runtime: GlassworksRuntime, home: SetupHome): Boolean {
            if (!save(context, home) || !PocketMode.choose(context, runtime, pocket = true)) return false
            FirstRun.done(context)
            KioskPrefs(context).homesFile.noteFirstRun(null)
            val homes = KioskPrefs(context).homes
            homes?.current?.let { now ->
                homes.change(now.id) { h ->
                    val address = h.address?.let { if (it.url == home.url) it.copy(plain = home.plain) else it }
                    h.copy(name = home.name.ifEmpty { h.name }, address = address)
                }
            }
            homes?.current?.takeIf { it.used }?.let { HaAuth.signedInAt(it.id, home.url, home.on) }
            return true
        }

        /** The app was ended just as it became Pocket: a home is written, and it isn't Pocket yet. The setup writes it again. */
        private fun noHomesYet(prefs: KioskPrefs): Boolean = prefs.pocket || !prefs.homesFile.started || prefs.homesFile.clear()

        /**
         * Keeps [home] on a first run, after each step with what's known by then, so that the setup goes on where it was
         * left. The install stays a fresh one until [FirstRun] says otherwise. False when it couldn't be saved (Android's
         * key store is out, say).
         */
        fun save(context: Context, home: SetupHome): Boolean {
            val prefs = KioskPrefs(context)
            HaAuth.init(context)
            val was = saved(context)
            if (!noHomesYet(prefs)) return false
            val before = prefs.auth
            if (before != null && before != home.auth && !end(context, prefs, was)) return false
            // One that can't be read stays, with what's known of it, until a new one takes its place: its key may be gone for good.
            val replacedUnreadable = before == null && hasSignIn(prefs)
            if (replacedUnreadable) {
                val next = home.auth ?: return false
                try { HaAuth.storeSignIn(next, "setup-in", notify = false, target = prefs) } catch (_: SignInNotStored) { return false }
            }
            if (!prefs.setHaUrl(home.url, home.source, chosen = home.source == HaDiscovery.SOURCE_MDNS)) return false // someone picked it: not one that was only found
            prefs.urlSetting = home.opensWith
            // First: a sign-in without it is good for nothing at home either, once the app was ended ([mayAsk]).
            if (home.auth != null && !prefs.homesFile.noteFirstRun(home.on?.takeIf { it.local }?.look to home.plain)) return false
            if (home.auth != null && (home.auth != before || replacedUnreadable)) {
                // Setup asks for dashboards over its checked connection. Until becomePocket, a refresh here would be the panel's.
                try { HaAuth.storeSignIn(home.auth, "setup-in", notify = false, target = prefs) } catch (_: SignInNotStored) { return false }
            }
            return true
        }

        /** What a setup that was left has kept so far, or null. An address the app only found by itself is nothing of it. */
        fun saved(context: Context): SetupHome? {
            if (FirstRun.onlyFound(context)) return null
            val prefs = KioskPrefs(context)
            val url = prefs.haUrl.ifEmpty { return null }
            return SetupHome(url, prefs.haUrlSource.ifEmpty { HaDiscovery.SOURCE_MANUAL }, auth = prefs.auth?.takeIf { it.isFor(url) },
                plain = prefs.homesFile.firstRun?.second == true, on = prefs.homesFile.firstRun?.first?.let { HomeNetwork(any = true, local = true, look = it, which = NOT_NOW) })
        }

        /** [HomeNetwork.which] of a network that's only known by its look: from before the app was ended. */
        private const val NOT_NOW = Long.MIN_VALUE

        /**
         * Whether [home]'s sign-in may go to its address now: the same rule as for a home that's open ([HomeReach.mayCarry]).
         * On a first run there's none yet, and what's known is the network it was made on.
         */
        fun mayAsk(context: Context, home: SetupHome): Boolean = connection(context, home) != null

        private fun known(context: Context, home: SetupHome): Home? {
            home.id?.let { id -> return KioskPrefs(context).homes?.get(id)?.let(HomeReach::known) }
            val made = Home("", address = HomeAddress(home.url, home.source, plain = home.plain), used = true)
            return HomeReach.known(home.on?.let { HomeReach.learnt(made, it) } ?: made)
        }

        fun connection(context: Context, home: SetupHome): HomeConnection? {
            val net = HomeNetwork.now(context)
            fun allowed() = known(context, home)?.let { h ->
                home.url == h.base && HomeReach.mayCarry(h, home.url, HomeReach.seen(h, net))
            } == true
            return if (allowed()) HomeConnection(context, home.url, net, allowed = ::allowed) else null
        }

        fun refresh(context: Context, http: HttpPoster, home: SetupHome): TokenResult? {
            val auth = home.auth?.takeIf { it.isFor(home.url) } ?: return null
            val h = known(context, home) ?: return null
            return HomeTokens(context, http, KioskPrefs(context).homes, h, HomeNetwork.now(context)) {
                known(context, home)
            }.refresh(auth)?.result
        }

        /**
         * Forgets what a first run has kept, and ends its sign-in at Home Assistant too, where its token may go. Elsewhere
         * nobody is told. All of it stays while the sign-in can't be deleted: what's known of it belongs to it.
         */
        fun forget(context: Context) {
            val prefs = KioskPrefs(context)
            val was = saved(context)
            noHomesYet(prefs)
            if (hasSignIn(prefs)) {
                HaAuth.init(context)
                if (!end(context, prefs, was)) return
            }
            prefs.homesFile.noteFirstRun(null)
            if (prefs.haUrl.isNotEmpty()) prefs.setHaUrl("", "")
            if (!prefs.isAutoUrl) prefs.urlSetting = KioskPrefs.AUTO
        }

        /** One is stored, also while the key store can't open it: then it reads as none, and can't be deleted either. */
        private fun hasSignIn(prefs: KioskPrefs) = prefs.refreshTokenSecret() != SecretPrefs.Secret.Absent

        /** Ends the sign-in that's stored, of the home that [was] saved with it. False when it couldn't be deleted. */
        private fun end(context: Context, prefs: KioskPrefs, was: SetupHome?): Boolean {
            val (cleared, old) = HaAuth.clearSignIn("setup-out", target = prefs)
            if (!cleared) return false
            prefs.homesFile.noteFirstRun(null)
            // Asked as the token is about to go: the phone may be somewhere else by then.
            if (old != null && was?.auth == old) Thread({ connection(context, was)?.let { revoke(old, it) } }, "setup-revoke").apply { isDaemon = true }.start()
            return true
        }

        /** Tests see it instead of the network. */
        internal var revoke: (StoredAuth, HomeConnection) -> Unit = { auth, connection ->
            HaTokenClient(UrlConnectionPoster(timeoutMs = 5_000, connector = connection)).revoke(auth)
        }
    }
}
