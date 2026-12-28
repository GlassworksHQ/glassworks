/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.auth.HaAuth
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.SettingsNav
import dev.glassworks.manage.paneRow
import dev.glassworks.platform.AppBuild
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.MenuFixture
import dev.glassworks.settings.PaneFixtures
import dev.glassworks.settings.PinLock
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.OfflineText
import dev.glassworks.setup.SetupEyes
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.WifiSetupStatus
import dev.glassworks.timers.TimerDoneView
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * #2664: Android 8.1 (API 27) now renders real Inter via Typeface.Builder(File) instead of sans-serif.
 * Verify that setup, settings, PIN pad, timers, and the connecting screen still fit cleanly without
 * clipping or worse wrapping at the NSPanel Pro 120's 750x1334 portrait geometry on API 27.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class, qualifiers = Mockup.PORTRAIT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterApi27ScreensTest {
    @get:Rule val lightInPlace = LightInPlace()

    private val app get() = RuntimeEnvironment.getApplication()
    private val panes by lazy { PaneFixtures(app) }

    @Before fun setUp() {
        Mockup.interFromSources()
        KioskPrefs(app).apply {
            urlSetting = "http://homeassistant.local:8123/lovelace/panel"
            zoom = 1.25f
        }
    }

    @After fun tearDown() {
        TimerBoard.reset()
        panes.shutdown()
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun save(name: String, v: View) {
        if (Mockup.dir != null) Mockup.save("api27-$name", v, W, H)
    }

    @Test
    fun setupFitsOnApi27Portrait() {
        val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi")
        val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
        val steps = listOf(
            "wifi" to SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = offline, haUrl = null, haSource = "", panelIp = null, signedIn = false),
            "ha" to SetupOverlay.Model(step = SetupFlow.HA, done = setOf(SetupFlow.WIFI), wifi = online, haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = false),
            "signin" to SetupOverlay.Model(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI, SetupFlow.HA), wifi = online, haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = false),
        )
        for ((name, model) in steps) {
            val a = Mockup.activity()
            val s = SetupOverlay(a, TestFrames.tablet(a))
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            s.render(model)
            Mockup.idle()
            Mockup.layout(s, W, H)
            SetupEyes.assertWhole("api27-setup-$name", s, W, H)
            save("setup-$name", s)
        }
    }

    @Test
    fun settingsFitOnApi27Portrait() {
        val frame = AqaraS1Plus()
        val running = panes.all()
        val radio = radioDefinition(app, FixedReadout(null, running = true))
        val defs = KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)
            .map { if (it.id == "radio") radio else it }
        val byId = running.associateBy { it.id }
        fun model() = MenuFixture.model(
            app, radio, volume = MenuFixture.volume(),
            status = "screen on · presence near · voice=idle",
            wifi = MenuFixture.network(), panes = defs, running = { byId[it] },
            device = frame.deviceSection(app) { byId[it] },
        ).copy(frame = "NSPanel Pro 120")

        val f = ManageFixture()
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.reload = ::model
        o.overview = KioskSettingsOverlay.Overview({
            val m = model()
            f.status.copy(
                frame = "NSPanel Pro 120", version = "0.4.3",
                panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) },
                sections = m.sections,
            )
        }, f.actions)
        o.show(model())
        Mockup.idle()

        Mockup.assertFits("api27-settings", o)
        for (id in listOf(SettingsNav.OVERVIEW) + model().sections.map { it.id }) {
            o.previewSection(id)
            Mockup.assertFits("api27-settings-$id", o)
        }
        o.previewSection("screen")
        o.previewEdit("Turn off when idle")
        Mockup.assertFits("api27-settings-idle-picker", o)
        o.back()
        o.previewSection("dashboard")
        o.previewEdit("Home Assistant")
        Mockup.assertFits("api27-settings-address", o)
    }

    @Test
    fun pinPadFitsOnApi27Portrait() {
        val lock = PinLock(app.getSharedPreferences("kiosk", Context.MODE_PRIVATE), elapsed = { 1_000_000L })
        lock.set("2580")
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        fun model() = MenuFixture.model(
            o.context, radioDefinition(o.context, FixedReadout(null, running = true)),
            pin = lock, panelIp = { "192.0.2.40" },
        )
        o.lock = lock
        o.reload = ::model
        o.show(model())
        Mockup.idle()

        val dp = app.resources.displayMetrics.density
        Mockup.layout(o, W, H)
        save("pin-enter", o)
        val pad = o.previewPad()!!
        for (v in views(pad).filter { it.isShown && (it is TextView || it.contentDescription != null) }) {
            val r = Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
            assertTrue("pin-enter: ${(v as? TextView)?.text} at $r in ${W}x$H", r.left >= 0 && r.top >= 0 && r.right <= W && r.bottom <= H)
            if (v is TextView && v.text.isNotEmpty()) Mockup.assertFullText(v)
        }
        val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
        assertEquals(10, keys.size)
        assertTrue("keys >= 48dp", keys.all { minOf(it.width, it.height) >= 48 * dp })
        fun at(v: View) = Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
        val buttons = views(pad).filter { it.isShown && it.isClickable && it is TextView && it.text.length > 1 }.toList()
        for (b in buttons) for (k in keys) {
            assertFalse("overlap between ${(b as TextView).text} and ${k.text}", Rect.intersects(at(b), at(k)))
        }

        // Also check the choose-PIN state.
        lock.clear()
        val o2 = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o2.lock = lock
        o2.reload = ::model
        o2.show(model())
        o2.previewSection(CoreSettings.SECURITY)
        o2.previewEdit("Settings PIN")
        Mockup.idle()
        Mockup.layout(o2, W, H)
        save("pin-choose", o2)
        val pad2 = o2.previewPad()!!
        for (v in views(pad2).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
            Mockup.assertFullText(v)
        }
    }

    @Test
    fun timersFitOnApi27Portrait() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            val a = Mockup.activity()
            a.getSharedPreferences("timers", Context.MODE_PRIVATE).edit().clear().commit()
            val root = FrameLayout(a)
            val timers = TimerOverlay(a)
            root.addView(timers, timers.layoutParams())
            a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
            TimerBoard.update(listOf(
                TimerBoard.Entry("p", "Pasta", 600, 492, true),
                TimerBoard.Entry("e", "Eggs", 420, 220, true),
            ))
            timers.refresh()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            Mockup.layout(root, W, H)
            save("timers-running", root)
            for (v in views(timers).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotBlank() }) {
                val r = Rect(0, 0, v.width, v.height).also { root.offsetDescendantRectToMyCoords(v, it) }
                assertTrue("timer running text '${v.text}' in bounds $r", r.left >= 0 && r.top >= 0 && r.right <= W && r.bottom <= H)
                Mockup.assertFullText(v)
            }

            // Timer done view.
            TimerBoard.reset()
            val doneRoot = Mockup.show(FrameLayout(Mockup.activity()))
            val done = TimerDoneView(doneRoot.context).apply { touch = true }
            doneRoot.addView(done, FrameLayout.LayoutParams(-1, -1))
            TimerBoard.update(listOf(
                TimerBoard.Entry("l", "Laundry in the basement washer", 2700, 0, true),
                TimerBoard.Entry("p", "Pasta", 600, 491, true),
            ))
            TimerBoard.finished("Laundry in the basement washer")
            TimerBoard.update(listOf(TimerBoard.Entry("p", "Pasta", 600, 491, true)))
            done.refresh()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            Mockup.layout(doneRoot, W, H)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            Mockup.layout(doneRoot, W, H)
            Mockup.assertFits("api27-timers-done", done)
        } finally {
            ShadowChoreographer.setPaused(false)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        }
    }

    @Test
    fun connectingScreenFitsOnApi27Portrait() {
        val states = listOf(
            "connecting" to LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"),
            "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 15_000L),
            "denied" to LoadingOverlay.State.Offline(
                title = HaAuth.deniedTitle(),
                detail = HaAuth.deniedMessage("User is not active"),
                action = HaAuth.deniedRetry(),
                secondaryAction = HaAuth.deniedSwitchAccount(),
            ),
        )
        for ((name, state) in states) {
            val a = Mockup.activity()
            val o = LoadingOverlay(a, scaleFloor = 1.5f)
            a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
            o.show(state)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            o.previewPhase(0.3f)
            Mockup.layout(o, W, H)
            Mockup.label(o, o.lineText).onPreDraw()
            val word = Mockup.label(o, LoadingOverlay.WORDMARK)
            val line = Mockup.label(o, o.lineText)
            assertEquals("NSPanel Pro 120 wordmark size", 69f, word.textSize, 0f)
            assertTrue("$name wordmark in bounds", word.left >= 0 && word.right <= W && word.top >= 0 && word.bottom <= H)
            assertTrue("$name line in bounds", line.left >= 0 && line.right <= W && line.top >= 0 && line.bottom <= H)
            assertTrue("$name line below wordmark", line.top >= word.bottom)
            if (name == "unreachable") {
                val rendered = line.text.toString()
                assertTrue("unreachable broke cleanly at dot or fits on one line: $rendered", rendered.contains('\n') || line.layout.lineCount == 1)
                assertEquals("unreachable not ellipsized", 0, (0 until line.layout.lineCount).sumOf { line.layout.getEllipsisCount(it) })
            }
            if (Mockup.dir != null) {
                val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                o.draw(Canvas(b))
                val out = File(Mockup.dir!!).apply { mkdirs() }
                File(out, "api27-connecting-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    private companion object {
        const val W = 750
        const val H = 1334
    }
}
