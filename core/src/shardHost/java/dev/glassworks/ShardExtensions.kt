/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.graphics.RectF
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.pane.DoNotDisturb
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.screen.ScreenReason
import dev.glassworks.shards.FullScreens
import dev.glassworks.shards.HaArtwork
import dev.glassworks.shards.HaMediaPlayers
import dev.glassworks.shards.HaPeers
import dev.glassworks.shards.IdleDisplay
import dev.glassworks.shards.ShardCameraClaim
import dev.glassworks.shards.ShardMicrophone
import dev.glassworks.shards.ShardOverlays
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardPanel
import dev.glassworks.shards.ShardServices
import dev.glassworks.shards.ShardVolume
import dev.glassworks.shards.TouchGestures
import dev.glassworks.shards.WakeTouch
import dev.glassworks.shards.roomLight

/**
 * What every build that runs shards gives the panel, wherever their code comes from: the panes, the overlays above the
 * dashboard, the idle screensaver, the shards' own settings sections. The GitHub builds' [panes] are the installed
 * shards ([InstalledShards], src/withShards); the Google Play build's are the official shards compiled into it
 * (src/play, #2483). Each says how its Shards page, factory reset and Manage page go.
 */
internal abstract class ShardExtensions(protected val runtime: Glassworks) : PanelExtensions {
    /** Tells the running device's panes of a call on the screen. */
    @Volatile private var tellCall: (Boolean) -> Unit = {}
    protected val overlays = ShardOverlays {
        runtime.screen.intercom.show(it)
        tellCall(it)
    }
    private val fullScreens = FullScreens()
    @Volatile protected var active: List<ShardPane> = emptyList()
    @Volatile private var microphone: ShardMicrophone? = null
    @Volatile private var panel: ShardPanel? = null

    /** The panel's own UI for its shards (#2489), made on first use: nothing listens until a shard asks. */
    private fun panel(context: Context): ShardPanel = synchronized(this) {
        panel ?: run {
            val app = context.applicationContext ?: context
            val screen = runtime.screen
            val homeAssistant = { url: String? ->
                val base = KioskPrefs(app).haBase
                dev.glassworks.auth.FrontendUrls.sameOrigin(url, base) && !dev.glassworks.auth.FrontendUrls.isAuthorizePage(url, base)
            }
            ShardPanel(
                screen = object : ShardPanel.Screen {
                    override val on get() = screen.screenOn
                    override val near get() = screen.near
                    override val roomLight get() = screen.roomLight
                    override val hasPresence get() = runtime.frame.presence != null
                    override fun addListener(l: () -> Unit) = screen.addListener(l)
                    override fun removeListener(l: () -> Unit) = screen.removeListener(l)
                    override fun wakeFor(reason: String) = screen.wakeFor(ScreenReason.shard(reason))
                    override fun endWake(reason: String) = screen.endWake(ScreenReason.shard(reason))
                },
                voiceState = { runtime.voiceState },
                ownHomeAssistant = homeAssistant,
                dashboards = {
                    val list = dev.glassworks.dashboard.Dashboards.latest
                        ?: dev.glassworks.dashboard.DashboardOptions.parse(KioskPrefs(app).dashboardsJson).orEmpty()
                    list.map { it.urlPath }
                },
                microphoneHeld = { microphone?.holding?.holder != null },
                urgentFromAnother = { id -> overlays.urgentShowing(id) },
                urgentShowing = { overlays.urgentShowing() },
                fullScreenShowing = { fullScreens.showing },
                cardAt = { x, y -> overlays.cardAt(x, y) || overlays.guards(x, y) },
            ).also { panel = it }
        }
    }

    // A shard that's on and declares the camera can use it only with Android's permission (#2493); never asked for on a
    // frame without a camera, where the claim is unavailable anyway.
    override fun permissions(): List<String> =
        if (dev.glassworks.frame.Capability.CAMERA in runtime.frame.provides && active.any { it.usesCamera }) {
            listOf(android.Manifest.permission.CAMERA)
        } else {
            emptyList()
        }

    override fun voiceChanged(state: String) {
        panel?.voiceChanged(state)
    }

    /** The panes of the shards that are on, made with [services]; ready to start. */
    protected abstract fun run(context: Context, services: ShardServices): List<ShardPane>

    /** Shard [id] started: what the build keeps of that. */
    protected abstract fun started(context: Context, id: String)

