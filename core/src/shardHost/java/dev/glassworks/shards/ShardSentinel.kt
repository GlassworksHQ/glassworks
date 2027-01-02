/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import android.os.Handler
import android.util.Log
import dev.glassworks.VitroSentinel
import dev.glassworks.platform.PlatformApi

/**
 * The way back from a shard that keeps the panel from starting (docs/design/shards/README.md, "Crashes"). A shard runs
 * in the panel's process, so it can crash it; this keeps one from crashing every start. It counts as Vitro's sentinel
 * does ([VitroSentinel]): a start is marked as begun, and a start that ends badly within [VitroSentinel.WINDOW_MS] is
 * a strike.
 *
 * - **A Java or Kotlin crash in a shard's code**: [onCrash] finds the shard whose class loader the crashing stack runs
 *   in, before the app dies, and the next start turns only that shard off.
 * - **A native crash in a shard's library**: on Android 12 and later, the next start reads the crash's tombstone, and
 *   when it names one shard's folder (`/shards/<id>/`), or a library of a shard compiled into the app ([libraries]),
 *   turns only that shard off.
 * - **A crash no shard can be named for** or an unexplained exit before the first page draws counts toward
 *   both limits. [VitroSentinel.STRIKES] such failures pause every shard that was on. An unexplained exit after
 *   drawing can be a force-stop on older Android, so it counts only toward the [TOTAL_STRIKES] overall limit.
 * - **Setup and sign-in** count as a drawn page because shards run behind them. Our own restarts skip a start
 *   without erasing earlier strikes. A crash traced to a shard still counts, except during a test hold.
 *   Staying up through the window, a reboot, an update or a system stop clears both counts.
 *
 * Every decision is written with `commit()`, so a crash a moment later still finds it. Never throws.
 */
