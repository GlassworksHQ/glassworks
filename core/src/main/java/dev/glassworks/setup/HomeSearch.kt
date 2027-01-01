/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.os.SystemClock
import android.widget.EditText
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.i18n.Catalog
import dev.glassworks.pocket.setup.TypedAddress
import dev.glassworks.ui.Glass
import dev.glassworks.ui.LineIcon

private val T = Catalog("onboarding")

/**
 * Finding Home Assistant on the setup screen, a wall panel's and Glassworks Pocket's: it's looked for first, and an address is
 * asked for only when nothing turned up or somebody wants to type one. Found, it says whose home it is, or asks which one of
 * several. It draws one scene at a time into [scene]; the looking itself is [HaDiscovery]'s. Main thread.
 */
internal class HomeSearch(context: Context, private val address: EditText, private val scene: SetupScene, private val now: () -> Long = SystemClock::elapsedRealtime) {
    var onAddress: ((String) -> Unit)? = null

    /** Look anew, as on a network the panel has just come to. */
    var onLookAgain: (() -> Unit)? = null
    var onChangeWifi: (() -> Unit)? = null

    /** "That's my home", or one of several: [picked] has to say how that went. */
    var onPick: ((HaDiscovery.Found) -> Unit)? = null

    /** What there is to check when nothing was found on the network of that name, where Android says it. */
    var nothing: (network: String?) -> String = { network ->
        if (network != null) T("onboarding.find.nothing.body", "network" to network) else T("onboarding.find.nothing.body_no_name")
    }

    /** Why looking any further than this many ms finds nothing, or null when it may. */
    var noUse: (looked: Long) -> String? = { null }

    /** The one that was picked, until the panel uses it: the code before that would lead to the other one. */
    private var picking: HaDiscovery.Found? = null

    private fun pick(h: HaDiscovery.Found) {
        if (picking != null) return
        picking = h
        problem = null
        scene.again()
        onPick?.invoke(h)
    }

    /** The panel uses it now, or [why] not. */
    fun picked(why: String?) {
        picking = null
        problem = why
        if (why != null) scene.again()
    }

    private val list = SetupList(context)

    /** When this look began; null while nobody looks. */
    private var since: Long? = null
    private var asksAddress = false

    /** The address that's being asked, and why the last one wasn't it. */
    private var checking: String? = null
    private var problem: String? = null

    /** Somebody types an address, or it's being asked: a home that is found meanwhile waits its turn. */
    val typing: Boolean get() = asksAddress && (checking != null || address.text.isNotBlank())

    /** The address field is up, or what was typed there is being asked. */
    val asks: Boolean get() = asksAddress

    /** The address was asked for, not only offered: the arrow leads back from it. */
    val canGoBack: Boolean get() = asksAddress && checking == null

    fun back(): Boolean {
        if (!canGoBack) return false
        asksAddress = false
        problem = null
        scene.again()
        return true
    }

    /** What was typed is being asked. */
    val checks: Boolean get() = checking != null

    /** It isn't being asked any more: somebody went back from that. */
    fun callOff() { checking = null; scene.again() }

    /** The next look begins from its start. */
    fun lookAnew() { since = null }

    /** In how many ms a look says something else by itself; null when only news change it. */
    val next: Long? get() = since?.takeIf { !asksAddress }?.let { began ->
        listOf(SetupTimes.FIND_NO_USE_MS, SetupTimes.FIND_STILL_MS, SetupTimes.FIND_NOTHING_MS).map { began + it - now() }.firstOrNull { it > 0 }
    }

    /** Nobody looks any more: the home is known, or the network went. What was typed stays for the next time. */
    fun rest() { since = null; asksAddress = false; checking = null; picking = null; problem = null }

    /** The screen is gone. */
    fun forget() { rest(); if (address.length() > 0) address.text.clear() }

    /** What's in the address field while it's up, for the screen that comes after this one; one that is being asked goes there too. */
    fun typed(): String? = address.text.toString().takeIf { asksAddress && it.isNotBlank() }
    fun again(typed: String) { asksAddress = true; address.setText(typed); address.setSelection(address.length()) }

    /** The one who types [v] wants to go on. */
    fun submit() {
        val v = address.text.toString().trim()
        if (v.isEmpty() || checking != null) return
        TypedAddress.serverHint(v)?.let { return ask(it) }
        checking = v
        problem = null
        scene.again()
        onAddress?.invoke(v)
    }

