package dev.glassworks.shellyxl.relay

import android.util.Log
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.RelayNames
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

private val T = Catalog("relay")

/**
 * The relay pane: the panel's mains relay, its wall switch input, its four bezel buttons and their LEDs, as Home
 * Assistant entities, with optional local linking that works even when Home Assistant is unreachable.
 *
 * - **Relay** (`relay_1`, and optional `relay_2` on dual-relay bases): switch(es), as many as the [WallBase] has on a
 *   panel whose base can be changed. Read at start and every [pollMs]; starting, stopping or restarting never writes them.
 * - **Wall switch** (`switch_input_1`): a binary sensor, unknown until the switch first changes. When
 *   [RelayConfig.switchLinked] is on, each state change also toggles `relay_1` locally.
 * - **Button 1** to **Button 4** (`button_1` … `button_4`): event entities, `press` and `long_press`.
 * - **Button 1 LED** to **Button 4 LED** (`button_1_led` … `button_4_led`): switches for each bezel button's LED.
 * - **Configuration** (`wall_switch_link`, `button_1_mode` … `button_4_mode`): choose detached vs. linked wall switch
 *   and per-button mode (`Button`, `Switch`, or `Relay`) without ever changing which entities exist.
 * - **Relay name** (`relay_1_name`, `relay_2_name`): what the panel's own screens call the relay ([RelayNames]).
 *
 * While Home Assistant is out of reach, button 1 stands in as a relay button ([borrowed]), whatever its saved mode.
 */
