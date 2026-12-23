package dev.glassworks.s1.frame

import android.content.Context
import android.graphics.Color
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import dev.glassworks.frame.ServiceWork

/**
 * Aqara's firmware makes Android's accent color white, so its dialogs' buttons ("Allow", "Deny") are white on white. This
 * picks Android's own "Space" color instead, unless a theme is picked already (research/system-dialogs.md).
 */
class DialogColors(private val context: Context, private val accent: Int = dialogAccent(context)) : ServiceWork {
    override fun start() {
        if (accent != Color.WHITE || !Settings.Secure.getString(context.contentResolver, SETTING).isNullOrEmpty()) return
        try {
            Settings.Secure.putString(context.contentResolver, SETTING, SPACE)
        } catch (e: SecurityException) {
            Log.w("Glassworks.Dialogs", "No WRITE_SECURE_SETTINGS; the buttons of Android's dialogs stay white on white")
        }
    }

    override fun stop() {}

    companion object {
        const val SETTING = "theme_customization_overlay_packages"
        const val SPACE = """{"android.theme.customization.accent_color":"com.android.theme.color.space"}"""

        private fun dialogAccent(context: Context): Int {
            val a = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .obtainStyledAttributes(intArrayOf(android.R.attr.colorAccent))
            return a.getColor(0, 0).also { a.recycle() }
        }
    }
}
