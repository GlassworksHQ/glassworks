/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Intent
import android.net.Uri
import dev.glassworks.manage.SHARDS_PAGE
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed

internal const val GLASSWORKS_SITE = "glassworks.dev"

/** The same single link on the panel and Manage when the build has no extensions. */
internal fun shardsNotice() = SettingsSection(
    SHARDS_PAGE, settingsText("settings.shards.title"),
    listOf(
        SettingsItem.Link(settingsText("settings.shards.github"), GLASSWORKS_SITE) { context ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://$GLASSWORKS_SITE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }.keyed("github"),
    ),
)
