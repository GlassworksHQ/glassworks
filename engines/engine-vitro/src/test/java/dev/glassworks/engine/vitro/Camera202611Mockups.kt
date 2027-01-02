/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/**
 * Renders two-way camera More Info on HA 2026.11.3 with only 2026.11's own strings (no 2026.12 camera-player keys),
 * for before/after pictures (`-PvitroMockupDir=<dir>`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Camera202611Mockups {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dir: String? = System.getProperty("vitro.mockupDir")

    @After fun cleanUp() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
        CameraTalkPage.resetForTests()
        HaText.useClasspathEnglish = true
        HaText.reset()
    }

    private fun install202611Strings() {
        val raw = JSONObject(javaClass.getResource("locale/strings-en.json")!!.readText())
        val map = HashMap<String, String>()
        for (k in raw.keys()) {
            if (k.startsWith("ui.components.camera-player.") || k.startsWith("ui.dialogs.camera_stream_info.")) continue
            map[k] = raw.getString(k)
        }
        HaText.useClasspathEnglish = false
        HaText.install("en", map)
    }

    private fun scene(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF28465E.toInt(), 0xFF142433.toInt()),
    )

    private fun save(view: View, name: String) {
        val out = File(dir!!).apply { mkdirs() }
        val w = activity.resources.displayMetrics.widthPixels
        val h = activity.resources.displayMetrics.heightPixels
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun cameraMoreInfoOn202611() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        install202611Strings()
        val id = "camera.front_door"
        val store = EntityStore()
        store.putLocal(EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to CameraStreamChoice.FEATURE_STREAM)))
        CameraKnowledge.of(store).forget()
        CameraKnowledge.of(store).ask(id, { it(true, JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc")).put("two_way_audio", true)) }) { _, _ -> }
        lateinit var stream: LiveCameraFeedTest.FakeStream
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun createForTalk(entityId: String) = LiveCameraFeedTest.FakeStream(CameraStreamKind.WEB_RTC, activity).also {
                it.view.background = scene()
                stream = it
            }
            override fun create(entityId: String, kind: CameraStreamKind) = createForTalk(entityId)
        }
        val ctx = VitroCardContext(
            haConfig = { JSONObject().put("version", "2026.11.3") },
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            cameraPlayers = CameraPlayers(CameraStreamKind.entries.associateWith { factory }),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        ctx.session.cameraTalk = CameraTalkPage(RecordingHost())
        val sheet = MoreInfoSheet(ctx) {}
        (activity.window.decorView as ViewGroup).addView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        // Connecting state (before first frame): on unpatched 2026.11 shows blank pill with dot!
        save(sheet, "camera-202611-connecting")

        // Playing with sound: shows controls (and badge on unpatched; clean controls without badge on patched).
        stream.sound.hasSound = true
        stream.frame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        save(sheet, "camera-202611-playing")

        // Tapping the badge if visible (on unpatched 2026.11 opens a blank CameraStreamInfo dialog).
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val badge = all(sheet).filterIsInstance<CameraStreamBadge>().firstOrNull { it.visibility == View.VISIBLE }
        if (badge != null) {
            badge.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            ShadowDialog.getLatestDialog()?.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)?.let {
                save(it, "camera-202611-badge-dialog")
            }
        }
    }
}
