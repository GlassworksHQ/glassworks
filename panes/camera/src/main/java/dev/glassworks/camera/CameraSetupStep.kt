/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import dev.glassworks.pane.AsksAndroid
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.platform.PermissionAnswer
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon
import org.json.JSONObject

/**
 * Setup's Camera step under Panes (#117's approved design): what the camera may do, then Android's
 * permission ("Allow camera access"). Shown while the camera pane's card is on. Done once a use is picked
 * and Android allows the camera. [granted] reads Android's permission.
 * On a screen that takes no tap ([touch] false: the lululemon Mirror) it never holds setup: nobody there can pick
 * or answer Android, so the use stays Presence only and the installer grants the camera (Kiln's `pm grant`).
 * Public for tests.
 */
class CameraSetupStep(
    private val prefs: CameraPrefs,
    private val on: () -> Boolean,
    private val turnOff: () -> Unit,
    private val granted: () -> Boolean,
    private val touch: () -> Boolean = { true },
) : SetupStep {
    override val id = CameraPane.ID // the pane's own id: setup's rail and `--es setup_step camera`
    override val title get() = cameraText("camera.title")
    override val reason get() = cameraText("camera.setup.reason")

    override fun done(): Boolean = !on() || !touch() || (prefs.useChosen && granted())

    override fun channelState(): JSONObject = JSONObject()
        .put("use", if (prefs.use == CameraUse.PRESENCE) "presence" else "snapshots")
        .put("chosen", prefs.useChosen)
        .put("allowed", granted())

    override fun screen(context: Context, host: SetupHost): SetupScreen = Screen(context, host)

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen {
        private var chosen = prefs.use
        /** Android was asked from this screen and didn't allow it: there's a way on without the camera. */
        private var answered = false
        /** Somebody said no, or Android asks no more: that says what to do. */
        private var refused = false
        /** Android asks no more: only its settings are left. */
        private var blocked = false
        private var wasGranted = granted()
        private var language = cameraText.language()
        private val tiles = listOf(CameraUse.PRESENCE to LineIcon.PERSON, CameraUse.PRESENCE_AND_SNAPSHOTS to LineIcon.CAMERA).map { (use, icon) ->
            use to ChoiceTile(context, icon, wide = true, ChoiceTile.Role.ONE_OF).apply { onTap = { chosen = use; host.redraw() } }
        }
        private val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tiles.forEachIndexed { i, (_, t) ->
                addView(t, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = (10 * resources.displayMetrics.density).toInt() })
            }
        }

        override fun bind(card: SetupCard, entered: Boolean) {
            if (entered) { chosen = prefs.use; answered = false; refused = false; blocked = false }
            val allowed = granted()
            wasGranted = allowed
            language = cameraText.language()
            card.title(TITLE)
            card.body(null)
            for ((use, tile) in tiles) {
                val presence = use == CameraUse.PRESENCE
                // Setup's own words for them: Settings and Home Assistant keep the names they have.
                if (presence) tile.say(cameraText("camera.setup.use.presence"), cameraText("camera.setup.use.presenceDetail"), badge = cameraText("camera.setup.recommended"))
                else tile.say(cameraText("camera.setup.use.camera"), cameraText("camera.setup.use.cameraDetail"))
                tile.on = use == chosen
            }
            card.content(content)
            when {
                allowed -> card.status(ALLOWED, SetupCard.Tone.GREEN)
                refused -> card.status(REFUSED, SetupCard.Tone.ROSE)
                else -> card.status(ASKS_ONCE, SetupCard.Tone.MUTED)
            }
            when {
                allowed -> card.primary(cameraText("camera.setup.continue")) { keep(); host.next() }
                // Asks each time: Android may ask again by now, and only its answer says whether its settings are the way.
                else -> card.primary(if (blocked) OPEN_SETTINGS else ALLOW) {
                    keep()
                    // A preview walks on to the refusal without asking Android, so it can be seen too.
                    if (host.preview) said(PermissionAnswer.NO)
                    else (context as? AsksAndroid)?.askAndroid(listOf(Manifest.permission.CAMERA), ::said)
                }
            }
            if (!allowed && answered) {
                card.tightButtons()
                card.secondary(cameraText("camera.setup.off")) { if (!host.preview) turnOff(); host.next() }
            }
        }

        /** Android's answer: null, it's allowed. Closing its question isn't a no, and changes nothing here. */
        private fun said(why: PermissionAnswer?) {
            answered = why != null
            refused = why == PermissionAnswer.NO || why == PermissionAnswer.NOT_SHOWN
            blocked = why == PermissionAnswer.NOT_SHOWN
            if (blocked) openAppSettings()
            host.redraw()
        }

        private fun openAppSettings() {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            runCatching { context.startActivity(intent) } // a device without that page: the line on the card says where else
        }

        /** The picked use, kept; a preview changes nothing. */
        private fun keep() {
            if (!host.preview) prefs.use = chosen
        }

        /** Android's answer comes back to the activity: draw the card again when it changes. */
        override fun tick(current: Boolean) {
            if (!current) return
            if (granted() != wasGranted || language != cameraText.language()) host.redraw()
        }
    }

    companion object {
        val TITLE: String get() = cameraText("camera.setup.question")
        val ALLOW: String get() = cameraText("camera.setup.allow")
        val OPEN_SETTINGS: String get() = cameraText("camera.setup.openSettings")
        val ASKS_ONCE: String get() = cameraText("camera.setup.once")
        val ALLOWED: String get() = cameraText("camera.setup.allowed")
        val REFUSED: String get() = cameraText("camera.setup.refused")
    }
}
