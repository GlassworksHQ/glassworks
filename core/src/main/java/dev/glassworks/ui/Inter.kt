/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.glassworks.core.R
import dev.glassworks.platform.Platform
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import kotlin.math.roundToInt

/**
 * Inter (SIL OFL 1.1), bundled as res/font/inter.ttf: the variable font from google/fonts, with weight
 * and optical-size axes. [typeface] picks the weight and, like CSS `font-optical-sizing: auto`, the
 * optical size from the text size (14 to 32), so the views match the HTML prototypes. Characters Inter
 * lacks fall back to the system's sans-serif. Main thread.
 */
object Inter {
    const val LIGHT = 300
    const val REGULAR = 400
    const val MEDIUM = 500
    const val BOLD = 700

    private const val FONT_FILE_NAME = "inter.ttf"
    private const val STAMP_FILE_NAME = "inter.stamp"
    private const val COPY_BUF_BYTES = 16 * 1024
    private const val RETRY_BACKOFF_MS = 60_000L
    private const val STALE_TEMP_AGE_MS = 10 * 60_000L

    /** Inter's optical size for text of [sizeSp] (1 sp = 1 CSS px at font scale 1), whole steps. */
    fun opticalSize(sizeSp: Float): Int = sizeSp.roundToInt().coerceIn(14, 32)

    /** The `font-variation-settings` string for [weight] at [sizeSp]. */
    fun variation(weight: Int, sizeSp: Float): String =
        String.format(Locale.ROOT, "'wght' %d, 'opsz' %d", weight, opticalSize(sizeSp))

    private val defaultLoad: (Context) -> ByteArray = { c -> c.resources.openRawResource(R.font.inter).use { it.readBytes() } }

    /** Reads the font file; tests point it at the source tree (Robolectric runs without app resources). */
    var load: (Context) -> ByteArray = defaultLoad
        set(v) {
            field = v
            cache.clear()
            byWeightAndSize.clear()
            data = null
            cachedFile = null
            failed = false
            retryAfterMs = Long.MIN_VALUE
            openingMarked = false
            settingsWarmed.set(false)
            loadGeneration++
        }

    /** Where the API 26-28 private copy of [R.font.inter] lives. Replaceable for tests. */
    internal var fontDir: (Context) -> File = ::defaultFontDir

    /** Stamp identifying the installed APK so an app update rewrites the cached font file. Replaceable for tests. */
    internal var appStamp: (Context) -> String = ::defaultAppStamp

    /** Monotonic elapsed clock (ms) for storage-error retry backoff. Replaceable for tests. */
    internal var elapsedMs: () -> Long = SystemClock::elapsedRealtime

    /** Wall clock (ms) for pruning stale leftover temp files. Replaceable for tests. */
    internal var nowMs: () -> Long = System::currentTimeMillis

    /** Duration (ns) of the last API 26-28 font copy to disk, or -1 if none has occurred. */
    @Volatile internal var lastCopyNs: Long = -1L
        private set

    /** Duration (ns) of the last API 26-28 cached-file CRC32 verification on reuse, or -1 if none has occurred. */
    @Volatile internal var lastReuseNs: Long = -1L
        private set

    /** Clears in-memory caches and hooks to defaults (tests). */
    internal fun resetForTest() {
        cache.clear()
        byWeightAndSize.clear()
        data = null
        cachedFile = null
        failed = false
        retryAfterMs = Long.MIN_VALUE
        openingMarked = false
        settingsWarmed.set(false)
        lastCopyNs = -1L
        lastReuseNs = -1L
        fontDir = ::defaultFontDir
        appStamp = ::defaultAppStamp
        elapsedMs = SystemClock::elapsedRealtime
        nowMs = System::currentTimeMillis
        load = defaultLoad
    }

    private val cache = ConcurrentHashMap<String, Typeface>()

    /** [typeface]'s answers by weight and optical size, without formatting the variation string on every call. */
    private val byWeightAndSize = ConcurrentHashMap<Int, Typeface>()
    private val settingsWarmed = AtomicBoolean(false)

