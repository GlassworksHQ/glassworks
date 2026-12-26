package dev.glassworks.nspanel120

import android.app.Application
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.ManageServer
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #2818: Thread repeater's join for a panel user who isn't an administrator shows a QR code for
 * `http://<panel>:8099/thread`. The NSPanel's Manage page must hand that page, its sign-in continue and its callback
 * to the QR pages (SignInServer), as the S1's does (S1ManageOwnTest), and link it from the radio's row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
class NsPanelManageTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** The NSPanel app's own Manage page, built as NsPanelApp builds it on the panel. */
    private fun manage(): AppManage {
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val frame = NsPanelFrame(bootScaleFloor = 1.5f)
        val build = AppBuild("0.5.1", 501, debug = false)
        val runtime = GlassworksRuntime(frame, build, panelEngine(build), NsPanelParts(NsPanelParts.manage(frame)), releases = NsPanelApp.RELEASES)
        return runtime.managePage(app, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, KioskPrefs(app)) as AppManage
    }

    @Test fun theQrPagesServeTheThreadJoin() {
        val thread = setOf(ThreadJoin.PATH, SignInServer.THREAD_CONTINUE, ThreadJoin.CALLBACK)
        // Both ways the app builds its Manage extras: with the panel's frame, and the default.
        assertEquals(thread, NsPanelParts.manage(NsPanelFrame(bootScaleFloor = 1.5f)).qrPaths)
        assertEquals(thread, NsPanelParts.NSPANEL_MANAGE.qrPaths)
        @Suppress("UNCHECKED_CAST")
        val served = ManageServer::class.java.getDeclaredField("qrPaths").apply { isAccessible = true }.get(manage().server) as Set<String>
        assertEquals(setOf("/signin", SignInServer.CONTINUE, "/callback", "/signin/panel") + thread, served)
    }

    @Test fun theRadiosRowLinksTheThreadShare() {
        val own = NsPanelParts.manage()
        assertEquals(listOf(NsPanelParts.THREAD_SHARE to ThreadJoin.PATH), own.paneLinks("radio"))
        assertTrue(own.paneLinks("assist").isEmpty())
    }
}
