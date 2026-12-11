/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * HA 2026.12's camera More Info shows a microphone button for a camera whose `camera/capabilities` say `two_way_audio`
 * (frontend 20261125.1, `more-info-camera.ts` `_capabilitiesChanged`; the button is drawn whatever the stream, and only
 * disabled off WebRTC). The sheet has no button yet (#1895), so such a camera's dialog is HA's: from the start when the
 * connection already knows, and as soon as the answer comes while the sheet shows (HA's dialog has no button until
 * then either). A camera without the STREAM feature is never asked (`ha-camera-stream` `_getCapabilities`), so it
 * stays the sheet's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraTwoWayHandOffTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val id = "camera.front_door"

    private fun camera(features: Int = CameraStreamChoice.FEATURE_STREAM) =
        EntityState(id, "streaming", mapOf("friendly_name" to "Front door", "supported_features" to features))

    private fun capabilities(twoWay: Any?) = JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc")).apply {
        if (twoWay != null) put("two_way_audio", twoWay)
    }

    /** HA answers [entityId]'s `camera/capabilities` with [result], as the camera's players ask it. */
    private fun answer(result: JSONObject, ok: Boolean = true, entityId: String = id) =
        CameraKnowledge.of(store).ask(entityId, { reply -> reply(ok, result) }) { _, _ -> }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun twoWayAudioIsReadAsHaReadsIt() {
        assertTrue(CameraStreamChoice.twoWayAudio(capabilities(true)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(false)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(null)))
        assertFalse(CameraStreamChoice.twoWayAudio(capabilities(JSONObject.NULL)))
        assertFalse(CameraStreamChoice.twoWayAudio(null))
    }

    @Test
    fun theConnectionKeepsTwoWayAudioWithTheCapabilitiesAndForgetsIt() {
        val knowledge = CameraKnowledge.of(store)
        assertNull("not asked yet", knowledge.twoWayAudio(id))
        answer(capabilities(true), ok = false)
        assertNull("a failed answer teaches nothing", knowledge.twoWayAudio(id))
        val heard = ArrayList<Boolean?>()
        val stop = knowledge.whenAnswered(id) { heard += knowledge.twoWayAudio(id) }
        answer(capabilities(true))
        assertEquals(true, knowledge.twoWayAudio(id))
        assertEquals(listOf<Boolean?>(true), heard)
        // A listener added once it's known hears it at once.
        val late = ArrayList<Boolean?>()
        knowledge.whenAnswered(id) { late += knowledge.twoWayAudio(id) }
        assertEquals(listOf<Boolean?>(true), late)
        knowledge.forget()
        assertNull(knowledge.twoWayAudio(id))
        stop()
        answer(capabilities(false))
        assertEquals(false, knowledge.twoWayAudio(id))
        assertEquals("removed: it hears no more", listOf<Boolean?>(true), heard)
    }

    @Test
    fun aKnownTwoWayCameraOpensHasDialog() {
        assertNull("unknown: HA's dialog has no button yet", MoreInfoRoute.handOff(id, camera(), store))
        answer(capabilities(true))
        assertEquals(dev.glassworks.engine.vitro.cards.MoreInfoCameraPresenter.TWO_WAY, MoreInfoRoute.handOff(id, camera(), store))
        // HA never asks a camera without the STREAM feature: no button.
        assertNull(MoreInfoRoute.handOff(id, camera(features = 0), store))
        // Nothing to ask without the connection's knowledge.
        assertNull(MoreInfoRoute.handOff(id, camera(), null))
        assertNull(MoreInfoRoute.handOff(id, camera()))
    }

    @Test
    fun aCameraWithoutTwoWayAudioStaysTheSheets() {
        answer(capabilities(false))
        assertNull(MoreInfoRoute.handOff(id, camera(), store))
        answer(capabilities(null), entityId = "camera.yard")
        assertNull(MoreInfoRoute.handOff("camera.yard", EntityState("camera.yard", "idle", mapOf("supported_features" to 2)), store))
    }

    @Test
    fun theSheetGoesToHasDialogWhenTheAnswerSaysTwoWay() {
        store.putLocal(camera())
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, view, reason -> handedOff += "$view: $reason" } }
        sheet.show(id)
        idle()
        assertEquals("no answer yet: the sheet, as HA's dialog shows no button", emptyList<String>(), handedOff)
        answer(capabilities(true))
        idle()
        assertEquals(listOf("info: More Info: camera's two-way audio"), handedOff)
    }

    @Test
    fun theSheetStaysWhenTheAnswerSaysNoTwoWay() {
        store.putLocal(camera())
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        sheet.show(id)
        idle()
        answer(capabilities(false))
        idle()
        assertEquals(emptyList<String>(), handedOff)
        assertEquals("the open sheet listens", 1, CameraKnowledge.of(store).listeners(id))
        // Closed, the sheet hears no later answer (a reconnect's), and the connection holds nothing of it.
        sheet.dismiss()
        idle()
        assertEquals(0, CameraKnowledge.of(store).listeners(id))
        CameraKnowledge.of(store).forget()
        answer(capabilities(true))
        idle()
        assertEquals(emptyList<String>(), handedOff)
    }

    @Test
    fun aSheetOpenedOnAKnownTwoWayCameraHandsOffAtOnce() {
        store.putLocal(camera())
        answer(capabilities(true))
        val handedOff = ArrayList<String>()
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { _, _, reason -> handedOff += reason } }
        sheet.show(id)
        idle()
        assertEquals(listOf("More Info: camera's two-way audio"), handedOff)
    }
}
