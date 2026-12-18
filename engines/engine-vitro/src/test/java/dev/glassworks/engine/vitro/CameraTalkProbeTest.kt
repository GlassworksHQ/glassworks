/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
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
import dev.glassworks.engine.vitro.cards.CameraTalkRow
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

    private fun row(): CameraTalkRow {
        store.putLocal(EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to 2)))
        CameraKnowledge.of(store).ask(id, { reply ->
            reply(true, JSONObject().put("frontend_stream_types", JSONArray().put("hls")).put("two_way_audio", true))
        }) { _, _ -> }
        val ctx = VitroCardContext(
            haConfig = { JSONObject() }, callWs = { _, done -> done(false, null, null) },
            cameraPlayers = CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to talkOnly)),
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        ctx.session.cameraTalk = CameraTalkPage(host)
        val handedOff = mutableListOf<String>()
        val sheet = MoreInfoSheet(ctx) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        activity.setContentView(sheet)
        showWindow(activity.window.decorView)
        sheet.show(id)
        idle()
        assertEquals("Vitro draws the two-way camera's sheet", emptyList<String>(), handedOff)
        return all(sheet).filterIsInstance<CameraTalkRow>().single()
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
