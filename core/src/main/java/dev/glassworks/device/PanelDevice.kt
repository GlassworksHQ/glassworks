/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import dev.glassworks.PanelLaunch
import dev.glassworks.dock.DockWatcher
import dev.glassworks.dock.Docked
import dev.glassworks.frame.Dock
import dev.glassworks.frame.Frame
import dev.glassworks.frame.friendlyName
import dev.glassworks.frame.nodeName
import dev.glassworks.pane.CantRun
import dev.glassworks.pane.EntityRegistry
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelSignals
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.pane.forEachPane
import dev.glassworks.pane.stopAll
import dev.glassworks.platform.Platform
import dev.glassworks.screen.DimLevel
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenReason
import dev.glassworks.screen.ScreenRotation
import dev.glassworks.secrets.SecretPrefs
import java.io.IOException
import java.net.NetworkInterface
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import dev.glassworks.esphome.*
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.android.EspHomeMdns
import dev.glassworks.Glassworks
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.OAuth
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.dashboard.StableChange
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.S1Settings
import dev.glassworks.setup.SetupSignals
import dev.glassworks.update.UpdateManager
import dev.glassworks.assist.Chimes
import dev.glassworks.assist.ExoAudioPlayer
import dev.glassworks.assist.TtsPlayer
import dev.glassworks.pane.SettingsChange

/**
 * The panel as one ESPHome device for Home Assistant: native API server (port 6053), mDNS,
 * entities bound to the kiosk settings / the screen policy, a media player, and the panes the app
 * builds for it ([buildPanes], from [DeviceHost]). Owned by KioskService.
 *
 * Entity values are read from [KioskPrefs] / [screen] (thread-safe); anything touching
 * the screen or the activity is posted to the main thread. Kiosk actions (URL, reload, zoom,
 * header, restart) go to the app's activity ([AppComponents.mainActivity]) as intents, exactly like the
 * `adb am start` extras.
 */
