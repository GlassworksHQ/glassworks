/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.FrontendUrls.sameOrigin
import dev.glassworks.auth.OAuth
import java.net.InetAddress
import java.net.URI
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * What a new address means for the Home Assistant the panel has: the same one somewhere else keeps its place on the panel
 * ([KioskPrefs.endPlace]), another one starts afresh. Told by the id each announces on the network, which
 * says nothing about one that isn't heard: then only a person knows. Pure.
 */
enum class HomeMove {
    /** The same address, or none before: nobody is left. */
    STAYS,

    /** The same Home Assistant at another address. */
    SAME,

    /** Another Home Assistant. */
    ANOTHER,

    /** One of the two isn't known. */
    UNKNOWN;

    companion object {
        /** From the address [from] to [to], null for none (yet). [idAt] has what is known of the one at an address. */
        fun of(from: String?, to: String?, idAt: (String) -> String?): HomeMove {
            if (from == null || to != null && sameOrigin(from, to)) return STAYS
            val old = idAt(from) ?: return UNKNOWN
            val new = to?.let(idAt) ?: return UNKNOWN
            return if (old == new) SAME else ANOTHER
        }
    }
}

/**
 * A Home Assistant the panel's address led to before, which still has its place here until somebody says whether the one now is
 * another. [name]: what it calls itself, else its host. [here]: it was at the very address the panel has, where another
 * installation announces itself now; the settings have that, and nobody is asked.
 */
data class LeftHome(val url: String, val name: String, val id: String? = null, val here: Boolean = false) {
    /** Its name and where it is, for where another one may have the same name. */
    fun label(beside: String? = null): String = HomeHost.of(url, beside).let { if (name.isEmpty() || name == it || name == HomeHost.of(url)) it else "$name ($it)" }
}

/** How an address is shown. */
object HomeHost {
    /** [url]'s host, with its port when that isn't Home Assistant's usual one, or when it is what tells it from [beside]. */
    fun of(url: String, beside: String? = null): String {
        val (host, port) = split(url)
        val written = url.substringAfter("://").removePrefix(host).startsWith(":")
        return if (written && port != "${HaUrls.DEFAULT_PORT}" || beside != null && split(beside).first == host) "$host:$port" else host
    }

    private fun split(u: String): Pair<String, String> {
        val a = u.substringAfter("://").substringBefore('/')
        val host = if (a.startsWith("[")) a.substringBefore(']') + "]" else a.substringBefore(':')
        return host to a.removePrefix(host).removePrefix(":").ifEmpty { if (u.startsWith("https:")) "443" else "80" }
    }
}

/**
 * What changing the panel's address does to the Home Assistant that has it. Every change a person makes asks here, for what goes
 * into the save of the new address ([KioskPrefs.setHaUrl], [KioskPrefs.setUrlSetting]), so neither is there without the other.
 * It knows the Home Assistants heard since the app started. Any thread.
 */
class HomeMoves(private val prefs: KioskPrefs) {
    /** Under each one's id, else its address, the last it said. */
    private val heard = ConcurrentHashMap<String, HaService>()

    /** Who a question named as losing the panel, and for which address ([asks]). The settings page asks about several at once. */
    private val told: MutableSet<Pair<String, String?>> = Collections.newSetFromMap(ConcurrentHashMap())

    /** [s] is on the network. The one whose place is in question may turn out to be the one the panel has. */
    fun hear(s: HaService) {
        heard[s.id ?: s.urls.firstOrNull() ?: return] = s
        val left = prefs.leftHome?.id ?: return
        if (prefs.haBase?.let(::idAt) == left) prefs.answerLeftHome(another = false)
    }

    /** Who is at [url]. Nobody when two different ones give it, as two new installations both do with `homeassistant.local`. */
    private fun at(url: String): HaService? = heard.values.filter { it.isAt(url) }.let { l -> if (ids(l) > 1) null else l.firstOrNull { it.id != null } ?: l.firstOrNull() }

