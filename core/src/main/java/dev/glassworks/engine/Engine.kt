/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Activity
import android.content.Context
import android.view.View
import org.json.JSONObject

/**
 * The web engine that shows the dashboard. One per process: it reads its [EngineSettings] once, at
 * the first [open], so the process must restart to change them, but for the dashboard's address ([readdress]).
 *
 * It is a kiosk engine, with no prompts. A page the app trusts ([PageHost.trusts]: Home Assistant and the
 * secure-context hosts) gets every permission it asks for and the microphone and the camera for
 * `getUserMedia`. Any other page gets none of them, and the engine logs the refusal (#847). Only Android's
 * own runtime permissions go to the app ([PageHost.onAndroidPermissions]), because only an activity can ask
 * for them.
 */
interface Engine {
    /** What the engine started with, and the address it took on since ([readdress]); null before the first [open]. */
    val started: EngineSettings?

    /**
     * Opens an empty page in [activity]. The caller adds [Page.view] to its layout and loads a URL.
     * The view shows [background] until the page first paints. [host] hears from the page.
     */
    fun open(activity: Activity, host: PageHost, background: Int): Page

    /** Whether [processName], one of this app's processes, is one the engine renders web content in. */
    fun isContentProcess(processName: String): Boolean

    /** The engine and its version in words, for the Manage page ("GeckoView 159.0"). */
    val name: String get() = ""

    /**
     * True for the legacy engine (#198): a frozen GeckoView that loads only the dashboard's origin. The Manage page
     * shows a Legacy chip that says so, and the app never turns on remote debugging for it (#29).
     */
    val lockedDown: Boolean get() = false

    /**
     * True when the engine draws cards outside Home Assistant's origin that start from the copy of HA's `localStorage`
     * the app keeps (Vitro's web islands, [dev.glassworks.web.HaPageStorage]). Only then does the helper extension read
     * the page's storage and the app keep it: with any other engine, nothing is copied.
     */
    val keepsPageStorage: Boolean get() = false

    /**
     * How the engine draws the dashboard now, for Settings → Labs ([Drawing]). Null for an engine that shows the whole
     * dashboard in a browser, as GeckoView does, and so whenever Vitro is off. Cheap, and safe on any thread.
     */
    fun drawing(): Drawing? = null

    /**
     * Hears the HA user's profile language (`frontend/subscribe_user_data`, key `language`) through the engine's own
     * connection to Home Assistant, live, so the panel's own words follow the dashboard's (docs/i18n.md). [changed]
     * gets HA's tag ("de", "pt-BR"), on any thread: at once if the profile has said, then at each change. Closing what
     * it returns stops it; a new call replaces the last one, so an engine holds one at most. Null, and nothing heard,
     * for an engine with no connection of its own: in GeckoView the page holds HA's connection, so the core asks HA
     * itself (dev.glassworks.i18n.PanelLanguage), as it does in any engine at start and at sign-in.
     */
    fun watchLanguage(changed: (String) -> Unit): AutoCloseable? = null

    /**
     * The app is about to kill its own process to restart it (MainActivity.restartProcess). [done] runs on the main
     * thread once nothing the engine is saving would be lost with the process: at once for most engines. GeckoView
     * saves some of its profile a moment after a change, and a kill before then leaves it broken for good (#1890).
     */
    fun beforeRestart(done: () -> Unit) = done()

    /**
     * The dashboard moved, and the app's settings have its new address: the engine takes on what they say now of
     * [EngineSettings.secureHosts] and [EngineSettings.dashboard], without a restart. [done] runs on the main thread: true
     * once a page loaded from then on is what it would be after one, false where only a restart can do it, as in most
     * engines, or where it failed. A call before the last one's answer takes its place, and only its [done] runs.
     */
    fun readdress(context: Context, done: (Boolean) -> Unit) = done(false)

    /**
     * An address was asked for ([readdress]) and the engine hasn't confirmed it, or couldn't. [started] may not be what it
     * goes by then, so also a dashboard back at the address [started] has needs a [readdress].
     */
    val addressOpen: Boolean get() = false
}

