/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import dev.glassworks.engine.vitro.island.VitroIslandServer
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * A picture's URL and body as [VitroCardContext.loadImage] reads them: the URL as the browser parses an `img`'s `src`,
 * and the body decoded downsampled, held in memory up to [MAX_IMAGE_BYTES] and spooled to a file past it (#1783: HA's
 * img shows a picture of any size).
 */
internal object ImageBody {
    /** The largest encoded image read into memory. A larger one is spooled to a file, up to [MAX_SPOOLED_IMAGE_BYTES]. */
    const val MAX_IMAGE_BYTES = 12 shl 20

    /** The largest encoded image spooled to a file and decoded; past it the load fails (null). */
    const val MAX_SPOOLED_IMAGE_BYTES = 64L shl 20

    /** Free space left on the cache's volume after a spool, whatever the picture's size: the panel's flash is small. */
    const val SPOOL_RESERVE_BYTES = 32L shl 20

    /** The cache dir's folder for spooled pictures: emptied once per process, before the first spool. */
    const val SPOOL_DIR = "vitro-spool"

    /** One spool at a time: three loader threads at the cap at once would be three times its disk. */
    private val spooling = Semaphore(1)

    /**
     * A load waiting for the spool ([whenSpoolFree]): [retry] on its turn, or [giveUp] on cancellation or at its deadline
     * ([System.nanoTime]) if it hasn't by then.
     */
    private class Waiter(val snapshot: SnapshotFetch?, val retry: () -> Unit, val giveUp: () -> Unit)

    /** The loads that found [spooling] taken ([SpoolBusy]), in order. Guarded by [spoolLock]. */
    private val spoolWaiters = java.util.ArrayDeque<Waiter>()
    private val spoolLock = Any()

    /**
     * The waiter whose turn it is ([advance] gave it, [endTurn] ends it), its retry queued or running; null for none.
     * Guarded by [spoolLock].
     */
    private var turn: Waiter? = null

    /** How long a picture waits for the spool, all its turns together, before it gives up (as it did on a thread before #1826). */
    const val SPOOL_WAIT_MS = 30_000L

