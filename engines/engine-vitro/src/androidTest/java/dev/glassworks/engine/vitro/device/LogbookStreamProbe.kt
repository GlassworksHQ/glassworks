/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookEntry
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Logbook panel's memory probe (#1736): what HA's whole-home `logbook/event_stream` costs Vitro on a device, before
 * the native panel chooses how much of it to hold. For each count in `-e logbook_probe <n,n,…>` it builds one stream
 * frame of that many made-up entries (a mix of plain state changes, service calls and automation runs, with HA's
 * fields), and measures the Java heap at each step Vitro takes with it: the frame's text, its JSON, the parsed
 * [LogbookEntry] rows ([LogbookCardView.parseInOrder]), and what stays once the text and JSON go. It reports the device's
 * limits too (`Runtime.maxMemory`, the memory class, low-RAM). Emulator only; nothing leaves the test process. Skipped
 * without the argument, so the device parity run never runs it.
 *
 *   adb shell am instrument -w -e logbook_probe 1000,10000,50000 \
 *     -e class dev.glassworks.engine.vitro.device.LogbookStreamProbe \
 *     dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
 */
class LogbookStreamProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun report(vararg values: Pair<String, Any?>) {
        instrumentation.sendStatus(0, Bundle().apply { for ((k, v) in values) putString(k, v.toString()) })
    }

    private fun usedMb(): Double {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1048576.0
    }

    private fun settledUsedMb(): Double {
        repeat(3) { Runtime.getRuntime().gc(); System.runFinalization(); SystemClock.sleep(50) }
        return usedMb()
    }

    /** One frame of [n] entries, as HA sends the stream's history: `{id, type: event, event: {events, …}}`. */
    private fun frame(n: Int): String {
        val sb = StringBuilder(n * 260 + 200)
        sb.append("{\"id\":7,\"type\":\"event\",\"event\":{\"events\":[")
        val t0 = 1_765_382_400.0
        for (i in 0 until n) {
            if (i > 0) sb.append(',')
            val id = i % 1500
            val domain = when (id % 5) { 0 -> "light"; 1 -> "switch"; 2 -> "binary_sensor"; 3 -> "lock"; else -> "cover" }
            sb.append("{\"when\":").append(t0 + i * 0.731)
                .append(",\"state\":\"").append(if (i % 2 == 0) "on" else "off")
                .append("\",\"entity_id\":\"").append(domain).append(".device_").append(id)
                .append("\",\"context_id\":\"01JF").append(String.format("%022d", i)).append('"')
            when (i % 10) {
                in 0..4 -> Unit // a plain state change
                in 5..7 -> sb.append(",\"context_user_id\":\"0f3c9a8e2b6d4e1f8a7c5b3d9e2f1a0b\",\"context_event_type\":\"call_service\"")
                    .append(",\"context_domain\":\"").append(domain).append("\",\"context_service\":\"turn_on\"")
                else -> sb.append(",\"context_event_type\":\"automation_triggered\",\"context_domain\":\"automation\"")
                    .append(",\"context_entity_id\":\"automation.rule_").append(id % 80)
                    .append("\",\"context_entity_id_name\":\"Rule ").append(id % 80)
                    .append("\",\"context_name\":\"Rule ").append(id % 80)
                    .append("\",\"context_message\":\"triggered by state of binary_sensor.motion_").append(id % 40).append('"')
            }
            sb.append('}')
        }
        sb.append("],\"start_time\":1765382400.0,\"end_time\":1765393200.0,\"partial\":false}}")
        return sb.toString()
    }

    @Test
    fun measure() {
        val arg = InstrumentationRegistry.getArguments().getString("logbook_probe")
        assumeTrue("no logbook_probe argument", arg != null)
        val counts = arg!!.split(',').map { it.trim().toInt() }
        val am = instrumentation.targetContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        report(
            "device" to "${android.os.Build.VERSION.SDK_INT} ${android.os.Build.SUPPORTED_ABIS.joinToString("/")}",
            "max_heap_mb" to Runtime.getRuntime().maxMemory() / 1048576,
            "memory_class_mb" to am.memoryClass, "large_memory_class_mb" to am.largeMemoryClass,
            "low_ram" to am.isLowRamDevice, "total_ram_mb" to mi.totalMem / 1048576, "avail_ram_mb" to mi.availMem / 1048576,
        )
        for (n in counts) {
            var text: String? = null
            var json: JSONObject? = null
            var rows: List<LogbookEntry>? = null
            val base = settledUsedMb()
            try {
                text = frame(n)
                val frameChars = text.length
                val textMb = usedMb() - base
                val start = SystemClock.elapsedRealtime()
                json = JSONObject(text)
                val jsonMs = SystemClock.elapsedRealtime() - start
                val jsonMb = usedMb() - base
                val parseStart = SystemClock.elapsedRealtime()
                rows = LogbookCardView.parseInOrder(json.getJSONObject("event").getJSONArray("events"))
                val parseMs = SystemClock.elapsedRealtime() - parseStart
                val peakMb = usedMb() - base
                text = null
                json = null
                val keptMb = settledUsedMb() - base
                report(
                    "entries" to n, "frame_mb_utf8" to "%.1f".format(frameChars / 1048576.0), "rows" to rows!!.size, "text_mb" to "%.1f".format(textMb),
                    "with_json_mb" to "%.1f".format(jsonMb), "peak_mb" to "%.1f".format(peakMb),
                    "kept_rows_mb" to "%.1f".format(keptMb), "kept_bytes_per_row" to (keptMb * 1048576 / n).toInt(),
                    "json_ms" to jsonMs, "rows_ms" to parseMs, "pss_mb" to Debug.getPss() / 1024,
                )
            } catch (e: OutOfMemoryError) {
                text = null
                json = null
                rows = null
                report("entries" to n, "oom" to "OutOfMemoryError at ${"%.1f".format(usedMb() - base)} MB over the base")
            }
            rows = null
        }
    }
}
