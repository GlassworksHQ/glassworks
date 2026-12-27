/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyxl.frame

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.screen.LightSource
import dev.glassworks.shellyxl.relay.InputDevices
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Some STK3A5x panels stay silent until the light changes (#4703). Give Android one integration
 * cycle plus scheduling time, then ask the input driver for its current reading once.
 * The axis has no standard unit. Only supply [toLux] once paired readings establish the conversion.
 */
internal class Stk3a5xLight(
    private val ambient: LightSource,
    private val toLux: (Int) -> Float?,
    private val findDevice: (String) -> String? = { InputDevices.find(it) },
    private val getEvent: (String) -> Process = { ProcessBuilder("/system/bin/getevent", "-p", it).start() },
) : LightSource {
    private fun read(): Float? {
        val node = findDevice("lightsensor-level") ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val raw = readAxis(getEvent(node)) ?: return null
        return toLux(raw)?.takeIf { it.isFinite() && it >= 0 }
    }

    private val main = Handler(Looper.getMainLooper())
    private var current: Session? = null

    override fun available(context: Context) = ambient.available(context)

    override fun start(context: Context, onLux: (Float) -> Unit) {
        if (current != null || !available(context)) return
        val session = Session(onLux)
        current = session
        main.postDelayed(session, 350)
        ambient.start(context) { lux ->
            if (current === session) {
                session.cancel()
                onLux(lux)
            }
        }
    }

    override fun stop(context: Context) {
        current?.cancel()
        current = null
        ambient.stop(context)
    }

    // The session and its worker reference belong to the main thread. Cancel also invalidates
    // a result already queued on main, even if a new session has started by then.
    private inner class Session(val onLux: (Float) -> Unit) : Runnable {
        private var worker: Thread? = null

        override fun run() {
            worker = thread(name = "gw-room-light", isDaemon = true) {
                val reading = Thread.currentThread()
                val lux = try {
                    read()
                } catch (_: Exception) {
                    // Interrupted, no getevent or no access. Keep listening for Android's first event.
                    null
                }
                main.post {
                    if (worker === reading) {
                        worker = null
                        if (lux != null) onLux(lux)
                    }
                }
            }
        }

        fun cancel() {
            main.removeCallbacks(this)
            worker?.interrupt()
            worker = null
        }
    }

    internal companion object {
        fun readAxis(process: Process): Int? {
            try {
                // A single light node prints just a few lines. Bound the wait before reading the pipe.
                if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) return null
                return process.inputStream.bufferedReader().use { parseAbsMisc(it.readText()) }
            } finally {
                if (process.isAlive) process.destroyForcibly()
                process.inputStream.close()
                process.errorStream.close()
                process.outputStream.close()
            }
        }

        private val name = Regex("""name:\s*"lightsensor-level"""")
        private val axis = Regex("""0028\s*:\s*value\s+(\d+)(?:,.*)?""")

        fun parseAbsMisc(output: String): Int? {
            var named = false
            var inAbs = false
            for (line in output.lineSequence().map { it.trim() }) {
                if (line.startsWith("add device")) {
                    named = false
                    inAbs = false
                }
                if (line.startsWith("name:")) named = name.matches(line)
                if (!named) continue
                if ('(' in line) inAbs = line.startsWith("ABS (0003):")
                if (inAbs) {
                    val match = axis.matchEntire(line.removePrefix("ABS (0003):").trimStart()) ?: continue
                    return match.groupValues[1].toIntOrNull()
                }
            }
            return null
        }
    }
}
