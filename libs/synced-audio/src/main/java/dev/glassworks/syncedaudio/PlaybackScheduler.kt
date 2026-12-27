package dev.glassworks.syncedaudio

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Where the [PlaybackScheduler] writes: an [AudioTrackSink] on a device, a simulation in tests.
 * Interleaved signed 16-bit frames.
 *
 * A sink belongs to one playback run and is driven by one thread (its scheduler's [PlaybackScheduler.step]);
 * only [setGain] may come from another thread. To restart, make a new sink rather than reopening the
 * old one, so a thread that outlives its run can only reach its own output.
 */
public interface AudioSink {
    /** (Re)creates the output for this format; any queued audio is dropped and frame counting restarts at 0. */
    public fun open(sampleRate: Int, channels: Int)

    /**
     * Blocking write; returns the number of frames written, 0 when none fit, or a negative number when the output
     * failed (Android's dead track): the scheduler then reopens it, and gives up after a few failures in a row.
     */
    public fun write(buf: ShortArray, frames: Int): Int

    /**
     * The frame being presented at the output and the [System.nanoTime] when it was, like
     * `AudioTrack.getTimestamp()`. Returns false until the output reports one.
     */
    public fun timestamp(out: LongArray): Boolean

    /** A gain from 0 to 1. */
    public fun setGain(gain: Float)

    /** Stops the output and frees it. */
    public fun close()
}

/**
 * The format the output plays: 16-bit PCM.
 *
 * @property sampleRate Frames per second.
 * @property channels Interleaved channels: 1 or 2.
 */
public data class PcmFormat(val sampleRate: Int, val channels: Int)

/**
 * Where the stream's timeline sits on this device's clock. Stream times are whatever the source uses
 * (a server's clock, a sender's RTP time made into microseconds); the scheduler asks the clock when
 * each one is heard.
 */
public interface StreamClock {
    /** False until the clock is known: the scheduler plays silence until then and keeps late audio. */
    public val ready: Boolean

    /** When stream time [streamUs] is heard, as [System.nanoTime] / 1000. */
    public fun localUs(streamUs: Double): Double

    /** Stream microseconds per local microsecond: 1 without drift. */
    public val rate: Double get() = 1.0

    /** The clocks every source can use. */
    public companion object {
        /** Stream time is local time already ([System.nanoTime] / 1000): for a source that times each chunk itself. */
        public val LOCAL: StreamClock = object : StreamClock {
            override val ready: Boolean get() = true
            override fun localUs(streamUs: Double): Double = streamUs
        }
    }
}

/**
 * One chunk of 16-bit PCM.
 *
 * @property streamUs The stream time its first frame is heard at, in microseconds.
 * @property pcm The samples, interleaved.
 * @property frames How many frames of [pcm] to play.
 * @property sampleRate Frames per second.
 * @property channels Interleaved channels.
 * @property wireBytes What it cost on the network, for the buffer statistics only.
 */
public class PcmChunk(
    public val streamUs: Long,
    public val pcm: ShortArray,
    public val frames: Int,
    public val sampleRate: Int,
    public val channels: Int,
    public val wireBytes: Int = 0,
) {
    /** How long it plays, in microseconds. */
    public val durationUs: Double get() = frames * 1e6 / sampleRate

    /** The stream time just after its last frame. */
    public val endUs: Double get() = streamUs + durationUs
}

/**
 * Received audio ordered by stream time, with a read cursor. Not thread-safe; the scheduler
 * guards it with its lock.
 */
internal class JitterBuffer {
    private val q = ArrayDeque<PcmChunk>()
    /** Frames of the head chunk already consumed. */
    private var pos = 0
    var bytes = 0L; private set

    val isEmpty get() = q.isEmpty()
    val size get() = q.size

    fun add(c: PcmChunk) {
        // Chunks normally arrive in order; keep the queue sorted if one doesn't.
        if (q.isEmpty() || q.last().streamUs <= c.streamUs) q.addLast(c)
        else {
            val i = q.indexOfFirst { it.streamUs > c.streamUs }
            if (i == 0 && pos > 0) return // would land before audio already playing: late, drop
            q.add(i, c)
        }
        bytes += c.wireBytes
    }

    fun clear() { q.clear(); pos = 0; bytes = 0 }

    /** Drops the chunks whose timestamp is at or after [fromUs]. */
    fun clearFrom(fromUs: Long) {
        while (q.isNotEmpty() && q.last().streamUs >= fromUs) {
            val c = q.removeLast()
            bytes -= c.wireBytes
            if (q.isEmpty()) pos = 0
        }
    }

    /** Stream time of the next unread frame. */
    fun nextTsUs(): Double? = q.firstOrNull()?.let { it.streamUs + pos * 1e6 / it.sampleRate }

    fun head(): PcmChunk? = q.firstOrNull()

    /** Stream time where the buffered audio ends. */
    fun endTsUs(): Double? = q.lastOrNull()?.endUs

    /** Copies up to [maxFrames] frames from the head chunk only (so a gap is re-timed by the caller). */
    fun read(dst: ShortArray, dstFrame: Int, maxFrames: Int): Int {
        val c = q.firstOrNull() ?: return 0
        val n = minOf(maxFrames, c.frames - pos)
        System.arraycopy(c.pcm, pos * c.channels, dst, dstFrame * c.channels, n * c.channels)
        advance(n)
        return n
    }

    /** Drops every buffered frame scheduled before stream time [tsUs]. */
    fun dropBefore(tsUs: Double) {
        while (true) {
            val c = q.firstOrNull() ?: return
            if (c.endUs <= tsUs) { pop(); continue }
            val f = ((tsUs - c.streamUs) * c.sampleRate / 1e6).toInt()
            if (f > pos) pos = minOf(f, c.frames)
            if (pos >= c.frames) pop()
            return
        }
    }

    private fun advance(n: Int) {
        pos += n
        val c = q.first()
        if (pos >= c.frames) pop()
    }

    private fun pop() {
        val c = q.removeFirst()
        bytes -= c.wireBytes
        pos = 0
    }
}

/**
 * Maps output frame numbers to local time from `AudioTrack.getTimestamp()`-style reports: the
 * first report anchors a nominal-rate line, later reports nudge a correction term (EMA), and a jump
 * above 20 ms (an underrun or a reset) re-anchors.
 */
internal class OutputClock(private val sampleRate: Int, private val alpha: Double = 0.05) {
    private var anchorFrame = 0L
    private var anchorNs = 0L
    private var corrNs = 0.0
    var valid = false; private set
    var reports = 0; private set
    var lastResidualNs = 0.0; private set

    fun reset() { valid = false; corrNs = 0.0; reports = 0 }

    fun onTimestamp(framePos: Long, nanoTime: Long) {
        reports++
        if (!valid) { anchorFrame = framePos; anchorNs = nanoTime; corrNs = 0.0; valid = true; return }
        val predicted = anchorNs + (framePos - anchorFrame) * 1e9 / sampleRate + corrNs
        val d = nanoTime - predicted
        lastResidualNs = d
        if (abs(d) > 20e6) { anchorFrame = framePos; anchorNs = nanoTime; corrNs = 0.0; return }
        corrNs += alpha * d
    }

    /** Local time (µs) at which output frame [frame] is presented. */
    fun timeUsOfFrame(frame: Long): Double = (anchorNs + (frame - anchorFrame) * 1e9 / sampleRate + corrNs) / 1000.0
}

/**
 * Plays buffered audio so each sample leaves the output when the [StreamClock] says it is heard,
 * less [outputDelayUs]. It follows the Sendspin spec's "Playback Synchronization" and "Suggested
 * correction strategy", which work for any source that times its audio.
 *
 * Every [step] writes one block (10 ms). Before writing it compares where the next buffered frame is
 * due (`localUs(ts) - outputDelayUs`) with when the next written frame will be presented (from the
 * sink's timestamps); `err > 0` means early:
 * - `err ≥ block`: write silence (start of stream, or a gap between chunks).
 * - `|err| > hardUs`: one-shot snap: write `err` of silence, or drop `-err` of audio.
 * - otherwise soft correction on the smoothed error: duplicate or drop one frame in this block
 *   (≤ 1/480 = 0.21 % speed at 48 kHz, within the spec's ±0.5 %), dead band of 150 µs.
 *
 * Threads: [push], [clear], [start] and [end] from the source's thread, [step] from one audio thread,
 * which loops `if (!step()) awaitWork(200)`.
 */
public class PlaybackScheduler(
    private val sink: AudioSink,
    private val clock: () -> StreamClock,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val hardUs = 3_000.0
    private val deadUs = 150.0
    private val smoothAlpha = 0.05
    private val timestampEveryBlocks = 5

    /** What the scheduler has done so far: corrections, silence, late audio, and the last sync error. */
    public class Stats internal constructor() {
        /** Frames repeated once to play later (the output ran early). */
        public var duplicated: Long = 0L; internal set
        /** Frames dropped once to play earlier (the output ran late). */
        public var dropped: Long = 0L; internal set
        /** Jumps forward by writing silence, for an error over 3 ms. */
        public var snapsEarly: Long = 0L; internal set
        /** Jumps by dropping audio, for an error over 3 ms. */
        public var snapsLate: Long = 0L; internal set
        /** Blocks of silence written before audio that wasn't due yet. */
        public var silenceBlocks: Long = 0L; internal set
        /** Blocks of silence written because nothing was buffered. */
        public var underrunBlocks: Long = 0L; internal set
        /** Chunks dropped because they arrived after their time. */
        public var lateChunks: Long = 0L; internal set
        /** Chunks pushed while a stream was started. */
        public var chunks: Long = 0L; internal set
        /** The last sync error, in microseconds; positive means early. */
        public var lastErrUs: Double = 0.0; internal set
        /** The smoothed sync error the frame corrections follow, in microseconds. */
        public var smoothErrUs: Double = 0.0; internal set
        /** How much audio is buffered, in milliseconds. */
        public var bufferedMs: Double = 0.0; internal set
        /** Frames written to the output, silence included. */
        public var framesPlayed: Long = 0L; internal set
        internal fun copy() = Stats().also {
            it.duplicated = duplicated; it.dropped = dropped; it.snapsEarly = snapsEarly; it.snapsLate = snapsLate
            it.silenceBlocks = silenceBlocks; it.underrunBlocks = underrunBlocks; it.lateChunks = lateChunks; it.chunks = chunks
            it.lastErrUs = lastErrUs; it.smoothErrUs = smoothErrUs; it.bufferedMs = bufferedMs; it.framesPlayed = framesPlayed
        }
    }

    private val lock = Object()
    private val jb = JitterBuffer()
    private var stats = Stats()

    // Guarded by lock; consumed by the audio thread.
    private var active = false
    private var format: PcmFormat? = null
    private var reopen = false
    // Unwritten audio or timed silence at the front of buf, tied to the chunk it was scheduled for.
    private var pendingFrames = 0
    private var pendingChunkUs = 0L

    /** How much earlier than its time to write each sample: the speaker's own delay. */
    @Volatile public var outputDelayUs: Long = 0L

    // Audio thread only.
    private var openFormat: PcmFormat? = null
    private var outClock: OutputClock? = null
    private var framesWritten = 0L
    /** Failed writes in a row, on the audio thread: each reopens the output, and too many end playback. */
    private var failedWrites = 0
    private var blocks = 0L
    private var smooth = 0.0
    private var buf = ShortArray(0)
    private val ts = LongArray(2)

    /** Between [start] and [end]. */
    public val isActive: Boolean get() = synchronized(lock) { active }

    /** A snapshot of the counters, from any thread. */
    public fun stats(): Stats = synchronized(lock) { stats.copy() }

    /** Begins a stream, or, with the same format, continues it. Another format drops what's buffered. */
    public fun start(f: PcmFormat): Unit = synchronized(lock) {
        if (!active || f != format) {
            if (active && f != format) jb.clear() // format change we can't splice: restart cleanly
            format = f
            reopen = true
        }
        active = true
        lock.notifyAll()
    }

    /** Stops the output and drops what's buffered. */
    public fun end(): Unit = synchronized(lock) {
        active = false
        jb.clear()
        reopen = true
        lock.notifyAll()
    }

    /** Without [fromUs], drops everything, also what the output already holds; with it, only audio at or after it. */
    public fun clear(fromUs: Long? = null): Unit = synchronized(lock) {
        if (fromUs == null) {
            jb.clear()
            reopen = true
        } else {
            jb.clearFrom(fromUs)
            if (pendingChunkUs >= fromUs) pendingFrames = 0
        }
        lock.notifyAll()
    }

    /** Adds a chunk; drops it if it has already ended (late), or if no stream is started. */
    public fun push(c: PcmChunk): Unit = synchronized(lock) {
        if (!active) return@synchronized
        stats.chunks++
        val snap = clock()
        if (snap.ready) {
            val endLocal = snap.localUs(c.endUs) - outputDelayUs
            if (endLocal < nowNanos() / 1000.0) { stats.lateChunks++; return@synchronized }
        }
        jb.add(c)
        lock.notifyAll()
    }

    /** Waits up to [ms] for work (used by the audio thread while idle). */
    public fun awaitWork(ms: Long): Unit = synchronized(lock) { if (!active) lock.wait(ms) }

    /**
     * Writes one block to the sink (audio thread). Returns false when idle (nothing written).
     *
     * [owns] is read after each sink call that can block (open, write). Once it is false the step
     * returns false at once and leaves the audio-thread state alone: an audio thread that was
     * stuck there past its run's stop writes no more and resets nothing.
     */
    public fun step(owns: () -> Boolean = { true }): Boolean {
        val f: PcmFormat?
        var close = false
        synchronized(lock) {
            if (reopen) {
                // Re-created below if still active: drops whatever the output still holds.
                reopen = false
                pendingFrames = 0
                close = openFormat != null
                openFormat = null
            }
            f = if (active) format else null
        }
        if (close) sink.close()
        if (f == null) return false
        if (openFormat != f) {
            sink.open(f.sampleRate, f.channels)
            if (!owns()) return false
            openFormat = f
            outClock = OutputClock(f.sampleRate)
            framesWritten = 0; blocks = 0; smooth = 0.0
        }
        val ch = f.channels
        val block = f.sampleRate / 100
        if (buf.size < (block + 2) * ch) buf = ShortArray((block + 2) * ch)
        val oc = outClock!!
        if (blocks++ % timestampEveryBlocks == 0L && sink.timestamp(ts)) {
            // A report beyond what was written is stale (e.g. from before a reset): ignore it.
            if (ts[0] in 0..framesWritten) oc.onTimestamp(ts[0], ts[1])
        }
        val framePeriodUs = 1e6 / f.sampleRate
        var silence = 0
        var n = 0
        synchronized(lock) {
            if (pendingFrames > 0) {
                n = pendingFrames
                return@synchronized
            }
            val snap = clock()
            val next = jb.nextTsUs()
            stats.bufferedMs = next?.let { s -> jb.endTsUs()!!.minus(s) / 1000.0 } ?: 0.0
            if (!oc.valid || !snap.ready || next == null) {
                // This silence has no deadline. Recheck the clocks and queue on the next step.
                if (next == null && oc.valid) stats.underrunBlocks++
                silence = block
                return@synchronized
            }
            val outUs = oc.timeUsOfFrame(framesWritten)
            val playUs = snap.localUs(next) - outputDelayUs
            val err = playUs - outUs
            stats.lastErrUs = err
            pendingChunkUs = jb.head()!!.streamUs
            when {
                err >= block * framePeriodUs -> { silence = block; stats.silenceBlocks++ }
                err > hardUs -> { silence = (err / framePeriodUs).roundToInt().coerceAtLeast(1); stats.snapsEarly++; smooth = 0.0 }
                err < -hardUs -> {
                    // Late: drop the audio that should already have played (in stream time).
                    val target = next + (-err) * snap.rate
                    jb.dropBefore(target)
                    stats.snapsLate++
                    smooth = 0.0
                    n = -1 // nothing written this step; re-evaluate
                }
                else -> {
                    smooth += smoothAlpha * (err - smooth)
                    n = jb.read(buf, 0, block)
                    if (smooth > deadUs && n > 0) {
                        // Early: repeat the last frame once (wait one frame).
                        System.arraycopy(buf, (n - 1) * ch, buf, n * ch, ch)
                        n++
                        smooth -= framePeriodUs
                        stats.duplicated++
                    } else if (smooth < -deadUs && n > 1) {
                        // Late: drop the last frame once.
                        n--
                        smooth += framePeriodUs
                        stats.dropped++
                    }
                }
            }
            if (n >= 0) pendingFrames = if (silence > 0) silence else n
            stats.smoothErrUs = smooth
        }
        if (n < 0) return true
        if (silence > 0) {
            if (buf.size < silence * ch) buf = ShortArray(silence * ch)
            java.util.Arrays.fill(buf, 0, silence * ch, 0)
            n = silence
        }
        var remaining = n
        while (remaining > 0) {
            val w = sink.write(buf, remaining)
            if (!owns()) return false
            if (w < 0) {
                // The output died (on Android, the audio server restarted): a new one, from the next step on.
                if (++failedWrites > MAX_FAILED_WRITES) throw IllegalStateException("the audio output keeps failing ($w)")
                synchronized(lock) { reopen = true }
                break
            }
            if (w == 0) {
                // A sink that keeps returning zero must not spin the audio thread.
                if (remaining == n) synchronized(lock) { if (active && !reopen) lock.wait(1L) }
                break
            }
            failedWrites = 0
            if (w < remaining) buf.copyInto(buf, 0, w * ch, remaining * ch)
            remaining -= w
        }
        val written = n - remaining
        framesWritten += written
        synchronized(lock) {
            stats.framesPlayed += written
            if (pendingFrames != 0) pendingFrames = remaining
        }
        return true
    }

}

/** Failed writes in a row the scheduler reopens the output for, before it gives up and throws from [PlaybackScheduler.step]. */
private const val MAX_FAILED_WRITES = 3