/** What an engine starts with. */
data class EngineSettings(
    /** Hosts treated as secure contexts, so a plain-http page there can use the microphone. */
    val secureHosts: List<String>,
    /** CSS pixels per screen pixel. 0 keeps the engine's own. */
    val zoom: Float,
    /** Lets a desktop browser debug the page. */
    val remoteDebugging: Boolean,
    /**
     * The dashboard URL the app is set to, or null while there is none (Home Assistant not found yet). An engine
     * that holds pages to one origin (the legacy engine, #198) takes this URL's origin, once: like the rest of these
     * settings it can't change in this process, so a new dashboard address needs a process restart.
     */
    val dashboard: String? = null,
    /**
     * The app's own loopback server (`http://127.0.0.1:<port>`, Vitro's island server), or null. An engine that holds
     * pages to the dashboard's origin also lets pages of exactly this origin load, each page held to its own origin:
     * Home Assistant's pages fetch only from Home Assistant, the server's only from the server. Set once, like
     * [dashboard].
     */
    val localOrigin: String? = null,
    /** The log leaves out [secureHosts]: someone's phone, not a panel (dev.glassworks.pocket.PocketMode.keepsQuiet). */
    val quiet: Boolean = false,
    /** Vitro runs the JavaScript in cards itself, where the app has the engine for it (KioskPrefs.cardScripts). */
    val cardScripts: Boolean = false,
) {
    /** [zoom] as Android's `densityDpi`, 0 for the screen's own: every engine draws at this one, so their pages match. */
    val densityDpi: Int get() = if (zoom > 0f) Math.round(zoom * 160f) else 0
}

/** A page in one activity. Call it on the main thread. */
interface Page {
    val view: View

    /** A parked page can show its document again without loading only while its session still belongs here. */
    val canReuseDocument: Boolean get() = true

    fun load(url: String)

    /**
     * Loads [url], the dashboard the panel is set to, as the Home key asks: a new start, the pages before it no steps
     * back. An engine whose Back goes through its own history (Vitro's) starts that over; GeckoView loads it as [load].
     */
    fun loadHome(url: String) = load(url)

    /**
     * Loads [url] in place of a link that failed: that link is no step back, or Back would only fail at it again. An
     * engine whose Back goes through its own history (Vitro's) leaves it out; GeckoView's has no failed page, and loads
     * it as [load].
     */
    fun loadInstead(url: String) = load(url)

    /**
     * Where [url], the dashboard the panel is set to, starts by now: the address on screen if that's it, else the one it
     * leads to. Home Assistant's `/` opens the user's default dashboard, which can change while a page is open. Null when
     * the engine doesn't know: then it's the page that opened.
     */
    fun startOf(url: String): String? = null

    fun reload()

    /** Goes back one page, if the page has history, or out of a Lovelace subview (Vitro, as HA's back arrow). */
    fun goBack()

    /**
     * True when [goBack] has somewhere to go: a page of the page's own history, or, on a Lovelace subview Vitro draws,
     * the way out HA's back arrow takes even with no history (#1001). False when the engine can't tell: a page that
     * wraps this one (Vitro's fallback) then takes Back for itself.
     */
    val canGoBack: Boolean get() = false

    /**
     * Replaces the page with a new, empty one in the same view, with no history: after [PageHost.onContentGone], or
     * when a page that wraps this one starts it over.
     */
    fun restart()

    /** The panel signed out of Home Assistant: drop the live session, views, overlays and back history at once. */
    fun onSignedOut() {}

    /** The panel's sign-in changed (e.g. replaced via Manage): if this page holds an older sign-in, drop it at once. */
    fun onSignInChanged() {}

    /** Sends [message] to every connected [PagePort]. A port that fails is skipped. */
    fun post(message: JSONObject)

    /**
     * A still picture of what the page shows now, at the view's size, or null when the engine can't
     * take one. [done] runs on the main thread. A notification's half-screen view (#230) shows the
     * dashboard behind it this way, with one page and no second engine.
     */
    fun capture(done: (android.graphics.Bitmap?) -> Unit) = done(null)

    /**
     * Whether what the page shows stays on screen by itself from [PageHost.onPageStart] until the new page is ready,
     * as Vitro's native dashboard does. False (the default) for a browser, whose next document paints its own first
     * screen before it's ready: over a page already shown, the core then holds a [capture] of the old page on screen
     * until the new one says it's ready. Read at each page start, so it may change with what is in front.
     */
    val keepsPageThroughLoad: Boolean get() = false

    /**
     * Whether what the page shows now says itself that something is loading (Vitro's "Opening Energy"): the core keeps
     * its own loading bar off until it no longer does. Read as the bar would show, so it may change at any time.
     */
    val showsLoading: Boolean get() = false

    /**
     * The address of the Home Assistant that answers on the page's live connection now, or null while none does. The
     * connection is one that checks itself (a `ping` that must be answered), not only one that was opened once. Main thread.
     */
    val homeAnswering: String? get() = null

    /**
     * Whether the page is shown. A page that isn't shown stops painting and runs as a background tab does, its
     * timers slowed; [active] true shows it again. Only a page in a view that is on screen should be active: an
     * engine may also follow the view's own surface (GeckoView does), so call it when the page is hidden or shown
     * inside an activity that stays in front, not to show a page behind another app. Does nothing after [close].
     */
    fun setActive(active: Boolean) {}

