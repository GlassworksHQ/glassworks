/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** Shared factory preparation is local to the panel. A slow one says nothing about this camera's
 * ability to play WebRTC, so use the next player temporarily without recording a connection failure. */
internal class CameraPreparation(
    private val ctx: VitroCardContext,
    private val entityId: String,
    private val changed: () -> Unit,
) {
    var waiting = false
        private set
    private var cancel: (() -> Unit)? = null
    private var generation = 0
    private val deadline = Runnable {
        waiting = true
        changed()
    }

    /** A known WebRTC camera may have outlived the factory's 30 s linger since its previous view. */
    fun prefetch(knowledge: CameraKnowledge) {
        knowledge.capabilities(entityId)?.let { return prewarm(it, knowledge.passiveCamera(entityId)) }
        knowledge.ask(entityId, ::sendCapabilities) { _, _ -> }
    }

    fun sendCapabilities(answer: (Boolean, Any?) -> Unit) {
        ctx.callWs(JSONObject().put("type", "camera/capabilities").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                if (ok) prewarm(CameraStreamChoice.kindsOf(result), CameraStreamChoice.passiveCamera(result))
                answer(ok, result)
            }
        }
    }

    private fun prewarm(kinds: List<CameraStreamKind>, passive: Boolean) {
        if (CameraStreamKind.WEB_RTC in kinds) runCatching { ctx.cameraPlayers?.factory(CameraStreamKind.WEB_RTC, passive)?.prewarm() }
    }

    /** Start after the player has requested the factory. A warm factory needs no timer. */
    fun watch(passive: Boolean) {
        stop()
        val run = generation
        cancel = ctx.cameraPlayers?.factory(CameraStreamKind.WEB_RTC, passive)?.whenPreparing {
            if (run == generation) {
                val retry = waiting
                stop()
                if (retry) changed()
            }
        }
        // The healthy panel had already sent its offer at 440 ms (#4942). Give local setup
        // half a second, well inside the normal 1.5 s grace for WebRTC to deliver a frame.
        if (cancel != null) ctx.main.postDelayed(deadline, 500L)
    }

    fun stop() {
        generation++
        ctx.main.removeCallbacks(deadline)
        cancel?.invoke()
        cancel = null
        waiting = false
    }
}
