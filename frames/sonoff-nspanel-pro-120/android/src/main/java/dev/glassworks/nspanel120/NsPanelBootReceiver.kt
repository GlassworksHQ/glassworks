package dev.glassworks.nspanel120

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.glassworks.BootReceiver

/** An interrupted install or Undo must not put Glassworks in front of eWeLink at startup. */
class NsPanelBootReceiver : BootReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val selected = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo ?: return
        if (selected.packageName != context.packageName || selected.name != "dev.glassworks.nspanel120.Launcher") return
        super.onReceive(context, intent)
    }
}
