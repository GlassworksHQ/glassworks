/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import android.content.Context
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.platform.Platform

private val T = Catalog("onboarding")

/**
 * When Android's permission questions may come ([dev.glassworks.MainActivity]), and which ones somebody has said no to. A
 * panel that's being set up for the first time asks once setup is over, and says why first ([PermissionNote]): in the middle
 * of it nobody would know what the microphone is for. Kept in setup's own file, since setup restarts the app.
 */
class PermissionAsks(private val saved: SetupPrefs) {
    /** The first setup isn't over, or its questions are still to come: they're explained first. */
    var explains: Boolean
        get() = saved.explainsPermissions
        set(v) { if (saved.explainsPermissions != v) saved.explainsPermissions = v }

    /** What somebody said no to. It isn't asked again, unless its pane is turned off and on ([forget]). */
    val refused: Set<String> get() = saved.refusedPermissions

    fun refuse(permissions: Collection<String>) {
        if (!refused.containsAll(permissions)) saved.refusedPermissions = refused + permissions
    }

    /** A pane that's off needs nothing. Whoever turns it on again is asked again, from the next start on. */
    fun forget(panes: List<PaneDefinition>) {
        val no = refused.ifEmpty { return }
        val (on, off) = panes.partition { it.switch?.on ?: true }
        val over = off.flatMap { it.permissions }.toSet() - on.flatMap { it.permissions }.toSet()
        if (no.any(over::contains)) saved.refusedPermissions = no - over
    }
}

/** What Android asks for next and why, on the dashboard of a panel that was just set up. Main thread. */
class PermissionNote(context: Context) : DashboardNote(context) {
    /** Android may ask for them now, or not at all. */
    var onAsk: ((List<String>) -> Unit)? = null
    var onRefuse: ((List<String>) -> Unit)? = null

    private var about = emptyList<String>()

    init {
        onGo = { onAsk?.invoke(about) }
        onAside = { onRefuse?.invoke(about) }
    }

    /** Shows what [permissions] are for, or goes with none. */
    fun show(permissions: List<String>) {
        about = permissions
        if (permissions.isEmpty()) hide()
        else say(T("onboarding.permissions.title"), reasons(permissions), T("onboarding.continue"), T("onboarding.improv.action.not_now"))
    }

    companion object {
        /** A line for each thing they let the panel do. */
        fun reasons(permissions: List<String>): String = permissions.map {
            when {
                it == Manifest.permission.RECORD_AUDIO -> T("onboarding.permissions.microphone")
                it == Manifest.permission.CAMERA -> T("onboarding.permissions.camera")
                it == Platform.notificationPermission -> T("onboarding.permissions.notifications")
                it.startsWith("android.permission.BLUETOOTH") || it == Manifest.permission.ACCESS_FINE_LOCATION || it == Manifest.permission.ACCESS_COARSE_LOCATION -> T("onboarding.permissions.nearby")
                else -> T("onboarding.permissions.other")
            }
        }.distinct().joinToString("\n")
    }
}
