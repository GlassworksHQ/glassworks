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

    /** What Android knew a no to already as the open question came, and whether the card led to it. */
    private var noBefore = emptySet<String>()
    private var explained = false

    /** A first setup begins: what it needs is explained once it's over. */
    fun explain() { asks.explains = true }

    /** The app is about to start again, which only an activity in front may do: no question on the way. */
    fun hold() { asking = true }

    private fun granted(permission: String): Boolean {
        if (permission in allowed) return true
        // Fine location already satisfies coarse: panels that had FINE granted before won't get a new prompt for COARSE.
        val ok = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ||
            (permission == Manifest.permission.ACCESS_COARSE_LOCATION &&
                activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        if (ok) { allowed += permission; asks.granted(listOf(permission)) }
        return ok
    }

    private fun missing(): List<String> {
        return panes().permissionsToAsk(touch = touch(), declared = declared, app = own(), granted = ::granted) - answered - asks.refused - asks.waiting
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
        if (!asks.explains) return open.filter(asks.again::contains)
        if (open.isEmpty()) asks.explains = false // all answered: from now on as on any panel
        return open
    }

    /** Asks for what needs no word first. */
    fun askPlain() {
        if (asking || asks.explains) return
        (missing() - asks.again).takeIf { it.isNotEmpty() }?.let { ask(it, explained = false) }
    }

    /** Continue on the card. */
    fun ask(permissions: List<String>) = ask(permissions, explained = true)

    private fun ask(permissions: List<String>, explained: Boolean) {
        asking = true
        this.explained = explained
        // Android 12+ ignores a request for FINE location without COARSE beside it (e.g. if COARSE is already granted).
        val toAsk = if (Manifest.permission.ACCESS_FINE_LOCATION in permissions &&
            Manifest.permission.ACCESS_COARSE_LOCATION !in permissions &&
            Manifest.permission.ACCESS_COARSE_LOCATION in declared
        ) permissions + Manifest.permission.ACCESS_COARSE_LOCATION else permissions
        noBefore = toAsk.filter(activity::shouldShowRequestPermissionRationale).toSet()
        activity.requestPermissions(toAsk.toTypedArray(), requestCode)
    }

    /** "Not now" on the card: not again in this run. */
    fun later(permissions: List<String>) {
        answered += permissions
        asks.later(permissions, now())
    }

    /**
     * Android's answer. A newer Android's question also closes with Back or a tap beside it, and that comes back as a denial
     * too (GrantPermissionsActivity's CANCELED, in Android 12 and 14), with nothing recorded: only a real no makes Android say
     * that a reason would help, after the first one. The second it takes for good and says so no more; where it still does, the
     * question was closed ([dev.glassworks.platform.PlatformApi.secondNoIsForGood]). On Android 6 to 9 Back is a no to Android as well.
     */
    fun result(permissions: Array<out String>, results: IntArray) {
        asking = false
        val said = permissions.zip(results.toList())
        answered += said.map { it.first }
        val grantedNow = said.filter { it.second == PackageManager.PERMISSION_GRANTED }.map { it.first }
        if (grantedNow.isNotEmpty()) {
            allowed += grantedNow
            asks.granted(grantedNow)
        }
        val denied = said.filter { it.second != PackageManager.PERMISSION_GRANTED }.map { it.first }
        val (no, closed) = denied.partition {
            val reasonHelps = activity.shouldShowRequestPermissionRationale(it)
            when {
                it in noBefore -> !reasonHelps || !Platform.secondNoIsForGood
                reasonHelps -> true
                else -> it in asks.askedBefore
            }
        }
        asks.markAsked(denied)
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
}
