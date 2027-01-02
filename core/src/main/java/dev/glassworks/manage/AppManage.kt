/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import dev.glassworks.PanelLaunch
import dev.glassworks.manage.AdbComputers
import dev.glassworks.manage.AdbKey
import dev.glassworks.manage.HaSignIn
import dev.glassworks.manage.LogEntry
import dev.glassworks.manage.LogcatTail
import dev.glassworks.manage.ManageHost
import dev.glassworks.manage.ManageLog
import dev.glassworks.manage.ManagePage
import dev.glassworks.manage.ManagePages
import dev.glassworks.manage.ManageServer
import dev.glassworks.manage.ManageUsbDebugging
import dev.glassworks.manage.orWithout
import dev.glassworks.manage.PaneRow
import dev.glassworks.manage.paneRow
import dev.glassworks.pane.CantRun
import dev.glassworks.manage.PanelActions
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.SessionStore
import dev.glassworks.manage.Tile
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.copyKey
import dev.glassworks.pane.shown
import dev.glassworks.platform.PanelAddress
import dev.glassworks.platform.BootCount
import dev.glassworks.platform.BuildCommit
import dev.glassworks.platform.Platform
import dev.glassworks.platform.UsbDebugging
import dev.glassworks.frame.Input
import dev.glassworks.frame.friendlyName
import dev.glassworks.platform.WifiLink
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.PageShell
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.device.PanelDevice
import dev.glassworks.engine.Drawing
import dev.glassworks.pocket.setup.TypedAddress
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.NetworkLamp
import dev.glassworks.settings.VitroDrawingRows
import dev.glassworks.settings.PanelBlueprints
import dev.glassworks.settings.S1Settings
import dev.glassworks.settings.WifiSettings
import dev.glassworks.settings.settingsText
import dev.glassworks.setup.SetupState
import dev.glassworks.update.FrameUpdateModel
import dev.glassworks.update.UpdateManager
import dev.glassworks.update.UpdateModel
import java.io.File
import java.io.IOException
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * An app's Manage page (#33): the core's [ManageServer] on port 8099 with the QR-code pages ([SignInServer])
 * behind it, what the page shows about this panel, and its actions. Made by [HaAuth.startServer], which owns
 * the port. Every app on the core serves this one; what only one app has (the S1's radio link and root side)
 * comes in [own] (#23).
 */
open class AppManage(
    context: Context, private val runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, private val prefs: KioskPrefs,
    /** The version the page shows ([dev.glassworks.platform.AppBuild.shown]); a test passes a test build's. */
    private val version: String = runtime.build.shown,
    private val own: Own = Own(),
) : ManagePage {

    /** What one app adds to the page. The defaults add nothing. */
    class Own(
        /** Extra links on a pane's row, by pane id: (text, path). */
        val paneLinks: (String) -> List<Pair<String, String>> = { emptyList() },
        /** Paths the QR-code pages serve beyond the dashboard's sign-in. */
        val qrPaths: Set<String> = emptySet(),
        /** Lines the diagnostics file ends with. */
        val diagnostics: StringBuilder.() -> Unit = {},
        /** The app's own log tags, in words, before [AppManage.logSource]'s. */
        val logSource: (String) -> String? = { null },
        /** The About section's licence line, read when the page is drawn (so in the panel's language then). */
        val licence: () -> String? = { null },
        /**
         * The computers let in over USB adb, where the app's root side keeps `adb_keys` (the S1's frame agent): made
         * with the app, the Manage files dir and a line for the Log. Null, or null back: none. Used only where
         * the app can't answer Android itself ([UsbDebugging.available]).
         */
        val usb: ((Context, File, (String) -> Unit) -> UsbComputers?)? = null,
    )
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "manage")
    override val log = ManageLog(File(dir, "log"))
    private val tail = LogcatTail(log, { tag -> own.logSource(tag) ?: logSource(tag) }, onError = { Log.w(TAG, it) })

    private val host = Host()

    private val adbBanner = AdbRequestBanner(app, touch = runtime.frame.input == Input.TOUCH)
    private val adbCoverSeq = AtomicInteger(0)

    /**
     * The computers let in over USB adb (#435), where the app can answer "Allow USB debugging?" itself: a
     * privileged app such as the Mirror's. Null elsewhere, and the Security page has no such card. A part that can't
     * load leaves the card out and the rest of the page up ([orWithout]).
     */
    private val adb: AdbComputers? = orWithout(ADB_CARD, ::partFailed) {
        if (!UsbDebugging.available(app)) null
        else AdbComputers(File(dir, "adb-computers.json"), allow = { UsbDebugging.allow(it.base64) }, event = ::adbEvent,
            // following is volatile and read without Requests' lock on purpose: the reader holds that lock while it calls
            // onHeard, which takes AdbComputers' own, so locking here (inside Allow) would invert the order.
            listening = { adbRequests?.following == true }, letIn = { clearAdbBanner(); coverQuestion(log = false) })
    }

    /** The app's own kind ([Own.usb]), where the framework kind isn't available. */
    private val rootAdb: UsbComputers? = if (adb != null) null else own.usb?.let { make -> orWithout(ADB_CARD, ::partFailed) { make(app, dir, ::adbEvent) } }

    /**
     * On frames backed by the root frame agent, watches for a newly asking ADB computer (over USB or Network ADB),
     * covers Android's "Allow USB debugging?" dialog with the dashboard right away without dismissing or denying
     * the pending connection, and shows a quiet notice pointing to Manage → Security.
     */
    private val rootAdbWatcher: RootAdbCoverWatcher? =
        rootAdb?.let { c ->
            val token: () -> String? = (c as? AgentAdbComputers)?.let { a -> { a.askingToken() } }
                ?: { c.asking()?.fingerprint }
            RootAdbCoverWatcher(
                askingToken = token,
                onAsked = { coverQuestion(log = true, banner = c.asking()) },
                onCleared = ::clearAdbBanner,
            )
        }

    private val adbRequests: UsbDebugging.Requests? = adb?.let { c ->
        orWithout(ADB_CARD, ::partFailed) {
            UsbDebugging.Requests(onHeard = { h ->
                when (h) {
                    is UsbDebugging.Heard.Asked -> AdbKey.parse(h.key)?.let(c::asked)
                    UsbDebugging.Heard.LetInByImage -> {
                        c.letInByImage()
                        clearAdbBanner()
                    }
                    is UsbDebugging.Heard.Refused -> c.refused(h.got, h.waiting)
                    UsbDebugging.Heard.QuestionShown -> coverQuestion(log = true, banner = c.asking())
                }
            }, onError = { Log.w(TAG, it) })
        }
    }

    /** The Security page's computers. Without its log reader the card could see no computer asking, so it shows only with both. */
    private val computers: UsbComputers? = adb?.takeIf { adbRequests != null } ?: rootAdb

    private val shards = runtime.extensions?.manage(app) { host.actions.restartApp() }

    /** The panes' Blueprints cards; the Manage page links them in a new tab. */
    private val blueprints = PanelBlueprints.forPanel(app, runtime, prefs)

    val server = ManageServer(
        host = host,
        address = { prefs.haBase },
        setUp = ::setUp,
        sessions = SessionStore(File(app.filesDir, SESSIONS_FILE), pin = { runtime.pinLock(app).id }),
        code = runtime.panelCode,
        signIn = HaSignIn(HaGatewayClient(tokens) { url -> WsHaSocket.connect(url) }, warn = { Log.w(TAG, it) }),
        log = log,
        qrPaths = setOf("/signin", SignInServer.CONTINUE, "/callback", dev.glassworks.auth.PanelApproval.PATH) + own.qrPaths,
        qr = { req -> qr(signIn, req) },
        ownHosts = ::ownHosts,
        event = ::event,
        scripts = { name -> runCatching { app.assets.open("manage/$name").use { it.readBytes() } }.getOrNull() },
        usb = computers?.let { ManageUsbDebugging(it, ManagePages()::time, ::adbEvent, panelAddress = { PanelAddress.now(app) }) },
        shards = shards,
        pin = runtime.pinLock(app),
        clients = ClientStore(File(dir, "clients.json"), mono = SystemClock::elapsedRealtime),
        idempotency = ApiIdempotency(File(dir, "api-idempotency.json")),
        oauthKey = OAuthKey(File(dir, "oauth.key")),
        // Goes on while a tablet sleeps, so nothing lasts longer than it says, and through an app restart.
        monoMs = SystemClock::elapsedRealtime,
        boot = { BootCount.of(app) },
    )

    /**
     * Covers Android's "Allow USB debugging?" dialog with the dashboard so approvals go through Manage → Security
     * instead of a raw system dialog over the wall panel (#435). A moment's wait lets Android's dialog come up first.
     * Off the main thread, which can be busy for seconds while the dashboard starts (20 s on an API 23 emulator,
     * 2026-11-18). [log]: say so in the Log, once per question; the cover after a computer is let in is silent.
     * When [banner] is non-null, shows a quiet Glassworks notice pointing to Manage → Security right after covering.
     */
    private fun coverQuestion(log: Boolean, banner: AdbKey? = null) {
        val seq = adbCoverSeq.incrementAndGet()
        Thread({
            try {
                Thread.sleep(COVER_DELAY_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            val problem = UsbDebugging.cover(app)
            if (problem != null) event("Couldn't put the dashboard back over Android's USB debugging question: $problem")
            else if (log) event("Put the dashboard back over Android's USB debugging question: answer it under Security")
            if (banner != null && adbCoverSeq.get() == seq) adbBanner.show(banner)
        }, "glassworks-adb-cover").apply { isDaemon = true; start() }
    }

    private fun clearAdbBanner() {
        adbCoverSeq.incrementAndGet()
        adbBanner.show(null)
    }

    /** A part of the page that couldn't load: in the logcat and the page's Log, which is still up. */
    private fun partFailed(msg: String) {
        Log.e(TAG, msg)
        event(msg)
    }

    /**
     * A USB debugging line, for the Manage page's Log only: it ties a computer's fingerprint and name to the administrator
     * who let it in. Browsers signed in to Manage read that Log whole; the panel's own Log page and the diagnostics file drop the fingerprint.
     * Android's own log, which other tools and privileged apps read, doesn't get it.
     */
    private fun adbEvent(msg: String) {
        runCatching { log.append(LogEntry(System.currentTimeMillis(), LogEntry.Level.INFO, LogSource.MANAGE, msg)) }
    }

    /** A line for the Manage page's Log, and Android's. */
    private fun event(msg: String) {
        Log.i(TAG, msg)
        runCatching { log.append(LogEntry(System.currentTimeMillis(), LogEntry.Level.INFO, LogSource.MANAGE, msg)) }
    }

    override fun http(port: Int) = HttpServer(port, server::handle, log = { Log.d(TAG, it) }, streamed = server::streams)

    /** What the Manage page shows now: its Overview, and the panel menu's. */
    override fun status(): PanelStatus = host.status()

    /** Same as [status], reusing an already-built [dev.glassworks.settings.KioskSettingsOverlay.Model] from the panel menu. */
    internal fun status(model: dev.glassworks.settings.KioskSettingsOverlay.Model): PanelStatus = host.status(model)

    /** The diagnostics file before redaction; tests read it. */
    fun diagnostics(): String = host.diagnostics()

    override val actions: PanelActions get() = host.actions

    override fun onlyHere(): List<OnlyOnManage> = onlyOnManage(
        adb = computers != null, networkAdb = computers?.networkAdb != null,
        // The Google Play version has the page and takes no packages.
        installs = shards?.actions?.isNotEmpty() == true, reboot = actions.canReboot,
    )

    override fun homeChanged(endAt: String?, sameAddress: Boolean) = server.homeChanged(endAt, sameAddress)

    override fun signOutAll(): Boolean = server.signOutAll()

    override fun startLog() {
        tail.start()
        adbRequests?.start()
        rootAdbWatcher?.start()
    }

    override fun stopLog() {
        tail.stop()
        adbRequests?.stop()
        rootAdbWatcher?.stop()
        clearAdbBanner()
    }

    override fun beforeRestart(done: () -> Unit) {
        if (!server.keepsAnySignIn()) return done()
        val main = Handler(Looper.getMainLooper())
        val once = AtomicBoolean()
        val go = Runnable { if (once.compareAndSet(false, true)) done() }
        // Home Assistant slow or down mustn't hold the restart up.
        main.postDelayed(go, ManageServer.END_WAIT_MS)
        Thread({
            runCatching { server.stopNow() }.onFailure { Log.w(TAG, "couldn't end the kept sign-ins before the restart", it) }
            main.post(go)
        }, "gw-manage-restart").apply { isDaemon = true; start() }
    }

    override fun stop() {
        stopLog() // the log tail and the USB debugging listener (#435), as before one sign-in (CodeRabbit on #534)
        server.stop()
    }

    private inner class Host : ManageHost {
        private val buildCommit: String by lazy { BuildCommit.read(app) }
        override val actions: PanelActions = Actions()

        override val name = PageShell.PRODUCT_NAME

        /** The model [PanelDevice] gives Home Assistant (its `DeviceIdentity.model`); `ManageModelPinTest` keeps the two the same. */
        override val model: String get() = deviceModel(runtime.frame.hardware.model, runtime.build.product)

        override fun status(): PanelStatus {
            val defs = runtime.paneDefinitions(app)
            // The panel menu's own model (#242): the same sections, items and saves.
            // Keep the test-build label. Its SHA has its own row on Manage's About page.
            val aboutVersion = ManageFleet.normalizedCommit(runtime.build.testBuild)?.let { version.removeSuffix(" $it") } ?: version
            val model = S1Settings.model(runtime, prefs, defs, S1Settings.hasDeviceSettings(runtime, app), fullScreen = ::fullScreen, version = aboutVersion,
                // Links in a new tab here: nothing opens on the panel.
                blueprints = { id -> blueprints.item(id) {} }, context = app)
            return status(model)
        }

        fun status(model: dev.glassworks.settings.KioskSettingsOverlay.Model): PanelStatus {
            val panes = model.sections.filter { it.id in model.panes }
            val dm = app.resources.displayMetrics
            val real = android.graphics.Point().also { pt ->
                runCatching {
                    @Suppress("DEPRECATION")
                    app.getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.getRealSize(pt)
                }
            }
            val widthPx = if (real.x > 0 && real.y > 0) real.x else dm.widthPixels
            val heightPx = if (real.x > 0 && real.y > 0) real.y else dm.heightPixels
            val display = if (widthPx > 0 && heightPx > 0) {
                PanelDisplay(widthPx, heightPx, dm.density, dm.densityDpi)
            } else {
                null
            }
            return PanelStatus(
                name = givenPanelName(prefs.nameInHome, runtime.frame.friendlyName()) ?: name, // [name] is for any browser, this one for a signed-in page
                frame = model.frame,
                version = version,
                // The app's, as the line it sits on is the app's: the device's is in the diagnostics (#263).
                uptimeMs = Platform.processStartElapsedMs()?.let { SystemClock.elapsedRealtime() - it } ?: 0L,
                haBase = prefs.haBase,
                tiles = listOf(haTile(), wifiTile(), engineTile(), memoryTile()),
                // The panes the panel's rail lists, no more: one the frame can't run has no section, so it isn't shown (#23).
                panes = panes.map { paneRow(it.id, it, own.paneLinks(it.id)) },
                sections = model.sections,
                apiRows = model.apiRows,
                // After the About section's own items (the version, the licences).
                about = listOf(
                    manageText("manage.about.frame") to runtime.frame.hardware.let { "${it.manufacturer} ${it.model}" },
                    "Android" to Build.VERSION.RELEASE,
                    manageText("manage.engine.label") to runtime.engine.name.ifEmpty { manageText("manage.unknown") },
                    manageText("manage.about.license") to (own.licence() ?: manageText("manage.about.licenses")),
                    manageText("manage.about.source") to "github.com/GlassworksHQ/glassworks",
                ),
                legacy = runtime.engine.lockedDown,
                theme = prefs.ownTheme,
                aspect = if (dm.heightPixels > 0) dm.widthPixels / dm.heightPixels.toFloat() else PanelStatus.WIDE,
                gitCommit = buildCommit.ifEmpty { runtime.build.testBuild },
                display = display,
                screenDid = runtime.screen.history.latest(),
            )
        }

        /** On the main thread, as the panel's menu changes settings. */
        override fun onMain(f: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) f() else Handler(Looper.getMainLooper()).post(f)
        }

        override val screen: PanelScreen? get() = runtime.panelScreen

        override val remoteControl = object : RemoteControl { override val allowed: Boolean get() = prefs.remoteControl }

        private fun installing() = update()?.installing == true || frameUpdate()?.installing == true
        override fun optimization() = runtime.optimization?.about(app, ::installing)
        override fun optimize() = runtime.optimization?.optimize(app, ::installing) == true

        override fun update(): PanelUpdate? = runtime.updates?.let { u ->
            val m = u.model
            PanelUpdate(m.latestOffer?.version?.toString()?.takeIf { m.updateAvailable }, m.currentPhase != UpdateModel.Phase.IDLE, tap = u.silentUpdates?.silent == false)
        }

        override fun frameUpdate(): PanelUpdate? = runtime.updates?.frame?.takeIf { it.installs }?.let { f ->
            val v = f.offer?.takeIf { it.bundle != null && f.installed.olderThan(it.version) }?.version?.toString()
            PanelUpdate(v, f.busy)
        }

        override fun shardDiagnostics(): List<ShardDiagnostic> = runtime.extensions?.diagnostics(app).orEmpty()

        override fun engineDiagnostics(): EngineDiagnostic {
            val drawing = runCatching { runtime.engine.drawing() }.getOrNull()
            return EngineDiagnostic(
                name = runtime.engine.name,
                vitroEnabled = prefs.vitroEnabled,
                vitroActive = drawing != null,
                sentinelDisabled = prefs.vitroTurnedOff != null,
                drawing = drawing,
            )
        }

        override fun diagnostics(): String = buildString {
            val s = status()
            appendLine("Version: ${runtime.build.product} ${s.version} (${runtime.build.versionCode})")
            appendLine("Frame: ${runtime.frame.board}, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}")
            appendLine("Device up: ${SystemClock.elapsedRealtime() / 1000} s; app up ${s.uptimeMs / 1000} s")
            appendLine("Home Assistant: ${s.haBase ?: "none"}; panel signed in: ${HaAuth.signedIn}${if (HaAuth.movedAway) " (moved)" else ""}; added: ${prefs.haSeen}")
            for (t in s.tiles) appendLine(tileLine(t))
            appendLine()
            appendLine("Panes:")
            for (p in s.panes) appendLine("  ${p.id}: ${p.state.kind} ${p.state.detail}")
            // Not shown anywhere, so say here why each is missing.
            for (d in runtime.paneDefinitions(app).filterIsInstance<CantRun>()) {
                appendLine("  ${d.id}: HIDDEN, the frame lacks ${(d.requires - runtime.frame.provides).joinToString { it.id }}")
            }
            appendLine()
            appendLine("Settings:")
            for (sec in s.sections) {
                appendLine("  [${sec.id}] ${sec.title}")
                for (line in itemLines(sec.items)) appendLine("    $line")
            }
            own.diagnostics(this)
        }
    }

    /** Full screen changed: the running dashboard follows, as the adb extras make it ([MainActivity] pushes its config). */
    private fun fullScreen() {
        runtime.commandSink?.invoke(Intent().putExtra("hide_header", prefs.hideHeader).putExtra("hide_sidebar", prefs.hideSidebar))
    }

    /** A section's items as the diagnostics file lists them. */
    fun itemLines(items: List<SettingsItem>): List<String> = items.flatMap { i ->
        fun v(f: () -> Any?) = runCatching { f()?.toString().orEmpty() }.getOrDefault("?")
        when (i) {
            is SettingsItem.Text -> listOf("${i.title}: ${v(i.value)}")
            is SettingsItem.Switch -> listOf("${i.title}: ${v(i.value)}")
            is SettingsItem.Slider -> listOf("${i.title}: ${v { i.shown(i.value()) }}")
            is SettingsItem.Duration -> listOf("${i.title}: ${v { i.shown(i.value()) }}")
            is SettingsItem.TimeRange -> listOf("${i.title}: ${v { i.shown(i.value()) }}")
            // Who the dashboard is signed in as stays on the screens: the file says whether it is set.
            // About's star line is an ask, not a setting: the file leaves it out.
            is SettingsItem.Info -> if (i.copyKey == CoreSettings.ACCOUNT) emptyList() // signed out, with something left to do in Home Assistant
                else if (v(i.title) == CoreSettings.ACCOUNT_TITLE) listOf("${CoreSettings.ACCOUNT_TITLE}: set")
                else if (v(i.title) == CoreSettings.STAR_TITLE) emptyList()
                else listOf("${v(i.title)}: ${v(i.detail)}")
            is SettingsItem.Note -> listOf(v(i.text))
            // The saved networks: how many, never their names (#460).
            is SettingsItem.Group -> if (i.copyKey == WifiSettings.SAVED) listOf("${i.title}: ${i.items.size}")
                else listOf("${i.title}:") + itemLines(i.items).map { "  $it" }
            is SettingsItem.Choice -> listOf("${i.title}: ${v(i.value)}")
            // Its password is shown on request only (Show), never here: whether one is set.
            is SettingsItem.SignIn -> listOf("${i.title}: ${v { i.shown(i.isSet()) }}")
            is SettingsItem.Status -> listOf(v(i.text))
            is SettingsItem.States -> listOf("${i.title}:") + runCatching { i.shown() }.getOrNull()
                ?.let { s -> listOfNotNull(s.note?.let { "  $it" }) + s.rows.map { r ->
                    val tag = if (r.badges.isEmpty()) "" else " (${r.badges.joinToString(", ")})"
                    "  ${r.name}$tag: ${r.value}"
                } }.orEmpty()
            is SettingsItem.Tiles -> runCatching { i.tiles() }.getOrDefault(emptyList()).map { "${it.name}: ${it.value} ${it.unit}".trim() }
            // What each button does now, without its links (they carry the Home Assistant address).
            is SettingsItem.Blueprints -> listOf("${dev.glassworks.pane.BLUEPRINTS}:") + runCatching { i.card(dev.glassworks.pane.BlueprintSurface.PANEL) }.getOrNull()
                ?.let { c -> listOfNotNull(c.note?.let { "  $it" }) + c.rows.map { (bp, a) -> "  ${bp.name}: ${a::class.simpleName}" } }.orEmpty()
            is SettingsItem.Action -> listOf(if (i.copyKey == CoreSettings.LEFT_HOME) CoreSettings.LEFT_HOME else if (i.copyKey in CoreSettings.HOMES) i.title else "${i.title}: ${v(i.detail)}")
            // Never a network's name (#460): whether a change is under way, and whether the last one didn't work.
            is SettingsItem.Wifi -> listOf("${i.title}: " + listOfNotNull(if (runCatching { i.open() }.getOrDefault(true)) "idle" else "changing",
                "failed".takeIf { runCatching { i.problem() }.getOrDefault(false) }).joinToString())
            // A native view's typed twin, as the Manage page shows it; never a secret (SettingsItem.Native).
            is SettingsItem.Native -> itemLines(dev.glassworks.pane.SettingsChange.twinOf(i))
            // Its twin too: what a link opens is the person's (the notifications' words), not the panel's state.
            is SettingsItem.Link -> emptyList()
        }
    }

    private fun haTile(): Tile {
        val base = prefs.haBase
        return haTile(base, connected = runtime.homeAssistantConnected(), seen = prefs.haHasIt, signInMissing = !HaAuth.signedIn && base != null, skipped = prefs.haSetupSkipped)
    }

    private fun wifiTile(): Tile {
        if (NetworkLamp.wired(app)) return wiredTile(PanelAddress.now(app))
        val link = try {
            WifiLink.of(app)
        } catch (e: RuntimeException) {
            // The query failed, which says nothing about the link: not "Not connected".
            Log.w(TAG, "can't read the Wi-Fi link", e)
            return Tile(manageText("manage.wifi.label"), manageText("manage.unknown"), "", null)
        } ?: return Tile(manageText("manage.wifi.label"), manageText("manage.disconnected"), "", Tile.Tone.PROBLEM,
            href = if (runtime.wifiChange == null) null else "/${CoreSettings.NETWORK}")
        return wifiTile(link)
    }

    private fun engineTile(): Tile = engineTile(runtime.engine.name, vitroTurnedOff = prefs.vitroTurnedOff != null,
        drawing = runCatching { runtime.engine.drawing() }.getOrNull())

    private fun memoryTile(): Tile {
        val mi = ActivityManager.MemoryInfo()
        runCatching { app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi) }
        return memoryTile(mi.totalMem, mi.availMem)
    }

    private inner class Actions : PanelActions {
        private val main = Handler(Looper.getMainLooper())
        private val dpm get() = app.getSystemService(DevicePolicyManager::class.java)

        private fun toActivity(extra: String): String? {
            val i = Intent().putExtra(extra, true)
            main.post { runCatching { PanelLaunch.send(app, runtime, i) }.onFailure { Log.w(TAG, "can't start the activity", it) } }
            return null
        }

        // Keep this on the authenticated action. A plain ESPHome reload never authorizes a token retry.
        override fun reloadDashboard() = if (HaAuth.reloadDeniedPanel()) null else toActivity("reload")

        // After the page's answer has gone out: the restart ends this process, and the HTTP worker with it.
        override fun restartApp(): String? {
            S1Settings.restartLater(runtime, app, soon = true)
            return null
        }

        override val restartWaits: Boolean get() = runtime.restarts.waits(soon = true)

        /** A privileged system app holds REBOOT (the Mirror's, flashed into /system/priv-app, #198). */
        private val holdsReboot get() = app.checkSelfPermission(android.Manifest.permission.REBOOT) == android.content.pm.PackageManager.PERMISSION_GRANTED
        private val deviceOwner get() = runCatching { dpm?.isDeviceOwnerApp(app.packageName) == true }.getOrDefault(false)

        override val canReboot: Boolean get() = holdsReboot || (deviceOwner && Platform.hasDeviceOwnerReboot)

        override fun reboot(): String? {
            if (!canReboot) return manageText("manage.overview.rebootUnavailable")
            main.postDelayed({
                beforeRestart {
                    runCatching {
                        if (holdsReboot) app.getSystemService(PowerManager::class.java)?.reboot(null)
                        else dpm?.reboot(ComponentName(app, runtime.components.admin))
                    }.onFailure { Log.w(TAG, "reboot failed", it) }
                }
            }, ACTION_DELAY_MS)
            return null
        }

        override fun checkForUpdates(): String? {
            val u = runtime.updates ?: return manageText("manage.overview.noUpdates")
            u.onCommand(UpdateManager.CMD_CHECK)
            return null
        }

        override fun checkForUpdates(done: (String) -> Unit): String? {
            val u = runtime.updates ?: return manageText("manage.overview.noUpdates")
            u.checkNow {
                val frame = u.frame?.updateAvailable == true
                done(when {
                    u.model.checkFailed -> settingsText("settings.overview.checkFailed")
                    u.model.updateAvailable && runtime.releases.playId != null -> settingsText("settings.overview.foundPlay", "version" to u.model.latestOffer?.version.toString())
                    u.model.updateAvailable -> settingsText("settings.overview.found", "version" to u.model.latestOffer?.version.toString())
                    frame -> settingsText("settings.overview.foundFrame", "device" to S1Settings.frameName(runtime))
                    else -> settingsText("settings.overview.newest")
                })
            }
            return null
        }

        // Not the Google Play version's: Play installs those, with someone at the screen.
        override val canInstallUpdate: Boolean get() = runtime.releases.playId == null && runtime.updates?.model?.updateAvailable == true

        override fun installUpdate(): String? {
            val u = runtime.updates ?: return manageText("manage.overview.noUpdates")
            if (!canInstallUpdate) return manageText("manage.overview.current")
            u.onCommand(UpdateManager.CMD_INSTALL)
            return null
        }

        override val canInstallFrameUpdate: Boolean get() {
            val u = runtime.updates ?: return false
            val f = u.frame ?: return false
            return f.installs && f.offer?.let { it.bundle != null && f.installed.olderThan(it.version) } == true && !u.busy()
        }

        override fun installFrameUpdate(): String? {
            val u = runtime.updates ?: return manageText("manage.overview.noUpdates")
            val f = u.frame ?: return FrameUpdateModel.NOT_HERE.shown
            if (!f.installs) return FrameUpdateModel.NOT_HERE.shown
            val done = CountDownLatch(1)
            val why = AtomicReference<String?>()
            u.installFrame { err -> why.set(err); done.countDown() }
            if (!done.await(FRAME_INSTALL_WAIT_MS, TimeUnit.MILLISECONDS)) return ManageFleet.PENDING
            return why.get()
        }

        override val canControlSetup: Boolean get() = true

        override fun openSetup(): String? {
            prefs.armLanSetupFully()
            return null
        }

        override fun closeSetup(): String? {
            prefs.closeLanSetup()
            runtime.lanSetup?.close()
            return null
        }
    }

    /**
     * The panel is set up, so `/` is the Manage page and not the QR sign-in: its dashboard is signed in,
     * or setup has passed Home Assistant ([SetupState.setUpBefore]: added, keyed or skipped), which also
     * covers a panel that signed in on its own screen ("Sign in on this panel instead") and so holds no
     * HA credentials. Every QR code names its own path (`/signin`, `/thread`), so none of them needs `/`.
     */
    fun setUp(): Boolean =
        HaAuth.signedIn || SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped)

    /** The panel's IP addresses now, `localhost`, loopback literals, its ESPHome name and its Android host name, alone and as `.local`. */
    private fun ownHosts(): Set<String> {
        val out = hashSetOf("localhost", "127.0.0.1", "::1")
        runtime.device?.nodeName?.lowercase()?.takeIf { it.isNotEmpty() }?.let { out += it; out += "$it.local" }
        runCatching {
            for (i in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) for (a in i.inetAddresses.toList()) {
                a.hostAddress?.let { out += it.substringBefore('%').lowercase() }
            }
        }.onFailure { Log.w(TAG, "can't list the panel's addresses", it) }
        prop("net.hostname").lowercase().takeIf { it.isNotEmpty() }?.let { out += it; out += "$it.local" }
        return out
    }

    private fun qr(signIn: SignInServer, req: HttpRequest): HttpResponse {
        // A browser signed in to Manage may replace the panel's Home Assistant sign-in; nobody else on the network may.
        val r = signIn.handle(SignInServer.Request(req.method, req.path, req.query, req.headers, manage = server.signedIn(req), body = req.body))
        return HttpResponse(r.status, r.headers, r.body)
    }

    companion object {
        const val TAG = "Glassworks.Manage"

        /** "Panel Hub S1 Plus (Glassworks)": the device's model as Home Assistant shows it. */
        fun deviceModel(model: String, product: String) = "$model ($product)"

        private const val ADB_CARD = "Allow a new computer"

        /** How long the cover waits for Android's dialog to come up. */
        private const val COVER_DELAY_MS = 500L

        /** How long a restart or reboot waits, so the page that started it reaches the browser first. */
        const val ACTION_DELAY_MS = 1_000L

        /** How long [Actions.installFrameUpdate] waits for the update thread to accept or refuse the start before returning [ManageFleet.PENDING]. */
        private const val FRAME_INSTALL_WAIT_MS = 5_000L

        /** A tile's line in the diagnostics file, which people post: never the Wi-Fi network's name. */
        fun tileLine(t: Tile) = "${t.label}: ${t.inFile ?: t.value} (${t.detail})"

        /**
         * Home Assistant at [base]: a connection that was there and is lost is a problem, whether or not the dashboard has its sign-in
         * ([signInMissing]). One that never was isn't. [seen]: Home Assistant has added the panel, and hasn't removed it. [skipped]: the
         * person chose not to add it in setup, so only this line says so.
         */
        fun haTile(base: String?, connected: Boolean, seen: Boolean, signInMissing: Boolean, skipped: Boolean = false): Tile {
            val host = base?.let(TypedAddress::shown) ?: manageText("manage.ha.noAddress")
            val value = when {
                connected -> manageText("manage.connected")
                seen -> manageText("manage.disconnected")
                else -> manageText("manage.ha.notAdded")
            }
            val tone = when {
                connected -> if (signInMissing) Tile.Tone.WORKING else Tile.Tone.OK
                seen -> Tile.Tone.PROBLEM
                else -> if (skipped) null else Tile.Tone.OFF
            }
            val trouble = manageText("manage.overview.reconnecting")
            if (!signInMissing) return Tile("Home Assistant", value, host, tone, trouble = trouble)
            // The dashboard's own sign-in is the QR flow: offer it here while the panel has none. Elsewhere, only that it's missing.
            val signIn = manageText("manage.ha.dashboard")
            return Tile("Home Assistant", value, signIn, tone, href = "/signin", trouble = trouble, note = signIn.substringBeforeLast(" · "))
        }

        fun wifiTile(link: WifiLink) = Tile(
            manageText("manage.wifi.label"), link.ssid ?: manageText("manage.connected"),
            listOfNotNull(link.rssi?.let(NetworkLamp::signal), link.ipv4).joinToString(" · "), Tile.Tone.OK, inFile = manageText("manage.connected"),
        )

        /** Overview tile when traffic goes over Ethernet (even if Wi-Fi is disconnected). */
        fun wiredTile(ipv4: String? = null) = Tile(
            settingsText("settings.wifi.network"), settingsText("settings.wifi.wired"),
            ipv4.orEmpty(), Tile.Tone.OK, inFile = manageText("manage.connected"),
        )

        internal fun memoryTile(total: Long, available: Long): Tile {
            val label = manageText("manage.memory.label")
            if (total <= 0) return Tile(label, manageText("manage.unknown"), "", null)
            val locale = Locale.forLanguageTag(manageText.language())
            fun gb(bytes: Long) = String.format(locale, "%.1f", bytes / 1e9).removeSuffix(".0").removeSuffix(",0")
            return Tile(
                label,
                manageText("manage.memory.used", "used" to gb(total - available), "total" to gb(total)),
                manageText("manage.memory.free", "free" to gb(available)), null,
            )
        }

        /**
         * The Engine tile from the engine's name: "GeckoView 159" over "Version 159.0". The legacy engine's name ends in
         * a label ("GeckoView 144.0 (legacy, Home Assistant only)"), which the Legacy chip explains instead (#29).
         */
        fun engineTile(name: String, vitroTurnedOff: Boolean = false, drawing: Drawing? = null): Tile {
            val m = Regex("""^(.*?) ((\d+)(?:\.\d+)*)""").find(name)
            val value = m?.destructured?.let { (product, _, major) -> if (major == "0") product else "$product $major" } ?: name.ifEmpty { manageText("manage.unknown") }
            if (vitroTurnedOff) return Tile(manageText("manage.engine.label"), value, VITRO_OFF_TILE, Tile.Tone.PROBLEM, href = "/dashboard")
            val version = m?.destructured?.component2()?.let { manageText("manage.engine.version", "it" to it) }.orEmpty()
            val detail = drawing?.shown?.let(VitroDrawingRows::tile) ?: version
            return Tile(manageText("manage.engine.label"), value, detail, Tile.Tone.OK, href = drawing?.let { "/${CoreSettings.VITRO_DETAILS}" })
        }

        /** The Engine tile's line while VitroSentinel has Vitro off. */
        val VITRO_OFF_TILE: String get() = manageText("manage.engine.crash")

        /** An Android system property, "" when unset or unreadable. */
        fun prop(key: String): String = runCatching {
            val c = Class.forName("android.os.SystemProperties")
            c.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as String
        }.getOrDefault("")

        /** The core's log tags, in words, for the Manage log. The rest (Gecko, Android) stays out; an app adds its own ([Own.logSource]). */
        fun logSource(tag: String): String? = when {
            tag.startsWith("Glassworks.Screen") -> LogSource.SCREEN
            tag.startsWith("Glassworks.Wifi") -> LogSource.WIFI
            tag.startsWith("Glassworks.Update") -> LogSource.UPDATES
            tag.startsWith("Glassworks.Improv") || tag.startsWith("Glassworks.SetupChannel") || tag == "Glassworks.Hotspot" -> LogSource.SETUP
            tag.startsWith("Glassworks.Voice") -> LogSource.VOICE
            tag == "Glassworks.Sendspin" -> LogSource.MUSIC
            tag == "Glassworks.Auth" -> LogSource.SIGN_IN
            tag == "Glassworks.Discovery" -> LogSource.HOME_ASSISTANT
            tag == PanelDevice.ESPHOME_LOG_TAG -> LogSource.HOME_ASSISTANT
            tag == TAG -> null
            tag == "Glassworks" || tag.startsWith("Glassworks.") -> LogSource.APP
            else -> null
        }
    }
}
