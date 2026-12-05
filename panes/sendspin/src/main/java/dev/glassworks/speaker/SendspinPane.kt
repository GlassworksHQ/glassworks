package dev.glassworks.speaker

import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.SendspinApi
import dev.glassworks.esphome.SendspinTokenSource
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.sendspin.SendspinPlayer
import java.util.concurrent.Executors

/**
 * The music pane (docs/sendspin.md): a Sendspin player for Music Assistant and an AirPlay receiver, each with
 * its own switch, while the pane's switch is on. Its id stays `sendspin` (#1493). [haBase] is the Home Assistant
 * the panel talks to, for the `auto` server address.
 *
 * The newest source has the speaker: while an AirPlay sender plays, Sendspin goes quiet locally and keeps its
 * timeline, as it does for voice.
 */
class SendspinPane(ctx: PaneContext, haBase: () -> String?) : Pane {
    override val id = "sendspin"

    private val prefs = SendspinPrefs(ctx.prefs(id))
    private val publishStates = ctx.publishStates

    /** Starts and stops the two players in the order they were asked for, off the caller's thread. */
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "music-pane").apply { isDaemon = true } }
    @Volatile private var running = false
    @Volatile private var claimed = false
    @Volatile private var airplayPlaying = false

    /** The engine (libs/sendspin). Music Assistant shows the panel under its Home Assistant name. Public for tests. */
    val player = SendspinPlayer(
        ctx.context, PrefsSsStore(ctx.context),
        SendspinPlayer.Identity(
            name = ctx.device.friendlyName, productName = ctx.device.model, manufacturer = ctx.device.manufacturer,
            softwareVersion = "${ctx.build.product} ${ctx.build.versionName}", macAddress = ctx.device.macAddress,
        ),
        prefs, haBase, ctx.publishStates,
    )

    /** The AirPlay receiver (libs/raop), under the panel's name in the AirPlay menu. Public for tests. */
    val airplay = AirPlaySpeaker(
        ctx.context, { ctx.device.friendlyName }, prefs::airplayId,
        onPlaying = { playing -> airplayPlaying = playing; player.setDucked(claimed || playing) },
        onChanged = ctx.publishStates,
    )

    /** What the settings page ([SendspinDefinition]) shows and sets: the player's, or a still one in the mock-ups. */
    var view: MusicView = object : MusicView {
        override val status get() = player.status
        override val serverUrl get() = player.serverUrl
        override val nowPlayingText get() = player.nowPlayingText
        override val volume get() = player.volume
        override fun setVolume(volume: Int) = player.setVolume(volume)
        override val sendspinOn get() = prefs.sendspin
        override val airplayOn get() = prefs.airplay
        override val airplay get() = this@SendspinPane.airplay.status
        override fun setSendspin(on: Boolean) = this@SendspinPane.setSendspin(on)
        override fun setAirplay(on: Boolean) = this@SendspinPane.setAirplay(on)
    }

    // The pane's on/off (`music`) is the core's, from SendspinDefinition.switch. Each source's switch starts or
    // stops a network service, as a pane switch does, so it takes an encrypted connection too (authOnly, #847).
    override fun entities(): List<ApiEntity> = listOf(
        SwitchEntity(
            SENDSPIN_SWITCH, "Sendspin", "mdi:speaker-wireless", EntityCategory.CONFIG,
            get = { prefs.sendspin }, set = { setSendspin(it) },
        ).apply { authOnly = true },
        SwitchEntity(
            AIRPLAY_SWITCH, "AirPlay", "mdi:cast-audio", EntityCategory.CONFIG,
            get = { prefs.airplay }, set = { setAirplay(it) },
        ).apply { authOnly = true },
        TextSensorEntity(
            "sendspin_status", "Sendspin status", "mdi:speaker-wireless", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { player.statusText() },
        ),
        TextSensorEntity(
            "airplay_status", "AirPlay status", "mdi:cast-audio", EntityCategory.DIAGNOSTIC,
            disabledByDefault = true, get = { AirPlaySpeaker.statusText(airplay.status) },
        ),
    )

    /** The Sendspin switch: saved, and the player follows at once while the pane runs. */
    fun setSendspin(on: Boolean) {
        prefs.sendspin = on
        reconcile()
    }

    /** The AirPlay switch: saved, and the receiver follows at once while the pane runs. */
    fun setAirplay(on: Boolean) {
        prefs.airplay = on
        reconcile()
    }

    /**
     * Starts or stops each source to match its switch, on the pane's thread. Also run for the core's
     * [PanelEvent.SettingChanged], so an adb extra or the Manage page reaches it the same way. Both
     * players' start and stop are no-ops when they're already so.
     */
    private fun reconcile() = work.execute {
        if (running && prefs.sendspin) player.start() else player.stop("user_request")
        if (running && prefs.airplay) airplay.start() else airplay.stop()
        publishStates()
    }

    override fun bind(server: ApiServer) {
        server.sendspin = object : SendspinTokenSource {
            override fun clientIdIfStarted() = player.takeIf { it.started }?.clientId ?: ""
            override fun pairingToken(): Pair<Int, String?> {
                val status = pairingStatus(prefs.enabled && prefs.sendspin, player.started, player.pairingReady)
                return status to if (status == SendspinApi.STATUS_OK) player.pairingToken() else null
            }
        }
    }

    /** The core starts it while the switch is on, and stops it when it is turned off. Each player runs if its own switch is on. */
    override fun start() = onWork {
        running = true
        if (prefs.sendspin) player.start()
        if (prefs.airplay) airplay.start()
    }

    // client/goodbye's reason: the person turned the player off, or the panel is stopping.
    override fun stop() = onWork {
        running = false
        player.stop(if (prefs.enabled) "shutdown" else "user_request")
        airplay.stop()
    }

    /** Runs [block] on the pane's thread and waits for it, so start and stop keep their order with the switches'. */
    private fun onWork(block: () -> Unit) {
        work.submit(block).get()
    }

    override fun onEvent(event: PanelEvent) {
        when (event) {
            is PanelEvent.SettingChanged -> when (event.key) {
                // A new client/hello must carry the changed setting: reconnect.
                SendspinPrefs.KEY_UNPAIRED, SendspinPrefs.KEY_SERVER -> player.restartSession()
                SendspinPrefs.KEY_FLAC -> player.onFlacSettingChanged()
                SendspinPrefs.KEY_SENDSPIN, SendspinPrefs.KEY_AIRPLAY -> reconcile()
            }
            // Sendspin keeps its timeline (the group plays on); the panel just goes quiet locally. So does AirPlay.
            is PanelEvent.SpeakerClaimed -> {
                claimed = event.claimed
                player.setDucked(claimed || airplayPlaying)
                airplay.setDucked(claimed)
            }
            // The master volume, where the device's own volume is fixed: each source's level stays its own.
            is PanelEvent.VolumeGain -> {
                player.setOutputGain(event.gain)
                airplay.setOutputGain(event.gain)
            }
        }
    }
}

