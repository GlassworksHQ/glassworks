/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.content.Context
import android.content.pm.ActivityInfo
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import java.io.File

private val T = Catalog("panel")

/**
 * User-chosen screen orientation override, saved in `kiosk.xml` (`screen_rotation`) and exposed as a disabled-by-default
 * Home Assistant `select` entity. [DEFAULT] follows the frame's own [dev.glassworks.frame.Frame.orientation]; [AUTO]
 * follows the device's orientation sensor (shown only when [ScreenHardware.canAutoRotate] is true); the remaining
 * options lock the activity to a fixed orientation without needing an accelerometer or root.
 */
enum class ScreenRotation(
    /** Stable preference and intent-extra identifier. */
    val id: String,
    /** Human-readable label shown in Screen settings, Manage, and Home Assistant. */
    val label: String,
    /** Explicit [ActivityInfo] orientation constant, or null for [DEFAULT] (use the frame's orientation). */
    val activityOrientation: Int?,
) {
    DEFAULT("default", "Default", null),
    AUTO("auto", "Auto", ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR),
    LANDSCAPE("landscape", "Landscape", ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
    LANDSCAPE_FLIPPED("landscape_flipped", "Landscape (flipped)", ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
    PORTRAIT("portrait", "Portrait", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    PORTRAIT_FLIPPED("portrait_flipped", "Portrait (flipped)", ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT);

    /**
     * The settings picker's name for it, in the panel's language. [label] stays English: it is the Home Assistant
     * select's option, its value (docs/i18n.md).
     */
    val shown: String get() = when (this) {
        DEFAULT -> T("panel.rotation.default")
        AUTO -> T("panel.rotation.auto")
        LANDSCAPE -> T("panel.rotation.landscape")
        LANDSCAPE_FLIPPED -> T("panel.rotation.landscape_flipped")
        PORTRAIT -> T("panel.rotation.portrait")
        PORTRAIT_FLIPPED -> T("panel.rotation.portrait_flipped")
    }

    /** Falls back to [DEFAULT] if [AUTO] was saved on a device that cannot auto-rotate. */
    fun effective(autoRotate: Boolean): ScreenRotation = if (this == AUTO && !autoRotate) DEFAULT else this

    companion object {
        private const val BOOT_FILE = "boot_rotation"

        /** Rotations supported on a device with [autoRotate] (hides [AUTO] without a functioning accelerometer). */
        fun available(autoRotate: Boolean): List<ScreenRotation> =
            if (autoRotate) entries else entries.filterNot { it == AUTO }

        fun labels(autoRotate: Boolean): List<String> = available(autoRotate).map { it.label }
        /** The settings picker's choices: each one's id and its name in the panel's language ([shown]). */
        fun options(autoRotate: Boolean): List<Pair<String, String>> = available(autoRotate).map { it.id to it.shown }

        /** The rotation saved as [id]; [DEFAULT] for null or an unknown value. */
        fun of(id: String?): ScreenRotation = entries.firstOrNull { it.id == id } ?: DEFAULT

        /** Matches an exact Home Assistant select option [label], or null if unrecognized. */
        fun fromLabel(label: String?): ScreenRotation? = entries.firstOrNull { it.label == label }

        /** Parses either an [id] or [label] (case-insensitive) for intent extras and settings saves. */
        fun parse(raw: String?): ScreenRotation? {
            val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id.equals(s, ignoreCase = true) || it.label.equals(s, ignoreCase = true) }
        }

        /** Mirrors [rotation] to device-protected storage so direct-boot screens can read it before user unlock. */
        fun writeForBoot(context: Context, rotation: ScreenRotation) {
            runCatching {
                val f = File(Platform.deviceProtectedContext(context).filesDir, BOOT_FILE)
                if (rotation == DEFAULT) f.delete() else f.writeText(rotation.id)
            }
        }

        /** Reads the rotation mirrored to device-protected storage ([DEFAULT] if absent or unreadable). */
        fun readForBoot(context: Context): ScreenRotation = runCatching {
            val f = File(Platform.deviceProtectedContext(context).filesDir, BOOT_FILE)
            if (f.isFile) of(f.readText().trim()) else DEFAULT
        }.getOrDefault(DEFAULT)
    }
}
