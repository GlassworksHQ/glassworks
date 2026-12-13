/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.os.Build
import android.util.Log
import dev.glassworks.esphome.ActionArg
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The SIP intercom (#940): the panel answers and places calls with a door station or another panel, over the
 * account the owner sets up. baresip does the SIP and the audio ([NativeBaresip]); this wires it to the panel's
 * overlay, its microphone and speaker claims, its settings and its Home Assistant entities and actions.
 *
 * Home Assistant sees the call's state, who called last and a ring event, and gets actions to call, answer and hang
 * up: all through the panel's ESPHome device, nothing installed in Home Assistant.
 */
class IntercomShard(
    private val makeSip: () -> Sip = { NativeBaresip.load(); NativeBaresip() },
    private val makeNetwork: (Context) -> NetworkWatch = { DefaultNetworkWatch(it) },
    private val makeRinger: (Context) -> Ringer = { SystemRinger(it) },
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val makeCallStream: (ShardContext) -> CallStream = { c ->
        CallStream(VoiceCallStream(c.context), PrefsCallStreamStore(c.prefs)) { Log.i(TAG, it) }
    },
) : Shard {
    private lateinit var shard: ShardContext
    private lateinit var thread: ScheduledExecutorService
    private lateinit var commands: ExecutorService
    private lateinit var network: NetworkWatch
    @Volatile private var sip: Sip? = null
    private var calls: Calls? = null
    @Volatile private var screen: OverlayCallScreen? = null
    private lateinit var callStream: CallStream
    private lateinit var volume: CallVolume
    private lateinit var retry: RegistrationRetry
    /** What the settings page says about the account. */
    @Volatile private var status: Status = Status.NotSetUp
    private var entities: List<ApiEntity> = emptyList()
    private lateinit var ring: EventEntity

    private sealed class Status {
        object NotSetUp : Status()
        object Registering : Status()
        object Registered : Status()
        data class Failed(val why: String) : Status()
        object Unavailable : Status()
    }

    override fun start(context: ShardContext) {
        shard = context
        thread = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "intercom") }
        commands = Executors.newSingleThreadExecutor { r -> Thread(r, "intercom-commands") }
        makeEntities()
        showSettings()
        callStream = makeCallStream(context)
        volume = CallVolume(context.volume, apply = { g -> sip?.playbackGain(g) }, shown = { l -> screen?.volume(l) })
        // A call stream the app died with at full goes back first. Loading and starting baresip take a moment: off the
        // main thread, as start must return quickly.
        retry = RegistrationRetry(
            schedule = { delay, action ->
                try { thread.schedule({ action() }, delay, TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.RejectedExecutionException) { /* stopping */ }
            },
            register = { sip?.register() },
            log = { Log.i(TAG, it) },
        )
        thread.execute { callStream.restore() }
        thread.execute(::startSip)
    }

    private fun startSip() {
        val s = try {
            makeSip()
        } catch (e: LinkageError) {
            Log.w(TAG, "the native libraries didn't load", e)
            status = Status.Unavailable
            showSettings()
            return
        }
        val err = s.start(SipConfig.config(sdk))
        if (err != 0) {
            Log.w(TAG, "baresip didn't start ($err)")
            status = Status.Unavailable
            showSettings()
            return
        }
        sip = s
        volume.start()
        val screen = OverlayCallScreen(shard, commands, { calls!! }, volume) { calls?.closedFromFrame() }
        this.screen = screen
        calls = Calls(
            s, shard.microphone, shard.speaker, screen, makeRinger(shard.context), thread,
            changed = shard::publishStates,
            rang = { shard.sendEvent(ring, RING) },
            log = { Log.i(TAG, it) },
            registration = { ok, why ->
                status = if (ok) Status.Registered else Status.Failed(why)
                showSettings()
                retry.result(ok, why)
            },
            audio = { open -> if (open) callStream.raise() else callStream.restore() },
        )
        network = makeNetwork(shard.context)
        network.start({ ips -> post { sip?.addresses(ips); retry.addresses(ips) } }, { post { retry.validated() } })
        applyAccount()
    }

    /** On [thread]: the account from the settings, or none. The password comes from the secrets, alone. */
    private fun applyAccount() {
        val s = sip ?: return
        val aor = SipConfig.aor(account())
        status = if (aor == null) Status.NotSetUp else Status.Registering
        retry.accountChanged()
        val err = s.account(aor, if (aor == null) null else shard.secrets.get(ACCOUNT))
        if (err != 0) status = Status.Failed("($err)")
        // No answer comes from the registrar then: the retry hears the outcome here.
        if (aor == null || err != 0) retry.result(false, if (aor == null) "" else "[$err]")
        showSettings()
    }

    private fun account() = SipConfig.Account(
        server = shard.prefs.getString(SERVER, "").orEmpty(),
        user = shard.prefs.getString(ACCOUNT, "").orEmpty(),
        displayName = shard.prefs.getString(DISPLAY_NAME, "").orEmpty(),
    )

    /**
     * Runs [block] on the intercom's thread; dropped once [stop] has shut it down, so a network callback or setting
     * that arrives while the shard stops can't throw on Android's thread.
     */
    private fun post(block: () -> Unit) {
        try { thread.execute(block) } catch (e: java.util.concurrent.RejectedExecutionException) { /* stopping */ }
    }

    override fun stop() {
        commands.shutdownNow()
        // On the intercom's thread, after a start that may still be going: the call ends and its claims go, then the
        // network watch, then baresip.
        thread.execute {
            calls?.endNow()
            calls = null
            screen = null
            callStream.restore()
            if (::network.isInitialized) network.stop()
            sip?.stop()
            sip = null
        }
        thread.shutdown()
        if (!thread.awaitTermination(STOP_WAIT_S, TimeUnit.SECONDS)) Log.w(TAG, "the intercom took over ${STOP_WAIT_S}s to stop")
    }

    override fun entities(): List<ApiEntity> = entities

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.LanguageChanged -> showSettings()
            is ShardEvent.SettingChanged -> if (event.key in setOf(SERVER, ACCOUNT, DISPLAY_NAME)) post(::applyAccount)
            is ShardEvent.VolumeGain -> if (::volume.isInitialized) volume.changed(event.level)
            else -> {}
        }
    }

    /** Made once per start: Home Assistant keeps an entity's name from when it first saw it. */
    private fun makeEntities() {
        val w = shard.words
        val state = TextSensorEntity(shard.objectId("call_state"), w("intercom.entity.state"), "mdi:phone") {
            calls?.state?.word ?: Calls.State.Idle.word
        }
        val last = TextSensorEntity(shard.objectId("last_caller"), w("intercom.entity.last_caller"), "mdi:account-voice") { calls?.lastCaller }
        ring = EventEntity(shard.objectId("ring"), w("intercom.entity.ring"), "mdi:doorbell", deviceClass = "doorbell", eventTypes = listOf(RING))
        val call = ApiAction(shard.objectId("call"), listOf(ActionArg("target", ActionArgType.STRING)), ActionResponse.STATUS) { c ->
            val c2 = calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))
            val uri = SipConfig.target(c.string("target"), account().server)
                ?: throw IllegalArgumentException(problem(Calls.Problem(NOT_A_TARGET)))
            c2.dial(uri)?.let { throw IllegalStateException(problem(it)) }
            null
        }
        val answer = ApiAction(shard.objectId("answer"), supportsResponse = ActionResponse.STATUS) {
            (calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))).answer()?.let { throw IllegalStateException(problem(it)) }
            null
        }
        val hangUp = ApiAction(shard.objectId("hang_up"), supportsResponse = ActionResponse.STATUS) {
            (calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))).hangUp()?.let { throw IllegalStateException(problem(it)) }
            null
        }
        entities = listOf(state, last, ring, call, answer, hangUp)
    }

    /** A problem in the panel's language, as Home Assistant shows an action's error. */
    private fun problem(p: Calls.Problem): String = shard.words("intercom.problem.${p.key}", "code" to p.code)

    private fun showSettings() {
        val w = shard.words
        val line = when (val s = status) {
            Status.NotSetUp -> w("intercom.status.not_set_up")
            Status.Registering -> w("intercom.status.registering")
            Status.Registered -> w("intercom.status.registered")
            is Status.Failed -> w("intercom.status.failed", "why" to s.why.take(80))
            Status.Unavailable -> w("intercom.status.unavailable")
        }
        shard.settings.show(listOf(
            Setting.Note(line),
            Setting.Text(SERVER, w("intercom.server.title"), w("intercom.server.detail"), "", SettingEntity.DISABLED_BY_DEFAULT),
            Setting.SignIn(ACCOUNT, w("intercom.account.title")),
            Setting.Text(DISPLAY_NAME, w("intercom.display_name.title"), w("intercom.display_name.detail"), "", SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Note(w("intercom.beta")),
        ))
    }

    private companion object {
        const val TAG = "Glassworks.Intercom"
        const val SERVER = "server"
        const val ACCOUNT = "account"
        const val DISPLAY_NAME = "display_name"
        const val RING = "ring"
        const val NOT_RUNNING = "not_running"
        const val NOT_A_TARGET = "not_a_target"
        const val STOP_WAIT_S = 5L
    }
}
