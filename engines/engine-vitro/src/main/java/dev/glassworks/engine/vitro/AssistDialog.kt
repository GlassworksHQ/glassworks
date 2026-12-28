/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.net.Uri
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.Toast
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.Engine
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaDashboardClient
import org.json.JSONObject

/**
 * Lovelace's `assist` action (handle-action.ts). A panel's voice satellite uses its own configured
 * pipeline. HA's ha-voice-command-dialog handles a pipeline choice and panels without a running pane.
 * Its temporary page owns no dashboard history and never replaces Vitro's client or view.
 */
internal class AssistDialog(
    private val activity: Activity,
    private val host: PageHost,
    private val engine: Engine,
    private val container: FrameLayout,
    private val background: Int,
    private val onCoveringChanged: (Boolean) -> Unit = {},
) {
    private var active: DialogHost? = null
    val showing: Boolean get() = active != null || lookup != null

    private var visible = true
    private var resumed = true
    private var generation = 0L

    fun setActive(active: Boolean) {
        visible = active
        if (!active) close()
    }

    fun setResumed(value: Boolean) {
        resumed = value
        if (!value) close()
    }

    private fun allowed(url: String): Boolean {
        if (!visible || !resumed || showing || !host.trusts(url) || !host.allowsLoad(url)) return false
        if (!host.assistMicMuted) return true
        Toast.makeText(activity, "Microphone is muted", Toast.LENGTH_SHORT).show()
        return false
    }

    private var lookup: AssistPipelineLookup? = null

    fun open(url: String, listen: Boolean, pipeline: String, client: HaDashboardClient?) {
        if (!allowed(url)) return
        // A satellite starts with its current selection. Only HA's dialog can keep an explicit
        // pipeline pinned while the user waits to tap the microphone.
        if (!listen && pipeline != "last_used") return openFrontend(url, false, pipeline)
        if (pipeline == "last_used" || client == null || !host.hasAssistPane) {
            launch(url, listen, pipeline, pipeline == "last_used")
            return
        }
        val pending = AssistPipelineLookup(host)
        lookup = pending
        pending.matches(client, pipeline) { matches ->
            if (lookup !== pending) return@matches
            lookup = null
            if (allowed(url)) launch(url, listen, pipeline, matches)
        }
    }

    private fun launch(url: String, listen: Boolean, pipeline: String, usePane: Boolean) {
        if (usePane) {
            val request = generation
            val handled = host.openAssist(listen) {
                if (request == generation && allowed(url)) openFrontend(url, false, pipeline)
            }
            if (handled) return
        }
        openFrontend(url, listen, pipeline)
    }

    private fun openFrontend(url: String, listen: Boolean, pipeline: String) {
        host.closeAssistPrompt()
        val address = Uri.parse(url).buildUpon().appendQueryParameter("conversation", "1")
            .appendQueryParameter("glassworks_assist", "1").build().toString()
        val dialog = DialogHost(address, listen, pipeline)
        val page = engine.open(activity, dialog, background)
        dialog.page = page
        active = dialog
        val unsubscribe = host.watchAssistMute { if (active === dialog) close() }
        if (active !== dialog) return unsubscribe()
        dialog.stopWatching = unsubscribe
        // Cover a mute between the initial check and listener registration.
        if (host.assistMicMuted) {
            close()
            return
        }
        // HandoffCurtain raises Vitro above its siblings. Drawing order alone cannot cover it.
        page.view.z = (0 until container.childCount).maxOfOrNull { container.getChildAt(it).z }?.plus(1f) ?: 1f
        container.addView(page.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        onCoveringChanged(true)
        page.load(address)
    }

    fun close(): Boolean {
        generation++
        val pending = lookup != null
        lookup?.cancel()
        lookup = null
        host.closeAssistPrompt()
        val dialog = active ?: return pending
        active = null
        dialog.stopWatching?.invoke()
        dialog.stopWatching = null
        container.removeView(dialog.page.view)
        onCoveringChanged(false)
        dialog.page.close()
        return true
    }

    // hui-root clears ?conversation=1 *before* showing Assist. Wait for dialog-closed or Back.
    private inner class DialogHost(
        val address: String,
        val listen: Boolean,
        val pipeline: String,
    ) : PageHost by host {
        lateinit var page: Page
        var stopWatching: (() -> Unit)? = null
        private var connected: PagePort? = null

        override fun onPageStart(url: String) {}
        override fun onLocationChange(url: String?) {}
        override fun onFirstPaint() {}
        override fun onPageStop(success: Boolean) { if (!success) dismiss() }
        override fun onContentGone(killed: Boolean) = dismiss()
        override fun onBlocked(reason: String) = dismiss()

        private fun dismiss() { if (active === this) close() }

        // Gecko checks trust again for getUserMedia, including a later tap on HA's microphone.
        override fun trusts(url: String) = active === this && !host.assistMicMuted && host.trusts(url)

        override fun allowsLoad(url: String) = FrontendUrls.sameOrigin(url, address) && host.allowsLoad(url)

        override fun onConnect(port: PagePort) {
            val url = port.url ?: return
            if (active !== this || !port.topLevel || !allowsLoad(url) || !host.trusts(url)) return
            if (host.assistMicMuted) return dismiss()
            val first = connected == null
            connected = port
            if (first && Uri.parse(url).getQueryParameter("glassworks_assist") == "1") {
                port.post(JSONObject().put("type", "assist").put("start_listening", listen).put("pipeline_id", pipeline))
            }
            if (active === this) host.onConnect(port)
        }

        override fun onPortMessage(port: PagePort, message: JSONObject) {
            if (active !== this || port !== connected) return
            when (message.optString("type")) {
                "assistClosed" -> dismiss()
                "config", "state", "getExternalAuth", "revokeExternalAuth" -> host.onPortMessage(port, message)
            }
        }
    }
}
