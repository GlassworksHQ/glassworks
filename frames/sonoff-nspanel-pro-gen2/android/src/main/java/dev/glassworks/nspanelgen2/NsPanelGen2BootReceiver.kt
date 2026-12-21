/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.glassworks.BootReceiver

/** An interrupted install or Undo must not put Glassworks in front of eWeLink at startup. */
class NsPanelGen2BootReceiver : BootReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val selected = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo ?: return
        if (selected.packageName != context.packageName || selected.name != NsPanelGen2Parts.LAUNCHER) return
        super.onReceive(context, intent)
    }
}
