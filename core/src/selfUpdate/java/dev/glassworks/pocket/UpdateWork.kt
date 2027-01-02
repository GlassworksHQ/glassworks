/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import dev.glassworks.KioskPrefs
import dev.glassworks.platform.Platform
import dev.glassworks.update.ApkDownload
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.UpdateChannel
import dev.glassworks.update.UpdateHelper
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateInstallReceiver
import dev.glassworks.update.UpdateOffer
import java.io.File

/** What [PocketUpdates] has GitHub and Android do. The first group runs on the update thread. */
internal interface UpdateWork {
    fun releases(etag: String?): UpdateHttp.Answer
    fun download(offer: UpdateOffer, progress: ApkDownload.Progress): ApkDownload.Result
    /** Why [apk] mustn't be installed any more, or null. */
    fun recheck(apk: File, sha256: ByteArray, offer: UpdateOffer): String?
    /** Hands [apk] to Android's installer. [session] hears the session's number before Android answers about it. */
    fun install(apk: File, session: (Int) -> Unit)
    /** What an earlier try left goes: its sessions, and its files unless [keep]. Only [committed] may stay, while Android is at it. */
    fun tidy(keep: Boolean, committed: Int)
    /** Android has room for [apk] as an app, beside the file itself. */
    fun fits(apk: File): Boolean
    /** Android is still at it in [session], and doesn't just wait for someone's word. */
    fun installing(session: Int): Boolean
    /** The APK for [offer] is here already, as far as its size says. */
    fun here(offer: UpdateOffer): Boolean

    /** Android lets this app install an update, with or without asking. */
    fun mayInstall(): Boolean
    /** The connection may cost money. */
    fun metered(): Boolean
    /** Android's screens where installs from this app are allowed, the best one first. */
    fun allowScreens(): List<Intent>
    fun picked(): UpdateChannel?
    val abis: List<String>
    fun now(): Long
}

/** [receiver]: who Android tells how an install goes, a receiver of this app's manifest. */
internal class AndroidUpdateWork(private val app: Context, private val http: UpdateHttp, private val receiver: Class<out BroadcastReceiver>) : UpdateWork {
    private val dir = File(app.filesDir, UpdateHelper.PENDING_DIR)
    private val downloads = ApkDownload(app, http, dir)
    private val pending = File(dir, UpdateHelper.PENDING_NAME)

    override fun releases(etag: String?) = http.releases(etag)
    override fun download(offer: UpdateOffer, progress: ApkDownload.Progress) = downloads.get(offer, progress, reuse = true)
    override fun recheck(apk: File, sha256: ByteArray, offer: UpdateOffer) =
        if (apk.isFile) downloads.recheck(apk, sha256, offer.version) else "the download is gone"

    override fun install(apk: File, session: (Int) -> Unit) = ApkDownload.commit(app, apk) { id ->
        session(id)
        val answer = Intent(app, receiver).putExtra(UpdateInstallReceiver.FOR_POCKET, true)
        PendingIntent.getBroadcast(app, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or Platform.mutablePendingIntentFlag).intentSender
    }

    override fun tidy(keep: Boolean, committed: Int) {
        val installer = app.packageManager.packageInstaller
        // One that was still being written as the app ended counts as active for good.
        for (s in installer.mySessions) if (s.sessionId != committed || !busy(s)) runCatching { installer.abandonSession(s.sessionId) }
        if (keep) downloads.discardPart() else downloads.cleanup()
    }

    override fun fits(apk: File) = downloads.fits(apk)
    override fun installing(session: Int) = app.packageManager.packageInstaller.getSessionInfo(session)?.let(::busy) == true

    /** Before Android installs, a session it was given stands still: idle, and with no progress of Android's own. */
    private fun busy(s: PackageInstaller.SessionInfo) = s.isActive || s.progress > 0f

    override fun here(offer: UpdateOffer) = offer.apk != null && pending.length() == offer.apk?.size

    override fun mayInstall() = SilentUpdates.canInstallPackages(app)
    override fun metered() = app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    override fun allowScreens(): List<Intent> {
        val self = Uri.fromParts("package", app.packageName, null)
        return listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, self), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self))
    }

    override fun picked() = KioskPrefs(app).updateChannelPicked
    override val abis get() = Platform.supportedAbis
    override fun now() = System.currentTimeMillis()
}
