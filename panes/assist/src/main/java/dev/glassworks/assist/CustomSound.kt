/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.voice.AddressDownload
import dev.glassworks.voice.CustomFailure
import dev.glassworks.voice.CustomProblem
import dev.glassworks.voice.ModelFailure
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KMutableProperty0

/**
 * A sound of the person's own in place of a built-in chime (#3590), added by the address of a sound file. [set] downloads
 * it in the background, decodes it, and only then replaces the one it had: a try that fails leaves that one and says why
 * in [problem]. The decoded sound is kept in [file], so the panel never downloads it again, and its address in [saved],
 * empty for none. [sound] is null while there is none, or its file is gone: the built-in chime plays then.
 */
class CustomSound(
    private val saved: KMutableProperty0<String>,
    private val file: File,
    /** The state moved; any thread. */
    private val changed: () -> Unit,
    private val decode: (File) -> ChimeSound = ChimeSounds::decode,
) {
    /** A try that failed: the [url] it was for and [why], in words for the person. */
    class Problem(val url: String, val why: String)

    private class Try(val url: String, val part: File, val done: (String?) -> Unit) {
        val download = AddressDownload(url, MAX_BYTES)
    }

    private val lock = Any()
    private var running: Try? = null
    private var closed = false

    /** The sound to play, or null for the built-in one. */
    @Volatile var sound: ChimeSound? = null
        private set

    /** The last try that failed, until the next one. */
    @Volatile var problem: Problem? = null
        private set

    /** The address to show: the one being added, else the one that failed, else the sound's own, else "". */
    val url: String get() = synchronized(lock) { running?.url } ?: problem?.url ?: saved.get()

    /** The address of the sound it has, or "": never one that was only tried, which can hold a password it was refused for. */
    val keptUrl: String get() = saved.get()

    /** Reads the kept sound into memory, in the background, so the first one plays on time. Nothing to do without one. */
    fun load() {
        if (saved.get().isEmpty() || sound != null) return
        Thread({
            synchronized(lock) {
                if (saved.get().isEmpty() || sound != null) return@Thread
                try { sound = ChimeSounds.wav(file.readBytes()) } catch (e: IOException) {
                    VoiceLog.w("Custom sound ${file.name} can't be read; the built-in chime plays", e)
                } catch (e: ChimeSoundException) {
                    VoiceLog.w("Custom sound ${file.name} is damaged; the built-in chime plays", e)
                }
            }
            changed()
        }, "custom-sound-load").apply { isDaemon = true; start() }
    }

    /**
     * Takes the sound at [address], or goes back to the built-in one for an empty one. [done] hears null once it is on the
     * panel, else why it isn't. A new [set] stops one that is running, whose [done] then hears null. After [close]
     * it changes nothing.
     */
    fun set(address: String, done: (String?) -> Unit = {}) {
        val text = address.trim()
        var next: Try? = null
        var late = false
        val before = synchronized(lock) {
            if (closed) { late = true; return@synchronized null }
            problem = null
            next = if (text.isEmpty()) null else Try(text, File("$file.${tries.incrementAndGet()}.part"), done)
            if (next == null) {
                saved.set("")
                sound = null
                file.delete()
            }
            running.also { running = next }
        }
        if (late) return done(null)
        before?.run { download.stop(); this.done(null) }
        changed()
        val started = next ?: return done(null)
        Thread({ run(started) }, "custom-sound").apply {
            isDaemon = true
            // Whatever else a vendor's decoder or a closed connection throws, running out of memory included, ends the try
            // and not the panel.
            setUncaughtExceptionHandler { _, e ->
                VoiceLog.w("Custom sound ${file.name} failed", e)
                end(started, assistText("assist.sounds.problem.notAudio"))
            }
            start()
        }
    }

    /** Stops a try that is running, for good: the device stops, and the one after it reads the same file and address. */
    fun close() {
        val t = synchronized(lock) { closed = true; running.also { running = null } } ?: return
        t.download.stop()
        t.done(null)
    }

    private fun run(t: Try) {
        val why = try {
            file.parentFile?.mkdirs()
            t.download.to(t.part)?.let { why(t.url, it) } ?: keep(t)
        } catch (_: CancellationException) {
            return
        } catch (e: ChimeSoundException) {
            VoiceLog.w("Custom sound ${file.name}: ${e.message}")
            when (e.kind) {
                ChimeSoundException.Kind.TOO_LONG -> assistText("assist.sounds.problem.tooLong", "seconds" to ChimeSounds.MAX_SECONDS)
                ChimeSoundException.Kind.NOT_AUDIO -> assistText("assist.sounds.problem.notAudio")
            }
        } catch (e: IOException) {
            VoiceLog.w("Custom sound ${file.name} couldn't be saved", e)
            assistText("assist.sounds.problem.storage")
        } finally {
            t.part.delete()
        }
        end(t, why)
    }

    /** [t] is over: [why] it failed, or null. Nothing to say when a newer [set] took its place. */
    private fun end(t: Try, why: String?) {
        synchronized(lock) {
            if (running !== t) return
            running = null
            problem = why?.let { Problem(t.url, it) }
        }
        VoiceLog.i("Custom sound ${file.name}: ${if (why == null) "added" else "not added"}")
        changed()
        t.done(why)
    }

    /** Decodes the download and puts it in place, unless another [set] came first. */
    private fun keep(t: Try): String? {
        val decoded = decode(t.part)
        // On the disk before the address is saved: a power cut mustn't leave an address with half a sound.
        t.part.outputStream().use { it.write(decoded.toWav()); it.fd.sync() }
        synchronized(lock) {
            if (running !== t) throw CancellationException()
            if (!t.part.renameTo(file)) throw IOException("cannot rename ${t.part.name}")
            saved.set(t.url)
            sound = decoded
        }
        return null
    }

    /** The status line: what plays now, and why the last try failed. */
    fun line(): String {
        val p = problem
        val s = sound
        return when {
            synchronized(lock) { running } != null -> assistText("assist.sounds.downloading")
            p != null -> assistText("assist.sounds.failed", "why" to p.why)
            s != null -> assistText("assist.sounds.ready", "seconds" to String.format(Locale.ROOT, "%.1f", s.millis / 1000.0))
            else -> assistText("assist.sounds.builtIn")
        }
    }

    private companion object {
        /** Numbers the parts, across every sound of the process: two devices' never share one. */
        val tries = AtomicInteger()

        /** Ten seconds of 48 kHz 24-bit stereo is under 3 MB. */
        const val MAX_BYTES = 4L * 1024 * 1024

        /** The words the custom wake word has for the same failures, but for the two that name a model. */
        fun why(url: String, f: CustomFailure): String = when (f) {
            CustomFailure.Download(ModelFailure.CheckFailed) -> assistText("assist.sounds.problem.tooLarge", "size" to CustomWordStatus.size(MAX_BYTES))
            CustomFailure.Download(ModelFailure.Storage) -> assistText("assist.sounds.problem.storage")
            else -> CustomWordStatus.why(CustomProblem(url, f, ""))
        }
    }
}
