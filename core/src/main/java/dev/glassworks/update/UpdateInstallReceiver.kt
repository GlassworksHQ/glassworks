/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import dev.glassworks.platform.Platform
import dev.glassworks.glassworks

/**
 * Status of the PackageInstaller fallback session ([UpdateManager.installWithPackageInstaller]):
 * shows Android's confirmation when it asks for one (and tells the update entity it waits for a
 * tap), and reports failures to the update entity.
 * Success is never seen here: installing the new version kills this process.
 */
open class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = Platform.intentExtra(intent, Intent.EXTRA_INTENT)
                if (confirm == null) {
                    context.glassworks.updates?.onSessionFailed("no confirmation screen")
                    return
                }
                Log.i(UpdateManager.TAG, "package installer asks for confirmation on the panel")
                context.glassworks.updates?.onWaitingForTap()
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    context.glassworks.updates?.onSessionFailed("cannot show the confirmation (${e.javaClass.simpleName})")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(UpdateManager.TAG, "package installer: success")
            else -> context.glassworks.updates?.onSessionFailed(describe(status, message))
                ?: Log.w(UpdateManager.TAG, "package installer: ${describe(status, message)}")
        }
    }

    private fun describe(status: Int, message: String): String {
        val what = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "canceled"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "blocked"
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "conflict with the installed app"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "incompatible"
            PackageInstaller.STATUS_FAILURE_INVALID -> "invalid APK"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "not enough storage"
            else -> "failed ($status)"
        }
        return if (message.isBlank()) what else "$what: ${message.take(120)}"
    }
}
