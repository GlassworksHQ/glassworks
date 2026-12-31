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

enum class Optimization { YES, NO, RUNNING, UNKNOWN }

data class OptimizationStatus(val state: Optimization, val refresh: Boolean = false)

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
    else -> Optimization.UNKNOWN
}

/** sys.glassworks.compile.status is cleared at boot, but may survive a dead or hung updater. */
internal class CompileProgress(private val version: Int, private val now: () -> Long) {
    private var since: Long? = null

    fun read(status: String, alive: Boolean): Optimization? {
        val waiting = status.startsWith("waiting:")
        val code = status.substringAfter("versionCode", "").substringBefore(',').trim()
        val current = code == version.toString() || waiting && code.isEmpty()
        if (!alive || !current || !(waiting || status.startsWith("running:"))) {
            since = null
            return null
        }
        val start = since ?: now().also { since = it }
        if (now() - start >= 15 * 60_000L) return null
        return if (waiting) Optimization.UNKNOWN else Optimization.RUNNING
    }
}

/** One worker shared by an app replacement and any simultaneous About requests. Never run on boot. */
internal class OptimizationCheck(
    private val version: Int,
    private val isa: String,
    private val ready: () -> Boolean,
    private val property: (String) -> String,
) {
    private val progress = CompileProgress(version, SystemClock::elapsedRealtime)
    private var task: FutureTask<OptimizationStatus>? = null

    @Synchronized fun start(context: Context): FutureTask<OptimizationStatus> {
        task?.takeUnless { it.isDone }?.let { return it }
        val app = context.applicationContext
        val next = FutureTask {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                checkApp(app)
            } catch (_: Exception) {
                OptimizationStatus(Optimization.UNKNOWN)
            }
        }
        task = next
        thread(name = "gw-optimization") { next.run() }
        return next
    }

    fun about(context: Context): OptimizationStatus = try {
        start(context).get(1, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        OptimizationStatus(Optimization.UNKNOWN, refresh = true)
    }

    private fun checkApp(app: Context): OptimizationStatus {
        val status = property("sys.glassworks.compile.status")
        val alive = status.isNotEmpty() && property("init.svc.glassworks_update") == "running"
        val job = progress.read(status, alive)
        if (job == Optimization.RUNNING) return OptimizationStatus(job, refresh = true)
        val unknown = OptimizationStatus(Optimization.UNKNOWN, refresh = job != null)
        val apk = File(app.applicationInfo.sourceDir)
        val listed = cachedListedCode(apk, version, File(app.cacheDir, "listed-code"), ready) ?: return unknown
        if (job != null || !apk.isFile) return unknown
        val odex = File(File(apk.parentFile, "oat"), "$isa/base.odex")
        val size = odex.length()
        // A compile can start while we read the APK. Don't report a partial file as a failed job.
        if (status != property("sys.glassworks.compile.status")) return OptimizationStatus(Optimization.UNKNOWN, refresh = true)
        return OptimizationStatus(optimization(Platform.apiLevel, isa, listed, size))
    }
}

/** A disposable count, never the answer: Android can replace the ODEX without updating the APK.
 * One writer. A partial record after a crash is a miss, and a full cache mustn't hide a good result. */
internal fun cachedListedCode(apk: File, version: Int, cache: File, ready: () -> Boolean): Long? {
    val key = "$version:${apk.path}:${apk.lastModified()}:${apk.length()}"
    try {
        DataInputStream(cache.inputStream()).use { if (it.readUTF() == key) return it.readLong() }
    } catch (_: IOException) {
        // No complete record yet.
    }
    if (!ready()) return null
    val count = try {
        listedCode(apk, ready)
    } catch (_: IllegalArgumentException) {
        0L // no usable profile, including debug builds
    }
    try {
        DataOutputStream(cache.outputStream()).use { it.writeUTF(key); it.writeLong(count) }
    } catch (_: IOException) {
        // About can check again next time.
    }
    return count
}
