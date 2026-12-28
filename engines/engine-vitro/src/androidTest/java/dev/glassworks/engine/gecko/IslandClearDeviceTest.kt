/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.LoadWhenSized
import dev.glassworks.engine.vitro.device.ParityActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.mozilla.geckoview.GeckoView

/** Exercise the real engine before any load, so no browser frame races the cover assertions. */
@SdkSuppress(minSdkVersion = 26)
class IslandClearDeviceTest {
    private class Host : PageHost {
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        var paints = 0
        var composites = 0
        override fun onFirstPaint() { paints++ }
        override fun onFirstComposite() { composites++ }
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) {}
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = false
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test fun theClearTracksTheCardWithoutPuttingAnotherCoverOverTheSurface() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val settings = EngineSettings(secureHosts = emptyList(), zoom = 0f, remoteDebugging = false, dashboard = "about:blank")
        val engine = GeckoEngine(
            settings = { settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = "IslandClearDeviceTest",
            generatedBy = "IslandClearDeviceTest",
        )
        val intent = Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        val host = Host()
        instrumentation.runOnMainSync {
            val page = engine.open(activity, host, Color.WHITE)
            try {
                val view = page.view as GeckoView
                fun checkClear(color: Int) {
                    val session = checkNotNull(view.session)
                    assertEquals(color, session.compositorController.clearColor)
                    val surface = checkNotNull(LoadWhenSized.surfaceIn(view))
                    assertEquals(Color.WHITE, (surface.background as ColorDrawable).color)
                }
                val first = checkNotNull(view.session)
                page.setSurfaceColor(Color.RED)
                checkClear(Color.RED)
                page.setSurfaceColor(Color.BLUE)
                checkClear(Color.BLUE)
                first.contentDelegate!!.onFirstContentfulPaint(first)
                first.contentDelegate!!.onFirstComposite(first)
                assertEquals(1, host.paints)
                assertEquals(1, host.composites)
                page.restart()
                assertNotSame(first, view.session)
                // Stale callbacks from the closed previous session must be ignored.
                first.contentDelegate?.onFirstContentfulPaint(first)
                first.contentDelegate?.onFirstComposite(first)
                assertEquals(1, host.paints)
                assertEquals(1, host.composites)
                val second = checkNotNull(view.session)
                second.contentDelegate!!.onFirstComposite(second)
                assertEquals(2, host.composites)
                checkClear(Color.BLUE)
                page.setSurfaceColor(null)
                checkClear(Color.WHITE)
            } finally {
                page.close()
                activity.finish()
            }
        }
    }
}
