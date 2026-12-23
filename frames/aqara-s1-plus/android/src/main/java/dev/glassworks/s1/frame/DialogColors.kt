package dev.glassworks.s1.frame

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Color
import android.provider.Settings
import android.util.Log
import dev.glassworks.frame.ServiceWork
import org.json.JSONObject

/**
 * Makes the buttons of Android's own dialogs readable: "Allow" and "Deny" for a permission, "Allow USB debugging?".
 *
 * Aqara's firmware has a fixed overlay (`com.softwinner.theme.color`) that makes Android's accent color white on light
 * screens too, and those dialogs write their buttons in it: white on white, seen only while pressed
 * (research/system-dialogs.md). Android's theme picker colors are still on the firmware, and its SystemUI applies the
 * one this setting names, over Aqara's. A color someone picked already stays.
 *
 * Needs `WRITE_SECURE_SETTINGS`, as the presence range does (granted over adb); skipped without it.
 */
class DialogColors(
    private val context: Context,
    private val accent: () -> Int? = ::lightAccent,
    /** Settings.Secure.putString; tests stand in for a provider that refuses. */
    private val write: (String) -> Boolean = { Settings.Secure.putString(context.contentResolver, SETTING, it) },
) : ServiceWork {
    override fun start() {
        if (accent() != Color.WHITE) return // another firmware, or done before
        if (!Settings.Secure.getString(context.contentResolver, SETTING).isNullOrBlank()) return
        if (!installed(OVERLAY)) return
        try {
            val took = write(JSONObject().put(CATEGORY, OVERLAY).toString())
            Log.i(TAG, if (took) "Android's dialogs get a readable accent color ($OVERLAY)" else "the settings provider didn't take $SETTING")
        } catch (e: SecurityException) {
            Log.w(TAG, "No WRITE_SECURE_SETTINGS; the buttons of Android's dialogs stay white on white")
        }
    }

    override fun stop() {}

    private fun installed(pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    companion object {
        /** `Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES`, hidden: JSON of a category to an overlay's package. */
        const val SETTING = "theme_customization_overlay_packages"
        const val CATEGORY = "android.theme.customization.accent_color"
        /** Android's "Space": #47618a on light screens (6.3:1 on white), #99accc on dark ones. */
        const val OVERLAY = "com.android.theme.color.space"
        private const val TAG = "Glassworks.Dialogs"

        /** The accent color Android gives a light dialog now, overlays included; null when it has no such color. */
        private fun lightAccent(): Int? {
            val r = Resources.getSystem()
            val id = r.getIdentifier("accent_device_default_light", "color", "android")
            return if (id == 0) null else runCatching { r.getColor(id, null) }.getOrNull()
        }
    }
}
