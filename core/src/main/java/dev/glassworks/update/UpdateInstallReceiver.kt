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

/** Who hears how Android's installer gets on with Glassworks Pocket's update. [session]: which one it's about. Main thread. */
internal interface InstallAnswers {
    /** Android wants someone's word first: [question] is its screen for that. */
    fun onAsks(session: Int, question: Intent?)
    fun onNotInstalled(session: Int, declined: Boolean, storage: Boolean, reason: String)
}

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
        if (intent.getBooleanExtra(FOR_POCKET, false)) return forPocket(intent, status, message)
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = Platform.intentExtra(intent, Intent.EXTRA_INTENT)
                if (confirm == null) {
                    context.glassworks.updates?.onSessionFailed("no confirmation screen", session)
                    return
                }
                Log.i(UpdateManager.TAG, "package installer asks for confirmation on the panel")
                context.glassworks.updates?.onWaitingForTap()
                context.glassworks.screen.wake(dev.glassworks.screen.ScreenReason.UPDATE)
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), Platform.backgroundStartOptions())
                } catch (e: Exception) {
                    context.glassworks.updates?.onSessionFailed("cannot show the confirmation (${e.javaClass.simpleName})", session)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i(UpdateManager.TAG, "package installer: success")
            else -> context.glassworks.updates?.onSessionFailed(describe(status, message), session)
                ?: Log.w(UpdateManager.TAG, "package installer: ${describe(status, message)}")
        }
    }

    /** Nobody hears it in a process that Android started only for this: the app was closed meanwhile, and starts over. */
    private fun forPocket(intent: Intent, status: Int, message: String) {
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> pocket?.onAsks(session, Platform.intentExtra(intent, Intent.EXTRA_INTENT))
            PackageInstaller.STATUS_SUCCESS -> Log.i(UpdateManager.TAG, "package installer: success")
            else -> pocket?.onNotInstalled(
                session, declined = status == PackageInstaller.STATUS_FAILURE_ABORTED,
                storage = status == PackageInstaller.STATUS_FAILURE_STORAGE, reason = describe(status, message),
            )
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

    companion object {
        /** On an answer about Glassworks Pocket's update, which [pocket] hears instead of [UpdateManager]. */
        internal const val FOR_POCKET = "pocket"
        internal var pocket: InstallAnswers? = null
    }
}
