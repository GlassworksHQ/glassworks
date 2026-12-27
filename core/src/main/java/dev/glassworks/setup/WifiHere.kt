/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.os.SystemClock
import dev.glassworks.i18n.Catalog
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.provisioning.ImprovDone
import dev.glassworks.ui.LineIcon

private val T = Catalog("onboarding")

/**
 * The Wi-Fi step: the networks around the panel, the password of the one somebody taps, the join, and what to do when that
 * didn't work. Where the panel can't join a network by itself ([Networks] null) Android's own page leads instead. A phone
 * that wants to send its Wi-Fi over Bluetooth asks here too; until then nothing says that it could. It draws one scene of these at a time into the setup
 * screen's own words and buttons ([SetupScene]). Main thread.
 *
 * The password is in its field and nowhere else: gone once the panel is online, another network is picked, or the step or
 * the screen goes ([forget]). It stays while the panel joins, so that a typo is a letter to change and not a word to type
 * again.
 */
internal class WifiHere(context: Context, private val card: SetupScene, private val now: () -> Long = SystemClock::elapsedRealtime) {
    /** Joins [ssid]; the password is for that call alone. */
    var onJoin: ((ssid: String, password: String) -> Unit)? = null

    /** Somebody is at it: nothing else may take the radio now. */
    var onChoosing: (() -> Unit)? = null
    var onTurnOnWifi: (() -> Unit)? = null

    /** Android's own Wi-Fi settings, for a network that isn't in the list. */
    var onSettings: (() -> Unit)? = null
    var onHotspot: ((HotspotStep.Action) -> Unit)? = null
    var onImprov: ((WifiStep.Action) -> Unit)? = null

    private val list = SetupList(context)
    val password = SetupPassword(context) { join() }

    private var chosen: WifiNetwork? = null
    private var moreNetworks = false

    /** "Use your phone instead" was tapped: what Android asks for that, or says against it, is news now. */
    private var phoneAsked = false

    /** The failed join somebody has gone on from. */
    private var seenFailure: InstallerWifi? = null
    private var tooShort = false

    /** Tapped, and it asks for a user name too: the list says that the panel can't. */
    private var refused = false
    private var last: InstallerWifi? = null
    private var hasSettings = true
    private var joiningSince = 0L

    /** "Use another network" was tapped on a panel that is online. */
    var changing = false
        private set

    /** A network is being joined, from wherever its password came. */
    private var joining = false

    /** The networks are on screen, or about to be: they want to be fresh. Not while the panel joins one, nor under the keyboard. */
    val wantsScan: Boolean get() = chosen == null && !joining

    fun change() { changing = true; card.again() }

    /** The step is over, or the screen is: nothing of it stays. */
    fun forget() {
        password.forget()
        chosen = null; moreNetworks = false; phoneAsked = false; changing = false; tooShort = false; refused = false; joining = false
        last?.let { if (it.phase == InstallerWifi.Phase.FAILED) seenFailure = it }
    }

    /** The network that was picked and what was typed for it, for the screen that comes after this one: in memory, and nowhere else. */
    class Typed(val network: WifiNetwork, val password: String)

    /** Also while the panel joins: a typo is still a letter to change then. */
    fun typed(): Typed? = chosen?.takeIf { it.secure && password.typed.isNotEmpty() }?.let { Typed(it, password.typed) }
    fun again(t: Typed) { chosen = t.network; password.again(t.password) }

    val canGoBack: Boolean get() = !joining && (chosen != null || moreNetworks || changing || (phoneAsked && permission))
    private var permission = false

    /** One scene back; false when it's at its first. */
    fun back(): Boolean {
        when {
            !canGoBack -> return false
            chosen != null -> letGo()
            phoneAsked && permission -> phoneAsked = false
            moreNetworks -> moreNetworks = false
            else -> changing = false
        }
        card.again()
        return true
    }

    private fun letGo() {
        seenFailure = last
        chosen = null
        refused = false
        tooShort = false
        password.forget()
    }

    private fun choose(n: WifiNetwork) {
        letGo()
        if (n.asksForUser) { refused = true; card.again(); return }
        chosen = n
        onChoosing?.invoke()
        if (!n.secure) onJoin?.invoke(n.ssid, "")
        card.again()
    }

    private fun join() {
        val n = chosen ?: return
        val typed = password.typed
        if (n.secure && typed.isEmpty()) return
        tooShort = n.secure && n.tooShort(typed)
        if (!tooShort) { seenFailure = last; onChoosing?.invoke(); onJoin?.invoke(n.ssid, typed) }
        card.again()
    }