    /** How that went: [why] not, or null when Home Assistant is there. */
    fun answered(why: String?) {
        checking = null
        problem = why
        asksAddress = why != null
        if (why == null) address.text.clear()
        scene.again()
    }

    /** No home yet, or an address is asked for. [network]: its name, where Android says it. */
    fun bind(network: String?) {
        val at = checking
        when {
            at != null -> { scene.seeks(); scene.title(T("onboarding.connecting", "home" to TypedAddress.shown(TypedAddress.candidates(at).firstOrNull() ?: at))) }
            asksAddress -> bindAddress()
            else -> bindLooking(network)
        }
    }

    private fun bindLooking(network: String?) {
        if (since == null) { since = now(); onLookAgain?.invoke() }
        val looked = now() - since!!
        val why = noUse(looked)
        if (why != null || looked >= SetupTimes.FIND_NOTHING_MS) {
            scene.trouble(dot = false)
            scene.title(T("onboarding.find.nothing.title"))
            scene.body(why ?: nothing(network))
            scene.go(T("onboarding.find.again")) { since = null; scene.again() }
            scene.quiet(T("onboarding.find.type")) { ask() }
            scene.quieter(T("onboarding.find.wifi")) { onChangeWifi?.invoke() }
            return
        }
        scene.seeks()
        val slow = looked >= SetupTimes.FIND_STILL_MS
        scene.title(if (slow) T("onboarding.find.still.title") else T("onboarding.find.title"))
        scene.body(if (slow) T("onboarding.find.still.body") else T("onboarding.find.body"))
        scene.quiet(T("onboarding.find.type_instead")) { ask() }
    }

    /** [why]: what was wrong with the one there is. */
    fun ask(why: String? = null) { asksAddress = true; problem = why; scene.again() }

    private fun bindAddress() {
        scene.title(T("onboarding.find.nothing.title"))
        scene.body(T("onboarding.find.address"))
        scene.content(address)
        problem?.let { scene.line(it, bad = true) }
        if (problem != null) TypedAddress.serverPart(address.text.toString())?.let { part ->
            scene.remedy(part) { again(part); submit() }
        }
        scene.go(T("onboarding.find.connect")) { submit() }
    }

    /**
     * One or more answered. [url]: the one the panel would use. [news]: just now, so an address field nobody has typed in gives
     * way. The stored home can still answer even if only the others announced themselves this time.
     */
    fun bindFound(url: String, found: List<HaDiscovery.Found>, news: Boolean = false) {
        val homes = if (url.isNotEmpty() && found.isNotEmpty() && found.none { it.url == url }) listOf(HaDiscovery.Found("", url)) + found else found
        if (news && asksAddress && !typing) { asksAddress = false; problem = null } // what was wrong with an address says nothing of this one
        if (asksAddress) return bind(null)
        picking?.let { h -> scene.seeks(); scene.title(T("onboarding.connecting", "home" to name(h))); return }
        problem?.let { scene.line(it, bad = true) }
        if (homes.size > 1) {
            scene.title(T("onboarding.find.which.title"))
            scene.body(T("onboarding.find.which.body"))
            list.rows(homes.map { h -> SetupList.Row(LineIcon.HOME, name(h), line = host(h.url), sign = LineIcon.NEXT) { pick(h) } })
            scene.content(list)
            scene.quiet(T("onboarding.find.type_instead")) { ask() }
            return
        }
        val h = homes.firstOrNull { it.url == url } ?: HaDiscovery.Found("", url)
        scene.title(T("onboarding.found.title"))
        scene.body(T("onboarding.found.body"))
        list.rows(listOf(SetupList.Row(LineIcon.HOME, name(h), line = host(url), tone = Glass.GREEN)))
        scene.content(list)
        scene.go(T("onboarding.found.go")) { pick(h) }
        scene.quiet(T("onboarding.found.other")) { ask() }
    }

    companion object {
        /** What a home that says no name is called. */
        const val UNNAMED = "Home Assistant"

        fun name(h: HaDiscovery.Found) = h.name.ifEmpty { UNNAMED }
        private fun host(url: String) = url.substringAfter("://").substringBefore('/')
    }
}
