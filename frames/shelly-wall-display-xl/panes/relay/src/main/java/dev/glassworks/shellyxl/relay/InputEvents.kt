package dev.glassworks.shellyxl.relay

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * One Linux `struct input_event` from a `/dev/input/eventN` node: its time ([timeUs], microseconds of the kernel's
 * clock), [type] (`EV_KEY` = 1), [code] (`KEY_F1` = 59) and [value] (for a key: 1 down, 0 up, 2 autorepeat).
 */
data class InputEvent(val timeUs: Long, val type: Int, val code: Int, val value: Int) {
    val isKey: Boolean get() = type == EV_KEY

    companion object {
        const val EV_SYN = 0
        const val EV_KEY = 1

        const val KEY_F1 = 59
        const val KEY_F2 = 60
        const val KEY_F3 = 61
        const val KEY_F4 = 62
        const val KEY_F5 = 63
        const val KEY_F6 = 64
        const val KEY_F10 = 68
        const val KEY_F11 = 87
        const val KEY_F12 = 88

        const val UP = 0
        const val DOWN = 1
        const val REPEAT = 2
    }
}

/**
 * Turns the bytes of an input node into [InputEvent]s. A read may stop in the middle of a record: the rest waits for
 * the next [feed]. [recordSize] is the kernel's `struct input_event` as this process sees it: 24 bytes for a 64-bit
 * process (`tv_sec` 8, `tv_usec` 8, `type` 2, `code` 2, `value` 4), 16 for a 32-bit one on the same kernel (the
 * compat struct, with 4-byte times). Little-endian, as on every Android ARM device.
 */
class InputEventDecoder(val recordSize: Int = RECORD_64) {
    init {
        require(recordSize == RECORD_64 || recordSize == RECORD_32) { "an input_event is $RECORD_64 or $RECORD_32 bytes, not $recordSize" }
    }

    private val pending = ByteArray(recordSize)
    private var have = 0

    /** The whole events in [bytes] (its first [length]), after what an earlier call left over. */
    fun feed(bytes: ByteArray, length: Int = bytes.size): List<InputEvent> {
        val out = ArrayList<InputEvent>(length / recordSize + 1)
        var i = 0
        while (i < length) {
            val n = minOf(recordSize - have, length - i)
            System.arraycopy(bytes, i, pending, have, n)
            have += n
            i += n
            if (have == recordSize) {
                out += decode(pending)
                have = 0
            }
        }
        return out
    }

    private fun decode(b: ByteArray): InputEvent {
        val t = if (recordSize == RECORD_64) 8 else 4
        val sec = le(b, 0, t)
        val usec = le(b, t, t)
        val type = le(b, 2 * t, 2).toInt()
        val code = le(b, 2 * t + 2, 2).toInt()
        val value = le(b, 2 * t + 4, 4).toInt() // signed 32-bit: the low 4 bytes, as Int
        return InputEvent(sec * 1_000_000L + usec, type, code, value)
    }

    companion object {
        const val RECORD_64 = 24
        const val RECORD_32 = 16

        /** The record size for this process: 24 when it runs 64-bit, 16 when it runs 32-bit on a 64-bit kernel. */
        fun forThisProcess(): Int = if (android.os.Process.is64Bit()) RECORD_64 else RECORD_32

        /** One event in [recordSize] bytes, as the kernel writes it (for tests and the emulator). */
        fun encode(e: InputEvent, recordSize: Int = RECORD_64): ByteArray {
            val b = ByteArray(recordSize)
            val t = if (recordSize == RECORD_64) 8 else 4
            put(b, 0, t, e.timeUs / 1_000_000L)
            put(b, t, t, e.timeUs % 1_000_000L)
            put(b, 2 * t, 2, e.type.toLong())
            put(b, 2 * t + 2, 2, e.code.toLong())
            put(b, 2 * t + 4, 4, e.value.toLong())
            return b
        }

        private fun le(b: ByteArray, at: Int, n: Int): Long {
            var v = 0L
            for (k in n - 1 downTo 0) v = (v shl 8) or (b[at + k].toLong() and 0xff)
            // a 4-byte field is signed (value, a 32-bit time): sign-extend it
            if (n == 4) v = v.toInt().toLong()
            return v
        }

        private fun put(b: ByteArray, at: Int, n: Int, v: Long) {
            for (k in 0 until n) b[at + k] = (v ushr (8 * k)).toByte()
        }
    }
}

