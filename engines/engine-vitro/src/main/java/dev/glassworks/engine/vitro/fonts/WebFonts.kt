/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.platform.Platform
import dev.glassworks.platform.SubsetFont
import dev.glassworks.platform.subsetTypeface
import dev.glassworks.web.HaPageData
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * The web fonts a dashboard's page would load, for the families its text asks for.
 *
 * Home Assistant puts each Lovelace resource of `type: css` in the page's `<head>` as a stylesheet (`loadCSS`), so
 * its `@font-face` rules (and those of the sheets it `@import`s, such as Google Fonts' CSS) declare fonts for the
 * whole page. Vitro reads the same sheets and fetches a face the first time a family it declares is drawn, as a
 * browser does with `font-display: swap`: the text draws in the next family of its list meanwhile, and every
 * listener hears once the font has arrived, to draw again.
 *
 * Cheap on a small panel:
 * - **No font is fetched until it's drawn.** The stylesheets are read the first time text asks for a family (a sheet
 *   may declare even "Roboto"), and a face only when a weight and style of it is drawn. A dashboard with no `type: css`
 *   resource makes no request.
 * - One loader reads stylesheets and fonts and writes the cache. Conditional requests run separately. On a
 *   restart draws from disk: the sheets as they were last read, and every face read before, are loaded before the
 *   first view asks. The sheets are read again once per run, in the background, in case they changed.
 * - Caps: [MAX_SHEETS] stylesheets of [MAX_CSS_BYTES], [MAX_FACES] font files of [MAX_FONT_BYTES] per server, and
 *   [MAX_DISK_BYTES] on disk. A font past a cap draws in its fallback, as a font that failed to load does.
 * - A parsed `Typeface` per face, weight and style, made once.
 *
 * Formats: TrueType and OpenType load as they are, WOFF 1.0 unwraps to sfnt ([Sfnt]). WOFF2 isn't decoded; a face
 * with a WOFF or TTF source next to it uses that. Google Fonts serves TrueType to a plain `Mozilla/5.0` user agent,
 * so a Google Fonts stylesheet never gets to WOFF2.
 *
 * Main thread, except the work it hands to [executor] and [checkExecutor].
 */
object WebFonts {
    sealed class Lookup {
        class Ready(val typeface: Typeface) : Lookup()

        /** The family is (or may be) a web font that hasn't arrived: draw the next family, a redraw follows. */
        object Loading : Lookup()

        /** No web font by that name: the browser would skip it too. */
        object Absent : Lookup()
    }

    /** Reads a URL, at most [maxBytes]; null on any failure or past the cap. Tests swap it for fixtures. */
    fun interface Fetcher {
        fun fetch(url: String, maxBytes: Int, validators: Map<String, String>): Fetched?
    }

    /** What a [Fetcher] read: the bytes and the URL they came from in the end (after redirects). */
    class Fetched(
        val bytes: ByteArray,
        val url: String,
        val validators: Map<String, String> = emptyMap(),
        val notModified: Boolean = false,
    )

    const val MAX_SHEETS = 8
    const val MAX_CSS_BYTES = 512 * 1024
    const val MAX_FACES = 12
    const val MAX_FONT_BYTES = 4 * 1024 * 1024
    const val MAX_DISK_BYTES = 24L * 1024 * 1024

    /** A plain browser user agent: Google Fonts answers it with TrueType, not WOFF2. Nothing about the panel. */
    private const val USER_AGENT = "Mozilla/5.0"
    private const val TAG = "Glassworks.Vitro"

