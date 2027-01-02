/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import dev.glassworks.discovery.LeftHome
import dev.glassworks.i18n.Catalog
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenSettings
import dev.glassworks.esphome.ReadableNoiseKeyStore
import dev.glassworks.esphome.StoredKey
import dev.glassworks.platform.Platform
import dev.glassworks.platform.PlatformApi
import dev.glassworks.pocket.HomeAddress
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.Homes
import dev.glassworks.pocket.HomesMove
import dev.glassworks.secrets.SecretPrefs
import dev.glassworks.secrets.SecretStore
import dev.glassworks.web.LocalName
import dev.glassworks.web.LocalRoute
import dev.glassworks.web.WebContexts
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.EndingSignIn
import dev.glassworks.auth.StoredAuth
import dev.glassworks.manage.shownName

private val T = Catalog("auth")

/**
 * The panel's core settings (SharedPreferences, private to the app). The app decides where each pane's
 * settings live (PanePrefs in the S1 app). Secrets (the ESPHome API encryption key in `kiosk.xml`,
 * which Home Assistant provisions, and the HA refresh token in `auth.xml`, see [auth]) are sealed
 * with the Keystore key ([SecretFiles]) and never logged.
 */
class KioskPrefs(
    context: Context,
    private val secrets: SecretStore = SecretStore.keystore(),
    private val platform: PlatformApi = Platform,
    /** Reads the wall panel's own settings in Pocket too ([asPanel]). */
    private val panelOnly: Boolean = false,
) : ScreenSettings {
    private val appContext = context.applicationContext ?: context
    private val sp = SecretFiles.open(context, "kiosk", secrets)
    private val authSp = SecretFiles.open(context, "auth", secrets)

    /** The underlying Android SharedPreferences for `kiosk.xml`, for listener deduplication in [dev.glassworks.device.PanelDevice]. */
    internal val rawFile: SharedPreferences get() = sp.raw

    /** `kiosk.xml` and `auth.xml` with their secrets opened, for the move between a panel's settings and Pocket's homes. */
    internal val settingsFile: SharedPreferences get() = sp
    internal val signInFile: SharedPreferences get() = authSp

    /** Only the web-context keys. Listing them must not decrypt the sign-ins. */
    internal val webContextFiles get() = listOf(authSp.raw, homesFile.webContextFile)
    /** The homes on disk, whatever the app is now. For what is about them all the time ([Homes.spacesGone]): else [homes]. */
    val homesFile: Homes by lazy { Homes(appContext, secrets) { platform.resolvesLocalNames } }

    /**
     * Glassworks Pocket's homes, null on a wall panel. In Pocket everything here that is about one Home Assistant (its
     * address, dashboard, sign-in, renderer and colors) is the open home's ([Homes.current]), and no other setting is.
     * Also null in Pocket while the key store is out and the homes were never made: these settings still have it all then.
     */
    val homes: Homes? get() = if (pocket && !panelOnly) HomesMove.ready(this) else null

    /** What the app is set to as a wall panel, also while it's Pocket: whoever has the panel, has it all that time. */
    @JvmSynthetic internal fun asPanel() = KioskPrefs(appContext, secrets, platform, panelOnly = true)

    /** The open home's id: what a page, a token and an answer belong to in Pocket. Null on a wall panel, and with no home. */
    val homeId: String? get() = homes?.current?.id

    /** A panel keeps the storage of the home it borrowed. A panel that never ran Pocket uses the app's default. */
    val homeSpace: String get() = if (pocket) homes?.current?.space.orEmpty() else homesFile.lent?.space.orEmpty()

    fun registerListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.unregisterOnSharedPreferenceChangeListener(l)

    /**
     * The dashboard URL setting: a URL, or [AUTO] (the default) to use Home Assistant's root on the
     * discovered [haUrl]. A URL saved by an earlier version is kept as is.
     */
    var urlSetting: String
        get() = homes.let { h -> if (h != null) h.current?.dashboard else sp.getString(KEY_URL, null)?.takeIf { it.isNotBlank() } } ?: AUTO
        // commit(), not apply(): a URL change can be followed by an app restart (secure-context hosts),
        // and an async write could be lost with the process, leaving the old URL ("auto").
        set(v) {
            val url = v.trim().ifEmpty { AUTO }
            homes?.run { changeCurrent(start = true) { it.copy(dashboard = url) } } ?: sp.edit().putString(KEY_URL, url).commit()
        }

    val isAutoUrl: Boolean get() = urlSetting.equals(AUTO, ignoreCase = true)

    /**
     * The dashboard URL to load, or "" while [isAutoUrl] and Home Assistant hasn't been found. A set URL on a `.local`
     * host loads through Home Assistant's [haUrl] where Android can't resolve the name ([dashboardRoute], #449).
     */
    var url: String
        get() = atAddressInUse(if (isAutoUrl) haUrl.takeIf { it.isNotEmpty() }?.let { "$it/" } ?: "" else dashboardRoute.url)
        set(v) { urlSetting = v }

    /** How [url] reaches a set dashboard URL: as set, or through [haUrl] in place of its `.local` name. */
    val dashboardRoute: LocalRoute get() = route(urlSetting)

    /** How the panel reaches [url] now: as set, or through [haUrl] in place of a `.local` name Android can't resolve (#449). */
    fun route(url: String): LocalRoute = LocalName.route(url, haUrl, platform.resolvesLocalNames)

    /**
     * The host the connecting screen names for a page at [url]: the `.local` name the person entered where the panel
     * reaches it by address (#449), else the page's own host. "" for no web page.
     */
    fun shownHost(url: String?): String {
        val host = url?.takeIf { it.startsWith("http") }?.let { Uri.parse(it).host }.orEmpty()
        val r = dashboardRoute as? LocalRoute.ByAddress ?: return host
        return if (host.isNotEmpty() && host == Uri.parse(r.url).host) r.name else host
    }

    /** As [shownHost], but the open home's name in Pocket, once it has one: two homes are often both `homeassistant.local`. */
    fun shownHome(url: String?): String = homes?.current?.name?.takeIf { it.isNotBlank() } ?: shownHost(url)

    /**
     * The dashboard loads through the address discovery found, or waits for one: a load error may mean that address
     * changed, or that discovery hasn't found it yet.
     */
    val loadsFoundAddress: Boolean
        get() = isAutoUrl || dashboardRoute.let { it is LocalRoute.ByAddress || it is LocalRoute.NoAddressYet }

    /** Home Assistant base URL found by discovery or entered on the sign-in screen (`http://h:8123`). */
    val haUrl: String get() = homes.let { h -> if (h != null) h.current?.address?.url else sp.getString("ha_url", "") } ?: ""

    /** How [haUrl] was learnt: `mdns`, `esphome`, `manual` (HaDiscovery.SOURCE_*), or "". */
    val haUrlSource: String get() = homes.let { h -> if (h != null) h.current?.address?.source else sp.getString("ha_url_source", "") } ?: ""

    /** The id of the Home Assistant at [haUrl], as it announces it on the network; null while that isn't known. */
    val haUrlId: String? get() = homes.let { h -> if (h != null) h.current?.address?.id else sp.getString("ha_url_id", null) }

    /** Somebody chose the Home Assistant at [haUrl] over the panel's earlier one ([dev.glassworks.discovery.HaDiscovery.useOther]). */
    val haUrlChosen: Boolean get() = homes.let { h -> if (h != null) h.current?.address?.chosen == true else sp.getBoolean("ha_url_chosen", false) }

    /**
     * [id] and [chosen] go with [url]: without them, an earlier address's aren't kept. [also]: saved in the same step, or not
     * at all. It's for the panel's own settings, so nothing in Pocket.
     */
    fun setHaUrl(url: String, source: String, id: String? = null, chosen: Boolean = false, also: (SharedPreferences.Editor) -> Unit = {}): Boolean =
        homes?.run { changeCurrent(start = true) { it.copy(address = HomeAddress(url, source, id, chosen)) } }
            ?: sp.edit().putString("ha_url", url).putString("ha_url_source", source).putString("ha_url_id", id).putBoolean("ha_url_chosen", chosen).also(also).commit()

    // ---- the Home Assistant that has this panel, when the address changes ([dev.glassworks.discovery.HomeMove])

    /** As [urlSetting], on a wall panel, with [also] saved in the same step or not at all. */
    fun setUrlSetting(url: String, also: (SharedPreferences.Editor) -> Unit): Boolean {
        if (homes != null) { urlSetting = url; return true }
        return sp.edit().putString(KEY_URL, url.trim().ifEmpty { AUTO }).also(also).commit()
    }

    /** A Home Assistant has this panel: added with its key, or without one, and not removed there since. */
    val hasPlace: Boolean get() = haHasIt || apiEncryption

    /**
     * The panel's ESPHome key, that it has been added, and what hangs on those, as before the first Home Assistant: the panel
     * starts afresh for another one. Only with a person's choice of that ([dev.glassworks.discovery.HomeMoves]): an update, a
     * start or an address that discovery follows never changes who has the panel. [sameAddress]: the next one is at the very
     * address it had. The panel's sign-in ends with the place ([signInEnded]); with [keepsNewer], one somebody made
     * since then, at the address the panel has now, stays: that's the next one's.
     */
    fun endPlace(e: SharedPreferences.Editor, sameAddress: Boolean = leftHome?.here == true, keepsNewer: Boolean = false) {
        val newer = keepsNewer && leftHome != null && sp.getBoolean(NEW_SIGN_IN, false) &&
            haBase.let { it != null && dev.glassworks.auth.FrontendUrls.sameOrigin(it, authSp.getString("ha_base", null)) }
        if (!newer) signInMark().let { if (it.isNotEmpty()) e.putString(KEY_SIGN_IN_ENDED, it) }
        if (sameAddress) e.putBoolean(KEY_LENT_ENDED, true)
        e.remove("api_key").putBoolean("api_encryption", false).putBoolean(KEY_PLACE_ENDED, true).putBoolean("place_ended_here", sameAddress).remove("place_followed")
        e.putInt(KEY_PLACES, places + 1)
        // The radio's: where Home Assistant was last, which may reach it.
        if (leftHome == null) movedAt = SystemClock.elapsedRealtime()
        for (k in listOf("dashboards", KEY_HA_SEEN, KEY_HA_REMOVED, KEY_HA_SKIPPED, KEY_NAME_IN_HOME, KEY_NAME_HOME, "lan_setup_until", "lan_setup_settings_until", "radio_ha_ipv4", "radio_ha_ipv6") + LEFT_HOME) e.remove(k)
    }

    /** Which sign-in is stored, "" for none: another one each time one is stored, and it says nothing about it. Without the key store. */
    private fun signInMark(): String = (authSp.raw.all["refresh_token"] as? String)?.let(::markOf).orEmpty()

    /**
     * The stored sign-in ended with the place of its Home Assistant ([endPlace]), in the very step that ended it: from there on
     * it reads as none, until [dev.glassworks.auth.HaAuth.endWithPlace] has removed it.
     */
    val signInEnded: Boolean get() = sp.getString(KEY_SIGN_IN_ENDED, null)?.let { it == signInMark() } == true

    /**
     * The home in Pocket that the panel was given ends with the place too, whether or not the panel still has its sign-in
     * ([dev.glassworks.pocket.HomesMove.endLent]). Until that's saved.
     */
    var lentEnded: Boolean
        get() = sp.getBoolean(KEY_LENT_ENDED, false)
        internal set(v) { sp.edit().run { if (v) putBoolean(KEY_LENT_ENDED, true) else remove(KEY_LENT_ENDED) }.commit() }

    /**
     * Counts the places that ended, in the very step that ends one ([endPlace]). What was begun for a Home Assistant and comes
     * to its end later holds only while this is as it was then.
     */
    val places: Int get() = sp.getInt(KEY_PLACES, 0)

    /** What runs still has to let go of the Home Assistant whose place ended ([dev.glassworks.device.PanelDevice]). */
    var placeEnded: Boolean
        get() = sp.getBoolean(KEY_PLACE_ENDED, false)
        set(v) { sp.edit().run { if (v) putBoolean(KEY_PLACE_ENDED, true) else remove(KEY_PLACE_ENDED).remove("place_ended_here").remove("place_followed") }.commit() }

    /** With [placeEnded]: the next Home Assistant is at the same address, so an address tells nothing of whose something is. */
    val placeEndedHere: Boolean get() = sp.getBoolean("place_ended_here", false)

    /** With [placeEnded]: the panel's own part is done, and only Manage's is left. */
    var placeFollowed: Boolean
        get() = sp.getBoolean("place_followed", false)
        set(v) { sp.edit().putBoolean("place_followed", v).commit() }

    /** The panel goes to another address, and nobody has said whether that's another Home Assistant than [left]: [leftHome] asks. */
    fun leave(left: LeftHome, e: SharedPreferences.Editor, waits: Boolean = false) {
        if (waits) leftSince = SystemClock.elapsedRealtime()
        if (leftHome == null) { movedAt = SystemClock.elapsedRealtime(); e.remove(NEW_SIGN_IN) }
        e.putString(KEY_LEFT_HOME, left.url).putString("left_home_name", left.name).putString("left_home_id", left.id).putBoolean("left_home_waits", waits).putBoolean("left_home_here", left.here)
    }

    /**
     * [leftHome], once it's time to ask somebody. Where nobody chose the address, the one that has the key first gets [PROOF_MS]
     * to show that it's the same ([dev.glassworks.discovery.HomeMoves.heldBy]): Home Assistant tries a panel it lost again within
     * a minute or so. Counted from the app's start at the earliest, and not by the clock, which is wrong after a power cut.
     */
    fun leftHomeToAsk(now: Long = SystemClock.elapsedRealtime()): LeftHome? =
        leftHome?.takeIf { haBase != null && (!sp.getBoolean("left_home_waits", false) || now - maxOf(leftSince, Platform.processStartElapsedMs() ?: 0) >= PROOF_MS) }

    /** Nothing is in question: the panel stays with, or is back at, the one that has it. */
    fun settle(e: SharedPreferences.Editor) = LEFT_HOME.forEach { e.remove(it) }

    /** The one whose place is in question, or null. Gone by itself once the panel is back at its address. */
    val leftHome: LeftHome?
        get() {
            val url = sp.getString(KEY_LEFT_HOME, null)?.takeIf { !pocket || panelOnly } ?: return null // Pocket goes to homes, and leaves none
            val here = sp.getBoolean("left_home_here", false)
            val id = sp.getString("left_home_id", null)
            val same = haBase?.let { dev.glassworks.auth.FrontendUrls.sameOrigin(it, url) } == true
            // [LeftHome.here] as things are now: the panel may have gone elsewhere since that was saved.
            return if (!hasPlace || same && (!here || id == haUrlId)) null else LeftHome(url, sp.getString("left_home_name", null).orEmpty(), id, here = same)
        }

    /**
     * Who the panel's sign-in is, by Home Assistant's id for them; kept when it runs out, to tell whether the next is the same
     * person. "" for nobody, or for one nobody could name. Null on a panel that hasn't learned it yet: one from before this was
     * kept, where nothing is cleared for not knowing.
     */
    var signedInPerson: String?
        get() = sp.getString("signed_in_person", null)
        set(v) = sp.edit().putString("signed_in_person", v).apply()

    /** With a new sign-in, until it's known whose it is: who had the panel before it, as [signedInPerson] had them. Null once that's settled. */
    var personBefore: String?
        get() = sp.getString("person_before", null)
        set(v) = sp.edit().run { if (v == null) remove("person_before") else putString("person_before", v) }.apply()

    /** For a save that gives the panel a sign-in from elsewhere: it's the next one's ([endPlace]), and perhaps another person's. */
    @JvmSynthetic internal fun otherSignIn(e: SharedPreferences.Editor) {
        e.putBoolean(NEW_SIGN_IN, true)
        val had = signedInPerson.takeIf { personBefore == null } ?: return
        e.putString("person_before", had).putString("signed_in_person", "")
    }

    /** Somebody said what [leftHome] is: [another] Home Assistant, or the same one. False when it couldn't be saved. */
    fun answerLeftHome(another: Boolean): Boolean = sp.edit().also { if (another) endPlace(it, keepsNewer = true) else settle(it) }.commit().also { if (it && another) dev.glassworks.auth.HaAuth.endWithPlace() }

    /**
     * The Home Assistant the panel talks to (sign-in, relative media URLs): the origin of the
     * configured dashboard [url], else the discovered [haUrl]. Null if neither is known.
     */
    val haBase: String?
        get() = baseOf(urlSetting)?.let(::atAddressInUse)

    /** In Pocket, [url] at the open home's address that's in use now ([HomeReach]), with the same path. A wall panel has one address. */
    private fun atAddressInUse(url: String): String {
        val h = homes ?: return url
        val at = (h.current?.let(h::way) as? HomeReach.Way.At)?.url ?: return url
        return if (OAuth.origin(url).let { it == null || it == at }) url else Homes.moved(url, at)
    }

    /** What [haBase] would be with [setting] as the address, as things are now. */
    fun baseOf(setting: String): String? = baseOf(setting, haUrl)

    @JvmSynthetic internal fun baseOf(setting: String, found: String): String? =
        (if (setting.equals(AUTO, ignoreCase = true)) null else OAuth.origin(LocalName.route(setting, found, platform.resolvesLocalNames).url)) ?: found.takeIf { it.isNotEmpty() }

    /**
     * Whether the panel would talk to the Home Assistant at [url] with that as [haUrl]: not with a typed address, nor with a
     * typed `.local` name whose port is another one's, since a found address only stands in for the name.
     */
    fun wouldUse(url: String): Boolean = dev.glassworks.auth.FrontendUrls.sameOrigin(baseOf(urlSetting, url), url)

    /**
     * Saves [url] for a dashboard somebody picked from Home Assistant's list. Its address is the one discovery found, unless
     * somebody had typed one: that stays theirs, whichever dashboard of it opens.
     */
    fun pickDashboard(url: String) {
        if (homes == null) sp.edit().putString(KEY_PICKED, url.takeIf { isAutoUrl || picksAtFound }).commit()
        urlSetting = url
    }

    /** The dashboard set was picked from the list of the Home Assistant that discovery found ([pickDashboard]). */
    private val picksAtFound: Boolean get() = !isAutoUrl && sp.getString(KEY_PICKED, null) == urlSetting && haUrlSource == dev.glassworks.discovery.HaDiscovery.SOURCE_MDNS && dev.glassworks.auth.FrontendUrls.sameOrigin(urlSetting, haUrl)

    /** Whether another Home Assistant at [url] is one to offer: the panel would use it, or has only picked a dashboard of the one it found. */
    fun mayOffer(url: String): Boolean = !dev.glassworks.auth.FrontendUrls.sameOrigin(haBase, url) && (picksAtFound || wouldUse(url))

    /** What goes into the save of another Home Assistant's found address: a dashboard picked at the one before isn't there. */
    fun withoutPicked(): (SharedPreferences.Editor) -> Unit = if (picksAtFound) { e -> e.putString(KEY_URL, AUTO) } else { _ -> }

    /**
     * The address to ask whether Home Assistant is in reach, for a Wi-Fi change (#660): as [haBase], but a set address
     * that java.net.URI reads no host from (`home_assistant`) as Android's Uri reads it. "" when one is set and nothing
     * reads it: that isn't "no address yet", which null is.
     */
    val haToReach: String?
        get() = if (isAutoUrl) haUrl.takeIf { it.isNotEmpty() } else dev.glassworks.auth.FrontendUrls.originOf(url) ?: haUrl

    /**
     * [haBase] as the setting names it: a `.local` host stays one. For what compares with the setting or writes it
     * (the dashboard select), so a choice there keeps the name the person entered.
     */
    val settingBase: String?
        get() = (if (isAutoUrl) null else OAuth.origin(urlSetting)) ?: haUrl.takeIf { it.isNotEmpty() }

    /**
     * What Home Assistant calls this panel, as the engine last heard it ([heardNameInHome]): the Manage page says which panel
     * it is with it. Null for another Home Assistant than the one it came from, and when nobody said: GeckoView's page keeps
     * the device list to itself.
     */
    val nameInHome: String? get() = sp.getString(KEY_NAME_IN_HOME, null)?.takeIf { sp.getString(KEY_NAME_HOME, null) == haBase?.let(OAuth::origin) }

    /**
     * The Home Assistant at [home] calls this panel [name], or has no such device (null). Saved with [home], and only while
     * the panel is signed in and talks to that one: an engine may still hear the old one for a moment after a change.
     */
    fun heardNameInHome(name: String?, home: String) {
        val from = OAuth.origin(home)
        if (from == null || from != haBase?.let(OAuth::origin) || !authSp.raw.contains("refresh_token") || signInEnded) return
        val shown = name?.let(::shownName).orEmpty()
        if (shown.isEmpty()) return forgetNameInHome()
        if (shown != nameInHome) sp.edit().putString(KEY_NAME_IN_HOME, shown).putString(KEY_NAME_HOME, from).apply()
    }

    /** Whoever signs in next may be at another Home Assistant, also at the same address. */
    internal fun forgetNameInHome() {
        if (sp.contains(KEY_NAME_IN_HOME)) sp.edit().remove(KEY_NAME_IN_HOME).remove(KEY_NAME_HOME).apply()
    }

    // ---- first-boot setup screen + dashboard select (docs/onboarding.md, steps 4-5)

    /** Home Assistant has subscribed to the panel's ESPHome states at least once (it added the panel). */
    var haSeen: Boolean
        get() = sp.getBoolean(KEY_HA_SEEN, false)
        set(v) = sp.edit().putBoolean(KEY_HA_SEEN, v).apply()

    /**
     * Home Assistant had added the panel, and has removed it: as it does, it takes back the key it gave ([noiseKeyStore]). Until it
     * adds it again. Only what the Overview says goes by this: pairing over the LAN stays closed ([lanSetupOver]).
     * A panel whose key it never had, or that was off just then, can't tell.
     */
    val haRemoved: Boolean get() = sp.getBoolean(KEY_HA_REMOVED, false)

    /** Home Assistant has the panel now: added, and not removed since. */
    val haHasIt: Boolean get() = haSeen && !haRemoved

    /** Home Assistant subscribed to the panel's states: it has added it. True the first time, or after it was removed. */
    fun haAdded(): Boolean {
        if (haHasIt) return false
        sp.edit().putBoolean(KEY_HA_SEEN, true).remove(KEY_HA_REMOVED).apply()
        return true
    }

    /**
     * Until when (wall clock, ms) pairing over the LAN is open again after Home Assistant adopted the panel: the
     * Home Assistant button or the installer's USB op re-arm it (dev.glassworks.setup.LanSetup, #34). 0 = not armed.
     */
    var lanSetupUntil: Long
        get() = open("lan_setup_until")
        private set(v) = sp.edit().putLong("lan_setup_until", v).apply()

    /** [key]'s end, or 0 once it isn't one from the last half hour: a clock that starts years ago opens no old window again. */
    private fun open(key: String): Long = sp.getLong(key, 0L).takeIf { it - System.currentTimeMillis() <= dev.glassworks.setup.LanSetup.ARM_MS } ?: 0L

    /**
     * Pairing over the LAN closes until it's re-armed: Home Assistant adopted the panel, or a PIN is set
     * ([dev.glassworks.settings.PinLock]), which anyone at the panel could get around by setting it up again.
     */
    val lanSetupOver: Boolean
        get() = haSeen || sp.contains(dev.glassworks.settings.PinLock.PIN)

    /** Pairing over the LAN is open: the panel is still being set up ([lanSetupOver]), or it was re-armed lately. */
    val lanPairingOpen: Boolean
        get() = !lanSetupOver || System.currentTimeMillis() < lanSetupUntil

    /** Opens pairing over the LAN for [dev.glassworks.setup.LanSetup.ARM_MS] from now. */
    fun armLanSetup() {
        lanSetupUntil = System.currentTimeMillis() + dev.glassworks.setup.LanSetup.ARM_MS
    }

    /**
     * [armLanSetup] from the panel's own settings or its Manage page, which a PIN guards: the setup page may change more
     * than the Wi-Fi until then ([lanSetupLimited]).
     */
    fun armLanSetupFully() {
        val until = System.currentTimeMillis() + dev.glassworks.setup.LanSetup.ARM_MS
        sp.edit().putLong("lan_setup_until", until).putLong("lan_setup_settings_until", until).apply()
    }

    /**
     * The setup page over the network changes nothing but Wi-Fi now: a PIN is set, and nobody past it allowed more. Its code
     * is on the panel's screen, so anyone there could otherwise change the panel, its Home Assistant included.
     */
    val lanSetupLimited: Boolean
        get() = System.currentTimeMillis() >= open("lan_setup_settings_until") && sp.contains(dev.glassworks.settings.PinLock.PIN)

    /** Ends a re-arm now: pairing over the LAN is closed again once Home Assistant has the panel. */
    fun closeLanSetup() {
        lanSetupUntil = 0L
        sp.edit().remove("lan_setup_settings_until").apply()
    }

    /** A Home Assistant administrator may control this panel from its Manage page ([dev.glassworks.manage.ManageRemote]). Off until someone at the panel says so. */
    var remoteControl: Boolean
        get() = sp.getBoolean("remote_control", false)
        set(v) = sp.edit().putBoolean("remote_control", v).apply()

    /** Pairing over the LAN is open because someone re-armed it, not only because Home Assistant hasn't added the panel. */
    val lanSetupArmed: Boolean
        get() = lanSetupOver && System.currentTimeMillis() < lanSetupUntil

    /**
     * The app runs as Glassworks Pocket (dev.glassworks.pocket.PocketMode, which alone sets it, through [HomesMove]) and not as a wall panel.
     * Written with commit(): the app restarts for it. When that couldn't be saved, it stays what it was. The crash guard's
     * records go with the mode they were made in, since each has its own [vitroEnabled].
     */
    var pocket: Boolean
        get() = sp.getBoolean(KEY_POCKET, false)
        internal set(v) {
            if (v == pocket) return
            val saved = sp.edit().putBoolean(KEY_POCKET, v).remove(KEY_VITRO_STRIKES).remove(KEY_VITRO_LATE_STRIKES).remove(KEY_VITRO_START).remove(KEY_VITRO_STARTS)
                .remove(KEY_VITRO_OFF_REASON).remove(KEY_VITRO_OFF_AT).remove(KEY_VITRO_OFF_LATE).remove(KEY_VITRO_OFF_NOTICE)
                .commit()
            // Android keeps what it couldn't write in memory: this process would go on in a mode the next one doesn't know.
            if (!saved) sp.edit().putBoolean(KEY_POCKET, !v).commit()
        }

    /** Pocket has said once where its settings are ([dev.glassworks.pocket.PocketTip]). */
    var pocketTipShown: Boolean
        get() = sp.getBoolean(KEY_POCKET_TIP_SHOWN, false)
        internal set(v) = sp.edit().putBoolean(KEY_POCKET_TIP_SHOWN, v).apply()

    /** Where [vitroEnabled] is kept: the panel's choice, or Pocket's own while no home is open. Each home has its own ([Home.vitro]). */
    private val vitroKey: String get() = if (pocket) KEY_POCKET_VITRO_ENABLED else KEY_VITRO_ENABLED

    /**
     * Native Lovelace rendering engine (Vitro Beta): off by default on a panel and on in [pocket], read once at process start. Written with
     * commit(): the app restarts for it, and an async write could be lost with the process. Turning it on clears
     * what [VitroSentinel] recorded, so Vitro starts again with a clean slate. Setting it to what it already is does nothing.
     */
    var vitroEnabled: Boolean
        get() = homes?.current?.let { it.vitro ?: true } ?: sp.getBoolean(vitroKey, pocket)
        set(v) {
            // Unchanged, nothing changes: MainActivity sets it on every intent that carries `vitro`, the activity's
            // recreate included, and clearing the marker and the strikes there would keep the crash guard from counting.
            if (v == vitroEnabled) return
            val e = sp.edit()
            keepVitro(e, v)
            if (v) e.remove(KEY_VITRO_STRIKES).remove(KEY_VITRO_LATE_STRIKES).remove(KEY_VITRO_OFF_REASON).remove(KEY_VITRO_OFF_AT)
                .remove(KEY_VITRO_OFF_LATE).remove(KEY_VITRO_OFF_NOTICE)
            // On or off, the last start's marker goes: it belonged to the setting before this one.
            e.remove(KEY_VITRO_START).remove(KEY_VITRO_STARTS)
            e.commit()
        }

    /** Writes [on] where [vitroEnabled] reads it: to the open home, or with none to [e], which isn't committed yet. False when it couldn't be. */
    private fun keepVitro(e: android.content.SharedPreferences.Editor, on: Boolean): Boolean =
        homes?.takeIf { it.current != null }?.changeCurrent { it.copy(vitro = on) } ?: true.also { e.putBoolean(vitroKey, on) }

    /** Vitro runs the JavaScript in cards itself (EngineSettings.cardScripts). Read once at process start, so it's written with commit(). */
    var cardScripts: Boolean
        get() = sp.getBoolean(KEY_CARD_SCRIPTS, false)
        set(v) { sp.edit().putBoolean(KEY_CARD_SCRIPTS, v).commit() }

    /** Seeds Vitro on once for a fresh install on a low-RAM frame, without overriding an explicit choice or sentinel disable. */
    fun defaultVitroEnabled() {
        if (!sp.contains(KEY_VITRO_ENABLED)) sp.edit().putBoolean(KEY_VITRO_ENABLED, true).commit()
    }

    /** Crashes in a row soon after a start with Vitro on ([VitroSentinel]); 0 once a start stays up. */
    var vitroCrashStrikes: Int
        get() = sp.getInt(KEY_VITRO_STRIKES, 0)
        set(v) {
            if (v == 0) sp.edit().remove(KEY_VITRO_STRIKES).commit() else sp.edit().putInt(KEY_VITRO_STRIKES, v).commit()
        }

    /**
     * Crashes in Vitro's own code in a row, each after the start window but within [VitroSentinel.LATE_WINDOW_MS] of its
     * start (a card's minute tick that throws); 0 once a start stays up through that, or crashes outside Vitro.
     */
    var vitroLateStrikes: Int
        get() = sp.getInt(KEY_VITRO_LATE_STRIKES, 0)
        set(v) {
            if (v == 0) sp.edit().remove(KEY_VITRO_LATE_STRIKES).commit() else sp.edit().putInt(KEY_VITRO_LATE_STRIKES, v).commit()
        }

    /**
     * One start with Vitro on, as [VitroSentinel] marks it before Vitro draws: start [n] of this setting, on boot [boot]
     * (null where Android can't tell one boot from the next), in process [pid], at [atMs] on the elapsed clock,
     * [atWallMs] on the wall clock, and the package's own [updatedAt] (null in markers written before it was kept).
     * [drawn] once the first page was drawn.
     */
    class VitroStart(
        val n: Int,
        val boot: String?,
        val pid: Int,
        val atMs: Long,
        val atWallMs: Long,
        val drawn: Boolean = false,
        val updatedAt: Long? = null,
    ) {
        internal fun encode(): String = listOf("2", n, if (drawn) 1 else 0, pid, atMs, atWallMs, updatedAt ?: 0L, boot.orEmpty()).joinToString("|")

        internal companion object {
            fun decode(s: String?): VitroStart? = runCatching {
                when {
                    s == null -> null
                    s.startsWith("2|") -> {
                        val f = s.split('|', limit = 8).takeIf { it.size == 8 } ?: return@runCatching null
                        VitroStart(f[1].toInt(), f[7].ifEmpty { null }, f[3].toInt(), f[4].toLong(), f[5].toLong(), f[2] == "1", f[6].toLong())
                    }
                    s.startsWith("1|") -> {
                        val f = s.split('|', limit = 7).takeIf { it.size == 7 } ?: return@runCatching null
                        VitroStart(f[1].toInt(), f[6].ifEmpty { null }, f[3].toInt(), f[4].toLong(), f[5].toLong(), f[2] == "1", null)
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }

    /** The last start's marker ([VitroStart]), while it is still open: begun, and not yet settled. */
    val vitroStart: VitroStart?
        get() = VitroStart.decode(sp.getString(KEY_VITRO_START, null))

    /** The number the next start with Vitro on gets (1, 2, …), counted from when the setting last changed. */
    val nextVitroStart: Int
        get() = sp.getInt(KEY_VITRO_STARTS, 0) + 1

    /** Marks [start] as begun, before Vitro draws anything. commit(): a native crash a moment later must find it. */
    fun beginVitroStart(start: VitroStart): Boolean =
        sp.edit().putString(KEY_VITRO_START, start.encode()).putInt(KEY_VITRO_STARTS, start.n).commit()

    /** The open start drew its first page: from here only a crash Android names ([VitroSentinel]) counts. */
    fun markVitroStartDrawn(): Boolean {
        val s = vitroStart ?: return false
        if (s.drawn) return true
        return sp.edit().putString(KEY_VITRO_START, VitroStart(s.n, s.boot, s.pid, s.atMs, s.atWallMs, drawn = true, updatedAt = s.updatedAt).encode()).commit()
    }

    /** The open start is accounted for (it stayed up, the app restarted itself, its end was counted): no marker left. */
    fun settleVitroStart(): Boolean = !sp.contains(KEY_VITRO_START) || sp.edit().remove(KEY_VITRO_START).commit()

    /** [strikes] crashes in a row ([vitroCrashStrikes]) and the open start settled, in one commit: never counted twice. */
    fun recordVitroStrikes(strikes: Int): Boolean {
        val e = sp.edit().remove(KEY_VITRO_START)
        if (strikes == 0) e.remove(KEY_VITRO_STRIKES) else e.putInt(KEY_VITRO_STRIKES, strikes)
        return e.commit()
    }

    /**
     * [VitroSentinel] turned Vitro off: why (the exception and where it came from, or how the start ended), when (ms
     * since the epoch), and which count did it: [late] for crashes in Vitro within [VitroSentinel.LATE_WINDOW_MS] of
     * their starts ([turnVitroOffAfterLateCrashes]), else failed starts in a row ([turnVitroOffAfterCrashes]).
     */
    class VitroTurnedOff(val reason: String, val atMs: Long, val late: Boolean = false)

    /** What [turnVitroOffAfterCrashes] or [turnVitroOffAfterLateCrashes] recorded, while Vitro stays off; null once it's turned on again. */
    val vitroTurnedOff: VitroTurnedOff?
        get() = sp.getString(KEY_VITRO_OFF_REASON, null)?.takeUnless { vitroEnabled }
            ?.let { VitroTurnedOff(it, sp.getLong(KEY_VITRO_OFF_AT, 0L), sp.getBoolean(KEY_VITRO_OFF_LATE, false)) }

    /**
     * Turns Vitro off after it crashed the app at start again and again ([VitroSentinel]), and keeps why for the
     * Labs page and a notice at the next start. One commit(), from the crashing thread: the process ends right after.
     */
    fun turnVitroOffAfterCrashes(reason: String, atMs: Long): Boolean = turnVitroOff(reason, atMs, late = false)

    /** [turnVitroOffAfterCrashes] for crashes in Vitro a while after each start ([VitroSentinel.LATE_STRIKES]). */
    fun turnVitroOffAfterLateCrashes(reason: String, atMs: Long): Boolean = turnVitroOff(reason, atMs, late = true)

    private fun turnVitroOff(reason: String, atMs: Long, late: Boolean): Boolean =
        sp.edit().also { e -> if (!keepVitro(e, false)) return false }.remove(KEY_VITRO_STRIKES).remove(KEY_VITRO_LATE_STRIKES).remove(KEY_VITRO_START).remove(KEY_VITRO_STARTS)
            .putString(KEY_VITRO_OFF_REASON, reason).putLong(KEY_VITRO_OFF_AT, atMs).putBoolean(KEY_VITRO_OFF_LATE, late)
            .putBoolean(KEY_VITRO_OFF_NOTICE, true)
            .commit()

    /** Stays pending until the panel draws its notice or Pocket takes it for its toast. */
    val vitroOffNoticePending: Boolean get() = sp.getBoolean(KEY_VITRO_OFF_NOTICE, false)

    fun takeVitroOffNotice(): Boolean {
        val pending = vitroOffNoticePending
        if (pending) sp.edit().remove(KEY_VITRO_OFF_NOTICE).commit()
        return pending
    }

    /** The panel has been online over Wi-Fi at least once (the boot screen's "Connecting to Wi-Fi…" hint). */
    var wifiSeen: Boolean
        get() = sp.getBoolean(KEY_WIFI_SEEN, false)
        set(v) = sp.edit().putBoolean(KEY_WIFI_SEEN, v).apply()

    /** The panel's clock when Home Assistant last answered, about hourly ([dev.glassworks.relays.ClockTrust]). 0: never. */
    var clockSeenAt: Long
        get() = sp.getLong(KEY_CLOCK_SEEN_AT, 0L)
        set(v) = sp.edit().putLong(KEY_CLOCK_SEEN_AT, v).apply()

    /** The device has reported a dock at least once: Home Assistant keeps its *Docked* sensor from then on (dev.glassworks.dock.Docked). */
    var dockSeen: Boolean
        get() = sp.getBoolean("dock_seen", false)
        set(v) = sp.edit().putBoolean("dock_seen", v).apply()

    /**
     * The corner hint (settings/CornerHint) waits to show: setup finished on a screen that takes a tap, and the hint
     * hasn't been dismissed. [armCornerHint] sets it, [cornerHintDone] clears it for good.
     */
    val cornerHintArmed: Boolean
        get() = sp.getBoolean(KEY_CORNER_HINT, false)

    /**
     * Somebody has used this as a wall panel: setup finished, they know the way to the settings, or they changed what the panel
     * does. None of these is written by the app itself on a device that only has it installed ([dev.glassworks.pocket.FirstRun]).
     */
    val usedAsPanel: Boolean get() = cornerHintArmed || sp.getBoolean(KEY_CORNER_HINT_DONE, false) || BY_HAND.any(sp::contains)

    /** Setup finished: the corner hint shows, unless it is done ([cornerHintDone], [checkCornerHint]). */
    fun armCornerHint() {
        if (!sp.getBoolean(KEY_CORNER_HINT_DONE, false)) sp.edit().putBoolean(KEY_CORNER_HINT, true).apply()
    }

    /**
     * Once per install of a build with the hint, before discovery can save a Home Assistant URL (GlassworksRuntime): a
     * panel set up before ([setUpBefore]) knows its way already, so a setup it shows again later (Wi-Fi lost for a
     * while) doesn't arm the hint. A fresh install passes the check unmarked.
     */
    fun checkCornerHint(setUpBefore: Boolean) {
        if (sp.getBoolean(KEY_CORNER_HINT_CHECKED, false)) return
        val e = sp.edit().putBoolean(KEY_CORNER_HINT_CHECKED, true)
        if (setUpBefore) e.remove(KEY_CORNER_HINT).putBoolean(KEY_CORNER_HINT_DONE, true)
        e.apply()
    }

    /** Got it, or the corner gesture opened the settings menu: the hint goes and never shows again on this install. */
    fun cornerHintDone() {
        sp.edit().remove(KEY_CORNER_HINT).putBoolean(KEY_CORNER_HINT_DONE, true).apply()
    }

    /** "Skip" on the setup screen's Add-to-Home-Assistant step. */
    var haSetupSkipped: Boolean
        get() = sp.getBoolean(KEY_HA_SKIPPED, false)
        set(v) = sp.edit().putBoolean(KEY_HA_SKIPPED, v).apply()

    /**
     * Whether the setup screen was up when the app restarted itself (Gecko reads Home Assistant's host only at startup):
     * the new process puts it up again at once, so nothing else shows in between. Written with commit(), as the
     * process exits right after; read once ([takeSetupUpAtRestart]).
     */
    fun markSetupUpAtRestart(up: Boolean) {
        sp.edit().putBoolean(SETUP_UP_AT_RESTART, up).commit()
    }

    /** [markSetupUpAtRestart]'s mark, cleared as it is read: only the first start after the restart has it. */
    fun takeSetupUpAtRestart(): Boolean {
        val up = sp.getBoolean(SETUP_UP_AT_RESTART, false)
        if (sp.contains(SETUP_UP_AT_RESTART)) sp.edit().remove(SETUP_UP_AT_RESTART).commit()
        return up
    }

    /** Setup's Silent updates step was answered: Continue or Not now, or the panel was set up before the step (#422). */
    var silentUpdatesAnswered: Boolean
        get() = sp.getBoolean("setup_silent_updates_answered", false)
        set(v) = sp.edit().putBoolean("setup_silent_updates_answered", v).apply()

    /**
     * Which releases the app updates to (#605): Stable, the default, or Beta, which also takes pre-releases. The update
     * check reads it every time; the Device page's *Update channel* row and the Manage page set it.
     */
    var updateChannel: dev.glassworks.update.UpdateChannel
        get() = dev.glassworks.update.UpdateChannel.of(sp.getString(KEY_UPDATE_CHANNEL, null))
        set(v) { sp.edit().putString(KEY_UPDATE_CHANNEL, v.id).apply() }

    /** The [updateChannel] someone picked on a wall panel's Device page, null when nobody did. */
    val updateChannelPicked: dev.glassworks.update.UpdateChannel?
        get() = if (sp.contains(KEY_UPDATE_CHANNEL)) updateChannel else null

    /** The device's own setup steps had their once-per-install check (GlassworksRuntime.deviceSetupSteps). */
    var deviceStepsMigrated: Boolean
        get() = sp.getBoolean("setup_device_steps_migrated", false)
        set(v) = sp.edit().putBoolean("setup_device_steps_migrated", v).apply()

    /** Lovelace dashboards the "Dashboard" select was last built from (`[{url_path,title}]`). */
    var dashboardsJson: String
        get() = homes.let { h -> if (h != null) h.current?.dashboards else sp.getString("dashboards", "") } ?: ""
        set(v) { homes?.run { changeCurrent { it.copy(dashboards = v) } } ?: sp.edit().putString("dashboards", v).apply() }

    // ---- Home Assistant sign-in (QR + OAuth, see auth/HaAuth.kt). Never log these values.

    /** One atomic read of the stored sign-in: never splits decryption across two Keystore lookups. */
    fun authState(): dev.glassworks.auth.AuthRead {
        homes?.let { h -> return h.current?.let(h::signInState) ?: dev.glassworks.auth.AuthRead.Absent }
        return when (val s = refreshTokenSecret()) {
            SecretPrefs.Secret.Unavailable -> dev.glassworks.auth.AuthRead.Unavailable
            SecretPrefs.Secret.Absent -> dev.glassworks.auth.AuthRead.Absent
            is SecretPrefs.Secret.Value -> {
                val base = authSp.getString("ha_base", null) ?: return dev.glassworks.auth.AuthRead.Absent
                val cid = authSp.getString("client_id", null) ?: return dev.glassworks.auth.AuthRead.Absent
                dev.glassworks.auth.AuthRead.Present(StoredAuth(base, cid, s.text))
            }
        }
    }

    var auth: StoredAuth?
        get() = (authState() as? dev.glassworks.auth.AuthRead.Present)?.auth
        /**
         * Writes the three keys (never `clear()`, which would drop a sealed token the key store can't read
         * now). Throws [SignInNotStored] when it wasn't stored: a sign-in during a key store outage fails
         * where the person sees it (the sign-in page says the panel couldn't store it), not silently.
         */
        set(v) = storeAuth(v, retire = false)

    /**
     * [auth], and with [retire] the home's web pages start over with nothing saved, in the same edit ([WebContexts]). [ending] is
     * the sign-in somebody signs out of, which Home Assistant still has to hear of: kept in that edit too ([endingSignIns]).
     */
    fun storeAuth(v: StoredAuth?, retire: Boolean, ending: StoredAuth? = null, keepEnding: Boolean = false) {
        homes?.let { h ->
            // Signed in with no home there: its Home Assistant is the first one.
            if (v != null && h.current == null && h.add(v.haBase, "") == null) throw SignInNotStored(T("auth.store.cant_store"))
            h.current?.let { h.keepSignIn(it.id, v, retire) }
            return
        }
        // Even a failed commit publishes the edit in memory. Preserve the sealed bytes as stored.
        val before = authSp.raw.all
        // One that ended goes for good, also while the key store can't open it.
        val e = if (v == null && ending == null && signInEnded) authSp.raw.edit() else authSp.edit()
        val reset = if (retire) {
            // A panel can borrow any Pocket home's space, including one at another home's host.
            val lent = homesFile.lent
            WebContexts.Rotation(appContext, authSp.raw, lent?.space.orEmpty(),
                authSp.getString("ha_base", null) ?: haBase, homesFile.all.none { it.id != lent?.id })
        } else null
        reset?.save(e)
        if (v == null) e.remove("refresh_token").remove("ha_base").remove("client_id")
        else e.putString("refresh_token", v.refreshToken).putString("ha_base", v.haBase).putString("client_id", v.clientId)
        if (ending != null) e.putString(KEY_ENDING, EndingSignIn.write(endingSignIns().orEmpty() + EndingSignIn(ending, signInsHome(), keepAsking = keepEnding)))
        if (!e.commit()) {
            val back = authSp.raw.edit()
            for (key in listOf("refresh_token", "ha_base", "client_id", KEY_ENDING)) back.putString(key, before[key] as String?)
            reset?.rollback(back)
            back.commit()
            throw SignInNotStored(if (v == null) T("auth.store.cant_remove") else T("auth.store.cant_store"))
        }
        reset?.saved()
        if (sp.contains(KEY_SIGN_IN_ENDED)) sp.edit().remove(KEY_SIGN_IN_ENDED).commit()
        if (v != null && leftHome != null) sp.edit().putBoolean(NEW_SIGN_IN, true).commit()
        forgetNameInHome()
    }

    /** Whose the stored sign-in is, by the id its Home Assistant announces: the earlier one's while another is at the same address, unless it was made since. */
    @JvmSynthetic internal fun signInsHome(): String? = leftHome?.takeIf { it.here && !sp.getBoolean(NEW_SIGN_IN, false) }?.let { it.id ?: EndingSignIn.NOBODY_KNOWN } ?: haUrlId

    /**
     * The sign-ins somebody signed out of on this wall panel that aren't ended in Home Assistant yet, sealed. Nobody is signed in
     * with them. Null while the key store can't open them.
     */
    internal fun endingSignIns(): List<EndingSignIn>? = when (val s = authSp.secret(KEY_ENDING)) {
        SecretPrefs.Secret.Unavailable -> null
        SecretPrefs.Secret.Absent -> emptyList()
        is SecretPrefs.Secret.Value -> EndingSignIn.read(s.text)
    }

    /** Nothing is left to do about those of [endingSignIns] that [which] names. False when the key store couldn't open or save them. */
    @JvmSynthetic internal fun forgetEnding(which: (StoredAuth) -> Boolean): Boolean {
        val now = endingSignIns() ?: return false
        val left = now.filterNot { which(it.auth) }
        if (left.size >= now.size) return true
        val before = authSp.raw.getString(KEY_ENDING, null)
        val ok = authSp.edit().run { if (left.isEmpty()) remove(KEY_ENDING) else putString(KEY_ENDING, EndingSignIn.write(left)) }.commit()
        if (!ok) {
            authSp.raw.edit().run { if (before == null) remove(KEY_ENDING) else putString(KEY_ENDING, before) }.commit()
        }
        return ok
    }

    /** True when a sign-in is stored, readable or temporarily locked behind Keystore ([FirstRun]). */
    val hasAuth: Boolean get() = authState() !is dev.glassworks.auth.AuthRead.Absent

    /** True while a stored sign-in exists but Android Keystore cannot currently decrypt it. */
    val authUnavailable: Boolean get() = authState() is dev.glassworks.auth.AuthRead.Unavailable

    /** Where the stored sign-in is for, on a panel also while the key store can't open its token; null without one. */
    val signedInAt: String? get() = homes.let { h ->
        if (h != null) auth?.haBase
        else when (val s = authState()) {
            is dev.glassworks.auth.AuthRead.Present -> s.auth.haBase
            dev.glassworks.auth.AuthRead.Unavailable -> authSp.getString("ha_base", null)
            dev.glassworks.auth.AuthRead.Absent -> null
        }
    }

    /**
     * The sign-ins the panel's sign-in page started and Home Assistant hasn't sent back yet ([dev.glassworks.auth.StateStore]),
     * so one survives the app restarting meanwhile. Sealed: each holds its PKCE verifier. Null for none. Throws
     * [SignInNotStored] when it couldn't be written (a key store outage).
     */
    var pendingSignIns: String?
        get() = authSp.getString("pending_signins", null)
        set(v) {
            val e = authSp.edit()
            if (v == null) e.remove("pending_signins") else e.putString("pending_signins", v)
            if (!e.commit()) throw SignInNotStored(T("auth.store.cant_store_pending"))
        }

    /** The refresh token as it reads now, also for the installer's hand-over ([dev.glassworks.device.SecretHandover], #584). */
    fun refreshTokenSecret(): SecretPrefs.Secret = if (signInEnded) SecretPrefs.Secret.Absent else authSp.secret("refresh_token")

    /**
     * The refresh token an installer carried across a reinstall (#584), into the sign-in its data copy holds: the
     * Home Assistant address and client id are plain settings, so they came across, and only the sealed token didn't.
     * Null when there is no such sign-in here (the data didn't come across). See [SecretPrefs.carryOver].
     */
    fun carryOverRefreshToken(token: String): SecretPrefs.CarryOver? {
        if (authSp.getString("ha_base", null) == null || authSp.getString("client_id", null) == null) return null
        return authSp.carryOver("refresh_token", token)
    }

    /**
     * Page zoom as a CSS device-pixel ratio override (Gecko pref `layout.css.devPixelsPerPx`).
     * 0 = automatic (use the display density, 1.5 on the S1 Plus). Never change `wm density`
     * instead: on this panel it breaks GeckoView's surface sizing until reboot.
     */
    // commit(), not apply(), for the three settings the app restarts for (#185): an async write can be
    // lost with the process, as for urlSetting.
    var zoom: Float
        // One saved before it had limits ([ZOOM]) is its nearest end, so a dashboard too large or small to use comes back.
        get() = sp.getFloat(KEY_ZOOM, 0f).let { if (zoomFits(it)) it else if (it > 0f) it.coerceIn(ZOOM) else 0f }
        set(v) { sp.edit().putFloat(KEY_ZOOM, v).commit() }

    /** Extra hosts (comma separated) to treat as secure contexts, besides the dashboard host. */
    var extraSecureHosts: String
        get() = sp.getString(KEY_SECURE_HOSTS, "") ?: ""
        set(v) { sp.edit().putString(KEY_SECURE_HOSTS, v.trim()).commit() }

    /** Gecko remote debugging. Unset, it follows the build type: [debugBuild] is the app's [dev.glassworks.platform.AppBuild.debug]. */
    fun remoteDebugging(debugBuild: Boolean): Boolean = sp.getBoolean(KEY_REMOTE_DEBUG, debugBuild)

    fun setRemoteDebugging(on: Boolean) { sp.edit().putBoolean(KEY_REMOTE_DEBUG, on).commit() }

    // ---- HA page tweaks (applied by the built-in web extension)

    var hideHeader: Boolean
        get() = sp.getBoolean("hide_header", true)
        set(v) = sp.edit().putBoolean("hide_header", v).apply()

    /**
     * The overlays' theme (#691): a [dev.glassworks.theme.Themes] pick id, [dev.glassworks.theme.Themes.HA_PICK]
     * when none is saved. An id this build doesn't know reads as [dev.glassworks.theme.Themes.DEFAULT]. A factory
     * reset clears it, as the other settings.
     */
    var overlayTheme: String
        get() = savedOverlayPick().id
        set(v) {
            val old = savedOverlayPick()
            val pick = dev.glassworks.theme.Themes.pick(v, customTheme, overlayHaTheme)
            sp.edit().apply {
                putString("overlay_theme", pick.id)
                // Home Assistant's theme has no variant to save: the last one chosen is kept for the theme after it.
                if (pick.theme.id == dev.glassworks.theme.Themes.HA && old.theme.id != dev.glassworks.theme.Themes.HA) putBoolean("overlay_dark", old.dark)
            }.apply()
        }

    /** Whether light or dark was chosen last, whatever [overlayPick] shows while Home Assistant decides. */
    val overlayDark: Boolean
        get() {
            val raw = sp.getString("overlay_theme", null)
            val saved = savedOverlayPick()
            return if (raw != null && saved.theme.id == dev.glassworks.theme.Themes.HA) sp.getBoolean("overlay_dark", saved.dark) else saved.dark
        }

    private fun savedOverlayPick(): dev.glassworks.theme.Themes.Pick =
        dev.glassworks.theme.Themes.pick(sp.getString("overlay_theme", null) ?: dev.glassworks.theme.Themes.HA_PICK, customTheme, overlayHaTheme)

    /**
     * The custom theme's palettes (#691's "Custom themes"), or null while none are saved: then `custom/…` reads as the
     * default. Stored as [dev.glassworks.theme.Themes.encode]'s text; a factory reset clears it.
     */
    var customTheme: dev.glassworks.theme.Themes.Theme?
        get() = dev.glassworks.theme.Themes.decode(sp.getString("overlay_custom", null))
        set(v) = sp.edit().apply { if (v == null) remove("overlay_custom") else putString("overlay_custom", dev.glassworks.theme.Themes.encode(v)) }.apply()

    /**
     * What the overlays draw with now: the saved pick, the custom theme's palettes for `custom/…`. While
     * [followHaDark] is on and Home Assistant has said which it is ([haDark]), the picked theme in HA's variant.
     */
    val overlayPick: dev.glassworks.theme.Themes.Pick
        get() {
            val saved = savedOverlayPick()
            // Home Assistant's own theme is already in HA's variant.
            if (saved.theme.id == dev.glassworks.theme.Themes.HA) return saved
            val dark = haDark?.takeIf { followHaDark } ?: return saved
            return dev.glassworks.theme.Themes.Pick(saved.theme, dark)
        }

    /**
     * The theme for Glassworks' own screens (offline, settings, Manage): the one picked, or Glassworks' sky and violet
     * while that's Home Assistant's. Its colors are for what shows over its dashboard, so picking it again after
     * another theme looks as it did before anyone picked, and a backup or an Undo needn't tell the two apart.
     */
    val ownTheme: dev.glassworks.theme.Themes.Theme
        get() {
            val picked = savedOverlayPick().theme
            return if (picked.id == dev.glassworks.theme.Themes.HA) dev.glassworks.theme.Themes.GLASSWORKS else picked
        }

    /**
     * The overlays' theme takes Home Assistant's light or dark (#691's "Follow Home Assistant's dark mode"): the picked
     * theme stays, its variant follows HA's dark mode. Off by default.
     */
    var followHaDark: Boolean
        get() = sp.getBoolean(KEY_FOLLOW_HA_DARK, false)
        set(v) = sp.edit().putBoolean(KEY_FOLLOW_HA_DARK, v).apply()

    /**
     * Home Assistant's theme (#691): the colors its dashboard shows now (primary, accent, background), as the kiosk
     * extension last read them, or null while it hasn't. Stored raw; [overlayHaTheme] derives the display palette.
     */
    var haColors: dev.glassworks.theme.Themes.Palette?
        get() = dev.glassworks.theme.Themes.decodePalette(homes.let { h -> if (h != null) h.current?.colors else sp.getString(KEY_HA_COLORS, null) })
        set(v) = homes?.run { changeCurrent { it.copy(colors = v?.let(dev.glassworks.theme.Themes::encode)) }; Unit } ?: sp.edit().apply { if (v == null) remove(KEY_HA_COLORS) else putString(KEY_HA_COLORS, dev.glassworks.theme.Themes.encode(v)) }.apply()

    /**
     * Whether the accent in [haColors] was explicitly chosen in Home Assistant (profile or active custom theme), or
     * null when saved by an older build that did not record it.
     */
    var haAccentChosen: Boolean?
        get() = homes.let { h -> if (h != null) h.current?.accentChosen else flagOf(sp.getString(KEY_HA_ACCENT_CHOSEN, null)) }
        set(v) = homes?.run { changeCurrent { it.copy(accentChosen = v) }; Unit }
            ?: sp.edit().apply { if (v == null) remove(KEY_HA_ACCENT_CHOSEN) else putString(KEY_HA_ACCENT_CHOSEN, flagText(v)) }.apply()

    /**
     * Saves [colors] and [accentChosen] atomically so theme listeners never observe new colors paired with a stale
     * accent-chosen flag.
     */
    fun setHaColors(colors: dev.glassworks.theme.Themes.Palette?, accentChosen: Boolean?) {
        val h = homes
        if (h != null) {
            h.changeCurrent { it.copy(colors = colors?.let(dev.glassworks.theme.Themes::encode), accentChosen = accentChosen) }
            return
        }
        sp.edit().apply {
            if (colors == null) remove(KEY_HA_COLORS) else putString(KEY_HA_COLORS, dev.glassworks.theme.Themes.encode(colors))
            if (accentChosen == null) remove(KEY_HA_ACCENT_CHOSEN) else putString(KEY_HA_ACCENT_CHOSEN, flagText(accentChosen))
        }.apply()
    }

    /** Home Assistant's theme for overlays: derived once from [haColors] and [haAccentChosen], or neutral gray until known. */
    val overlayHaTheme: dev.glassworks.theme.Themes.Theme
        get() = haColors?.let { dev.glassworks.theme.Themes.ha(dev.glassworks.theme.Themes.haPalette(it, haAccentChosen)) }
            ?: dev.glassworks.theme.Themes.haNeutral(haDark != false)

    /**
     * Whether Home Assistant's frontend is in dark mode, as the dashboard last said (`hass.themes.darkMode`, read by the
     * kiosk extension), or null while it hasn't said. Kept so the overlays have it from the start.
     */
    var haDark: Boolean?
        get() = homes.let { h -> if (h != null) h.current?.dark else darkOf(sp.getString(KEY_HA_DARK, null)) }
        set(v) = homes?.run { changeCurrent { it.copy(dark = v) }; Unit } ?: sp.edit().apply { if (v == null) remove(KEY_HA_DARK) else putString(KEY_HA_DARK, darkText(v)) }.apply()

    var hideSidebar: Boolean
        get() = sp.getBoolean("hide_sidebar", true)
        set(v) = sp.edit().putBoolean("hide_sidebar", v).apply()

    // ---- screen policy (see dev.glassworks.screen.ScreenPolicy)

    /**
     * "presence" = on while someone is near / recently touched, off after idle; "dim" = the same, but down to
     * [dimBrightness] rather than off (#5399); "always" = never off. "always" until someone picks (#522): a frame with
     * nothing that senses presence would otherwise just turn off when idle.
     */
    override var screenMode: String
        get() = sp.getString("screen_mode", "always") ?: "always"
        set(v) = sp.edit().putString("screen_mode", v).apply()

    var screensaver: String
        get() = sp.getString(SCREENSAVER, "").orEmpty()
        set(v) = sp.edit().putString(SCREENSAVER, v).apply()

    /** Shorter than [idleOffSec]'s default, or the screen would turn off before the screensaver starts (#2929). */
    var screensaverSec: Int
        get() = sp.getInt(SCREENSAVER_SEC, 60)
        set(v) = sp.edit().putInt(SCREENSAVER_SEC, v).apply()

    /** Only with a screensaver picked: without one there's nothing to keep. */
    override var approachKeepsSaver: Boolean
        get() = sp.getBoolean("screensaver_stays_on_approach", false) && screensaver.isNotEmpty()
        set(v) = sp.edit().putBoolean("screensaver_stays_on_approach", v).apply()

    /** What was picked for [approachKeepsSaver], also while no screensaver is. */
    val approachPicked: Boolean get() = sp.getBoolean("screensaver_stays_on_approach", false)

    /** The dashboard whose view shows over the screensaver ([dev.glassworks.screen.SaverView]): its `url_path`, or empty for none. */
    var saverDashboard: String
        get() = sp.getString("screensaver_dashboard", "").orEmpty()
        set(v) = sp.edit().putString("screensaver_dashboard", v).apply()

    /** That dashboard's view: its path or number, or empty for the first. */
    var saverView: String
        get() = sp.getString("screensaver_view", "").orEmpty()
        set(v) = sp.edit().putString("screensaver_view", v).apply()

    var saverViewAt: dev.glassworks.screen.SaverView.At
        get() = dev.glassworks.screen.SaverView.At.of(sp.getString("screensaver_view_at", null))
        set(v) = sp.edit().putString("screensaver_view_at", v.id).apply()

    var saverViewWidth: dev.glassworks.screen.SaverView.Width
        get() = dev.glassworks.screen.SaverView.Width.of(sp.getString("screensaver_view_width", null))
        set(v) = sp.edit().putString("screensaver_view_width", v.id).apply()

    /** No card backgrounds over the photo. */
    var saverViewClear: Boolean
        get() = sp.getBoolean("screensaver_view_clear", true)
        set(v) = sp.edit().putBoolean("screensaver_view_clear", v).apply()

    override var idleOffSec: Int
        get() = sp.getInt("idle_off_sec", 120)
        set(v) = sp.edit().putInt("idle_off_sec", v).apply()

    override var dimBrightness: Float
        get() = sp.getFloat("dim_brightness", 0.05f)
        set(v) = sp.edit().putFloat("dim_brightness", v).apply()

    // Kept only while it's true: a panel whose screen nobody turned off has no key for it.
    override var screenOffByRequest: Boolean
        get() = sp.getBoolean("screen_off_by_request", false)
        set(v) {
            if (v == screenOffByRequest) return
            if (v) sp.edit().putBoolean("screen_off_by_request", true).apply() else sp.edit().remove("screen_off_by_request").apply()
        }

    var returnToDashboardOnIdle: Boolean
        get() = sp.getBoolean("return_to_dashboard_on_idle", true)
        set(v) = sp.edit().putBoolean("return_to_dashboard_on_idle", v).apply()

    override var wakeOnApproach: Boolean
        get() = sp.getBoolean("wake_on_approach", true)
        set(v) = sp.edit().putBoolean("wake_on_approach", v).apply()

    /** Presence range in metres for the VI5300 (0 = leave the firmware setting alone). */
    override var presenceRangeM: Float
        get() = sp.getFloat("presence_range_m", 0f)
        set(v) = sp.edit().putFloat("presence_range_m", v).apply()

    override var autoBrightness: Boolean
        get() = sp.getBoolean("auto_brightness", true)
        set(v) = sp.edit().putBoolean("auto_brightness", v).apply()

    override var minBrightness: Float
        get() = sp.getFloat("min_brightness", 0.10f)
        set(v) = sp.edit().putFloat("min_brightness", v).apply()

    override var maxBrightness: Float
        get() = sp.getFloat("max_brightness", 1.0f)
        set(v) = sp.edit().putFloat("max_brightness", v).apply()

    /** Fixed brightness (0..1) used while auto brightness is off; -1 = system default. */
    override var manualBrightness: Float
        get() = sp.getFloat(MANUAL_BRIGHTNESS, -1f)
        set(v) = sp.edit().putFloat(MANUAL_BRIGHTNESS, v).apply()

    /** Keep the Mirror's old visible level on upgrade. Later choices below 10% are intentional. */
    internal fun migrateManualBrightness() {
        if (sp.getBoolean(MANUAL_BRIGHTNESS_MIGRATED, false)) return
        val level = manualBrightness
        val edit = sp.edit().putBoolean(MANUAL_BRIGHTNESS_MIGRATED, true)
        if (level > 0f && level < ScreenPolicy.VISIBLE_FLOOR) edit.putFloat(MANUAL_BRIGHTNESS, ScreenPolicy.VISIBLE_FLOOR)
        edit.apply()
    }

    /**
     * Screen orientation override: [dev.glassworks.screen.ScreenRotation.DEFAULT] follows the frame's own
     * ([dev.glassworks.frame.Frame.orientation]); any other value locks the activity to that orientation.
     */
    var screenRotation: dev.glassworks.screen.ScreenRotation
        get() = dev.glassworks.screen.ScreenRotation.of(sp.getString(KEY_SCREEN_ROTATION, null))
        set(v) {
            sp.edit().putString(KEY_SCREEN_ROTATION, v.id).apply()
            dev.glassworks.screen.ScreenRotation.writeForBoot(appContext, v)
        }

    // ---- ESPHome native API (see docs/esphome.md)

    /**
     * Noise encryption for the API. True once a key is set (by Home Assistant's provisioning or
     * `--es api_key`); false = no key yet: plaintext + zero-PSK Noise, key provisionable.
     */
    var apiEncryption: Boolean
        get() = sp.getBoolean("api_encryption", false)
        set(v) = sp.edit().putBoolean("api_encryption", v).apply()

    /** 32-byte Noise PSK, base64. */
    /** Setting it throws IllegalStateException when it wasn't stored (the key store is down). */
    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) { if (!sp.edit().putString("api_key", v.trim()).commit()) throw IllegalStateException("The API key can't be stored right now") }

    /** The active Noise key: [apiKey] while [apiEncryption] is on, else null (unprovisioned). */
    fun effectiveApiKey(): ByteArray? = if (apiEncryption) decodeApiKey(apiKey) else null

    /** Persists the key HA provisions over the API (synchronously, like ESPHome's pref sync). */
    val noiseKeyStore: ReadableNoiseKeyStore = object : ReadableNoiseKeyStore {
        override fun load(): ByteArray? = effectiveApiKey()
        // Both writes in one edit: when the key isn't stored (the key store is down), neither is
        // api_encryption, and save() says false, so Home Assistant hears the key wasn't set.
        override fun save(key: ByteArray?): Boolean =
            if (key == null) sp.edit().remove("api_key").putBoolean("api_encryption", false).also {
                // Home Assistant takes its key back as someone removes the panel there. An old Skip was about another time.
                if (haSeen) it.putBoolean(KEY_HA_REMOVED, true).remove(KEY_HA_SKIPPED)
            }.commit()
            else sp.edit().putString("api_key", Base64.encodeToString(key, Base64.NO_WRAP))
                .putBoolean("api_encryption", true).commit()
        override fun read(): StoredKey = if (!apiEncryption) StoredKey.Absent else when (val r = sp.secret("api_key")) {
            is SecretPrefs.Secret.Value -> decodeApiKey(r.text)?.let { StoredKey.Present(it) } ?: StoredKey.Absent
            SecretPrefs.Secret.Absent -> StoredKey.Absent
            SecretPrefs.Secret.Unavailable -> StoredKey.Unreadable
        }
    }

    /**
     * The API key an installer hands over ([dev.glassworks.device.SecretHandover]): into an empty store (a reflash,
     * #574), or over one sealed with a key this app no longer has (a reinstall that kept the data, #584). Never over a
     * key in use. See [SecretPrefs.carryOver].
     */
    fun carryOverApiKey(key: ByteArray): SecretPrefs.CarryOver = when {
        // Encryption off: whatever api_key holds (an `api_key` extra without `api_encryption`) isn't a key in use.
        !apiEncryption -> if (noiseKeyStore.save(key)) SecretPrefs.CarryOver.STORED else SecretPrefs.CarryOver.NOT_STORED
        else -> sp.carryOver("api_key", Base64.encodeToString(key, Base64.NO_WRAP)) { it.putBoolean("api_encryption", true) }
    }

    /** Stable MAC reported to Home Assistant (its config entry is keyed by it). */
    var deviceMac: String
        get() = sp.getString("device_mac", "") ?: ""
        set(v) = sp.edit().putString("device_mac", v).apply()

    /** The master volume, 0 to 1 ([dev.glassworks.audio.MasterVolume]); -1 until it first reads Android's media volume. */
    var masterLevel: Float
        get() = sp.getFloat("master_level", -1f)
        set(v) = sp.edit().putFloat("master_level", v).apply()

    /** The master volume is muted: Home Assistant's *Speaker* mute and the Sound page's switch. */
    var speakerMuted: Boolean
        get() = sp.getBoolean("speaker_muted", false)
        set(v) = sp.edit().putBoolean("speaker_muted", v).apply()

    /** A critical alert has the media volume at full. Written at once, so a start after a crash mid-alert puts the level back. */
    var volumeRaised: Boolean
        get() = sp.getBoolean("volume_raised", false)
        set(v) { sp.edit().putBoolean("volume_raised", v).commit() }

    /**
     * The speaker volume builds before the master volume kept for voice and announcements alone (0 to 1), or null
     * when there is none; reading it removes it ([dev.glassworks.audio.MasterVolume.start]).
     */
    fun takeOldSpeakerVolume(): Float? {
        if (!sp.contains("speaker_volume")) return null
        val v = sp.getFloat("speaker_volume", 1.0f)
        sp.edit().remove("speaker_volume").apply()
        return v
    }

    // ---- Improv Wi-Fi via BLE (see improv/ImprovController)

    /** Start Improv provisioning automatically when there's no network 30 s after boot. */
    var improvAuto: Boolean
        get() = sp.getBoolean("improv_auto", true)
        set(v) = sp.edit().putBoolean("improv_auto", v).apply()

    /**
     * Also accept an approach (the screen's presence going far to near: the S1's VI5300, or the camera's presence on a
     * device without a sensor) as the Improv authorization. Read [improvProximityAuthChosen]: unset, the frame decides.
     */
    var improvProximityAuth: Boolean
        get() = sp.getBoolean("improv_proximity_auth", false)
        set(v) = sp.edit().putBoolean("improv_proximity_auth", v).apply()

    /** [improvProximityAuth] once it was set (`--ez improv_proximity_auth`), else null (on without touch, ImprovSelfAuth). */
    val improvProximityAuthChosen: Boolean?
        get() = if (sp.contains("improv_proximity_auth")) improvProximityAuth else null

    /**
     * What the web engine starts with that the dashboard address can change: the secure-context hosts, and the
     * dashboard's origin (the legacy engine holds every page to it, #198). When this isn't what the engine has, it has to
     * take it on ([dev.glassworks.engine.Engine.readdress]), or the process must restart.
     */
    fun engineStart(): List<String> = engineStart(secureHosts(), url)

    /**
     * [secureHosts] for the web engine: in Pocket every home's host, and the
     * one the app reaches it at ([Homes.reach], #449), so opening another home changes nothing. Which page is trusted with
     * the microphone stays with [secureHosts].
     */
    fun engineHosts(): List<String> = homes?.let { h ->
        val known = h.all.flatMap { home ->
            listOfNotNull(home.host, h.reach(home)?.let(Uri::parse)?.host)
        }
        // Gecko grants this exception to an entire host. A saved suggestion needs none, nor does HTTPS.
        // Only include an alternate for the HTTP page we're opening, while this network still allows it.
        val current = h.current
        val page = url
        val origin = OAuth.origin(page)
        val includePage = current == null || origin == null || current.alternatives.none { it.url == origin } ||
            origin.startsWith("http://") && HomeReach.allowed(appContext, h, current, origin)
        (secureHosts(page.takeIf { includePage }) + known.filter { it.isNotEmpty() }).distinct()
    } ?: secureHosts()

    /** Hosts that Gecko should treat as a secure context, so getUserMedia/AudioWorklet work over http. */
    fun secureHosts(): List<String> = secureHosts(url)

    private fun secureHosts(page: String?): List<String> {
        val hosts = mutableListOf<String>()
        page?.let(Uri::parse)?.host?.let { hosts += it }
        hosts += dev.glassworks.settings.TrustedHosts.saved(extraSecureHosts)
        return hosts.distinct()
    }

    /**
     * The settings part of a factory reset (#33, decided 2026-11-17): removes every setting in `kiosk.xml`, the core's
     * and the panes', except what [keptByReset] keeps. A secret that can't be opened now goes too. False when the file
     * couldn't be written, and then nothing changed. The homes Pocket knew go first, when there are any.
     */
    fun resetSettings(): Boolean = resetSettings(asPanel().run { leftHome ?: haBase?.let { LeftHome(it, dev.glassworks.discovery.HomeHost.of(it), haUrlId.takeIf { _ -> dev.glassworks.auth.FrontendUrls.sameOrigin(haUrl, it) }) } })

    /** As above, with who has the panel as discovery knows it ([dev.glassworks.discovery.HomeMoves.holder]). */
    fun resetSettings(holder: LeftHome?): Boolean {
        if (homesFile.started && !homesFile.clear()) return false
        val keys = sp.all.keys + SecretFiles.SECRETS.getValue("kiosk")
        val e = sp.edit()
        // The key stays, so whoever has it is remembered with it: the next Home Assistant may be another one.
        val keeps = holder?.takeIf { apiEncryption }
        for (k in keys) if (!keptByReset(k)) e.remove(k)
        keeps?.let { leave(it.copy(here = false), e) }
        return e.commit().also { ok ->
            if (ok) dev.glassworks.screen.ScreenRotation.writeForBoot(appContext, dev.glassworks.screen.ScreenRotation.DEFAULT)
        }
    }

    companion object {
        private const val MANUAL_BRIGHTNESS = "manual_brightness"
        private const val MANUAL_BRIGHTNESS_MIGRATED = "manual_brightness_migrated"
        internal const val SCREENSAVER = "screensaver"
        internal const val SCREENSAVER_SEC = "screensaver_sec"
        private const val SETUP_UP_AT_RESTART = "setup_up_at_restart"
        const val AUTO = "auto"

        /** Settings that only a person changes, in the panel's menu or on Manage ([usedAsPanel]). */
        private val BY_HAND = listOf("screen_mode", "idle_off_sec", "wake_on_approach", SCREENSAVER, "hide_header", "hide_sidebar", "return_to_dashboard_on_idle",
            "overlay_theme", KEY_SCREEN_ROTATION, KEY_ZOOM, KEY_VITRO_ENABLED)

        /** What [zoom] can be besides 0, automatic. Home Assistant's number ends there too. */
        val ZOOM = 0.5f..3f
        fun zoomFits(zoom: Float) = zoom == 0f || zoom in ZOOM

        /**
         * What Home Assistant's number means between 0 and [ZOOM], which it can't leave out: the nearer of the two, whatever
         * the zoom is now, so the same number always does the same. Null: it's none at all.
         */
        fun zoomFrom(sent: Float): Float? = when {
            zoomFits(sent) -> sent
            sent > 0f && sent < ZOOM.start -> if (sent < ZOOM.start / 2) 0f else ZOOM.start
            else -> null
        }

        /**
         * What a factory reset keeps in `kiosk.xml` ([resetSettings]): the panel's identity in Home Assistant (its ESPHome
         * encryption key and MAC), so Home Assistant keeps the panel and its entities; the radio pane's settings, because
         * a reset mustn't take down the Zigbee or Thread network devices depend on (turning the radio off is its own
         * step, on the Radio page); and the once-per-install checks, so setup asks every step again as on a new install.
         */
        const val KEY_FOLLOW_HA_DARK = "overlay_follow_ha_dark"
        internal const val KEY_NAME_IN_HOME = "name_in_home"
        private const val KEY_NAME_HOME = "name_in_home_base"
        const val KEY_HA_DARK = "overlay_ha_dark"
        const val KEY_HA_COLORS = "overlay_ha_colors"
        const val KEY_HA_ACCENT_CHOSEN = "overlay_ha_accent_chosen"

        /** The settings the overlays' theme reads ([overlayPick]): a change to one of them, and they take the theme again. */
        val THEME_KEYS = setOf("overlay_theme", "overlay_custom", KEY_FOLLOW_HA_DARK, KEY_HA_DARK, KEY_HA_COLORS, KEY_HA_ACCENT_CHOSEN)

        val RESET_KEEPS = setOf("api_key", "api_encryption", "device_mac", "place_ended", "place_ended_here", "place_followed", "sign_in_ended", "setup_device_steps_migrated", MANUAL_BRIGHTNESS_MIGRATED)
        private val RESET_KEEPS_PREFIXES = listOf("radio_", "setup_radio_")

        /** Whether a factory reset keeps the `kiosk.xml` setting [key] ([RESET_KEEPS]). */
        fun keptByReset(key: String): Boolean = key in RESET_KEEPS || RESET_KEEPS_PREFIXES.any { key.startsWith(it) }

        /** [engineStart] for [secureHosts] and a dashboard [url]: also what an engine [started][dev.glassworks.engine.Engine.started] with. */
        fun engineStart(secureHosts: List<String>, url: String?): List<String> =
            secureHosts + listOfNotNull(url?.let { OAuth.origin(it) ?: OAuth.authority(it) })

        /** Decodes a base64 API key; null unless it is exactly 32 bytes. */
        fun decodeApiKey(b64: String): ByteArray? = try {
            Base64.decode(b64.trim(), Base64.DEFAULT).takeIf { it.size == 32 }
        } catch (e: IllegalArgumentException) {
            null
        }

        internal fun darkText(dark: Boolean) = if (dark) "dark" else "light"
        internal fun darkOf(text: String?): Boolean? = when (text) { "dark" -> true; "light" -> false; else -> null }
        internal fun flagText(value: Boolean) = if (value) "true" else "false"
        internal fun flagOf(text: String?): Boolean? = when (text) { "true" -> true; "false" -> false; else -> null }

        const val KEY_URL = "url"
        private const val KEY_POCKET = "pocket"
        const val KEY_VITRO_ENABLED = "vitro_enabled"
        private const val KEY_CARD_SCRIPTS = "vitro_card_scripts"
        internal const val KEY_POCKET_VITRO_ENABLED = "pocket_vitro_enabled"
        private const val KEY_POCKET_TIP_SHOWN = "pocket_tip_shown"
        private const val KEY_VITRO_STRIKES = "vitro_crash_strikes"
        private const val KEY_VITRO_LATE_STRIKES = "vitro_late_strikes"
        private const val KEY_VITRO_OFF_REASON = "vitro_off_reason"
        private const val KEY_VITRO_OFF_AT = "vitro_off_at"
        private const val KEY_VITRO_OFF_LATE = "vitro_off_late"
        private const val KEY_VITRO_OFF_NOTICE = "vitro_off_notice"
        private const val KEY_VITRO_START = "vitro_start"
        private const val KEY_VITRO_STARTS = "vitro_starts"
        const val KEY_UPDATE_CHANNEL = "update_channel"
        const val KEY_SCREEN_ROTATION = "screen_rotation"
        private const val KEY_ENDING = "ending_signins"
        const val KEY_HA_SEEN = "ha_seen"
        const val KEY_LEFT_HOME = "left_home"
        private const val KEY_PICKED = "dashboard_picked"
        const val KEY_PLACE_ENDED = "place_ended"
        private const val KEY_PLACES = "places_ended"
        private const val KEY_SIGN_IN_ENDED = "sign_in_ended"
        private const val KEY_LENT_ENDED = "lent_sign_in_ended"
        private const val NEW_SIGN_IN = "left_home_new_sign_in"

        /** Tells [text] from another, and nothing else about it. */
        internal fun markOf(text: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

        private val LEFT_HOME = listOf(KEY_LEFT_HOME, "left_home_name", "left_home_id", "left_home_waits", "left_home_here", NEW_SIGN_IN)
        /** When an address was last followed without knowing whose it is, in this process. */
        @Volatile private var leftSince = 0L
        /** When the panel's address last left the Home Assistant that had it, in this process; 0 before. On the clock since the device started. */
        @Volatile var movedAt = 0L
            private set
        const val PROOF_MS = 10 * 60_000L
        internal const val KEY_HA_REMOVED = "ha_removed"
        private const val KEY_HA_SKIPPED = "setup_ha_skipped"
        const val KEY_WIFI_SEEN = "wifi_seen"
        const val KEY_CLOCK_SEEN_AT = "clock_seen_at"
        private const val KEY_CORNER_HINT = "corner_hint_armed"
        private const val KEY_CORNER_HINT_DONE = "corner_hint_done"
        private const val KEY_CORNER_HINT_CHECKED = "corner_hint_checked"
        private const val KEY_ZOOM = "zoom"
        private const val KEY_SECURE_HOSTS = "secure_hosts"
        private const val KEY_REMOTE_DEBUG = "remote_debug"
    }
}

/** The HA sign-in couldn't be written: the key store can't seal it, or can't let the old one go, now. */
class SignInNotStored(message: String) : IllegalStateException(message)
