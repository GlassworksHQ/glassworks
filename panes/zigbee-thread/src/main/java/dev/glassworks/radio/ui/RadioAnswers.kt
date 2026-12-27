/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.auth.ThreadKnown
import dev.glassworks.radio.RadioMode

/**
 * What setup asks about the radio, in what people own rather than what it speaks: three answers on top of its four modes.
 * Which answer is there, which is recommended, and which mode it stands for are all decided here. Pure (RadioAnswersTest).
 */
object RadioAnswers {
    enum class Answer(
        /** What the radio does then. */
        val mode: RadioMode,
    ) {
        /** Into the Thread network Home Assistant has: the panel repeats it. */
        JOIN(RadioMode.THREAD_ROUTER),

        /** New Zigbee devices join this panel. */
        COORDINATE(RadioMode.ZIGBEE_TCP),
        OFF(RadioMode.OFF),

        /** One of the other two modes is on already, set in Settings: it's shown by its own name and can stay. */
        KEEP_ZIGBEE_REPEATER(RadioMode.ZIGBEE_ROUTER),
        KEEP_BORDER_ROUTER(RadioMode.THREAD),
    }

    /**
     * The answers to offer, in order. [modes]: what this frame's radio can do. [network]: whether Home Assistant has a Thread
     * network; joining isn't offered where it has none, and is where it wouldn't say, which an administrator can sort out.
     * [now]: the mode in effect. A radio that can do neither of the first two things offers what it can.
     */
    fun offered(modes: Set<RadioMode>, network: ThreadKnown, now: RadioMode): List<Answer> {
        val keeps = listOf(Answer.KEEP_ZIGBEE_REPEATER, Answer.KEEP_BORDER_ROUTER).filter { it.mode in modes }
        val usual = listOf(Answer.JOIN, Answer.COORDINATE).filter { it.mode in modes }
        val shown = usual.filter { it != Answer.JOIN || network != ThreadKnown.NONE || now == it.mode }
        return shown + keeps.filter { usual.isEmpty() || it.mode == now } + Answer.OFF
    }

    /** Join the network there is; without one, or where that can't be told, not now. */
    fun recommended(offered: List<Answer>, network: ThreadKnown): Answer =
        if (network == ThreadKnown.THERE && Answer.JOIN in offered) Answer.JOIN else Answer.OFF

    fun of(mode: RadioMode): Answer = Answer.entries.first { it.mode == mode }
}
