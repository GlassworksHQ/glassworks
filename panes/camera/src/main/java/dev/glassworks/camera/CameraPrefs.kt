/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.content.SharedPreferences

/**
 * The camera pane's settings, in the file `PaneContext.prefs("camera")` gives it. Panels keep these
 * keys: never rename them. The stream's password is never logged.
 */
class CameraPrefs(private val sp: SharedPreferences) {

    /** The pane is on ([CameraDefinition.switch] writes it). Off until someone turns it on. */
    val enabled: Boolean get() = sp.getBoolean(KEY_ENABLED, false)

    /** Setup has asked Android for the camera permission before: tells a fresh ask from "no for good". */
    var permissionAsked: Boolean
        get() = sp.getBoolean(KEY_PERMISSION_ASKED, false)
        set(v) { sp.edit().putBoolean(KEY_PERMISSION_ASKED, v).apply() }

    var use: CameraUse
        get() = when (sp.getString(KEY_USE, null)) { STORED_CAMERA -> CameraUse.PRESENCE_AND_SNAPSHOTS; else -> CameraUse.PRESENCE }
        set(v) {
            // Presence only clears the stream switch, so going back to snapshots doesn't open the ports without a tap.
            sp.edit().putString(KEY_USE, if (v == CameraUse.PRESENCE_AND_SNAPSHOTS) STORED_CAMERA else STORED_PRESENCE)
                .apply { if (v == CameraUse.PRESENCE) putBoolean(KEY_ONVIF, false) }
                .apply()
        }

    /** Someone picked the camera's use (setup's Camera step, the page, Home Assistant): until then it is Presence only by default. */
    val useChosen: Boolean get() = sp.contains(KEY_USE)

    var privacy: Boolean
        get() = sp.getBoolean(KEY_PRIVACY, false)
        set(v) { sp.edit().putBoolean(KEY_PRIVACY, v).apply() }

    var onvif: Boolean
        get() = sp.getBoolean(KEY_ONVIF, false)
        set(v) { sp.edit().putBoolean(KEY_ONVIF, v).apply() }

    var sensitivity: Int
        get() = sp.getInt(KEY_SENSITIVITY, CameraPresence.DEFAULT_SENSITIVITY).coerceIn(SENSITIVITY)
        set(v) { sp.edit().putInt(KEY_SENSITIVITY, v.coerceIn(SENSITIVITY)).apply() }

    /**
     * The stream's sign-in, or null until both parts are set. Only the person sets it, and no surface
     * shows the password again (maintainer, 2026-11-15): the panel never makes one it couldn't show.
     * Setting it throws IllegalStateException ([NOT_SAVED]) when it wasn't stored: the app's key store
     * can't seal it, or can't let the old one go, right now.
     */
    var signIn: Pair<String, String>?
        get() {
            val user = sp.getString(KEY_STREAM_USER, null)?.takeIf { it.isNotBlank() }
            val pass = sp.getString(KEY_STREAM_PASSWORD, null)?.takeIf { it.isNotEmpty() }
            return if (user != null && pass != null) user to pass else null
        }
        set(v) {
            if (!sp.edit().putString(KEY_STREAM_USER, v?.first).putString(KEY_STREAM_PASSWORD, v?.second).commit()) throw IllegalStateException(NOT_SAVED)
        }

    /**
     * A password is stored but the app's key store can't read it now (an outage): the sign-in is set,
     * though [signIn] reads null. Saving with an empty password then can't keep it, and says so.
     */
    val signInUnreadable: Boolean get() = (sp as? dev.glassworks.secrets.SecretPrefs)?.canRead(KEY_STREAM_PASSWORD) == false

    val policy: CameraPolicy get() = CameraPolicy(privacy, use, onvif)

    /**
     * Calls [changed] (on the main thread) each time [privacy] is written. Android holds the listener weakly: keep what
     * this returns for as long as you want to hear.
     */
    fun onPrivacyChanged(changed: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == KEY_PRIVACY) changed() }
            .also(sp::registerOnSharedPreferenceChangeListener)

    companion object {
        const val KEY_ENABLED = "camera_enabled"
        const val KEY_PERMISSION_ASKED = "camera_permission_asked"
        const val KEY_USE = "camera_use"
        const val KEY_PRIVACY = "camera_privacy"
        const val KEY_ONVIF = "onvif_stream"
        const val KEY_SENSITIVITY = "camera_sensitivity"
        /** 1 (least) to 10 (most), on the page and in Home Assistant. */
        val SENSITIVITY = 1..10
        const val KEY_STREAM_USER = "camera_stream_user"
        const val KEY_STREAM_PASSWORD = "camera_stream_password"

        /** Why a sign-in wasn't saved, for the person who set it. */
        val NOT_SAVED: String get() = cameraText("camera.storage.failed")

        /** The user name the sign-in sheet starts with while none is set: easy to type into Home Assistant or Protect. */
        const val DEFAULT_USER = "glassworks"

        /** The keys the running pane reacts to. */
        val KEYS = setOf(KEY_USE, KEY_PRIVACY, KEY_ONVIF, KEY_SENSITIVITY, KEY_STREAM_USER, KEY_STREAM_PASSWORD)

        /**
         * What [KEY_USE] holds, as first written: panels keep their choice. Never shown: people read
         * [USE_PRESENCE] and [USE_CAMERA] (the camera use was renamed on 2026-11-14, its stored value wasn't).
         */
        const val STORED_PRESENCE = "Presence only"
        const val STORED_CAMERA = "Presence + snapshots"

        /** Stable English options for Home Assistant's `camera_use` select and adb. */
        const val USE_PRESENCE = "Presence only"
        const val USE_CAMERA = "Presence + camera"

        val presenceLabel get() = cameraText("camera.use.presence")
        val cameraLabel get() = cameraText("camera.use.camera")

        /** The cards' lines, on the panel and the Manage page. */
        val USE_PRESENCE_LINE: String get() = cameraText("camera.use.presenceDetail")
        val USE_CAMERA_LINE: String get() = cameraText("camera.use.cameraDetail")
    }
}
