/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.content.SharedPreferences
import android.util.Log

/**
 * What this device's cameras have shown over earlier starts of the app (#2097), in a file of its own. A camera that gave
 * a picture once is there, and is never hidden again, whatever happens to it later: Home Assistant forgets a missing
 * entity's name, settings and automations. One that only ever failed is counted, once per start of the app ([missed]);
 * after [STARTS] of those the next start takes it for one that isn't there, until it gives a picture. Another version of
 * the app ([app]) counts anew, in case it opens the camera better.
 */
class CameraMemory(private val file: () -> SharedPreferences, private val app: Int) {
    private val sp by lazy(file)

    fun hasWorked(id: String): Boolean = id in sp.getStringSet(WORKED, null).orEmpty()

    /** On disk when it returns: a restart right after must not find the camera hidden again. Writes once per camera. */
    fun works(id: String) {
        if (hasWorked(id)) return
        val written = sp.edit().putStringSet(WORKED, sp.getStringSet(WORKED, null).orEmpty() + id).remove(MISSED + id).commit()
        if (!written) Log.w("Glassworks.Camera", "couldn't store that camera $id works; the next start's first picture does")
    }

    /** [id] only failed in this start of the app. */
    fun missed(id: String) {
        val edit = sp.edit()
        val sameApp = sp.getInt(APP, -1) == app
        if (!sameApp) sp.all.keys.filter { it.startsWith(MISSED) }.forEach { edit.remove(it) }
        edit.putInt(MISSED + id, (if (sameApp) sp.getInt(MISSED + id, 0) else 0) + 1).putInt(APP, app).apply()
    }

    /**
     * The cameras taken for ones that aren't there. Asks no camera service, so it can't know which camera this start will
     * use: none once any camera here has worked, since it may be that one.
     */
    fun hidden(): Set<String> {
        if (sp.getInt(APP, -1) != app || !sp.getStringSet(WORKED, null).isNullOrEmpty()) return emptySet()
        return sp.all.filter { (key, starts) -> key.startsWith(MISSED) && starts is Int && starts >= STARTS }.keys.map { it.removePrefix(MISSED) }.toSet()
    }

    companion object {
        const val FILE = "camera_seen"
        const val STARTS = 3
        private const val WORKED = "worked"
        /** With the camera's id after it: its starts that only failed, counted by app version [APP]. */
        private const val MISSED = "missed:"
        private const val APP = "app"
    }
}

/**
 * Whether a camera Android lists has nothing behind it, as on panels whose maker left cameras in Android's list that were
 * never fitted (#2069). [sure] once it failed [tries] times over at least [overMs] without one picture, ever: a camera
 * that's only slow after a start isn't taken for one, nor one that worked before and is stuck now ([memory]). One picture
 * settles it for good. The hub's thread writes; [sure] may be read from any.
 */
internal class NeverWorked(private val memory: CameraMemory? = null, private val tries: Int = TRIES, private val overMs: Long = OVER_MS) {
    private var id: String? = null
    private var failures = 0
    private var firstAt = 0L
    /** What this start found, by camera: the hub may go to another one and back. */
    private val worked = HashSet<String>()
    private val counted = HashSet<String>()

    /** Null until the first try says which camera this is: then it is what earlier starts found. */
    @Volatile private var decided: Boolean? = null
    val sure: Boolean get() = decided ?: (memory?.hidden().orEmpty().isNotEmpty())

    /** The hub opens camera [id]: another one than before starts from nothing. */
    fun trying(id: String) {
        if (id == this.id) return
        this.id = id
        failures = 0
        if (memory?.hasWorked(id) == true) worked += id
        decided = id in counted || id in memory?.hidden().orEmpty()
    }

    fun failed(now: Long) {
        val id = id ?: return
        if (id in worked || decided == true) return
        if (failures++ == 0) firstAt = now
        if (failures < tries || now - firstAt < overMs) return
        decided = true
        counted += id
        memory?.missed(id)
    }

    private var noted: String? = null

    /** A picture. Called for each one, so it only writes the first. */
    fun works() {
        val id = id
        if (id == noted) return
        noted = id
        if (id != null) {
            worked += id
            counted -= id
            memory?.works(id)
        }
        decided = false
    }

    companion object {
        const val TRIES = 3
        const val OVER_MS = 60_000L
    }
}
