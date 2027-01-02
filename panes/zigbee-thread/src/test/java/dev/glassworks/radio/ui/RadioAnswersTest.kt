/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.auth.ThreadKnown
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ui.RadioAnswers.Choice
import dev.glassworks.radio.ui.RadioAnswers.Offer
import dev.glassworks.radio.ui.RadioAnswers.Pick
import dev.glassworks.radio.ui.RadioAnswers.Tech
import org.junit.Assert.assertEquals
import org.junit.Test

/** Setup's three choices about the radio, with Zigbee or Thread inside, on top of its modes. */
class RadioAnswersTest {
    private val all = RadioMode.entries.toSet()
    private val both = Tech.entries.toList()
    private fun offered(modes: Set<RadioMode> = all, network: ThreadKnown = ThreadKnown.THERE, now: RadioMode = RadioMode.OFF, picked: Pick = Pick()) =
        RadioAnswers.offered(modes, network, now, picked)

    @Test fun theChoicesStandForTheSameFiveModes() {
        assertEquals(listOf(Offer(Choice.JOIN, both), Offer(Choice.CONNECT, both), Offer(Choice.OFF, emptyList())), offered())
        assertEquals(mapOf(
            Pick(Choice.JOIN, Tech.ZIGBEE) to "zigbee_router", Pick(Choice.JOIN, Tech.THREAD) to "thread_router",
            Pick(Choice.CONNECT, Tech.ZIGBEE) to "zigbee_tcp", Pick(Choice.CONNECT, Tech.THREAD) to "thread",
            RadioAnswers.NOT_NOW to "off",
        ), (offered().flatMap { o -> o.techs.map { Pick(o.choice, it) } } + RadioAnswers.NOT_NOW).associateWith { RadioAnswers.mode(it)?.id })
    }

    @Test fun aChoiceWithoutItsHalfAsksForNothing() {
        for (c in listOf(Choice.JOIN, Choice.CONNECT)) {
            val pick = RadioAnswers.choose(c, offered(), RadioMode.OFF)
            assertEquals("nobody guesses", Pick(c), pick)
            assertEquals(null, RadioAnswers.mode(pick))
        }
        assertEquals(null, RadioAnswers.mode(Pick()))
    }

    @Test fun withNoThreadNetworkOnlyThatHalfOfJoiningGoes() {
        assertEquals(listOf(Offer(Choice.JOIN, listOf(Tech.ZIGBEE)), Offer(Choice.CONNECT, both), Offer(Choice.OFF, emptyList())), offered(network = ThreadKnown.NONE))
        assertEquals("an administrator can still", offered(), offered(network = ThreadKnown.UNKNOWN))
        assertEquals("the radio does it already", offered(), offered(network = ThreadKnown.NONE, now = RadioMode.THREAD_ROUTER))
        assertEquals("somebody picked it first", offered(), offered(network = ThreadKnown.NONE, picked = Pick(Choice.JOIN, Tech.THREAD)))
        assertEquals("never the whole choice", listOf(Offer(Choice.JOIN, listOf(Tech.THREAD)), Offer(Choice.OFF, emptyList())),
            offered(setOf(RadioMode.OFF, RadioMode.THREAD_ROUTER), ThreadKnown.NONE))
    }

    @Test fun aFrameOffersOnlyWhatItsRadioCanDo() {
        val offers = offered(setOf(RadioMode.ZIGBEE_TCP, RadioMode.OFF))
        assertEquals(listOf(Offer(Choice.CONNECT, listOf(Tech.ZIGBEE)), Offer(Choice.OFF, emptyList())), offers)
        assertEquals("the only one there is", Pick(Choice.CONNECT, Tech.ZIGBEE), RadioAnswers.choose(Choice.CONNECT, offers, RadioMode.OFF))
        assertEquals(listOf(Offer(Choice.OFF, emptyList())), offered(setOf(RadioMode.OFF)))
    }

    @Test fun everyModeIsShownAsItIs() {
        for (m in RadioMode.entries) for (n in ThreadKnown.entries) assertEquals("$m, $n", m, RadioAnswers.mode(RadioAnswers.of(m, offered(network = n, now = m))))
        assertEquals("one this frame has no more picks nothing", Pick(), RadioAnswers.of(RadioMode.ZIGBEE_ROUTER, offered(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP))))
    }

    @Test fun backOnThePanelsOwnChoiceItsHalfIsPickedAgain() {
        assertEquals(Pick(Choice.JOIN, Tech.THREAD), RadioAnswers.choose(Choice.JOIN, offered(), RadioMode.THREAD_ROUTER))
        assertEquals(Pick(Choice.CONNECT), RadioAnswers.choose(Choice.CONNECT, offered(), RadioMode.THREAD_ROUTER))
    }

    @Test fun whatsOfferedLaterKeepsThePickWhereItCan() {
        assertEquals(Pick(Choice.CONNECT, Tech.THREAD), RadioAnswers.still(Pick(Choice.CONNECT, Tech.THREAD), offered(network = ThreadKnown.NONE)))
        assertEquals(Pick(), RadioAnswers.still(Pick(Choice.JOIN), offered(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP))))
    }
}
