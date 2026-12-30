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