    var fetcher: Fetcher = Fetcher(::httpFetch)
    var executor: Executor = worker("vitro-fonts")
    internal var checkExecutor: Executor = worker("vitro-font-checks")
    private fun worker(name: String) = Executors.newSingleThreadExecutor { r ->
        Thread(r, name).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    var postToMain: (Runnable) -> Unit = { mainHandler.post(it) }

    /**
     * Font work started and not yet back on the main thread. A testability hook: the parity harness waits for zero
     * before it draws (#793), as it does for images.
     */
    val pending = AtomicInteger()

    private enum class Sheets { NONE, PRELOADING, CACHED, LOADING, FRESH }

    private sealed class Face {
        object Loading : Face()
        object Failed : Face()
        class Ready(val file: File, val base: Typeface, val axes: Sfnt.Axes, val cachedSource: String? = null) : Face()
    }

    // Source lists can differ yet resolve to the same file. One check owns that file until
    // adoption, including while the loader has a new version queued for publication.
    private class Check(val file: File) {
        var retryAt = 0L
        var backoff = 30_000L
    }
    // The single writer checks identity just before eviction. Only the main thread changes the map.
    private val checks: MutableMap<File, Check> = java.util.concurrent.ConcurrentHashMap()

    private var cssUrls: List<String> = emptyList()
    private var cacheDir: File? = null
    private var generation = 0
    /** Incremented whenever configured stylesheets or loaded faces change, for layout-time strut caches (#4773). */
    internal var changeGen = 0
        private set

    /** [generation], readable from the loader thread: a job of an older one fetches and pins nothing more. */
    @Volatile private var liveGeneration = 0
    private val stylesheets = FontSheets(
        liveGeneration = { liveGeneration }, hash = ::hash, fetch = ::fetch,
        publish = { file, bytes, gen -> publish(file, bytes, gen) },
    )
    private var sheets = Sheets.NONE
    private var sheetsText: String? = null
    private var faces: Map<String, List<FontFace>> = emptyMap()
    private val loads = HashMap<String, Face>()
    /** Faces requested on their own or needed as the single-file fallback for a split family. */
    private val primaryFaces = HashSet<String>()
    private data class Request(val family: String, val weight: Int, val italic: Boolean, val generic: String, val size: Float)
    private val waiting = HashMap<String, MutableSet<Request>>()
    private class Subsets(val sources: Map<String, FontFace>, val rules: List<Pair<String, FontFace>>) {
        // Null until every file is ready, Loading while the worker builds the family.
        var result: Lookup? = null
        var rejected = false
    }
    private val subsets = HashMap<Request, Subsets>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private var notifyQueued = false

    /** Called (main thread) after a font arrives or the stylesheets change what a drawn family resolves to. */
    /**
     * Whether any stylesheet is configured: without one, [lookup] is Absent for every family and starts nothing, so
     * a font list's face doesn't depend on the loader ([VitroFonts.typeface] keeps it per list).
     */
    val hasSheets: Boolean get() = cssUrls.isNotEmpty()

    fun addListener(l: () -> Unit) {
        listeners += l
    }

    fun removeListener(l: () -> Unit) {
        listeners -= l
    }

    /**
     * The stylesheets of [resources] (`type: css`, resolved against [haBase] as HA's frontend does) and where to keep
     * fonts on disk. A different list forgets every font of the previous one.
     */
    fun configure(haBase: String, resources: List<LovelaceResource>, cacheDir: File?) {
        val urls = sheetUrls(haBase, resources)
        val dir = cacheDir?.let { File(it, HaPageData.FONTS_CACHE) } // the factory reset clears it
        if (urls == cssUrls && dir == this.cacheDir) return
        reset()
        cssUrls = urls
        this.cacheDir = dir
        if (urls.isEmpty() || dir == null) return
        sheets = Sheets.PRELOADING
        val gen = generation
        submit({
            FontDiskBudget.trim(dir)
            val text = stylesheets.readSheets(urls, dir, network = false, gen = gen)
            val parsed = text?.let { stylesheets.parseAll(it) }.orEmpty()
            // Every face read before has its file here: load them now, so the first view finds them ready.
            val ready = HashMap<String, Face>()
            for (face in parsed.values.flatten()) {
                val key = faceKey(face) ?: continue
                if (key in ready || ready.size >= MAX_FACES) continue
                // Only the face's first source counts here: a later one on disk is a guess until the earlier ones fail,
                // which loadFace finds out, in order.
                val url = face.supportedUrls.first()
                val file = fontFile(dir, url)
                val tf = if (file.isFile) loadTypeface(file, url) else null
                if (tf != null) {
                    pin(file, gen)
                    ready[key] = tf
                }
            }
            ({
                if (gen == generation && sheets == Sheets.PRELOADING) {
                    if (text != null) {
                        sheetsText = text
                        faces = parsed
                        loads.putAll(ready)
                        changeGen++
                    }
                    sheets = if (text != null) Sheets.CACHED else Sheets.NONE
                    // Families drawn in their fallback while this ran: start them now, or read the sheets for them.
                    val asked = takeWaiting()
                    val unknown = asked.filterKeys { it !in faces }
                    unknown.forEach { (family, wanted) -> waiting.getOrPut(family) { HashSet() } += wanted }
                    if (unknown.isNotEmpty()) startSheets()
                    resume(asked - unknown.keys)
                }
            })
        }, onError = {
            // The preload is only a head start: carry on as if the disk had nothing.
            if (gen == generation && sheets == Sheets.PRELOADING) {
                sheets = Sheets.NONE
                if (waiting.isNotEmpty()) startSheets()
            }
        })
    }

    /**
     * Whether the loader is set up for [haBase]'s [resources] now: a view whose dashboard it isn't (another view, a
     * different server) mustn't redraw for its fonts, or the redraw would set it up for itself and away from the view
     * on screen.
     */
    fun isConfiguredFor(haBase: String, resources: List<LovelaceResource>): Boolean = sheetUrls(haBase, resources) == cssUrls

    private fun sheetUrls(haBase: String, resources: List<LovelaceResource>): List<String> {
        val base = haBase.trimEnd('/') + "/"
        return resources.filter { it.type == "css" }.mapNotNull { CssFontFaces.resolve(base, it.url) }.distinct()
    }

    /** Forgets everything (a different server, or a test). */
    fun reset() {
        generation++
        changeGen++
        cssUrls = emptyList()
        cacheDir = null
        sheets = Sheets.NONE
        sheetsText = null
        faces = emptyMap()
        loads.clear()
        checks.clear()
        primaryFaces.clear()
        FontVariants.clear()
        subsets.clear()
        waiting.clear()
        // Under the pins' lock: a job of the old generation checks it there before it pins anything.
        synchronized(pinned) {
            liveGeneration = generation
            pinned.clear()
        }
        // A notice still queued for the old fonts runs anyway; a new one mustn't wait for it.
        notifyQueued = false
    }

    /**
     * [family] (any case, unquoted) at CSS [weight] and style, if a stylesheet declares it. The first ask of a family
     * no sheet read so far declares starts reading the sheets (a sheet may declare even "Roboto" or "Inter", which then
     * wins over the built-in one, as a page's `@font-face` wins over an installed font).
     */
    fun lookup(family: String, weight: Int, italic: Boolean, generic: String = "sans-serif", sizeSp: Float = 14f): Lookup {
        if (cssUrls.isEmpty()) return Lookup.Absent
        val key = family.lowercase()
        // The same CSS size can come back a fraction off after a round trip through device pixels.
        // Use whole optical sizes like bundled Inter, for single files and subset cache keys alike.
        val optical = if (sizeSp.isFinite() && sizeSp > 0f) sizeSp.roundToInt().coerceAtLeast(1).toFloat() else 0f
        val request = Request(key, weight, italic, generic, optical)
        val existing = if (subsets.isEmpty()) null else subsets[request.copy(size = 0f)] ?: subsets[request]
        existing?.let { group ->
            // The same retry-on-use rule as a single face. Shared files coalesce in checkCached.
            if (group.result is Lookup.Ready) {
                for (id in group.sources.keys) (loads[id] as? Face.Ready)?.let(::checkCached)
            }
            if (group.rejected || group.result !== Lookup.Absent) return group.result ?: Lookup.Loading
        }
        val declared = faces[key]?.filter { it.source != null }.orEmpty()
        if (declared.isEmpty()) {
            return when (sheets) {
                Sheets.FRESH -> Lookup.Absent
                Sheets.PRELOADING, Sheets.LOADING -> {
                    waiting.getOrPut(key) { HashSet() } += request
                    Lookup.Loading
                }
                Sheets.NONE, Sheets.CACHED -> {
                    waiting.getOrPut(key) { HashSet() } += request
                    startSheets()
                    Lookup.Loading
                }
            }
        }
        // Drawn from sheets read off disk: read them again once this run, in case they changed.
        if (sheets == Sheets.CACHED) startSheets()
        val face = match(candidates(declared, Platform.hasTypefaceBuilder), weight, italic) ?: return Lookup.Absent
        if (Platform.hasFontBuilder && declared.any { it.unicodeRanges.isNotEmpty() } && existing == null) {
            splitFace(request, face, declared)?.let { return it }
        }
        val id = faceKey(face) ?: return Lookup.Absent
        if (id !in loads && loads.size >= MAX_FACES) return Lookup.Absent
        primaryFaces += id
        return when (val state = loads[id]) {
            null -> {
                startFace(id, face.supportedUrls)
                Lookup.Loading
            }
            Face.Loading -> Lookup.Loading
            Face.Failed -> Lookup.Absent
            is Face.Ready -> {
                checkCached(state)
                Lookup.Ready(FontVariants.variant(state.base, state.file, id, face, state.axes, weight, italic, optical))
            }
        }
    }

    /**
     * CSS searches matching `@font-face` rules last first. Reserve the entire set or use the ordinary face.
     * Below Android 10 (API 29), `Platform.hasFontBuilder` is false and the ordinary single-face path loads with
     * `unicode-range` ignored.
     */
    private fun splitFace(request: Request, selected: FontFace, declared: List<FontFace>): Lookup? {
        val sources = linkedMapOf<String, FontFace>()
        val rules = ArrayList<Pair<String, FontFace>>()
        for (face in declared.asReversed()) {
            if (face.italic != selected.italic || face.weightMin != selected.weightMin ||
                face.weightMax != selected.weightMax) continue
            val id = faceKey(face) ?: continue
            rules += id to face
            if (id !in sources) sources[id] = face
            if (sources.size > MAX_FACES || rules.size > MAX_FACES * 2) return null
        }
        if (rules.isEmpty() || (rules.size == 1 && rules[0].second.unicodeRanges.isEmpty())) return null
        if (loads.size + sources.keys.count { it !in loads } > MAX_FACES) return null
        val primary = faceKey(selected) ?: return null
        primaryFaces += primary
        val group = Subsets(sources, rules)
        subsets[request] = group
        // The ordinary face gets disk space first if a later subset exceeds the byte budget.
        if (primary !in loads) startFace(primary, selected.supportedUrls)
        for ((id, face) in sources) if (id !in loads) startFace(id, face.supportedUrls)
        assemble(request, group)
        return if (group.result === Lookup.Absent) null else Lookup.Loading
    }

    /** Bind and draw only read the finished typeface. Android selects glyphs in its normal text layout. */
    private fun assemble(request: Request, group: Subsets) {
        // Wait for all reservations to settle so a late download can't leave a file pinned after failure.
        if (group.result != null || group.sources.keys.any { loads[it] === Face.Loading }) return
        val files = group.rules.map { (id, face) ->
            val state = loads[id] as? Face.Ready ?: return abandon(group)
            checkCached(state)
            SubsetFont(face, state.file, state.axes)
        }
        // Coalesce even simultaneous sizes once we know the files have no optical-size axis.
        val key = if (files.any { it.axes.opticalSize }) request else request.copy(size = 0f)
        if (key != request) {
            subsets.remove(request)
            if (key in subsets) return
            subsets[key] = group
        }
        group.result = Lookup.Loading
        fun finish(typeface: Typeface?) {
            if (subsets[key] !== group) return
            if (typeface == null) { group.rejected = true; abandon(group) } else group.result = Lookup.Ready(typeface)
            notifyChanged()
        }
        submit({
            val typeface = subsetTypeface(files, request.weight, request.italic, request.generic, request.size)
            ({ finish(typeface) })
        }, onError = { finish(null) })
    }

    private fun abandon(group: Subsets) {
        group.result = Lookup.Absent
        releaseFaces(group.sources.keys.filter { id ->
            id !in primaryFaces && subsets.values.none { it.result !== Lookup.Absent && id in it.sources }
        })
    }

    private fun releaseFaces(keys: Collection<String>) {
        for (key in keys) (loads.remove(key) as? Face.Ready)?.let { unpin(it.file, generation) }
        // A failed composite can drop the last user of a file just like a stylesheet change.
        checks.keys.retainAll(loads.values.filterIsInstance<Face.Ready>().map { it.file }.toSet())
    }

    fun candidates(faces: List<FontFace>, canVary: Boolean) = FontVariants.candidates(faces, canVary)

    fun match(faces: List<FontFace>, weight: Int, italic: Boolean) = FontVariants.match(faces, weight, italic)

    /** A face's identity in [loads]: its drawable sources, in order (null when it has none). */
    private fun faceKey(face: FontFace): String? = face.supportedUrls.takeIf { it.isNotEmpty() }?.joinToString("\n")

    private fun startSheets() {
        if (sheets == Sheets.LOADING || sheets == Sheets.FRESH || sheets == Sheets.PRELOADING) return
        sheets = Sheets.LOADING
        val gen = generation
        val urls = cssUrls
        val dir = cacheDir
        submit({
            val text = stylesheets.readSheets(urls, dir, network = true, gen = gen)
            val parsed = text?.let { stylesheets.parseAll(it) }
            ({
                if (gen == generation) {
                    sheets = Sheets.FRESH
                    val asked = takeWaiting()
                    if (text != null && text != sheetsText) {
                        val changed = sheetsText != null
                        subsets.keys.removeAll { faces[it.family] != parsed?.get(it.family) }
                        sheetsText = text
                        faces = parsed.orEmpty()
                        if (changed) {
                            // Different sheets: faces may now point elsewhere. Drawn text picks them up on the redraw.
                            val keep = faces.values.flatten().mapNotNull(::faceKey).toSet()
                            primaryFaces.retainAll(keep)
                            releaseFaces(loads.keys - keep)
                            FontVariants.clear()
                            notifyChanged()
                        }
                    }
                    resume(asked)
                }
            })
        }, onError = {
            if (gen == generation && sheets == Sheets.LOADING) {
                sheets = Sheets.FRESH
                waiting.clear()
            }
        })
    }

    private fun takeWaiting(): Map<String, Set<Request>> = HashMap(waiting).also { waiting.clear() }

    /**
     * Families drawn in their fallback while the sheets were read: now declared, their faces start loading straight
     * away (one redraw when they arrive, not one for the sheets and another for the font), or draw now from disk.
     */
    private fun resume(asked: Map<String, Set<Request>>) {
        var ready = false
        for ((family, wanted) in asked) {
            if (family !in faces) continue
            for (request in wanted) {
                if (lookup(family, request.weight, request.italic, request.generic, request.size) is Lookup.Ready) ready = true
            }
        }
        if (ready) notifyChanged()
    }

    private fun startFace(key: String, urls: List<String>) {
        loads[key] = Face.Loading
        val gen = generation
        val dir = cacheDir
        fun settle(result: Face) {
            // A sheet that changed meanwhile may have dropped this face: it stays dropped.
            if (gen != generation) return
            if (loads[key] !== Face.Loading) {
                if (result is Face.Ready) unpin(result.file, gen)
                return
            }
            loads[key] = result
            for ((request, group) in subsets.toList()) if (key in group.sources) assemble(request, group)
            // One redraw for the fonts asked together: the last of them to arrive calls it.
            if (loads.values.none { it === Face.Loading } && subsets.values.none { it.result === Lookup.Loading }) {
                notifyChanged()
            }
        }
        submit({
            val ready = loadFace(urls, dir, gen)
            ({ settle(ready ?: Face.Failed) })
        }, onError = { settle(Face.Failed) })
    }

    /**
     * The font files this server's faces use, added on the loader's thread as soon as one is loaded or written (a
     * face whose result hasn't reached the main thread yet included): never evicted to make room for another.
     */
    // Two source lists can select the same file before either result reaches the main thread.
    private val pinned = HashMap<File, Int>()

    /** Pins [file] for the job of generation [gen], unless the loader was reset since it started. */
    private fun pin(file: File, gen: Int) = synchronized(pinned) {
        if (gen == liveGeneration) pinned[file] = (pinned[file] ?: 0) + 1
    }

    private fun unpin(file: File, gen: Int) {
        synchronized(pinned) {
            if (gen != liveGeneration) return
            val count = pinned[file] ?: return
            if (count == 1) pinned.remove(file) else pinned[file] = count - 1
        }
    }

    /**
     * The first of [urls] that loads, as the browser tries a face's sources in order: from disk, else fetched, made
     * sfnt and kept. A source that fails to download or isn't a font Vitro can draw (WOFF2 behind a URL with no hint)
     * moves on to the next.
     */
    private fun loadFace(urls: List<String>, dir: File?, gen: Int): Face.Ready? {
        for (url in urls) {
            // A different server since this job started: nothing more to do for the old one.
            if (gen != liveGeneration) return null
            val file = dir?.let { fontFile(it, url) } ?: File.createTempFile("vitro-font", ".font").apply { deleteOnExit() }
            if (dir != null && file.isFile) {
                file.setLastModified(System.currentTimeMillis())
                pin(file, gen)
                loadTypeface(file, url)?.let { return it }
                unpin(file, gen)
            }
            val response = fetch(url, MAX_FONT_BYTES) ?: continue
            val sfnt = Sfnt.toSfnt(response.bytes, MAX_FONT_BYTES)
            if (sfnt == null) {
                Log.w(TAG, "Web font source isn't TrueType, OpenType or WOFF: trying the next")
                continue
            }
            val saved = try {
                if (dir != null) publish(file, sfnt, gen, font = true) else file.writeBytes(sfnt).let { true }
            } catch (e: Exception) {
                Log.w(TAG, "Web font not saved: ${e.javaClass.simpleName}")
                false
            }
            if (!saved) continue
            loadTypeface(file)?.let {
                if (dir != null) saveValidators(file, response, sfnt, gen)
                return it
            }
            unpin(file, gen)
        }
        return null
    }

    /** Only retry on use. A detached dashboard has no timer or network retry loop. */
    private fun checkCached(face: Face.Ready) {
        val url = face.cachedSource ?: return
        val check = checks.getOrPut(face.file) { Check(face.file) }
        if (check.retryAt == Long.MAX_VALUE || android.os.SystemClock.elapsedRealtime() < check.retryAt) return
        check.retryAt = Long.MAX_VALUE // In flight or finished. Only a transient failure re-arms it.
        val gen = generation
        fun retry() {
            if (gen != generation) return
            check.retryAt = android.os.SystemClock.elapsedRealtime() + check.backoff
            check.backoff = (check.backoff * 2).coerceAtMost(300_000L)
        }
        // A slow conditional request must never occupy the worker needed for a missing face.
        submit({
            val snapshot = if (gen == liveGeneration) FontValidators.read(face.file) else null
            val response = snapshot?.let { fetcher.fetch(url, MAX_FONT_BYTES, it.headers) }
            ({
                if (snapshot != null && checks[face.file] === check) {
                    if (response == null) retry()
                    else if (!response.notModified) replaceCached(check, response, gen, snapshot)
                }
            })
        }, onError = ::retry, worker = checkExecutor)
    }

    /** Validation, eviction and publication stay on the single loader alongside cold writes. */
    private fun replaceCached(check: Check, response: Fetched, gen: Int, snapshot: FontValidators.Snapshot) {
        submit({
            val replacement = refresh(check, response, gen, snapshot)
            ({
                if (gen == generation && replacement != null && checks[check.file] === check) {
                    for (entry in loads.entries) {
                        val previous = entry.value as? Face.Ready ?: continue
                        if (previous.file != check.file) continue
                        CssLineBoxSpan.forgetWebFace(previous.base)
                        entry.setValue(replacement)
                    }
                    // Different source lists can resolve to this same file. A queued build of an old
                    // group also loses ownership, so its completion cannot restore the old typeface.
                    subsets.entries.removeAll { (_, group) ->
                        group.sources.keys.any { (loads[it] as? Face.Ready)?.file == check.file }
                    }
                    FontVariants.clear()
                    notifyChanged()
                }
            })
        }, onError = {})
    }

    private fun refresh(check: Check, response: Fetched, gen: Int, snapshot: FontValidators.Snapshot): Face.Ready? {
        if (gen != liveGeneration) return null
        val sfnt = Sfnt.toSfnt(response.bytes, MAX_FONT_BYTES) ?: return null
        // Check the new bytes with Android before replacing a file the current view still uses.
        var typeface: Face.Ready? = null
        val file = check.file
        val saved = publish(file, sfnt, gen, font = true, owner = check) { tmp ->
            typeface = loadTypeface(tmp, target = file)
            // The single writer serializes this comparison with refills and the rename.
            typeface != null && gen == liveGeneration && snapshot.matches(file)
        }
        if (!saved) return null
        saveValidators(file, response, sfnt, gen, check)
        return checkNotNull(typeface)
    }

    private fun saveValidators(file: File, response: Fetched, sfnt: ByteArray, gen: Int, owner: Check? = null) {
        val bytes = FontValidators.encode(response.validators, sfnt) ?: return
        runCatching { publish(FontValidators.metadata(file), bytes, gen, owner = owner) }
    }

    /**
     * Writes [bytes] to [file] in the cache folder only if the folder stays under [MAX_DISK_BYTES]: the files used
     * longest ago go first, never a [pinned] one. False when it can't fit: the font then draws in its fallback, like
     * one past any other cap. A refresh borrows its owner's existing pin and never takes a new one.
     */
    private fun publish(
        file: File, bytes: ByteArray, gen: Int, font: Boolean = false, owner: Check? = null,
        validate: ((File) -> Boolean)? = null,
    ): Boolean {
        val dir = file.parentFile ?: return false
        dir.mkdirs()
        val tmp = File(file.path + ".part")
        tmp.writeBytes(bytes)
        if (validate?.invoke(tmp) == false) {
            tmp.delete()
            return false
        }
        val keep = synchronized(pinned) {
            if (gen == liveGeneration && (owner == null || checks[owner.file] === owner)) pinned.keys.toSet() else null
        }
        if (keep == null || !FontDiskBudget.makeRoom(dir, file, bytes.size, keep)) {
            tmp.delete()
            return false
        }
        // A crash between the two writes must never pair new bytes with the old validator.
        if (font) {
            val previous = FontValidators.metadata(file)
            if (previous.exists() && !previous.delete()) {
                tmp.delete()
                return false
            }
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            return false
        }
        if (font && owner == null) pin(file, gen)
        return true
    }

    /**
     * [file] as a Typeface, or null (and the file deleted) when it isn't one. Android 10 answers a file it can't load
     * with [Typeface.DEFAULT] instead of throwing: that's a failure too, so the next source gets its turn.
     */
    private fun loadTypeface(file: File, cachedSource: String? = null, target: File = file): Face.Ready? {
        val tf = try {
            Typeface.createFromFile(file)
        } catch (_: Exception) {
            null
        }
        if (tf == null || tf === Typeface.DEFAULT) {
            file.delete()
            return null
        }
        // Its lines laid out as GeckoView lays them out with its own metrics (CssLineBoxSpan.registerWebFace).
        val metrics = runCatching { Sfnt.metrics(file.readBytes()) }.getOrNull()
        metrics?.let { m ->
            CssLineBoxSpan.registerWebFace(m.unitsPerEm, m.hheaAscent, m.hheaDescent, m.typoAscent, m.typoDescent, m.typoLineGap, m.useTypo, tf)
        }
        return Face.Ready(target, tf, metrics?.axes ?: Sfnt.Axes(), cachedSource)
    }

    fun decodeDataUri(uri: String, maxBytes: Int) = FontRequests.decodeDataUri(uri, maxBytes)

    private fun fetch(url: String, maxBytes: Int): Fetched? {
        if (url.startsWith("data:", ignoreCase = true)) return decodeDataUri(url, maxBytes)?.let { Fetched(it, url) }
        val t0 = System.nanoTime()
        return fetcher.fetch(url, maxBytes, emptyMap()).also {
            // No part of the URL: a query or a path can hold something private.
            note("fetch: ${it?.bytes?.size ?: "failed"} in ${(System.nanoTime() - t0) / 1_000_000} ms")
        }
    }

    /** The last few things the loader did, with no address in them: what [describe] shows when a test times out. */
    private val trace = ArrayDeque<String>()

    private fun note(what: String) = synchronized(trace) {
        trace.addLast("${System.nanoTime() / 1_000_000 % 100_000} ${Thread.currentThread().name}: $what")
        while (trace.size > 40) trace.removeFirst()
    }

    /** The loader's state, for a test that waited too long: sheets, each face, what's waiting, and the last steps. */
    fun describe(): String =
        "sheets=$sheets faces=${faces.keys} loads=${loads.values.map { it.javaClass.simpleName }} waiting=${waiting.keys} " +
            "pending=${pending.get()} notifyQueued=$notifyQueued executor=${executor.javaClass.name} trace=" + synchronized(trace) { trace.joinToString(" | ") }

    private fun notifyChanged() {
        changeGen++
        note("notify (queued already: $notifyQueued)")
        if (notifyQueued) return
        notifyQueued = true
        // Counted until the listeners have run: the redraw it starts (images included) is part of the font's work.
        pending.incrementAndGet()
        postToMain(Runnable {
            try {
                notifyQueued = false
                listeners.toList().forEach { it() }
            } finally {
                pending.decrementAndGet()
            }
        })
    }

    /**
     * Runs [work] on [worker] and its result on the main thread. If [work] throws, [onError] runs there instead, so
     * the loader never stays in a state that waits for an answer that won't come.
     */
    private fun submit(work: () -> (() -> Unit), onError: () -> Unit, worker: Executor = executor) {
        pending.incrementAndGet()
        val queuedAt = System.nanoTime()
        note("job queued on ${worker.javaClass.name}")
        try {
            worker.execute {
                val startedAt = System.nanoTime()
                note("job started after ${(startedAt - queuedAt) / 1_000_000} ms in the queue")
                val done = try {
                    work()
                } catch (t: Throwable) {
                    Log.w(TAG, "Web font work failed: ${t.javaClass.simpleName}")
                    note("job threw ${t.javaClass.simpleName}")
                    onError
                }
                note("job ran ${(System.nanoTime() - startedAt) / 1_000_000} ms, result posted")
                postToMain(Runnable {
                    try {
                        done()
                    } finally {
                        pending.decrementAndGet()
                    }
                })
            }
        } catch (t: Throwable) {
            pending.decrementAndGet()
            onError()
        }
    }

    private fun fontFile(dir: File, url: String) = File(dir, hash(url) + ".font")

    private fun hash(url: String): String =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    /**
     * A plain GET, as the browser's `<link>` and `@font-face` requests are: no Home Assistant token (HA serves
     * `/local/` and `/hacsfiles/` without one, and a third-party host must never see it), and no cookies.
     */
    private fun httpFetch(url: String, maxBytes: Int, validators: Map<String, String>): Fetched? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            // A validator belongs to one URL. Never forward it through a redirect.
            instanceFollowRedirects = validators.isEmpty()
            validators.forEach { (name, value) -> setRequestProperty(name, value) }
            setRequestProperty("User-Agent", USER_AGENT)
        }
        // The timeouts bound each wait; this bounds the whole request, so a slow trickle can't hold the one loader
        // thread for minutes. Checked between reads, and enforced while one blocks (connecting, the headers, a body
        // read): at the deadline the connection is closed under it, and the request fails.
        val deadline = System.nanoTime() + REQUEST_DEADLINE_MS * 1_000_000L
        val cutOff = DEADLINES.schedule({ runCatching { conn.disconnect() } }, REQUEST_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            val status = conn.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && validators.isNotEmpty()) {
                Fetched(ByteArray(0), url, notModified = true)
            } else if (status != HttpURLConnection.HTTP_OK) null
            else if (conn.contentLength > maxBytes) null
            else conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes || System.nanoTime() > deadline) return null
                }
                // conn.url is where the redirects ended.
                val finalUrl = conn.url.toString()
                val next = if (url == finalUrl) FontValidators.headers(conn) else emptyMap()
                Fetched(out.toByteArray(), finalUrl, next)
            }
        } finally {
            cutOff.cancel(false)
            conn.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    /** The longest a stylesheet or font request may take in all. */
    private const val REQUEST_DEADLINE_MS = 30_000L

    /** Closes a request still running at its deadline ([httpFetch]). */
    private val DEADLINES = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vitro-font-deadline").apply { isDaemon = true }
    }
}
