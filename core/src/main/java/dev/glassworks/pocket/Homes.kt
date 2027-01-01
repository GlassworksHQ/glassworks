/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import dev.glassworks.KioskPrefs
import dev.glassworks.SecretFiles
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.AuthRead
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.setup.TypedAddress
import dev.glassworks.secrets.SecretPrefs
import dev.glassworks.secrets.SecretStore
import dev.glassworks.web.LocalName
import dev.glassworks.web.HaPageData
import dev.glassworks.web.WebContexts
import java.net.URI
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("auth")

/** Where an address leads to a home: on its own network, or from anywhere. */
enum class Where {
    AT_HOME, AWAY;
    internal val opposite get() = if (this == AT_HOME) AWAY else AT_HOME
}

/** Where a [Home] is reached. Kept with its provenance when its priority changes. */
data class HomeAddress(
    /** Its origin, `http://homeassistant.local:8123`. */
    val url: String,
    /** How it was learnt, one of `HaDiscovery.SOURCE_*`, [HomeFacts.SOURCE], or "". */
    val source: String,
    /** The id its Home Assistant announces on the network ([KioskPrefs.haUrlId]), or null while that isn't known. */
    val id: String? = null,
    /** Somebody chose it over a wall panel's earlier one ([KioskPrefs.haUrlChosen]). */
    val chosen: Boolean = false,
    /** The home's own Home Assistant answered there, asked over a connection that works (`HaAuth.checkAddress`). */
    val checked: Boolean = false,
    /** Someone typed "http://" or explicitly approved a saved HTTP address for use away from home. */
    val plain: Boolean = false,
)

/** One Home Assistant that Glassworks Pocket knows ([Homes]). Its sign-in is apart, sealed: [Homes.signIn]. */
data class Home(
    /** Random, and never from the address: two homes may both be `http://homeassistant.local:8123`. */
    val id: String,
    /** What its Home Assistant calls itself (`location_name`), or null while that isn't known: see [title]. */
    val name: String? = null,
    /** The dashboard it opens with, as [KioskPrefs.urlSetting]: a URL, or [KioskPrefs.AUTO] for Home Assistant's default. */
    val dashboard: String = KioskPrefs.AUTO,
    /** Discovery metadata for the sign-in address. A dashboard can name a different host (a .local name). */
    val address: HomeAddress? = null,
    /** Every other address, in preference order. [routes] inserts the sign-in address without moving the sign-in. */
    val alternatives: List<HomeRoute> = emptyList(),
    /** Where [base] works. Remember the choice because a name alone can't tell us. */
    val baseAt: Where? = null,
    /** Where [base] fits among the other addresses, before automatic grouping. */
    val baseIndex: Int = 0,
    /** A deliberate reorder overrides automatic grouping and the usual network preference. */
    val customOrder: Boolean = false,
    /** If someone removes a suggested address, don't restore it on the next automatic check. */
    val hiddenSuggestions: Set<Where> = emptySet(),
    /** The networks it was reached on at home ([HomeNetwork.look]), the last one first. */
    val networks: List<String> = emptyList(),
    /**
     * The connection ([HomeNetwork.which]) on which it was made sure that this is the home: its Home Assistant answered there
     * for itself, or someone said so. Over with the connection.
     */
    val sure: Long? = null,
    /** What the networks look like where someone was asked whether this is the home, and hasn't said so. */
    val askedOn: List<String> = emptyList(),
    /** Someone said that the phone's VPN leads home. */
    val vpnHome: Boolean = false,
    /** The connection on which another Home Assistant said that it's the one at this home's address ([HomeReach.anotherHere]). */
    val stranger: Long? = null,
    /** The id its Home Assistant announces on the network, once it was heard at [atHome]. */
    val haId: String? = null,
    /** Whether Vitro draws it, or null while nobody has said: then it does. */
    val vitro: Boolean? = null,
    /** Its dashboard's colors ([KioskPrefs.haColors]), as `Themes.encode` writes them. */
    val colors: String? = null,
    /** Whether the accent color in [colors] was explicitly chosen in Home Assistant ([KioskPrefs.haAccentChosen]). */
    val accentChosen: Boolean? = null,
    /** Its frontend is in dark mode ([KioskPrefs.haDark]). */
    val dark: Boolean? = null,
    /** Its dashboards, as last listed ([KioskPrefs.dashboardsJson]). */
    val dashboards: String = "",
    /**
     * What its cookies, page storage and caches are kept under, apart from every other home's ([HaPageData.space]). "" is
     * the app's own place, which the first home has: what the app kept before it knew several stays that home's.
     */
    val space: String = id,
    /** Someone has signed in to it. False for one that was just added, which goes again if nobody does. */
    val used: Boolean = false,
    /** Someone signed in to it in Pocket's setup, and it hasn't been opened yet: the setup goes on with it, or lets it go. */
    val adding: Boolean = false,
    /** Home Assistant says this account is restricted to the home network. */
    val localOnly: Boolean = false,
    /** Only a signed link identified this connection. It may have been relayed, so it can't authorize an http fallback. */
    val byLink: Boolean = false,
) {
    internal val isAuto: Boolean get() = dashboard.equals(KioskPrefs.AUTO, ignoreCase = true)

    /** Its Home Assistant's origin as it was entered or found, or null while there's none. */
    val base: String? get() = (if (isAuto) null else OAuth.origin(dashboard)) ?: address?.url?.takeIf { it.isNotEmpty() }

    /** [base]'s host, as someone would type it. */
    val host: String get() = base?.substringAfter("://")?.let { if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBefore(':') }.orEmpty()

    internal val where: Where get() = baseAt ?: if (TypedAddress.atHome(host)) Where.AT_HOME else Where.AWAY

    /** In display order. Changing an address's priority never changes the identity of this home. */
    val routes: List<HomeRoute> get() {
        val url = base ?: return emptyList()
        val main = HomeRoute(where, address?.copy(url = url) ?: HomeAddress(url, ""))
        val rest = alternatives.filterNot { it.url == url }.distinctBy { it.url }.toMutableList()
        rest.add(baseIndex.coerceIn(0, rest.size), main)
        return if (customOrder) rest else rest.sortedBy { it.where }
    }

    val atHome: String? get() = routes.firstOrNull { it.where == Where.AT_HOME }?.url
    val away: String? get() = routes.firstOrNull { it.where == Where.AWAY }?.url

    /** To be saved: [where] is settled from here on. */
    internal fun placed() = if (baseAt == null && base != null) copy(baseAt = where) else this

    /** The ids it's known by: the one heard here, and the one a wall panel found it with. */
    internal val ids: Set<String> get() = setOfNotNull(haId, address?.id)

    /** What it's called on screen. */
    val title: String get() = name?.takeIf { it.isNotBlank() } ?: host
}

