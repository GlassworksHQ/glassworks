/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import dev.glassworks.AdminReceiver
import dev.glassworks.AppComponents
import dev.glassworks.AppParts
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.OpenDecoders
import dev.glassworks.OverlayHost
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.StoredAuth
import dev.glassworks.device.DeviceHost
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.platform.AppBuild
import dev.glassworks.pocket.setup.HaAuthForATest
import dev.glassworks.testing.FreshFrames
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateInstallReceiver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class PocketTeardownApp : Application(), GlassworksApp {
    override val pocket = PocketParts(PocketActivity::class.java, panelEntry = "dev.glassworks.Panel", pocketEntry = "dev.glassworks.Pocket")
    override val glassworks: GlassworksRuntime by lazy {
        GlassworksRuntime(GenericAndroid(this), AppBuild("1.3.0", 10300, debug = true), StubEngine, Parts(), releases = ReleaseLine.GENERIC_ANDROID)
    }

    object StubEngine : Engine {
        val pages = CopyOnWriteArrayList<PageHost>()
        var lastHost: PageHost? = null
        var drawsVitro = false
        override var started: EngineSettings? = null
        override fun readdress(context: Context, done: (Boolean) -> Unit) = done(true)
        override fun isContentProcess(processName: String) = false
        override fun drawing(): Drawing? = if (drawsVitro) Drawing(null) else null
        override fun open(activity: Activity, host: PageHost, background: Int): Page {
            if (started == null) started = EngineSettings(KioskPrefs(activity).engineHosts(), 0f, false, KioskPrefs(activity).url)
            lastHost = host
            pages += host
            return object : Page {
                override val view = View(activity)
                override fun close() { pages -= host }
                override fun load(url: String) = Unit
                override fun reload() = Unit
                override fun goBack() = Unit
                override fun restart() = Unit
                override fun post(message: JSONObject) = Unit
            }
        }
    }

    private inner class Parts : AppParts {
        override val pocket = this@PocketTeardownApp.pocket
        override val components = AppComponents(MainActivity::class.java, KioskService::class.java, AdminReceiver::class.java, UpdateInstallReceiver::class.java)
        override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>) = emptyList<PaneDefinition>()
        override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> = error("no panel here")
        override fun overlays(runtime: GlassworksRuntime, host: OverlayHost) = error("no panel here")
        override fun paneFile(context: Context, namespace: String): SharedPreferences = error("no panel here")
        override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage = error("no panel here")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PocketTeardownApp::class, qualifiers = "w360dp-h740dp-xhdpi")
class PocketActivityTeardownTest {
    @get:Rule val frames = FreshFrames()
    private val app = RuntimeEnvironment.getApplication() as PocketTeardownApp
    private val engine = PocketTeardownApp.StubEngine
    private val realNet = HomeNetwork.read
    private val realListen = HomeNear.listen
    private val realExit = PocketActivity.exit
    private lateinit var haAuth: HaAuthForATest

    @Before fun setUp() {
        shadowOf(app.packageManager).apply {
            for (name in listOf(app.pocket.panelEntry, app.pocket.pocketEntry)) addActivityIfNotPresent(ComponentName(app.packageName, name))
        }
        engine.pages.clear()
        engine.lastHost = null
        engine.started = null
        engine.drawsVitro = false
        haAuth = HaAuthForATest(app)
        HomeNetwork.read = { HomeNetwork(any = true, local = true, look = "net-1", which = 1L) }
        HomeNear.listen = { _, _ -> {} }
        PocketActivity.exit = {}
    }

    @After fun tearDown() {
        HomeNetwork.read = realNet
        HomeNear.listen = realListen
        PocketActivity.exit = realExit
        OpenDecoders.forgetForTests()
        haAuth.end()
    }

    private fun startPocketWithHomes(addSecondNearVitro: Boolean = false) {
        val prefs = KioskPrefs(app)
        prefs.setHaUrl("https://192.0.2.10:8123", "manual")
        prefs.urlSetting = "https://192.0.2.10:8123"
        prefs.vitroEnabled = false
        prefs.auth = StoredAuth("https://192.0.2.10:8123", "token-1", "https://glassworks.dev/pocket")
        assertTrue(HomesMove.toPocket(prefs))
        val homes = prefs.homes!!
        val first = homes.current!!.id
        homes.change(first) { it.copy(networks = listOf("net-1"), vitro = false) }
        if (addSecondNearVitro) {
            val second = homes.add(
                "https://192.0.2.20:8123",
                "manual",
                signIn = StoredAuth("https://192.0.2.20:8123", "token-2", "https://glassworks.dev/pocket"),
            )!!.id
            homes.change(second) { it.copy(networks = listOf("net-2"), baseAt = Where.AT_HOME, vitro = true) }
            assertTrue(homes.open(first))
        }
        FirstRun.done(app)
    }

    @Test fun destroyedActivityCancelsPendingFailedLinkReopen() {
        startPocketWithHomes()
        val controller = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        ShadowLooper.idleMainLooper()

        val activity = controller.get()
        val host = engine.lastHost!!
        host.onPageStart("https://192.0.2.10:8123")
        host.onPageStop(true)
        PocketActivity::class.java.getDeclaredField("pageShown").apply { isAccessible = true }.setBoolean(activity, true)
        val loading = PocketActivity::class.java.getDeclaredField("loading").apply { isAccessible = true }.get(activity) as PocketLoading
        loading.hide()
        assertFalse("loading must be hidden before testing outings", loading.isShowing)

        val deadLinkField = PocketActivity::class.java.getDeclaredField("deadLink").apply { isAccessible = true }
        val failedField = PocketActivity::class.java.getDeclaredField("failed").apply { isAccessible = true }

        host.onPageStart("https://192.0.2.99/out")
        host.onPageStop(false)
        assertFalse("failed external link must be handled by outings, not normal load failure", failedField.getBoolean(activity))

        controller.pause().stop().destroy()
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)

        assertFalse("outings timer must not fire after destroy", deadLinkField.getBoolean(activity))
        assertFalse("reopenPage must not run after destroy", failedField.getBoolean(activity))
    }

    @Test fun nearHomeEngineMismatchHandsOverBeforeLifecycleAndPageCreation() {
        startPocketWithHomes(addSecondNearVitro = true)
        HomeNetwork.read = { HomeNetwork(any = true, local = true, look = "net-2", which = 2L) }
        engine.drawsVitro = false
        engine.started = EngineSettings(emptyList(), 0f, false, "")
        var listenCalls = 0
        HomeNear.listen = { _, _ -> listenCalls++; {} }
        var restarts = 0
        PocketActivity.exit = { restarts++ }

        val controller = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.create().start().resume()

        assertEquals("onStart must not start discovery while handing over to restart", 0, listenCalls)
        assertTrue("wrong engine must not open a page before restart", engine.pages.isEmpty())
        assertFalse("restarting activity must not register as waiting under setup", PocketActivity.waits)

        ShadowLooper.idleMainLooper()
        assertEquals(1, restarts)
        controller.pause().stop().destroy()
    }
}
