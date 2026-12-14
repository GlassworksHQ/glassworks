/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyxl

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import dev.glassworks.manage.LogSource
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import dev.glassworks.AppParts
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.AppComponents
import dev.glassworks.AdminReceiver
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.update.UpdateInstallReceiver
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.PaneFiles
import dev.glassworks.TimerOverlay
import dev.glassworks.EdgeGlowOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.bluetoothproxy.AndroidProxyRadio
import dev.glassworks.bluetoothproxy.BluetoothProxyDefinition
import dev.glassworks.bluetoothproxy.BluetoothProxyPage
import dev.glassworks.diagnostics.DiagnosticsDefinition
import dev.glassworks.diagnostics.DiagnosticsPane
import dev.glassworks.auth.SignInServer
import dev.glassworks.device.DeviceHost
import dev.glassworks.frame.Input
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.AppManage
import java.io.File
import dev.glassworks.notifications.HaImages
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationScreen
import dev.glassworks.notifications.NotificationSounds
import dev.glassworks.notifications.NotificationsDefinition
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.NotificationsPane
import dev.glassworks.video.VideoHub
import dev.glassworks.video.VideoWiring
import dev.glassworks.notifications.NotificationsPrefs
import dev.glassworks.speaker.SendspinDefinition
import dev.glassworks.speaker.SendspinPane
import dev.glassworks.speaker.MusicHub
import dev.glassworks.speaker.MusicWiring
import dev.glassworks.edge.EdgeLights
import dev.glassworks.timers.TimersPane
import dev.glassworks.assist.AssistDefinition
import dev.glassworks.assist.AssistPane
import dev.glassworks.assist.SpeakerMedia
import dev.glassworks.voice.VoiceEngine
import dev.glassworks.voice.VoiceEvent
import dev.glassworks.assist.VoiceLevels
import dev.glassworks.assist.VoicePrefs
import dev.glassworks.assist.VoiceShowing
import dev.glassworks.assist.VoiceUi
import dev.glassworks.assist.chime
import dev.glassworks.assist.wakeChime
import dev.glassworks.shellyxl.frame.ShellyXlFrame

/**
 * The Shelly Wall Display XL app's parts ([AppParts]): the generic app's (frames/generic-android/android, GenericParts)
 * without the camera, which the XL doesn't have. Assist with its timers and Sendspin, notifications, the Bluetooth
 * proxy and diagnostics; the frame adds its relay pane ([dev.glassworks.shellyxl.frame.ShellyXlFrame]). The Bluetooth
 * proxy takes the adapter's MAC from the frame agent (`bluetooth-address`), as on the S1.
 */
class ShellyXlParts : AppParts {

    /** The notifications pane's state, for the overlay and the settings page (#118). */
    val notifications = NotificationsHub()

    /** The video pane's state, for the player over the dashboard and the settings page. */
    val video = VideoHub()

    /** What the music pane plays, for its audio halo over the dashboard. */
    val music = MusicHub()

    /** What the voice overlay shows. Main thread. */
    var voiceUi = VoiceUi()

