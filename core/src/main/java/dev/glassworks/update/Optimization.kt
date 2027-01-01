/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.content.Context
import android.os.Process
import android.os.SystemClock
import dev.glassworks.platform.Platform
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

enum class Optimization(val refresh: Boolean = false) {
    YES, NO, CHECKING(true), RUNNING(true), INCONCLUSIVE, UNKNOWN
}

class OptimizationReport(
    val state: Optimization,
    available: Boolean = false,
    val attempted: Boolean = false,
    val failed: Boolean = false,
) {
    val canOptimize = available && (state == Optimization.NO || state == Optimization.INCONCLUSIVE)
}

// Only pairs measured on panels. The ISA is the app process's, not necessarily the device's first ABI.
internal val measured = setOf(27 to "arm64", 29 to "arm", 30 to "arm64")

/** No row or background work for an app process we have no measurements for. */
internal fun measuredIsa(api: Int, abi: String): String? {
    val isa = when (abi) {
        "arm64-v8a" -> "arm64"
        "armeabi-v7a" -> "arm"
        else -> return null
    }
    return isa.takeIf { api to it in measured }
}

/** Kiln can also ask dumpsys for the compiler filter. The app can't, and doesn't parse private OAT
 * headers: even the largest measured uncompiled file was only 1.6 times the listed code. */
internal fun optimization(api: Int, isa: String, listed: Long, compiled: Long): Optimization = when {
    api to isa !in measured || listed < 1_000_000 || compiled <= 0 -> Optimization.UNKNOWN
    compiled >= 4 * listed -> Optimization.YES
    compiled <= 2 * listed -> Optimization.NO
    else -> Optimization.INCONCLUSIVE
}

private fun compileVersion(status: String) = status.substringAfter("versionCode", "").substringBefore(',').trim()

/** sys.glassworks.compile.status is cleared at boot, but may survive a dead or hung updater. */
internal class CompileProgress(private val version: Int, private val now: () -> Long) {
    private var since: Long? = null

    fun read(status: String, alive: Boolean): Optimization? {
        val waiting = status.startsWith("waiting:")
        val code = compileVersion(status)
        val current = code == version.toString() || waiting && code.isEmpty()
        if (!alive || !current || !(waiting || status.startsWith("running:"))) {
            since = null
            return null
        }
        val start = since ?: now().also { since = it }
        if (now() - start >= 15 * 60_000L) return null
        return Optimization.RUNNING
    }
}