    /**
     * Pre-warms the settings section font variants off the main thread on Android 10+ ([Platform.hasFontBuilder])
     * so first-time tab switches don't parse the variable font or initialize Minikin shaping tables inline.
     */
    fun warmSettings(context: Context) {
        if (!Platform.hasFontBuilder || failed || !settingsWarmed.compareAndSet(false, true)) return
        val app = context.applicationContext ?: context
        val dp = app.resources.displayMetrics.density
        Thread({
            runCatching {
                val paint = Paint()
                for ((weight, sp) in SETTINGS_WARM_VARIANTS) {
                    paint.typeface = typeface(app, weight, sp)
                    paint.textSize = sp * dp
                    paint.measureText("Aa0")
                }
            }
        }, "gw-inter-warm").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
            start()
        }
    }

    private val SETTINGS_WARM_VARIANTS = arrayOf(
        REGULAR to 15f,
        REGULAR to 16.5f,
        LIGHT to 24f,
        LIGHT to 28f,
    )

    /** The file, read once ([buffer]); written under the object's lock, so any thread can read it. */
    @Volatile private var data: ByteBuffer? = null
    @Volatile private var cachedFile: File? = null
    @Volatile private var loadGeneration: Long = 0L
    @Volatile private var retryAfterMs: Long = Long.MIN_VALUE
    @Volatile private var openingMarked: Boolean = false
    private var failed = false

    private sealed class BuildResult {
        class Loaded(val typeface: Typeface) : BuildResult()
        object PermanentFallback : BuildResult()
        object TransientFallback : BuildResult()
    }

    /**
     * The font file as one direct buffer, read once for everything that needs it: every [typeface], and [fileBytes].
     * Any thread.
     */
    private fun buffer(context: Context): ByteBuffer = data ?: synchronized(this) {
        data ?: run {
            dev.glassworks.OpeningTime.mark("font")
            val bytes = load(context)
            ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }.also {
                data = it
                dev.glassworks.OpeningTime.mark("fontReady")
            }
        }
    }

    /**
     * The font file's bytes, for a page that loads Inter itself (Vitro's island pages, `@font-face`). On Android 10+
     * ([Platform.hasFontBuilder]) this copies out of the shared in-memory [ByteBuffer] that [typeface] reads. Below
     * Android 10, [typeface] either reads a private file on disk (API 26–28) or falls back to the system font (below
     * 26) and never reads an in-memory buffer, so this reads the resource per call without keeping a whole-font buffer
     * in memory. A new array each call, which the caller keeps. Any thread.
     */
    fun fileBytes(context: Context): ByteArray {
        if (!Platform.hasFontBuilder) return load(context)
        val src = buffer(context).duplicate()
        src.position(0)
        return ByteArray(src.remaining()).also { src.get(it) }
    }

    /** [weight] at [sizeSp]; [opticalSize] overrides the optical size (the boot's text uses 14 at every size). */
    fun typeface(context: Context, weight: Int, sizeSp: Float, opticalSize: Int? = null): Typeface {
        val opsz = opticalSize ?: opticalSize(sizeSp)
        if (weight !in 0..0xFFFFFF || opsz !in 0..0xFF) return typefaceByKey(context, weight, sizeSp, opticalSize).first
        val fast = (weight shl 8) or opsz
        byWeightAndSize[fast]?.let { return it }
        val (tf, cacheable) = typefaceByKey(context, weight, sizeSp, opticalSize)
        if (cacheable) byWeightAndSize[fast] = tf
        return tf
    }

    private fun typefaceByKey(context: Context, weight: Int, sizeSp: Float, opticalSize: Int?): Pair<Typeface, Boolean> {
        val key = opticalSize?.let { String.format(Locale.ROOT, "'wght' %d, 'opsz' %d", weight, it) } ?: variation(weight, sizeSp)
        cache[key]?.let { return it to true }
        return when (val r = build(context, weight, key)) {
            is BuildResult.Loaded -> r.typeface.also { cache[key] = it } to true
            BuildResult.PermanentFallback -> fallback(weight).also { cache[key] = it } to true
            BuildResult.TransientFallback -> fallback(weight) to false
        }
    }

    private fun build(context: Context, weight: Int, settings: String): BuildResult {
        if (failed) return BuildResult.PermanentFallback
        if (Platform.hasFontBuilder) {
            return buildFromBuffer(context, weight, settings)?.let(BuildResult::Loaded) ?: BuildResult.PermanentFallback
        }
        if (Platform.hasTypefaceBuilder) return buildFromFile(context, weight, settings)
        return BuildResult.PermanentFallback
    }

    private fun buildFromBuffer(context: Context, weight: Int, settings: String): Typeface? = try {
        // One copy of the file for every instance (Font.Builder(Resources, id) would read it each time).
        val buf = buffer(context).duplicate()
        val font = Font.Builder(buf).setWeight(weight).setSlant(FontStyle.FONT_SLANT_UPRIGHT)
            .setFontVariationSettings(settings).build()
        Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build())
            .setSystemFallback("sans-serif")
            .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
            .build()
    } catch (t: Throwable) {
        Log.w("Glassworks", "Inter unavailable, using sans-serif", t)
        failed = true
        null
    }

    /**
     * Android 8–9 (API 26–28): [Typeface.Builder] accepts a [File] with variation settings. Copy [R.font.inter]
     * once into private storage (without holding the whole font in memory) and build each variant from it.
     * Storage errors back off for [RETRY_BACKOFF_MS] without poisoning the process; only a fresh copy rejected
     * by [Typeface.Builder] permanently falls back to sans-serif.
     */
    private fun buildFromFile(context: Context, weight: Int, settings: String): BuildResult {
        val now = elapsedMs()
        if (retryAfterMs != Long.MIN_VALUE && now < retryAfterMs) return BuildResult.TransientFallback
        val prepared = ensureFontFile(context, forceRewrite = false)
            ?: return transientStorageFallback()
        val (file, fresh) = prepared
        val built = tryBuildTypeface(file, weight, settings)
        if (built != null) {
            retryAfterMs = Long.MIN_VALUE
            return BuildResult.Loaded(built)
        }
        if (!fresh) {
            // Reused file failed to parse (e.g. damaged after verification): rewrite once and retry.
            val rewritten = ensureFontFile(context, forceRewrite = true)
                ?: return transientStorageFallback()
            val retried = tryBuildTypeface(rewritten.first, weight, settings)
            if (retried != null) {
                retryAfterMs = Long.MIN_VALUE
                return BuildResult.Loaded(retried)
            }
        }
        Log.w("Glassworks", "Inter unavailable, using sans-serif")
        failed = true
        return BuildResult.PermanentFallback
    }

    private fun tryBuildTypeface(file: File, weight: Int, settings: String): Typeface? = try {
        Platform.typefaceWithVariations(file, weight, italic = false, variationSettings = settings)
    } catch (t: Throwable) {
        Log.w("Glassworks", "Inter typeface build failed", t)
        null
    }

    private fun transientStorageFallback(): BuildResult {
        retryAfterMs = elapsedMs() + RETRY_BACKOFF_MS
        return BuildResult.TransientFallback
    }

    private fun ensureFontFile(context: Context, forceRewrite: Boolean): Pair<File, Boolean>? {
        if (!forceRewrite) {
            cachedFile?.takeIf { it.isFile && it.length() >= 12L }?.let { return it to false }
        }
        return synchronized(this) {
            if (!forceRewrite) {
                cachedFile?.takeIf { it.isFile && it.length() >= 12L }?.let { return@synchronized it to false }
            }
            val markOpen = !openingMarked
            if (markOpen) {
                openingMarked = true
                dev.glassworks.OpeningTime.mark("font")
            }
            val dir = fontDir(context)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return@synchronized null
            val target = File(dir, FONT_FILE_NAME)
            val stampFile = File(dir, STAMP_FILE_NAME)
            val expected = expectedStamp(context)
            if (!forceRewrite) {
                val t0 = System.nanoTime()
                if (isFileValid(target, stampFile, expected)) {
                    lastReuseNs = System.nanoTime() - t0
                    cachedFile = target
                    if (markOpen) dev.glassworks.OpeningTime.mark("fontReady")
                    return@synchronized target to false
                }
            }
            if (forceRewrite) {
                cachedFile = null
                target.delete()
                stampFile.delete()
            }
            cleanStaleTemps(dir)
            val copied = copyFontToDisk(context, dir, target, stampFile, expected)
            if (copied) {
                cachedFile = target
                if (markOpen) dev.glassworks.OpeningTime.mark("fontReady")
                target to true
            } else {
                null
            }
        }
    }

    private fun cleanStaleTemps(dir: File) {
        val cutoff = nowMs() - STALE_TEMP_AGE_MS
        dir.listFiles()?.forEach { f ->
            if (f.isFile &&
                (f.name.startsWith("$FONT_FILE_NAME.tmp.") || f.name.startsWith("$STAMP_FILE_NAME.tmp.")) &&
                f.lastModified() <= cutoff
            ) {
                f.delete()
            }
        }
    }

    private fun copyFontToDisk(context: Context, dir: File, target: File, stampFile: File, expectedStamp: String): Boolean {
        val t0 = System.nanoTime()
        val suffix = "${Process.myPid()}.${System.nanoTime()}"
        val tmp = File(dir, "$FONT_FILE_NAME.tmp.$suffix")
        val stampTmp = File(dir, "$STAMP_FILE_NAME.tmp.$suffix")
        try {
            val crc = CRC32()
            var total = 0L
            openSource(context).use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(COPY_BUF_BYTES)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        crc.update(buf, 0, n)
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.flush()
                }
            }
            if (total < 12L) return false
            stampTmp.writeText("$expectedStamp\n$total\n${crc.value}\n")
            if (!replaceFile(tmp, target)) return false
            if (!replaceFile(stampTmp, stampFile)) {
                target.delete()
                return false
            }
            lastCopyNs = System.nanoTime() - t0
            return true
        } catch (t: Throwable) {
            Log.w("Glassworks", "Failed to copy Inter font file, falling back to sans-serif", t)
            return false
        } finally {
            if (tmp.exists()) tmp.delete()
            if (stampTmp.exists()) stampTmp.delete()
        }
    }

    private fun isFileValid(target: File, stampFile: File, expectedStamp: String): Boolean {
        if (!target.isFile || !stampFile.isFile) return false
        return try {
            val lines = stampFile.readLines()
            if (lines.size < 3 || lines[0] != expectedStamp) return false
            val expectedLen = lines[1].toLongOrNull() ?: return false
            val expectedCrc = lines[2].toLongOrNull() ?: return false
            if (expectedLen < 12L || target.length() != expectedLen) return false
            val crc = CRC32()
            var total = 0L
            FileInputStream(target).use { input ->
                val buf = ByteArray(COPY_BUF_BYTES)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    crc.update(buf, 0, n)
                    total += n
                }
            }
            total == expectedLen && crc.value == expectedCrc
        } catch (_: Throwable) {
            false
        }
    }

    private fun openSource(context: Context): InputStream =
        if (load === defaultLoad) context.resources.openRawResource(R.font.inter)
        else ByteArrayInputStream(load(context))

    private fun expectedStamp(context: Context): String {
        val base = appStamp(context)
        return if (load === defaultLoad) base else "$base:custom:$loadGeneration"
    }

    private fun replaceFile(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        if (dst.exists() && dst.delete() && src.renameTo(dst)) return true
        return false
    }

    private fun defaultFontDir(context: Context): File {
        val root = context.noBackupFilesDir ?: context.filesDir
        return File(root, "fonts")
    }

    @Suppress("DEPRECATION")
    private fun defaultAppStamp(context: Context): String {
        val pkg = runCatching { context.packageManager?.getPackageInfo(context.packageName, 0) }.getOrNull()
        val ver = pkg?.versionCode ?: 0
        val updated = pkg?.lastUpdateTime ?: 0L
        val apk = runCatching { context.applicationInfo?.sourceDir?.let(::File) }.getOrNull()
        val apkSig = if (apk != null && apk.isFile) "${apk.length()}:${apk.lastModified()}" else "0:0"
        return "$ver:$updated:$apkSig"
    }

    private fun fallback(weight: Int): Typeface = Typeface.create(
        when {
            weight <= LIGHT -> "sans-serif-light"
            weight >= BOLD -> "sans-serif"
            weight >= MEDIUM -> "sans-serif-medium"
            else -> "sans-serif"
        },
        if (weight >= BOLD) Typeface.BOLD else Typeface.NORMAL,
    )
}
