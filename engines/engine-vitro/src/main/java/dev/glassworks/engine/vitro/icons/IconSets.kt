/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.icons

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * The icons of other sets (`phu:playstation-5`, #3350), read out of the set's own files ([IconSetText]) once a card asks for
 * one. Until it's there an icon draws nothing, as in Home Assistant while it loads.
 *
 * Every name has one [Path] for good: empty at first, and filled in when the icon comes, so whoever holds it draws it then
 * and only has to be drawn again ([await]). A home whose cards name no such icon does nothing here.
 *
 * What was read before ([IconSetStore]) comes at once. The files are read in the background, one run at a time, and only
 * while a native dashboard shows that is built and hasn't been touched for [QUIET_MS]: a touch ends the run, which starts
 * again later. On the main thread but for [path], which any may ask.
 */
internal object IconSets {
    /** A page whose cards ask, and what its Home Assistant's files are read with. */
    interface Host {
        val base: String
        val folder: File
        fun resources(): List<String>
        /** Whether nobody uses the panel, nor does it build a view. Any thread. */
        fun quiet(): Boolean
        /** [then] once the connection to Home Assistant is back, or [atMost] ms went by with it. */
        fun onceBack(atMost: Long, then: () -> Unit)
    }

    private val paths = ConcurrentHashMap<String, Path>()

    /** A name's views to draw again when its icon comes; a view that's gone is no longer in it. */
    private val waiting = HashMap<String, MutableSet<View>>()

    /** The names to read yet, those a run looked for in vain, and all of [paths]' read ones, the last asked for last. */
    private val wanted = LinkedHashSet<String>()
    private val missing = HashSet<String>()
    private val icons = LinkedHashMap<String, SetIcon>()
    private var scripts = emptyMap<String, String>()

    private var hosts = emptyList<WeakReference<Host>>()
    private var base = ""
    private var loaded = false
    private var checked = false
    internal var running = false
        private set
    private var quietSince = 0L

    /** This search's runs that a touch or a limit ended, and that something didn't answer in. */
    private var stops = 0
    private var unanswered = 0

    /** The scripts this search has read, and those it couldn't. */
    private val seen = HashSet<String>()
    private val unread = HashSet<String>()

    /** The dashboard's resources when [missing] were looked for, and when that was last compared. */
    private var lookedIn = emptyList<String>()
    private var compared = 0L
    private var newNames = 0
    private var newNamesSince = 0L

    private val main = Handler(Looper.getMainLooper())
    private val lookAgain = Runnable { look() }
    private val none = Path()

    /** The glyph of [key], a name in lower case with a foreign prefix, in MDI's 24 by 24. The same one each time. */
    fun path(key: String): Path = paths[key] ?: first(key)

    private fun first(key: String): Path {
        if (key.length > MAX_NAME || key.startsWith(":") || key.endsWith(":") || key.indexOf(':') != key.lastIndexOf(':')) return none
        synchronized(paths) {
            paths[key]?.let { return it }
            // A template that makes up names all the time doesn't fill the memory, nor does it keep reading.
            val now = SystemClock.elapsedRealtime()
            if (now - newNamesSince > DAY_MS) { newNames = 0; newNamesSince = now }
            if (paths.size >= MAX_NAMES || ++newNames > MAX_NEW_A_DAY) return none
            val path = Path()
            paths[key] = path
            main.post { ask(key) }
            return path
        }
    }

    /** Draws [view] again when the icon [name] it shows comes, if that's one still to come. */
    fun await(view: View, name: String) {
        if (':' !in name) return
        val key = MdiIcons.keyOf(name)
        if (paths[key]?.isEmpty != true) return
        waiting.getOrPut(key) { Collections.newSetFromMap(WeakHashMap()) }.add(view)
        if (key in missing) otherResources()
    }

    /** What was looked for in vain is looked for again once the dashboard has other resources. */
    private fun otherResources() {
        val now = SystemClock.uptimeMillis()
        if (now - compared < QUIET_MS) return
        compared = now
        if (host()?.resources().let { it == null || it == lookedIn }) return
        wanted += missing
        missing.clear()
        again(QUIET_MS)
    }

    /** [host]'s dashboards ask from now on, before any other's. */
    fun follow(host: Host) {
        hosts = listOf(WeakReference(host)) + hosts.filter { it.get() != null && it.get() !== host }
        if (host.base != base) {
            base = host.base
            for (all in listOf(paths, waiting, icons)) all.clear()
            for (all in listOf(wanted, missing)) all.clear()
            scripts = emptyMap()
            loaded = false
        }
        checked = false
        fromTheStart()
        wanted += missing
        missing.clear()
        again(QUIET_MS)
    }

    /** Every script is looked into again. */
    private fun fromTheStart() {
        stops = 0
        unanswered = 0
        seen.clear()
        unread.clear()
    }

    /** The page is gone. */
    fun leave(host: Host) { hosts = hosts.filter { it.get() != null && it.get() !== host } }

    private fun host(): Host? = hosts.firstNotNullOfOrNull { it.get() }?.takeIf { it.base == base }

    private fun ask(key: String) {
        icons.remove(key)?.let { icons[key] = it } ?: run { if (wanted.add(key)) fromTheStart() }
        if (!loaded) return load()
        again(QUIET_MS)
    }

    /** What was kept, once the first name is asked for. */
    private fun load() {
        val host = host() ?: return
        if (running) return
        running = true
        val from = host.base
        val store = IconSetStore(host.folder)
        inBackground {
            val kept = store.load(from)
            val drawn = kept.icons.mapNotNull { (name, icon) -> place(icon)?.let { name to it } }.toMap()
            main.post {
                running = false
                if (from == base) {
                    loaded = true
                    scripts = kept.scripts
                    // The last used is first there, and last here.
                    for ((name, icon) in kept.icons.entries.reversed()) if (name !in icons) icons[name] = icon
                    for (name in wanted.toList()) drawn[name]?.let { arrived(name, icons.getValue(name), it) }
                }
                again(QUIET_MS)
            }
        }
    }

    private fun again(delay: Long) {
        main.removeCallbacks(lookAgain)
        if (running || paths.isEmpty() || wanted.isEmpty() && checked) return
        main.postDelayed(lookAgain, delay)
    }

    /** Starts a run when the panel is quiet, and has been. */
    private fun look() {
        val host = host() ?: return
        if (!loaded) return load()
        val now = SystemClock.uptimeMillis()
        if (!host.quiet()) quietSince = 0L else if (quietSince == 0L) quietSince = now
        if (quietSince == 0L || now - quietSince < QUIET_MS) return again(QUIET_MS)
        run(host)
    }

    private fun run(host: Host) {
        running = true
        val from = base
        val known = scripts
        val asked = wanted.toSet()
        val used = paths.keys.filterTo(HashSet()) { it in icons }
        val seen = seen.toSet()
        val unread = unread.toSet()
        val store = IconSetStore(host.folder)
        val resources = host.resources()
        val files = IconSetFiles(from, resources, host::quiet)
        inBackground {
            val run = IconSetRun(files, known, asked, used, seen, unread)
            val stopped = try { run.read(); null } catch (e: IconSetFiles.Stopped) { e }
            val drawn = run.icons.mapNotNull { (name, icon) -> place(icon)?.let { name to it } }.toMap()
            main.post {
                running = false
                lookedIn = resources
                if (from == base) finished(host, store, run, drawn, stopped?.why)
            }
        }
    }

    private fun finished(host: Host, store: IconSetStore, run: IconSetRun, drawn: Map<String, Path>, stopped: IconSetFiles.Why?) {
        for ((name, path) in drawn) arrived(name, run.icons.getValue(name), path)
        val from = base
        val all = scripts + run.scripts
        if (all != scripts || drawn.isNotEmpty()) {
            scripts = all
            val kept = IconSetStore.Kept(icons.entries.reversed().associate { it.key to it.value }, scripts)
            inBackground { store.save(from, kept) }
        }
        Log.i(TAG, "Icon sets: ${drawn.size} icons read" + (stopped?.let { ", stopped: $it" } ?: ""))
        quietSince = 0L
        // A name asked for meanwhile may be in any of them.
        if (run.asked.containsAll(wanted)) {
            seen += run.nowSeen
            unread += run.nowUnread
        }
        when {
            stopped == IconSetFiles.Why.UNANSWERED -> host.onceBack(longer(UNANSWERED_MS, unanswered++)) { main.post { again(QUIET_MS) } }
            stopped != null -> again(longer(LATER_MS, stops++))
            // What's still missing may be in the one that didn't answer.
            run.nowUnread.isNotEmpty() && wanted.any { it in run.asked } -> again(longer(UNANSWERED_MS, unanswered++))
            else -> done(run.asked)
        }
    }

    /** [ms], twice as long for each of the [times] before. */
    private fun longer(ms: Long, times: Int): Long = minOf(ms shl minOf(times, MOST_DOUBLED), LONGEST_MS)

    /** All there is was looked through: what wasn't found stays empty. */
    private fun done(asked: Set<String>) {
        checked = true
        fromTheStart()
        missing += wanted.filter { it in asked }
        wanted -= missing
        again(QUIET_MS)
    }

    /** [path] is the icon of [name]: into the one everybody holds, and the views that show it draw again. */
    private fun arrived(name: String, icon: SetIcon, path: Path) {
        icons.remove(name)
        icons[name] = icon
        wanted -= name
        val held = paths[name] ?: return
        held.set(path)
        MdiIcons.changed(held)
        waiting.remove(name)?.forEach(View::invalidate)
    }

    /** [icon] as MDI's are drawn: its box fitted into 24 by 24, as `preserveAspectRatio="xMidYMid meet"` does. Null when it isn't a shape. */
    internal fun place(icon: SetIcon): Path? {
        val path = runCatching { MdiIcons.parseSvgPath(icon.path, Path.FillType.WINDING) }.getOrNull() ?: return null
        val scale = SIDE / maxOf(icon.width, icon.height)
        path.transform(Matrix().apply {
            setTranslate(-icon.x - icon.width / 2f, -icon.y - icon.height / 2f)
            postScale(scale, scale)
            postTranslate(SIDE / 2f, SIDE / 2f)
        })
        val bounds = RectF().also { path.computeBounds(it, true) }
        return path.takeIf { !it.isEmpty && listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all { side -> side in -FAR..FAR } }
    }

    private fun inBackground(work: () -> Unit) {
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCatching(work).onFailure {
                Log.w(TAG, "Icon sets: a run failed", it)
                main.post { running = false; done(wanted.toSet()) }
            }
        }, "vitro-icon-sets").apply { isDaemon = true }.start()
    }

    /** Tests: as in a new process. */
    internal fun resetForTests() {
        main.removeCallbacksAndMessages(null)
        hosts = emptyList()
        base = ""
        for (all in listOf(paths, waiting, icons)) all.clear()
        wanted.clear()
        missing.clear()
        scripts = emptyMap()
        loaded = false; checked = false; running = false
        quietSince = 0L; newNames = 0; fromTheStart(); compared = 0L
        lookedIn = emptyList()
    }

    private const val TAG = "Glassworks.Vitro"
    private const val SIDE = 24f
    private const val FAR = 1_000f
    private const val MAX_NAME = 120
    internal const val MAX_NAMES = 1_000
    internal const val MAX_NEW_A_DAY = 500
    private const val DAY_MS = 24 * 60 * 60_000L

    /**
     * How long the panel has been left alone when a run starts; the wait after one a touch ended, or that didn't get through,
     * and after one something didn't answer in. Both double each time, up to [LONGEST_MS].
     */
    internal const val QUIET_MS = 10_000L
    private const val LATER_MS = 60_000L
    private const val UNANSWERED_MS = 10 * 60_000L
    private const val LONGEST_MS = 6 * 60 * 60_000L
    private const val MOST_DOUBLED = 6
}