/** Where a frame's input events come from: one input node, or a fake in a test. */
interface InputEventSource {
    /** Starts delivering events to [onEvent], on a thread of the source's own. Not on the main thread. */
    fun start(onEvent: (InputEvent) -> Unit)

    /** Stops delivering. Nothing reaches [start]'s callback after this returns. [start] may run again. */
    fun stop()
}

/**
 * The input devices by the name the kernel gives them (`/sys/class/input/eventN/device/name`), so a node is found
 * whatever order the drivers probed in this boot. Read-only.
 */
object InputDevices {
    /** `/dev/input/eventN` of the device named [name], or null when none is. */
    fun find(name: String, sys: File = File("/sys/class/input"), dev: String = "/dev/input"): String? =
        sys.listFiles { f -> f.name.startsWith("event") }.orEmpty().sortedBy { it.name }.firstOrNull { e ->
            runCatching { File(e, "device/name").readText().trim() }.getOrNull() == name
        }?.let { "$dev/${it.name}" }
}

/**
 * Reads one input node ([path] gives it, each time it opens, so a node found by name is found again) on a daemon
 * thread. A node that can't be opened (missing, refused) is tried again every [retryMs], quietly after the first log
 * line. Read-only: it never writes to the node and never grabs it, so Android sees the same keys.
 *
 * [stop] closes the stream; a read already blocked in the kernel may only return at the node's next event, and that
 * event is dropped.
 */
class LinuxInputReader(
    private val name: String,
    private val path: () -> String?,
    private val recordSize: Int = InputEventDecoder.forThisProcess(),
    private val open: (String) -> InputStream = { FileInputStream(it) },
    private val retryMs: Long = 5_000,
) : InputEventSource {
    private val lock = Object()
    private val deliverLock = Object()
    @Volatile private var generation = 0
    private var thread: Thread? = null
    private var stream: InputStream? = null

    override fun start(onEvent: (InputEvent) -> Unit) = synchronized(lock) {
        if (thread != null) return
        val gen = ++generation
        thread = Thread({ loop(gen, onEvent) }, "gw-input-$name").apply { isDaemon = true; start() }
    }

    override fun stop() {
        val t = synchronized(lock) {
            generation++
            runCatching { stream?.close() }
            stream = null
            thread.also { thread = null }
        }
        t?.interrupt()
        // Wait for any in-flight callback to finish; no new callback can begin once generation changed.
        synchronized(deliverLock) {}
    }

    private fun loop(gen: Int, onEvent: (InputEvent) -> Unit) {
        var logged = false
        while (generation == gen) {
            val p = path()
            val s = try {
                p?.let(open) ?: throw IOException("no input device named '$name'")
            } catch (e: Exception) {
                if (generation != gen) return
                if (!logged) { Log.w(TAG, "$name: ${e.message}; trying again every ${retryMs / 1000} s"); logged = true }
                try { Thread.sleep(retryMs) } catch (_: InterruptedException) { return }
                continue
            }
            synchronized(lock) {
                if (generation != gen) { runCatching { s.close() }; return }
                stream = s
            }
            logged = false
            Log.i(TAG, "$name: reading $p")
            val decoder = InputEventDecoder(recordSize)
            val buf = ByteArray(recordSize * 16)
            try {
                while (generation == gen) {
                    val n = s.read(buf)
                    if (n < 0) break
                    for (e in decoder.feed(buf, n)) {
                        synchronized(deliverLock) {
                            if (generation != gen) return
                            onEvent(e)
                        }
                    }
                }
            } catch (e: IOException) {
                if (generation == gen) Log.w(TAG, "$name: read failed: ${e.message}")
            } finally {
                synchronized(lock) { if (stream === s) stream = null }
                runCatching { s.close() }
            }
            if (generation == gen) try { Thread.sleep(retryMs) } catch (_: InterruptedException) { return }
        }
    }

    private companion object {
        const val TAG = "Glassworks.Input"
    }
}
