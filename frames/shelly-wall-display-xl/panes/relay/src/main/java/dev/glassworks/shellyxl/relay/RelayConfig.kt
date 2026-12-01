package dev.glassworks.shellyxl.relay

import android.content.SharedPreferences

/**
 * How a bezel button behaves locally on short press. Home Assistant always receives `press` and `long_press`
 * events on `button_N` and always sees `button_N_led` regardless of mode, so changing modes never churns entities.
 */
enum class ButtonMode(val id: String, val label: String, val summary: String) {
    /** Momentary only: fires events; its bezel LED is controlled solely by Home Assistant. */
    BUTTON("button", "Button", "Events only · LED controlled by Home Assistant"),

    /** Toggle linked with its LED: short press flips its LED locally and reports the new state to Home Assistant. */
    SWITCH("switch", "Switch", "Short press toggles its LED"),

    /** Local relay control: short press toggles the relay locally and its LED mirrors the relay state. */
    RELAY("relay", "Relay", "Short press toggles the relay · LED follows relay");

    companion object {
        val OPTIONS: List<Pair<String, String>> = entries.map { it.id to it.label }
        val LABELS: List<String> = entries.map { it.label }

        fun fromId(id: String?): ButtonMode = entries.firstOrNull { it.id == id } ?: BUTTON
        fun fromLabel(label: String?): ButtonMode? = entries.firstOrNull { it.label == label }
    }
}

/** Configuration read and written by [RelayPane] and [RelayDefinition]. */
interface RelayConfig {
    /** When true, flipping the wired wall switch toggles the relay locally (edge toggle). */
    var switchLinked: Boolean

    /** Local mode for bezel button [n] (`1..4`, top to bottom). */
    fun buttonMode(n: Int): ButtonMode

    /** Persists the local mode for bezel button [n] (`1..4`). */
    fun setButtonMode(n: Int, mode: ButtonMode)
}

/** In-memory [RelayConfig], for tests and headless defaults. */
class MemoryRelayConfig(
    override var switchLinked: Boolean = DEFAULT_SWITCH_LINKED,
    modes: List<ButtonMode> = List(RelayKeys.BUTTONS.size) { ButtonMode.BUTTON },
) : RelayConfig {
    private val modes = modes.toMutableList()
    override fun buttonMode(n: Int): ButtonMode = modes[n - 1]
    override fun setButtonMode(n: Int, mode: ButtonMode) { modes[n - 1] = mode }

    companion object {
        const val DEFAULT_SWITCH_LINKED = true
    }
}

/** [RelayConfig] backed by the relay pane's `SharedPreferences` (`relay.xml`). */
class RelayPrefs(private val file: SharedPreferences) : RelayConfig {
    override var switchLinked: Boolean
        get() = file.getBoolean(KEY_SWITCH_LINKED, MemoryRelayConfig.DEFAULT_SWITCH_LINKED)
        set(v) { file.edit().putBoolean(KEY_SWITCH_LINKED, v).commit() }

    override fun buttonMode(n: Int): ButtonMode = ButtonMode.fromId(file.getString(buttonModeKey(n), ButtonMode.BUTTON.id))

    override fun setButtonMode(n: Int, mode: ButtonMode) {
        file.edit().putString(buttonModeKey(n), mode.id).commit()
    }

    companion object {
        const val KEY_SWITCH_LINKED = "wall_switch_linked"
        fun buttonModeKey(n: Int) = "button_${n}_mode"
    }
}