class RelayPane(
    private val ctx: PaneContext,
    private val relay: RelayDriver,
    private val wallSwitch: InputEventSource?,
    private val buttons: InputEventSource?,
    private val poll: ScheduledExecutorService?,
    private val pollMs: Long = POLL_MS,
    private val leds: List<LedDriver> = emptyList(),
    private val config: RelayConfig = MemoryRelayConfig(),
    private val buttonCount: Int = RelayKeys.BUTTONS.size,
    private val relay2: RelayDriver? = null,
    /** What the panel says about its base ([BaseReport.read]). Asked only with a [relay2]. */
    private val baseReport: () -> String? = { "" },
) : Pane, LocalRelays {
    override val id = "relay"

    /** What the person calls the relays. */
    val names = RelayNames(ctx, id)

    /** Relay 1 as last read: true closed (on), null unknown. */
    @Volatile var relayOn: Boolean? = null
        private set

    /** Relay 2 as last read (only when [relay2] is present): true closed (on), null unknown. */
    @Volatile var relay2On: Boolean? = null
        private set

    /** The wall switch as last reported: true closed, null not seen since the pane started. */
    @Volatile var switchClosed: Boolean? = null
        private set

    /** The last button event (button, long press), for the settings page. */
    @Volatile private var last: Pair<Int, Boolean>? = null

    /** [last] in the panel's language when read ("Button 2: long press"): on the relay page only, never sent. */
    val lastPress: String? get() = last?.let { (n, long) -> if (long) T("relay.press.long", "n" to n.toString()) else T("relay.press.short", "n" to n.toString()) }

    private val lock = Any()
    private val ledStates = arrayOfNulls<Boolean>(buttonCount)
    private var polling: ScheduledFuture<*>? = null
    private var away = false
    private var listening = false

    /**
     * Button 1 switches the relay and its LED shows it, since Home Assistant is [away] (#3524). Not when another button
     * already does that, nor with the wall switch unlinked: that relay is meant to stay on, for smart bulbs behind it.
     * [ledStates] keeps what the LED goes back to, and Home Assistant only ever sees that: an automation on a
     * [ButtonMode.SWITCH] button's LED must not run because of an outage.
     */
    private var borrowed = false
    private val presses = ButtonPresses()

    /** The bezel LED [n] (`1..buttonCount`) as last read: true lit, false off, null unknown. */
    fun ledOn(n: Int): Boolean? = synchronized(lock) { ledStates.getOrNull(n - 1) }

    /** The relays that have a control: in the lists, on the page and in Home Assistant. Never rename relay 1 there. */
    private data class Controls(val first: Boolean, val second: Boolean)

    /** What the panel said about its base. Null while it hasn't, which [settleBaseLocked] asks about again for a while. */
    private var report: String? = if (relay2 == null) "" else baseReport()
    private var reportWaits = REPORT_WAITS

    /** The base the panel found, or null when it couldn't tell. */
    @Volatile internal var wallBase: WallBase? = WallBase.of(report)
        private set

    @Volatile private var controls = wantedControls()
    private val hasFirst: Boolean get() = controls.first
    private val hasSecond: Boolean get() = controls.second

    /** A relay the base doesn't have still has its control, as [wantedControls] says. */
    internal val holdsControl: Boolean
        get() = wallBase?.takeIf { relay2 != null }?.let { controls != Controls(it.outputs > 0, it.outputs > 1) } ?: false

    /**
     * The controls for the base. An unknown one keeps both. A relay that is on, or can't be read, never loses its
     * control: a base read wrong must not leave a load running with nothing to turn it off.
     */
    private fun wantedControls(): Controls {
        val second = relay2 ?: return Controls(first = true, second = false)
        val outputs = wallBase?.outputs ?: return Controls(first = true, second = true)
        return Controls(first = outputs > 0 || relay.read() != false, second = outputs > 1 || second.read() != false)
    }

    /**
     * On each [refresh]: takes a late [report], and leaves out a control that was kept only while its relay was on.
     * It never adds one. True when the controls changed.
     */
    private fun settleBaseLocked(): Boolean {
        if (report == null && reportWaits > 0) {
            reportWaits--
            report = baseReport()
            wallBase = WallBase.of(report)
        }
        if (!holdsControl) return false
        val before = controls
        val wanted = wantedControls()
        controls = Controls(before.first && wanted.first, before.second && wanted.second)
        return controls != before
    }

    private val allRelays = listOfNotNull(
        LocalRelay(1, on = { relayOn }, set = ::setRelay, name = { names[1] }),
        relay2?.let { LocalRelay(2, on = { relay2On }, set = ::setRelay2, name = { names[2] }) },
    )

    override val localRelays: List<LocalRelay>
        get() = controls.let { c -> allRelays.filter { if (it.number == 1) c.first else c.second } }

    val relayEntity = if (relay2 != null) {
        SwitchEntity(
            RELAY_1, name = "Relay 1", icon = "mdi:electric-switch", deviceClass = "switch",
            get = { relayOn == true }, set = { on -> setRelay(on) },
        )
    } else {
        SwitchEntity(
            RELAY_1, name = "Relay", icon = "mdi:electric-switch", deviceClass = "switch",
            get = { relayOn == true }, set = { on -> setRelay(on) },
        )
    }

    val relay2Entity: SwitchEntity? = relay2?.let {
        SwitchEntity(
            RELAY_2, name = "Relay 2", icon = "mdi:electric-switch", deviceClass = "switch",
            get = { relay2On == true }, set = { on -> setRelay2(on) },
        )
    }

    val switchEntity = BinarySensorEntity(SWITCH_INPUT_1, "Wall switch", "mdi:light-switch", get = { switchClosed })

    val buttonEntities: List<EventEntity> = (1..buttonCount).map { n ->
        EventEntity(buttonId(n), "Button $n", "mdi:gesture-tap-button", deviceClass = "button", eventTypes = ButtonPresses.EVENT_TYPES)
    }

    val ledEntities: List<SwitchEntity> = (1..buttonCount).map { n ->
        SwitchEntity(ledId(n), "Button $n LED", "mdi:led-on", get = { ledOn(n) == true }, set = { on -> setLed(n, on) })
    }

    val switchLinkEntity = SwitchEntity(
        WALL_SWITCH_LINK, "Wall switch linked to relay", "mdi:link-variant", EntityCategory.CONFIG,
        get = { config.switchLinked },
        set = { on ->
            config.switchLinked = on
            onConfigChanged()
        },
    ).apply { authOnly = true }

    val buttonModeEntities: List<SelectEntity> = (1..buttonCount).map { n ->
        SelectEntity(
            buttonModeId(n), "Button $n mode", "mdi:tune", EntityCategory.CONFIG,
            options = ButtonMode.LABELS,
            get = { config.buttonMode(n).label },
            set = { label -> ButtonMode.fromLabel(label)?.let { setButtonMode(n, it) } },
        ).apply { authOnly = true }
    }

    private val firstName = names.entity(1, relayEntity)
    private val secondName = relay2Entity?.let { names.entity(2, it) }

    override fun entities(): List<ApiEntity> {
        val (first, second) = controls
        return listOfNotNull(relayEntity.takeIf { first }, relay2Entity?.takeIf { second }, switchEntity) +
            buttonEntities + ledEntities + listOfNotNull(switchLinkEntity.takeIf { first }) + buttonModeEntities +
            listOfNotNull(firstName.takeIf { first }, secondName?.takeIf { second })
    }

    /** Reads the relay and LEDs (never writes them), then listens to the wall switch and the buttons. */
    override fun start() {
        refresh(syncRelayLeds = false)
        synchronized(lock) { listening = true; borrowLocked() }
        wallSwitch?.start(::onSwitchEvent)
        buttons?.start(::onButtonEvent)
        synchronized(lock) {
            polling?.cancel(false)
            polling = poll?.scheduleWithFixedDelay({ refresh(syncRelayLeds = true) }, pollMs, pollMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Stops listening. The relay and LEDs stay as they are, but for a [borrowed] button's LED, which goes back. */
    override fun stop() {
        synchronized(lock) { polling?.cancel(false); polling = null; listening = false; away = false; borrowLocked() }
        wallSwitch?.stop()
        buttons?.stop()
    }

    /** Not kept by a pane that is stopped: it would act on an old outage once started. The shell says it again while it lasts. */
    override fun homeAssistantAway(away: Boolean) = synchronized(lock) { this.away = away && listening; borrowLocked() }

    /** Takes button 1 for the relay, or gives it back, after anything that decides it changed. */
    private fun borrowLocked() {
        val borrow = away && listening && buttonCount > 0 && config.switchLinked && (1..buttonCount).none { config.buttonMode(it) == ButtonMode.RELAY }
        if (borrow == borrowed) return
        borrowed = borrow
        Log.i(TAG, if (borrow) "Home Assistant is away: button 1 switches the relay" else "button 1 is back to its own mode")
        if (borrow) showRelayOnBorrowedLedLocked() else ledStates[0]?.let { leds.getOrNull(0)?.write(it) }
    }

    /** Lights the [borrowed] LED as the relay is, once its own state is known, so there is one to go back to. */
    private fun showRelayOnBorrowedLedLocked() {
        val led = leds.getOrNull(0)?.takeIf { borrowed } ?: return
        val now = led.read()
        if (ledStates[0] == null) ledStates[0] = now ?: return
        relayOn?.let { if (now != it) led.write(it) }
    }

    /** Writes relay 1 and mirrors the resulting state to any bezel button in [ButtonMode.RELAY]. */
    fun setRelay(on: Boolean) {
        synchronized(lock) {
            if (!hasFirst) return // As in setRelay2.
            writeRelayLocked(on)
        }
        ctx.publishStates()
    }

    /** Writes relay 2 (when present) and reads back the resulting state. */
    fun setRelay2(on: Boolean) {
        val drv = relay2 ?: return
        synchronized(lock) {
            if (!hasSecond) return // An old settings row, offline card or ESPHome command.
            if (!drv.write(on)) Log.w(TAG, "relay 2: the write (${if (on) "on" else "off"}) failed")
            relay2On = drv.read() ?: relay2On
        }
        ctx.publishStates()
    }

    /** Toggles the relay locally from its current read state. Does nothing if the relay cannot be read. */
    fun toggleRelay() {
        if (synchronized(lock) { toggleRelayLocked() }) ctx.publishStates()
    }

    private fun toggleRelayLocked(): Boolean {
        if (!hasFirst) return false
        val current = relayOn ?: relay.read() ?: return false
        writeRelayLocked(!current)
        return true
    }

    /** Writes bezel button LED [n] (`1..4`). */
    fun setLed(n: Int, on: Boolean) {
        synchronized(lock) { writeLedLocked(n, on) }
        ctx.publishStates()
    }

    /** Toggles bezel button LED [n] (`1..4`) locally. */
    fun toggleLed(n: Int) {
        synchronized(lock) {
            val current = ledStates.getOrNull(n - 1) ?: leds.getOrNull(n - 1)?.read() ?: false
            writeLedLocked(n, !current)
        }
        ctx.publishStates()
    }

    /** Updates button [n]'s local mode, syncing its LED to the relay right away if set to [ButtonMode.RELAY]. */
    fun setButtonMode(n: Int, mode: ButtonMode) {
        config.setButtonMode(n, mode)
        synchronized(lock) { borrowLocked() }
        if (mode == ButtonMode.RELAY) {
            synchronized(lock) {
                val state = relayOn ?: relay.read()
                if (state != null) writeLedLocked(n, state)
            }
        }
        ctx.publishStates()
    }

    /** Publishes updated configuration states (e.g. changed on the settings page). */
    fun onConfigChanged() {
        synchronized(lock) { borrowLocked() }
        ctx.publishStates()
    }

    /** Reads the relay(s) and LEDs again and tells Home Assistant when any changed. */
    fun refresh(syncRelayLeds: Boolean = false) {
        var relisted = false
        val changed = synchronized(lock) {
            relisted = settleBaseLocked()
            val nowRelay = if (hasFirst) relay.read() else null
            val nowRelay2 = if (hasSecond) relay2?.read() else null
            val nowLeds = leds.map { it.read() }
            var any = false
            for (i in nowLeds.indices) {
                if (i == 0 && borrowed) continue // shows the relay, not its own state
                if (i < ledStates.size && nowLeds[i] != ledStates[i]) {
                    ledStates[i] = nowLeds[i]
                    any = true
                }
            }
            val prevRelay = relayOn
            if (nowRelay != prevRelay) {
                relayOn = nowRelay
                any = true
                if (syncRelayLeds && prevRelay != null && nowRelay != null) syncRelayLedsLocked(nowRelay)
            }
            if (relay2 != null && nowRelay2 != relay2On) {
                relay2On = nowRelay2
                any = true
            }
            // Every time, not only when the relay changed: a read or write that failed before is made up for here.
            val own = ledStates.getOrNull(0)
            showRelayOnBorrowedLedLocked()
            any || ledStates.getOrNull(0) != own
        }
        if (relisted) ctx.entitiesChanged() else if (changed) ctx.publishStates()
    }

    private fun writeRelayLocked(on: Boolean) {
        if (!relay.write(on)) Log.w(TAG, "relay: the write (${if (on) "on" else "off"}) failed")
        // What the node says now, not what was asked: a refused write shows as the state it left.
        relayOn = relay.read() ?: relayOn
        relayOn?.let { syncRelayLedsLocked(it) }
    }

    private fun syncRelayLedsLocked(on: Boolean) {
        for (n in 1..buttonCount) {
            if (config.buttonMode(n) == ButtonMode.RELAY) writeLedLocked(n, on)
        }
        showRelayOnBorrowedLedLocked()
    }

    private fun writeLedLocked(n: Int, on: Boolean) {
        val driver = leds.getOrNull(n - 1) ?: return
        if (n == 1 && borrowed) { ledStates[0] = on; return } // written when the button is given back
        if (!driver.write(on)) Log.w(TAG, "led $n: the write (${if (on) "on" else "off"}) failed")
        ledStates[n - 1] = driver.read() ?: ledStates[n - 1]
    }

    internal fun onSwitchEvent(e: InputEvent) {
        val closed = RelayKeys.switchState(e) ?: return
        synchronized(lock) {
            if (closed == switchClosed) return
            switchClosed = closed
        }
        if (config.switchLinked && hasFirst) {
            toggleRelay()
        } else {
            ctx.publishStates()
        }
    }

    internal fun onButtonEvent(e: InputEvent) {
        val hit = synchronized(lock) {
            val h = presses.on(e) ?: return
            last = h.first to (h.second == ButtonPresses.LONG_PRESS)
            h
        }
        val (n, type) = hit
        // Asked and switched under one lock: once the button is given back, a press on its way can't switch the relay.
        if (n == 1 && type == ButtonPresses.PRESS && synchronized(lock) { borrowed.also { if (it) toggleRelayLocked() } }) {
            // Not sent: a connection that only stalled would deliver it once Home Assistant is back, and switch things twice.
            dev.glassworks.pane.PanelSignals.key(buttonId(n), type)
            ctx.publishStates()
            return
        }
        ctx.sendEvent(buttonEntities[n - 1], type)
        dev.glassworks.pane.PanelSignals.key(buttonId(n), type)
        if (type == ButtonPresses.PRESS) {
            when (config.buttonMode(n)) {
                ButtonMode.BUTTON -> Unit
                ButtonMode.SWITCH -> toggleLed(n)
                ButtonMode.RELAY -> toggleRelay()
            }
        }
    }

    companion object {
        const val RELAY_1 = "relay_1"
        const val RELAY_2 = "relay_2"
        const val SWITCH_INPUT_1 = "switch_input_1"
        const val WALL_SWITCH_LINK = "wall_switch_link"
        fun buttonId(n: Int) = "button_$n"
        fun ledId(n: Int) = "button_${n}_led"
        fun buttonModeId(n: Int) = "button_${n}_mode"

        /** Every object id the pane adds, in order. */
        val OBJECT_IDS: List<String> = listOf(RELAY_1, SWITCH_INPUT_1) +
            (1..RelayKeys.BUTTONS.size).map(::buttonId) +
            (1..RelayKeys.BUTTONS.size).map(::ledId) +
            listOf(WALL_SWITCH_LINK) +
            (1..RelayKeys.BUTTONS.size).map(::buttonModeId) +
            RelayNames.entityId(RELAY_1)

        /** How often the relay and LED nodes are read again, for a change nobody told the pane about. */
        const val POLL_MS = 5_000L

        /** How many of those reads also ask for a base the panel hasn't told yet, as just after a restart: two minutes. */
        private const val REPORT_WAITS = 24

        private const val TAG = "Glassworks.Relay"
    }
}
