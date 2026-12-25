/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.PanelExtensions
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.settingsOrder
import dev.glassworks.secrets.SecretStore
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.shard.ShardStatus
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import javax.crypto.KeyGenerator

/**
 * The Gestures shard (#3919) as this build runs it, from a touch on the screen to the view it shows: Core's recognizer
 * and host, and the shard's own code. The other builds run the same two, with a package between them.
 *
 * [settingsPage] draws its settings: ./gradlew :glassworks-core:testPlayUnitTest --tests '*BuiltInGesturesTest*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi-finger")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BuiltInGesturesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("shard_gestures", Context.MODE_PRIVATE)
    private val sent = ArrayList<String>()
    private val shown = ArrayList<String>()
    private val screen = object : ShardPanel.Screen {
        override val on = true
        override val near = false
        override val hasPresence = false
        override fun addListener(l: () -> Unit) {}
        override fun removeListener(l: () -> Unit) {}
        override fun wakeFor(reason: String) = true
        override fun endWake(reason: String) {}
    }
    private val page = object : PanelExtensions.Page {
        override var url: String? = "$HOME/lovelace/0"
        override fun show(url: String): Boolean {
            shown += url.removePrefix(HOME)
            this.url = url
            panel.locationChanged(url)
            return true
        }
        override fun startVoice() = false
    }
    private val panel: ShardPanel = ShardPanel(screen, { "idle" }, { it?.startsWith(HOME) == true }, { listOf("dashboard-admin") }).also {
        it.page = page
        it.covered = { false }
    }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var pane: ShardPane

    @Before fun start() {
        Language.reset()
        for (f in listOf(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND)) {
            shadowOf(app.packageManager).setSystemFeature(f, true)
        }
        prefs.edit().clear().commit()
        val built = BuiltInShards.named("gestures")!!
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
        val services = ShardServices(app, { identity }, {}, {}, { _, type -> sent += type }, {}, {}, panel = panel)
        pane = ShardPane(
            RunningShard(built.id, built.make(), javaClass.classLoader!!, null, built.name, built.uses, ShardAssetFiles.NONE),
            ShardCatalog.resources(built.id, built.words), prefs, File(app.filesDir, "gestures"),
            ShardSecrets(built.id, app.getSharedPreferences("secrets", Context.MODE_PRIVATE), SecretStore { key }), services,
        )
        set("two_finger_swipe_left", "next")
        set("top_right_triple_tap", "view")
        set("view_top_right_triple_tap", "/dashboard-admin/0")
        set("views", "[\"/lovelace/0\",\"/lovelace/kitchen\"]")
        pane.start()
        idle()
    }

    @After fun stop() {
        pane.stop()
        Language.reset()
    }

    private fun set(key: String, value: String) = prefs.edit().putString(key, value).commit()
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun touch(action: Int, downAt: Long, vararg xs: Float, y: Float) {
        val ids = Array(xs.size) { n -> MotionEvent.PointerProperties().apply { id = n } }
        val at = Array(xs.size) { n -> MotionEvent.PointerCoords().apply { x = xs[n]; this.y = y; pressure = 1f; size = 1f } }
        val ev = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, xs.size, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0)
        panel.touched(ev, { TouchGestures.Area(1280, 800, 1f) }, dashboard = true)
        ev.recycle()
    }

    private fun swipeLeft() {
        val at = SystemClock.uptimeMillis()
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        touch(MotionEvent.ACTION_DOWN, at, 700f, y = 400f)
        touch(MotionEvent.ACTION_POINTER_DOWN or second, at, 700f, 820f, y = 400f)
        for (n in 1..4) { idle(50); touch(MotionEvent.ACTION_MOVE, at, 700f - 50 * n, 820f - 50 * n, y = 400f) }
        touch(MotionEvent.ACTION_POINTER_UP or second, at, 500f, 620f, y = 400f)
        touch(MotionEvent.ACTION_UP, at, 500f, y = 400f)
        idle(200)
    }

    @Test fun `swipes flip through the views as fast as a person makes them, and each tells Home Assistant`() {
        repeat(20) { swipeLeft() }
        assertEquals(List(20) { if (it % 2 == 0) "/lovelace/kitchen" else "/lovelace/0" }, shown)
        assertEquals(List(20) { "two_finger_swipe_left" }, sent)
    }

    @Test fun `three taps in a corner show the hidden view, and a wrong path says so on the Shards page`() {
        fun taps() {
            repeat(3) {
                val at = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, at, 1270f, y = 10f)
                idle(50)
                touch(MotionEvent.ACTION_UP, at, 1270f, y = 10f)
                idle(150)
            }
            idle(2_000)
        }
        taps()
        assertEquals(listOf("/dashboard-admin/0"), shown)
        assertNull(pane.statusLine)
        page.url = "$HOME/lovelace/0"
        panel.locationChanged(page.url)
        set("view_top_right_triple_tap", "/dashboard-typo/0")
        taps()
        assertEquals(1, shown.size)
        assertEquals(ShardStatus.State.PROBLEM, pane.statusLine?.state)
        assertEquals("Couldn’t show /dashboard-typo/0. Check the path.", pane.statusLine?.text)
    }

    @Test fun settingsPage() {
        val dir = System.getProperty("s1.mockupDir")
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val inter = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { inter.readBytes() }
        prefs.edit().putBoolean("sequence", true).commit()
        for (language in listOf("de", "en")) { // each change draws the settings again
            Language.setProfile(language)
            idle(100)
            val section = pane.section()!!
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val o = KioskSettingsOverlay(activity)
            activity.setContentView(o, ViewGroup.LayoutParams(-1, -1))
            o.show(KioskSettingsOverlay.Model(settingsOrder(mapOf(SettingsPlace.SHARDS to section), emptyList()), "1.3.0", emptySet()))
            o.previewSection(section.id)
            idle(2_000)
            for ((name, h) in listOf("" to 800, "-tall" to 2_600)) {
                o.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                o.layout(0, 0, 1280, h)
                val b = Bitmap.createBitmap(1280, h, Bitmap.Config.ARGB_8888)
                o.draw(Canvas(b))
                File(File(dir!!).apply { mkdirs() }, "gestures-settings-$language$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    private companion object {
        const val HOME = "http://homeassistant.local:8123"
    }
}