    /** Clear to this opaque color, or null for the original background. Never cover painted content. Main thread. */
    fun setSurfaceColor(color: Int?) {}

    /**
     * Something opaque of the panel's own, its screensaver or the black it sleeps under ([setDark]), covers the whole page
     * ([covered] true), or is about to go (false, before it does). An engine may stop drawing what nobody can see meanwhile, and has it up to date by the
     * time the call with false returns. The page stays in use. Playback continues and microphone and camera capture end.
     * No window of its own (a dialog, a menu) may lie over what covers it. Does nothing by default, and after [close].
     */
    fun setCovered(covered: Boolean) {}

    /**
     * The panel sleeps with its display on: the activity is about to draw black over the page ([dark] true), and takes the
     * touch that wakes it. An engine closes or hides every window of its own first, a dialog or a menu: it would lie over
     * the black, and that touch would land on it. False once the panel is awake and the finger that woke it is up. Does
     * nothing by default, and after [close].
     */
    fun setDark(dark: Boolean) {}

    /**
     * The panel draws a control of its own over the page's bottom edge and takes the touches there: the audio tab, while
     * music plays (#3996). [area]: where, in the window's px; null once it's gone. An engine may keep its page's controls
     * and its last row clear of it. Does nothing by default, and after [close].
     */
    fun setBottomCover(area: android.graphics.Rect?) {}

    /**
     * Makes [block] beside the page, on the page's own connection, and gives [done] the view to place, or null and why
     * not. On the main thread, never after the block closed. [done] is called again when that changes: with a new view to
     * put in the last one's place (it was edited), or with null (it was deleted, the user may not open it any more, Home
     * Assistant is gone). After [ViewProblem.OFFLINE] ask again with a new block. Closing what this returns ends the
     * block; take its view off the screen too. Null, and [done] never called, when the engine draws no cards itself.
     */
    fun openBlock(block: ViewBlock, done: (view: View?, problem: ViewProblem?) -> Unit): AutoCloseable? = null

    /**
     * Ends the page for good: its content (scripts, timers, sockets) stops and the engine frees what it held. Its
     * view lets go of the engine's session and the session closes, so an activity that is destroyed (a recreate for a
     * new locale or font scale) leaves no live session holding it. The [view] stays where it is, empty. Every call
     * after it does nothing, a second [close] included. A page that leaves before its activity (a Vitro island whose
     * card is gone) closes too.
     */
    fun close() {}
}

/** A page script's connection to the app (the web extension's native port). */
interface PagePort {
    /** Browser storage that sent this report. Empty for the default context, null for a native port. */
    val storageContext: String? get() = null

    /** The URL of the page that opened the port. */
    val url: String?

    /** True for the top-level document, false for a frame. */
    val topLevel: Boolean

    fun post(message: JSONObject)
}

/**
 * A row of the app's own in Home Assistant's sidebar ([PageHost.sidebarRows]): Glassworks Pocket's settings, and the way
 * to the Home Assistant app.
 */
class SidebarRow(
    /** Names the row among the app's: "settings". */
    val key: String,
    /** The row's words, in the panel's language. */
    val label: String,
    /** Its icon: SVG path data on a 24-unit grid, drawn in the theme's color. */
    val icon: String,
    /** It opens another app: the sidebar closes behind it. Otherwise the sidebar stays, for [open] to draw over. */
    val leaves: Boolean = false,
    /**
     * It tells how something goes on, in words that change while the sidebar is open, instead of [label]. It stands by
     * itself, where it comes and goes without moving the other rows.
     */
    val live: SidebarLive? = null,
    /** Someone tapped it. */
    val open: (SidebarPlace) -> Unit,
)

/** What a [SidebarRow.live] row says. The same one as long as the row is there. Main thread. */
interface SidebarLive {
    val label: String

    /** Smaller words under it, or "". */
    val under: String

    /** How far it is, 0 to 100, or null without a bar. */
    val percent: Int?

    fun listen(changed: () -> Unit)
    fun unlisten(changed: () -> Unit)
}

/** The sidebar a [SidebarRow] was tapped in: where it is, for the app to draw something of its own in the same place. */
class SidebarPlace(
    /** The sidebar on screen: the open drawer, the dock, or the narrow rail of icons. */
    val view: View,
    /** Closes the drawer. False for a sidebar that stays beside the page, and for one that's closed already. */
    val close: () -> Boolean,
)

/** What a [Page] reports. Every call comes on the main thread. */
interface PageHost {
    /**
     * The app's own rows in Home Assistant's sidebar, under its notifications, or none. Only an engine that draws that
     * sidebar itself (Vitro) has room for them. Asked each time it draws the sidebar, so it must be quick.
     */
    fun sidebarRows(): List<SidebarRow> = emptyList()

