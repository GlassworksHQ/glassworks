/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.VoiceEventType
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.voice.VoiceAssistantController
import dev.glassworks.voice.VoiceAssistantController.State
import dev.glassworks.voice.VoiceEvent
import dev.glassworks.voice.WakeWordCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * After a question on a speaker nobody has tested (#5544): when the panel listens by itself, and above all when it doesn't. The voice
 * controller is the real one, so what counts is whether it asks Home Assistant to listen. The reply is 4 s long.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AfterQuestionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = VoicePrefs(app.getSharedPreferences("after-question", 0))
    private val work = FakeWork()
    private val link = FakeLink()
    private val panel = FakePanel()
    private val events = ArrayList<VoiceEvent>()
    private var soon = false
    private var calledOff = 0
    private var inFront = true
    private var asked = 0
    private var length = 4_000L

    /** What happens just before the panel looks whether it is in front, and just before it opens the microphone. */
    private var beforeFront: () -> Unit = {}
    private var beforeOpening: () -> Unit = {}

    private val replies: ReplySpeaker = ReplySpeaker(
        link, panel, prefs, own = { setOf("02:00:00:00:00:01") },
        load = {
            object : ReplyLoad {
                override fun get() = LoadedReply(File("reply"), length)
                override fun close() {}
            }
        },
        changed = {}, work = work,
        listen = { canListen, ownWords -> beforeOpening(); controller.answerByItself(canListen, ownWords) },
        byItself = { controller.listensByItself },
        calledOff = { calledOff++ }, inFront = { beforeFront(); inFront },
    )
    private val controller: VoiceAssistantController = VoiceAssistantController(
        send = { type, p ->
            if (type == Msg.VOICE_ASSISTANT_REQUEST && ProtoMessage(p.toByteArray()).bool(1)) asked++
            true
        },
        player = replies,
        wakeWords = object : WakeWordCatalog {
            override fun available() = emptyList<WakeWordInfo>()
            override fun activeIds() = listOf("okay_nabu")
            override fun setActive(ids: List<String>) {}
        },
        // As AssistPane.dispatch does.
        emit = { e -> events += e; replies.event(e); if (e is VoiceEvent.Question) soon = replies.asked() },
        clock = { work.now },
    )

    private fun state(value: String, attribute: String? = null, entity: String = KITCHEN) {
        link.listener!!.state(HomeAssistantState(HomeAssistantStateId(entity, attribute), value))
        work.pass()
    }

    /** The kitchen's speaker is picked, with [after] for it. */
    private fun ready(after: AfterQuestion, state: String? = "idle", kind: String = other(KITCHEN)) {
        prefs.replySpeaker = KITCHEN
        if (after != AfterQuestion.TAP) prefs.replyAfter = after
        replies.start()
        link.listener!!.available(true)
        work.pass()
        link.answer(QUESTION, players(kind, other(BEDROOM, "Bedroom")))
        state("${PLAYS or ANNOUNCES}", "supported_features")
        if (state != null) state(state)
        controller.onSubscribe(true)
    }

    /** Home Assistant answers the run that is open now, up to the reply's address. */
    private fun answered(heard: String = "dinner", reply: String = QUESTION_TEXT, question: Boolean = true) {
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to heard))
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("conversation_id" to "c1", "continue_conversation" to if (question) "1" else "0"))
        controller.onEvent(VoiceEventType.TTS_START, mapOf("text" to reply))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to URL))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        work.pass()
    }

    private fun streaming() {
        controller.onStartResponse(0, false)
        controller.onEvent(VoiceEventType.RUN_START, emptyMap())
    }

    /** Somebody asks by the wake word, and the reply is on its way to the speaker. */
    private fun ask(question: Boolean = true) {
        assertTrue(controller.onWakeWord("Okay Nabu"))
        streaming()
        answered(question = question)
    }

    private fun accept(success: Boolean = true) { link.answer(link.calls.last().action, HomeAssistantActionResult(success, "")); work.pass() }

    /** The speaker says the reply and shows it. */
    private fun played() {
        accept()
        state("playing")
        work.pass(4_000)
        state("idle")
    }

    /** Nothing opens the microphone in the minute after [runs] runs. */
    private fun staysClosed(why: String, runs: Int = 1) {
        work.pass(60_000)
        assertEquals(why, runs, asked)
    }

    // ---- never

    @Test fun byDefaultTheMicrophoneStaysClosedHoweverTheSpeakerEnds() {
        for ((what, end) in listOf<Pair<String, () -> Unit>>(
            "it played and stopped" to { played() },
            "it answered first" to { accept() },
            "it answered after the sound" to { work.pass(4_500); accept() },
            "it failed" to { accept(success = false); panel.done!!(true); work.pass() },
            "it never answered" to { work.pass(9_000); panel.done!!(true); work.pass() },
        )) {
            asked = 0
            ready(AfterQuestion.TAP)
            ask()
            end()
            work.pass(10_000)
            assertEquals("$what: the question waits", VoiceEvent.Question, events.last())
            assertFalse(what, soon)
            staysClosed(what)
            controller.cancel()
            work.pass(60_000)
        }
    }

    /** What can happen while the panel is on its way to listening by itself. All of it wins. */
    private val stops = listOf<Pair<String, () -> Unit>>(
        "a stop, a mute or a tap that cancels" to { controller.cancel() },
        "voice turned off" to { controller.close(); replies.stopFollowing() },
        "a timer that rings" to { replies.timerRang() },
        "the connection lost" to { link.listener!!.available(false); controller.onSubscribe(false) },
        "another speaker" to { prefs.replySpeaker = BEDROOM; replies.picked() },
        "back to this panel" to { prefs.replySpeaker = ""; replies.picked() },
        "Tap to answer picked" to { prefs.replyAfter = AfterQuestion.TAP; replies.ruleChanged() },
        "the app no longer in front" to { inFront = false },
        "the speaker gone" to { state("unavailable") },
        // Still on at the end: what is over before the reply is sent doesn't matter.
        "something else on the speaker" to { state("playing"); state("idle"); state("playing") },
    )

    /** How far the reply is when it happens. */
    private val phases = listOf<Pair<String, () -> Unit>>(
        "loading" to { work.slow = true },
        "asked" to { },
        "playing" to { accept(); state("playing"); work.pass(1_000) },
        "in the extra wait" to { played(); assertTrue("it is about to listen", soon); work.pass(500) },
    )

    @Test fun whateverComesInBetweenWinsInEveryPhase() {
        for (after in listOf(AfterQuestion.DONE, AfterQuestion.LENGTH)) for ((phase, reach) in phases) for ((what, stop) in stops) AfterQuestionTest().run {
            val why = "$after, $phase: $what"
            prefs.replySpeaker = ""
            ready(after)
            // This one's own actions, not the outer test's.
            val (_, getThere) = phases.first { it.first == phase }
            if (phase == "loading") getThere()
            ask()
            if (phase != "loading") getThere()
            val before = asked
            stops.first { it.first == what }.second()
            work.pass()
            work.slow = false
            work.run()
            // The rest of the reply, as far as somebody still hears it.
            panel.done?.invoke(true)
            if (phase != "in the extra wait" && link.calls.any { it.action == PLAY } && what != "the connection lost") { accept(); state("playing"); work.pass(4_000); state("idle") }
            work.pass(20_000)
            assertNull("$why: by itself", replies.last?.listenedMs)
            // A speaker that was never asked is silent: the panel said the reply, and listens as it always does.
            if (link.calls.any { it.action == PLAY }) assertEquals(why, before, asked)
        }
    }

    @Test fun aSpeakerWithMusicOnWaitsForATap() {
        // Each on its own: a speaker that may still start the reply before would keep the microphone closed for the wrong reason.
        for (after in listOf(AfterQuestion.DONE, AfterQuestion.LENGTH)) AfterQuestionTest().run {
            prefs.replySpeaker = ""
            ready(after, state = "playing")
            ask()
            accept()
            staysClosed("$after: the music is no sign of the reply's end")
        }
    }

    @Test fun aReplyThePanelHadToSayWaitsForATap() {
        ready(AfterQuestion.LENGTH)
        ask()
        accept(success = false)
        panel.done!!(true)
        work.pass()
        assertEquals("the speaker may still start", VoiceEvent.Question, events.last())
        staysClosed("the panel's own silence says nothing about the speaker")
    }

    @Test fun withoutAQuestionNothingListens() {
        ready(AfterQuestion.LENGTH)
        ask(question = false)
        played()
        assertEquals(VoiceEvent.Idle, events.last())
        staysClosed("nobody asked anything")
    }

    @Test fun anotherGlassworksPanelIgnoresTheSetting() {
        ready(AfterQuestion.LENGTH, kind = player(KITCHEN))
        assertFalse("nothing to pick there", replies.asksAfter)
        assertEquals(AfterQuestion.TAP, replies.after)
        ask()
        accept()
        staysClosed("its length alone never counts")
    }

    // ---- when the speaker is done

    @Test fun whenItIsDoneThePanelListensAfterTheExtraWait() {
        ready(AfterQuestion.DONE)
        ask()
        played()
        assertEquals("a tap works from here on", VoiceEvent.Question, events.last())
        work.pass(999)
        assertEquals(1, asked)
        work.pass(1)
        assertEquals("1 s to start with", 2, asked)
        assertEquals(VoiceEvent.Listening, events.last())
        assertEquals(0, calledOff)
        assertEquals(4_000L, replies.last!!.millis)
        assertEquals("from the call", 5_000L, replies.last!!.listenedMs)
    }

    @Test fun anAnswerAfterTheSoundIsTheEndToo() {
        ready(AfterQuestion.DONE)
        ask()
        work.pass(5_200)
        accept()
        work.pass(1_000)
        assertEquals("a HomePod's", 2, asked)
    }

    @Test fun aSpeakerThatNeverShowsItsEndSaysSoOnThePage() {
        ready(AfterQuestion.DONE)
        ask()
        accept()
        staysClosed("it only said that it got the reply")
        assertTrue(replies.last!!.noEnd)
        assertTrue("After its length" in AssistDefinition.lastLine(replies.last, false))
        controller.cancel()
        ask()
        work.pass(5_000)
        accept()
        staysClosed("known to answer first, it was only slow", runs = 2)
    }

    @Test fun aReplyCutShortOnceDoesntSpoilTheSpeakerForGood() {
        ready(AfterQuestion.DONE)
        ask()
        work.pass(1_500)
        accept()
        staysClosed("somebody stopped the HomePod halfway, and it answers then")
        controller.cancel()
        ask()
        work.pass(5_200)
        accept()
        staysClosed("one answer after the sound isn't enough yet", runs = 2)
        controller.cancel()
        ask()
        work.pass(5_200)
        accept()
        work.pass(1_000)
        assertEquals("it answers when it is done after all", 4, asked)
    }

    @Test fun aShortReplySaysNothingAboutHowASpeakerAnswers() {
        ready(AfterQuestion.DONE)
        prefs.answersFirst = KITCHEN
        length = 2_000
        repeat(3) {
            ask()
            work.pass(2_500)
            accept()
            staysClosed("it may only be slow to say that it got the reply", runs = it + 1)
            controller.cancel()
        }
    }

    /** #5544, the second review: a HomePod that somebody stopped once was talked over by the panel from then on. */
    @Test fun afterAReplyWasStoppedTheNextLongOneIsLeftToTheSpeaker() {
        for (after in listOf(AfterQuestion.TAP, AfterQuestion.DONE)) for (stoppedAt in listOf(1_500L, 600L)) AfterQuestionTest().run {
            val why = "$after, stopped after $stoppedAt ms"
            prefs.replySpeaker = ""
            length = 10_000
            ready(after)
            ask()
            work.pass(stoppedAt)
            accept()
            staysClosed(why)
            controller.cancel()
            // One stopped so soon looks like a speaker that always answers first. Then the panel does say one more, and learns from it.
            if (stoppedAt < 1_000) {
                ask()
                work.pass(8_000)
                assertEquals("$why: taken for a missing answer", 1, panel.played.size)
                work.pass(100)
                link.answer(PLAY, HomeAssistantActionResult(true, "")) // as the panel stops it
                work.pass()
                panel.done!!(true)
                work.pass()
                staysClosed(why, runs = 2)
                controller.cancel()
            }
            assertEquals(why, "", prefs.answersFirst)
            val before = asked
            val said = panel.played.size
            for (n in 1..2) {
                ask()
                work.pass(10_600)
                assertEquals("$why: the speaker still says it", said, panel.played.size)
                accept()
                work.pass(if (after == AfterQuestion.DONE && n == 2) 1_000 else 11_000) // without a known end, its length counts from the answer
                assertEquals("$why: over", if (after == AfterQuestion.DONE && n == 2) VoiceEvent.Listening else VoiceEvent.Question, events.last())
                if (n == 1) { controller.cancel(); work.pass(60_000) } // after an end that isn't known, the panel is careful for a minute
            }
            assertEquals("$why: trusted again after one full reply", if (after == AfterQuestion.DONE) before + 3 else before + 2, asked)
        }
    }

    @Test fun aReplyThePanelStoppedItselfTeachesNothing() {
        ready(AfterQuestion.DONE)
        ask()
        work.pass(400)
        controller.cancel()
        work.pass(100)
        link.answer(PLAY, HomeAssistantActionResult(true, ""))
        work.pass(60_000)
        assertEquals("", prefs.answersFirst)
        ask()
        work.pass(5_200)
        accept()
        work.pass(1_000)
        assertEquals(3, asked)
    }

    // ---- a rule that doesn't fit the speaker

    @Test fun nothingCanBePickedBeforeItIsKnownWhatTheSpeakerIs() {
        prefs.replySpeaker = KITCHEN
        replies.start()
        link.listener!!.available(true)
        work.pass()
        assertFalse("no list yet", replies.takes(AfterQuestion.LENGTH))
        link.answer(QUESTION, players(other(KITCHEN, from = "sonos"), other(BEDROOM, "Bedroom")))
        state("${PLAYS or ANNOUNCES}", "supported_features")
        state("idle")
        assertTrue(replies.takes(AfterQuestion.LENGTH))
        assertFalse("a Sonos", replies.takes(AfterQuestion.DONE))
        prefs.replySpeaker = BEDROOM
        assertFalse("the list was asked about the other one", replies.takes(AfterQuestion.LENGTH))
        replies.picked()
        work.pass()
        state("1", "supported_features", BEDROOM)
        state("idle", entity = BEDROOM)
        assertEquals(ReplySpeaker.Status.CANNOT_PLAY, replies.status)
        assertFalse("it can't play", replies.takes(AfterQuestion.LENGTH))
        assertTrue(replies.takes(AfterQuestion.TAP))
    }

    @Test fun aSavedChoiceDoesNotEnableOtherRulesBeforeTheSpeakerIsKnownAgain() {
        ready(AfterQuestion.LENGTH, kind = other(KITCHEN, from = "sonos"))
        prefs.replyWait = 3f
        link.listener!!.available(false)
        link.listener!!.available(true)
        work.pass()
        assertTrue(replies.takes(AfterQuestion.TAP))
        assertTrue(replies.takes(AfterQuestion.LENGTH))
        assertFalse(replies.takes(AfterQuestion.DONE))
        link.answer(QUESTION, players(other(KITCHEN, from = "sonos")))
        work.pass()
        assertEquals(AfterQuestion.LENGTH, replies.after)
        assertEquals(3f, prefs.replyWait)
    }

    @Test fun rightAfterAPickTheListSaysWhetherTheSpeakerCanPlay() {
        prefs.replySpeaker = KITCHEN
        replies.start()
        link.listener!!.available(true)
        work.pass()
        link.answer(QUESTION, players(other(KITCHEN), other(BEDROOM, "Bedroom", features = 1)))
        work.pass()
        assertTrue("it plays, and its state isn't here yet", replies.takes(AfterQuestion.LENGTH))
        prefs.replySpeaker = BEDROOM
        replies.picked()
        work.pass()
        assertFalse("a TV that can only be turned on", replies.takes(AfterQuestion.LENGTH))
        state("unavailable", entity = BEDROOM)
        assertFalse("the same while it can't be reached", replies.takes(AfterQuestion.LENGTH))
    }

    @Test fun aRuleThatDoesntFitIsDroppedOnceTheListIsThere() {
        for ((what, kind) in listOf("a Sonos" to other(KITCHEN, from = "sonos"), "another panel" to player(KITCHEN))) {
            prefs.replySpeaker = ""
            ready(AfterQuestion.DONE, kind = kind)
            assertEquals(what, AfterQuestion.TAP, prefs.replyAfter)
            // The same speaker, now as a kind it would fit.
            link.listener!!.available(false)
            link.listener!!.available(true)
            work.pass()
            link.answer(QUESTION, players(other(KITCHEN)))
            state("idle")
            assertEquals("$what: it doesn't come back", AfterQuestion.TAP, replies.after)
        }
        prefs.replySpeaker = ""
        ready(AfterQuestion.LENGTH, kind = other(KITCHEN, from = "sonos"))
        assertEquals("one that fits stays", AfterQuestion.LENGTH, prefs.replyAfter)
        state("1", "supported_features")
        assertEquals(ReplySpeaker.Status.CANNOT_PLAY, replies.status)
        state("${PLAYS or ANNOUNCES}", "supported_features")
        assertEquals("also over a moment in which the speaker can't play", AfterQuestion.LENGTH, replies.after)
    }

    // ---- trying a choice right after making it

    @Test fun aChoiceCountsFromTheNextReplyOn() {
        for (first in listOf(AfterQuestion.TAP, AfterQuestion.DONE)) AfterQuestionTest().run {
            prefs.replySpeaker = ""
            ready(first)
            ask()
            accept()
            work.pass(12_000)
            assertEquals("$first: it never says when it is done", 1, asked)
            controller.cancel()
            prefs.replyAfter = AfterQuestion.LENGTH
            replies.ruleChanged()
            ask()
            accept()
            work.pass(6_000)
            assertEquals("$first: less than a minute after the other reply", 3, asked)
        }
    }

    @Test fun aReplyTheSpeakerMayStillStartKeepsTheMicrophoneClosedWhateverIsPicked() {
        ready(AfterQuestion.TAP)
        ask()
        accept(success = false)
        panel.done!!(true)
        work.pass()
        prefs.replyAfter = AfterQuestion.LENGTH
        replies.ruleChanged()
        ask()
        accept()
        work.pass(20_000)
        assertEquals(2, asked)
    }

    // ---- after the reply's length

    @Test fun aPlayerStillBufferingAtTheEndOfTheLengthLeavesTheQuestionForATap() {
        ready(AfterQuestion.LENGTH)
        ask()
        accept()
        work.pass(200)
        state("buffering")
        work.pass(5_800)
        assertEquals(1, asked)
        assertFalse(soon)
        assertTrue(controller.answerQuestion())
    }

    @Test fun afterBufferingTheLengthStartsAtPlaying() {
        ready(AfterQuestion.LENGTH)
        ask()
        accept()
        state("buffering")
        work.pass(2_000)
        state("playing")
        work.pass(4_000)
        state("idle")
        work.pass(1_999)
        assertEquals(1, asked)
        work.pass(1)
        assertEquals(2, asked)
    }

    @Test fun bufferingDuringTheExtraWaitCallsItOff() {
        ready(AfterQuestion.LENGTH)
        ask()
        accept()
        work.pass(4_500)
        assertTrue(soon)
        state("buffering")
        work.pass(1_500)
        assertEquals(1, calledOff)
        assertEquals(1, asked)
        assertTrue(controller.answerQuestion())
    }

    private fun needsKnownRest(initial: String?) {
        ready(AfterQuestion.LENGTH, state = initial)
        ask()
        assertEquals(PLAY, link.calls.last().action)
        accept()
        work.pass(10_000)
        assertEquals(1, asked)
        assertFalse(soon)
        assertTrue(controller.answerQuestion())
    }

    @Test fun unknownIsNotEvidenceOfRest() = needsKnownRest("unknown")
    @Test fun noStateYetIsNotEvidenceOfRest() = needsKnownRest(null)

    @Test fun latePlaybackFromAnUnknownStatePreventsADuplicateButDoesNotOpenTheMicrophone() {
        ready(AfterQuestion.LENGTH, state = "unknown")
        ask()
        assertEquals(1, link.count(PLAY))
        // No service answer yet. The reply is still playing at the nine-second fallback deadline.
        work.pass(5_500)
        state("playing")
        work.pass(3_500)
        assertTrue(panel.played.isEmpty())
        assertEquals(0, link.count(STOP))
        work.pass(500)
        state("idle")
        work.pass(4_000)
        assertTrue(panel.played.isEmpty())
        assertEquals(1, asked)
        assertFalse(soon)
        assertTrue(controller.answerQuestion())
    }

    @Test fun bufferingJustBeforeTheControllerOpensStillWins() {
        ready(AfterQuestion.LENGTH)
        beforeOpening = { link.listener!!.state(HomeAssistantState(HomeAssistantStateId(KITCHEN, null), "buffering")) }
        ask()
        accept()
        work.pass(6_000)
        assertEquals(1, asked)
        assertEquals(1, calledOff)
        assertTrue(controller.answerQuestion())
    }

    @Test fun bufferingWhileCheckingTheForegroundStillWins() {
        ready(AfterQuestion.LENGTH)
        // The worker is still inside inFront(), so it cannot run the queued state callback yet.
        beforeFront = { link.listener!!.state(HomeAssistantState(HomeAssistantStateId(KITCHEN, null), "buffering")) }
        ask()
        accept()
        work.pass(6_000)
        assertEquals(1, asked)
        assertEquals(1, calledOff)
        assertTrue(controller.answerQuestion())
    }

    @Test fun afterTheLengthTheClockStartsAtTheAnswerOrAtPlaying() {
        prefs.replyWait = 0f
        ready(AfterQuestion.LENGTH)
        assertEquals("another choice brings its own wait", 2f, prefs.replyWait)
        ask()
        work.pass(300)
        accept()
        work.pass(5_999)
        assertEquals(1, asked)
        work.pass(1)
        assertEquals("4 s and 2 s after the answer", 2, asked)
        streaming()
        answered()
        accept()
        work.pass(1_000)
        state("playing")
        work.pass(4_000)
        assertEquals("it still says that it plays", VoiceEvent.Speaking, events.last())
        work.pass(1_000)
        state("idle")
        work.pass(1_999)
        assertEquals(2, asked)
        work.pass(1)
        assertEquals(3, asked)
    }

    @Test fun aSpeakerThatSaysItIsDoneTooEarlyStillGetsItsLength() {
        ready(AfterQuestion.LENGTH)
        ask()
        accept()
        state("playing")
        work.pass(3_000)
        state("idle")
        work.pass(2_999)
        assertEquals(1, asked)
        work.pass(1)
        assertEquals(2, asked)
    }

    @Test fun theExtraWaitIsThePersons() {
        ready(AfterQuestion.LENGTH)
        prefs.replyWait = 0.4f
        ask()
        accept()
        work.pass(4_399)
        assertEquals(1, asked)
        work.pass(1)
        assertEquals(2, asked)
        prefs.replyWait = 99f
        assertEquals("the longest", 5f, prefs.replyWait)
    }

    // ---- during the wait

    @Test fun aTapDuringTheWaitListensAtOnce() {
        ready(AfterQuestion.LENGTH)
        ask()
        played()
        work.pass(100)
        assertTrue(controller.answerQuestion())
        assertEquals(2, asked)
        work.pass(30_000)
        assertEquals("only once", 2, asked)
        assertNull("the panel didn't do it by itself", replies.last!!.listenedMs)
    }

    @Test fun theWakeWordWorksDuringTheWait() {
        ready(AfterQuestion.LENGTH)
        ask()
        played()
        work.pass(100)
        assertTrue(controller.onWakeWord("Okay Nabu"))
        assertEquals(2, asked)
        work.pass(30_000)
        assertEquals("only once", 2, asked)
    }

    @Test fun aCalledOffWaitLeavesTheQuestionForATap() {
        ready(AfterQuestion.DONE)
        ask()
        played()
        state("playing")
        assertEquals("the panel's music goes on", 1, calledOff)
        assertEquals(VoiceEvent.Question, events.last())
        work.pass(5_000)
        assertEquals(1, asked)
        assertTrue(controller.answerQuestion())
        assertEquals(State.STARTING, controller.currentState)
    }

    @Test fun anotherChoiceOrAnotherWaitEndsTheWait() {
        val changes = listOf<Pair<String, (VoicePrefs) -> Unit>>(
            "another choice" to { it.replyAfter = if (it.replyAfter == AfterQuestion.DONE) AfterQuestion.LENGTH else AfterQuestion.DONE },
            "a longer wait" to { it.replyWait = 5f },
            "a shorter wait" to { it.replyWait = 0.7f },
        )
        for (after in listOf(AfterQuestion.DONE, AfterQuestion.LENGTH)) for ((what, change) in changes) AfterQuestionTest().run {
            val why = "$after: $what"
            prefs.replySpeaker = ""
            ready(after)
            ask()
            played()
            work.pass(500)
            change(prefs)
            replies.ruleChanged()
            work.pass(10_000)
            assertEquals(why, 1, asked)
            assertEquals("$why: the music goes on", 1, calledOff)
            assertTrue("$why: a tap answers", controller.answerQuestion())
        }
    }

    @Test fun aRulePickedDuringTheReplyIsForTheNextOne() {
        ready(AfterQuestion.DONE)
        ask()
        prefs.replyAfter = AfterQuestion.LENGTH
        replies.ruleChanged()
        played()
        assertFalse(soon)
        staysClosed("the reply ended by the old rule")
    }

    @Test fun whateverGoesWrongAtTheEndOfTheWaitTheMusicGoesOn() {
        for (where in listOf("in front", "opening")) AfterQuestionTest().run {
            prefs.replySpeaker = ""
            val fails = { error("Android had a bad moment") }
            if (where == "in front") beforeFront = fails else beforeOpening = fails
            ready(AfterQuestion.DONE)
            ask()
            played()
            work.pass(1_000)
            assertEquals(where, 1, calledOff)
            assertEquals(where, 1, asked)
            assertTrue("$where: a tap answers", controller.answerQuestion())
        }
    }

    @Test fun aTimerThatRingsAtTheLastMomentStillWins() {
        ready(AfterQuestion.DONE)
        beforeFront = { replies.timerRang() }
        ask()
        played()
        work.pass(1_000)
        assertEquals(1, asked)
        assertEquals(1, calledOff)
    }

    @Test fun aTapAtTheVeryEndOfTheWaitIsThePersons() {
        ready(AfterQuestion.DONE)
        beforeOpening = { Thread { controller.answerQuestion() }.apply { start(); join() } }
        ask()
        played()
        work.pass(1_000)
        assertEquals("only the tap's run", 2, asked)
        assertNull(replies.last!!.listenedMs)
        streaming()
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "the bedroom light"))
        assertFalse("nobody doubts what a person says after a tap", replies.heardItself)
    }

    @Test fun aTimerStopsMatteringOnceSomebodySaysTheWakeWord() {
        ready(AfterQuestion.DONE)
        replies.timerRang()
        ask()
        played()
        work.pass(1_000)
        assertEquals("the wake word turned it off first", 2, asked)
    }

    // ---- hearing itself

    /** The panel listens by itself and hears [heard], from [startsAt] ms on. */
    private fun round(heard: String, startsAt: Long = 2_000) {
        played()
        work.pass(1_000)
        streaming()
        work.pass(startsAt)
        controller.onEvent(VoiceEventType.STT_VAD_START, emptyMap())
        controller.onEvent(VoiceEventType.STT_VAD_END, emptyMap())
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to heard))
        work.pass()
    }

    @Test fun afterThreeRoundsByItselfItWaitsForAPerson() {
        ready(AfterQuestion.DONE)
        ask()
        repeat(3) { n ->
            round("the first one $n")
            assertEquals(n + 2, asked)
            answered(heard = "the first one $n")
        }
        played()
        assertFalse(soon)
        staysClosed("three times is enough", runs = 4)
        controller.cancel()
        ask()
        played()
        work.pass(1_000)
        assertEquals("the wake word starts over", 6, asked)
    }

    @Test fun itsOwnWordsRightAwayStopTheRunAndTheQuestionWaitsAgain() {
        ready(AfterQuestion.DONE)
        ask()
        round("the bedroom light.", startsAt = 100)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(VoiceEvent.Question, events.last())
        assertFalse("not again by itself", soon)
        assertTrue(replies.heardItself)
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("conversation_id" to "c1", "continue_conversation" to "1"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to URL))
        work.pass(5_000)
        assertEquals("nothing more of that run", 1, link.count(PLAY))
        assertTrue("a person can still answer", controller.answerQuestion())
    }

    @Test fun theSameWordsFromAPersonAreAnAnswerAndTheNextQuestionWaitsForATap() {
        ready(AfterQuestion.DONE)
        ask()
        round("The bedroom light")
        assertEquals("nothing is thrown away", State.AWAITING, controller.currentState)
        assertEquals(VoiceEvent.Heard("The bedroom light"), events.last { it is VoiceEvent.Heard })
        answered(heard = "The bedroom light")
        assertTrue(replies.heardItself)
        played()
        assertFalse(soon)
        staysClosed("to be sure", runs = 2)
        prefs.replyWait = 2.5f
        replies.ruleChanged()
        assertFalse("the longer wait it asked for", replies.heardItself)
    }

    @Test fun aLongerWaitGivesThePanelAnotherChance() {
        for ((wait, again) in listOf(2f to true, 0.5f to false)) AfterQuestionTest().run {
            prefs.replySpeaker = ""
            ready(AfterQuestion.DONE)
            ask()
            round("The bedroom light")
            assertTrue(replies.heardItself)
            prefs.replyWait = wait
            replies.ruleChanged()
            assertEquals("$wait s: the page's advice", !again, replies.heardItself)
            answered()
            played()
            work.pass(5_000)
            assertEquals("$wait s", if (again) 3 else 2, asked)
        }
    }

    @Test fun ownWordsAreTheReplysEndAtLeastTwo() {
        assertTrue(OwnWords.endOf(QUESTION_TEXT, "bedroom light"))
        assertTrue(OwnWords.endOf(QUESTION_TEXT, "Or the bedroom light, the kitchen please"))
        assertFalse("one word is an answer", OwnWords.endOf("Yes or no?", "No"))
        assertFalse(OwnWords.endOf(QUESTION_TEXT, "the kitchen light"))
        assertFalse(OwnWords.endOf(QUESTION_TEXT, ""))
        assertFalse(OwnWords.endOf("", "bedroom light"))
    }

    // ---- kinds of speakers

    @Test fun aSonosNeverGetsWhenItIsDone() {
        ready(AfterQuestion.DONE, kind = other(KITCHEN, from = "sonos"))
        assertTrue(replies.asksAfter)
        assertFalse(replies.showsEnd)
        assertEquals("stored from elsewhere, it is a tap", AfterQuestion.TAP, replies.after)
        ask()
        work.pass(4_500)
        accept()
        staysClosed("a slow answer isn't the end")
    }

    @Test fun musicAssistantPlaysTheReplyWithoutItsChime() {
        ready(AfterQuestion.TAP, kind = other(KITCHEN, from = "music_assistant"))
        ask()
        val call = link.calls.last()
        assertEquals("music_assistant.play_announcement", call.action)
        assertEquals(mapOf("entity_id" to KITCHEN, "url" to URL, "use_pre_announce" to "false"), call.data)
    }

    @Test fun anotherSpeakerStartsWithATap() {
        ready(AfterQuestion.LENGTH)
        prefs.replyWait = 3f
        prefs.replySpeaker = BEDROOM
        assertEquals(AfterQuestion.TAP, prefs.replyAfter)
        prefs.replyAfter = AfterQuestion.LENGTH
        assertEquals(2f, prefs.replyWait)
    }

    private companion object {
        const val QUESTION_TEXT = "Do you mean the kitchen light or the bedroom light?"
    }
}
