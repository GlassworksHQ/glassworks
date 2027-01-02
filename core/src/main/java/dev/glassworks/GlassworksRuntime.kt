/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.glassworks.engine.Engine
import dev.glassworks.frame.Frame
import dev.glassworks.frame.SleepMode
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Input
import dev.glassworks.frame.NamedBy
import dev.glassworks.manage.ManagePage
import dev.glassworks.manage.PanelCode
import dev.glassworks.pane.CantRun
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SetupStep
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
import dev.glassworks.setup.SetupDashboard
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.PanesStep
import dev.glassworks.setup.SetupPane
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.manage.HaSignIn
import dev.glassworks.settings.PinLock
import dev.glassworks.setup.SetupState
import dev.glassworks.setup.ShardsInSetup
import dev.glassworks.setup.ShardsStep
import dev.glassworks.setup.ThisDeviceStep
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import dev.glassworks.update.UpdateManager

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
        presence, frame.light, app.components.admin,
        settings = { context ->
            KioskPrefs(context).apply {
                if (frame.sleepMode == SleepMode.BACKLIGHT_OFF) migrateManualBrightness()
            }
        },
        logTag = "Glassworks.Screen", wakeLockTag = "glassworks:wake", sleepMode = frame.sleepMode,
        screenButton = frame.screenButton,
    ).also { screen -> presence.onArrival = screen::arrived }

    private var definitions: List<PaneDefinition>? = null

    private var masterVolume: dev.glassworks.audio.MasterVolume? = null

    override fun volume(context: Context): dev.glassworks.audio.MasterVolume = synchronized(this) {
        masterVolume ?: dev.glassworks.audio.MasterVolume.of(context).also { masterVolume = it }
    }

    override val extensions: PanelExtensions? = panelExtensions(this)

    /**
     * The app's panes in the order the settings list them, with the frame's among them, made once. A pane the
     * frame lacks the hardware for is [CantRun].
     */
    override fun paneDefinitions(context: Context): List<PaneDefinition> = synchronized(this) {
        definitions ?: run {
            val ctx = context.applicationContext
            migrateDeviceSteps(ctx)
            app.paneDefinitions(ctx, this, paneFrame.paneDefinitions(ctx)).map { CantRun.unless(it, frame.provides) }
        }.also { definitions = it }
    }

    /** No switch when the frame lacks a microphone or speaker, even if voice is on in the settings. */
    fun voiceSwitch(context: Context): PaneSwitch? =
        paneDefinitions(context).firstOrNull { it.switch?.voiceAssistant == true }?.switch

    /**
     * The panes' setup steps, in order, then the device's own ([deviceSetupSteps]), for the setup screen and the setup
     * channel. The only place that reads PaneDefinition.setupSteps (FramePanesTest checks). A step setup can't take
     * (SetupFlow.usable: a clashing id or request name) is left out with an error in the log, so a bad
     * pane never stops the app from starting.
     */
    override fun setupSteps(context: Context): List<SetupStep> = setupPanes(context).flatMap { it.steps } + deviceSetupSteps(context)

    private var deviceSteps: List<SetupStep>? = null

    @Volatile override var restartAfterSetup = false

    private var shardsInSetup: ShardsInSetup? = null

    override fun setupShards(context: Context): ShardsInSetup? = synchronized(this) {
        val host = extensions.takeIf { touch } ?: return null
        val ctx = context.applicationContext
        shardsInSetup ?: SetupPrefs(ctx).let { kept ->
            ShardsInSetup({ host.offers(ctx) }, { id, done -> host.installAndEnable(ctx, listOf(id), done) }, { kept.extrasOutcome }, { kept.extrasOutcome = it },
                answered = { kept.extrasAnswered }, markAnswered = { kept.extrasAnswered = true })
        }.also { shardsInSetup = it }
    }

    /** The frame's screen takes a tap: read once, when setup first asks (a binder call). */
    private val touch by lazy { frame.input == Input.TOUCH }

    /**
     * The official shards this panel can run (#1878), only on a touch screen and in an app that has shards. Then
     * this device (#403), only on a touch screen with no frame of its own (a tablet: GenericAndroid), then Silent updates
     * (#422): shown during setup whenever updates ask for a tap and there's a way to change that; then the dashboard, the
     * last thing asked before it opens. The Silent updates
     * answer is read on every ask, at most once a second, once [UpdateManager] has read the frame's root update service;
     * a new answer goes to Home Assistant at once (#666). Not on a Google Play build (#1499), which Play updates.
     */
    override fun deviceSetupSteps(context: Context): List<SetupStep> = synchronized(this) {
        deviceSteps ?: run {
            val ctx = context.applicationContext
            val prefs = KioskPrefs(ctx)
            val silent = SilentUpdates.Fresh { updates?.let { u -> u.rootService?.let { SilentUpdates.read(ctx, it) }?.also(u::noticeSilent) } }
            val updating = SilentUpdatesStep(silent, { prefs.silentUpdatesAnswered }, { prefs.silentUpdatesAnswered = true }, { touch })
                .takeIf { releases.playId == null }
            val setup = SetupPrefs(ctx)
            listOfNotNull(
                setupShards(ctx)?.let { ShardsStep(it, { setup.extrasAnswered }, { setup.extrasAnswered = true }) },
                // Not on a device a frame recognises (the Mirror): its recipe sets both, whatever input it reports.
                thisDevice(ctx, updating).takeIf { frame is GenericAndroid && frame.namedBy != NamedBy.FRAME && touch },
                updating,
                if (touch) SetupDashboard(ctx).step(this) else null,
            )
        }.also { deviceSteps = it }
    }

    /**
     * The home screen and the device admin a Kiln install grants, asked for on the tablet instead (#403): Android's home
     * role or home settings, and its "Activate device admin app?" dialog with what Glassworks wants it for.
     */
    private fun thisDevice(ctx: Context, updates: SilentUpdatesStep?): ThisDeviceStep {
        val setup = SetupPrefs(ctx)
        val admin = ComponentName(ctx, app.components.admin)
        return ThisDeviceStep(
            grants = { ThisDeviceStep.Grants(Platform.isHomeApp(ctx), GenericAndroid.adminActive(ctx)) },
            answered = { setup.thisDeviceAnswered },
            markAnswered = { setup.thisDeviceAnswered = true },
            askHome = { c -> (c as? Activity)?.let { Platform.askHome(it, HOME_REQUEST) } == true },
            askAdmin = { c ->
                runCatching {
                    val ask = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, ThisDeviceStep.ADMIN_EXPLANATION)
                    c.startActivity(if (c is Activity) ask else ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
            },
            silent = updates,
        )
    }

    /**
     * Once per install of a build with the device's own steps: a panel that was set up before never sees them, as with
     * the radio's step, nor the hint that teaches the settings corner. Runs with the pane definitions, which the app
     * makes before discovery can save a Home Assistant URL in this process.
     */
    private fun migrateDeviceSteps(ctx: Context) {
        val prefs = KioskPrefs(ctx)
        val before = { SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped) }
        if (!prefs.deviceStepsMigrated) {
            if (before()) prefs.silentUpdatesAnswered = true
            prefs.deviceStepsMigrated = true
        }
        prefs.checkCornerHint(before())
        val setup = SetupPrefs(ctx)
        if (!setup.dashboardMigrated) setup.dashboardAnswered = before()
        if (!setup.extrasMigrated) setup.extrasAnswered = before()
        if (!setup.thisDeviceMigrated) {
            if (before()) setup.thisDeviceAnswered = true
            setup.thisDeviceMigrated = true
        }
    }

    /**
     * The panes on setup's Panes step, in definition order: each card with its pane's usable steps
     * (SetupFlow.usable). A pane whose steps have no card (PaneDefinition.setupChoice) is left out with an
     * error in the log: its steps sit under Panes only while its card is on, so without a card they could
     * never be answered on the panel.
     */
    override fun setupPanes(context: Context): List<SetupPane> {
        val definitions = paneDefinitions(context)
        // The device's own steps go first, so a pane's step can't take their id or request names (CodeRabbit on #513).
        val kept = SetupFlow.usable(deviceSetupSteps(context) + definitions.flatMap { it.setupSteps }) { Log.e(TAG, it) }.toSet()
        return definitions.mapNotNull { d ->
            val steps = d.setupSteps.filter { it in kept }
            val card = d.setupChoice
            if (card == null) {
                if (steps.isNotEmpty()) Log.e(TAG, "Setup steps of pane '${d.id}' left out: it has no card on the Panes step (setupChoice)")
                null
            } else SetupPane(card, steps, d.id)
        }
    }

    private var panesStep: PanesStep? = null

    override fun panesStep(context: Context): PanesStep = synchronized(this) {
        panesStep ?: PanesStep(setupPanes(context)).also { panesStep = it }
    }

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
    @Volatile override var setupHotspot: dev.glassworks.setup.SetupHotspot? = null
    @Volatile override var wifiChange: dev.glassworks.net.WifiChange? = null
    @Volatile override var lanSetup: dev.glassworks.setup.LanSetup? = null
    @Volatile override var hotspotScan: List<dev.glassworks.setup.WifiNetwork> = emptyList()

    private val pendingCommands = PendingPanelCommands()
    override fun queuePanelCommand(command: Intent) = pendingCommands.add(command)
    internal fun takePanelCommands(apply: (Intent) -> Unit) = pendingCommands.deliver(apply)

    @Volatile override var commandSink: ((Intent) -> Unit)? = null

    @Volatile override var updates: UpdateManager? = null

    internal val restarts = PendingRestart { soon ->
        when {
            dev.glassworks.provisioning.ImprovController.busy -> PendingRestart.Wait.WIFI
            dev.glassworks.manage.ManageBackup.restoring -> PendingRestart.Wait.BACKUP
            updates?.holdsRestart(soon) == true -> PendingRestart.Wait.UPDATE
            else -> null
        }
    }

    override fun askRestart(soon: Boolean) = restarts.ask(soon)

    /** Set while KioskService runs: the ESPHome device, for the Manage page's status. */
    @Volatile var device: PanelDevice? = null

    /** The screen as the activity draws it, and the overlay that says which panel this is ([dev.glassworks.manage.PanelScreen]). */
    val panelScreen = dev.glassworks.manage.AppScreen()

    /** No APK scan before the dashboard (or setup) is on screen, including during a reload. */
    @Volatile internal var dashboardLoading = true
    internal val optimization by lazy {
        val isa = dev.glassworks.update.measuredIsa(Platform.apiLevel, Platform.processAbi) ?: return@lazy null
        dev.glassworks.update.OptimizationCheck(build.versionCode, isa, { !dashboardLoading }) { key ->
            if (frame.agent.appUpdates == null) "" else dev.glassworks.manage.AppManage.prop(key)
        }
    }

    override fun homeAssistantConnected(): Boolean = device?.homeAssistantConnected() == true

    override fun docked(): Boolean? = device?.docked()

    override val panelCode = PanelCode()

    private var pin: PinLock? = null

    override fun pinLock(context: Context): PinLock = synchronized(this) {
        pin ?: KioskPrefs(context.applicationContext).let { prefs ->
            PinLock(prefs.rawFile, wayBack = { prefs.haBase?.let { HaSignIn.isLocal(it) } == true }, home = { prefs.haBase }, log = { Log.i(TAG, it) })
        }.also { pin = it }
    }

    override val dashboardAccount = dev.glassworks.auth.DashboardAccount({ dev.glassworks.auth.HaAuth.stored }, dev.glassworks.auth.HaAuth::askAccount)

    @Volatile override var voiceState: String = "off"
        set(v) {
            val changed = field != v
            field = v
            if (changed) extensions?.voiceChanged(v)
        }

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
