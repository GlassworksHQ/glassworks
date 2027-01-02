/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * Why a call is over when nobody here ended it. [key] is its line in the shard's words, with the other side's `name`.
 * baresip gives the reason as text: a SIP answer ("486 Busy Here"), or an error of its own ("Connection timed out").
 */
enum class CallEnd(val key: String) {
    /** The other side hung up. */
    HUNG_UP("intercom.ended.hung_up"),
    /** The call was on, and then it broke off. */
    LOST("intercom.ended.lost"),
    DECLINED("intercom.panel.declined"),
    NO_ANSWER("intercom.ended.no_answer"),
    /** Nothing at the door station's or the server's address answered. */
    UNREACHABLE("intercom.ended.unreachable"),
    UNKNOWN_NUMBER("intercom.ended.unknown"),
    REFUSED("intercom.ended.refused"),
    FAILED("intercom.panel.failed"),
    /** Somebody tapped Answer, and baresip couldn't. */
    CANT_ANSWER("intercom.problem.cant_answer"),
    ;

    companion object {
        private val CODE = Regex("^([3-6][0-9]{2})\\b")
        // baresip's own words, of which a dot stands for a space.
        private val BUSY = Regex("busy|decline")
        private val RANG_OUT = Regex("local.timeout")
        private val NOBODY_THERE = Regex("timeout|timed.out|unreachable|refused|no.route")
        private val THEY_HUNG_UP = Regex("reset.by.peer")
        private val NOTHING_TO_SAY = Regex("^$|rejected.by.user|\\bnormal\\b|transfer|replaced|user-agent.deleted")

        /** A call this panel placed closed with [reason] before it was on. */
        fun ofCall(reason: String): CallEnd {
            val r = reason.trim().lowercase()
            return when (CODE.find(r)?.value?.toInt()) {
                486, 600, 603 -> DECLINED
                408, 480, 487 -> NO_ANSWER
                404, 410, 484, 604 -> UNKNOWN_NUMBER
                401, 403, 407 -> REFUSED
                null -> when {
                    BUSY in r -> DECLINED
                    RANG_OUT in r -> NO_ANSWER
                    NOBODY_THERE in r -> UNREACHABLE
                    else -> FAILED
                }
                else -> FAILED
            }
        }

        /**
         * A call that was on closed with [reason]; null when there's nothing to explain. A BYE from the other side
         * reads "Connection reset by peer" (re's sipsess), so that's a hang-up, never a lost connection.
         */
        fun ofTalk(reason: String): CallEnd? {
            val r = reason.trim().lowercase()
            return when {
                NOTHING_TO_SAY in r -> null
                THEY_HUNG_UP in r -> HUNG_UP
                else -> LOST
            }
        }
    }
}
