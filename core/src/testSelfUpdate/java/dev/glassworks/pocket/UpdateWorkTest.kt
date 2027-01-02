/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import dev.glassworks.update.InstallAnswers
import dev.glassworks.update.UpdateHttp
import dev.glassworks.update.UpdateInstallReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** What Pocket's updates ask of Android, and who hears the answers. The app here has no runtime, so nothing of it may be asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdateWorkTest {
    private val app = RuntimeEnvironment.getApplication()
    private val work = AndroidUpdateWork(app, UpdateHttp("test"), UpdateInstallReceiver::class.java)
    private val kept = File(app.filesDir, "update/pending.apk")
    private val heard = object : InstallAnswers {
        val said = mutableListOf<String>()
        var question: Intent? = null
        override fun onAsks(session: Int, question: Intent?) { said += "asks $session"; this.question = question }
        override fun onNotInstalled(session: Int, declined: Boolean, storage: Boolean, reason: String) { said += "not $session $declined $storage" }
    }

    @After fun reset() { UpdateInstallReceiver.pocket = null }

    private fun answer(status: Int, more: Intent.() -> Unit = {}) = Intent().putExtra(UpdateInstallReceiver.FOR_POCKET, true)
        .putExtra(PackageInstaller.EXTRA_SESSION_ID, 7).putExtra(PackageInstaller.EXTRA_STATUS, status).apply(more)

    @Test fun pocketHearsAboutItsOwnUpdate() {
        UpdateInstallReceiver.pocket = heard
        val receiver = UpdateInstallReceiver()
        val question = Intent("confirm")
        receiver.onReceive(app, answer(PackageInstaller.STATUS_PENDING_USER_ACTION) { putExtra(Intent.EXTRA_INTENT, question) })
        assertSame(question, heard.question)
        receiver.onReceive(app, answer(PackageInstaller.STATUS_FAILURE_ABORTED))
        receiver.onReceive(app, answer(PackageInstaller.STATUS_FAILURE_STORAGE))
        receiver.onReceive(app, answer(PackageInstaller.STATUS_FAILURE_INVALID))
        receiver.onReceive(app, answer(PackageInstaller.STATUS_SUCCESS))
        assertEquals(listOf("asks 7", "not 7 true false", "not 7 false true", "not 7 false false"), heard.said)
        assertTrue("it's the app that opens the question, in front of someone", shadowOf(app).nextStartedActivity == null)
    }

    /** Android starts the app only to tell it: nobody is there to hear, and it must not take the engine along. */
    @Test fun inAProcessThatWasStartedForItNobodyHears() {
        for (status in listOf(PackageInstaller.STATUS_PENDING_USER_ACTION, PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_SUCCESS)) UpdateInstallReceiver().onReceive(app, answer(status))
    }

    @Test fun anInstallIsASessionOfItsOwnAndWhatWasLeftGoes() {
        kept.parentFile?.mkdirs()
        kept.writeBytes(ByteArray(1_000))
        val ids = mutableListOf<Int>()
        work.install(kept) { ids += it }
        val installer = app.packageManager.packageInstaller
        assertNotNull(installer.getSessionInfo(ids.single()))
        work.tidy(keep = true, committed = -1)
        assertTrue(kept.isFile)
        work.tidy(keep = false, committed = -1)
        assertFalse(kept.exists())
        assertFalse("no such session", work.installing(12345))
    }

    @Test fun tidyWithKeepDropsLeftoverPartButKeepsPendingApk() {
        kept.parentFile?.mkdirs()
        kept.writeBytes(ByteArray(1_000))
        val part = File(kept.parentFile, "download.part").apply { writeBytes(ByteArray(500)) }
        work.tidy(keep = true, committed = -1)
        assertFalse("stale download.part goes even while the offer stays", part.exists())
        assertTrue("finished pending.apk stays for the person to install", kept.isFile)
    }

    /** One that was half written as the app was ended stays active for Android, with nobody left to finish it. */
    @Test fun onlyTheCommittedSessionStaysWhileAndroidIsAtIt() {
        val installer = app.packageManager.packageInstaller
        // The stand-in only tells listeners: what Android keeps of a session is set here.
        fun active(session: Int, on: Boolean) = PackageInstaller.SessionInfo::class.java.getField("active").setBoolean(installer.getSessionInfo(session), on)
        fun session() = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)).also { active(it, true) }
        val halfWritten = session()
        val committed = session()
        work.tidy(keep = true, committed)
        assertEquals(listOf(committed), installer.mySessions.map { it.sessionId })
        assertTrue(work.installing(committed))
        assertFalse(work.installing(halfWritten))
        active(committed, false)
        work.tidy(keep = true, committed)
        assertTrue("it only waited for someone", installer.mySessions.isEmpty())
    }

    @Test fun theScreensThatAllowInstallsAreAboutThisApp() {
        val screens = work.allowScreens()
        assertEquals(listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Settings.ACTION_APPLICATION_DETAILS_SETTINGS), screens.map { it.action })
        assertTrue(screens.all { it.data?.schemeSpecificPart == app.packageName })
        assertFalse(work.mayInstall())
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        assertTrue(work.mayInstall())
    }
}
