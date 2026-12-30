/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/** One button per incoming call. Its short pause between taps survives answering and rebuilding the video card. */
class CallAction internal constructor(
    val config: Config,
    private val clock: () -> Long,
    private val pressed: (CallAction) -> Unit,
) {
    data class Config(val label: String, val whenShown: String = BOTH) {
        fun visibleIn(state: Calls.State): Boolean = when (state) {
            is Calls.State.Ringing -> whenShown == BOTH || whenShown == RINGING
            is Calls.State.InCall -> whenShown == BOTH || whenShown == IN_CALL
            else -> false
        }
    }

    /** Accessed on the UI thread, including when a new card takes over from the old one. */
    private var lastPress: Long? = null
    internal val remainingMs: Long get() = lastPress?.let { (PAUSE_MS - (clock() - it)).coerceIn(0L, PAUSE_MS) } ?: 0L

    internal fun press() {
        if (remainingMs > 0) return
        lastPress = clock()
        pressed(this)
    }

    internal companion object {
        const val BOTH = "both"
        const val RINGING = "ringing"
        const val IN_CALL = "in_call"
        private const val PAUSE_MS = 2_000L
    }
}