    private fun ids(l: List<HaService>) = l.mapNotNullTo(HashSet()) { it.id }.size

    /** Two different ones give [url]: what either says about it says nothing of who is there. */
    fun contested(url: String): Boolean = ids(heard.values.filter { it.isAt(url) }) > 1

    /** The id of the Home Assistant at [url], null while the panel hasn't heard it. */
    private fun idAt(url: String): String? = prefs.haUrlId?.takeIf { sameOrigin(prefs.haUrl, url) } ?: at(url)?.id

    /** From [from], where the sign-in is for, to the address the panel has now: nobody is known to have moved unless both are the same one. */
    fun since(from: String): HomeMove = HomeMove.of(from, prefs.haBase, ::idAt)

    /** The one that has the panel now: a place still in question is the earlier one's. */
    fun holder(): LeftHome? = prefs.leftHome ?: prefs.haBase?.let { url ->
        val id = idAt(url)
        // The name of whoever is there only if that's this one, as far as anybody knows: else its address says enough.
        val it = heard[id.orEmpty()] ?: at(url)?.takeIf { s -> id == null || s.id == null || s.id == id }
        LeftHome(url, it?.name.orEmpty().ifEmpty { HomeHost.of(url) }, id)
    }

    /** [to] is where the panel is already: another page of the dashboard there is no move. */
    private fun isHere(to: String?) = to != null && prefs.haBase?.let { sameOrigin(it, to) } == true

    /** From [holder] to the Home Assistant at [to], null while that isn't known; [id] is its, where it said so itself. Back to it is no move, wherever the panel is meanwhile, unless another one is known to be there now. */
    fun to(to: String?, id: String? = null): HomeMove {
        val h = holder() ?: return HomeMove.STAYS
        if (to != null && !h.here && sameOrigin(h.url, to)) return if (h.id != null && (id ?: idAt(to)).let { it != null && it != h.id }) HomeMove.ANOTHER else HomeMove.STAYS
        val old = h.id ?: idAt(h.url).takeIf { !h.here } ?: return HomeMove.UNKNOWN
        val new = id ?: to?.let(::idAt) ?: return HomeMove.UNKNOWN
        return if (old == new) HomeMove.SAME else HomeMove.ANOTHER
    }

    /** [to] is the address [h] had the panel at. Two homes have been there, so no question names one of them: the settings have the two rows. */
    private fun wasAt(h: LeftHome?, to: String?) = h != null && to != null && sameOrigin(h.url, to)

    /** Who can't use the panel any more once it goes to [to], where [id] is, for the question before that; null when nobody is known to. */
    fun asks(to: String?, id: String? = null): LeftHome? = holder()?.takeIf { prefs.hasPlace && !isHere(to) && !wasAt(it, to) && to(to, id) == HomeMove.ANOTHER }?.also { h ->
        told += h.url to OAuth.origin(to.orEmpty())
        (id ?: to?.let(::idAt))?.let { told += h.url to it }
    }

    /** Where the Home Assistant whose place ended still is, if the panel has heard that very one there since the app started. */
    @Volatile private var endedAt: String? = null

    /** [endedAt], once: what the panel has of it can be ended there ([dev.glassworks.manage.ManageServer.homeChanged]). */
    fun takeEndedAt(): String? = endedAt.also { endedAt = null }

    private fun ends(): (SharedPreferences.Editor) -> Unit {
        val there = holder()?.takeIf { h -> h.id != null && at(h.url)?.id == h.id }?.url
        return { e -> endedAt = there; prefs.endPlace(e, sameAddress = false) }
    }

    /**
     * A person chose [to], past the question that named who loses the panel ([asks]), if one does. The question was about a
     * Home Assistant, [id], and not about one of its addresses: another of those may be the one that answers.
     */
    fun chosen(to: String?, id: String? = null): (SharedPreferences.Editor) -> Unit {
        val h = holder()
        val target = id ?: to?.let(::idAt)
        val asked = h != null && (to != null && h.url to OAuth.origin(to) in told || target != null && h.url to target in told)
        return if (asked && prefs.hasPlace && !isHere(to) && !wasAt(h, to) && to(to, id) == HomeMove.ANOTHER) ends() else changed(to, id)
    }

