package dev.glassworks.esphome

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Voice and the device's key, with a key store as every device has one. Without a key voice works for any client, as
 * docs/esphome.md says ("What works without encryption"). With one, only for a client that holds it.
 */
class VoiceEncryptionTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val changes = LinkedBlockingQueue<Pair<VoiceSubscription, Boolean>>()
    private val events = LinkedBlockingQueue<Int>()
    private lateinit var server: ApiServer

    private fun serve(key: ByteArray?) {
        val identity = DeviceIdentity("test-panel", "Test Panel", "02:00:00:00:00:01", "2026.12.3", "test", "Test", "JVM", 189)
        server = ApiServer(0, { identity }, emptyList(), NoiseKeys(MemoryKeyStore(key)), InetAddress.getLoopbackAddress())
        server.voice = object : VoiceSubscriptionHandler {
            override fun onSubscribe(subscription: VoiceSubscription, subscribed: Boolean) { changes += subscription to subscribed }
            override fun onEvent(subscription: VoiceSubscription, type: Int, data: Map<String, String>) { events += type }
            override fun onStartResponse(subscription: VoiceSubscription, port: Int, error: Boolean) { events += -1 }
            override fun onSubscribe(subscribed: Boolean) = Unit
            override fun onEvent(type: Int, data: Map<String, String>) = Unit
            override fun onStartResponse(port: Int, error: Boolean) = Unit
            override fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) = Unit
            override fun onAnnounce(mediaId: String, text: String, preannounceMediaId: String, startConversation: Boolean) = Unit
            override fun configuration() = VoiceConfiguration(emptyList(), emptyList(), 1)
            override fun setActiveWakeWords(ids: List<String>) = Unit
        }
        server.start()
    }

    @After fun stop() = server.stop()

    /** Subscribes with [flags], then a request, audio both ways of sending it, the answer and an event. */
    private fun voiceWorks(flags: Int, send: (Int, ProtoWriter) -> Unit, await: (Int) -> ProtoMessage) {
        send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).uint32(2, flags))
        val (subscription, subscribed) = changes.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("refused with flags $flags")
        assertTrue(subscribed && subscription.active && server.hasVoiceClient)
        assertEquals(flags, subscription.flags)
        assertTrue(subscription.send(Msg.VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true)))
        assertTrue(await(Msg.VOICE_ASSISTANT_REQUEST).bool(1))
        assertTrue(subscription.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, byteArrayOf(1, 2))))
        assertArrayEquals(byteArrayOf(1, 2), await(Msg.VOICE_ASSISTANT_AUDIO).bytes(1))
        assertTrue(server.sendVoice(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, byteArrayOf(3, 4))))
        assertArrayEquals(byteArrayOf(3, 4), await(Msg.VOICE_ASSISTANT_AUDIO).bytes(1))
        send(Msg.VOICE_ASSISTANT_RESPONSE, ProtoWriter())
        send(Msg.VOICE_ASSISTANT_EVENT_RESPONSE, ProtoWriter().uint32(1, VoiceEventType.WAKE_WORD_END))
        assertEquals(-1, events.poll(5, TimeUnit.SECONDS))
        assertEquals(VoiceEventType.WAKE_WORD_END, events.poll(5, TimeUnit.SECONDS))
        send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter())
        assertEquals(subscription to false, changes.poll(5, TimeUnit.SECONDS))
    }

    @Test fun withoutAKeyVoiceWorksInPlaintext() {
        serve(null)
        PlainClient(server.localPort).use { c -> for (f in listOf(0, 4, 12)) voiceWorks(f, { t, w -> c.send(t, w) }, { c.await(it) }) }
    }

    @Test fun withoutAKeyVoiceWorksOverNoiseWithTheZeroKey() {
        serve(null)
        NoiseClient(server.localPort, NoiseKeys.ZERO_PSK).use { c -> for (f in listOf(0, 4, 12)) voiceWorks(f, { t, w -> c.send(t, w) }, { ProtoMessage(c.await(it).data) }) }
    }

    @Test fun withAKeyOnlyAClientThatHoldsItGetsVoice() {
        serve(key)
        assertTrue("plaintext got in", runCatching { PlainClient(server.localPort).close() }.isFailure)
        assertTrue("the zero key got in", runCatching { NoiseClient(server.localPort, NoiseKeys.ZERO_PSK).close() }.isFailure)
        assertFalse(server.hasVoiceClient)
        assertFalse(server.sendVoice(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter()))
        assertTrue(changes.isEmpty())
        NoiseClient(server.localPort, key).use { c -> voiceWorks(12, { t, w -> c.send(t, w) }, { ProtoMessage(c.await(it).data) }) }
    }

    @Test fun aKeyChangeEndsTheVoiceOfEveryConnectionBeforeIt() {
        serve(null)
        PlainClient(server.localPort).use { c ->
            c.send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).uint32(2, 12))
            val (before, _) = changes.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("refused")
            server.replaceKey(key)
            assertEquals(before to false, changes.poll(5, TimeUnit.SECONDS))
            assertFalse(before.active || before.connected)
            assertFalse(before.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter()))
            assertFalse(server.sendVoice(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter()))
            runCatching { c.send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).uint32(2, 12)) }
            assertNull("asked again on the old connection", changes.poll(300, TimeUnit.MILLISECONDS))
        }
    }
}