    /** Gives a waiter up at its deadline: a daemon thread, made on first use. */
    private val deadlines by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vitro-spool-wait").apply { isDaemon = true } }
    }

    /**
     * A picture past the cap found another one spooling ([decode]): it holds no thread while it waits (#1826: two or
     * three at once held the loader's threads for up to 30 s), its load asks again in its turn ([whenSpoolFree]). What
     * it had read is dropped: a body with no declared length is read again from the start.
     */
    class SpoolBusy : RuntimeException("another picture is spooling") {
        override fun fillInStackTrace(): Throwable = this
    }

    /**
     * Queues a load that found the spool taken: [retry] runs in its turn on the loader's next free thread
     * ([ImagePool.runFirst]), one waiter's at a time (each retry of a body with no declared length reads its first
     * [MAX_IMAGE_BYTES] again, so they don't all go at once, only to lose the race to one), and its caller calls [endTurn]
     * when that retry is over, whatever came of it. A load still waiting at [deadline] ([System.nanoTime]) is given up
     * ([giveUp]) instead, its turn's retry not started yet included: a download dripping into the spool for minutes, or
     * loader threads all held by slow pictures, don't hold the pictures behind them for as long.
     */
    fun whenSpoolFree(deadline: Long, giveUp: () -> Unit, snapshot: SnapshotFetch? = null, retry: () -> Unit) {
        val waiter = Waiter(snapshot, retry, giveUp)
        val accepted = synchronized(spoolLock) {
            snapshot?.cancelled != true && spoolWaiters.add(waiter)
        }
        if (!accepted) return giveUp()
        val left = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0)
        // A waiter whose turn's retry hasn't started is still here: given up, its [begin] passes the turn on.
        deadlines.schedule({ if (synchronized(spoolLock) { spoolWaiters.remove(waiter) }) waiter.giveUp() }, left, java.util.concurrent.TimeUnit.MILLISECONDS)
        advance()
    }

    /** Like a deadline, cancellation takes the waiter out before it can start a retry. */
    fun cancelSpoolWait(snapshot: SnapshotFetch) {
        val waiter = synchronized(spoolLock) {
            val pending = spoolWaiters.firstOrNull { it.snapshot === snapshot } ?: return
            spoolWaiters.remove(pending)
            pending
        }
        waiter.giveUp()
    }

    /** A waiter's retry ([whenSpoolFree]) is over: the next one may have its turn. */
    fun endTurn() {
        synchronized(spoolLock) { turn = null }
        advance()
    }

    /**
     * The first waiter's turn, when the spool is free and no other waiter's retry is running: its retry goes ahead of the
     * loader's queue, and the waiter stays under its deadline until a thread starts it (#1846 review: a thread held by a
     * slow picture, or a callback that blocks, never strands it past its deadline).
     */
    private fun advance() {
        val next = synchronized(spoolLock) {
            if (turn != null || spooling.availablePermits() == 0) return
            spoolWaiters.peekFirst()?.also { turn = it }
        } ?: return
        ImagePool.runFirst { begin(next) }
    }

    /** A thread starts [waiter]'s turn: its retry, unless its deadline gave it up first, which passes the turn on. */
    private fun begin(waiter: Waiter) {
        val mine = synchronized(spoolLock) {
            spoolWaiters.remove(waiter).also { if (!it && turn === waiter) turn = null }
        }
        if (mine) waiter.retry() else advance()
    }

    /** The spool is free again: the next waiter's turn, unless one's retry is still running ([endTurn] moves on then). */
    private fun releaseSpool() {
        spooling.release()
        advance()
    }

    /** Tests: takes the spool, as a picture spooling would; the function returned releases it. */
    internal fun holdSpoolForTests(): () -> Unit {
        spooling.acquire()
        return ::releaseSpool
    }

    /** Tests: how many loads are waiting for the spool right now. */
    internal fun spoolWaiterCountForTests(): Int = synchronized(spoolLock) { spoolWaiters.size }

    /**
     * Tests: the spool as a new process has it, free, no waiters and no turn running: a test that stopped between a
     * waiter's retry and its [endTurn] doesn't leave the next test's waiters stuck until their deadline (#1846).
     */
    internal fun resetSpoolForTests() {
        synchronized(spoolLock) {
            spoolWaiters.clear()
            turn = null
        }
        spooling.drainPermits()
        spooling.release()
    }

    /** Whether this process has emptied [SPOOL_DIR] yet: a process killed mid-write (low memory) leaves its file. */
    private val swept = AtomicBoolean(false)

    /** Tests: the next spool sweeps [SPOOL_DIR] again, as a new process's first would. */
    internal fun forgetSweepForTests() = swept.set(false)

    /**
     * [raw] as the browser reads an `img`'s `src` (the WHATWG URL parser): C0 controls and spaces stripped from both
     * ends, ASCII tab, LF and CR removed everywhere, `\` read as `/` before the query of an http(s) URL (a relative one
     * included: HA's page is http(s)), and what's left percent-encoded as the parser encodes it (a space, `"`, `<`, `>`,
     * a C0 control, DEL and any non-ASCII character, as UTF-8; in the path also `` ` ``, `^`, `{` and `}`; in a query
     * also `'`). A `%` stays, as the parser leaves it. HA's `hassUrl` keeps all of it (#1783, #1805). Not done: a
     * non-ASCII host's punycode and `..` segments, which the server resolves.
     */
    fun browserUrl(raw: String): String {
        var url = raw.trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }
        val scheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(url)?.groupValues?.get(1)?.lowercase()
        if (scheme == null || scheme == "http" || scheme == "https") {
            val end = url.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) url.length else it }
            url = url.substring(0, end).replace('\\', '/') + url.substring(end)
        }
        val out = StringBuilder(url.length)
        var part = 0 // 0: before the query, 1: the query, 2: the fragment (never sent)
        var i = 0
        while (i < url.length) {
            // By code point (Character.codePointAt, not String.codePoints: that's API 24), so a character past the BMP
            // is encoded as its four UTF-8 bytes, not as two lone surrogates.
            val cp = Character.codePointAt(url, i)
            val n = Character.charCount(cp)
            val ch = url[i]
            if (ch == '?' && part == 0) part = 1 else if (ch == '#' && part < 2) part = 2
            val encode = cp <= 0x20 || cp >= 0x7F || ch == '"' || ch == '<' || ch == '>' ||
                (part == 0 && (ch == '`' || ch == '^' || ch == '{' || ch == '}')) || (part == 1 && ch == '\'')
            if (!encode) {
                out.append(ch)
            } else {
                url.substring(i, i + n).toByteArray(Charsets.UTF_8).forEach { b -> out.append('%').append("%02X".format(b.toInt() and 0xFF)) }
            }
            i += n
        }
        return out.toString()
    }

    /**
     * [raw] as the loader fetches it ([resolve]), as a key for what's known about a picture by its address
     * ([SvgFallback]); one the loader fetches nothing from keeps its [browserUrl] spelling.
     */
    fun absolute(raw: String, haBase: String): String = resolve(raw, haBase) ?: browserUrl(raw)

    /** What part of its size (a half: 2, a quarter: 4, …) an image [longest] px long is decoded at to be within [maxDim]. */
    internal fun sampleOf(longest: Int, maxDim: Int): Int {
        var sample = 1
        while (longest / sample > maxDim) sample *= 2
        return sample
    }

    /** Power-of-2 sample size fitting [w] x [h] within [maxDim] on the long side and [maxPixels] total pixels (#4153). */
    internal fun sampleOf(w: Int, h: Int, maxDim: Int, maxPixels: Int = 0): Int {
        var sample = sampleOf(max(w, h), maxDim)
        if (maxPixels > 0) while (sample < 64 && (w.toLong() / sample) * (h.toLong() / sample) > maxPixels) sample *= 2
        return sample
    }

    /** Long side [decodeTurned] produces for [w] x [h] with [maxDim]/[box] at [rawBpp] B/px; shared with backdrop resize checks. */
    internal fun decodedLongSide(w: Int, h: Int, maxDim: Int, box: PictureBox?, rawBpp: Int): Int {
        val longest = max(w, h)
        if (longest <= 0) return 0
        val maxPixels = box?.maxPixels ?: 0
        val usual = longest / sampleOf(w, h, maxDim, maxPixels)
        val want = box?.takeIf { !it.small }?.longSide(w, h) ?: 0
        if (want <= usual) return usual
        return max(usual, if (maxPixels > 0) min(want, longest / fittedSampleOf(w, h, want, rawBpp)) else want)
    }

    /** The options that decode the image [bounds] measured within [maxDim] on its long edge (and [maxPixels] if > 0). */
    private fun options(bounds: BitmapFactory.Options, fullColor: Boolean, maxDim: Int = VitroCardContext.MAX_IMAGE_DIM, maxPixels: Int = 0): BitmapFactory.Options? {
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        return BitmapFactory.Options().apply {
            inSampleSize = sampleOf(bounds.outWidth, bounds.outHeight, maxDim, maxPixels)
            inPreferredConfig = if (fullColor) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        }
    }

    private val largeLock = Any()

    /** The most bytes a PNG or a WebP is read at to have its last half averaged ([decodeFitting]): 12 MB on a panel with 1 GB ([BigPictures.largestRead]). */
    @Volatile internal var largestRead = 12L * 1024 * 1024

    /** [read] at half its size, by averaging; [read] is freed, also when there's no memory for it. */
    private fun half(read: Bitmap): Bitmap {
        var out: Bitmap? = null
        try {
            return Bitmap.createScaledBitmap(read, max(1, read.width / 2), max(1, read.height / 2), true).also { out = it }
        } finally {
            if (out !== read) read.recycle()
        }
    }

    /** A JPEG larger than this is read strip by strip to be dithered, px: whole at 32 bits it takes 4 MB for a moment. */
    private const val WHOLE_PX = 1L shl 20

    /** A picture that has no more px than this itself is kept in full color, 0.25 MB more at most: stretched over a card, its pattern would be too. */
    internal const val FEW_PX = 128 * 1024

    /**
     * How a picture is read: in [full] color, or in 16 bits a pixel, dithered ([PictureColors]) unless it's a camera's, which changes too
     * often to spend time on ([still] false). [parts] opens it to read strip by strip, which one that comes [inPasses] isn't.
     */
    private class Read(val full: Boolean, val still: Boolean, val parts: () -> BitmapRegionDecoder?, val staticPng: () -> Boolean, val inPasses: () -> Boolean) {
        /** 32 bits, to begin with at least. */
        val deep get() = full || still

        fun finish(bitmap: Bitmap?): Bitmap? = if (full || !still || bitmap == null) bitmap else PictureColors.lighter(bitmap)
    }

    /**
     * [decode] with [options]. Android shrinks a JPEG by averaging, but a PNG or a WebP by skipping pixels, which leaves edges
     * ragged. One asked for at a small size ([maxDim]) takes its last half by averaging instead: decoded twice as large first,
     * under 1440 px long, and one at a time, so a page of them never holds more than one that large.
     */
    private fun smoothly(bounds: BitmapFactory.Options, options: BitmapFactory.Options, maxDim: Int, decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val sample = options.inSampleSize
        if (sample < 2 || maxDim >= VitroCardContext.MAX_IMAGE_DIM || bounds.outMimeType == "image/jpeg") return decode(options)
        options.inSampleSize = sample / 2
        return synchronized(largeLock) {
            val large = decode(options) ?: return null
            half(large)
        }
    }

    /**
     * An encoded image (the first [length] bytes of [bytes]), downsampled to [maxDim] on its long
     * edge and turned as its EXIF says ([PhotoTurn]); null when it isn't one. When [naturalSizeOut] has size >= 2, writes its
     * intrinsic `(width, height)`, as it's seen.
     */
    fun decodeBytes(
        bytes: ByteArray,
        fullColor: Boolean = false,
        length: Int = bytes.size,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
        still: Boolean = true,
        card: CardRead? = null,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, length, bounds)
        @Suppress("DEPRECATION") // the other one is API 31
        val parts = { BitmapRegionDecoder.newInstance(bytes, 0, length, true) }
        val turn by lazy(LazyThreadSafetyMode.NONE) { PhotoTurn.of(bytes, length) }
        val full = card?.header(bounds, bounds.outMimeType == "image/jpeg" && turn.quarter, bytes, length) ?: fullColor
        val read = Read(full || box?.small == true, still, parts, { PlanPng.still(bytes, length) }) { PictureColors.inPasses(bytes, length) }
        val bitmap = decodeTurned(bounds, { turn }, read, maxDim, naturalSizeOut, box) { BitmapFactory.decodeByteArray(bytes, 0, length, it) }
        if (still && bitmap != null && bounds.outMimeType == "image/webp") {
            AnimatedWebp.remember(bitmap, bytes, length, bounds.outWidth, bounds.outHeight)
        }
        return bitmap
    }

    /**
     * The smallest power-of-2 [BitmapFactory.Options.inSampleSize] whose decoded intermediate fits within [largestRead]
     * bytes at [rawBpp] bytes per pixel, while still keeping the long side at least [target] where memory allows.
     */
    internal fun fittedSampleOf(w: Int, h: Int, target: Int, rawBpp: Int): Int {
        val longest = max(w, h)
        var sample = 1
        while (longest / (sample * 2) >= target) sample *= 2
        while (sample < 64 && (w.toLong() / sample) * (h.toLong() / sample) * rawBpp > largestRead) sample *= 2
        return sample
    }

    /**
     * The image [bounds] measured at the size [box] shows it at, and turned: read at the half, quarter, … that's just larger, then
     * scaled and turned in one step. One at a time, as both copies are held meanwhile. Null when it's no larger than what [usual]
     * reads anyway, and where that takes more memory than there is: the usual way is left then.
     */
    private fun decodeFitting(
        bounds: BitmapFactory.Options, turned: PhotoTurn, read: Read, box: PictureBox, usual: Int, decode: (BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        val longest = max(bounds.outWidth, bounds.outHeight)
        val usualLong = longest / sampleOf(bounds.outWidth, bounds.outHeight, usual, box.maxPixels)
        val target = if (turned.quarter) box.longSide(bounds.outHeight, bounds.outWidth) else box.longSide(bounds.outWidth, bounds.outHeight)
        if (target <= usualLong) return null
        val jpeg = bounds.outMimeType == "image/jpeg"
        val exact = if (read.still && jpeg) {
            if (turned.quarter) box.jpegSize(bounds.outHeight, bounds.outWidth)?.let { it.second to it.first }
            else box.jpegSize(bounds.outWidth, bounds.outHeight)
        } else null
        val opts = options(bounds, read.full, longest) ?: return null
        while (longest / (opts.inSampleSize * 2) >= target) opts.inSampleSize *= 2
        return synchronized(largeLock) {
            try {
                val dither = read.still && !read.full
                val stripPx = bounds.outWidth.toLong() * bounds.outHeight / opts.inSampleSize / opts.inSampleSize
                if (dither && jpeg && turned === PhotoTurn.NONE && stripPx > WHOLE_PX && !read.inPasses()) {
                    val regions = runCatching { read.parts() }.getOrNull()
                    try {
                        regions?.let { PictureColors.inStrips(it, bounds.outWidth, bounds.outHeight, opts.inSampleSize, target, exact) }?.let { return it }
                    } finally {
                        regions?.recycle()
                    }
                }
                // Non-strip decode: when the caller sets an area cap ([PictureBox.maxPixels]), bound the decoded
                // intermediate itself by [largestRead] (12 MiB on 1 GB panels, 18 MiB on 2 GB; holding intermediate
                // plus scaled result briefly during createBitmap matches how other sharp pictures decode, #4153).
                if (box.maxPixels > 0) {
                    val rawBpp = if (read.full || !jpeg) 4 else 2
                    opts.inSampleSize = fittedSampleOf(bounds.outWidth, bounds.outHeight, target, rawBpp)
                }
                val maxFromSample = longest / opts.inSampleSize
                if (maxFromSample <= usualLong) return null
                val effectiveTarget = min(target, maxFromSample)
                val px = bounds.outWidth.toLong() * bounds.outHeight / opts.inSampleSize / opts.inSampleSize
                // Android shrinks a PNG or a WebP by skipping pixels ([smoothly]): its last half is averaged. Not where that would read more
                // than [largestRead], such as a 4K one on a small panel: a ragged edge is better than no memory left. Nor is one dithered there.
                val skips = opts.inSampleSize > 1 && !jpeg
                val deep = dither && px * (if (skips) 4 else 1) * 4 <= largestRead
                if (deep) opts.inPreferredConfig = Bitmap.Config.ARGB_8888
                val halved = skips && px * 4 * (if (read.full || deep) 4 else 2) <= largestRead
                if (halved) opts.inSampleSize /= 2
                val large = decode(opts) ?: return null
                val stored = if (halved) half(large) else large
                val scale = min(1f, effectiveTarget.toFloat() / max(stored.width, stored.height))
                if (deep && turned === PhotoTurn.NONE) PictureColors.scaled(stored, scale, exact)?.let { return it }
                // Its own copy back means there was no memory for the one asked for.
                turned.apply(stored, scale, exact).takeUnless { it === stored && (turned !== PhotoTurn.NONE || scale < 1f) }
                    ?.let {
                        // An opaque PNG may still have an alpha channel. Check its final pixels on the picture thread.
                        if (read.still && it.hasAlpha() && bounds.outMimeType == "image/png") PictureColors.lookThrough(it)
                        if (deep) PictureColors.lighter(it) else it
                    }
                    ?: run { stored.recycle(); null }
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    /** What [decode] gives of the image [bounds] measured, at the size [box] needs or else downsampled, [turn]ed if it's a JPEG, and its size kept. */
    private fun decodeTurned(
        bounds: BitmapFactory.Options, turn: () -> PhotoTurn, read: Read, maxDim: Int, naturalSizeOut: IntArray?, box: PictureBox?, decode: (BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        val turned = if (bounds.outMimeType == "image/jpeg") turn() else PhotoTurn.NONE
        val small = box?.takeIf { it.small && bounds.outWidth > 0 && bounds.outHeight > 0 }
        val opts = options(bounds, read.deep, maxDim, box?.maxPixels ?: 0) ?: return null
        val part = small?.let { if (turned.quarter) it.part(bounds.outHeight, bounds.outWidth) else it.part(bounds.outWidth, bounds.outHeight) }
        if (part != null) opts.inSampleSize = part
        val png = read.still && bounds.outMimeType == "image/png" && maxDim == VitroCardContext.MAX_IMAGE_DIM && small == null && read.staticPng()
        val target = if (png) PlanPng.size(box, bounds.outWidth, bounds.outHeight) else null
        var deferred = false
        val filtered = target?.let {
            synchronized(largeLock) {
                try {
                    PlanPng.read(bounds.outWidth, bounds.outHeight, it, { deferred = true }, decode)
                } catch (_: OutOfMemoryError) {
                    deferred = true
                    null
                } catch (_: RuntimeException) {
                    null
                }
            }
        }
        val fitting = filtered ?: box?.takeIf { !it.small }?.let { decodeFitting(bounds, turned, read, it, maxDim, decode) }
        val stored = if (fitting == null) smoothly(bounds, opts, if (part != null) 1 else maxDim, decode) else null
        val upright = stored?.let { turned.apply(it) }
        val few = bounds.outWidth.toLong() * bounds.outHeight <= FEW_PX
        if (fitting == null && read.still && !few && upright != null && upright.hasAlpha() && bounds.outMimeType == "image/png") {
            PictureColors.lookThrough(upright)
        }
        val shown = fitting ?: if (few) upright else read.finish(upright)
        val swapped = if (fitting != null) turned.quarter else turned.swappedSides(stored, upright)
        val (width, height) = if (swapped) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        if (naturalSizeOut != null && naturalSizeOut.size >= 2) {
            naturalSizeOut[0] = width
            naturalSizeOut[1] = height
        }
        return shown?.also {
            val plan = deferred || filtered != null || (png && target == null && it.config == Bitmap.Config.ARGB_8888)
            VitroImageCache.recordNaturalSize(it, width, height, plan, deferred, jpeg = read.still && bounds.outMimeType == "image/jpeg")
        }
    }

    /** [decodeBytes] of the image in [file], read from the file, never whole into memory. */
    private fun decodeFile(
        file: File,
        fullColor: Boolean,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
        still: Boolean = true,
        card: CardRead? = null,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val head by lazy(LazyThreadSafetyMode.NONE) {
            ByteArray(minOf(file.length(), PhotoTurn.HEAD_BYTES.toLong()).toInt()).also { h -> file.inputStream().use { DataInputStream(it).readFully(h) } }
        }
        fun turn(): PhotoTurn = PhotoTurn.of(head)
        @Suppress("DEPRECATION") // the other one is API 31
        val parts = { BitmapRegionDecoder.newInstance(file.path, true) }
        val full = card?.header(bounds, bounds.outMimeType == "image/jpeg" && turn().quarter) ?: fullColor
        val read = Read(full || box?.small == true, still, parts, { PlanPng.still(head) }) { PictureColors.inPasses(head) }
        return decodeTurned(bounds, ::turn, read, maxDim, naturalSizeOut, box) { BitmapFactory.decodeFile(file.path, it) }
    }

    /**
     * An image response's body ([expected] its declared length, or -1) decoded as [decodeBytes] does: held in memory up
     * to [max] bytes, else written to a file in [cacheDir]'s [SPOOL_DIR] up to [spoolMax] and decoded from it, one at a
     * time and only with [SPOOL_RESERVE_BYTES] left free after it, the file deleted after. Null when it's past
     * [spoolMax], the disk hasn't the room, it can't be read or it isn't an image. Throws [SpoolBusy], never waiting,
     * when another picture is spooling.
     */
    fun decode(
        input: InputStream,
        expected: Long,
        cacheDir: File,
        max: Int = MAX_IMAGE_BYTES,
        spoolMax: Long = MAX_SPOOLED_IMAGE_BYTES,
        fullColor: Boolean,
        reserve: Long = SPOOL_RESERVE_BYTES,
        maxDim: Int = VitroCardContext.MAX_IMAGE_DIM,
        naturalSizeOut: IntArray? = null,
        box: PictureBox? = null,
        still: Boolean = true,
        card: CardRead? = null,
        // Last, for the caller's trailing lambda: what to do with a body the bitmap decoder can't read (an SVG, #1804).
        svg: ((bytes: ByteArray, length: Int, total: Long) -> Bitmap?)? = null,
    ): Bitmap? {
        // Past every cap before a byte is read: the SVG check still hears its size, so a picture served as an SVG that
        // big goes to HA's frontend instead of being left empty (CodeRabbit on #1811).
        if (expected > spoolMax) {
            svg?.invoke(ByteArray(0), 0, expected)
            return null
        }
        if (expected in 1..max.toLong()) {
            val bytes = runCatching { VitroIslandServer.readCapped(input, max, expected = expected) }.getOrNull() ?: return null
            return decodeBytes(bytes, fullColor, maxDim = maxDim, naturalSizeOut = naturalSizeOut, box = box, still = still, card = card) ?: svg?.invoke(bytes, bytes.size, bytes.size.toLong())
        }
        val buf = ByteArray(64 shl 10)
        // What came before the spool, grown to [max] at most (#1805): a body that ends within it is decoded from memory,
        // and one that goes past it holds no more than that while it waits for the permit, and nothing after.
        var head = ByteArray(0)
        var len = 0
        // The read that went past [max], still in [buf]: the file's, after [head].
        var pending = 0
        if (expected <= max) {
            head = ByteArray(64 shl 10)
            while (true) {
                val n = input.read(buf)
                if (n < 0) return decodeBytes(head, fullColor, len, maxDim = maxDim, naturalSizeOut = naturalSizeOut, box = box, still = still, card = card) ?: svg?.invoke(head, len, len.toLong())
                if (len + n > max) {
                    pending = n
                    break
                }
                if (len + n > head.size) head = head.copyOf(minOf(maxOf(head.size * 2, len + n), max))
                System.arraycopy(buf, 0, head, len, n)
                len += n
            }
        }
        val dir = File(cacheDir, SPOOL_DIR)
        // The permit before the file, never waited for on a loader thread: the load asks again once it's free.
        if (!spooling.tryAcquire()) throw SpoolBusy()
        try {
            if (swept.compareAndSet(false, true)) dir.listFiles()?.forEach { it.delete() }
            dir.mkdirs()
            // The room it may take: its declared length, else the cap, and the reserve on top.
            val room = (if (expected > 0) expected else spoolMax) + reserve
            if (dir.usableSpace < room) return null
            val file = File.createTempFile("image", ".tmp", dir)
            try {
                var written = (len + pending).toLong()
                file.outputStream().buffered().use { out ->
                    out.write(head, 0, len)
                    out.write(buf, 0, pending)
                    // Freed while the rest downloads: only the file holds it now.
                    head = ByteArray(0)
                    while (true) {
                        // Checked before each read, the first too: the read that crossed [max] can be past [spoolMax]
                        // already. Past it, the SVG check hears its start and its size, and nothing is decoded.
                        if (written > spoolMax) {
                            out.flush()
                            svg?.let { f ->
                                val start = ByteArray(4096)
                                f(start, file.inputStream().use { it.read(start) }.coerceAtLeast(0), written)
                            }
                            return null
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        written += n
                        out.write(buf, 0, n)
                    }
                }
                // Not a bitmap: an SVG this big is one Vitro doesn't draw, and [svg] says so from its start alone.
                return decodeFile(file, fullColor, maxDim = maxDim, naturalSizeOut = naturalSizeOut, box = box, still = still, card = card) ?: svg?.let { f ->
                    val start = ByteArray(4096)
                    val n = file.inputStream().use { it.read(start) }.coerceAtLeast(0)
                    f(start, n, written)
                }
            } finally {
                file.delete()
            }
        } finally {
            releaseSpool()
        }
    }

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

    /**
     * [raw] resolved against HA's page at [base] (its origin, `http(s)://host:port`) as the browser resolves an `img`'s
     * `src`, after [browserUrl] (#1826, where these landed on an HA path and 404ed):
     * - a scheme-relative `//host/…` (and `/\host`, `///host`) is that host's, on the page's scheme;
     * - an http(s) URL with one slash or none after its scheme (`https:/host`, `https:host`) is that host's, unless the
     *   scheme is the page's own, where it's a path on HA (WHATWG's "special relative or authority" state);
     * - a path is HA's.
     * Null for what the browser loads no picture from here: an empty `src`, or a scheme other than http(s) (a `data:`
     * one is the caller's, read before this).
     */
    fun resolve(raw: String, base: String): String? {
        val url = browserUrl(raw)
        if (url.isEmpty()) return null
        val root = base.trimEnd('/')
        val baseScheme = SCHEME.find(root)?.groupValues?.get(1)?.lowercase() ?: "http"
        val scheme = SCHEME.find(url)?.groupValues?.get(1)?.lowercase()
        return when {
            scheme == null -> when {
                url.startsWith("//") -> "$baseScheme://" + url.trimStart('/')
                url.startsWith("/") -> root + url
                else -> "$root/$url"
            }
            scheme == "http" || scheme == "https" -> {
                val rest = url.substring(scheme.length + 1)
                when {
                    scheme == baseScheme && !rest.startsWith("//") -> if (rest.startsWith("/")) root + rest else "$root/$rest"
                    else -> "$scheme://" + rest.trimStart('/')
                }
            }
            else -> null
        }
    }
}
