package dev.glassworks.hawebrtc

import livekit.org.webrtc.VideoCodecInfo
import livekit.org.webrtc.VideoDecoder
import livekit.org.webrtc.VideoDecoderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class CachedVideoDecoderFactoryTest {
    private fun codecs() = arrayOf(
        VideoCodecInfo("H264", linkedMapOf("profile-level-id" to "42e01f", "packetization-mode" to "1"), arrayListOf()),
        VideoCodecInfo("H264", linkedMapOf("profile-level-id" to "640c1f", "packetization-mode" to "1"), arrayListOf()),
        VideoCodecInfo("VP8", emptyMap(), emptyList()),
        VideoCodecInfo("VP9", mapOf("profile-id" to "0"), listOf("L1T1", "L1T2")),
        VideoCodecInfo("AV1", emptyMap(), listOf("L1T1")),
    )

    private fun factory(scan: () -> Array<VideoCodecInfo>) = CachedVideoDecoderFactory(object : VideoDecoderFactory {
        override fun getSupportedCodecs() = scan()
        override fun createDecoder(info: VideoCodecInfo): VideoDecoder? = error("Unexpected decoder creation")
    })

    private fun checkDescriptions(expected: Array<VideoCodecInfo>, actual: Array<VideoCodecInfo>) {
        assertEquals(expected.map { it.name }, actual.map { it.name })
        assertEquals(expected.map { it.params.entries.toList() }, actual.map { it.params.entries.toList() })
        assertEquals(expected.map { it.scalabilityModes }, actual.map { it.scalabilityModes })
    }

    @Test fun callersAndTheSourceCannotMutateTheSnapshot() {
        val source = codecs()
        val cache = factory { source }
        val first = cache.supportedCodecs
        checkDescriptions(codecs(), first)
        first[0].params.clear()
        first[3].scalabilityModes.clear()
        first[1] = first[0]
        source[1].params.clear()
        source[2] = source[4]
        val second = cache.supportedCodecs
        checkDescriptions(codecs(), second)
        second[0].params.clear()
        checkDescriptions(codecs(), cache.supportedCodecs)
    }

    @Suppress("DEPRECATION")
    @Test fun legacyPayloadIsPreserved() {
        val source = VideoCodecInfo(97, "VP8", mutableMapOf())
        val copy = factory { arrayOf(source) }.supportedCodecs.single()
        assertEquals(97, copy.payload)
        assertNotSame(source, copy)
    }

    @Test fun missingScalabilityModesStayAbsent() {
        val cache = factory { arrayOf(VideoCodecInfo("VP8", emptyMap(), null)) }
        repeat(2) { assertNull(cache.supportedCodecs.single().scalabilityModes) }
    }

    @Test fun fourConcurrentOffersShareOneScanAndGetIndependentResults() {
        val workers = Executors.newFixedThreadPool(4)
        val ready = CountDownLatch(4)
        val calls = AtomicInteger()
        val cache = factory {
            calls.incrementAndGet()
            check(ready.await(5, TimeUnit.SECONDS))
            codecs()
        }
        try {
            val results = List(4) {
                workers.submit<Array<VideoCodecInfo>> {
                    ready.countDown()
                    cache.supportedCodecs
                }
            }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, calls.get())
            results.forEach { checkDescriptions(codecs(), it) }
            results.zipWithNext().forEach { (a, b) ->
                assertNotSame(a, b)
                assertNotSame(a[0].params, b[0].params)
                assertNotSame(a[3].scalabilityModes, b[3].scalabilityModes)
            }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun aFailureAndAnEmptyResultBothLeaveTheNextCallFreeToRetry() {
        var calls = 0
        val cache = factory {
            when (++calls) {
                1 -> error("Codec service unavailable")
                2 -> emptyArray()
                else -> codecs()
            }
        }
        assertThrows(IllegalStateException::class.java) { cache.supportedCodecs }
        assertTrue(cache.supportedCodecs.isEmpty())
        repeat(2) { checkDescriptions(codecs(), cache.supportedCodecs) }
        assertEquals(3, calls)
    }

    @Test fun aNewFactoryDiscoversItsOwnCodecs() {
        val old = factory { codecs() }
        val current = factory { arrayOf(codecs().last()) }
        checkDescriptions(codecs(), old.supportedCodecs)
        assertEquals("AV1", current.supportedCodecs.single().name)
    }

    @Test fun everyDecoderAndUnsupportedFormatGoesToTheOriginalFactory() {
        val decoder = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VideoDecoder::class.java)) { _, _, _ ->
            error("The cache must not use a decoder")
        } as VideoDecoder
        val requests = mutableListOf<VideoCodecInfo>()
        val cache = CachedVideoDecoderFactory(object : VideoDecoderFactory {
            override fun getSupportedCodecs() = codecs()
            override fun createDecoder(info: VideoCodecInfo): VideoDecoder? {
                requests += info
                return if (info.name == "unknown") null else decoder
            }
        })
        val offered = cache.supportedCodecs
        for (codec in offered) {
            assertSame(decoder, cache.createDecoder(codec))
            assertSame(codec, requests.last())
        }
        assertNull(cache.createDecoder(VideoCodecInfo("unknown", emptyMap(), emptyList())))
        assertEquals(offered.size + 1, requests.size)
    }
}