/** One worker shared by an app replacement and any simultaneous About requests. Never run on boot. */
internal class OptimizationCheck(
    private val version: Int,
    private val isa: String,
    private val ready: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val property: (String) -> String,
) {
    private val progress = CompileProgress(version, now)
    private val counts = ListedCodeCache()
    private var checkingSince: Long? = null
    private var task: FutureTask<Optimization>? = null

    @Synchronized fun start(context: Context): FutureTask<Optimization> {
        task?.takeUnless { it.isDone }?.let { return it }
        val app = context.applicationContext
        val next = FutureTask {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                checkApp(File(app.applicationInfo.sourceDir), File(app.cacheDir, "listed-code"), Platform.apiLevel)
            } catch (_: Exception) {
                Optimization.UNKNOWN
            }
        }
        task = next
        thread(name = "gw-optimization") { next.run() }
        return next
    }

    private var failed = false

    fun about(context: Context, installing: () -> Boolean): OptimizationReport =
        report(await(start(context), 1_000), context.filesDir, installing())

    fun optimize(context: Context, installing: () -> Boolean): Boolean =
        request(await(start(context), 1_000), context.filesDir, installing())

    // The agent takes the request before init publishes progress. Keep the deadline and previous
    // result in a separate app-private file so a process restart doesn't reopen that gap.
    @Synchronized fun report(state: Optimization, files: File, installing: Boolean): OptimizationReport {
        val source = property("sys.glassworks.agent.source")
        if (source.isEmpty() || property("sys.glassworks.optimize.version") != "1:$source" ||
            property("init.svc.glassworks_agent") != "running") return OptimizationReport(state, failed = failed)
        val status = property("sys.glassworks.compile.status")
        val busy = installing || property("init.svc.glassworks_bundle") == "running" ||
            property("sys.glassworks.bundle.staged").isNotEmpty() || File(files, "frame/bundle-in/manifest").isFile ||
            property("sys.glassworks.update.status") == "requested" && File(files, "update/pending.apk").isFile
        val queued = File(files, "optimize.queued")
        if (queued.isFile) {
            val record = try {
                DataInputStream(queued.inputStream()).use { it.readLong() to it.readUTF() }
            } catch (_: IOException) { null }
            if (!busy && state != Optimization.RUNNING && record != null && record.second == status) {
                if (now() - record.first in 0L until 30_000L) return OptimizationReport(Optimization.RUNNING)
                File(files, "optimize").delete()
                failed = true
            }
            queued.delete()
        }
        val available = !busy && property("init.svc.glassworks_update") != "running" &&
            property("persist.glassworks.compile_after_update") != "off"
        val finished = status.substringBefore(':') in setOf("ok", "error", "skipped", "off") &&
            status.substringAfter(": ").startsWith("manual,") && compileVersion(status) == version.toString()
        val manualError = finished && (status.startsWith("error:") || status.startsWith("skipped:"))
        return OptimizationReport(state, available, attempted = failed || finished, failed = failed || manualError)
    }

    @Synchronized fun request(state: Optimization, files: File, installing: Boolean): Boolean {
        if (!report(state, files, installing).canOptimize) return false
        val tmp = File(files, "optimize.tmp")
        val queued = File(files, "optimize.queued")
        failed = try {
            tmp.writeText("optimize")
            DataOutputStream(queued.outputStream()).use {
                it.writeLong(now())
                it.writeUTF(property("sys.glassworks.compile.status"))
            }
            !tmp.renameTo(File(files, "optimize"))
        } catch (_: IOException) {
            true
        }
        if (failed) {
            tmp.delete()
            queued.delete()
        }
        return !failed
    }

    /** Count from About's first pending answer, not the update receiver. A dashboard that never
     * loads must not keep reloading About. A later manual visit can still get a real answer. */
    fun await(scan: FutureTask<Optimization>, waitMs: Long): Optimization {
        val answer = try {
            scan.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            Optimization.CHECKING
        }
        synchronized(this) {
            if (answer != Optimization.CHECKING) {
                checkingSince = null
                return answer
            }
            val start = checkingSince ?: now().also { checkingSince = it }
            return if (now() - start < 120_000L) Optimization.CHECKING else Optimization.UNKNOWN
        }
    }

    fun checkApp(apk: File, cache: File, api: Int): Optimization {
        val status = property("sys.glassworks.compile.status")
        val alive = status.isNotEmpty() && property("init.svc.glassworks_update") == "running"
        progress.read(status, alive)?.let { return it }
        val listed = counts.read(apk, version, cache, ready) ?: return Optimization.CHECKING
        if (!apk.isFile) return Optimization.UNKNOWN
        val odex = File(File(apk.parentFile, "oat"), "$isa/base.odex")
        val size = odex.length()
        // A compile can start while we read the APK. Don't report a partial file as a failed job.
        if (status != property("sys.glassworks.compile.status")) return Optimization.CHECKING
        return optimization(api, isa, listed, size)
    }
}

/** A disposable count, never the answer: Android can replace the ODEX without updating the APK.
 * One writer. A partial record after a crash is a miss, and a full cache mustn't hide a good result. */
internal class ListedCodeCache {
    private var last: Pair<String, Long>? = null

    fun read(apk: File, version: Int, cache: File, ready: () -> Boolean): Long? {
        val key = "$version:${apk.path}:${apk.lastModified()}:${apk.length()}"
        last?.let { if (it.first == key) return it.second }
        return count(apk, key, cache, ready)?.also { last = key to it }
    }
}

private fun count(apk: File, key: String, cache: File, ready: () -> Boolean): Long? {
    try {
        DataInputStream(cache.inputStream()).use { if (it.readUTF() == key) return it.readLong() }
    } catch (_: IOException) {
        // No complete record yet.
    }
    if (!ready()) return null
    val count = try {
        listedCode(apk, ready)
    } catch (_: IllegalStateException) {
        return null // the dashboard started loading again between passes
    } catch (_: IllegalArgumentException) {
        0L // no usable profile, including debug builds
    }
    try {
        DataOutputStream(cache.outputStream()).use { it.writeUTF(key); it.writeLong(count) }
    } catch (_: IOException) {
        // Keep the result in memory even if there is no room for the file.
    }
    return count
}
