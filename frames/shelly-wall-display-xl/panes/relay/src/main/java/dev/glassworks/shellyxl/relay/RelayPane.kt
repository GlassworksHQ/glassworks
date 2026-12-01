package dev.glassworks.shellyxl.relay

import android.util.Log
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The relay pane: the panel's mains relay, its wall switch input and its bezel buttons, as Home Assistant entities.
 * Home Assistant decides what they do; the pane only reports and switches.
 *
 * - **Relay** (`relay_1`): a switch. Its state is read from the [relay] at start and every [pollMs]; it is written only
 *   when Home Assistant turns it on or off. Starting, stopping or restarting the pane or the app never switches it.
 * - **Wall switch** (`switch_input_1`): a binary sensor, unknown until the switch first changes.
 * - **Button 1** to **Button 4** (`button_1` … `button_4`): event entities, `press` and `long_press`.
 *
 * The object ids are numbered so a panel with two relays or inputs can share the pane under the same names.
 */
class RelayPane(
    private val ctx: PaneContext,
    private val relay: RelayDriver,
    private val wallSwitch: InputEventSource?,
    private val buttons: InputEventSource?,
    private val poll: ScheduledExecutorService?,
    private val pollMs: Long = POLL_MS,
) : Pane {
    override val id = "relay"

    /** The relay as last read: true closed (on), null unknown. */
    @Volatile var relayOn: Boolean? = null
        private set

    /** The wall switch as last reported: true closed, null not seen since the pane started. */
    @Volatile var switchClosed: Boolean? = null
        private set

    /** The last button event, for the settings page ("Button 2: long_press"). */
    @Volatile var lastPress: String? = null
        private set

    private val lock = Any()
    private var polling: ScheduledFuture<*>? = null
    private val presses = ButtonPresses()

    val relayEntity = SwitchEntity(
        RELAY_1, "Relay", "mdi:electric-switch", deviceClass = "switch",
        get = { relayOn == true }, set = { on -> setRelay(on) },
    )

    val switchEntity = BinarySensorEntity(SWITCH_INPUT_1, "Wall switch", "mdi:light-switch", get = { switchClosed })

    val buttonEntities: List<EventEntity> = (1..RelayKeys.BUTTONS.size).map { n ->
        EventEntity(buttonId(n), "Button $n", "mdi:gesture-tap-button", deviceClass = "button", eventTypes = ButtonPresses.EVENT_TYPES)
    }

    override fun entities(): List<ApiEntity> = listOf(relayEntity, switchEntity) + buttonEntities

    /** Reads the relay (never writes it), then listens to the wall switch and the buttons. */
    override fun start() {
        refresh()
        wallSwitch?.start(::onSwitchEvent)
        buttons?.start(::onButtonEvent)
        synchronized(lock) {
            polling?.cancel(false)
            polling = poll?.scheduleWithFixedDelay({ refresh() }, pollMs, pollMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Stops listening. The relay stays as it is: it is latching, and the pane going off is no reason to switch it. */
    override fun stop() {
        synchronized(lock) { polling?.cancel(false); polling = null }
        wallSwitch?.stop()
        buttons?.stop()
    }

    /** Home Assistant's command: the only place the relay is written. */
    fun setRelay(on: Boolean) {
        synchronized(lock) {
            if (!relay.write(on)) Log.w(TAG, "relay: the write (${if (on) "on" else "off"}) failed")
            // What the node says now, not what was asked: a refused write shows as the state it left.
            relayOn = relay.read() ?: relayOn
        }
        ctx.publishStates()
    }

    /** Reads the relay again and tells Home Assistant when it changed (another writer, a restart of the driver). */
    fun refresh() {
        val now = relay.read()
        val changed = synchronized(lock) { (now != relayOn).also { relayOn = now } }
        if (changed) ctx.publishStates()
    }

    internal fun onSwitchEvent(e: InputEvent) {
        val closed = RelayKeys.switchState(e) ?: return
        if (closed == switchClosed) return
        switchClosed = closed
        ctx.publishStates()
    }

    internal fun onButtonEvent(e: InputEvent) {
        val (n, type) = presses.on(e) ?: return
        lastPress = "Button $n: ${if (type == ButtonPresses.LONG_PRESS) "long press" else "press"}"
        ctx.sendEvent(buttonEntities[n - 1], type)
    }

    companion object {
        const val RELAY_1 = "relay_1"
        const val SWITCH_INPUT_1 = "switch_input_1"
        fun buttonId(n: Int) = "button_$n"

        /** Every object id the pane adds, in order. */
        val OBJECT_IDS: List<String> = listOf(RELAY_1, SWITCH_INPUT_1) + (1..RelayKeys.BUTTONS.size).map(::buttonId)

        /** How often the relay's node is read again, for a change nobody told the pane about. */
        const val POLL_MS = 5_000L

        private const val TAG = "Glassworks.Relay"
    }
}