    override fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?, homeAssistant: HomeAssistantLink): List<Pane> {
        val app = context.context
        tellCall = { context.emit(dev.glassworks.pane.PanelEvent.CallShowing(it)) }
        return run(
            app,
            ShardServices(
                app, identity,
                publishStates = context.publishStates,
                entitiesChanged = context.entitiesChanged,
                sendEvent = context.sendEvent,
                emit = context.emit,
                overlays = overlays,
                microphone = ShardMicrophone(voice).also { microphone = it },
                panel = panel(app),
                camera = ShardCameraClaim { dev.glassworks.pane.SharedCamera.current },
                started = { id -> started(app, id) },
                volume = ShardVolume(runtime.volume(app)),
                peers = { id -> HaPeers(id) },
                entities = entityList,
                fullScreens = fullScreens,
                mediaPlayers = HaMediaPlayers(homeAssistant, { picture, out, wanted -> HaArtwork.fetch(KioskPrefs(app).haBase, picture, out, wanted) }),
            ),
        ).also { active = it }
    }

    override fun forget(stopped: List<Pane>) {
        if (active === stopped) active = emptyList()
    }

    /** Home Assistant's entities for the shards' entity pickers, read only when a settings page asks. */
    private val entityList by lazy { dev.glassworks.shards.ShardEntityList.signedIn() }

    /** Shard [id]'s status line now (#2492), for the Shards page: none unless it's running. */
    protected fun statusOf(id: String) = active.firstOrNull { it.shardId == id }?.statusLine

    /** Builds a [dev.glassworks.manage.ShardDiagnostic] for shard [id] combining manifest metadata with live status/diagnostics. */
    protected fun shardDiagnostic(
        id: String, name: String, version: String, enabled: Boolean, uses: List<String>,
    ): dev.glassworks.manage.ShardDiagnostic {
        val pane = active.firstOrNull { it.shardId == id }
        val line = pane?.statusLine
        val snap = pane?.diagnosticsSnapshot
        fun stateWord(s: dev.glassworks.shard.ShardStatus.State) = when (s) {
            dev.glassworks.shard.ShardStatus.State.OK -> "ok"
            dev.glassworks.shard.ShardStatus.State.WORKING -> "working"
            dev.glassworks.shard.ShardStatus.State.PROBLEM -> "problem"
        }
        return dev.glassworks.manage.ShardDiagnostic(
            id = id,
            name = name,
            version = version,
            installed = true,
            enabled = enabled,
            running = pane?.isRunning == true,
            uses = uses,
            statusState = line?.let { stateWord(it.state) },
            statusText = line?.text,
            snapshot = snap?.let {
                dev.glassworks.manage.ShardDiagnostic.Snapshot(
                    schemaVersion = it.schemaVersion,
                    state = stateWord(it.state),
                    summary = it.summary,
                    fields = it.fields,
                    updatedAtMs = it.updatedAtMs,
                    truncated = it.truncated,
                )
            },
        )
    }

    private var tellRoom: ((android.util.Size?, Boolean) -> Unit)? = null
    private var cardRoom: android.util.Size? = null

    override fun onRoom(tell: ((card: android.util.Size?, corner: Boolean) -> Unit)?) {
        tellRoom = tell
        overlays.onRoom = { cardRoom = it; room() }
        room()
    }

    private fun room() { tellRoom?.invoke(cardRoom, fullScreens.showing) }

    override fun keepClear(column: RectF?, dock: RectF?, live: RectF?) = overlays.keepClear(column, dock, live)

    override fun screensavers() = active.mapNotNull { it.screensaver?.let { host -> host.id to host.name } }
    override fun settings() = active.mapNotNull { it.section() }

    override fun attach(root: FrameLayout, covered: () -> Boolean, hideMenu: () -> Unit, page: PanelExtensions.Page?, idleCovered: () -> Boolean): PanelExtensions.Layer =
        ShardLayer(root, covered, hideMenu, page, idleCovered)

    private inner class ShardLayer(
        private val root: FrameLayout, private val covered: () -> Boolean, hideMenu: () -> Unit, private val page: PanelExtensions.Page?,
        private val idleCovered: () -> Boolean,
    ) : FrameLayout(root.context), PanelExtensions.Layer {
        private val shardPanel = panel(root.context)
        private val touch = WakeTouch()
        private var display: IdleDisplay? = null
        private var idleView: dev.glassworks.shards.IdleView? = null
        private var saverCovers = false
        private var covering = false

        /** The page stops drawing under the screensaver and under a shard's full screen, also from one to the other. */
        private fun cover() {
            val now = saverCovers || fullScreens.showing
            if (now == covering) return
            covering = now
            page?.setCovered(now)
        }

        init {
            elevation = ELEVATION_DP * resources.displayMetrics.density
            root.addView(this, LayoutParams(-1, -1))
            overlays.input = runtime.frame.input
            overlays.attach(this, {
                ShardOverlays.androidQuiet(context) || runtime.panes.any { it is DoNotDisturb && it.doNotDisturb }
            }, { runtime.screen.wake(ScreenReason.SHARD) }, { hideMenu(); shardPanel.cameInFront() })
            overlays.onUrgent = { page?.setUrgent(it) }
            overlays.onOverMenu = { elevation = (if (overlays.overMenu) OVER_MENU_DP else ELEVATION_DP) * resources.displayMetrics.density }
            shardPanel.page = page
            shardPanel.covered = covered
            fullScreens.attach(root) {
                if (fullScreens.showing) {
                    display?.leave()
                    shardPanel.cameInFront()
                } else {
                    display?.resume()
                }
                cover()
                room()
            }
        }

        private var guarded = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) guarded = overlays.guards(event.x, event.y)
            return guarded || super.dispatchTouchEvent(event)
        }

        override val screensaverShowing: Boolean get() = display?.showing == true
        override val coversScreen: Boolean get() = overlays.stageShowing || fullScreens.showing
        override val urgentShowing: Boolean get() = overlays.urgentShowing()
        override val hidesBelow: Float? get() = if (overlays.stageShowing) z else if (fullScreens.showing) FullScreens.ELEVATION_DP * resources.displayMetrics.density else null
        override val overMenu: Boolean get() = overlays.overMenu
        override fun menuShowing(showing: Boolean) = overlays.menuShowing(showing)
        override fun takesTapOverIdle(x: Float, y: Float) = idleView?.takesTap(x, y) == true

        override fun bindIdle(prefs: KioskPrefs) {
            // One of its settings changed, from Manage say: a screensaver that's up comes back as it's set now.
            val shown = display?.takeIf { it.showing }?.idleFor
            dismiss()
            val id = prefs.screensaver
            idleView = page?.let { dev.glassworks.shards.IdleView(prefs, it) }
            display = if (id.isEmpty()) null else IdleDisplay(
                root, { active.firstOrNull { it.shardId == id }?.screensaver },
                prefs.screensaverSec.coerceAtLeast(1) * 1000L,
                covered = { childCount > 0 || idleCovered() },
                woken = { runtime.screen.userActivity() },
                coversPage = { saverCovers = it; cover() },
                replaced = { fullScreens.showing },
                above = { layer -> idleView?.open(layer) },
            )
            runtime.screen.saverShowing = { screensaverShowing }
            runtime.screen.onIdle = display?.let { it::idle }
            shown?.let { display?.idle(it) }
        }

        override fun pause() {
            runtime.screen.onIdle = null
            runtime.screen.saverShowing = { false }
            dismiss()
            display = null
        }

        override fun dismiss() { display?.dismiss() }
        override fun consume(action: Int) = touch.consume(action) { display?.dismiss() == true }
        override fun back() = overlays.back() || fullScreens.back()
        override fun languageChanged() { overlays.languageChanged() }
        override fun locationChanged(url: String?) = shardPanel.locationChanged(url)
        override fun touched(ev: MotionEvent, dashboard: Boolean) = shardPanel.touched(ev, area, dashboard)
        private val area = { TouchGestures.Area(root.width, root.height, resources.displayMetrics.density) }

        override fun detach() {
            overlays.detach(this)
            fullScreens.detach(root)
            // Only if no newer layer took over: a shard's controls then refuse until the activity is back.
            if (shardPanel.covered === covered) {
                shardPanel.page = null
                shardPanel.covered = { true }
            }
        }
    }

    private companion object {
        const val ELEVATION_DP = 8f

        /** Over the settings menu (24 dp), under a critical alert (28 dp) and the camera's dot (30 dp). */
        const val OVER_MENU_DP = 25f
    }
}
