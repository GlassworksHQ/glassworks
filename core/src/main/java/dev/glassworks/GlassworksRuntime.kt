package dev.glassworks

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.glassworks.engine.Engine
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Input
import dev.glassworks.frame.NamedBy
import dev.glassworks.manage.ManagePage
import dev.glassworks.manage.PanelCode
import dev.glassworks.pane.CantRun
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.platform.AppBuild
import dev.glassworks.platform.HttpsTrust
import dev.glassworks.platform.Platform
import dev.glassworks.screen.PresenceRelay
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.device.DeviceHost
import dev.glassworks.device.PanelDevice
import dev.glassworks.update.ReleaseLine
import dev.glassworks.assist.OrbBakes

/**
 * The [Glassworks] an app runs: what its components hand each other while the process runs. The app owns
 * the one instance and gives it its engine and its parts ([app]): its panes, where their settings live, its
 * activity and its Manage page.
 */
class GlassworksRuntime(
    /** The device this app runs on, made once with the runtime: the S1's, or the generic one (KioskApp). */
    override val frame: Frame,
    /** The APK's build ([KioskApp.build]): its version, for everything that reports or compares it. */
    override val build: AppBuild,
    /** The web engine that shows the dashboard, made by the app (GeckoView for the S1, KioskApp). */
    override val engine: Engine,
    /** What the app adds: its panes, where their settings live, its activity and its Manage page. */
    val app: AppParts,
    /** The frame whose panes join the app's ([paneDefinitions]): [frame] in the app. Tests pass a fake one. */
    private val paneFrame: Frame = frame,
    /** The app's own releases, for its updates (#23). Required: an app that left it out would update to another app's APK. */
    override val releases: ReleaseLine,
) : Glassworks {
    init {
        // Before any component opens a connection: Android 6-7.0 lack the root GitHub's downloads chain to (#456).
        // install() never throws: a failure leaves HTTPS as the system has it, and the app starts.
        HttpsTrust.install()
            .onSuccess { if (it) Log.i(TAG, "HTTPS: added ${HttpsTrust.roots.size} root(s) the system store lacks") }
            .onFailure { Log.w(TAG, "HTTPS: couldn't add the bundled roots; downloads from hosts on them will fail", it) }
    }

    override val presence = PresenceRelay(frame.presence)

    override val screen = ScreenPolicy(
        presence, frame.light, app.components.admin, settings = ::KioskPrefs,
        logTag = "Glassworks.Screen", wakeLockTag = "glassworks:wake", sleepMode = frame.sleepMode,
        screenButton = frame.screenButton,
    ).also { screen -> presence.onArrival = screen::arrived }

    private var definitions: List<PaneDefinition>? = null

    override val orbs = OrbBakes()

    private var masterVolume: dev.glassworks.audio.MasterVolume? = null

    override fun volume(context: Context): dev.glassworks.audio.MasterVolume = synchronized(this) {
        masterVolume ?: dev.glassworks.audio.MasterVolume.of(context).also { masterVolume = it }
    }

    /**
     * The app's panes in the order the settings list them, with the frame's among them, made once. A pane the
     * frame lacks the hardware for is [CantRun].
     */
    override fun paneDefinitions(context: Context): List<PaneDefinition> = synchronized(this) {
        definitions ?: run {
            val ctx = context.applicationContext
            app.paneDefinitions(ctx, this, paneFrame.paneDefinitions(ctx)).map { CantRun.unless(it, frame.provides) }
        }.also { definitions = it }
    }

    /** The frame's screen takes a tap: read once, when setup first asks (a binder call). */
    private val touch by lazy { frame.input == Input.TOUCH }

    @Volatile override var cameraLeaving = false
    @Volatile override var onCameraLeaving: (() -> Unit)? = null

    @Volatile override var panes: List<Pane> = emptyList()

    @Volatile override var discovery: HaDiscovery? = null

    /** Made on first use (the activity's or the service's), which starts its timeout; on the main thread's handler. */
    override val afterFirstFrame: AfterFirstFrame by lazy {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        AfterFirstFrame(
            schedule = { delayMs, task -> main.postDelayed(task, delayMs) },
            log = { Log.i(TAG, it) },
            warn = { msg, e -> Log.w(TAG, msg, e) },
            now = android.os.SystemClock::uptimeMillis,
        )
    }

    @Volatile override var commandSink: ((Intent) -> Unit)? = null

    /** Set while KioskService runs: the ESPHome device, for the Manage page's status. */
    @Volatile var device: PanelDevice? = null

    override fun homeAssistantConnected(): Boolean = device?.homeAssistantConnected() == true

    override fun docked(): Boolean? = device?.docked()

    override val panelCode = PanelCode()

    override val dashboardAccount = dev.glassworks.auth.DashboardAccount({ dev.glassworks.auth.HaAuth.stored }, dev.glassworks.auth.HaAuth::askAccount)

    @Volatile override var voiceState: String = "off"

    override var onVoiceUi: (() -> Unit)? = null

    @Volatile override var voiceCancel: (() -> Unit)? = null

    override fun managePage(context: Context, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage =
        app.managePage(context, this, signIn, tokens, prefs)

    override val components get() = app.components

    override fun paneFile(context: Context, namespace: String) = app.paneFile(context, namespace)

    /** The app's panes for the panel's device ([PanelDevice]), in order. */
    fun devicePanes(host: DeviceHost): List<Pane> = app.devicePanes(this, host)

    private companion object {
        const val TAG = "Glassworks"

        /** The home role dialog's request code (it needs a result, which nothing reads: the step reads the role). */
        const val HOME_REQUEST = 4031
    }
}

/** The runtime the app runs, with its parts ([GlassworksRuntime.app]), for Android entry points that start them. */
val Context.glassworksRuntime: GlassworksRuntime get() = glassworks as GlassworksRuntime