    /** The address becomes [to] with nobody told what that means: unless it's the same Home Assistant, [KioskPrefs.leftHome] asks. */
    fun changed(to: String?, id: String? = null, waits: Boolean = false): (SharedPreferences.Editor) -> Unit {
        if (isHere(to)) return {}
        val how = to(to, id)
        // Removed there already: nobody loses the panel, and another one can add it.
        if (prefs.haRemoved && !prefs.hasPlace && how == HomeMove.ANOTHER) return ends()
        val left = holder()?.takeIf { prefs.hasPlace }?.let { h -> h.copy(here = to != null && sameOrigin(h.url, to)) } ?: return {}
        return when (how) {
            HomeMove.STAYS, HomeMove.SAME -> prefs::settle
            HomeMove.ANOTHER -> { e -> prefs.leave(left, e) }
            HomeMove.UNKNOWN -> { e -> if (!waits || prefs.leftHome == null && prefs.apiEncryption) prefs.leave(left, e, waits) }
        }
    }

    /**
     * At the found address, if that's the one the panel uses, one with the id [id] announces itself now: another installation
     * than the one it knows there, or the one before again. The settings have a way to say it; nobody is asked. [others]: it's
     * another of Pocket's homes that is there, whether or not anybody knows its id yet.
     */
    fun sameAddress(id: String?, others: Boolean = false): (SharedPreferences.Editor) -> Unit {
        val left = prefs.leftHome
        return when {
            others && left == null && prefs.hasPlace && (id == null || id != prefs.haUrlId) -> here()
            id == null || prefs.haUrlId == null || id == prefs.haUrlId || !prefs.hasPlace || !prefs.wouldUse(prefs.haUrl) -> { _ -> }
            left != null -> if (left.id == id) prefs::settle else { _ -> }
            else -> here()
        }
    }

    /** Another one is where the panel is, and who has it was there before. */
    private fun here(): (SharedPreferences.Editor) -> Unit = holder()?.copy(here = true)?.let { h -> { e -> prefs.leave(h, e) } } ?: {}

    /** As [changed], for [url] as the address that was found or typed: with another one set, it changes nothing. */
    fun found(url: String): (SharedPreferences.Editor) -> Unit = if (prefs.wouldUse(url)) changed(url) else { _ -> }

    /**
     * As [found], with nobody choosing: discovery follows a panel's home to a new address. Where it can't tell that it's the
     * same one, as on a panel that hasn't learned its id yet, the one with the key gets a while to show it ([heldBy])
     * before anybody is asked. Without a key there's nothing to end, so nothing is asked.
     */
    fun followed(url: String, id: String? = null): (SharedPreferences.Editor) -> Unit = if (prefs.wouldUse(url)) changed(url, id, waits = true) else { _ -> }

    /**
     * A Home Assistant with the panel's key connected from [from]: if that's where the panel's address leads, it's the one that
     * has it. Not where the earlier address leads there too, or may: two can run on one machine. Nor where the two are known to
     * be different ones. Looks names up: not on the main thread.
     */
    fun heldBy(from: InetAddress?) {
        val left = prefs.leftHome
        val base = prefs.haBase
        if (from == null || left == null || base == null) return
        /** Null when nobody can say: a name that can't be looked up now proves nothing. */
        fun leads(url: String): Boolean? = runCatching { InetAddress.getAllByName(URI(url).host.removeSurrounding("[", "]")).any { it == from } }.getOrNull()
        if (leads(base) != true || leads(left.url) != false) return
        // Looking up took a moment: only if it's still about the same two.
        if (prefs.leftHome != left || prefs.haBase != base || left.id != null && idAt(base).let { it != null && it != left.id }) return
        prefs.answerLeftHome(another = false)
    }
}
