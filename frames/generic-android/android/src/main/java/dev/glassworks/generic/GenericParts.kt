/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.screen.ScreenReason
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
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketParts
import dev.glassworks.update.UpdateInstallReceiver
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.PaneFiles
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.bluetoothproxy.AndroidProxyRadio
import dev.glassworks.bluetoothproxy.BluetoothProxyDefinition
import dev.glassworks.bluetoothproxy.BluetoothProxyPage
import dev.glassworks.camera.CameraWiring
import dev.glassworks.diagnostics.DiagnosticsDefinition
import dev.glassworks.diagnostics.DiagnosticsPane
import dev.glassworks.auth.SignInServer
import dev.glassworks.device.DeviceHost
import dev.glassworks.device.PanelChimes
import dev.glassworks.frame.Input
import dev.glassworks.manage.AppManage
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
import dev.glassworks.assist.wakeChime

/**
 * The generic app's parts ([AppParts]): its fixed set of panes (#23), Assist with its timers and Sendspin, which
 * need a microphone and a speaker, notifications, which need nothing, the Bluetooth proxy, which needs Bluetooth LE,
 * the camera (#117), which needs a camera, and diagnostics, which needs nothing. A device without a pane's hardware
 * hides the pane (CantRun). The wiring of each pane is the S1 app's (S1Panes), with the S1's own panes left out
 * (the radio, the wall base, the time zone) and no root helper for the Bluetooth adapter's MAC. [pocketOffered]: the
 * app can also run as Glassworks Pocket (#1878), as every build but the legacy one can.
 */
class GenericParts(pocketOffered: Boolean = true) : AppParts {

    override val pocket = POCKET_PARTS.takeIf { pocketOffered }

    /** The notifications pane's state, for the overlay and the settings page (#118). */
    val notifications = NotificationsHub()

    /** The video pane's state, for the player over the dashboard and the settings page. */
    val video = VideoHub()

    /** What the music pane plays, for the dashboard controls. */
    val music = MusicHub()

    /** What the voice overlay shows. Main thread. */
    var voiceUi = VoiceUi()

    /** A tap on the assistant's question: listens for the answer. Null while no device runs. */
    @Volatile private var answerVoice: (() -> Unit)? = null