    /** Draws what there is to see now. */
    fun bind(networks: Networks?, improv: WifiStep.ImprovLine, installer: InstallerWifi?, spot: HotspotStep.Card?, settings: Boolean = true) {
        hasSettings = settings
        password.bindWords()
        if (last !== installer) {
            if (installer?.phase == InstallerWifi.Phase.CONNECTING && last?.phase != InstallerWifi.Phase.CONNECTING) joiningSince = now()
            last = installer
        }
        joining = installer?.phase == InstallerWifi.Phase.CONNECTING
        permission = spot?.action == HotspotStep.Action.ALLOW
        val picked = chosen
        val failed = installer?.takeIf { it.phase == InstallerWifi.Phase.FAILED && it !== seenFailure }
        val mine = failed?.takeIf { it.via == ImprovDone.Via.PANEL && it.ssid == picked?.ssid }
        when {
            joining -> bindJoining(installer!!)
            improv.phase in ASKED && !password.isShown -> bindBluetooth(improv)
            mine?.detail in WIFI_IS_OFF -> bindOff(spot)
            mine != null && !(picked!!.secure && mine.detail in ABOUT_THE_PASSWORD) -> bindFailure(mine)
            picked?.secure == true -> bindPassword(picked, mine)
            networks?.off == true || (networks == null && spot?.action == HotspotStep.Action.WIFI_SETTINGS) -> bindOff(spot)
            phoneAsked && permission -> bindPermission(spot!!)
            networks == null -> bindElsewhere(spot, failed)
            else -> bindList(networks, spot, failed)
        }
    }

    private fun bindJoining(i: InstallerWifi) {
        card.seeks()
        card.title(T("onboarding.wifi.joining", "network" to i.ssid))
        card.body(when {
            i.detail != null -> WifiWords.progress(i.detail)
            i.via == ImprovDone.Via.COMPUTER -> T("onboarding.wifi.joining.computer")
            i.via == ImprovDone.Via.SETUP_PAGE -> T("onboarding.wifi.joining.phone")
            now() - joiningSince >= SetupTimes.JOIN_LONG_MS -> T("onboarding.wifi.joining.long")
            else -> T("onboarding.wifi.joining.body")
        })
    }

    private fun bindPassword(n: WifiNetwork, failed: InstallerWifi?) {
        card.title(T("onboarding.wifi.password.title", "network" to n.ssid))
        if (!password.isAttachedToWindow) password.ask() // it just came: the keyboard with it
        card.content(password)
        when {
            tooShort -> card.line(T("onboarding.wifi.password.short"), bad = true)
            failed != null -> card.line(WifiWords.failure(failed.detail.orEmpty(), failed.restored), bad = true)
        }
        card.go(T("onboarding.wifi.join")) { join() }
    }

    private fun bindFailure(f: InstallerWifi) {
        val why = f.detail.orEmpty()
        card.trouble()
        if (why == WifiProvisioner.TIMED_OUT) {
            card.title(T("onboarding.wifi.far.title", "network" to f.ssid))
            card.body(WifiWords.back(T("onboarding.wifi.far.body"), f.restored))
        } else {
            card.title(T("onboarding.wifi.failed.title"))
            card.body(WifiWords.back(WifiWords.known(why) ?: T("onboarding.wifi.failed.body"), f.restored))
        }
        card.go(T("onboarding.again")) { if (chosen?.secure == true && password.typed.isEmpty()) { seenFailure = last; card.again() } else join() }
        card.quiet(T("onboarding.wifi.other")) { letGo(); card.again() }
        card.more(T("onboarding.wifi.saw.title"), listOf(SetupMore.Item(f.ssid, why)))
    }

    /** A phone nearby wants to send its Wi-Fi: may it, then it's its turn. A join it sent that failed is said here as well. */
    private fun bindBluetooth(i: WifiStep.ImprovLine) {
        if (i.phase == WifiStep.Phase.AUTHORIZED) card.seeks()
        card.title(i.title)
        card.body(i.detail)
        for (a in i.actions) if (a == WifiStep.Action.ALLOW) card.go(a.label) { onImprov?.invoke(a) } else card.quiet(a.label) { onImprov?.invoke(a) }
    }

    private fun bindOff(spot: HotspotStep.Card?) {
        card.trouble()
        card.title(T("onboarding.wifi.off.title"))
        card.body(T("onboarding.wifi.off.body"))
        card.go(HotspotStep.Action.WIFI_SETTINGS.label) {
            letGo()
            if (spot?.action == HotspotStep.Action.WIFI_SETTINGS) onHotspot?.invoke(HotspotStep.Action.WIFI_SETTINGS) else onTurnOnWifi?.invoke()
            card.again()
        }
        others()
    }

    private fun bindPermission(spot: HotspotStep.Card) {
        card.title(T("onboarding.wifi.phone"))
        card.body(spot.status.orEmpty())
        card.go(HotspotStep.Action.ALLOW.label) { onHotspot?.invoke(HotspotStep.Action.ALLOW) }
        card.quiet(T("onboarding.wifi.here")) { phoneAsked = false; card.again() }
    }