class ShardSentinel(
    private val prefs: SharedPreferences,
    /** Turns shard id off: it stays installed, and the owner can turn it on again. */
    private val turnOff: (String) -> Unit,
    private val clock: () -> Long,
    private val wallClock: () -> Long,
    /** This boot, where Android tells one boot from the next ([VitroSentinel.bootId]); null where it can't. */
    private val boot: () -> String?,
    private val pid: () -> Int,
    /** How the process with that pid ended, where Android keeps it. */
    private val exitOf: (Int) -> PlatformApi.ProcessExit?,
    /** The tombstone of that pid's native crash, where Android keeps one (Android 12). */
    private val tombstoneOf: (Int) -> ByteArray?,
    /** When the app was last installed or updated, ms since the epoch. */
    private val updatedAt: () -> Long,
    /**
     * The native libraries of shards compiled into the app (the Google Play build's built-ins, #2483), by file name, to
     * the shard each is: they're in the app's own library folder, not a shard's.
     */
    private val libraries: Map<String, String> = emptyMap(),
) {
    private val lock = Any()
    @Volatile private var startedAt = 0L
    @Volatile private var owners: (String) -> String? = { null }
    private val loaders = java.util.concurrent.ConcurrentHashMap<ClassLoader, String>()
    private val packages = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var crashed = false

    /**
     * Why the shards were paused, as a code the Shards pages word in the panel's language (step 4): [PAUSE_CRASH],
     * [PAUSE_NATIVE], [PAUSE_ANR] or [PAUSE_START]. Null unless the last start's crashes turned every one off.
     */
    val paused: String? get() = prefs.getString(PAUSED, null)

    /**
     * Why the sentinel turned shard [id] off, as a pause code, or null when it didn't: kept until the shard is turned
     * on again ([forget]) or removed, so its row can say why it's off.
     */
    fun offBecause(id: String): String? = prefs.getString(offKey(id), null)

    /** Shard [id] was turned on again, or removed: its reason goes, and with the last one, the pause notice. */
    fun forget(id: String) {
        val e = prefs.edit().remove(offKey(id))
        val others = prefs.all.keys.any { it.startsWith(OFF) && it != offKey(id) }
        if (!others) e.remove(PAUSED).remove(PAUSED_AT)
        e.commit()
    }

    /**
     * Older versions counted even the app's own restarts. Give just the shards they paused for an unexplained
     * end one more try. Runs before filtering for enabled shards, even when the last pause left none on.
     * Retry only switches we couldn't save. A shard already restored may have been paused again since then.
     */
    internal fun recoverOnce(available: Set<String>, enable: (String) -> Boolean) {
        if (prefs.getBoolean(RECOVERED, false)) return
        val pending = prefs.getStringSet(RECOVERY_PENDING, null) ?: available
        val unexplained = available.filter { offBecause(it) == PAUSE_START }
        val (restored, failed) = unexplained.filter { it in pending }.partition(enable)
        val e = prefs.edit()
        for (id in restored) e.remove(offKey(id))
        if (failed.isEmpty()) e.putBoolean(RECOVERED, true).remove(RECOVERY_PENDING)
        else e.putStringSet(RECOVERY_PENDING, failed.toSet())
        if (paused == PAUSE_START && restored.size == unexplained.size) e.remove(PAUSED).remove(PAUSED_AT)
        e.commit()
    }

    /**
     * Judges the last start with shards on, then marks this one as begun with [enabled]. Returns the shards that may
     * start now: [enabled], less any the last start's crash turned off.
     */
    fun start(enabled: Set<String>): Set<String> = runCatching {
        val updated = updatedAt()
        val off = judgeLastStart(updated)
        val now = enabled - off
        startedAt = clock()
        val e = prefs.edit()
            .putInt(START_PID, pid()).putLong(START_AT, startedAt).putLong(START_AT_WALL, wallClock())
            .putLong(START_UPDATED, updated).putStringSet(START_IDS, now)
            .putBoolean(START_STABLE, false).remove(START_DRAWN).remove(START_EXEMPT).remove(CRASHED)
        boot()?.let { e.putString(START_BOOT, it) } ?: e.remove(START_BOOT)
        // The notice stays while a shard it paused is still off: turning one back on doesn't clear the others' reason.
        if (now.isNotEmpty() && prefs.all.keys.none { it.startsWith(OFF) }) e.remove(PAUSED).remove(PAUSED_AT)
        if (!e.commit()) Log.w(TAG, "This start's marker couldn't be saved: a crash outside Java won't count")
        now
    }.getOrElse {
        Log.w(TAG, "the shard sentinel failed: $it")
        enabled
    }

    /** The shards the last start's end turned off. */
    private fun judgeLastStart(updated: Long): Set<String> {
        val lastIds = prefs.getStringSet(START_IDS, null) ?: return emptySet()
        val lastPid = prefs.getInt(START_PID, -1)
        if (lastPid == pid()) return emptySet()
        // A Java crash the handler traced to one shard, whatever else happened since.
        prefs.getString(CRASHED, null)?.let { id ->
            off(setOf(id), PAUSE_CRASH)
            Log.e(TAG, "Shard $id crashed the app: it's off from this start; the others carry on")
            return setOf(id)
        }
        val atWall = prefs.getLong(START_AT_WALL, 0)
        val stable = prefs.getBoolean(START_STABLE, false)
        fun logNotCounted(why: String): Set<String> {
            Log.i(TAG, "The last start with shards ended: $why; not counted")
            discardStart()
            return emptySet()
        }
        if (lastIds.isEmpty()) return logNotCounted("no shard ran")
        val lastBoot = prefs.getString(START_BOOT, null)
        val nowBoot = boot()
        val rebooted = if (lastBoot != null && nowBoot != null) lastBoot != nowBoot else clock() < prefs.getLong(START_AT, 0)
        if (rebooted) return logNotCounted("the panel restarted")
        // At boot the wall clock may still be years behind the install date. Compare the package's own
        // timestamp across starts. Markers without it predate this update.
        if (!prefs.contains(START_UPDATED) || (updated > 0 && updated != prefs.getLong(START_UPDATED, 0))) {
            return logNotCounted("the app was updated")
        }
        val elapsed = clock() - prefs.getLong(START_AT, 0)
        val exitMatch = VitroSentinel.exitLife(exitOf(lastPid), atWall, wallClock(), elapsed)
        val exit = exitMatch?.first
        val kind = exit?.let { VitroSentinel.kindOf(it.reason) }
        if (kind == VitroSentinel.Companion.ExitKind.NATIVE_CRASH) {
            tombstoneOf(lastPid)?.let { shardNamedIn(it, lastIds, libraries) }?.let { id ->
                off(setOf(id), PAUSE_NATIVE)
                Log.e(TAG, "Shard $id's native code crashed the app: it's off from this start; the others carry on")
                return setOf(id)
            }
        }
        if (stable || (exitMatch != null && exitMatch.second >= VitroSentinel.WINDOW_MS)) {
            return logNotCounted("it stayed up through the window")
        }
        val exempt = prefs.getBoolean(START_EXEMPT, false)
        when (kind) {
            VitroSentinel.Companion.ExitKind.LOW_MEMORY -> return logNotCounted("Android closed it to free memory")
            VitroSentinel.Companion.ExitKind.STOPPED -> {
                // Android reports our normal restart as EXIT_SELF. An actual system stop still breaks the loop.
                if (!exempt || exit.reason != ApplicationExitInfo.REASON_EXIT_SELF) return logNotCounted("it was stopped")
            }
            else -> {}
        }
        if (exempt) return emptySet()
        return strike(lastIds, when (kind) {
            VitroSentinel.Companion.ExitKind.NATIVE_CRASH -> PAUSE_NATIVE
            VitroSentinel.Companion.ExitKind.ANR -> PAUSE_ANR
            VitroSentinel.Companion.ExitKind.CRASH -> PAUSE_CRASH
            else -> PAUSE_START
        })
    }

    /** A loop can alternate between crashing before and after the first draw. Neither count erases the other. */
    private fun strike(ids: Set<String>, why: String): Set<String> {
        val drawn = why == PAUSE_START && prefs.getBoolean(START_DRAWN, false)
        val early = prefs.getInt(STRIKES, 0) + if (drawn) 0 else 1
        val afterDraw = prefs.getInt(DRAWN_COUNT, 0) + if (drawn) 1 else 0
        val total = early + afterDraw
        if (early < VitroSentinel.STRIKES && total < TOTAL_STRIKES) {
            prefs.edit().remove(START_IDS).putInt(STRIKES, early).putInt(DRAWN_COUNT, afterDraw).commit()
            Log.w(TAG, "The last start with shards ended badly ($why); $early early, $total in all")
            return emptySet()
        }
        off(ids, why, pauseAll = true)
        Log.e(TAG, "Shards paused after $total failed starts ($why): ${ids.joinToString()} off from this start")
        return ids
    }

    private fun off(ids: Set<String>, why: String, pauseAll: Boolean = false) {
        for (id in ids) runCatching { turnOff(id) }
        val e = clearStart().remove(CRASHED)
        if (pauseAll) e.putString(PAUSED, why).putLong(PAUSED_AT, wallClock())
        for (id in ids) e.putString(offKey(id), why)
        e.commit()
    }

    private fun clearStart() = prefs.edit().putInt(STRIKES, 0).remove(DRAWN_COUNT).remove(START_IDS)

    private fun discardStart() {
        clearStart().commit()
    }

    /**
     * Shard [id]'s code runs in [loader] from now: a crash can be traced to it ([onCrash]). Called as soon as the loader
     * exists, before the shard's own constructor runs, so a crash there is traced too.
     */
    fun track(loader: ClassLoader, id: String) {
        loaders[loader] = id
        owners = owners()
    }

    /**
     * Shard [id] is compiled into the app, its classes under package [prefix] (`dev.glassworks.shard.photos.`): it shares
     * the app's class loader, so a crash is traced to it by its classes' names. Called before its constructor runs.
     */
    fun trackPackage(prefix: String, id: String) {
        packages[prefix] = id
        owners = owners()
    }

    private fun owners(): (String) -> String? {
        val byLoader = ownerByLoaders(HashMap(loaders))
        val byPackage = ownerByPackages(HashMap(packages))
        return { name -> byPackage(name) ?: byLoader(name) }
    }

    /**
     * The app is crashing with [error]. When its stack runs in one shard's code, that shard is recorded for the next
     * start to turn off. Before the app dies, with `commit()`. Returns whether a shard was blamed and that was saved: only then
     * will it be off, and the crash isn't Vitro's. Never throws.
     */
    fun onCrash(error: Throwable): Boolean {
        synchronized(lock) {
            if (crashed) return false
            crashed = true
            return runCatching {
                val id = shardIn(error, owners) ?: return false
                val saved = prefs.edit().putString(CRASHED, id).commit()
                Log.e(TAG, "The app is crashing in shard $id's code: " + if (saved) "it'll be off from the next start" else "that couldn't be saved")
                saved
            }.getOrDefault(false)
        }
    }

    /** This start stayed up through the window: its strikes clear, and only a crash a shard can be named for still counts. */
    fun onStable() {
        synchronized(lock) {
            if (crashed || clock() - startedAt < VitroSentinel.WINDOW_MS) return
            if (!prefs.getBoolean(START_STABLE, false)) {
                prefs.edit().putBoolean(START_STABLE, true).putInt(STRIKES, 0).remove(DRAWN_COUNT).commit()
            }
        }
    }

    /**
     * The activity and screen policy can get here before the service loads the shards. Remember the furthest
     * this process got, then record it as soon as there's a start to mark. No preferences opened just to listen.
     */
    internal class Events {
        private enum class Stage { STARTING, DRAWN, RESTARTING, TEST }
        private var stage = Stage.STARTING
        private var watching: ShardSentinel? = null

        @Synchronized fun watch(sentinel: ShardSentinel) {
            watching = sentinel
            record()
        }

        fun pageDrawn() = advance(Stage.DRAWN)
        fun restarting() {
            advance(Stage.RESTARTING)
            checkStable() // The app may have slept past the window before restarting.
        }

        fun testHold() = advance(Stage.TEST)

        @Synchronized fun checkStable() {
            watching?.onStable()
        }

        @Synchronized private fun advance(next: Stage) {
            if (stage >= next) return
            stage = next
            record()
        }

        private fun record() {
            val s = watching ?: return
            when (stage) {
                Stage.STARTING -> Unit
                Stage.DRAWN -> s.prefs.edit().putBoolean(START_DRAWN, true).commit()
                Stage.RESTARTING -> s.prefs.edit().putBoolean(START_EXEMPT, true).commit()
                Stage.TEST -> s.discardStart() // no marker to judge, even if the hold expires before the next launch
            }
        }
    }

    /** Watches this process: [onCrash] before the handler that was there, and [onStable] once the window has passed. */
    fun install(main: Handler) {
        events.watch(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (onCrash(error)) VitroSentinel.shardCrashed()
            previous?.uncaughtException(thread, error)
        }
        main.postDelayed(::onStable, VitroSentinel.WINDOW_MS)
    }

    /**
     * Just enough of Android's tombstone protobuf (system/core/debuggerd/proto/tombstone.proto, Android 12 and later) to
     * read the crashing thread's backtrace: `Tombstone.tid` (6), the `threads` map (16) of `Thread`s (`id` 1,
     * `current_backtrace` 4), and each `BacktraceFrame`'s `file_name` (6).
     */
    internal object Tombstone {
        /** The library of each frame of the crashing thread's backtrace, topmost first. */
        fun crashingBacktraceFiles(proto: ByteArray): List<String> {
            var tid = -1L
            val threads = ArrayList<ByteArray>()
            fields(proto) { field, value ->
                when {
                    field == 6 && value is Long -> tid = value
                    field == 16 && value is ByteArray -> fields(value) { f, v -> if (f == 2 && v is ByteArray) threads += v }
                }
            }
            val crashing = threads.firstOrNull { t -> var id = -2L; fields(t) { f, v -> if (f == 1 && v is Long) id = v }; id == tid }
                ?: return emptyList()
            val files = ArrayList<String>()
            fields(crashing) { f, v ->
                if (f == 4 && v is ByteArray) fields(v) { ff, vv -> if (ff == 6 && vv is ByteArray) files += String(vv, Charsets.UTF_8) }
            }
            return files
        }

        /** Each field of [message]: a varint as a Long, a length-delimited value as its bytes; fixed ones skipped. */
        private fun fields(message: ByteArray, each: (Int, Any) -> Unit) {
            var i = 0
            fun varint(): Long {
                var v = 0L
                var shift = 0
                while (true) {
                    require(i < message.size && shift < 64)
                    val b = message[i++].toInt() and 0xFF
                    v = v or ((b and 0x7F).toLong() shl shift)
                    if (b < 0x80) return v
                    shift += 7
                }
            }
            while (i < message.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> each(field, varint())
                    1 -> i += 8
                    2 -> {
                        val len = varint().toInt()
                        require(len >= 0 && i + len <= message.size)
                        each(field, message.copyOfRange(i, i + len))
                        i += len
                    }
                    5 -> i += 4
                    else -> throw IllegalArgumentException("not a protobuf wire type")
                }
            }
        }
    }

    companion object {
        internal var events = Events()
        private const val RECOVERED = "recovered.start"
        private const val RECOVERY_PENDING = "recovery.pending"
        private const val TOTAL_STRIKES = 5
        private const val START_EXEMPT = "start.exempt"
        private const val DRAWN_COUNT = "start.drawn_strikes"
        private const val START_DRAWN = "start.drawn"
        private const val START_UPDATED = "start.updated"
        private const val TAG = "Glassworks.Shards"

        /** [paused]: a Java crash no shard could be named for. */
        const val PAUSE_CRASH = "crash"

        /** [paused]: a native crash no shard could be named for. */
        const val PAUSE_NATIVE = "native_crash"

        /** [paused]: the app stopped responding during its start. */
        const val PAUSE_ANR = "anr"

        /** [paused]: the app ended during its start, Android doesn't say how. */
        const val PAUSE_START = "start"
        private const val START_PID = "start.pid"
        private const val START_BOOT = "start.boot"
        private const val START_AT = "start.at"
        private const val START_AT_WALL = "start.at_wall"
        private const val START_IDS = "start.ids"
        private const val START_STABLE = "start.stable"
        private const val CRASHED = "crashed"
        private const val STRIKES = "strikes"
        private const val PAUSED = "paused"
        private const val PAUSED_AT = "paused.at"
        private const val OFF = "off."

        /** Where [offBecause] keeps shard [id]'s reason. */
        private fun offKey(id: String) = "$OFF$id"

        /**
         * The shard whose code [error]'s stack runs in, by [owner] of each frame's class, its causes' too: the topmost
         * frame that names exactly one shard.
         */
        internal fun shardIn(error: Throwable, owner: (String) -> String?): String? =
            generateSequence(error) { it.cause }.take(8)
                .flatMap { it.stackTrace.asSequence() }
                .take(256)
                .firstNotNullOfOrNull { frame -> owner(frame.className) }

        /**
         * Which shard a class belongs to: the one whose class loader defined it. A class the SDK, Kotlin or the
         * platform has comes from the parent, so it's no shard's.
         */
        fun ownerByLoaders(loaders: Map<ClassLoader, String>): (String) -> String? = owner@{ name ->
            if (ShardClasses.visible(name) || name.startsWith("java.") || name.startsWith("android.")) return@owner null
            val defining = loaders.filter { (loader, _) ->
                val defined = try {
                    Class.forName(name, false, loader).classLoader
                } catch (_: ClassNotFoundException) {
                    null
                } catch (_: LinkageError) {
                    null
                }
                defined === loader
            }.values.toSet()
            // Two shards with a class of that name: a frame doesn't say whose copy ran, so it names neither.
            defining.singleOrNull()
        }

        /**
         * The shard of [ids] a native crash's tombstone traces it to: the topmost frame of the crashing thread's backtrace
         * whose library is in a shard's folder (`/shards/<id>/`). Only the crashing thread counts: the tombstone also
         * lists every mapped library and every other thread, and a shard whose library is merely loaded is innocent.
         * Null when no frame of that backtrace is a shard's, or the tombstone isn't one this can read.
         */
        internal fun shardNamedIn(tombstone: ByteArray, ids: Set<String>, libraries: Map<String, String> = emptyMap()): String? = runCatching {
            Tombstone.crashingBacktraceFiles(tombstone).firstNotNullOfOrNull { file ->
                ids.firstOrNull { "/${ShardFiles.ROOT}/$it/" in file }
                    ?: libraries[file.substringAfterLast('/')]?.takeIf { it in ids }
            }
        }.getOrNull()

        /** Which compiled-in shard a class belongs to, by the package [packages] gives each: the longest that matches. */
        fun ownerByPackages(packages: Map<String, String>): (String) -> String? = { name ->
            packages.entries.filter { name.startsWith(it.key) }.maxByOrNull { it.key.length }?.value
        }
    }
}
