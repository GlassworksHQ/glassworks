package dev.glassworks.raop

/**
 * The offset between the sender's clock and ours, from AirPlay's NTP-style timing exchange: the receiver
 * sends a timing request, the sender answers with when it got it and when it replied. Of the recent
 * exchanges, the one with the shortest round trip gives the offset (the classic NTP filter); later ones
 * move it gradually so a single late answer can't make the audio jump.
 *
 * Times are nanoseconds: ours on [System.nanoTime]'s clock, the sender's from its NTP timestamps.
 */
internal class ClockSync(private val window: Int = 8) {
    private val offsets = LongArray(window)
    private val rtts = LongArray(window)
    private var count = 0
    private var next = 0
    @Volatile var offsetNs = 0L; private set
    @Volatile var ready = false; private set

    /** One exchange: we sent at [t1] and got the answer at [t4] (ours); the sender got it at [t2] and answered at [t3] (its). */
    @Synchronized fun add(t1: Long, t2: Long, t3: Long, t4: Long) {
        val rtt = (t4 - t1) - (t3 - t2)
        if (rtt < 0 || rtt > MAX_RTT_NS) return
        val offset = ((t2 - t1) + (t3 - t4)) / 2
        offsets[next] = offset; rtts[next] = rtt
        next = (next + 1) % window
        if (count < window) count++
        var best = 0
        for (i in 1 until count) if (rtts[i] < rtts[best]) best = i
        val target = offsets[best]
        offsetNs = if (!ready || kotlin.math.abs(target - offsetNs) > STEP_NS) target else offsetNs + (target - offsetNs) / 4
        ready = true
    }

    @Synchronized fun reset() { count = 0; next = 0; ready = false; offsetNs = 0 }

    /** Our time for the sender's time [senderNs]. */
    fun toLocal(senderNs: Long) = senderNs - offsetNs

    companion object {
        private const val MAX_RTT_NS = 500_000_000L
        /** Beyond this the clocks really moved (a sender's clock was set): jump instead of easing. */
        private const val STEP_NS = 20_000_000L

        /** NTP's 32.32 fixed-point seconds to nanoseconds. */
        fun ntpToNanos(ntp: Long): Long {
            val sec = ntp ushr 32
            val frac = ntp and 0xFFFFFFFFL
            return sec * 1_000_000_000L + ((frac * 1_000_000_000L) ushr 32)
        }

        /** Nanoseconds to NTP's 32.32 form. Negative times (nanoTime may be) wrap, but stay in order and distinct. */
        fun nanosToNtp(ns: Long): Long {
            val sec = Math.floorDiv(ns, 1_000_000_000L)
            val rem = Math.floorMod(ns, 1_000_000_000L)
            return (sec shl 32) or ((rem shl 32) / 1_000_000_000L)
        }
    }
}