    /** One thread for settings work that must keep its order off the main thread (Music's volume). */
    private val settingsWorker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "gw-settings").apply { isDaemon = true } } }

    /** In the S1 app's order (S1Panes): voice, music, notifications, the Bluetooth proxy, then the frame's (the relay), and diagnostics. */
    override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>): List<PaneDefinition> {
        val notify = NotificationsDefinition(
            paneFile(context, "notifications"), notifications,
            nodeName = { runtime.device?.nodeName },
            now = SystemClock::elapsedRealtime,
        )
        // The adapter's MAC from the frame's agent (`bluetooth-address`): Android hides it from apps. Without the agent,
        // Home Assistant keys the proxy on the ESPHome MAC (AdapterMac).
        val bluetoothProxy = BluetoothProxyDefinition(
            paneFile(context, "bluetooth-proxy"), AndroidProxyRadio(context),
            readAdapterMac = runtime.frame.agent::bluetoothAddress, page = ::BluetoothProxyPage,
        )
        return listOf(AssistDefinition(paneFile(context, "assist")), SendspinDefinition(paneFile(context, "sendspin"), settingsWorker::execute), notify, VideoWiring.definition(paneFile(context, "video"), video) { runtime.device?.nodeName }, bluetoothProxy) +
            frameDefinitions + DiagnosticsDefinition(paneFile(context, "diagnostics"))
    }

    /** The timers (12 dp), the notifications over them (14 dp) and the voice orb (16 dp), as in the S1 app. */
    override fun overlays(runtime: GlassworksRuntime, host: OverlayHost): List<PaneOverlay> {
        val activity = host.activity
        val timers = TimerOverlay(activity, runtime.orbs).apply {
            touch = { runtime.frame.input == Input.TOUCH }
            onDoneShown = host::hideMenu
        }
        // The edge light the timers and the audio halo share (11 dp): one light per stretch of the edge.
        val lights = EdgeLights(activity)
        timers.edgeLights = lights
        // Both Assist looks report whether they show; the timers and the screen hear one signal (either shows).
        val showing = VoiceShowing(onReveal = host::hideMenu) { showing ->
            timers.voiceShowing(showing)
            lights.spark(showing) // the halo's light yields, and its sheet closes on a wake word
            runtime.screen.voiceShowing(showing) // the screen stays on while a run shows, either look
        }
        val voice = VoiceOverlay(activity).apply {
            onCancel = { runtime.voiceCancel?.invoke() }
            onShowingChanged = showing::orb
        }
        val notes = NotificationOverlay(activity, notifications, notificationImages(activity), orbs = runtime.orbs).apply {
            screenOn = { runtime.screen.screenOn }
            input = runtime.frame.input
            onPage = host::openInPage
            onPageArea = host::placePage
            capturePage = host::capturePage
            onDoNotDisturb = { on -> NotificationsPrefs(paneFile(activity, "notifications")).doNotDisturb = on }
        }
        val listener: (NotificationsHub.State) -> Unit = { s -> host.post { notes.update(s) } }
        notifications.addListener(listener)
        notifications.onOpenList = { host.post { host.hideMenu(); notes.openList() } }
        notifications.onReveal = { host.post { host.hideMenu() } }
        // The Assist look picked on the Appearance page (#691): the orb, or Spark's edge glow. The other one hides.
        val glow = EdgeGlowOverlay(activity).apply {
            onCancel = { runtime.voiceCancel?.invoke() }
            onShowingChanged = showing::glow
        }
        val kiosk = KioskPrefs(activity)
        runtime.onVoiceUi = {
            val enabled = VoicePrefs(paneFile(activity, "assist")).overlay
            val edge = kiosk.assistLook == KioskPrefs.ASSIST_GLOW
            showing.update(voice, glow, voiceUi, enabled, edge)
        }
        // The music pane's audio halo, hidden while the video player shows anything.
        val musicCard = MusicWiring.overlay(runtime, host, music, paneFile(activity, "sendspin"), lights) { KioskPrefs(activity).overlayPick }
        return listOf(
            musicCard,
            // The player over it: the timers, a notification and the voice orb show over both.
            VideoWiring.overlay(runtime, host, video, paneFile(activity, "video"), lights = lights, onShown = musicCard::covered),
            // The shared edge light, over the player and under the halo's tab (its layer rises to 11.5 dp) and the timers.
            object : PaneOverlay {
                override val view = lights
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
            },
            object : PaneOverlay {
                override val view = timers
                override val layoutParams = timers.layoutParams()
                override fun screenChanged() = timers.refresh()
            },
            object : PaneOverlay {
                override val view = notes
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
                override fun screenChanged() = notes.update(notifications.state)
                override fun back() = notes.back()
                override fun destroy() {
                    notifications.removeListener(listener)
                    notifications.onOpenList = null
                    notifications.onReveal = null
                }
            },
            object : PaneOverlay {
                override val view = voice
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
                override fun destroy() {
                    runtime.onVoiceUi = null
                    runtime.screen.voiceShowing(false) // gone with the activity: nothing shows a run now
                }
            },
            object : PaneOverlay {
                override val view = glow
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
            },
        )
    }

    /**
     * Pictures from the panel's own HA, with the dashboard's sign-in, as in the S1 app: only when that sign-in belongs
     * to the same HA, so the token never goes to another host.
     */
    private fun notificationImages(context: Context): HaImages {
        val prefs = KioskPrefs(context)
        return HaImages(
            haBase = { prefs.haBase },
            token = token@{
                if (!HaAuth.signedIn || !FrontendUrls.sameOrigin(HaAuth.signedInBase, prefs.haBase)) return@token null
                val done = CountDownLatch(1)
                var token: String? = null
                HaAuth.accessToken(force = false) { a -> token = (a as? HaAuth.Access.Ok)?.accessToken; done.countDown() }
                done.await(10, TimeUnit.SECONDS)
                token
            },
        )
    }

    // Settings from intent extras: only a start of MainActivity itself, which takes WRITE_SECURE_SETTINGS (adb) unless
    // it is the app's own; never through the launcher alias ([LAUNCHER]), which any app can start. AppParts'
    // trustsExtras does exactly that (#409).
    // The core's own classes: this app has no older names to keep (#527).
    override val components = AppComponents(MainActivity::class.java, KioskService::class.java, AdminReceiver::class.java, UpdateInstallReceiver::class.java)

    override fun serviceStarted(context: Context, runtime: GlassworksRuntime) {
        runtime.voiceState = if (VoicePrefs(paneFile(context, "assist")).enabled) "idle" else "off"
        voiceUi = VoiceUi(runtime.voiceState)
    }

    /**
     * Each pane's settings where the other apps keep them ([PaneFiles]): `kiosk.xml`, opened through SecretFiles. The
     * relay pane, which only this app has, keeps its own file ([ShellyXlFrame.relayFile]).
     */
    override fun paneFile(context: Context, namespace: String): SharedPreferences {
        require(namespace in PANES) { "No settings file for pane '$namespace'" }
        if (namespace == RELAY) return ShellyXlFrame.relayFile(context)
        return PaneFiles.open(context, namespace)
    }

    override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage =
        AppManage(context, runtime, signIn, tokens, prefs, own = XL_MANAGE)

    /** A voice event (main thread): the overlay, the voice state and the screen follow it. */
    private fun onVoiceEvent(runtime: GlassworksRuntime, e: VoiceEvent) {
        voiceUi = voiceUi.on(e)
        try { runtime.onVoiceUi?.invoke() } catch (t: Throwable) { Log.w("Glassworks.Voice", "voice overlay failed", t) }
        if (e is VoiceEvent.Heard || e is VoiceEvent.Reply) { runtime.screen.voiceRenew(); return } // texts only, no state change
        runtime.voiceState = voiceUi.state
        // Talking to the panel counts as activity: wake the screen and keep it on until the run ends.
        val running = e !is VoiceEvent.Idle && e !is VoiceEvent.Error
        if (running) runtime.screen.wake("voice")
        runtime.screen.voiceRunning(running)
        runtime.screen.onStateChanged?.invoke()
    }

    override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> {
        val paneContext = host.paneContext
        val ctx = paneContext.context
        val prefs = KioskPrefs(ctx)
        val exec = host.exec
        val screen = runtime.screen
        val main = Handler(Looper.getMainLooper())
        val ui = { block: () -> Unit -> main.post(block); Unit }
        host.onVoicePlaying = { VoiceLevels.ttsPlaying = it }
        val assist = AssistPane(
            paneContext,
            player = host.voicePlayer,
            speaker = object : SpeakerMedia {
                override val playing get() = host.mediaPlayer.isPlaying
                override val announcing get() = host.announcing
                override fun pause() = host.mediaPlayer.pause()
                override fun resume() = host.mediaPlayer.resume()
            },
            resolveUrl = host::resolveUrl,
            wakeChime = { host.chimes().wakeChime() },
            onVoiceEvent = { e -> main.post { onVoiceEvent(runtime, e) } },
            createInput = { cfg, model, onModelChanged -> VoiceEngine(ctx, cfg, model, onModelChanged) },
        )
        val panes = listOf(
            SendspinPane(paneContext, haBase = { prefs.haBase }, hub = music),
            assist,
            TimersPane(
                paneContext,
                screen,
                schedule = { ms, action -> exec.schedule({ action() }, ms, TimeUnit.MILLISECONDS) },
                play = { host.chimes().chime() },
                silence = host::silenceChimes,
            ),
            NotificationsPane(
                paneContext, NotificationsPrefs(paneFile(ctx, "notifications")), notifications,
                screen = object : NotificationScreen {
                    override fun wake() = ui { screen.wake("notification") }
                    override fun hold() = ui { screen.hold("notification") }
                    override fun release() = ui { screen.release("notification") }
                },
                play = { sound, done ->
                    val pcm = NotificationSounds.pcm(sound)
                    if (pcm == null) done() else host.chimes().run { begin(pcm.rate, 2, 1); write(pcm.data); end(done) }
                },
                silence = host::silenceChimes,
                schedule = { ms, action -> exec.schedule({ action() }, ms, TimeUnit.MILLISECONDS) },
                haBase = { prefs.haBase },
                now = SystemClock::elapsedRealtime,
                // A screen without touch (the Mirror) can't close a card: what would stay up closes by itself (#118).
                touch = { runtime.frame.input == Input.TOUCH },
                // A critical alert plays at full volume, even muted, and the volume comes back after each sound.
                fullVolume = runtime.volume(ctx)::full,
            ),
            VideoWiring.pane(runtime, host, video, haBase = { prefs.haBase }),
        ) + runtime.frame.panes(paneContext, exec) +
            // Without Bluetooth LE the definition is CantRun, so there is no BluetoothProxyDefinition and no pane.
            runtime.paneDefinitions(ctx).filterIsInstance<BluetoothProxyDefinition>().map { it.pane(paneContext, exec) } +
            // A frame with no CPU thermal zone has no temperature entity.
            DiagnosticsPane(paneContext, runtime.frame.cpuThermalZone, runtime.frame.mayHaveBattery, runtime.engine::isContentProcess, exec)
        // Timers ride with Assist (their pane.json requires the same).
        if (assist.id in host.cantRun) return panes.filter { it !is TimersPane }
        host.cancelVoice = assist::cancel
        return panes
    }

    companion object {
        /** The launcher's and home screen's way in (AndroidManifest.xml): an alias of MainActivity with no permission. */
        const val LAUNCHER = "dev.glassworks.shellyxl.Launcher"

        /** The relay pane's id (frames/shelly-wall-display-xl/panes/relay). */
        const val RELAY = "relay"

        /** The panes this app has settings for. */
        val PANES = setOf("assist", "sendspin", "timers", "notifications", "video", "bluetooth-proxy", "diagnostics", RELAY)

        /** Manage page extras: USB ADB computer management through the frame agent, Relay log label, and root diagnostics. */
        internal val XL_MANAGE = AppManage.Own(
            diagnostics = {
                appendLine()
                appendLine("Root side:")
                for (k in listOf(
                    "ro.glassworks.frame.id", "ro.glassworks.frame.version",
                    "sys.glassworks.agent.version", "sys.glassworks.agent.source",
                    "sys.glassworks.adb.status", "sys.glassworks.adb.auth",
                    "ro.adb.secure", "service.adb.tcp.port",
                    "sys.glassworks.portal.status", "sys.glassworks.hotspot_name.status",
                    "sys.glassworks.timezone.status", "sys.glassworks.update.version",
                )) appendLine("  $k = ${AppManage.prop(k)}")
            },
            logSource = { tag -> if (tag == "Glassworks.Relay") LogSource.RELAY else null },
            usb = { context, dir, event ->
                AgentAdbComputers(File(AgentAdbComputers.PUB), File(context.filesDir, AgentAdbComputers.REQUEST), File(dir, "adb-notes.json"), event)
            },
        )
    }
}
