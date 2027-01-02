/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.os.Parcel
import dev.glassworks.Glassworks
import dev.glassworks.GlassworksApp
import dev.glassworks.KioskPrefs
import dev.glassworks.platform.PlatformApi
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.screen.ScreenReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * The PackageInstaller session for an update (#277): on Android 12+ it asks for no user action, and
 * below it is byte for byte the session the app always used.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdateSessionTest {
    private val pkg = "sh.edm.s1kiosk"

    private fun bytes(p: SessionParams): ByteArray {
        val parcel = Parcel.obtain()
        try {
            p.writeToParcel(parcel, 0)
            return parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    /** `SessionParams.requireUserAction` is hidden: what PackageInstallerSession reads. */
    private fun requireUserAction(p: SessionParams): Int =
        SessionParams::class.java.getField("requireUserAction").getInt(p)

    /** The session as it was before #277. */
    private fun before(size: Long) = SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(pkg)
        setSize(size)
    }

    @Test
    fun `below Android 12 the session is unchanged`() {
        for (api in listOf(26, 29, 30)) {
            val p = UpdateManager.sessionParams(pkg, 12_345, PlatformApi(api))
            assertArrayEquals("API $api", bytes(before(12_345)), bytes(p))
            assertEquals(SessionParams.USER_ACTION_UNSPECIFIED, requireUserAction(p))
        }
    }

    @Test
    fun `from Android 12 the session asks for no user action`() {
        for (api in listOf(31, 34, 35, 37)) {
            val p = UpdateManager.sessionParams(pkg, 12_345, PlatformApi(api))
            assertEquals("API $api", SessionParams.USER_ACTION_NOT_REQUIRED, requireUserAction(p))
            val same = before(12_345).apply { setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED) }
            assertArrayEquals("API $api: nothing else changes", bytes(same), bytes(p))
        }
    }

    @Test
    fun `cleanup abandons only our own stale sessions and keeps the one Android was given and another package's`() {
        val app = RuntimeEnvironment.getApplication()
        val installer = app.packageManager.packageInstaller
        fun active(session: Int, on: Boolean) = PackageInstaller.SessionInfo::class.java.getField("active").setBoolean(installer.getSessionInfo(session), on)
        fun create(targetPkg: String?, isActive: Boolean): Int {
            val params = SessionParams(SessionParams.MODE_FULL_INSTALL).apply { if (targetPkg != null) setAppPackageName(targetPkg) }
            return installer.createSession(params).also { active(it, isActive) }
        }
        val stale = create(app.packageName, isActive = true)
        val committed = create(app.packageName, isActive = true)
        val foreign = create("com.example.other", isActive = false)

        UpdateManager.abandonStaleSessions(app, keepSessionId = committed)
        assertEquals("only our stale session goes", setOf(committed, foreign), installer.mySessions.map { it.sessionId }.toSet())

        // As Android has it while its question waits for a tap.
        active(committed, false)
        UpdateManager.abandonStaleSessions(app, keepSessionId = committed)
        assertEquals("the question stays good", setOf(committed, foreign), installer.mySessions.map { it.sessionId }.toSet())

        UpdateManager.abandonStaleSessions(app)
        assertEquals("once it's over it goes; foreign stays", setOf(foreign), installer.mySessions.map { it.sessionId }.toSet())
    }

    @Test
    fun `the session asked about is known after a restart of the app, for the rest of its time`() {
        val app = RuntimeEnvironment.getApplication()
        fun saved() = UpdateManager.AskedSession(java.io.File(app.noBackupFilesDir, "update-session"))
        val limit = UpdateModel.INSTALL_TIMEOUT_MS
        assertEquals(null, saved().kept(5_000))
        saved().keep(17, now = 1_000_000)
        assertEquals(17 to limit - 60_000, saved().kept(1_060_000))
        assertEquals("its time is up", null, saved().kept(1_000_000 + limit))
        assertEquals("and it's forgotten", null, saved().kept(1_060_000))
        saved().keep(18, now = 1_000_000)
        assertEquals("the panel restarted since: no question is left", null, saved().kept(40_000))
        saved().keep(19, now = 1_000_000)
        saved().forget()
        assertEquals(null, saved().kept(1_000_001))
    }

    @Test
    fun `confirmation receiver wakes the screen before starting Android's confirmation`() {
        val app = RuntimeEnvironment.getApplication()
        val screen = ScreenPolicy(null, null, Application::class.java, { KioskPrefs(it) }, "test", "test")
        var woke = 0
        screen.onWake = { woke++ }
        screen.start(app)
        try {
            org.robolectric.shadows.ShadowLog.clear()
            val started = ArrayList<Intent>()
            val gw = Proxy.newProxyInstance(Glassworks::class.java.classLoader, arrayOf(Glassworks::class.java)) { _, m, _ ->
                when (m.name) {
                    "getScreen" -> screen
                    "getUpdates" -> null
                    else -> null
                }
            } as Glassworks
            val ctx = object : ContextWrapper(app), GlassworksApp {
                override val glassworks: Glassworks = gw
                override fun getApplicationContext(): Context = this
                override fun startActivity(intent: Intent, options: android.os.Bundle?) { started += intent }
                override fun startActivity(intent: Intent) { started += intent }
            }
            val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")
            val broadcast = Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(Intent.EXTRA_INTENT, confirm)
            UpdateInstallReceiver().onReceive(ctx, broadcast)
            assertEquals("screen woke for update confirmation", 1, woke)
            val logs = org.robolectric.shadows.ShadowLog.getLogsForTag("test").map { it.msg }
            assertTrue("wake reason was UPDATE: $logs", logs.any { "wake (${ScreenReason.UPDATE})" in it })
            assertEquals(1, started.size)
            assertNotNull(started.single().action)
            assertTrue((started.single().flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        } finally {
            screen.stop()
        }
    }

    @Test
    fun `confirmation receiver without an intent or when startActivity throws does not crash`() {
        val app = RuntimeEnvironment.getApplication()
        val screen = ScreenPolicy(null, null, Application::class.java, { KioskPrefs(it) }, "test", "test")
        var woke = 0
        screen.onWake = { woke++ }
        screen.start(app)
        try {
            val gw = Proxy.newProxyInstance(Glassworks::class.java.classLoader, arrayOf(Glassworks::class.java)) { _, m, _ ->
                when (m.name) {
                    "getScreen" -> screen
                    "getUpdates" -> null
                    else -> null
                }
            } as Glassworks
            val ctx = object : ContextWrapper(app), GlassworksApp {
                override val glassworks: Glassworks = gw
                override fun getApplicationContext(): Context = this
                override fun startActivity(intent: Intent, options: android.os.Bundle?) = throw android.content.ActivityNotFoundException("no installer")
                override fun startActivity(intent: Intent) = throw android.content.ActivityNotFoundException("no installer")
            }
            // Missing EXTRA_INTENT: returns cleanly without waking or launching.
            val missing = Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            UpdateInstallReceiver().onReceive(ctx, missing)
            assertEquals("screen not woken when confirmation intent is missing", 0, woke)

            // startActivity throws: caught cleanly without crashing the broadcast receiver.
            val withConfirm = Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(Intent.EXTRA_INTENT, Intent("android.content.pm.action.CONFIRM_INSTALL"))
            UpdateInstallReceiver().onReceive(ctx, withConfirm)
            assertEquals(1, woke)
        } finally {
            screen.stop()
        }
    }

    @Test
    fun `receiver maps every PackageInstaller failure status to its documented reason and flags`() {
        val app = RuntimeEnvironment.getApplication()
        val heard = ArrayList<Triple<Boolean, Boolean, String>>()
        UpdateInstallReceiver.pocket = object : InstallAnswers {
            override fun onAsks(session: Int, question: Intent?) {}
            override fun onNotInstalled(session: Int, declined: Boolean, storage: Boolean, reason: String) {
                heard += Triple(declined, storage, reason)
            }
        }
        try {
            val cases = listOf(
                Triple(PackageInstaller.STATUS_FAILURE_ABORTED, "", Triple(true, false, "canceled")),
                Triple(PackageInstaller.STATUS_FAILURE_STORAGE, "", Triple(false, true, "not enough storage")),
                Triple(PackageInstaller.STATUS_FAILURE_BLOCKED, "", Triple(false, false, "blocked")),
                Triple(PackageInstaller.STATUS_FAILURE_CONFLICT, "", Triple(false, false, "conflict with the installed app")),
                Triple(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, "", Triple(false, false, "incompatible")),
                Triple(PackageInstaller.STATUS_FAILURE_INVALID, "", Triple(false, false, "invalid APK")),
                Triple(PackageInstaller.STATUS_FAILURE, "x".repeat(200), Triple(false, false, "failed (${PackageInstaller.STATUS_FAILURE}): ${"x".repeat(120)}")),
            )
            for ((status, msg, expected) in cases) {
                heard.clear()
                val intent = Intent()
                    .putExtra(UpdateInstallReceiver.FOR_POCKET, true)
                    .putExtra(PackageInstaller.EXTRA_SESSION_ID, 7)
                    .putExtra(PackageInstaller.EXTRA_STATUS, status)
                    .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, msg)
                UpdateInstallReceiver().onReceive(app, intent)
                assertEquals("status $status", listOf(expected), heard)
            }
        } finally {
            UpdateInstallReceiver.pocket = null
        }
    }
}
