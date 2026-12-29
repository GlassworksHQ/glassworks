package dev.glassworks.voice

import dev.glassworks.esphome.VoiceEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the panel sends when Home Assistant didn't ask for the wake word's audio (Next-generation voice off, or an older
 * Home Assistant), byte for byte. The frames were recorded with this test before #5323 and may not change.
 */
class UncheckedRunFramesTest {
    @Test fun aRunWithoutTheFlagIsWhatItWas() = VoicePanel().use { panel ->
        panel.connect().use { ha ->
            val c = panel.controller
            ha.subscribe(4)
            assertEquals(emptyList<String>(), ha.received().map { "$it" })

            assertTrue(c.onWakeWord("Hey Jarvis"))
            c.onMicAudio(byteArrayOf(1, 2, 3, 4))
            assertEquals("nothing but the request before the answer",
                listOf("90:080118012205" + "1d0000803f" + "2a0a486579204a6172766973"), ha.received().map { "$it" })
            ha.startResponse()
            ha.received().let { assertEquals(listOf("106:0a0401020304"), it.map { f -> "$f" }) }
            c.onMicAudio(byteArrayOf(5, 6))
            assertEquals(listOf("106:0a020506"), ha.received().map { "$it" })
            assertEquals(listOf(VoiceEvent.WakeDetected, VoiceEvent.Listening), panel.events.toList())

            // A reply that asks something: finished, then the follow-up, which has no wake word.
            ha.event(VoiceEventType.WAKE_WORD_END)
            ha.event(13)
            ha.event(VoiceEventType.STT_VAD_END)
            ha.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
            ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
            assertEquals(emptyList<String>(), ha.received().map { "$it" })
            panel.finishPlayback!!(true)
            assertEquals(listOf("120:0801", "90:08011203616263180122051d0000803f"), ha.received().map { "$it" })
            ha.startResponse()
            ha.received()
            panel.now += 15_001
            c.tick()
            assertEquals(listOf("106:1001"), ha.received().map { "$it" })
            c.cancel()
            assertEquals(listOf("90:"), ha.received().map { "$it" })
        }
    }
}
