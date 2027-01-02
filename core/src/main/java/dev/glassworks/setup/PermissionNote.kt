/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import android.content.Context
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform

private val T = Catalog("onboarding")

/** What Android asks for next and why, on the dashboard of a panel that was just set up. Main thread. */
class PermissionNote(context: Context, private val wakeNeedsNotifications: Boolean = false) : DashboardNote(context) {
    /** Android may ask for them now, or not yet. */
    var onAsk: ((List<String>) -> Unit)? = null
    var onLater: ((List<String>) -> Unit)? = null

    private var about = emptyList<String>()

    init {
        onGo = { onAsk?.invoke(about) }
        onAside = { onLater?.invoke(about) }
    }

    /** Shows what [permissions] are for, or goes with none. */
    fun show(permissions: List<String>) {
        about = permissions
        if (permissions.isEmpty()) hide()
        else say(T("onboarding.permissions.title"), reasons(permissions, wakeNeedsNotifications), T("onboarding.continue"), T("onboarding.improv.action.not_now"))
    }

    companion object {
        /** A line for each thing they let the panel do. */
        fun reasons(permissions: List<String>, wakeNeedsNotifications: Boolean = false): String = permissions.map {
            when {
                it == Manifest.permission.RECORD_AUDIO -> T("onboarding.permissions.microphone")
                it == Manifest.permission.CAMERA -> T("onboarding.permissions.camera")
                it == Platform.notificationPermission -> if (wakeNeedsNotifications) T("onboarding.permissions.notifications") else T("onboarding.permissions.notifications.own")
                it.startsWith("android.permission.BLUETOOTH") || it == Manifest.permission.ACCESS_FINE_LOCATION || it == Manifest.permission.ACCESS_COARSE_LOCATION -> T("onboarding.permissions.nearby")
                else -> T("onboarding.permissions.other")
            }
        }.distinct().joinToString("\n")
    }
}
