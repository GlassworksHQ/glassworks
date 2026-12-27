/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shellyxl.frame

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.glassworks.screen.LightSource
import dev.glassworks.shellyxl.relay.InputDevices
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Some STK3A5x panels stay silent until the light changes (#4703). Give Android one integration
 * cycle plus scheduling time, then ask the input driver for its current reading once.
 * The axis has no standard unit. Only supply [toLux] (via [linear] or [levels]) once paired
 * readings establish the conversion.
 */
internal class Stk3a5xLight(
    private val ambient: LightSource,
    private val toLux: (Int) -> Float?,
    private val logTag: String? = null,
    private val findDevice: (String) -> String? = { InputDevices.find(it) },
    private val getEvent: (String) -> Process = { ProcessBuilder("/system/bin/getevent", "-p", it).start() },
) : LightSource {
    private data class Reading(val raw: Int, val lux: Float)

    private fun read(): Reading? {
        val node = findDevice("lightsensor-level") ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val raw = readAxis(getEvent(node)) ?: return null
        val lux = toLux(raw)?.takeIf { it.isFinite() && it >= 0f } ?: return null
        return Reading(raw, lux)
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
                val result = try {
                    read()
                } catch (_: Exception) {
                    // Interrupted, no getevent or no access. Keep listening for Android's first event.
                    null
                }
                main.post {
                    if (worker === reading) {
                        worker = null
                        if (result != null) {
                            if (logTag != null) Log.i(logTag, "light: initial read ${result.lux} lx (raw=${result.raw})")
                            onLux(result.lux)
                        }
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
        /**
         * Fixed-factor conversion (`raw * factor`) for a driver whose `ABS_MISC` value scales
         * linearly with Android lux (including `factor = 1f` when the axis is already in lux).
         * Negative inputs and non-finite outputs return null.
         */
        fun linear(factor: Float): (Int) -> Float? {
            require(factor.isFinite() && factor > 0f) { "factor must be finite and positive" }
            return { raw ->
                if (raw < 0) null
                else (raw.toDouble() * factor.toDouble()).toFloat().takeIf { it.isFinite() && it >= 0f }
            }
        }

        /**
         * Discrete-level conversion for a driver whose `ABS_MISC` value is a 0-based level index
         * into Android's lux table. Pass null for any level that should stay unknown; out-of-range
         * indices return null.
         */
        fun levels(vararg luxByLevel: Float?): (Int) -> Float? {
            require(luxByLevel.isNotEmpty()) { "levels table must not be empty" }
            val table = luxByLevel.copyOf()
            for (lux in table) {
                if (lux != null) require(lux.isFinite() && lux >= 0f) { "level lux must be finite and non-negative" }
            }
            return { raw -> if (raw in table.indices) table[raw] else null }
        }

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
