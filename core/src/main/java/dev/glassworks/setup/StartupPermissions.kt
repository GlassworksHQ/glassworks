/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import android.app.Activity
import android.content.SharedPreferences
import android.content.pm.PackageManager
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.permissionsToAsk
import dev.glassworks.platform.PermissionAnswer
import dev.glassworks.platform.Platform

/**
 * Android's runtime permissions for the panel's activity: what the panes that are on need and the app declares (#461), at
 * start and when a pane turns on later, each once, and notifications on Android 13+ (#1930). Never on a screen without touch:
 * nobody could answer there. In the middle of a first setup nobody would know what the microphone is for, so after one a
 * card on the dashboard says it first ([DashboardNotes]); a panel that was set up before is asked right away. Main thread.
 */
class StartupPermissions(
    private val activity: Activity,
    private val requestCode: Int,
    private val touch: () -> Boolean,
    private val panes: () -> List<PaneDefinition>,
    /** What the app wants whatever panes are on: notifications, and what its shards use. */
    private val own: () -> List<String>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val asks = PermissionAsks(SetupPrefs(activity), startedAt = now())

    @Suppress("DEPRECATION") // getPackageInfo(String, PackageInfoFlags) is API 33; this one runs everywhere
    private val declared by lazy { activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet() }

    /** Answered in this activity's life: not asked again until the next start. Android kills the app on a revoke. */
    private val answered = HashSet<String>()
    private val allowed = HashSet<String>()

    /** Android's question is open, or none may come anymore ([hold]). No second one until it's answered (an empty answer when Android cancelled it). */
    var asking = false
        private set

    /** What Android knew a no to already as the open question came (null: this activity has none open), and whether the card led to it. */
    private var noBefore: Set<String>? = null
    private var explained = false

    /** A first setup begins: what it needs is explained once it's over. */
    fun explain() { asks.explains = true }

    /** The app is about to start again, which only an activity in front may do: no question on the way. */
    fun hold() { asking = true }

    private fun granted(permission: String): Boolean {
        if (permission in allowed) return true
        // Fine location already satisfies coarse: panels that had FINE granted before won't get a new prompt for COARSE.
        val ok = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ||
            (permission == COARSE && activity.checkSelfPermission(FINE) == PackageManager.PERMISSION_GRANTED)
        if (ok) { allowed += permission; asks.forget(listOf(permission)) }
        return ok
    }

    private fun missing(): List<String> {
        val panes = panes()
        if (!asks.locationLooked) lookAtLocation(panes)
        return (panes.permissionsToAsk(touch = touch(), declared = declared, app = own(), granted = ::granted) - answered - asks.refused - asks.waiting).paired(panes)
    }

    /**
     * Approximate location only goes along with precise, for whom that is about: alone it helps none of them, so without precise
     * in this list (somebody said no, or not now) it isn't asked for either.
     */
    private fun List<String>.paired(panes: List<PaneDefinition> = panes()): List<String> =
        if (FINE in this || COARSE !in this || FINE !in declared || granted(FINE) || FINE !in panes.flatMap { it.permissions } + own()) this else this - COARSE

    /**
     * An earlier version asked Android 12 and newer for precise location alone, and many said no without a question: what was
     * written down for that is no answer. Taken back once per install, and not after a person's no: Android says a reason would
     * help after the first, and shows nothing anymore after the second. (Some do ask about precise alone, as Google's Android 14
     * and 15 do, so the version doesn't tell.) Nor where somebody said no, or not now, to something else of the pane that wants
     * it: location alone wouldn't help it.
     */
    private fun lookAtLocation(panes: List<PaneDefinition>) {
        asks.locationLooked = true
        val said = asks.refused + asks.again + asks.waiting
        if (!Platform.preciseLocationNeedsApproximate || FINE !in said || COARSE in said) return
        if (granted(FINE) || granted(COARSE) || activity.shouldShowRequestPermissionRationale(FINE)) return
        if (panes.any { FINE in it.permissions && (it.permissions - FINE).none(said::contains) }) asks.forget(listOf(FINE))
    }

    /**
     * What was said about [pane]'s permissions is over, but for what something else still wants them for. Only as its switch is
     * set ([switched]), not for every pane that's off: as the app starts its shards don't run yet, and the no to the camera of
     * one of them would go with the Camera pane that was never on.
     */
    private fun forget(pane: PaneDefinition, all: List<PaneDefinition>, mine: List<String>) {
        val needed = all.filter { it !== pane && it.switch?.on ?: true }.flatMap { it.permissions } + mine
        asks.forget(pane.permissions - needed.toSet())
    }

    /** What the card asks about now. */
    fun toExplain(): List<String> {
        if (asking) return emptyList()
        val open = missing()
        if (!asks.explains) return open.filter(asks.again::contains).paired()
        if (open.isEmpty()) asks.explains = false // all answered: from now on as on any panel
        return open
    }

    /** Asks for what needs no word first. */
    fun askPlain() {
        if (asking || asks.explains) return
        (missing() - asks.again).paired().takeIf { it.isNotEmpty() }?.let { ask(it, explained = false) }
    }

    /** Continue on the card. */
    fun ask(permissions: List<String>) = ask(permissions, explained = true)

    private fun ask(permissions: List<String>, explained: Boolean) {
        asking = true
        this.explained = explained
        // Also where approximate location is allowed already.
        val toAsk = if (Platform.preciseLocationNeedsApproximate && FINE in permissions && COARSE !in permissions && COARSE in declared) permissions + COARSE else permissions
        noBefore = toAsk.filter(activity::shouldShowRequestPermissionRationale).toSet()
        activity.requestPermissions(toAsk.toTypedArray(), requestCode)
    }

    /** "Not now" on the card: not again in this run. */
    fun later(permissions: List<String>) {
        answered += permissions
        asks.later(permissions, now())
    }

    /**
     * Android's answer. A denial is somebody's no, a question that was closed, or none that was shown ([PermissionAnswer]). A no
     * lasts. The other two look alike, and once they say nothing. The second time they're a no, as putting it off twice on the
     * card is: else a closed question would come at every start, and one that Android no longer shows would be asked for at each.
     *
     * The activity may have been made again with the question up (another language): what's allowed then is, and a denial, of
     * which nothing is known, isn't written down.
     */
    fun result(permissions: Array<out String>, results: IntArray) {
        asking = false
        val before = noBefore
        noBefore = null
        val said = permissions.zip(results.toList())
        answered += said.map { it.first }
        val grantedNow = said.filter { it.second == PackageManager.PERMISSION_GRANTED }.map { it.first }
        if (grantedNow.isNotEmpty()) {
            allowed += grantedNow
            asks.forget(grantedNow)
        }
        if (before == null) return
        val denied = said.filter { it.second != PackageManager.PERMISSION_GRANTED }.map { it.first }
        val (closed, no) = denied.partition {
            PermissionAnswer.of(it in before, activity.shouldShowRequestPermissionRationale(it), shown = true) == PermissionAnswer.CLOSED && it !in asks.closedBefore
        }
        asks.closed(closed)
        asks.refuse(no)
        if (explained) asks.later(closed, now())
    }

    // ---- a pane turned off and on, also within one tick

    /** Which switches have been set in each file: the first time one is written with what it was anyway says nothing. */
    private val written = HashSet<Pair<SharedPreferences, String>>()
    private val files = ArrayList<SharedPreferences>()
    private val switched = SharedPreferences.OnSharedPreferenceChangeListener { file, key ->
        val all = panes()
        for (p in all) {
            val s = p.switch?.takeIf { it.file === file && it.key == key } ?: continue
            if (!written.add(file to s.key) || s.on != s.default) forget(p, all, own())
        }
    }

    fun watch() {
        for (s in panes().mapNotNull { it.switch }) {
            if (s.file.contains(s.key)) written += s.file to s.key
            if (files.none { it === s.file }) { files += s.file; s.file.registerOnSharedPreferenceChangeListener(switched) }
        }
    }

    fun unwatch() {
        files.forEach { it.unregisterOnSharedPreferenceChangeListener(switched) }
        files.clear()
    }

    private companion object {
        const val FINE = Manifest.permission.ACCESS_FINE_LOCATION
        const val COARSE = Manifest.permission.ACCESS_COARSE_LOCATION
    }
}
