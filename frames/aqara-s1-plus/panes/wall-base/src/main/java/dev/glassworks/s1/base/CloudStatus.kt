package dev.glassworks.s1.base

import dev.glassworks.i18n.Catalog

private val T = Catalog("wallbase")

/**
 * What the `aqara_cloud` entity says of Aqara's cloud daemon. Home Assistant gets the English, which automations
 * may compare; the S1's own page shows [inWords], in the panel's language.
 */
object CloudStatus {
    const val UNKNOWN = "unknown"
    const val RUNNING = "running"
    const val STOPPED = "stopped" // init's own word; the pane says why it stopped
    const val BLOCKED = "blocked"
    const val NEEDED = "running (needed by the wall base, LocalService backend)"
    const val PORT_TAKEN = "stopped (UART wall base backend owns ${UartBaseLink.SERIAL_PATH})"

    fun error(state: String): String = "$ERROR${state.ifBlank { UNKNOWN }})"

    /** [status] in the panel's language; a word of init's we don't know (`restarting`) stays as it is. */
    fun inWords(status: String): String = when {
        status == UNKNOWN -> T("wallbase.unknown")
        status == RUNNING -> T("wallbase.cloud.running")
        status == STOPPED -> T("wallbase.cloud.stopped")
        status == BLOCKED -> T("wallbase.cloud.blocked")
        status == NEEDED -> T("wallbase.cloud.needed")
        status == PORT_TAKEN -> T("wallbase.cloud.port_taken", "port" to UartBaseLink.SERIAL_PATH)
        status.startsWith(ERROR) -> T("wallbase.cloud.error", "state" to inWords(status.removePrefix(ERROR).removeSuffix(")")))
        else -> status
    }

    private const val ERROR = "error ("
}
