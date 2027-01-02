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
 * another. [name]: what it calls itself, else its host.
 */
data class LeftHome(val url: String, val name: String, val id: String? = null)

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

    private fun at(url: String): HaService? = heard.values.filter { it.isAt(url) }.let { l -> l.firstOrNull { it.id != null } ?: l.firstOrNull() }

    /** The id of the Home Assistant at [url], null while the panel hasn't heard it. */
    private fun idAt(url: String): String? = prefs.haUrlId?.takeIf { sameOrigin(prefs.haUrl, url) } ?: at(url)?.id

    /** From [from], where the sign-in is for, to the address the panel has now: nobody is known to have moved unless both are the same one. */
    fun since(from: String): HomeMove = HomeMove.of(from, prefs.haBase, ::idAt)

    /** The one that has the panel now: a place still in question is the earlier one's. */
    fun holder(): LeftHome? = prefs.leftHome ?: prefs.haBase?.let { LeftHome(it, at(it)?.name.orEmpty().ifEmpty { hostOf(it) }, idAt(it)) }

    /** From [holder] to the Home Assistant at [to], null while that isn't known. Back to it is no move, wherever the panel is meanwhile. */
    fun to(to: String?): HomeMove = holder().let { h -> HomeMove.of(h?.url, to) { url -> if (h != null && sameOrigin(h.url, url)) h.id ?: idAt(url) else idAt(url) } }

    /** Who can't use the panel any more once it goes to [to], for the question before that; null when nobody is known to. */
    fun asks(to: String?): LeftHome? = holder()?.takeIf { prefs.hasPlace && to(to) == HomeMove.ANOTHER }?.also { told += it.url to OAuth.origin(to.orEmpty()) }

    /** Where the Home Assistant whose place ended still is, if the panel has heard that very one there since the app started. */
    @Volatile private var endedAt: String? = null

    /** [endedAt], once: what the panel has of it can be ended there ([dev.glassworks.manage.ManageServer.homeChanged]). */
    fun takeEndedAt(): String? = endedAt.also { endedAt = null }

    private fun ends(): (SharedPreferences.Editor) -> Unit {
        val there = holder()?.takeIf { h -> h.id != null && heard[h.id]?.isAt(h.url) == true }?.url
        return { e -> endedAt = there; prefs.endPlace(e) }
    }

    /** A person chose [to], past the question that named who loses the panel ([asks]), if one does. */
    fun chosen(to: String?): (SharedPreferences.Editor) -> Unit =
        if (to != null && prefs.hasPlace && to(to) == HomeMove.ANOTHER && holder()?.url to OAuth.origin(to) in told) ends() else changed(to)

    /** The address becomes [to] with nobody told what that means: unless it's the same Home Assistant, [KioskPrefs.leftHome] asks. */
    fun changed(to: String?, waits: Boolean = false): (SharedPreferences.Editor) -> Unit {
        // Removed there already: nobody loses the panel, and another one can add it.
        if (prefs.haRemoved && !prefs.hasPlace && to(to) == HomeMove.ANOTHER) return ends()
        val left = holder()?.takeIf { prefs.hasPlace } ?: return {}
        return when (to(to)) {
            HomeMove.STAYS, HomeMove.SAME -> prefs::settle
            HomeMove.ANOTHER -> { e -> prefs.leave(left, e) }
            HomeMove.UNKNOWN -> { e -> if (!waits || prefs.leftHome == null && prefs.apiEncryption) prefs.leave(left, e, waits) }
        }
    }

    /** As [changed], for [url] as the address that was found or typed: with another one set, it changes nothing. */
    fun found(url: String): (SharedPreferences.Editor) -> Unit = if (prefs.wouldUse(url)) changed(url) else { _ -> }

    /**
     * As [found], with nobody choosing: discovery follows a panel's home to a new address. Where it can't tell that it's the
     * same one, as on a panel that hasn't learned its id yet, the one with the key gets a while to show it ([heldBy])
     * before anybody is asked. Without a key there's nothing to end, so nothing is asked.
     */
    fun followed(url: String): (SharedPreferences.Editor) -> Unit = if (prefs.wouldUse(url)) changed(url, waits = true) else { _ -> }

    /** A Home Assistant with the panel's key connected from [from]: if that's where the panel's address leads, it's the one that has it. Looks a name up: not on the main thread. */
    fun heldBy(from: InetAddress?) {
        if (from == null || prefs.leftHome == null) return
        val host = prefs.haBase?.let { runCatching { URI(it).host }.getOrNull() }?.removeSurrounding("[", "]") ?: return
        if (runCatching { InetAddress.getAllByName(host).any { it == from } }.getOrDefault(false)) prefs.answerLeftHome(another = false)
    }

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').let { if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBefore(':') }
}