    /** One thread for settings work that must keep its order off the main thread (Music's volume). */
    private val settingsWorker by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "gw-settings").apply { isDaemon = true } } }

    /**
     * In the S1 app's order (S1Panes): voice, music, notifications, the Bluetooth proxy, then the frame's, the camera
     * and diagnostics.
     */
    override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>): List<PaneDefinition> {
        val notify = NotificationsDefinition(
            paneFile(context, "notifications"), notifications,
            nodeName = { runtime.device?.nodeName },
            now = SystemClock::elapsedRealtime,
        )
        // The adapter's MAC from the frame's agent, when it has one with `bluetooth-address`; none has today, so Home
        // Assistant keys the proxy on the ESPHome MAC (AdapterMac).
        val bluetoothProxy = BluetoothProxyDefinition(
            paneFile(context, "bluetooth-proxy"), AndroidProxyRadio(context),
            readAdapterMac = runtime.frame.agent::bluetoothAddress, page = ::BluetoothProxyPage,
        )
        return listOf(AssistDefinition(paneFile(context, "assist")), SendspinDefinition(paneFile(context, "sendspin"), settingsWorker::execute), notify, VideoWiring.definition(paneFile(context, "video"), video) { runtime.device?.nodeName }, bluetoothProxy) +
            frameDefinitions + CameraWiring.definition(context, runtime, paneFile(context, "camera")) +
            DiagnosticsDefinition(paneFile(context, "diagnostics"))
    }

    /**
     * The timers (12 dp), the notifications over them (14 dp), the voice orb (16 dp), and the camera's privacy dot
     * above the menus (30 dp), as in the S1 app.
     */
    override fun overlays(runtime: GlassworksRuntime, host: OverlayHost): List<PaneOverlay> {
        val activity = host.activity
        val timers = TimerOverlay(activity).apply {
            touch = { runtime.frame.input == Input.TOUCH }
            onDoneShown = host::hideMenu
        }
        // Shared edge state for timers, Assist and the audio controls.
        val lights = EdgeLights(activity).apply { onCover = host::coverBottom }
        timers.edgeLights = lights
        val showing = VoiceShowing(onReveal = host::hideMenu) { showing ->
            timers.voiceShowing(showing)
            lights.spark(showing) // close the audio card on a wake word
            runtime.screen.voiceShowing(showing) // the screen stays on while a run shows
        }
        val voice = VoiceOverlay(activity).apply {
            touch = { runtime.frame.input == Input.TOUCH }
            onCancel = { runtime.voiceCancel?.invoke() }
            onAnswer = { answerVoice?.invoke() }
            onShowingChanged = showing::showing
        }
        val notes = NotificationOverlay(activity, notifications, notificationImages(activity)).apply {
            screenOn = { runtime.screen.screenOn }
            input = runtime.frame.input
            onPage = host::openInPage
            onPageArea = host::placePage
            capturePage = host::capturePage
            openBlock = host::openBlock
            onMoreInfo = host::openMoreInfo
            onActivity = host::userActivity
            onDoNotDisturb = { on -> NotificationsPrefs(paneFile(activity, "notifications")).doNotDisturb = on }
        }
        lights.quietLayer = notes
        // The live badges sit below the timers' dock when they would overlap it.
        notes.onOccupied = { column, dock, live ->
            timers.card = column
            runtime.extensions?.keepClear(column, dock, live)
        }
        timers.onDockBounds = { bounds -> notes.keepClear = bounds }
        notes.onHalf = timers::beside
        timers.onDoneNeeds = { room -> notes.timerNeeds = room }
        runtime.extensions?.onRoom(notes::room)
        val listener: (NotificationsHub.State) -> Unit = { s -> host.post { notes.update(s) } }
        notifications.addListener(listener)
        notifications.onOpenList = { host.post { host.hideMenu(); notes.openList() } }
        notifications.onReveal = { host.post { host.hideMenu() } }
        runtime.onVoiceUi = {
            val enabled = VoicePrefs(paneFile(activity, "assist")).overlay
            showing.update(voice, voiceUi, enabled)
        }
        // The music controls, hidden while the video player shows anything.
        val musicCard = MusicWiring.overlay(runtime, host, music, paneFile(activity, "sendspin"), lights) { KioskPrefs(activity).overlayPick }
        return listOf(
            musicCard,
            // The player over it: the timers, a notification and Assist show over both.
            VideoWiring.overlay(runtime, host, video, paneFile(activity, "video"), lights = lights, onShown = musicCard::covered),
            // The shared edge layer sits above the player and below audio controls and timers.
            object : PaneOverlay {
                override val view = lights
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
            },
            object : PaneOverlay {
                override val view = timers
                override val layoutParams = timers.layoutParams()
                override fun screenChanged() = timers.refresh()
                // For a call the timers' pane does it (PanelEvent.CallShowing), as the chimes stop too.
                override fun makeRoom(card: Boolean, view: Boolean) = timers.makeRoom(view)
                override fun back() = timers.back()
            },
            object : PaneOverlay {
                override val view = notes
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
                override fun screenChanged() = notes.update(notifications.state)
                override fun makeRoom(card: Boolean, view: Boolean) { notes.underCall = card }
                override fun back() = notes.back()
                override fun destroy() {
                    notifications.removeListener(listener)
                    notifications.onOpenList = null
                    notifications.onReveal = null
                    runtime.extensions?.onRoom(null)
                }
            },
            object : PaneOverlay {
                override val view = voice
                override val layoutParams = FrameLayout.LayoutParams(-1, -1)
                override fun back() = voice.back()
                override fun destroy() {
                    runtime.onVoiceUi = null
                    runtime.screen.voiceShowing(false) // gone with the activity: nothing shows a run now
                }
            },
            CameraWiring.dot(runtime, activity),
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

    /** Each pane's settings where the S1 app keeps them ([PaneFiles]): `kiosk.xml`, opened through SecretFiles. */
    override fun paneFile(context: Context, namespace: String): SharedPreferences {
        require(namespace in PANES) { "No settings file for pane '$namespace'" }
        return PaneFiles.open(context, namespace)
    }

    override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage =
        AppManage(context, runtime, signIn, tokens, prefs, own = FrameAgentFactory.manageOwn(runtime.frame.agent))

    /** A voice event (main thread): the overlay, the voice state and the screen follow it. */
    private fun onVoiceEvent(runtime: GlassworksRuntime, e: VoiceEvent) {
        voiceUi = voiceUi.on(e)
        try { runtime.onVoiceUi?.invoke() } catch (t: Throwable) { Log.w("Glassworks.Voice", "voice overlay failed", t) }
        if (e is VoiceEvent.Heard || e is VoiceEvent.Reply) { runtime.screen.voiceRenew(); return } // texts only, no state change
        runtime.voiceState = voiceUi.state
        // Talking to the panel counts as activity: wake the screen and keep it on until the run ends.
        val running = e !is VoiceEvent.Idle && e !is VoiceEvent.Error
        if (running) runtime.screen.wake(ScreenReason.VOICE)
        runtime.screen.voiceRunning(running)
        runtime.screen.onStateChanged?.invoke()
    }

    override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> {
        val chimes = PanelChimes(host)
        val paneContext = host.paneContext
        val ctx = paneContext.context
        val prefs = KioskPrefs(ctx)
        val exec = host.exec
        val screen = runtime.screen
        val main = Handler(Looper.getMainLooper())
        val ui = { block: () -> Unit -> main.post(block); Unit }
        host.onVoicePlaying = { VoiceLevels.ttsPlaying = it }
        val speakerPane = SendspinPane(paneContext, haBase = { prefs.haBase }, hub = music)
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
            wakeChime = { sound -> chimes.wake.wakeChime(sound) },
            onVoiceEvent = { e -> main.post { onVoiceEvent(runtime, e) } },
            createInput = { cfg, words, onWordsChanged -> VoiceEngine(ctx, cfg, words, onWordsChanged) },
            maxWakeWords = runtime.frame.maxWakeWords,
            homeAssistant = host.homeAssistant,
            ownPlayers = { speakerPane.playerIds },
        )
        answerVoice = { exec.execute { assist.answer() } }
        host.onStop { answerVoice = null; assist.close() }
        val panes = listOf(
            speakerPane,
            assist,
            TimersPane(
                paneContext,
                screen,
                schedule = { ms, action -> exec.schedule({ action() }, ms, TimeUnit.MILLISECONDS) },
                play = { heard -> assist.timerChime(chimes.timer, heard) },
                silence = chimes.timer::cancel,
            ).also { assist.wakeWordTaken = it::dismissByWakeWord },
            NotificationsPane(
                paneContext, NotificationsPrefs(paneFile(ctx, "notifications")), notifications,
                screen = object : NotificationScreen {
                    override fun wake() = ui { screen.wake(ScreenReason.NOTIFICATION) }
                    override fun hold() = ui { screen.hold(ScreenReason.NOTIFICATION) }
                    override fun release() = ui { screen.release(ScreenReason.NOTIFICATION) }
                    override fun stayReadable(on: Boolean) = ui { screen.stayReadable(ScreenReason.NOTIFICATION, on, keepOn = false) }
                },
                play = { sound, done ->
                    val pcm = NotificationSounds.pcm(sound)
                    if (pcm == null) done() else chimes.notification.run { begin(pcm.rate, 2, 1); write(pcm.data); end(done) }
                },
                silence = chimes.notification::cancel,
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
            listOfNotNull(CameraWiring.pane(runtime, host)) +
            // A frame with no CPU thermal zone (any device here) has no temperature entity.
            DiagnosticsPane(paneContext, runtime.frame.cpuThermalZone, runtime.frame.mayHaveBattery, runtime.engine::isContentProcess, exec)
        // Timers ride with Assist (their pane.json requires the same).
        if (assist.id in host.cantRun) return panes.filter { it !is TimersPane }
        host.cancelVoice = assist::cancel
        return panes
    }

    companion object {
        /** The launcher's and home screen's way in (AndroidManifest.xml): an alias of MainActivity with no permission. */
        const val LAUNCHER = "dev.glassworks.generic.Launcher"

        /** Glassworks Pocket's way in from the launcher (AndroidManifest.xml), off until someone picks it. */
        const val POCKET = "dev.glassworks.generic.Pocket"

        /** What this app declares for Pocket, in every build but the legacy one ([GenericApp.pocket]). */
        internal val POCKET_PARTS = PocketParts(PocketActivity::class.java, panelEntry = LAUNCHER, pocketEntry = POCKET)

        /** The panes this app has settings for. */
        val PANES = setOf("assist", "sendspin", "timers", "notifications", "video", "bluetooth-proxy", "camera", "diagnostics")
    }
}
