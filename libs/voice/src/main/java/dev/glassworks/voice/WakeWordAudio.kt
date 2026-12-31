package dev.glassworks.voice

import dev.glassworks.esphome.VoiceSubscription

/**
 * The last [CAPACITY] samples before a wake word, for Home Assistant's own check of it. It holds sound only while
 * that client asked for it, and only in memory. Every way out overwrites the samples: [take], [wipe], another
 * client or model in [add].
 */
internal class WakeWordAudio {
    companion object {
        /** 1.5 s at 16 kHz, what ESPHome keeps. */
        const val CAPACITY = 24_000
    }

    /** Null until the first sample is kept, and again after [free]: a panel that is never asked allocates nothing. */
    internal var samples: ShortArray? = null
        private set
    private var next = 0
    private var kept = 0
    private var owner: Any? = null
    private var model: Any? = null

    /** Keeps the first [count] samples of [frame]. A new [owner] or [model] starts from nothing. */
    @Synchronized fun add(frame: ShortArray, count: Int, owner: Any, model: Any) {
        if (owner !== this.owner || model !== this.model) wipe()
        this.owner = owner
        this.model = model
        val ring = samples ?: ShortArray(CAPACITY).also { samples = it }
        var from = maxOf(0, count - CAPACITY)
        while (from < count) {
            val n = minOf(count - from, CAPACITY - next)
            System.arraycopy(frame, from, ring, next, n)
            next = (next + n) % CAPACITY
            kept = minOf(CAPACITY, kept + n)
            from += n
        }
    }

    /** Everything kept, oldest first, as s16le. Overwritten here as it leaves. */
    @Synchronized fun take(): ByteArray {
        val out = ByteArray(kept * 2)
        val ring = samples
        if (ring != null) {
            val start = (next - kept + CAPACITY) % CAPACITY
            for (i in 0 until kept) putSample(out, i, ring[(start + i) % CAPACITY])
        }
        wipe()
        return out
    }

    @Synchronized fun wipe() {
        if (kept > 0) samples?.fill(0)
        next = 0
        kept = 0
        owner = null
        model = null
    }

    /** [wipe], and gives the memory back: nobody asks for the audio now. */
    @Synchronized fun free() {
        wipe()
        samples = null
    }
}

/**
 * A detection Home Assistant is asked to check: [audio] ends with the sample at which [score] was reached, and
 * [after] is the rest of that microphone frame, the first of the command. Only [owner] may get either.
 */
internal class WakeWordMatch(
    val owner: VoiceSubscription,
    val id: String,
    val score: Float,
    val cutoff: Float,
    val audio: ByteArray,
    val after: ByteArray,
)

/** Samples [from] until the end, as s16le. */
internal fun ShortArray.toPcm(from: Int = 0): ByteArray =
    ByteArray((size - from) * 2).also { for (i in from until size) putSample(it, i - from, this[i]) }

private fun putSample(out: ByteArray, at: Int, sample: Short) {
    val s = sample.toInt()
    out[2 * at] = s.toByte()
    out[2 * at + 1] = (s shr 8).toByte()
}