/** The pane as the settings page sees it: the Sendspin player ([SendspinPlayer] has its part) and AirPlay. */
interface MusicView {
    val status: SendspinPlayer.Status
    val serverUrl: String?
    val nowPlayingText: String?
    val volume: Int
    val sendspinOn: Boolean
    val airplayOn: Boolean
    val airplay: AirPlaySpeaker.Status

    /** Writes to Music Assistant's socket: not on the main thread. */
    fun setVolume(volume: Int)

    fun setSendspin(on: Boolean)
    fun setAirplay(on: Boolean)
}

/**
 * The sources' switches' object ids. Home Assistant keys entities by them: never change them. Sendspin's is the one
 * the panel has always had, so existing entities and automations carry on.
 */
internal const val SENDSPIN_SWITCH = "sendspin"
internal const val AIRPLAY_SWITCH = "airplay"

// `started` means "started since boot" and is never cleared, so the setting has to be checked first.
internal fun pairingStatus(enabled: Boolean, started: Boolean, secretsReadable: Boolean = true): Int = when {
    !enabled -> SendspinApi.STATUS_DISABLED
    // The key store is down: a token now would pair Music Assistant with a stand-in identity.
    !started || !secretsReadable -> SendspinApi.STATUS_NOT_READY
    else -> SendspinApi.STATUS_OK
}
