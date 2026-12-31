package dev.glassworks.esphome

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class VoiceSubscriptionTest {
    private val identity = DeviceIdentity("test-panel", "Test Panel", "", "2026.12.3", "test", "Test", "JVM", VoiceFeature.WAKE_WORD_AUDIO)
    private val changes = LinkedBlockingQueue<Pair<VoiceSubscription, Boolean>>()
    private val events = LinkedBlockingQueue<Pair<VoiceSubscription, Int>>()
    private val server = ApiServer(0, { identity }, emptyList(), keys = null, bindAddress = InetAddress.getLoopbackAddress()).apply {
        voice = object : VoiceSubscriptionHandler {
            override fun onSubscribe(subscription: VoiceSubscription, subscribed: Boolean) {
                changes.add(subscription to subscribed)
            }
            override fun onEvent(subscription: VoiceSubscription, type: Int, data: Map<String, String>) {
                events.add(subscription to type)
            }
            override fun onStartResponse(subscription: VoiceSubscription, port: Int, error: Boolean) {
                events.add(subscription to port)
            }
            override fun onSubscribe(subscribed: Boolean) = error("unscoped subscription")
            override fun onEvent(type: Int, data: Map<String, String>) = error("unscoped event")
            override fun onStartResponse(port: Int, error: Boolean) = error("unscoped response")
            override fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) = Unit
            override fun onAnnounce(mediaId: String, text: String, preannounceMediaId: String, startConversation: Boolean) = Unit
            override fun configuration() = VoiceConfiguration(emptyList(), emptyList(), 1)
            override fun setActiveWakeWords(ids: List<String>) = Unit
        }
        start()
    }

    @After fun stop() = server.stop()

    private fun PlainClient.subscribe(flags: Int) {
        send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST, ProtoWriter().bool(1, true).uint32(2, flags))
        roundTrip()
    }

    @Test fun changingFlagsAndDisconnectingInvalidateThePreviousSender() {
        val current = PlainClient(server.localPort).use { client ->
            client.subscribe(12)
            val first = changes.remove().first
            assertEquals(VoiceSubscribeFlag.WAKE_WORD_AUDIO, first.flags and 8)
            assertTrue(first.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, byteArrayOf(1, 2))))
            assertArrayEquals(byteArrayOf(1, 2), client.await(Msg.VOICE_ASSISTANT_AUDIO).bytes(1))
            client.subscribe(4)
            assertEquals(first to false, changes.remove())
            assertFalse(first.active)
            assertFalse(first.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter()))
            val next = changes.remove().first
            assertEquals(4, next.flags)
            assertTrue(next.active)
            assertTrue("the same connection, so its run can go on", first.connected && next.sameClient(first))
            next
        }
        assertEquals(current to false, changes.poll(5, TimeUnit.SECONDS))
        assertFalse(current.active || current.connected)
    }

    @Test fun aReplacementCannotReceiveOldAudioOrBeControlledByThePreviousClient() {
        PlainClient(server.localPort).use { old ->
            old.subscribe(12)
            val first = changes.remove().first
            PlainClient(server.localPort).use { client ->
                client.subscribe(12)
                assertEquals(first to false, changes.remove())
                val next = changes.remove().first
                assertFalse(first.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter()))
                assertFalse(next.sameClient(first))
                for (c in listOf(old, client)) {
                    c.send(Msg.VOICE_ASSISTANT_RESPONSE)
                    c.send(Msg.VOICE_ASSISTANT_EVENT_RESPONSE, ProtoWriter().uint32(1, 13))
                    assertTrue(c.roundTrip().isEmpty())
                }
                assertEquals(listOf(next to 0, next to VoiceEventType.WAKE_WORD_REJECTED), events.toList())
                old.send(Msg.SUBSCRIBE_VOICE_ASSISTANT_REQUEST)
                old.roundTrip()
                assertTrue(next.active)
            }
        }
    }
}
