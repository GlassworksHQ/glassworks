/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * Opt-in Network ADB (ADB over TCP, port 5556) controlled through a rooted frame's frame agent.
 * Off by default and authenticated through Manage → Security (Home Assistant administrators only);
 * never exposed as an ESPHome entity.
 */
interface NetworkAdb {
    /** User-selectable lease durations when enabling Network ADB. */
    enum class Duration(val key: String, val seconds: Long, val label: String) {
        MIN_30("30m", 30L * 60, "30 mins"),
        HR_1("1h", 3600L, "1 hr"),
        HR_8("8h", 8L * 3600, "8 hrs"),
        DAY_1("1d", 24L * 3600, "1 day"),
        FOREVER("forever", 0L, "Until disabled");

        companion object {
            fun fromKey(key: String?): Duration? = entries.firstOrNull { it.key == key }
        }
    }

    /** Current state published by the frame agent. */
    sealed interface State {
        /** The running frame agent does not support Network ADB yet (update the frame bundle). */
        data object Unsupported : State

        /** Network ADB is off and ready to be enabled. */
        data object Off : State

        /** Network ADB cannot be enabled right now (e.g. ADB key authentication is not active). */
        data class Blocked(val reason: String) : State

        /**
         * Network ADB is active on [port].
         * [remainingSec] is null for "Until disabled", or the remaining seconds for a timed lease.
         * [expiresEpochMs] is null for "Until disabled", or the wall-clock expiry timestamp in ms.
         */
        data class Active(val port: Int, val remainingSec: Long?, val expiresEpochMs: Long?) : State
    }

    /** Result of an enable or disable request. */
    enum class Outcome {
        ENABLED,
        DISABLED,
        INSECURE,
        UNSUPPORTED,
        FAILED,
        NO_ANSWER,
    }

    /** Reads the live state from the frame agent. */
    fun state(): State

    /** Enables Network ADB for [duration], logging [who]. */
    fun enable(duration: Duration, who: String): Outcome

    /** Disables Network ADB immediately, logging [who]. */
    fun disable(who: String): Outcome

    companion object {
        /** Fixed TCP port used for Network ADB (port 5555 stays permanently blocked by glassworks.rc). */
        const val PORT = 5556
    }
}
