/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.auth.ThreadKnown
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ui.RadioAnswers.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Setup's three answers about the radio, on top of its modes. */
class RadioAnswersTest {
    private val all = RadioMode.entries.toSet()
    private fun offered(modes: Set<RadioMode> = all, network: ThreadKnown = ThreadKnown.THERE, now: RadioMode = RadioMode.OFF) = RadioAnswers.offered(modes, network, now)

    @Test fun threeAnswersAndTheModeEachStandsFor() {
        assertEquals(listOf(Answer.JOIN, Answer.COORDINATE, Answer.OFF), offered())
        assertEquals(listOf(RadioMode.THREAD_ROUTER, RadioMode.ZIGBEE_TCP, RadioMode.OFF), offered().map { it.mode })
    }

    @Test fun joiningIsRecommendedWithANetworkElseNotNow() {
        assertEquals(Answer.JOIN, RadioAnswers.recommended(offered(), ThreadKnown.THERE))
        assertEquals(Answer.OFF, RadioAnswers.recommended(offered(network = ThreadKnown.NONE), ThreadKnown.NONE))
        assertEquals("whoever isn't an administrator can't see it", Answer.OFF, RadioAnswers.recommended(offered(network = ThreadKnown.UNKNOWN), ThreadKnown.UNKNOWN))
        assertEquals("never a coordinator, which is homework in Home Assistant", emptyList<Answer>(),
            ThreadKnown.entries.map { RadioAnswers.recommended(offered(network = it), it) }.filter { it == Answer.COORDINATE })
    }

    @Test fun joiningIsntOfferedWhereThereIsNothingToJoin() {
        assertEquals(listOf(Answer.COORDINATE, Answer.OFF), offered(network = ThreadKnown.NONE))
        assertTrue("an administrator can still", Answer.JOIN in offered(network = ThreadKnown.UNKNOWN))
        assertTrue("it's on already", Answer.JOIN in offered(network = ThreadKnown.NONE, now = RadioMode.THREAD_ROUTER))
    }

    /** Set in Settings, then setup again: it isn't hidden, nor taken away without a tap. */
    @Test fun oneOfTheOtherTwoStaysWhereItIsOn() {
        assertEquals(listOf(Answer.JOIN, Answer.COORDINATE, Answer.KEEP_ZIGBEE_REPEATER, Answer.OFF), offered(now = RadioMode.ZIGBEE_ROUTER))
        assertEquals(listOf(Answer.JOIN, Answer.COORDINATE, Answer.KEEP_BORDER_ROUTER, Answer.OFF), offered(now = RadioMode.THREAD))
    }

    @Test fun aFrameOffersOnlyWhatItsRadioCanDo() {
        assertEquals(listOf(Answer.COORDINATE, Answer.OFF), offered(setOf(RadioMode.ZIGBEE_TCP, RadioMode.OFF)))
        assertEquals(Answer.OFF, RadioAnswers.recommended(offered(setOf(RadioMode.ZIGBEE_TCP, RadioMode.OFF)), ThreadKnown.THERE))
        assertEquals("neither of the first two: what it can", listOf(Answer.KEEP_ZIGBEE_REPEATER, Answer.OFF), offered(setOf(RadioMode.ZIGBEE_ROUTER, RadioMode.OFF)))
    }

    @Test fun everyModeHasItsAnswer() {
        for (m in RadioMode.entries) {
            assertEquals(m, RadioAnswers.of(m).mode)
            assertTrue("$m can be shown while it's on", RadioAnswers.of(m) in offered(now = m))
        }
    }
}
