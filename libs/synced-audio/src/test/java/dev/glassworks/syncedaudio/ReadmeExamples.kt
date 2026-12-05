package dev.glassworks.syncedaudio

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.concurrent.thread

/** The README's example, compiled. Keep in sync with README.md. */
internal object ReadmeExamples {
    @Volatile var playing = true

    fun play(fake: AudioSink, presentAtNanos: Long, pcm: ShortArray, frames: Int): PlaybackScheduler {
        val sink = fake /* README: AudioTrackSink() */
        val scheduler = PlaybackScheduler(sink, { StreamClock.LOCAL })
        thread(name = "audio", isDaemon = true) {
            while (playing) if (!scheduler.step()) scheduler.awaitWork(200)
        }

        scheduler.start(PcmFormat(sampleRate = 44_100, channels = 2))
        // From your source's thread, as audio arrives: the chunk's first frame is heard at presentAtNanos.
        scheduler.push(PcmChunk(presentAtNanos / 1000, pcm, frames, 44_100, 2))
        return scheduler
    }
}

class ReadmeExamplesTest {
    @Test fun theExampleTakesTheChunk() {
        val sink = object : AudioSink {
            override fun open(sampleRate: Int, channels: Int) {}
            override fun write(buf: ShortArray, frames: Int): Int { Thread.sleep(10); return frames }
            override fun timestamp(out: LongArray) = false
            override fun setGain(gain: Float) {}
            override fun close() {}
        }
        val scheduler = ReadmeExamples.play(sink, System.nanoTime() + 1_000_000_000L, ShortArray(882), 441)
        try {
            assertEquals(1L, scheduler.stats().chunks)
            assertEquals(0L, scheduler.stats().lateChunks)
        } finally {
            ReadmeExamples.playing = false
        }
    }
}
