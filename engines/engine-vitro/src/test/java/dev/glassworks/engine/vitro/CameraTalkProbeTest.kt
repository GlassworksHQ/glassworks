/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.DisplayCutout
import android.view.WindowInsets
import android.widget.ImageView
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.CameraPlayerOverlay
import dev.glassworks.engine.vitro.cards.CameraTalkRow
import dev.glassworks.engine.vitro.cards.CameraViewport
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The parity harness's microphone (#2880, [CameraTalkRow.probeMicrophone]): HA's side of a Talk case sends
 * `ha-camera-player`'s events (a WebRTC stream, the microphone's state); Vitro's side reports the same through the calls a
 * talking player makes, so its row draws Start, Stop with the spinner and Stop with the meter at a pinned level. Never
 * with a microphone: no permission, no Assist hand-over, no Talk player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class CameraTalkProbeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val id = "camera.front_door"
    private val original = AnimatorScale.reader

    /** A page host that fails the test if anything asks it for the microphone. */
    private val host = object : PageHost by RecordingHost() {
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = fail("asked for $permissions")
        override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit { fail("took the microphone from Assist"); return {} }
    }

    /** The parity fake's two-way camera: HLS only, so the sheet plays HLS and never opens a Talk player. */
    private val talkOnly = object : CameraStreamFactory {
        override val supportsTalk = true
        override fun createForTalk(entityId: String): CameraStream? = fail("opened a Talk player").let { null }
        override fun create(entityId: String, kind: CameraStreamKind): CameraStream? = null
    }

    @Before fun reducedMotion() { AnimatorScale.reader = { 0f } }
    @After fun restore() { AnimatorScale.reader = original }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun row() = all(camera("2026.12.0", true)).filterIsInstance<CameraTalkRow>().single()

    private fun camera(release: String, talk: Boolean): MoreInfoSheet {
        store.putLocal(EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to 2)))
        CameraKnowledge.of(store).ask(id, { reply ->
            reply(true, JSONObject().put("frontend_stream_types", JSONArray().put("hls")).put("two_way_audio", true))
        }) { _, _ -> }
        val ctx = VitroCardContext(
            haConfig = { JSONObject().put("version", release) }, callWs = { _, done -> done(false, null, null) },
            cameraPlayers = CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to talkOnly)),
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        if (talk) ctx.session.cameraTalk = CameraTalkPage(host)
        val handedOff = mutableListOf<String>()
        val sheet = MoreInfoSheet(ctx) {}.apply { if (talk) inFrontend = { _, _, reason -> handedOff += reason } }
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        assertEquals("Vitro draws the two-way camera's sheet", emptyList<String>(), handedOff)
        return sheet
    }

    @Test @Config(qualifiers = "w400dp-h820dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun portraitCameraControlsClearTheCutout() = cameraEdges(400, 820)

    @Test @Config(qualifiers = "w820dp-h400dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapeCameraControlsClearTheCutout() = cameraEdges(820, 400)

    @Test @Config(qualifiers = "w820dp-h400dp-land-tvdpi")
    fun cameraInsetsOnTv() = cameraEdges(820, 400)

    @Test @Config(qualifiers = "w820dp-h400dp-land-hdpi")
    fun cameraInsetsOnHdpi() = cameraEdges(820, 400)

    @Test @Config(qualifiers = "w820dp-h400dp-land-xhdpi")
    fun cameraInsetsOnXhdpi() = cameraEdges(820, 400)

    @Test @Config(qualifiers = "w820dp-h400dp-land-420dpi")
    fun cameraInsetsOn420dpi() = cameraEdges(820, 400)

    private fun cameraEdges(widthDp: Int, heightDp: Int) {
        val density = activity.resources.displayMetrics.density
        fun px(value: Int) = (value * density).toInt()
        val side = dev.glassworks.engine.vitro.ui.span(density, 0f, 4f)
        val w = px(widthDp)
        val h = px(heightDp)
        val cutout = DisplayCutout(Insets.of(32, 0, 44, 0), Rect(0, 100, 32, 154), null, Rect(w - 44, 120, w, 180), null)
        val insets = WindowInsets.Builder().setDisplayCutout(cutout)
            .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 24)).build()
        for (release in listOf("2026.12.0", "2027.1.0")) for (talk in listOf(false, true)) {
            val sheet = camera(release, talk)
            val views = all(sheet)
            val frame = views.single { it is CameraViewport } as ViewGroup
            val overlay = views.filterIsInstance<CameraPlayerOverlay>().single()
            val full = all(overlay).single { it.contentDescription == "Full screen" }
            val row = views.filterIsInstance<CameraTalkRow>().singleOrNull()
            val header = sheet.headerChromeView
            val jan = release == "2027.1.0"
            val right = if (jan) 44 else 0
            val bottom = if (jan) 24 else 0
            fun layout() {
                sheet.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                sheet.layout(0, 0, w, h)
            }
            sheet.dispatchApplyWindowInsets(insets)
            layout()
            for ((width, height) in listOf(1200 to 200, 200 to 1200)) {
                (frame as CameraViewport).picture(width, height, video = false)
                layout()
                val image = frame.getChildAt(0) as ImageView
                val name = "$release-$w-$width-" + if (talk) "talk" else "video"
                if (density == 1f) cameraPicture(sheet, image, width, height, name)
                assertEquals(name, w, image.width)
                assertEquals(name, frame.height, image.height)
                assertEquals(name, px(8) + right, frame.width - full.right)
                assertEquals(name, px(8) + if (talk) 0 else bottom, frame.height - full.bottom)
                assertEquals(name, side + right, header.paddingRight)
                assertEquals(name, side + if (jan) 32 else 0, header.paddingLeft)
                if (talk) {
                    requireNotNull(row)
                    assertEquals(name, px(72) + bottom, row.height)
                    assertEquals(name, px(16) + right, row.width - row.button.right)
                    assertEquals(name, (px(72) - px(40) + 1) / 2 + bottom, row.height - row.button.bottom)
                }
            }
            val top = px(64)
            val notch = DisplayCutout(Insets.of(0, top, 0, 0), null, Rect(w / 2 - 40, 0, w / 2 + 40, top), null, null)
            sheet.dispatchApplyWindowInsets(WindowInsets.Builder().setDisplayCutout(notch).build())
            layout()
            // The surface rounds its 48 dp margin. The child controls use whole pixels from ctx.px.
            val margin = Math.round(48f * density)
            assertEquals(if (jan) top else margin, sheet.surface.top)
            sheet.dispatchApplyWindowInsets(WindowInsets.Builder().build())
            layout()
            assertEquals(px(8), frame.width - full.right)
            assertEquals(side, header.paddingLeft)
            assertEquals(margin, sheet.surface.top)
            sheet.dismiss()
            idle()
        }
    }

    private fun cameraPicture(sheet: View, image: ImageView, w: Int, h: Int, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas = Canvas(picture)
        canvas.drawColor(0xff406683.toInt())
        paint.color = 0xff95c7cd.toInt()
        for (x in 0..w step 40) canvas.drawLine(x.toFloat(), 0f, x.toFloat(), h.toFloat(), paint)
        for (y in 0..h step 40) canvas.drawLine(0f, y.toFloat(), w.toFloat(), y.toFloat(), paint)
        paint.color = 0xffe4ad51.toInt()
        canvas.drawCircle(w / 2f, h / 2f, 70f, paint)
        image.setImageBitmap(picture)
        val result = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
        val screen = Canvas(result)
        sheet.draw(screen)
        paint.color = 0x99af2844.toInt()
        screen.drawRect(0f, 100f, 32f, 154f, paint)
        screen.drawRect(sheet.width - 44f, 120f, sheet.width.toFloat(), 180f, paint)
        screen.drawRect(0f, sheet.height - 24f, sheet.width.toFloat(), sheet.height.toFloat(), paint)
        val file = java.io.File(dir, "camera-$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun startIcon(row: CameraTalkRow) = (0 until row.button.childCount).map { row.button.getChildAt(it) }
        .single { it.visibility == View.VISIBLE && (it is HaSpinner || it is MdiIconView) }

    @Test fun theProbeDrawsEachMicrophoneStateOnAWebRtcStream() {
        val row = row()
        assertTrue(row.isShown)
        // HLS, as the fake plays it: HA's Start, disabled ("WebRTC only").
        assertEquals("Start talking", row.button.contentDescription)
        assertFalse(row.button.isEnabled)

        row.probeMicrophone(State.OFF, 0f)
        idle()
        assertEquals("Start talking", row.button.contentDescription)
        assertTrue("WebRTC: Start is enabled", row.button.isEnabled)
        assertFalse(row.waves.isShown)

        row.probeMicrophone(State.CONNECTING, 0f)
        idle()
        assertEquals("Stop talking", row.button.contentDescription)
        assertTrue(startIcon(row) is HaSpinner)
        assertFalse(row.waves.isShown)

        row.probeMicrophone(State.ON, .5f)
        idle()
        assertEquals("Stop talking", row.button.contentDescription)
        assertTrue(startIcon(row) is MdiIconView)
        assertTrue(row.waves.isShown)
        assertEquals("the meter at the pinned level", .5f, row.waves.alpha, 0f)

        row.probeMicrophone(State.OFF, 0f)
        idle()
        assertEquals("Start talking", row.button.contentDescription)
        assertFalse(row.waves.isShown)
    }

    @Test fun theProbeNeverReachesTheMicrophone() {
        val row = row()
        for (state in listOf(State.OFF, State.CONNECTING, State.ON, State.OFF)) {
            row.probeMicrophone(state, .5f)
            idle()
        }
        // The host fails the test on a permission request or an Assist hand-over, the factory on a Talk player.
        // Only Start and Stop's own taps reach CameraTalk, which no probe call makes.
        assertTrue(row.isShown)
    }
}
