/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.auth.ThreadKnown
import dev.glassworks.radio.RadioMode

/**
 * What setup asks about the radio, in what people own rather than what it speaks: three choices, with Zigbee or Thread
 * inside the two that turn it on. Kiln asks the same (kiln/apps/kiln/src/setup/steps.tsx). Which there are, what's picked
 * and the mode that stands for are all decided here. Pure (RadioAnswersTest).
 */
object RadioAnswers {
    /** What a device speaks. */
    enum class Tech { ZIGBEE, THREAD }

    enum class Choice(private val zigbee: RadioMode?, private val thread: RadioMode?) {
        /** The panel repeats a network there is already. */
        JOIN(RadioMode.ZIGBEE_ROUTER, RadioMode.THREAD_ROUTER),

        /** New devices join a network of the panel's own. */
        CONNECT(RadioMode.ZIGBEE_TCP, RadioMode.THREAD),

        /** Not now. */
        OFF(null, null);

        /** What the radio does then. Null for [OFF]. */
        fun mode(tech: Tech): RadioMode? = if (tech == Tech.ZIGBEE) zigbee else thread
    }

    /** A choice that is there, and which of the two it can be. [Choice.OFF] has neither. */
    data class Offer(val choice: Choice, val techs: List<Tech>)

    /** What is picked so far. A [choice] without its [tech] still waits for that; neither is nothing at all. */
    data class Pick(val choice: Choice? = null, val tech: Tech? = null)

    val NOT_NOW = Pick(Choice.OFF)

    /**
     * The choices to offer, in order. [modes]: what this frame's radio can do. [network]: whether Home Assistant has a Thread
     * network. Where it has none, joining one isn't offered, beside joining a Zigbee network, which nobody can know about.
     * It stays where the radio does it already ([now]), and where somebody has [picked] it before that was known.
     */
    fun offered(modes: Set<RadioMode>, network: ThreadKnown, now: RadioMode, picked: Pick = Pick()): List<Offer> = Choice.entries.mapNotNull { c ->
        val can = Tech.entries.filter { c.mode(it) in modes }
        val kept = now == RadioMode.THREAD_ROUTER || picked == Pick(Choice.JOIN, Tech.THREAD)
        val techs = if (c == Choice.JOIN && network == ThreadKnown.NONE && !kept && can.size > 1) can - Tech.THREAD else can
        Offer(c, techs).takeIf { c == Choice.OFF || techs.isNotEmpty() }
    }

    /** The answer for the [mode] the radio is in. Nothing where none stands for it: any of them would change what it does. */
    fun of(mode: RadioMode, offers: List<Offer>): Pick =
        if (mode == RadioMode.OFF) NOT_NOW else offers.firstNotNullOfOrNull { o -> o.techs.firstOrNull { o.choice.mode(it) == mode }?.let { Pick(o.choice, it) } } ?: Pick()

    /**
     * [choice] was tapped. Back on the one the radio is in ([now]), its half is picked again. Another waits for Zigbee or
     * Thread: nobody guesses. Where there's only one of them, that's it.
     */
    fun choose(choice: Choice, offers: List<Offer>, now: RadioMode): Pick =
        of(now, offers).takeIf { it.choice == choice } ?: still(Pick(choice), offers)

    /** [pick] with what's offered now: a half that's gone isn't picked anymore, and a lone one is. */
    fun still(pick: Pick, offers: List<Offer>): Pick {
        val techs = (offers.firstOrNull { it.choice == pick.choice } ?: return Pick()).techs
        return Pick(pick.choice, pick.tech?.takeIf { it in techs } ?: techs.singleOrNull())
    }

    /** What the radio is asked for with [pick]; null while it says too little. */
    fun mode(pick: Pick): RadioMode? = when {
        pick.choice == Choice.OFF -> RadioMode.OFF
        pick.choice == null || pick.tech == null -> null
        else -> pick.choice.mode(pick.tech)
    }
}
