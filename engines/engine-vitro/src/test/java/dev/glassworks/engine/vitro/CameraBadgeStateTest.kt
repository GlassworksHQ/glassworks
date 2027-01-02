/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.MJPEG
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.camera.PlannedStream
import dev.glassworks.engine.vitro.cards.CameraPlayerOverlay
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** ha-camera-stream-badge and ha-camera-stream's status at 20261125.5 (HA #56270): whether the camera is live. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraBadgeStateTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun restoreStrings() {
        HaText.useClasspathEnglish = true
        HaText.reset()
    }

    private fun ctx(version: String? = null): VitroCardContext = VitroCardContext(
        haConfig = { JSONObject().apply { version?.let { put("version", it) } } },
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun badge(version: String? = null): CameraStreamBadge = CameraStreamBadge(ctx(version)) { null }

    /**
     * HA 2026.11 (`more-info-camera.ts`, frontend 20261028.4) mounted `<ha-camera-stream controls>` with no
     * `ha-camera-player`: no stream badge, no connection details dialog and no zoom or hint.
     */
    @Test
    fun before2026_12ThereIsNoBadgeNoStreamInfoAndNoZoom() {
        val b = badge("2026.11.3")
        assertEquals(View.GONE, b.visibility)
        assertFalse(b.isClickable)
        assertFalse(b.isFocusable)
        b.update(CameraStatus(HLS, connecting = false))
        assertEquals(View.GONE, b.visibility)
        b.performClick()
        assertNull("2026.11 never opens CameraStreamInfo", ShadowDialog.getLatestDialog())

        val c = ctx("2026.11.3")
        val poster = View(activity)
        val stream = View(activity)
        var muted = false
        var full = false
        val overlay = CameraPlayerOverlay(c, b, poster, stream, { 0f }, { muted = it }, { full = it })
        overlay.picture(640, 360)
        overlay.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, 640, 360)
        overlay.zoomMiddle()
        assertEquals(1f, stream.scaleX, 0f)
        // A scroll wheel shows no zoom hint and does not zoom.
        val scroll = MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_SCROLL, 100f, 100f, 0)
        assertFalse(overlay.dispatchGenericMotionEvent(scroll))
        scroll.recycle()
        assertEquals(1f, stream.scaleX, 0f)
        // Two taps toggle controls without zooming.
        for (t in listOf(10L, 60L)) {
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
            val up = MotionEvent.obtain(t, t + 10L, MotionEvent.ACTION_UP, 100f, 100f, 0)
            overlay.onTouchEvent(down)
            overlay.onTouchEvent(up)
            down.recycle()
            up.recycle()
        }
        assertEquals(1f, stream.scaleX, 0f)
        assertFalse(muted)
        assertFalse(full)
    }

    /**
     * Controls kept on purpose on 2026.11 (mute/unmute and fullscreen) take HA's own localized words from keys
     * present in 2026.11 when `ui.components.camera-player.*` are absent.
     */
    @Test
    fun controlsOn2026_11UseHasOwnLocalizedWordsWithout2026_12Strings() {
        fun install202611(lang: String) {
            val raw = JSONObject(javaClass.getResource("locale/strings-$lang.json")!!.readText())
            val map = HashMap<String, String>()
            for (k in raw.keys()) {
                if (k.startsWith("ui.components.camera-player.") || k.startsWith("ui.dialogs.camera_stream_info.")) continue
                map[k] = raw.getString(k)
            }
            HaText.useClasspathEnglish = false
            HaText.install(lang, map)
        }
        fun descriptions(root: ViewGroup): List<String> = (0 until root.childCount).mapNotNull { root.getChildAt(it).contentDescription?.toString() }

        for ((lang, mute, unmute, enterFull, exitFull) in listOf(
            arrayOf("en", "Mute", "Volume unmute", "Enter fullscreen", "Exit fullscreen"),
            arrayOf("de", "Stummschalten", "Stummschaltung aufheben", "Vollbildmodus aktivieren", "Vollbildmodus beenden"),
        )) {
            install202611(lang)
            val c = ctx("2026.11.3")
            val b = CameraStreamBadge(c) { null }
            val overlay = CameraPlayerOverlay(c, b, View(activity), View(activity), { 0f }, {}, {})
            overlay.hasSound(true)
            assertEquals("$lang initial controls", setOf(mute, enterFull), descriptions(overlay).toSet())
            overlay.getChildAt(1).performClick() // sound -> mute
            overlay.setFullscreen(true)
            assertEquals("$lang toggled controls", setOf(unmute, exitFull), descriptions(overlay).toSet())
            assertTrue("$lang no blank labels", descriptions(overlay).all { it.isNotEmpty() })
        }
    }

    /**
     * `live`, which the device parity harness waits on (CameraTalkStep): false while the stream connects, is unavailable
     * or disconnected, true once it plays, on 2026.12's badge and on the protocol badge an older release draws.
     */
    @Test
    fun liveSaysTheStreamPlaysOnEveryReleasesBadge() {
        for (version in listOf("2026.11.3", "2026.12.2")) {
            val b = badge(version)
            b.update(CameraStatus(WEB_RTC, connecting = true))
            assertEquals("$version: connecting", false, b.live)
            b.update(CameraStatus(WEB_RTC, connecting = false))
            assertEquals("$version: playing", true, b.live)
            b.update(CameraStatus(MJPEG, connecting = false, upgrading = HLS))
            assertEquals("$version: playing while an upgrade loads", true, b.live)
            b.update(CameraStatus(null, connecting = false))
            assertEquals("$version: no stream yet", false, b.live)
        }
        val b = badge("2026.12.2")
        b.update(CameraStatus(connecting = false, unavailable = true))
        assertEquals("unavailable", false, b.live)
        b.update(CameraStatus(connecting = false, disconnected = "home_assistant"))
        assertEquals("disconnected", false, b.live)
    }

    /** `connection`: disconnected over unavailable over connecting (or no stream type yet) over live. */
    @Test
    fun theBadgeSaysWhetherTheStreamIsLive() {
        assertEquals("live", CameraStatus(HLS, connecting = false).connection)
        assertEquals("live", CameraStatus(MJPEG, connecting = false, upgrading = HLS).connection)
        assertEquals("connecting", CameraStatus(HLS, connecting = true).connection)
        assertEquals("connecting", CameraStatus(null, connecting = false).connection)
        assertEquals("unavailable", CameraStatus(connecting = false, unavailable = true).connection)
        assertEquals("disconnected", CameraStatus(connecting = false, unavailable = true, disconnected = "home_assistant").connection)
        assertEquals("disconnected", CameraStatus(connecting = false, disconnected = "stream_failed").connection)
    }

    /** `_computeStatus`: Home Assistant gone (unless WebRTC plays on without it), then unavailable, then WebRTC alone failed. */
    @Test
    fun theStatusFollowsTheConnectionAndTheCamera() {
        val hls = listOf(PlannedStream(HLS, true))
        assertEquals(CameraStatus(HLS, connecting = true), CameraStatus.of(hls, emptyMap(), null))
        assertEquals(CameraStatus(connecting = false, unavailable = true), CameraStatus.of(hls, emptyMap(), null, unavailable = true))
        assertEquals(CameraStatus(connecting = false, disconnected = "home_assistant"), CameraStatus.of(hls, emptyMap(), null, connected = false))
        assertEquals(CameraStatus(connecting = false, unavailable = true, disconnected = "home_assistant"),
            CameraStatus.of(hls, emptyMap(), null, unavailable = true, connected = false))
        assertEquals(CameraStatus(connecting = false, disconnected = "stream_failed"),
            CameraStatus.of(listOf(PlannedStream(WEB_RTC, true)), emptyMap(), null, webRtcFailed = true))
    }

    /** The dot's color in each state, as HA's badge computes it (camera-badge.json, camera-talk-oracle.mjs --badge). */
    @Test
    fun theDotTakesHasColorForEachState() {
        val rows = JSONArray(java.io.File("src/test/resources/dev/glassworks/engine/vitro/camera-badge.json").readText())
        val b = badge()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optBoolean("dark", true).not()) continue
            val type = row.optString("type").takeIf { !row.isNull("type") }?.let { t ->
                dev.glassworks.engine.vitro.camera.CameraStreamKind.entries.single { it.name.equals(t, ignoreCase = true) }
            }
            b.update(CameraStatus(type, connecting = type == null && !row.has("unavailable") && !row.has("disconnected"),
                unavailable = row.optBoolean("unavailable"), disconnected = row.optString("disconnected").ifEmpty { null }))
            val dot = (b.getChildAt(0).background as android.graphics.drawable.GradientDrawable).color?.defaultColor
            assertEquals("$row", requireNotNull(dev.glassworks.engine.vitro.theme.ThemeResolver.parseColor(row.getString("color"))), dot)
            assertEquals("$row", row.getString("label"), b.contentDescription)
        }
    }

    /**
     * The badge reads the state, not the protocol, and stays over the picture without the controls only while the
     * stream isn't live: an upgrade in the background no longer keeps it.
     */
    @Test
    fun theBadgeShowsTheStateAndStaysOnlyWhileNotLive() {
        val b = badge()
        b.captureHold = true // the controls hidden through every change, so the badge's own rule is what shows
        fun label() = (0 until b.childCount).map { b.getChildAt(it) }.filterIsInstance<TextView>().single().text.toString()
        for ((status, text, shown) in listOf(
            Triple(CameraStatus(HLS, connecting = false), "Live", 0f),
            Triple(CameraStatus(MJPEG, connecting = false, upgrading = HLS), "Live", 0f),
            Triple(CameraStatus(HLS, connecting = true), "Connecting", 1f),
            Triple(CameraStatus(connecting = false, unavailable = true), "Unavailable", 1f),
            Triple(CameraStatus(connecting = false, disconnected = "home_assistant"), "Disconnected", 1f),
        )) {
            b.update(status)
            assertEquals("$status", text, label())
            assertEquals("$status", text, b.contentDescription)
            assertEquals("$status kept over the picture", shown, b.alpha)
        }
    }
}