    /** Only a host that can leave the dashboard offers Directions. False if no app can open the point. */
    val openDirections: ((latitude: Double, longitude: Double) -> Boolean)? get() = null

    /** The panel's microphone switch applies to both the pane and the browser dialog. */
    val assistMicMuted: Boolean get() = false
    /**
     * Returns a main-thread release action, including while waiting for Assist. On setActive(false)
     * or dismissal, stop any camera recorder before releasing the request. After a grant, Assist
     * can call [ready] with false to revoke it. Stop and release in the same order then.
     */
    fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
        ready(false)
        return {}
    }
    /** Notify an open Assist page when mute is enabled. The returned function stops watching. */
    fun watchAssistMute(onMute: () -> Unit): () -> Unit = {}
    /** Identify this panel in HA's device registry without exposing its local identity to the page. */
    fun isAssistDevice(device: JSONObject): Boolean = false

    /**
     * What Home Assistant calls this panel's own device ([isAssistDevice]), from a device list the engine read for its own
     * use, each time it reads one; null when the list has no such device. [home]: the origin that list came from, which the
     * panel may have left meanwhile. Never ask Home Assistant for this alone. On any thread, also with the engine's locks held.
     */
    fun onOwnDevice(name: String?, home: String) {}
    val hasAssistPane: Boolean get() = false
    fun closeAssistPrompt() {}

    /** True when the panel handled an Assist action. Otherwise the engine opens HA's own dialog. */
    fun openAssist(startListening: Boolean, typeInstead: () -> Unit): Boolean = false

    /** Somebody typed in the page: never what, and not what its own scripts write ([countTyping]). Main thread. */
    fun onTyped() {}

    /** A dialog, a pop-up, a menu or the sidebar's drawer opened over the dashboard, or the last of them closed ([open] false). Main thread. */
    fun onDialog(open: Boolean) {}

    fun onPageStart(url: String)
    fun onPageStop(success: Boolean)

    /** The live dashboard lost or recovered its connection after opening. Main thread. */
    fun onDashboardConnection(connected: Boolean) {}
    fun onFirstPaint()

    /** The compositor produced a frame after starting or restoring its surface. Main thread. */
    fun onFirstComposite() {}
    fun onLocationChange(url: String?)

    /** A top-level load in the page's own window. Return a URL to load instead, or null to let it load. */
    fun redirect(url: String): String?

    /**
     * Whether the page may load [url] at the top level, in its own window or in one it opens (a link, `window.open`).
     * False drops the load: the page stays where it is. Asked before [redirect]. A page that hosts a card in a frame of
     * the dashboard (a Vitro island) says no to everything but its own address, so a link can't replace the card.
     */
    fun allowsLoad(url: String): Boolean = true

    /**
     * The page wants [url] in a window of its own (a link's `target`, `window.open`). True when the host opened it
     * somewhere else, and the page stays where it is. False, as a panel has it: it loads in this page ([allowsLoad]).
     */
    fun opensWindow(url: String): Boolean = false

    /**
     * Whether the page stays clear of the on-screen keyboard: what it shows ends above it (#4204). A page that hosts a card in
     * a frame of the dashboard (a Vitro island) says no: the dashboard keeps its size for the keyboard, with all that's in it.
     */
    val clearsKeyboard: Boolean get() = true

    /** The content process crashed, or the system [killed] it. The page shows nothing until [Page.restart]. */
    fun onContentGone(killed: Boolean)

    /** What a page may ask for that the app has no place for. */
    enum class Unavailable { UPLOAD, DOWNLOAD }

    /**
     * Hears that the page asked for something [Unavailable], to tell whoever tapped it. Nothing else comes of it: the page
     * hears that its file picker was canceled, and no file is saved. Null, as a panel has it: nobody is told. Main thread.
     */
    val onUnavailable: ((Unavailable) -> Unit)? get() = null

    /** Something in the page (a camera) has all of it now, until [leave] runs; null once it doesn't any more. Main thread. */
    fun onFullScreen(leave: (() -> Unit)?) {}

    /**
     * The engine blocked a load or couldn't start its guard, and is showing its own explanation over the page
     * (the legacy engine's lockdown). Hosts covering the page with a loading screen should hide it so the
     * message is visible.
     */
    fun onBlocked(reason: String) {}

    /**
     * Whether a page at [url] may have the microphone, the camera and the permissions it asks for, with no prompt
     * (#847). The engine asks for the top-level page and for the document that asks, and grants only when both are
     * trusted.
     */
    fun trusts(url: String): Boolean

    /** The page needs these Android runtime permissions. Call [answer] once: true if all are granted. */
    fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit)

    fun onConnect(port: PagePort)

    /** A message from a port. Only JSON objects reach the host. */
    fun onPortMessage(port: PagePort, message: JSONObject)
}
