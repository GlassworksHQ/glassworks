/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.MJPEG
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.camera.PlannedStream
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** ha-camera-stream-badge and ha-camera-stream's status at 20261125.5 (HA #56270): whether the camera is live. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraBadgeStateTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun badge(version: String? = null): CameraStreamBadge {
        val ctx = VitroCardContext(
            haConfig = { JSONObject().apply { version?.let { put("version", it) } } },
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return CameraStreamBadge(ctx) { null }
    }

    /**
     * Before 2026.12 (HaChange.CAMERA_STREAM_STATE) the badge names the protocol in use and, while a faster one loads,
     * that one after a spinner, and the upgrade keeps it over the picture: 20261125.1's badge, as 2026.11 draws it.
     */
    @Test
    fun aBadgeBefore2026_12NamesTheProtocolAndItsUpgrade() {
        fun shown(b: CameraStreamBadge): List<String> {
            val out = ArrayList<String>()
            fun walk(v: android.view.View) {
                if (v.visibility != android.view.View.VISIBLE) return
                if (v is TextView) out += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(b)
            return out
        }
        for ((version, upgrading, live) in listOf(
            Triple("2026.11.3", listOf("MJPEG", "HLS"), listOf("HLS")),
            Triple("2026.12.2", listOf("Live"), listOf("Live")),
        )) {
            val b = badge(version)
            b.captureHold = true // the controls hidden, so the badge's own rule is what shows
            b.update(CameraStatus(MJPEG, connecting = false, upgrading = HLS))
            assertEquals(version, upgrading, shown(b))
            assertEquals("$version: an upgrade keeps the badge over the picture", if (version == "2026.11.3") 1f else 0f, b.alpha)
            b.update(CameraStatus(HLS, connecting = false))
            assertEquals(version, live, shown(b))
            assertEquals(version, 0f, b.alpha)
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
