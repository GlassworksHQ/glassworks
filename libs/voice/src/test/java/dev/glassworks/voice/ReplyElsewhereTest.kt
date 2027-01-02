package dev.glassworks.voice

import dev.glassworks.esphome.*
import dev.glassworks.voice.VoiceAssistantController.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A reply that sounds somewhere else than on the panel (#5423): the microphone opens only when the player knows it is quiet. */
class ReplyElsewhereTest {
    private val sent = ArrayList<Pair<Int, ProtoMessage>>()
    private val events = ArrayList<VoiceEvent>()
    private val replies = ArrayList<String>()
    private val announced = ArrayList<List<String>>()
    private var done: ((ReplyEnd) -> Unit)? = null
    private var announcementDone: ((Boolean) -> Unit)? = null
    private var streams = false
    private var words = listOf("okay_nabu", "hey_jarvis")
    private var now = 0L

    private val controller = VoiceAssistantController(
        send = { t, p -> sent += t to ProtoMessage(p.toByteArray()); true },
        player = object : UrlPlayer {
            override val streamsReplies get() = streams
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { announced += urls; announcementDone = onDone }
            override fun playReply(url: String, onDone: (ReplyEnd) -> Unit) { replies += url; done = onDone }
            override fun stop() {}
        },
        wakeWords = object : WakeWordCatalog {
            override fun available() = emptyList<WakeWordInfo>()
            override fun activeIds() = words
            override fun setActive(ids: List<String>) {}
        },
        emit = { events += it },
        clock = { now },
    )

    private fun requests() = sent.filter { it.first == Msg.VOICE_ASSISTANT_REQUEST }.map { it.second }
    private fun finished() = sent.filter { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED }.map { it.second.bool(1) }

    /** The second word's assistant answers, with a question if [question]. */
    private fun reply(question: Boolean = true) {
        controller.onSubscribe(true)
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        controller.onStartResponse(0, false)
        controller.onEvent(VoiceEventType.RUN_START, mapOf("url" to "http://ha/stream.mp3"))
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "dinner"))
        controller.onEvent(VoiceEventType.INTENT_PROGRESS, mapOf("tts_start_streaming" to "1"))
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("conversation_id" to "c1", "continue_conversation" to if (question) "1" else "0"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/whole.mp3"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals(State.RESPONDING, controller.currentState)
    }

    @Test fun aPlayerThatNeedsTheWholeReplyGetsItOnce() {
        reply()
        assertEquals(listOf("http://ha/whole.mp3"), replies)
        controller.cancel()
        streams = true
        reply()
        assertEquals(listOf("http://ha/whole.mp3", "http://ha/stream.mp3"), replies)
        assertTrue(announced.isEmpty())
    }

    @Test fun aSpeakerThatIsQuietOpensTheMicrophone() {
        reply()
        done!!(ReplyEnd.QUIET)
        assertEquals(State.STARTING, controller.currentState)
        assertEquals("Hey Jarvis", requests().last().string(5))
        assertFalse(VoiceEvent.Question in events)
    }

    /** Never by itself, and a tap goes on with the assistant that asked, in the same conversation. */
    @Test fun aQuestionWaitsForATapWhileTheSpeakerMayTalk() {
        reply()
        val before = requests().size
        done!!(ReplyEnd.UNSURE)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(VoiceEvent.Question, events.last())
        assertEquals("Home Assistant's satellite is done", listOf(true), finished())
        now += 29_000
        controller.tick()
        assertEquals("the microphone stays closed", before, requests().size)
        assertTrue(controller.answerQuestion())
        val answer = requests().last()
        assertEquals("c1", answer.string(2))
        assertEquals("Hey Jarvis", answer.string(5))
        assertEquals(VoiceEvent.Listening, events.last())
        controller.cancel()
        assertFalse("only once", controller.answerQuestion())
    }

    private fun next(): String {
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        return requests().last().string(2).also { controller.cancel(); controller.onEvent(VoiceEventType.RUN_END, emptyMap()) }
    }

    /** Somebody else has the device: what was said before isn't theirs, whatever the last run was doing just then. */
    @Test fun aNewConversationKeepsNothingOfTheOneBefore() {
        reply(question = false)
        done!!(ReplyEnd.QUIET)
        assertEquals("c1", next())
        controller.newConversation()
        assertEquals("", next())

        reply()
        done!!(ReplyEnd.UNSURE)
        controller.newConversation()
        assertEquals("the question goes", VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())
        assertEquals("", next())

        reply()
        val before = requests().size
        controller.newConversation()
        assertEquals("the reply is said to its end", State.RESPONDING, controller.currentState)
        done!!(ReplyEnd.QUIET)
        assertEquals("and nobody listens after it", State.IDLE to before, controller.currentState to requests().size)
        assertEquals("", next())

        assertTrue(controller.onWakeWord("Hey Jarvis"))
        controller.onStartResponse(0, false)
        controller.newConversation()
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("conversation_id" to "c1", "continue_conversation" to "1"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals("an answer on its way", "", next())
    }

    /** What a panel without touch asks for. */
    @Test fun theWakeWordAnswersAQuestionInTheSameConversation() {
        reply()
        done!!(ReplyEnd.UNSURE)
        now += 29_000
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        val answer = requests().last()
        assertEquals("c1", answer.string(2))
        assertEquals("Hey Jarvis", answer.string(5))
        assertEquals(VoiceEvent.WakeDetected, events.last())
        assertFalse(controller.answerQuestion())
    }

    @Test fun anUnansweredQuestionGoesAfterHalfAMinute() {
        reply()
        done!!(ReplyEnd.UNSURE)
        now += 30_000
        controller.tick()
        assertEquals(VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())
        controller.tick()
        assertEquals("said once", 1, events.count { it == VoiceEvent.Idle })
    }

    @Test fun withoutAQuestionNothingWaits() {
        reply(question = false)
        done!!(ReplyEnd.UNSURE)
        assertEquals(VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())
    }

    @Test fun aReplyThatFailedLeavesNoQuestion() {
        reply()
        done!!(ReplyEnd.FAILED)
        assertEquals(VoiceEvent.Idle, events.last())
        assertEquals(listOf(false), finished())
        assertFalse(controller.answerQuestion())
    }

    /** The wake word, an announcement, a cancel and turning voice off each take the question away. */
    @Test fun aQuestionGoesWhenSomethingElseHappens() {
        reply()
        done!!(ReplyEnd.UNSURE)
        assertTrue(controller.onWakeWord("Okay Nabu"))
        controller.cancel()
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertFalse(controller.answerQuestion())

        reply()
        done!!(ReplyEnd.UNSURE)
        controller.onAnnounce("http://ha/a.mp3", "Dinner", "", startConversation = false)
        assertEquals("announcements stay on the panel", listOf(listOf("http://ha/a.mp3")), announced)
        announcementDone!!(true)
        assertFalse(controller.answerQuestion())

        reply()
        done!!(ReplyEnd.UNSURE)
        assertTrue("there was something to cancel", controller.cancel())
        assertEquals(VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())

        reply()
        done!!(ReplyEnd.UNSURE)
        controller.close()
        assertEquals(VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())
    }

    /** Nobody could be heard answering. */
    @Test fun aMutedMicrophoneLeavesNoQuestion() {
        var muted = true
        controller.microphoneMuted = { muted }
        for (end in listOf(ReplyEnd.UNSURE, ReplyEnd.QUIET)) {
            reply()
            done!!(end)
            assertEquals("$end", State.IDLE to VoiceEvent.Idle, controller.currentState to events.last())
            assertFalse(controller.answerQuestion())
        }
        muted = false
        reply()
        done!!(ReplyEnd.UNSURE)
        assertEquals(VoiceEvent.Question, events.last())
        muted = true
        controller.onMuted()
        assertEquals(VoiceEvent.Idle, events.last())
        assertFalse(controller.answerQuestion())
    }

    /** An app that knows some other way that the speaker is quiet (#5544). */
    @Test fun anAppCanListenForTheAnswerWithoutATap() {
        reply()
        assertFalse("nothing waits yet", controller.answerByItself { false })
        done!!(ReplyEnd.UNSURE)
        assertTrue(controller.answerByItself { false })
        assertEquals("c1", requests().last().string(2))
        assertEquals("the assistant that asked", "Hey Jarvis", requests().last().string(5))
        assertEquals(VoiceEvent.Listening, events.last())
        assertTrue(controller.listensByItself)
        assertFalse("only once", controller.answerByItself { false })
        controller.cancel()
        assertTrue(controller.startListening())
        assertFalse("a tap's", controller.listensByItself)
        controller.cancel()
        assertFalse(controller.answerByItself { false })
    }

    @Test fun speakerCanVetoAutomaticListeningEvenDuringTheMuteCheck() {
        reply()
        done!!(ReplyEnd.UNSURE)
        val before = requests().size
        var quiet = true
        controller.microphoneMuted = { quiet = false; false }
        assertFalse(controller.answerByItself({ quiet }) { false })
        assertEquals(before, requests().size)
        assertTrue(controller.answerQuestion())
    }

    @Test fun byItselfNeverWinsOverMuteALostConnectionOrTheEnd() {
        var muted = false
        controller.microphoneMuted = { muted }
        reply()
        done!!(ReplyEnd.UNSURE)
        val before = requests().size
        muted = true
        assertFalse("muted", controller.answerByItself { false })
        muted = false
        controller.onSubscribe(false)
        assertFalse("nobody there to hear it", controller.answerByItself { false })
        assertFalse(events.last() is VoiceEvent.Error)
        reply()
        done!!(ReplyEnd.UNSURE)
        controller.close()
        assertFalse("voice is off", controller.answerByItself { false })
        assertEquals("only the second question's own run", before + 1, requests().size)
    }

    /** What the microphone hears after [answerByItself]: speech from [after] ms on, and [text]. */
    private fun hears(text: String, after: Long) {
        controller.onStartResponse(0, false)
        controller.onEvent(VoiceEventType.RUN_START, emptyMap())
        now += after
        controller.onEvent(VoiceEventType.STT_VAD_START, emptyMap())
        controller.onEvent(VoiceEventType.STT_VAD_END, emptyMap())
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to text))
    }

    @Test fun theReplysOwnWordsRightAwayEndTheRunAndTheQuestionWaitsAgain() {
        val own = { text: String -> text == "the bedroom light" }
        reply()
        done!!(ReplyEnd.UNSURE)
        assertTrue(controller.answerByItself(own))
        hears("the bedroom light", after = 699)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(VoiceEvent.Question, events.last())
        assertFalse("they aren't the person's", VoiceEvent.Heard("the bedroom light") in events)
        assertFalse("Home Assistant is told to stop", requests().last().bool(1))
        val played = replies.size
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/late.mp3"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals("nothing more of it", played, replies.size)
        assertTrue("a tap answers", controller.answerQuestion())
        hears("the bedroom light", after = 100)
        assertEquals("after a tap they are the person's", State.AWAITING, controller.currentState)
        assertEquals(VoiceEvent.Heard("the bedroom light"), events.last { it is VoiceEvent.Heard })
    }

    @Test fun theSameWordsLaterOrOthersRightAwayAreAnAnswer() {
        for ((text, after) in listOf("the bedroom light" to 700L, "the kitchen" to 100L)) {
            reply()
            done!!(ReplyEnd.UNSURE)
            assertTrue(controller.answerByItself { it == "the bedroom light" })
            hears(text, after)
            assertEquals(text, State.AWAITING, controller.currentState)
            assertEquals(VoiceEvent.Heard(text), events.last { it is VoiceEvent.Heard })
            controller.cancel()
            controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        }
    }

    @Test fun aLateEndOfACancelledReplyAsksNothing() {
        reply()
        val late = done!!
        controller.cancel()
        late(ReplyEnd.UNSURE)
        late(ReplyEnd.QUIET)
        assertEquals(VoiceEvent.Idle, events.last())
        assertEquals(State.IDLE, controller.currentState)
        assertFalse(controller.answerQuestion())
    }
}