    private fun bindList(networks: Networks, spot: HotspotStep.Card?, failed: InstallerWifi?) {
        val all = networks.list
        val rest = moreNetworks && all.size > FIRST
        if (networks.looking) card.seeks()
        card.title(if (rest) T("onboarding.wifi.more_networks") else T("onboarding.wifi.title"))
        if (!rest) card.body(when {
            networks.looking -> T("onboarding.wifi.looking")
            all.isEmpty() -> T("onboarding.wifi.none")
            else -> T("onboarding.wifi.which")
        })
        val rows = if (networks.looking) BARS.map { SetupList.Row(LineIcon.WIFI, "", bar = it) } else (if (rest) all.drop(FIRST) else all.take(FIRST)).map { n ->
            SetupList.Row(LineIcon.WIFI, n.ssid, sign = LineIcon.LOCK.takeIf { n.secure }, signSays = T("onboarding.wifi.locked").takeIf { n.secure }) { choose(n) }
        }
        val last = when {
            networks.looking -> null
            !rest && all.size > FIRST -> SetupList.Row(LineIcon.WIFI, T("onboarding.wifi.more_networks"), sign = LineIcon.NEXT) { moreNetworks = true; card.again() }
            !hasSettings -> null
            else -> SetupList.Row(LineIcon.WIFI, T("onboarding.wifi.not_here"), T("onboarding.wifi.not_here.line"), sign = LineIcon.NEXT) { onSettings?.invoke() }
        }
        list.rows(rows + listOfNotNull(last))
        card.content(list)
        below(spot, failed)
        if (!rest) others()
    }

    /** Android's own Wi-Fi page chooses the network: the panel may not join one by itself, or can't see them. */
    private fun bindElsewhere(spot: HotspotStep.Card?, failed: InstallerWifi?) {
        card.title(T("onboarding.wifi.title"))
        card.body(T("onboarding.wifi.elsewhere"))
        card.go(T("onboarding.wifi.choose")) { onSettings?.invoke() }
        below(spot, failed)
        others()
    }

    /** What's under the networks: news of a join or of the panel's own Wi-Fi, and the way to that. */
    private fun below(spot: HotspotStep.Card?, failed: InstallerWifi?) {
        val news = spot?.status?.takeIf { spot.action != HotspotStep.Action.ALLOW && spot.action != HotspotStep.Action.WIFI_SETTINGS && (spot.action != null || phoneAsked) }
        when {
            refused -> card.line(WifiWords.reason(WifiProvisioner.EAP_UNSUPPORTED), bad = true)
            failed != null -> card.line(T("onboarding.wifi.join_failed", "network" to failed.ssid, "detail" to WifiWords.failure(failed.detail.orEmpty(), failed.restored)), bad = true)
            news != null && !changing -> card.line(news, bad = spot.tone == HotspotStep.Tone.ROSE)
        }
        // The panel is no access point while it's online.
        if (!changing && !moreNetworks && spot?.action in HotspotStep.OPENS) card.quiet(if (news != null) T("onboarding.wifi.phone.again") else T("onboarding.wifi.phone")) {
            phoneAsked = true
            spot?.action?.takeIf { it != HotspotStep.Action.ALLOW }?.let { onHotspot?.invoke(it) }
            card.again()
        }
    }

    private fun others() = card.more(T("onboarding.wifi.more.title"), listOf(
        SetupMore.Item(T("onboarding.wifi.more.ha"), T("onboarding.wifi.more.ha.text")),
        SetupMore.Item(T("onboarding.wifi.more.computer"), T("onboarding.wifi.more.computer.text")),
        SetupMore.Item(T("onboarding.wifi.more.cable"), T("onboarding.wifi.more.cable.text")),
    ))

    companion object {
        /** So many networks at first; the others are behind "More networks". */
        const val FIRST = 3

        /** Bluetooth has something to say: a phone asks, may send, or has sent. */
        val ASKED = setOf(WifiStep.Phase.ASKING, WifiStep.Phase.AUTHORIZED, WifiStep.Phase.FAILED, WifiStep.Phase.CONNECTING)
        private val BARS = listOf(96f, 142f, 80f)
        private val WIFI_IS_OFF = setOf(WifiProvisioner.WIFI_OFF, WifiProvisioner.WIFI_WONT_TURN_ON)

        /** Failures that end at the password, with the letters still there. */
        private val ABOUT_THE_PASSWORD = setOf(
            WifiProvisioner.WRONG_PASSWORD, WifiProvisioner.UNUSABLE_PASSWORD, WifiProvisioner.PSK_PASSWORD, WifiProvisioner.SAE_PASSWORD, WifiProvisioner.WEP_KEY,
        )
    }
}
