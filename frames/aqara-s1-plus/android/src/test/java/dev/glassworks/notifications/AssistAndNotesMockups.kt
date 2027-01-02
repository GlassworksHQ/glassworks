/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.VoiceOverlay
import dev.glassworks.assist.VoiceUi
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.settingsOrder
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Setting
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shards.RunningShard
import dev.glassworks.shards.ShardCatalog
import dev.glassworks.shards.ShardEntityList
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardOverlays
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardServices
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Mockup
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Assist and notifications where there's little room: a square panel, the largest text, long words. Illustrative words. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*AssistAndNotesMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistAndNotesMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
        // Assist's lamp asks for the next frame in each one.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() = Language.reset()

    /** A dashboard of plain cards. */
    private fun home(): FrameLayout {
        val a = Mockup.activity()
        @Suppress("DEPRECATION")
        a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        val root = object : FrameLayout(a) {
            override fun dispatchDraw(c: Canvas) {
                c.drawColor(Color.rgb(228, 228, 230))
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(240, 240, 241) }
                val step = height / 3f
                for (x in 0..(width / step).toInt()) for (y in 0..2) c.drawRoundRect(x * step + 12, y * step + 12, (x + 1) * step - 4, (y + 1) * step - 4, 14f, 14f, p)
                super.dispatchDraw(c)
            }
        }
        root.setWillNotDraw(false)
        // The size it's drawn at, or the window's own layouts, without the bars' height, would take turns with it.
        a.setContentView(root, a.resources.displayMetrics.let { ViewGroup.LayoutParams(it.widthPixels, it.heightPixels) })
        return root
    }

    private fun save(name: String, root: View) {
        val m = root.resources.displayMetrics
        repeat(2) { Mockup.layout(root, m.widthPixels, m.heightPixels); Mockup.idle() }
        root.viewTreeObserver.dispatchOnPreDraw()
        Mockup.save(name, root, m.widthPixels, m.heightPixels)
    }

    private val hub = NotificationsHub()
    private val center = NotificationCenter(
        NotificationStore({ 0L }),
        object : NotificationOutputs {
            override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                hub.publish(NotificationsHub.State(cards, page, list))
            override fun wake(overNight: Boolean) {}
            override fun play(sound: Sound, critical: Boolean) {}
        }, {}, { false }, { "http://homeassistant.local:8123" }, { 0L }, { _, _ -> CompletableFuture<Unit>() },
    ).also { hub.attach(it) }

    private fun notes(root: FrameLayout, images: NotificationImages? = null) = NotificationOverlay(root.context, hub, images, { 0L }).apply {
        theme = { Themes.pick("glassworks/dark") }
        root.addView(this, FrameLayout.LayoutParams(-1, -1))
        dispatchWindowVisibilityChanged(View.VISIBLE)
        hub.addListener { update(it) }
    }

    private fun assist(name: String, language: String, heard: String, reply: String) {
        Language.setProfile(language)
        val root = home()
        val voice = VoiceOverlay(root.context).apply { theme = { Themes.pick("glassworks/dark") }; onCancel = {} }
        root.addView(voice, FrameLayout.LayoutParams(-1, -1))
        voice.update(VoiceUi("speaking", heard = heard, reply = reply, seq = 1), enabled = true)
        val m = root.resources.displayMetrics
        repeat(4) { Mockup.layout(root, m.widthPixels, m.heightPixels); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }
        Mockup.save(name, root, m.widthPixels, m.heightPixels)
    }

    private val german = "Die Lichter im Wohnzimmer sind aus und die Haustür ist abgeschlossen. Der Thermostat steht auf 21 Grad, die Waschmaschine ist in " +
        "25 Minuten fertig und morgen wird es sonnig bei 18 Grad."
    private val portuguese = "As luzes da sala estão apagadas e a porta da frente está trancada. O termostato está em 21 graus, a máquina de lavar termina em " +
        "25 minutos e amanhã será um dia de sol com 18 graus."

    @Test @Config(fontScale = 2f) fun assistSquare() = assist("assist-480", "de", "Was ist gerade im Haus los?", german)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi", fontScale = 2f) fun assistPhone() = assist("assist-phone", "pt-BR", "O que está acontecendo na casa?", portuguese)

    private fun half(name: String) {
        Language.setProfile("de")
        val root = home()
        notes(root).capturePage = { done ->
            val m = root.resources.displayMetrics
            Mockup.layout(root, m.widthPixels, m.heightPixels)
            done(Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) })
        }
        center.handle("m", "Türklingel am Seiteneingang", """{"url":"/dashboard-door/0","timeout":90,"size":"half"}""")
        save(name, root)
    }

    @Test fun halfView() = half("half-100")
    @Test @Config(fontScale = 2f) fun halfViewLargeText() = half("half-200")

    @Test @Config(fontScale = 2f) fun list() {
        Language.setProfile("de")
        val root = home()
        val o = notes(root)
        center.handle("Seit 20 Minuten.", "Garage offen", "")
        center.handle("Die Kamera an der Veranda hat eine Lieferung erkannt.", "Paket an der Haustür", "")
        o.openList()
        save("list-200", root)
    }

    @Test fun pictureTimesOut() {
        val root = home()
        val images = HaImages({ "http://homeassistant.local:8123" }, { "made-up" }, { _, _, _ -> throw java.net.SocketTimeoutException("timeout") })
        notes(root, images)
        center.handle("A parcel was left by the door.", "Front porch", """{"image":"/api/camera_proxy/camera.porch","actions":[{"action":"a","title":"Open gate"}]}""")
        repeat(20) { Thread.sleep(20); Mockup.idle() }
        save("picture", root)
    }

    private fun shard(overlays: ShardOverlays, rows: List<Setting>, entities: List<Pair<String, String>> = emptyList(), start: (ShardContext) -> Unit = {}): ShardPane {
        val id = "intercom"
        val secrets = ShardSecrets(id, app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE),
            dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } }))
        val shard = object : Shard {
            override fun start(context: ShardContext) { context.settings.show(rows); start(context) }
            override fun stop() {}
            override fun entities() = emptyList<dev.glassworks.esphome.ApiEntity>()
        }
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "mockup", "Example", "Test", 0)
        return ShardPane(
            RunningShard(id, shard, javaClass.classLoader!!, null, "Intercom", listOf("network")), ShardCatalog(id, mapOf("en" to emptyMap())),
            app.getSharedPreferences(ShardHost.prefsName(id), Context.MODE_PRIVATE), Files.createTempDirectory("mockup").toFile(), secrets,
            ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, entities = ShardEntityList({ entities }, inBackground = { it.run() }), overlays = overlays),
        ).also { it.start(); Mockup.idle() }
    }

    /** A notification is up when another panel asks to pair: its code has to be seen. */
    @Test @Config(fontScale = 2f) fun pairingUnderANotification() {
        val root = home()
        val layer = FrameLayout(root.context).also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        val overlays = ShardOverlays().apply { theme = { Themes.pick("glassworks/dark") }; attach(layer, { false }, {}) }
        val o = notes(root)
        o.onOccupied = { column, dock, live -> overlays.keepClear(column, dock, live) }
        connect(overlays, o)
        center.handle("It has been open for 20 minutes. Rain is expected within the hour, so close it before you leave the house.", "The garage door is open",
            """{"actions":[{"action":"a","title":"Close it"}]}""")
        val m = root.resources.displayMetrics
        Mockup.layout(root, m.widthPixels, m.heightPixels)
        shard(overlays, emptyList()) { c ->
            val t = c.theme
            c.overlays.show(android.widget.LinearLayout(app).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(t.title(app, "Pair with Kitchen?"))
                addView(t.body(app, "Both panels show the same code: 482 917"))
                addView(t.button(app, "Confirm", dev.glassworks.shard.ButtonKind.PRIMARY), android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
            }, OverlayOptions(60_000))
        }
        repeat(3) { Mockup.layout(root, m.widthPixels, m.heightPixels); Mockup.idle() }
        save("pairing", root)
    }

    /** What the apps do; by name, so that this also draws the time before it was there. */
    private fun connect(overlays: ShardOverlays, o: NotificationOverlay) {
        val room = NotificationOverlay::class.java.methods.firstOrNull { it.name == "room" } ?: return
        overlays.javaClass.getMethod("setOnRoom", kotlin.jvm.functions.Function1::class.java).invoke(overlays, { s: android.util.Size? -> room.invoke(o, s, false); Unit })
    }

    /** 60 media players, two of them with one name. */
    @Test fun aLongListOfEntities() {
        val players = listOf("media_player.bedroom_sonos" to "Bedroom", "media_player.bedroom_tv" to "Bedroom") + (1..60).map { "media_player.room_$it" to "Speaker in room $it" }
        val section = shard(ShardOverlays(), listOf(Setting.EntityPicker("players", "Media players", "Opens for these", listOf("media_player"), multiple = true)), players).section()!!
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val core = CoreSettings(KioskPrefs(app), "1.3.0", status = { "" }, deviceSettings = null, licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
            hardware = ScreenHardware.of(AqaraS1Plus(), emptyList(), app))
        o.show(KioskSettingsOverlay.Model(settingsOrder(core.sections(), emptyList()) + section, "1.3.0", emptySet()))
        o.previewSection(section.id)
        Mockup.idle()
        generateSequence(Mockup.label(o, "Add an entity") as View) { it.parent as? View }.firstOrNull { it.hasOnClickListeners() }?.performClick()
        Mockup.idle()
        Mockup.save("entities", o, 480, 480)
    }

    /** A remote's focus on a card's button. */
    @Test fun focus() {
        val root = home()
        val o = notes(root)
        center.handle("Unlocked for 20 minutes.", "Front door", """{"actions":[{"action":"lock","title":"Lock"}]}""")
        Mockup.layout(root, 480, 480)
        fun find(v: View): TextView? = if (v is TextView && v.text.toString() == "Lock") v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        find(o)!!.let { it.isFocusableInTouchMode = true; it.requestFocus() } // the test's window stays in touch mode
        save("focus", root)
    }
}
