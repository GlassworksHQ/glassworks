/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.net.URI

/**
 * The Home Assistant app on the same phone (Google Play's or the "minimal" one from F-Droid and GitHub), which has what
 * Pocket leaves to it: notifications, location, sensors. The app's manifest names both packages, or Android hides them.
 */
internal object HomeAssistantApp {
    private const val TAG = "Glassworks"
    val PACKAGES = listOf("io.homeassistant.companion.android", "io.homeassistant.companion.android.minimal")

    /** The one installed and not disabled, or null. */
    fun installed(context: Context): String? = PACKAGES.firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }

    /**
     * Opens it on the page [url] shows, through its own `homeassistant://navigate/` link. Under the link goes what its
     * icon opens: an app nobody has signed in to yet drops the link without a word (2026.12.3), and its welcome screen
     * shows then. In a task of its own, so Back leads here again. False when it isn't there any more.
     */
    fun open(activity: Activity, url: String?): Boolean {
        val id = installed(activity) ?: return false
        val icon = activity.packageManager.getLaunchIntentForPackage(id)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        val page = link(url)?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(id) }
        return listOfNotNull(page?.let { arrayOf(icon, it) }, arrayOf(icon)).any { intents ->
            runCatching { activity.startActivities(intents) }
                .onFailure { Log.w(TAG, "Pocket: the Home Assistant app didn't open: ${it.javaClass.simpleName}") }.isSuccess
        }
    }

    /** The app's link to [url]'s page: its path alone, since the address and what follows it are this app's business. */
    fun link(url: String?): String? {
        val path = runCatching { URI(url.orEmpty()).rawPath }.getOrNull()?.takeIf { it.length > 1 } ?: return null
        return "homeassistant://navigate$path"
    }
}