class PanelDevice(
    context: Context,
    private val runtime: Glassworks,
    /** The app's panes for this device, in order, built from what the device gives them (AppParts.devicePanes). */
    private val buildPanes: (DeviceHost) -> List<Pane>,
    /** HelloRequest from an API client (Home Assistant discovery, HaDiscovery.onApiHello). */
    private val onApiHello: (String, java.net.InetAddress?) -> Unit,
    /** esphome-main. A test passes one it runs by hand, to choose when queued work happens. */
    private val exec: ScheduledExecutorService,
    private val mdns: MdnsAdvertiser,
    /** The API server's port. A test passes 0 for any free one. */
    private val apiPort: Int,
    /** Where the API server listens: null for every address. A test passes the loopback address it connects to (#113). */
    private val apiBindAddress: java.net.InetAddress?,
) {

    constructor(
        context: Context,
        runtime: Glassworks,
        buildPanes: (DeviceHost) -> List<Pane>,
        onApiHello: (String, java.net.InetAddress?) -> Unit = { _, _ -> },
    ) : this(
        context, runtime, buildPanes, onApiHello,
        exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "esphome-main").apply { isDaemon = true } },
        mdns = EspHomeMdnsAdvertiser(EspHomeMdns(context.applicationContext, board = runtime.frame.board)),
        apiPort = ApiServer.DEFAULT_PORT,
        apiBindAddress = null,
    )

    companion object {
        /** Home Assistant's media player on the panel, by name among the panel's players ([PanelSignals]). */
        const val SPEAKER_PLAYER = "speaker"
        /** Owner name on [PanelEvent.SpeakerClaimed] while a `media_player` announcement plays. */
        const val ANNOUNCE_OWNER = "announce"
        /** What a person does with the music ([SpeakerTurns.byHand]). */
        private val MUSIC_COMMANDS = setOf(MediaCommand.PLAY, MediaCommand.PAUSE, MediaCommand.STOP, MediaCommand.CLEAR_PLAYLIST, MediaCommand.TOGGLE)

        /**
         * The MAC for a chip [serial]. The salt is the device's identity, not branding: a new one gives every panel a new
         * MAC and HA a new device, so it keeps the old app's name (#527).
         */
        internal fun macFromSerial(serial: String): ByteArray = localMac("s1kiosk-device-mac:$serial")

        /**
         * The device's MAC that Kiln writes into the image's build.prop on a frame it flashes (the Mirror), so a
         * reflash, which wipes the app's data, keeps the same device in Home Assistant (#523).
         */
        const val IMAGE_MAC_PROP = "ro.glassworks.device.mac"

        /**
         * The same identity as [IMAGE_MAC_PROP], from an installer that can't write build.prop: Kiln's in-place install
         * on a stock framework writes this global setting over adb, with the MAC its image install would write, so a
         * device keeps one Home Assistant device whichever way Kiln installs it.
         */
        const val INSTALLER_MAC_SETTING = "glassworks_device_mac"

        /**
         * The Home Assistant device identity, and where it came from. It must survive a reinstall or a reflash, or HA
         * sees a new device with new entity ids. The first that exists wins: the [saved] one; the one the image
         * carries ([image], [IMAGE_MAC_PROP]); the Wi-Fi MAC; one derived from the chip's [serial]; one derived from
         * [androidId], which Android keeps across a reinstall of the same signed app; else [random].
         */
        internal fun pickMac(saved: String, image: String, wlan0: ByteArray?, serial: String, androidId: String?,
                             random: () -> ByteArray): Pair<String, String> {
            if (MAC_RE.matches(saved)) return saved to "saved"
            if (MAC_RE.matches(image)) return image to "build.prop"
            val (bytes, source) = when {
                wlan0 != null && wlan0.size == 6 && wlan0.any { it != 0.toByte() } &&
                    !(wlan0[0] == 2.toByte() && wlan0.drop(1).all { it == 0.toByte() }) -> wlan0 to "wlan0"
                serial.length >= 8 && serial != "unknown" -> macFromSerial(serial) to "serial"
                !androidId.isNullOrEmpty() -> localMac("glassworks-device-mac:android_id:$androidId") to "android_id"
                else -> random().copyOf(6).also { it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() } to "random"
            }
            return bytes.joinToString(":") { "%02X".format(it.toInt() and 0xFF) } to source
        }

        /**
         * The line [stableMac] logs on every start: the identity and where it came from. Kept data says whether
         * build.prop carries the same one, so a reflash can be checked from any start's log, not only the first (#574).
         */
        internal fun macLine(mac: String, source: String, image: String): String = "Device MAC $mac (" + when {
            source != "saved" || !MAC_RE.matches(image) -> source
            image == mac -> "saved, the same as build.prop"
            else -> "saved; build.prop has another, the saved one wins"
        } + ")"

        /**
         * Set to `1` in build.prop by an installer that carries the API key over a reflash ([SecretHandover], #574):
         * the fresh app then keeps its API server shut until the key comes, so Home Assistant, which still holds that
         * key, never meets a device without one and opens no re-authentication.
         */
        const val API_KEY_HANDOVER_PROP = "ro.glassworks.api_key.handover"

        /** How long the API server waits for a carried key before it starts without one (provisionable, as before). */
        const val API_KEY_WAIT_MS = 15 * 60_000L

        /** Whether the API server still waits for the key [API_KEY_HANDOVER_PROP] promises, [waitedMs] after it began. */
        internal fun waitsForKey(handover: String, hasKey: Boolean, waitedMs: Long): Boolean =
            handover == "1" && !hasKey && waitedMs < API_KEY_WAIT_MS

        private fun localMac(seed: String): ByteArray = java.security.MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray()).copyOf(6).also {
                it[0] = ((it[0].toInt() and 0xFC) or 0x02).toByte() // unicast, locally administered
            }

        /** How far apart the parts of one Home Assistant scene arrive, at most. */
        private const val SCENE_MS = 5_000L

        /** The library's logs go under the tag the docs use (`adb logcat -s Glassworks.ESPHome`). */
        const val ESPHOME_LOG_TAG = "Glassworks.ESPHome"

        init { EspHomeLog.tag = ESPHOME_LOG_TAG }

        /** Reported ESPHome version (recent, so HA doesn't treat the device as outdated). */
        const val ESPHOME_VERSION = "2026.10.2"
        /** Same flags as an ESPHome voice_assistant with a media player (Voice PE): no SPEAKER. */
        const val VOICE_FEATURES = VoiceFeature.VOICE_ASSISTANT or VoiceFeature.API_AUDIO or
            VoiceFeature.TIMERS or VoiceFeature.ANNOUNCE or VoiceFeature.START_CONVERSATION or VoiceFeature.WAKE_WORD_AUDIO
        private val MAC_RE = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")
    }

    private val ctx = context.applicationContext
    private val prefs = KioskPrefs(ctx)
    private val main = Handler(Looper.getMainLooper())
    /** Typed as the interface. The device-only parts come in through [Frame.panes]. */
    private val frame: Frame = runtime.frame
    private val screen = runtime.screen
    /** Each pane's on/off, by pane id ([dev.glassworks.pane.PaneDefinition.switch]). A pane with none always runs. */
    private val switches: Map<String, PaneSwitch> =
        runtime.paneDefinitions(ctx).mapNotNull { d -> d.switch?.let { d.id to it } }.toMap()
    /**
     * Distinct settings files owned by pane switches outside `kiosk.xml`, deduplicated by the underlying Android
     * [SharedPreferences] so listening on both [prefs] and [switches] never fires [prefListener] twice for one write.
     */
    private val extraSwitchFiles: List<SharedPreferences> = run {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SharedPreferences, Boolean>())
        seen += prefs.rawFile
        switches.values.mapNotNull { sw ->
            val raw = (sw.file as? SecretPrefs)?.raw ?: sw.file
            if (seen.add(raw)) sw.file else null
        }
    }
    /** The ids of the panes started now. esphome-main. */
    private val started = HashSet<String>()

    private var server: ApiServer? = null
    /** Guards [stopped] and the hand-over of [server] between [startServer] and [stop]. */
    private val lifecycle = Any()
    private var stopped = false
    /** The server's keys: read again when the server starts, and followed when the stored key changes (#608). */
    private val serverKeys = ServerKeys(prefs.noiseKeyStore)
    /** Read by the API server on its connection threads; replaced when voice is turned on or off. */
    @Volatile private lateinit var identity: DeviceIdentity

    /** The node name it announces, or null before it has started. The Manage page allows it as a Host header (`<name>.local`). */
    val nodeName: String? get() = if (::identity.isInitialized) identity.name else null

    /** Exactly the identity and port of the API server being advertised. */
    internal fun advertised(address: String): dev.glassworks.auth.PanelFlow.Panel? = synchronized(lifecycle) {
        val live = server?.takeUnless { stopped } ?: return null
        dev.glassworks.auth.PanelFlow.Panel(address, live.localPort, identity.macAddress, identity.friendlyName)
    }
    private lateinit var entities: List<ApiEntity>
    private lateinit var coreEntities: List<ApiEntity>
    private val voicePlayer = ExoAudioPlayer(context, "voice", AudioAttributes.USAGE_ASSISTANT)
    private val mediaPlayer = ExoAudioPlayer(context, "media", AudioAttributes.USAGE_MEDIA)

    /** Home Assistant's media player on the panel, for a shard ([PanelSignals]): it plays a URL, so no track text. */
    private val speakerPlaying = PanelSignals.Player {
        PanelSignals.Playing(when {
            mediaPlayer.isPlaying -> PanelSignals.Playing.State.PLAYING
            mediaPlayer.isPaused -> PanelSignals.Playing.State.PAUSED
            else -> PanelSignals.Playing.State.IDLE
        })
    }
    private var chimePlayer: TtsPlayer? = null
    /** The master volume: Home Assistant's *Speaker* volume and mute set it, whichever panes are on. */
    private val volume = runtime.volume(ctx)
    /** The features that add entities and react to the panel (Sendspin, voice, timers, ...); built in [initEntities]. */
    @Volatile private var panes: List<Pane> = emptyList()

    /** The shards that are on, run like panes: started after them, stopped before them. */
    @Volatile private var shards: List<Pane> = emptyList()

    /** The installed shards' own updates (#4415): an update entity each. */
    @Volatile private var shardUpdates: PanelExtensions.Updates? = null
    /**
     * App updates from GitHub Releases (docs/releasing.md); the "App update" entity. runCatching:
     * the update thread may still report while [stop] has already shut [exec] down.
     */
    private val updates = UpdateManager(ctx, runtime, channel = { prefs.updateChannel }, onListed = { shardUpdates?.listed(it) }, onChange = { post { server?.publishStates() } })
    private val speakerTurns = SpeakerTurns({ mediaPlayer.isActive }, mediaPlayer::pause, mediaPlayer::resume)
    /** The latest announcement. esphome-main. */
    private var announceGen = 0
    @Volatile private var announcing = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    /** The LAN IP last advertised over mDNS, so a new address or a reconnect re-registers. esphome-main. */
    private var advertisedIp: String? = null
    /** Watches the default network for Wi-Fi coming up or changing address. Under [lifecycle]. */
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var readvertiseTask: ScheduledFuture<*>? = null

    /** Runs [block] on esphome-main, ignoring a submission that races [stop]. */
    private fun post(block: () -> Unit) {
        runCatching { exec.execute(block) }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        post { onPrefChanged(key) }
    }
    private val screenListener: () -> Unit = { post { server?.publishStates() } }
    /** The master volume changed (here, on the Sound page, or by the volume keys): Home Assistant hears it. */
    private val volumeListener: () -> Unit = { post { applyVolume(); server?.publishStates() } }
    private val authListener: (Boolean) -> Unit = { post { checkDashboards(); server?.publishStates() } }
    private val dashboardsListener: (List<Dashboard>) -> Unit = { post { checkDashboards() } }

    /** Whether the device sits on a dock; none on a frame that never docks ([Dock.NO]). Started and stopped on the main thread. */
    private val dockWatcher: DockWatcher? =
        if (frame.dock == Dock.NO) null else DockWatcher(ctx) { docked -> post { onDock(docked) } }
    /**
     * The *Docked* sensor, in the list while [Docked.hasEntity] says so. Its state is missing (Home Assistant: unknown)
     * until the watcher's first read on the main thread, which can come after Home Assistant subscribes.
     */
    private val dockedEntity = BinarySensorEntity("docked", "Docked", deviceClass = "plug", get = { dockWatcher?.docked })

    // "Dashboard" select (docs/onboarding.md step 5): built from [appliedDashboards]; a changed
    // option list rebuilds the entity set (debounced, like the wall base) so HA re-lists it.
    @Volatile private var appliedDashboards: List<Dashboard> = emptyList()
    private var dashboardsSignIn: Long = HaAuth.signInGeneration
    private lateinit var dashboardRebuild: StableChange<List<String>>

    fun start() {
        exec.execute { startInternal() }
    }

    fun stop() {
        synchronized(lifecycle) { stopped = true }
        prefs.unregisterListener(prefListener)
        extraSwitchFiles.forEach { it.unregisterOnSharedPreferenceChangeListener(prefListener) }
        // A newer device may have set its own already.
        if (volume.onChange === volumeListener) volume.onChange = null
        screen.removeListener(screenListener)
        HaAuth.removeListener(authListener)
        HaAuth.removePersonListener(personListener)
        Dashboards.removeListener(dashboardsListener)
        // Shards first, then panes, while esphome-main still runs: the wall base's thread can still post to it.
        val shardsGone = shards
        runtime.extensions?.forget(shardsGone)
        shards = emptyList()
        val shardsInterrupted = shardsGone.stopAll()
        val gone = panes
        val interrupted = gone.stopAll() || shardsInterrupted
        panes = emptyList()
        // A newer device may have published its own already.
        if (runtime.panes === gone) runtime.panes = emptyList()
        // Each hook on its own: one that throws must not skip the others or the cleanup below.
        synchronized(stopHooks) { stopHooks.toList().also { stopHooks.clear() } }.forEach { hook ->
            try { hook() } catch (e: Exception) { EspHomeLog.w("A pane's stop hook failed: $e") }
        }
        host?.let { it.cancelVoice = null; it.onVoicePlaying = null }
        dockWatcher?.let { w -> if (Looper.myLooper() == Looper.getMainLooper()) w.stop() else main.post { w.stop() } }
        val net = synchronized(lifecycle) { netCallback.also { netCallback = null } }
        if (net != null) {
            runCatching { (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(net) }
        }
        exec.shutdownNow()
        mdns.stop()
        synchronized(lifecycle) { server.also { server = null } }?.stop()
        updates.stop()
        shardUpdates?.stop()
        PanelSignals.removePlayer(SPEAKER_PLAYER, speakerPlaying)
        voicePlayer.release()
        mediaPlayer.release()
        chimePlayer?.release()
        releaseLocks()
        // Passed on only now, so no step of the shutdown above is cut short by it.
        if (interrupted) Thread.currentThread().interrupt()
    }

    // ------------------------------------------------------------------ setup

    /**
     * Runs [block] unless [stop] has begun, and returns whether it ran. [stop] takes the same lock to
     * set [stopped], so it waits for a step that is running and then stops what that step started.
     */
    private fun unlessStopped(block: () -> Unit): Boolean = synchronized(lifecycle) {
        if (stopped) false else { block(); true }
    }

    /** esphome-main. Each step checks [stopped], so a [stop] during startup leaves nothing running. Public for tests. */
    fun startInternal() {
        if (synchronized(lifecycle) { stopped }) return
        val mac = stableMac()
        val name = frame.nodeName(mac) ?: run { EspHomeLog.w("No ESPHome node name for MAC '$mac': the device isn't announced"); return }
        frame.onNodeName(name)
        // HA keys its entry and entity unique ids by the MAC, so a new node name keeps both (docs/esphome.md#names).
        val id = DeviceIdentity(
            name = name,
            friendlyName = frame.friendlyName(),
            macAddress = mac,
            esphomeVersion = ESPHOME_VERSION,
            compilationTime = "${runtime.build.product} ${runtime.build.versionName}",
            manufacturer = frame.hardware.manufacturer,
            model = "${frame.hardware.model} (${runtime.build.product})",
            voiceFeatures = voiceFeatures(),
            // Home Assistant's "Visit" link on the device page opens the Manage page (#33).
            webserverPort = OAuth.SIGNIN_PORT,
        )
        EspHomeLog.i("ESPHome device '${id.name}' mac ${id.macAddress}, voice=${id.voiceFeatures != 0}")
        if (!unlessStopped { initEntities(id); acquireLocks() }) return
        applyVolume()
        if (!unlessStopped { volume.onChange = volumeListener }) return
        mediaPlayer.onStateChanged = {
            post { server?.publishStates() }
            PanelSignals.playerChanged()
        }
        // Under the lifecycle lock: a stop that already ran never leaves it registered, released.
        if (!unlessStopped { PanelSignals.addPlayer(SPEAKER_PLAYER, speakerPlaying) }) return
        voicePlayer.onStateChanged = {
            host?.onVoicePlaying?.invoke(voicePlayer.isPlaying)
            post { server?.publishStates() }
        }

        for ((pane, s) in switches) EspHomeLog.i("Pane $pane ${if (s.on) "on" else "off"}")
        panes.forEachPane("start") { pane -> unlessStopped { if (isOn(pane)) startPane(pane) } }
        // Shards after the panes, each guarded like one; their entities join the list once they've started.
        if (shards.isNotEmpty()) {
            shards.forEachPane("start") { shard -> unlessStopped { shard.start() } }
            unlessStopped { rebuildEntities() }
        }
        if (!unlessStopped { updates.start() }) return
        startServerWhenKeyed(SystemClock.elapsedRealtime())
        unlessStopped {
            prefs.registerListener(prefListener)
            extraSwitchFiles.forEach { it.registerOnSharedPreferenceChangeListener(prefListener) }
            // A key stored after the server started and before the listener above: no event came for it.
            post { onApiKeyPrefChanged() }
            screen.addListener(screenListener)
            HaAuth.addListener(authListener)
            HaAuth.addPersonListener(personListener)
            Dashboards.addListener(dashboardsListener)
            exec.scheduleWithFixedDelay({ checkDashboards() }, 2, 2, TimeUnit.SECONDS)
            exec.scheduleWithFixedDelay({ runCatching { followPlace(); HaAuth.personTick() }; server?.publishStates() }, 5, 5, TimeUnit.SECONDS)
            exec.schedule({ voicePlayer.warmUp(); mediaPlayer.warmUp() }, 2, TimeUnit.SECONDS)
            dockWatcher?.let { w -> ui { if (unlessStopped {}) w.start() } }
        }
        // A switch changed after its pane started and before the listener above: no event came for it. And
        // each pane that is off hears its own switch once, so it puts back what it undoes outside the app
        // (Aqara's daemon, the time zone the root helper keeps) after a restart too.
        val off = panes.filter { !isOn(it) }.mapNotNull { switches[it.id]?.key }
        for (key in (applySwitches() + off).distinct()) emit(PanelEvent.SettingChanged(key))
    }

    /** What the shards and the assistant's speaker read from Home Assistant over ESPHome. */
    private val homeAssistant = DeviceHomeAssistant()

    /**
     * The entity list Home Assistant gets at start, built without starting anything (the entity pin
     * test calls it too). esphome-main. Public for tests.
     */
    fun initEntities(identity: DeviceIdentity) {
        this.identity = identity
        val paneContext = PaneContext(
            ctx, { namespace -> runtime.paneFile(ctx, namespace) }, identity, runtime.build,
            publishStates = { post { server?.publishStates() } },
            emit = ::emit,
            entitiesChanged = { post { rebuildEntities() } },
            sendEvent = { entity, type -> post { server?.sendEvent(entity, type) } },
            fireEvent = { event -> post { server?.sendHomeAssistantEvent(event) } },
        )
        // A pane the frame lacks the hardware for (CantRun) isn't built: no entities, nothing started.
        val cantRun = runtime.paneDefinitions(ctx).filterIsInstance<CantRun>().map { it.id }.toSet()
        val host = Host(paneContext, cantRun).also { host = it }
        val devicePanes = buildPanes(host).filter { it.id !in cantRun }
        panes = devicePanes
        runtime.panes = devicePanes
        shards = runtime.extensions?.panes(
            paneContext, { this.identity }, devicePanes.firstNotNullOfOrNull { it as? VoiceMicrophone }, homeAssistant.reader(),
        ).orEmpty()
        shardUpdates = runtime.extensions?.updates(ctx, PanelExtensions.UpdatesLink(
            paneContext.publishStates, paneContext.entitiesChanged, check = { updates.onCommand(UpdateManager.CMD_CHECK) },
            busy = updates::busy, restart = { S1Settings.restartLater(runtime, ctx) },
        ))
        // The screen's entities the device can back (#476), from the facts its settings and the Manage page show;
        // every pane's on/off, also while the pane is off. Android gives the app its sensor list once, so this holds
        // until the app starts again.
        val hardware = ScreenHardware.of(frame, runtime.paneDefinitions(ctx), ctx)
        coreEntities = buildEntities(hardware).filter { hardware.backs(it.objectId) } + switches.values.map { it.entity() }
        appliedDashboards = DashboardOptions.parse(prefs.dashboardsJson).orEmpty()
        dashboardRebuild = StableChange(dashboardOptions(appliedDashboards))
        entities = assemble()
    }

    /** The entities Home Assistant gets now. Public for tests. */
    fun entityList(): List<ApiEntity> = entities

    /** The panes this device built. Public for tests. */
    fun paneList(): List<Pane> = panes

    // ------------------------------------------------------------------ dashboard select

    private fun assemble(): List<ApiEntity> {
        val own = EntityRegistry(panes).assemble(coreEntities + shardUpdates?.entities().orEmpty() + listOfNotNull(dockedEntity.takeIf { hasDockedEntity() }) + dashboardSelect(dashboardRebuild.applied()))
        if (shards.isEmpty()) return own
        // A shard's entities are in its own namespace (ShardEntities); one that still meets the panel's is left out,
        // with that shard's other entities, so a shard can never take the panel's entity list down.
        val taken = own.mapTo(HashSet()) { it.objectId }
        val fromShards = shards.flatMap { shard ->
            val list = shard.entities()
            if (list.any { it.objectId in taken }) {
                EspHomeLog.w("Shard ${shard.id.removePrefix("shard_")}'s entities clash with the panel's; left out")
                emptyList()
            } else list.also { l -> l.forEach { taken += it.objectId } }
        }
        return own + fromShards
    }

    private fun hasDockedEntity() = Docked.hasEntity(frame.dock, prefs.dockSeen)

    /** On its dock now, or null where Home Assistant has no Docked sensor ([Docked.hasEntity]) or before the first read. Any thread. */
    fun docked(): Boolean? = if (hasDockedEntity()) dockWatcher?.docked else null

    /**
     * esphome-main, from [dockWatcher]. The first dock a device reports is kept ([KioskPrefs.dockSeen]); on a device
     * that might dock ([Dock.IF_SEEN]) that adds the sensor, and Home Assistant lists the entities again.
     */
    private fun onDock(docked: Boolean) {
        if (docked && !prefs.dockSeen) {
            val had = hasDockedEntity()
            prefs.dockSeen = true
            if (!had && hasDockedEntity()) {
                EspHomeLog.i("First dock seen: adding the Docked sensor")
                rebuildEntities()
                return
            }
        }
        server?.publishStates()
    }

    private fun currentDashboardOption(list: List<Dashboard>) =
        DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, list)

    private fun dashboardOptions(list: List<Dashboard>) = DashboardOptions.options(list, currentDashboardOption(list))

    /** Fixed object_id (so the key never changes); only the options change between rebuilds. */
    private fun dashboardSelect(options: List<String>) = SelectEntity(
        "dashboard", "Dashboard", "mdi:view-dashboard", disabledByDefault = false, options = options,
        get = { currentDashboardOption(appliedDashboards) },
        set = { option ->
            val url = DashboardOptions.urlFor(option, prefs.urlSetting, prefs.settingBase, prefs.haUrl, appliedDashboards)
            if (url != null) {
                EspHomeLog.i("Dashboard select: '$option'")
                prefs.pickDashboard(url)
                toActivity { putExtra("url", url) } // saves the setting and reloads
            }
        },
    )

    /**
     * esphome-main, every 2 s and on new lists: rebuild the entity set when the option list really
     * changed and has been stable for 10 s (at most once a minute); a list change that keeps the
     * same options only updates the option → url_path mapping.
     */
    private fun checkDashboards() {
        val gen = HaAuth.signInGeneration
        if (gen != dashboardsSignIn) {
            dashboardsSignIn = gen
            appliedDashboards = emptyList()
        }
        val latest = Dashboards.latest
        val list = latest ?: appliedDashboards
        val wanted = dashboardOptions(list)
        val now = android.os.SystemClock.elapsedRealtime()
        if (wanted == dashboardRebuild.applied()) {
            if (list != appliedDashboards) adoptDashboards(list, persist = latest != null && gen == HaAuth.signInGeneration)
            dashboardRebuild.offer(wanted, now)
            return
        }
        val due = dashboardRebuild.offer(wanted, now) ?: return
        adoptDashboards(list, persist = latest != null && gen == HaAuth.signInGeneration)
        dashboardRebuild.markApplied(due, now)
        EspHomeLog.i("Dashboard options changed (${due.size}); rebuilding the entity list")
        rebuildEntities()
    }

    /** esphome-main: the entity list from the core and every pane again, given to Home Assistant. */
    private fun rebuildEntities() {
        entities = assemble()
        server?.setEntities(entities)
    }

    private fun adoptDashboards(list: List<Dashboard>, persist: Boolean) {
        appliedDashboards = list
        if (persist) prefs.dashboardsJson = DashboardOptions.toJson(list)
    }

    /**
     * Starts the API server, unless the image says the installer hands over the key and it hasn't come yet
     * ([waitsForKey]): then nothing listens or announces, and Home Assistant only retries, until the key comes or
     * [API_KEY_WAIT_MS] has passed. esphome-main.
     */
    private fun startServerWhenKeyed(since: Long) {
        if (synchronized(lifecycle) { stopped }) return
        val handover = systemProperty(API_KEY_HANDOVER_PROP)
        val waited = SystemClock.elapsedRealtime() - since
        if (waitsForKey(handover, prefs.apiEncryption, waited)) {
            if (waited == 0L) EspHomeLog.i("API server waits for the key the installer hands over (up to ${API_KEY_WAIT_MS / 60_000} min)")
            exec.schedule({ startServerWhenKeyed(since) }, 1, TimeUnit.SECONDS)
            return
        }
        if (handover == "1") {
            // startServer reads the store again, so a key handed over since this object was made is the one it uses.
            EspHomeLog.i(if (prefs.apiEncryption) "API key handed over: starting the API server with it"
                else "No API key handed over in ${API_KEY_WAIT_MS / 60_000} min: starting without one, Home Assistant may ask to re-authenticate")
        }
        startServer()
    }

    private fun startServer() {
        // The store as it is now, not as it was when this object was made: a switch's hand-over may have come since.
        val s = ApiServer(apiPort, { identity }, entities, serverKeys.forStart(), apiBindAddress)
        panes.forEachPane("bind") { it.bind(s) }
        homeAssistant.bind(s)
        s.onCommand = { post { s.publishStates() } }
        s.onClientHello = { info, addr ->
            if (ApiServer.isHomeAssistant(info)) SetupSignals.onHaHello()
            onApiHello(info, addr)
        }
        // HA subscribes only after it has added the panel: remember that (setup screen, step 2).
        s.onStatesSubscribed = { info, addr, authenticated ->
            // One that came in with a key the panel doesn't have any more is about to be closed.
            if (ApiServer.isHomeAssistant(info) && !(authenticated && !prefs.apiEncryption)) {
                if (prefs.haAdded()) EspHomeLog.i("Home Assistant has added the panel")
                SetupSignals.onHaSubscribed()
                if (authenticated) runCatching { exec.execute { (runtime.discovery?.moves ?: dev.glassworks.discovery.HomeMoves(prefs)).heldBy(addr) } }
                emit(PanelEvent.HomeAssistantSubscribed(addr, authenticated))
            }
        }
        s.onTimeZone = { zone -> emit(PanelEvent.HomeAssistantTimeZone(zone)) }
        // A provisioned (or cleared) key changes the mDNS TXT records; re-register after the
        // unregistration has gone out so the name doesn't collide with our own old record.
        s.onKeyActivated = { post { readvertise() } }
        try {
            s.start()
        } catch (e: IOException) {
            EspHomeLog.w("Cannot listen on $apiPort: ${e.message}; retrying in 10 s")
            exec.schedule({ if (server == null) startServer() }, 10, TimeUnit.SECONDS)
            return
        }
        // stop() may have run while this start was in flight: then the server must not outlive it.
        val kept = unlessStopped {
            server = s
            advertisedIp = ipAddress()
            mdns.start(identity, s.localPort, encrypted = s.keyed, provisionable = s.provisionable)
            watchNetwork()
        }
        if (!kept) s.stop()
    }

    private fun watchNetwork() {
        if (netCallback != null) return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = post { onNetworkChanged() }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = post { onNetworkChanged() }
            // Below Android 7 it hears of every network: one the panel doesn't use changes nothing.
            override fun onLost(network: Network) = post { if (ipAddress() == null) advertisedIp = null }
        }
        if (runCatching { Platform.registerDefaultNetworkCallback(cm, cb) }.isSuccess) netCallback = cb
    }

    /** Re-advertises mDNS when Wi-Fi comes up or the panel's LAN address changes. esphome-main. */
    internal fun onNetworkChanged() {
        if (synchronized(lifecycle) { stopped } || server == null) return
        val ip = ipAddress() ?: return
        if (ip == advertisedIp) return
        advertisedIp = ip
        EspHomeLog.i("mDNS: LAN address changed; re-advertising")
        readvertise()
    }

    private fun readvertise() {
        val s = server ?: return
        readvertiseTask?.cancel(false)
        mdns.stop()
        readvertiseTask = runCatching {
            exec.schedule({
                // Like the first registration in startServer(): never once stop() has begun.
                unlessStopped {
                    if (server === s) {
                        advertisedIp = ipAddress()
                        mdns.start(identity, s.localPort, encrypted = s.keyed, provisionable = s.provisionable)
                    }
                }
            }, 1500, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    /** Key changed in the panel settings (adb extras): apply it unless it is the one HA just provisioned. */
    private fun onApiKeyPrefChanged() {
        val k = prefs.effectiveApiKey()
        if (!serverKeys.follow(k, server)) return
        EspHomeLog.i(if (k == null) "API key removed in the panel settings" else "API key set in the panel settings (fingerprint ${NoiseKeys.fingerprint(k)})")
    }

    /**
     * The panel starts afresh for another Home Assistant ([KioskPrefs.endPlace]): its connections closed with the key; the
     * browsers, apps and idle set-up pages let in for it go too, and what's on the panel from it. Manage's once it is up.
     */
    private fun followPlace() {
        if (!prefs.placeEnded) return
        if (!prefs.placeFollowed) {
            onApiKeyPrefChanged()
            server?.closeConnections() // one without a key too, which no change of key ends
            SetupSignals.placeEnded()
            Dashboards.clear()
            appliedDashboards = emptyList() // the select has the earlier one's names until then
            // The phone that set the new address goes on with it.
            runtime.lanSetup?.closeUnused(SystemClock.elapsedRealtime() - KioskPrefs.movedAt)
            emit(PanelEvent.PersonLeft)
            emit(PanelEvent.HomeLeft)
            prefs.placeFollowed = true // Manage may not come up in this start, and this is for once
        }
        val manage = HaAuth.manage ?: return
        manage.homeChanged(runtime.discovery?.moves?.takeEndedAt(), prefs.placeEndedHere)
        prefs.placeEnded = false
        EspHomeLog.i("Another Home Assistant was chosen: the panel can be added there")
    }

    private val personListener: () -> Unit = { runCatching { exec.execute { emit(PanelEvent.PersonLeft) } } }

    private fun emit(event: PanelEvent) {
        if (event is PanelEvent.SpeakerClaimed) post { speakerTurns.claimed(event.owner, event.claimed) }
        panes.forEachPane("onEvent") { it.onEvent(event) }
        shards.forEachPane("onEvent") { it.onEvent(event) }
    }

    /** esphome-main thread. */
    private fun onPrefChanged(key: String?) {
        if (key == "api_encryption" || key == "api_key") onApiKeyPrefChanged()
        if (key == KioskPrefs.KEY_PLACE_ENDED) followPlace()
        // Before the event, so a pane that hears its own switch is already started or stopped.
        if (switches.values.any { it.key == key }) applySwitches()
        emit(PanelEvent.SettingChanged(key))
        server?.publishStates()
    }

    private fun startPane(pane: Pane) {
        // Begin preparing both sounds before Assist can hear its first wake word. It also sets every timer.
        if (switches[pane.id]?.voiceAssistant == true) Chimes.prepare()
        pane.start()
        started += pane.id
    }

    private fun isOn(pane: Pane) = switches[pane.id]?.on != false

    /** The voice assistant's features for Home Assistant: none while its pane ([PaneSwitch.voiceAssistant]) is off, or has no switch because it can't run here. */
    private fun voiceFeatures() = if (switches.values.firstOrNull { it.voiceAssistant }?.on == true) VOICE_FEATURES else 0

    /**
     * esphome-main: starts each pane that was turned on and stops each that was turned off (#67), and
     * returns their switches' keys. When voice changed, the device info changes too, and Home Assistant
     * reconnects to read it.
     */
    private fun applySwitches(): List<String> {
        val changed = ArrayList<String>()
        for (pane in panes) {
            val on = isOn(pane)
            if (on == (pane.id in started)) continue
            if (on) {
                // Recorded only once start() returned: a pane that failed to start is tried again on the next change.
                if (!unlessStopped { listOf(pane).forEachPane("start") { startPane(it) } }) return changed
            } else {
                started -= pane.id
                listOf(pane).forEachPane("stop") { it.stop() }
            }
            switches[pane.id]?.let { changed += it.key }
            EspHomeLog.i("Pane ${pane.id} ${if (on) "on" else "off"}")
        }
        val features = voiceFeatures()
        if (features != identity.voiceFeatures) {
            identity = identity.copy(voiceFeatures = features)
            runtime.voiceState = if (features != 0) "idle" else "off"
            EspHomeLog.i("voice=${features != 0}: Home Assistant reconnects to read the voice features")
            rebuildEntities()
        }
        return changed
    }

    /** The chime player, made on first use (from the ESPHome, voice or main thread). */
    private fun chimes(): TtsPlayer = synchronized(this) { chimePlayer ?: TtsPlayer({ volume.audible }) { volume.gain }.also { chimePlayer = it } }

    /** Home Assistant is connected and listening to the panel's states now. */
    fun homeAssistantConnected(): Boolean = server?.hasSubscriber == true

    /** The user cancelled the current voice run (tap on the overlay). */
    fun cancelVoice() {
        post { host?.cancelVoice?.invoke() }
    }

    /** Hooks the app's panes left for [stop] ([DeviceHost.onStop]). */
    private val stopHooks = ArrayList<() -> Unit>()

    /** What the app's panes get from this device; null until [initEntities] makes it with the pane context. */
    @Volatile private var host: Host? = null

    private inner class Host(override val paneContext: PaneContext, override val cantRun: Set<String>) : DeviceHost {
        override val exec get() = this@PanelDevice.exec
        override val voicePlayer get() = this@PanelDevice.voicePlayer
        override val mediaPlayer get() = this@PanelDevice.mediaPlayer
        override val homeAssistant = this@PanelDevice.homeAssistant.reader()
        override fun chimes() = this@PanelDevice.chimes()
        override fun silenceChimes() { synchronized(this@PanelDevice) { chimePlayer }?.cancel() }
        override fun resolveUrl(url: String) = this@PanelDevice.resolveUrl(url)
        override fun ipAddress() = this@PanelDevice.ipAddress()
        override fun onStop(block: () -> Unit) { synchronized(stopHooks) { stopHooks += block } }
        @Volatile override var cancelVoice: (() -> Unit)? = null
        @Volatile override var onVoicePlaying: ((Boolean) -> Unit)? = null
    }

    // ------------------------------------------------------------------ entities

    private fun ui(block: () -> Unit) { main.post(block) }

    /** Sends extras to the app's activity (same as `adb shell am start ... --e* key value`). */
    private fun toActivity(build: Intent.() -> Unit) {
        val i = Intent().apply(build)
        ui {
            try { PanelLaunch.send(ctx, runtime, i) } catch (e: Exception) {
                EspHomeLog.w("Cannot start ${runtime.components.mainActivity.simpleName}", e)
            }
        }
    }

    /** Before the screen starts, the manual value it will apply; never while auto brightness is on (#129). */
    private fun currentBrightness(): Float =
        screen.brightness.takeIf { it >= 0f }
            ?: prefs.manualBrightness.takeIf { !prefs.autoBrightness && it > 0f }
            ?: 1f

    /**
     * Whether the device has what the core entity [objectId] reads or sets (#476). A frame without it never lists
     * it, so Home Assistant removes one it had before on the next reconnect, and gives it back its old id if it
     * returns. Presence from the camera pane is the pane's own `camera_presence`, listed while the pane can run,
     * on or off, as every pane's entities are.
     */
    private fun ScreenHardware.backs(objectId: String): Boolean = when (objectId) {
        "presence" -> presence is ScreenHardware.Presence.Sensor
        "presence_range" -> (presence as? ScreenHardware.Presence.Sensor)?.ranged == true
        "auto_brightness", "illuminance", "max_brightness" -> light
        else -> true
    }

    private fun buildEntities(hardware: ScreenHardware): List<ApiEntity> = listOf(
        // --- screen & sensors
        // CONFIG (#591): Home Assistant then leaves the screen out of a room's "lights off" and out of Assist.
        BrightnessLightEntity(
            "screen", "Screen", "mdi:tablet-dashboard", EntityCategory.CONFIG,
            get = { screen.screenOn to currentBrightness() },
            set = { on, b ->
                ui {
                    if (b != null) screen.setManualBrightness(b)
                    when (on) {
                        true -> screen.wake(ScreenReason.HOME_ASSISTANT)
                        false -> screen.sleep(ScreenReason.HOME_ASSISTANT)
                        null -> Unit
                    }
                }
            },
        ),
        SwitchEntity(
            "auto_brightness", "Auto brightness", "mdi:brightness-auto", EntityCategory.CONFIG,
            disabledByDefault = true, get = { prefs.autoBrightness },
            set = { prefs.autoBrightness = it; ui { screen.refreshBrightness() } },
        ),
        BinarySensorEntity("presence", "Presence", deviceClass = "occupancy", get = { screen.near }),
        SensorEntity(
            "illuminance", "Illuminance", unit = "lx", accuracy = 0, deviceClass = "illuminance",
            get = { screen.lux },
        ),
        SelectEntity(
            "screen_mode", "Screen mode", "mdi:monitor-eye", options = listOf("presence", "dim", "always"),
            get = { prefs.screenMode },
            set = { mode ->
                val changed = prefs.screenMode != mode
                // A scene sends the mode and the time in any order: its 0 came first, for the mode that comes now.
                if (changed && zeroAt.let { it != null && SystemClock.elapsedRealtime() - it < SCENE_MS }) prefs.idleOffSec = 0
                zeroAt = null
                prefs.screenMode = mode
                // Only a transition wakes the panel, and only a screen that is off or dimmed, as the panel's own row does: a
                // screensaver stays up (#2929). Replaying "always" must respect a later screen-off.
                if (changed && mode == "always") ui {
                    if (prefs.screenMode == "always" && (!screen.screenOn || screen.dimmed)) screen.wake(ScreenReason.SCREEN_MODE)
                }
            },
        ),
        // On by default, with Max auto brightness: Home Assistant's night mode (the Panel night mode blueprint, #473) sets both.
        // A timeout above 0 takes the screen out of "always", where it would do nothing. A screen that dims goes on dimming. 0 is a
        // screen that stays on, whichever of the two keeps it on, as on the Screen page: night mode then leaves it alone.
        NumberEntity(
            "idle_timeout", "Idle timeout", "mdi:timer-outline", min = 0f, max = 3600f, step = 5f,
            unit = "s", mode = 1, deviceClass = "duration",
            get = { if (prefs.screenMode == "always") 0f else prefs.idleOffSec.toFloat() },
            set = { setIdleTimeout(it.toInt()) },
        ),
        // *Dim to* on the Screen page, 0 as black there too. Off by default: it does something only on a panel that dims (#5399).
        DimLevel(prefs, screen.visibleFloor).let { dim ->
            NumberEntity(
                "dim_to", name = "Dim to", icon = "mdi:brightness-4", disabledByDefault = true,
                min = dim.min, max = DimLevel.MAX, step = DimLevel.STEP, unit = "%", mode = 2,
                get = { dim.percent }, set = { dim.percent = it; ui { screen.refreshDim(ScreenReason.HOME_ASSISTANT) } },
            )
        },
        NumberEntity(
            "max_brightness", "Max auto brightness", "mdi:brightness-percent", min = CoreSettings.MAX_AUTO_MIN, max = 100f, step = CoreSettings.MAX_AUTO_STEP,
            unit = "%", mode = 1,
            get = { Math.round(prefs.maxBrightness * 100f).toFloat() },
            // Home Assistant doesn't hold an automation to the steps: a number between them couldn't be set on the Screen page, nor restored.
            set = { prefs.maxBrightness = SettingsChange.snap(it, CoreSettings.MAX_AUTO_MIN, 100f, CoreSettings.MAX_AUTO_STEP) / 100f; ui { screen.refreshBrightness(immediate = true) } },
        ),
        NumberEntity(
            "presence_range", "Presence range", "mdi:signal-distance-variant", disabledByDefault = true, min = 0f, max = CoreSettings.RANGE_MAX_M, step = CoreSettings.RANGE_STEP,
            unit = "m", mode = 2, deviceClass = "distance",
            get = { prefs.presenceRangeM }, set = ::setPresenceRange,
        ),
        SelectEntity(
            "screen_rotation", "Screen rotation", "mdi:screen-rotation",
            disabledByDefault = true, options = ScreenRotation.labels(hardware.autoRotate),
            get = { prefs.screenRotation.effective(hardware.autoRotate).label },
            set = { label ->
                ScreenRotation.fromLabel(label)?.takeIf { it != ScreenRotation.AUTO || hardware.autoRotate }?.let { r ->
                    prefs.screenRotation = r
                    toActivity { putExtra("screen_rotation", r.id) }
                }
            },
        ),
        // --- kiosk
        // authOnly (#847) here and on open_settings, improv_ble and sign_out: on a panel with no ESPHome key yet anyone
        // on the LAN can talk plaintext to the API. The dashboard's host becomes a secure context that gets the
        // microphone and the camera, so only Home Assistant with the key may set it. The panel and Manage still can.
        TextEntity(
            "dashboard_url", "Dashboard URL", "mdi:web", disabledByDefault = true, minLength = 1, maxLength = 255,
            get = { prefs.urlSetting }, set = { url -> toActivity { putExtra("url", url) } },
        ).apply { authOnly = true },
        NumberEntity(
            "zoom", "Zoom", "mdi:magnify-plus-outline", disabledByDefault = true, min = 0f, max = 3f, step = 0.05f, mode = 1,
            get = { prefs.zoom },
            set = { sent ->
                val z = KioskPrefs.zoomFrom(sent)
                if (z == null) EspHomeLog.w("Zoom from Home Assistant not taken: $sent isn't 0 or from ${KioskPrefs.ZOOM.start} to ${KioskPrefs.ZOOM.endInclusive}")
                else if (kotlin.math.abs(z - prefs.zoom) > 0.001f) toActivity { putExtra("zoom", z) }
            },
        ),
        ButtonEntity("reload_dashboard", "Reload dashboard", "mdi:refresh", press = { toActivity { putExtra("reload", true) } }),
        ButtonEntity("open_settings", "Open device settings", "mdi:cog", EntityCategory.CONFIG,
            disabledByDefault = true, press = { toActivity { putExtra("open_settings", true) } }).apply { authOnly = true },
        ButtonEntity(
            "restart_app", "Restart app", "mdi:restart", EntityCategory.CONFIG, deviceClass = "restart",
            press = { ui { runCatching { PanelLaunch.restart(ctx, runtime, soon = true) }.onFailure { EspHomeLog.w("Cannot restart the app", it) } } },
        ),
        ButtonEntity(
            "improv_ble", "Start Wi-Fi setup (Bluetooth)", "mdi:bluetooth-settings", EntityCategory.CONFIG,
            disabledByDefault = true, press = { ui { dev.glassworks.provisioning.ImprovController.startOnDemand("Home Assistant button") } },
        ).apply { authOnly = true },
        // Pairing over the LAN closes once Home Assistant has added the panel; this opens it for a while (#34).
        ButtonEntity(
            "lan_setup", "Allow setup over the network", "mdi:lan-connect", EntityCategory.CONFIG,
            press = { prefs.armLanSetup(); EspHomeLog.i("Pairing over the network re-armed from Home Assistant") },
        ),
        SwitchEntity(
            "hide_ha_header", "Hide HA header", "mdi:page-layout-header", EntityCategory.CONFIG,
            disabledByDefault = true, get = { prefs.hideHeader },
            set = { v -> toActivity { putExtra("hide_header", v); putExtra("hide_sidebar", v) } },
        ),
        // --- audio
        MediaPlayerEntity(
            "speaker", "Speaker", "mdi:speaker",
            // mp3 for everything: HA's ffmpeg proxy converts media/announcements, and the assist
            // satellite asks the TTS engine for this format (assist_satellite.py _update_tts_format).
            formats = listOf("mp3" to 0, "mp3" to 1),
            featureFlags = MediaPlayerEntity.FEATURE_PAUSE or MediaPlayerEntity.FEATURE_VOLUME_SET or
                MediaPlayerEntity.FEATURE_VOLUME_MUTE or MediaPlayerEntity.FEATURE_PLAY_MEDIA or
                MediaPlayerEntity.FEATURE_VOLUME_STEP or MediaPlayerEntity.FEATURE_STOP or
                MediaPlayerEntity.FEATURE_PLAY or MediaPlayerEntity.FEATURE_BROWSE_MEDIA or
                MediaPlayerEntity.FEATURE_MEDIA_ANNOUNCE,
            get = {
                MediaPlayerStateData(
                    state = when {
                        mediaPlayer.isPlaying || (announcing && voicePlayer.isActive) -> MediaState.PLAYING
                        mediaPlayer.isPaused -> MediaState.PAUSED
                        else -> MediaState.IDLE
                    },
                    volume = volume.level,
                    muted = volume.muted,
                )
            },
            handle = { c -> post { onMediaCommand(c) } },
        ),
        // --- diagnostics
        TextSensorEntity("ip_address", "IP address", "mdi:ip-network", EntityCategory.DIAGNOSTIC, get = ::ipAddress),
        TextSensorEntity(
            "app_version", "App version", "mdi:new-box", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { runtime.build.versionName },
        ),
        // --- app updates (GitHub Releases; update/UpdateManager.kt)
        UpdateEntity(
            "app_update", "App update", "mdi:cellphone-arrow-down",
            get = { updates.model.view() }, onCommand = updates::onCommand,
        ),
        // The frame's own parts (#139): only on a frame with releases of its own, the S1 and the Mirror.
        *listOfNotNull(updates.frame?.let { f ->
            UpdateEntity("frame_update", "Frame update", "mdi:package-up", get = f::entityState, onCommand = updates::onFrameCommand)
        }).toTypedArray(),
        TextSensorEntity(
            "update_status", "Update status", "mdi:update", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { updates.statusText() },
        ),
        // On: it's what people check to know whether an update needs someone at the panel (#422). Not on a Google Play
        // build (#1499): Play installs its updates, so the app has none of its own to make silent.
        *listOfNotNull(TextSensorEntity(
            "silent_updates", "Silent updates", "mdi:auto-download", EntityCategory.DIAGNOSTIC,
            get = { updates.silentUpdates?.state.orEmpty() },
        ).takeIf { runtime.releases.playId == null }).toTypedArray(),
        // --- Home Assistant sign-in (docs/onboarding.md)
        TextSensorEntity(
            "home_assistant_url", "Home Assistant URL", "mdi:home-assistant", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { prefs.haBase ?: "" },
        ),
        TextSensorEntity(
            "signed_in", "Signed in", "mdi:account-key", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { if (HaAuth.signedIn) "yes" else "no" },
        ),
        ButtonEntity(
            "sign_out", "Sign out", "mdi:logout", EntityCategory.CONFIG,
            disabledByDefault = true, press = {
                // The activity shows the sign-in screen through its HaAuth listener.
                HaAuth.signOut("Home Assistant button") { post { server?.publishStates() } }
            },
        ).apply { authOnly = true },
    )

    /** When Home Assistant last set an idle timeout of 0 on a screen that always stays on, or null ([setIdleTimeout]). */
    @Volatile private var zeroAt: Long? = null

    private fun setIdleTimeout(sec: Int) {
        val always = prefs.screenMode == "always"
        // 0 is what it shows already while the screen always stays on (a scene puts it back, say): the time kept for later stays.
        zeroAt = if (always && sec <= 0) SystemClock.elapsedRealtime() else null
        if (sec > 0 || !always) prefs.idleOffSec = sec
        if (sec > 0 && prefs.screenMode != "dim") prefs.screenMode = "presence"
    }

    /**
     * As the Screen page's slider: on its steps, and a range the sensor didn't take isn't kept, so Home Assistant shows the one
     * in use.
     */
    private fun setPresenceRange(sent: Float) {
        val metres = SettingsChange.snap(sent, 0f, CoreSettings.RANGE_MAX_M, CoreSettings.RANGE_STEP)
        val old = prefs.presenceRangeM
        prefs.presenceRangeM = metres
        ui {
            val why = screen.applyPresenceRange() ?: return@ui
            if (prefs.presenceRangeM == metres) prefs.presenceRangeM = old
            EspHomeLog.w("Presence range from Home Assistant not taken: $why")
        }
    }

    /** esphome-main. */
    private fun onMediaCommand(c: MediaPlayerCommandData) {
        c.volume?.let { volume.set(it) }
        c.mediaUrl?.takeIf { it.isNotEmpty() }?.let { raw ->
            val url = resolveUrl(raw)
            when {
                c.announcement -> announce(url)
                c.command == MediaCommand.ENQUEUE -> mediaPlayer.enqueue(url)
                else -> {
                    speakerTurns.byHand()
                    mediaPlayer.play(listOf(url)) { post { server?.publishStates() } }
                }
            }
            return
        }
        if (c.command in MUSIC_COMMANDS) speakerTurns.byHand()
        when (c.command) {
            MediaCommand.PLAY -> mediaPlayer.resume()
            MediaCommand.PAUSE -> mediaPlayer.pause()
            MediaCommand.STOP -> { mediaPlayer.stop(); if (announcing) voicePlayer.stop() }
            MediaCommand.CLEAR_PLAYLIST -> mediaPlayer.stop()
            MediaCommand.TOGGLE -> if (mediaPlayer.isActive) mediaPlayer.pause() else mediaPlayer.resume()
            MediaCommand.MUTE -> volume.mute(true)
            MediaCommand.UNMUTE -> volume.mute(false)
            MediaCommand.VOLUME_UP -> volume.step(up = true)
            MediaCommand.VOLUME_DOWN -> volume.step(up = false)
        }
    }

    /** media_player announce: holds the speaker and plays on the voice channel. One that cuts off another takes over its hold. esphome-main. */
    private fun announce(url: String) {
        val gen = ++announceGen
        speakerTurns.claimed(ANNOUNCE_OWNER, true)
        if (!announcing) {
            announcing = true
            emit(PanelEvent.SpeakerClaimed(true, ANNOUNCE_OWNER))
        }
        voicePlayer.play(listOf(url)) {
            post {
                if (gen != announceGen) return@post
                announcing = false
                emit(PanelEvent.SpeakerClaimed(false, ANNOUNCE_OWNER))
                server?.publishStates()
            }
        }
    }

    /**
     * Android's media volume is the master ([volume]): the players play at full under it. Only where the device keeps
     * its volume fixed do they scale themselves ([dev.glassworks.audio.MasterVolume.gain]): the voice and media
     * players, the chimes and notification sounds, and the panes' own players ([PanelEvent.VolumeGain]). The
     * dashboard's audio can't be reached there.
     */
    private fun applyVolume() {
        val g = volume.gain
        voicePlayer.setVolume(g)
        mediaPlayer.setVolume(g)
        synchronized(this) { chimePlayer }?.setVolume(g)
        emit(PanelEvent.VolumeGain(g, if (volume.muted) 0f else volume.level))
    }

    /**
     * Home Assistant normally sends absolute URLs (its internal URL); relative ones (`/api/...`) are
     * resolved against the dashboard URL, which points at Home Assistant.
     */
    private fun resolveUrl(url: String): String {
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        val base = prefs.url.ifEmpty { prefs.haBase?.let { "$it/" } ?: return url }
        return try { URI(base).resolve(url).toString() } catch (e: Exception) { url }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The Home Assistant device identity (ESPHome "MAC"), from [pickMac]. Kept in prefs once chosen, so it never
     * changes while the app's data lives. Logged on every start with its source ([macLine]): before #574 only the start
     * that chose it logged it, so a log that began after that start had no `Device MAC` line.
     */
    @SuppressLint("HardwareIds") // the Wi-Fi MAC and ANDROID_ID are what keep the identity across reinstalls
    private fun stableMac(): String {
        val hw = try { NetworkInterface.getByName("wlan0")?.hardwareAddress } catch (_: Exception) { null }
        val androidId = try { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) } catch (_: Exception) { null }
        val prop = systemProperty(IMAGE_MAC_PROP)
        val installer = if (prop.isNotEmpty()) "" else try { Settings.Global.getString(ctx.contentResolver, INSTALLER_MAC_SETTING) ?: "" } catch (_: Exception) { "" }
        val image = prop.ifEmpty { installer }
        val (mac, picked) = pickMac(prefs.deviceMac, image, hw, systemProperty("ro.serialno"), androidId) {
            ByteArray(6).also { SecureRandom().nextBytes(it) }
        }
        // the identity from the global setting reads as such in the log, not as build.prop
        val source = if (picked == "build.prop" && prop.isEmpty()) "installer setting" else picked
        if (source != "saved") prefs.deviceMac = mac
        EspHomeLog.i(macLine(mac, source, image))
        return mac
    }

    private fun systemProperty(name: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: ""
    } catch (_: Exception) { "" }

    /** Reads the panel's LAN address; tests override to drive IP changes. */
    internal var readIp: () -> String? = { dev.glassworks.platform.PanelAddress.now(ctx) }

    /** The panel's LAN address ([dev.glassworks.platform.PanelAddress]): never an access point's, nor link-local. */
    private fun ipAddress(): String? = readIp()

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glassworks:esphome").apply {
                setReferenceCounted(false)
                acquire()
            }
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "glassworks:esphome").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            EspHomeLog.w("Could not acquire wake/wifi lock", e)
        }
    }

    private fun releaseLocks() {
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        try { wifiLock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        wakeLock = null
        wifiLock = null
    }
}