/**
 * The homes Glassworks Pocket knows, one Home Assistant each, and which one is open ([current]). Only Pocket has them. A
 * wall panel has one Home Assistant, in [KioskPrefs]'s own settings, and nothing here runs on it.
 *
 * The rest of the app doesn't learn about homes: in Pocket, [KioskPrefs]'s address, dashboard, sign-in, renderer and
 * colors are the current home's. To open another one, call `HaAuth.openHome`, never [open]: what the last home still has on
 * its way must not reach the next one.
 *
 * They are one JSON text and, sealed by the key store, one more with every home's sign-in, each under the home's [Home.id].
 * A change to both is one commit, so a home never has another one's sign-in, also not after a crash. Safe on any thread.
 */
class Homes internal constructor(
    context: Context,
    secrets: SecretStore = SecretStore.keystore(),
    private val resolvesLocalNames: () -> Boolean = { Platform.resolvesLocalNames },
) {
    private val app = context.applicationContext ?: context
    private val sp = SecretFiles.open(context, FILE, secrets)
    internal val webContextFile get() = sp.raw

    private class State(
        val homes: List<Home> = emptyList(),
        /** The homes by when they were last open, the current one first. */
        val recent: List<String> = emptyList(),
        /** The home the wall panel has its settings from, while the app is one ([lend]). */
        val lent: String? = null,
        /** A home has had the app's own space: the next one gets its own. */
        val ownSpaceTaken: Boolean = false,
        /** Someone chose the current home ([HomeNear.holds]). */
        val picked: Picked? = null,
        /** The connection on which the app went to another home by itself last. */
        val movedOn: Long? = null,
    ) {
        fun with(homes: List<Home> = this.homes, recent: List<String> = this.recent, lent: String? = this.lent, picked: Picked? = this.picked, movedOn: Long? = this.movedOn) =
            State(homes, recent, lent, ownSpaceTaken || homes.any { it.space.isEmpty() }, picked, movedOn)

        fun home(id: String?) = homes.firstOrNull { it.id == id }
        val current: Home? get() = home(recent.firstOrNull())
    }

    /** False until the app's one Home Assistant became the first home ([HomesMove]). */
    internal val started: Boolean get() = sp.contains(KEY_HOMES)

    /** Every home, in the order they were added. */
    val all: List<Home> get() = state().homes

    /** The home that's open, or null while there is none. */
    val current: Home? get() = state().current

    fun get(id: String): Home? = state().home(id)

    /** The home someone would want instead of [id]: the last one open that has a sign-in, or null. */
    fun signedInBeside(id: String): Home? = state().let { s -> val kept = signIns(); s.recent.filter { it != id && kept?.containsKey(it) == true }.firstNotNullOfOrNull(s::home) }

    /**
     * Adds a home at [address] (an origin, `HaUrls.normalize`), known as [name] if its Home Assistant has said. Nobody is
     * signed in to it, and it isn't open yet: `HaAuth.openHome` opens it, and Home Assistant's login page comes up. With a
     * [signIn] made elsewhere it's signed in, and with the [space] that was made in ([newSpace]) it keeps that. The network it
     * was made [on] is written with it: a home with a sign-in and no network would take the next one for its own
     * ([HomeReach.signedIn]). Null when it couldn't be saved. [adding]: see [Home.adding].
     */
    fun add(address: String, source: String, name: String? = null, dashboard: String = KioskPrefs.AUTO, signIn: StoredAuth? = null, space: String? = null, adding: Boolean = false, plain: Boolean = false, on: HomeNetwork? = null): Home? = synchronized(lock) {
        val s = state()
        val id = UUID.randomUUID().toString()
        val home = Home(
            id, name, dashboard, address.takeIf { it.isNotEmpty() }?.let { HomeAddress(it, source, plain = plain) },
            space = space ?: if (s.ownSpaceTaken) id else "", used = signIn != null, adding = adding,
        ).placed().let { if (signIn == null) it else HomeReach.signedIn(it, on) }
        val kept = if (signIn == null) null else (signIns() ?: return null) + (id to signIn)
        // Never open by itself, so last in line. The very first one is the current one: there's no other.
        home.takeIf { save(s.with(homes = s.homes + home, recent = s.recent + id), kept, taken = space) }
    }

    /** Changes the home [id]: what [edit] makes of it. False when it's gone, or it couldn't be saved. */
    fun change(id: String, edit: (Home) -> Home): Boolean = synchronized(lock) {
        val s = state()
        val home = s.home(id) ?: return false
        var next = edit(home).copy(id = home.id, space = home.space)
        // Set to another Home Assistant, a panel's or by adb: what was known of the last address says nothing of this one.
        if (next.base != home.base && home.base != null) {
            // A promoted address's position only belongs to that address. Keep any order chosen by the user.
            next = next.copy(baseAt = null, baseIndex = if (next.customOrder) next.baseIndex else 0, stranger = null).unverified()
        }
        next = next.placed()
        next == home || save(s.with(homes = s.homes.map { if (it.id == id) next else it }))
    }

    /** [change] for the home that's open. With none, [edit] makes the first one if [start]. */
    internal fun changeCurrent(start: Boolean = false, edit: (Home) -> Home): Boolean = synchronized(lock) {
        val id = current?.id ?: (if (start) add(address = "", source = "")?.id else null) ?: return false
        change(id, edit)
    }

    /** The sign-in of the home [id], or null: none, or the key store can't open it now. Never log it. */
    fun signIn(id: String): StoredAuth? = signIns()?.get(id)

    /** Keeps [auth] as the home [id]'s sign-in; null removes it. Throws [SignInNotStored] when that couldn't be saved. */
    fun keepSignIn(id: String, auth: StoredAuth?, retire: Boolean = false) = synchronized(lock) {
        val s = state()
        val kept = signIns()
        val home = s.home(id)
        val reset = if (retire && home != null) {
            WebContexts.Rotation(app, sp.raw, home.space, kept?.get(id)?.haBase ?: home.base, s.homes.size == 1)
        } else null
        val saved = kept != null && home != null && when {
            // Another sign-in may be another Home Assistant's: every alternate has to prove itself again.
            auth != null -> {
                val same = kept[id]?.refreshToken == auth.refreshToken
                // A fresh login can come from a backup that was in use when someone switched accounts.
                // Only the address that received the new login is trusted for that account.
                val there = home.alternatives.firstOrNull { it.url == auth.haBase && it.url != reach(home) }
                val signed = when {
                    same -> home
                    there != null -> home.movedTo(there, signedIn = true, replaced = null)
                    else -> home.unverified().copy(localOnly = false)
                }.copy(used = true)
                save(s.with(homes = s.homes.map { if (it.id == id) signed else it }), kept + (id to auth), reset = reset)
            }
            id in kept || reset != null -> save(s, kept - id, reset = reset)
            else -> true
        }
        if (!saved) throw SignInNotStored(if (auth == null) T("auth.store.cant_remove") else T("auth.store.cant_store"))
    }

    /** Moves the dashboard and sign-in atomically. Reordering alone never calls this. */
    internal fun move(
        id: String, url: String, source: String, signIn: StoredAuth? = null, where: Where? = null, plain: Boolean = false,
        replace: String? = null, promote: Boolean = false,
    ): Boolean = synchronized(lock) {
        val s = state()
        val home = s.home(id) ?: return false
        val kept = signIns() ?: return false
        // A panel can store a discovered IP alongside a .local dashboard. Only keep metadata for the same address.
        val saved = home.address
        if (!promote && signIn == null && url == home.base && url == saved?.url) return change(id) {
            it.copy(address = saved.copy(plain = plain))
        }
        val destination = if (promote) {
            if (kept[id]?.let { HomeFacts.boundTo(it.clientId) } != null) return false
            home.alternatives.firstOrNull { it.url == url && home.canUseAlternate(it) } ?: return false
        } else HomeRoute(where ?: home.where, HomeAddress(url, source, checked = signIn == null, plain = plain))
        val replaced = replace ?: home.base.takeIf { signIn == null || where == null }
        val next = home.movedTo(destination, signIn != null, replaced)
        val moved = if (promote) next.copy(hiddenSuggestions = home.hiddenSuggestions + home.where) else next
        val old = kept[id]
        val reset = if (old != null && signIn != null && old.refreshToken != signIn.refreshToken) {
            WebContexts.Rotation(app, sp.raw, home.space, old.haBase, s.homes.size == 1)
        } else null
        save(
            s.with(homes = s.homes.map { if (it.id == id) moved else it }),
            (signIn ?: old?.copy(haBase = url))?.let { kept + (id to it) },
            reset = reset,
        )
    }

    /** The homes someone is signed in to, by when they were last open, the current one first. */
    val signedIn: List<Home> get() = state().let { s -> val kept = signIns().orEmpty(); s.recent.filter(kept::containsKey).mapNotNull(s::home).filter { !it.adding } }

    /** What someone chose, if it's still the home that's open, or null. */
    val picked: Picked? get() = state().picked

    /** Someone chose the open home, or [picked] was seen again; null once it's over. */
    fun pick(picked: Picked?) = synchronized(lock) { state().let { if (it.picked != picked) save(it.with(picked = picked)) } }

    /** The connection on which the app went to another home by itself: once is enough, also over a restart. */
    val movedOn: Long? get() = state().movedOn
    fun moved(on: Long) { synchronized(lock) { state().let { if (it.movedOn != on) save(it.with(movedOn = on)) } } }

    /** Makes [id] the current home. Only for `HaAuth.openHome`. */
    internal fun open(id: String): Boolean = synchronized(lock) {
        val s = state()
        val home = s.home(id) ?: return false
        s.recent.firstOrNull() == id && !home.adding ||
            save(s.with(homes = s.homes.map { if (it.id == id) it.copy(adding = false) else it }, recent = listOf(id) + (s.recent - id), picked = null))
    }

    /**
     * Removes the home [id] with its sign-in and what the app kept for it. If it was open, the last one open that's signed in
     * is current then, else the last one open. Only for `HaAuth.removeHome`. False when it couldn't be saved.
     */
    internal fun remove(id: String): Boolean = synchronized(lock) {
        val s = state()
        val home = s.home(id) ?: return true
        val kept = signIns() ?: return false
        val left = s.recent - id
        val recent = if (s.recent.firstOrNull() == id) signedInBeside(id)?.let { listOf(it.id) + (left - it.id) } ?: left else left
        // What someone chose was the open one: with that gone it's nobody's choice any more.
        val picked = s.picked.takeIf { s.recent.firstOrNull() != id }
        val reset = if (home.used) {
            WebContexts.Rotation(app, sp.raw, home.space, kept[id]?.haBase ?: home.base, s.homes.size == 1)
        } else null
        val next = s.with(homes = s.homes - home, recent = recent, lent = s.lent.takeIf { it != id }, picked = picked)
        if (!save(next, if (id in kept) kept - id else null, gone = listOf(home.space), reset = reset)) return false
        HaPageData.forgetSpace(app, home.space)
        true
    }

    /** The home's Home Assistant as the app reaches it now: [Home.base], or its address in place of a `.local` name (#449). */
    fun reach(home: Home): String? =
        (if (home.isAuto) null else OAuth.origin(LocalName.route(home.dashboard, home.address?.url.orEmpty(), resolvesLocalNames()).url)) ?: home.address?.url?.takeIf { it.isNotEmpty() }

    /** How [home]'s Home Assistant is reached at the address in use ([HomeReach]). */
    fun way(home: Home): HomeReach.Way = HomeReach.inUse(app, this, home)

    /** Includes the IP address Android may use for the sign-in address's .local name. */
    internal fun owns(home: Home, url: String) =
        FrontendUrls.sameOrigin(url, reach(home)) || home.routes.any { FrontendUrls.sameOrigin(url, it.url) }

    /** [home]'s sign-in as it's used now: for the address in use, whichever of the home's it was made at. Null as [signIn]. */
    fun signInNow(home: Home): StoredAuth? = (signInState(home) as? AuthRead.Present)?.auth

    /** One atomic Keystore read of [home]'s sign-in for its address in use (present, absent, or Keystore unavailable). */
    internal fun signInState(home: Home, at: String? = (way(home) as? HomeReach.Way.At)?.url): AuthRead =
        when (val s = sp.secret(KEY_SIGN_INS)) {
            SecretPrefs.Secret.Unavailable -> AuthRead.Unavailable
            SecretPrefs.Secret.Absent -> AuthRead.Absent
            is SecretPrefs.Secret.Value -> {
                val o = JSONObject(s.text).optJSONObject(home.id) ?: return AuthRead.Absent
                val auth = StoredAuth(o.getString("ha_base"), o.getString("client_id"), o.getString("refresh_token"))
                val to = at ?: reach(home) ?: return AuthRead.Present(auth)
                val own = owns(home, auth.haBase)
                AuthRead.Present(if (own) auth.copy(haBase = to) else auth)
            }
        }

    /** As [signInNow], for [at], one of its addresses. Home Assistant takes one sign-in at each of them. */
    internal fun signInAt(home: Home, at: String?): StoredAuth? {
        val auth = signIn(home.id) ?: return null
        val to = at ?: reach(home) ?: return auth
        val own = owns(home, auth.haBase)
        return if (own) auth.copy(haBase = to) else auth
    }

    /**
     * A new place for cookies and page storage, for the login page of a home that isn't there yet: the open home's would get
     * the other one's. Pages that open from now on use it ([pageSpace]), until [endSpace]. It's down as one to clear from
     * the start, and stays that unless a home takes it ([add]): nothing is left behind by an app that was killed meanwhile.
     */
    internal fun newSpace(): String = synchronized(lock) {
        UUID.randomUUID().toString().also { stored(sp.edit().putGone(gone + it)); loginSpace = it }
    }

    internal fun endSpace() { loginSpace = null }

    /** Where a page that opens now keeps its cookies and storage: "" is the app's own place. */
    val pageSpace: String get() = loginSpace ?: current?.space.orEmpty()

    /**
     * The browser storage of removed homes that is still to be cleared: the browser may not have run since. Apart from the
     * homes, and it outlasts them: after a factory reset the app is a wall panel, whose browser clears them.
     */
    val spacesGone: List<String> get() = gone.filter { it != loginSpace }
    private val gone: List<String> get() = sp.getString(KEY_GONE, null)?.let(::JSONArray).list(JSONArray::getString)

    fun spacesCleared(spaces: List<String>) { synchronized(lock) { stored(sp.edit().putGone(gone - spaces.toSet())) } }

    private fun SharedPreferences.Editor.putGone(gone: List<String>) = if (gone.isEmpty()) remove(KEY_GONE) else putString(KEY_GONE, JSONArray(gone).toString())

    // ---- between the app's two modes (HomesMove)

    /**
     * The store's first state: [first], the app's one Home Assistant until now, or none. The panel has its settings until the
     * move is done, so it's noted as [lent]: cut off here, the next try finds it again, also with no sign-in to know it by.
     * What a first run noted of it goes along ([firstRun]), for the same reason as in [add].
     */
    internal fun start(first: Home?, signIn: StoredAuth?): Boolean =
        save(State().with(homes = listOfNotNull(first?.placed()?.let { if (signIn == null) it else asSetUp(it) }), recent = listOfNotNull(first?.id), lent = first?.id), if (first != null && signIn != null) mapOf(first.id to signIn) else null)

    private fun asSetUp(home: Home): Home {
        val (look, plain) = firstRun ?: return home
        val h = home.copy(address = home.address?.copy(plain = plain))
        return if (h.base == null || HomeReach.inside(h) != h.base) h else HomeReach.known(if (look == null) h else h.copy(networks = listOf(look)))
    }

    /** Notes that the wall panel has [id]'s settings and sign-in from now on. */
    internal fun lend(id: String?): Boolean = synchronized(lock) { save(state().with(lent = id)) }

    /** The home whose settings the wall panel was given. */
    internal val lent: Home? get() = state().let { it.home(it.lent) }

    internal fun withSignIn(refreshToken: String): Home? = signIns()?.entries?.firstOrNull { it.value.refreshToken == refreshToken }?.let { get(it.key) }

    /** A first run that isn't done, before there's any home: what the network looked like that its sign-in was made on ([HomeNetwork.look]), and whether someone typed the address's "http://". */
    internal val firstRun: Pair<String?, Boolean>?
        get() = sp.getString(KEY_FIRST_RUN, null)?.let(::JSONObject)?.let { it.opt("look") as? String to it.optBoolean("plain") }

    /** Sets [firstRun]. False when it couldn't be written: it reads as if it had been, until the app ends, so the next try writes it too. */
    internal fun noteFirstRun(v: Pair<String?, Boolean>?): Boolean =
        sp.edit().run { if (v == null) remove(KEY_FIRST_RUN) else putString(KEY_FIRST_RUN, JSONObject().putOpt("look", v.first).put("plain", v.second).toString()) }.commit()

    /** Every home, sign-in and cache, for a factory reset. False when something couldn't be removed. */
    internal fun clear(): Boolean = synchronized(lock) {
        val s = state()
        val kept = signIns()
        val spaces = s.homes.map { it.space }.filter { it.isNotEmpty() }
        // After a sign-out a home's pages aren't under its space any more, and the next first home gets the app's own place again.
        val resets = s.homes.filter { it.used }.map {
            WebContexts.Rotation(app, sp.raw, it.space, kept?.get(it.id)?.haBase ?: it.base, s.homes.size == 1)
        }
        val e = sp.edit().remove(KEY_HOMES).remove(KEY_SIGN_INS).putGone(gone + spaces)
        resets.forEach { it.save(e) }
        if (!stored(e, resets)) return false
        resets.forEach { it.saved() }
        spaces.forEach { HaPageData.forgetSpace(app, it) }
        true
    }

    // ---- on disk

    /** Null while the key store can't open them. Nothing may replace them then ([save] would lose the other homes'). */
    private fun signIns(): Map<String, StoredAuth>? = when (val s = sp.secret(KEY_SIGN_INS)) {
        SecretPrefs.Secret.Unavailable -> null
        SecretPrefs.Secret.Absent -> emptyMap()
        is SecretPrefs.Secret.Value -> JSONObject(s.text).let { o ->
            o.keys().asSequence().associateWith { id -> o.getJSONObject(id).let { StoredAuth(it.getString("ha_base"), it.getString("client_id"), it.getString("refresh_token")) } }
        }
    }

    internal val signInsReadable: Boolean get() = signIns() != null

    private fun state(): State {
        val text = sp.getString(KEY_HOMES, null) ?: return State()
        read?.takeIf { it.first == text }?.let { return it.second }
        return decode(text).also { read = text to it }
    }

    /**
     * Commits [e]. When that couldn't be written, nothing has changed: Android keeps it in memory all the same, where the next
     * look would find a home open, or a sign-in moved or gone, that is still as it was on disk.
     */
    private fun stored(e: SharedPreferences.Editor, resets: List<WebContexts.Rotation> = emptyList()): Boolean {
        val before = sp.raw.all
        if (e.commit()) return true
        val back = sp.raw.edit()
        for (key in listOf(KEY_HOMES, KEY_SIGN_INS, KEY_GONE)) (before[key] as String?).let { if (it == null) back.remove(key) else back.putString(key, it) }
        resets.forEach { it.rollback(back) }
        back.commit()
        return false
    }

    /** [signIns] null leaves them as they are, [gone] joins [spacesGone] and [taken] leaves it. One commit for all of it. */
    private fun save(
        s: State, signIns: Map<String, StoredAuth>? = null, gone: List<String> = emptyList(),
        taken: String? = null, reset: WebContexts.Rotation? = null,
    ): Boolean {
        val e = sp.edit().putString(KEY_HOMES, encode(s))
        reset?.save(e)
        if (taken != null || gone.any { it.isNotEmpty() }) e.putGone(this.gone + gone.filter { it.isNotEmpty() } - setOfNotNull(taken))
        when {
            signIns == null -> Unit
            signIns.isEmpty() -> e.remove(KEY_SIGN_INS)
            else -> e.putString(KEY_SIGN_INS, JSONObject().apply {
                for ((id, a) in signIns) put(id, JSONObject().put("ha_base", a.haBase).put("client_id", a.clientId).put("refresh_token", a.refreshToken))
            }.toString())
        }
        if (!stored(e, listOfNotNull(reset))) return false
        reset?.saved()
        // Later, and on the main thread: here the store is locked, and a listener that waits for another thread would hang.
        if (listeners.isNotEmpty()) main.post { listeners.forEach { runCatching(it) } }
        return true
    }

    companion object {
        /** [url], on Home Assistant's other address [origin]. */
        internal fun moved(url: String, origin: String) =
            origin + runCatching { URI(url).run { rawPath.orEmpty() + (rawQuery?.let { "?$it" } ?: "") + (rawFragment?.let { "#$it" } ?: "") } }.getOrDefault("")

        private const val FILE = "homes"
        private const val KEY_HOMES = "homes"
        private const val KEY_SIGN_INS = "sign_ins"
        private const val KEY_GONE = "spaces_gone"
        private const val KEY_FIRST_RUN = "first_run"

        /** Held through every change, and while the settings move between the modes ([HomesMove]). */
        internal val lock = Any()

        @Volatile private var read: Pair<String, State>? = null

        /** [newSpace], while its login page may be up. Of the process: that page goes with it. */
        @Volatile private var loginSpace: String? = null

        private val listeners = CopyOnWriteArrayList<() -> Unit>()

        private val main = Handler(Looper.getMainLooper())

        /** Hears of every saved change to the homes, a moment after it, on the main thread. */
        fun addListener(l: () -> Unit) { listeners += l }
        fun removeListener(l: () -> Unit) { listeners -= l }

        private fun <T> JSONArray?.list(item: (JSONArray, Int) -> T) = this?.let { a -> (0 until a.length()).map { item(a, it) } }.orEmpty()

        private fun encode(a: HomeAddress) = JSONObject().put("url", a.url).put("source", a.source).putOpt("id", a.id).put("chosen", a.chosen).putOpt("checked", a.checked.takeIf { it }).putOpt("plain", a.plain.takeIf { it })
        private fun address(o: JSONObject) = HomeAddress(o.optString("url"), o.optString("source"), o.optString("id").ifEmpty { null }, o.optBoolean("chosen"), o.optBoolean("checked"), o.optBoolean("plain"))

        private fun encode(s: State): String = JSONObject()
            .put("homes", JSONArray(s.homes.map { h ->
                JSONObject().put("id", h.id).put("dashboard", h.dashboard).put("space", h.space).put("used", h.used)
                    .put("addresses", JSONArray(listOfNotNull(h.address?.let(::encode))))
                    // An older build reads just one address, implicitly on the opposite side.
                    .putOpt("other", h.alternatives.firstOrNull { it.where == h.where.opposite && h.canUseAlternate(it) }?.address?.let(::encode))
                    .put("alternatives", JSONArray(h.alternatives.map { encode(it.address).put("where", it.where.name.lowercase()) }))
                    .putOpt("base_index", h.baseIndex.takeIf { h.customOrder })
                    .putOpt("grouped_index", h.baseIndex.takeIf { !h.customOrder && it > 0 })
                    .putOpt("hidden_suggestions", h.hiddenSuggestions.takeIf { it.isNotEmpty() }?.map { it.name.lowercase() }?.let(::JSONArray))
                    .putOpt("name", h.name).putOpt("vitro", h.vitro).putOpt("colors", h.colors).putOpt("accent_chosen", h.accentChosen).putOpt("dark", h.dark)
                    .putOpt("local_only", h.localOnly.takeIf { it }).putOpt("by_link", h.byLink.takeIf { it })
                    .putOpt("dashboards", h.dashboards.ifEmpty { null }).putOpt("base_at", h.baseAt?.name?.lowercase()).putOpt("adding", h.adding.takeIf { it })
                    .putOpt("networks", h.networks.ifEmpty { null }?.let(::JSONArray)).putOpt("vpn_home", h.vpnHome.takeIf { it }).putOpt("sure", h.sure).putOpt("asked_on", h.askedOn.ifEmpty { null }?.let(::JSONArray)).putOpt("ha_id", h.haId).putOpt("stranger", h.stranger)
            }))
            .put("recent", JSONArray(s.recent)).putOpt("lent", s.lent).put("own_space_taken", s.ownSpaceTaken)
            .putOpt("picked", s.picked?.let { JSONObject().putOpt("look", it.look).put("which", it.which).put("seen", it.seen) }).putOpt("moved_on", s.movedOn).toString()

        private fun place(name: String) = Where.entries.firstOrNull { it.name.lowercase() == name }

        private fun decode(text: String): State = JSONObject(text).let { o ->
            State(
                homes = o.optJSONArray("homes").list(JSONArray::getJSONObject).map { h ->
                    val id = h.getString("id")
                    Home(
                        id, name = h.opt("name") as? String, dashboard = h.optString("dashboard").ifBlank { KioskPrefs.AUTO },
                        address = h.optJSONArray("addresses")?.optJSONObject(0)?.let(::address),
                        alternatives = h.optJSONArray("alternatives").list(JSONArray::getJSONObject).mapNotNull { row ->
                            place(row.optString("where"))?.let { HomeRoute(it, address(row)) }
                        },
                        baseAt = place(h.optString("base_at")),
                        baseIndex = h.optInt("base_index", h.optInt("grouped_index")),
                        customOrder = h.has("base_index"),
                        hiddenSuggestions = h.optJSONArray("hidden_suggestions").list(JSONArray::getString).mapNotNull(::place).toSet(),
                        localOnly = h.optBoolean("local_only"), byLink = h.optBoolean("by_link"),
                        networks = h.optJSONArray("networks").list(JSONArray::getString), vpnHome = h.optBoolean("vpn_home"), sure = if (h.has("sure")) h.getLong("sure") else null, askedOn = h.optJSONArray("asked_on").list(JSONArray::getString), haId = h.opt("ha_id") as? String, stranger = if (h.has("stranger")) h.getLong("stranger") else null,
                        vitro = h.opt("vitro") as? Boolean, colors = h.opt("colors") as? String, accentChosen = h.opt("accent_chosen") as? Boolean, dark = h.opt("dark") as? Boolean,
                        dashboards = h.optString("dashboards"), space = h.optString("space", id), used = h.optBoolean("used"), adding = h.optBoolean("adding"),
                    ).let { home ->
                        // Older Pocket kept a single alternate implicitly on the opposite side of the network.
                        val old = h.optJSONObject("other")?.takeUnless { h.has("alternatives") }?.let(::address)
                        if (old == null) home else {
                            val where = home.where.opposite
                            // In the two-slot UI, typing an address replaced suggestions for that slot.
                            home.copy(
                                alternatives = listOf(HomeRoute(where, old)),
                                hiddenSuggestions = if (old.source == HomeFacts.SOURCE) emptySet() else setOf(where),
                            )
                        }
                    }
                },
                recent = o.optJSONArray("recent").list(JSONArray::getString),
                lent = o.opt("lent") as? String,
                ownSpaceTaken = o.optBoolean("own_space_taken"),
                picked = o.optJSONObject("picked")?.let { Picked(it.opt("look") as? String, it.optLong("which"), it.optLong("seen")) },
                movedOn = if (o.has("moved_on")) o.getLong("moved_on") else null,
            )
        }
    }
}
