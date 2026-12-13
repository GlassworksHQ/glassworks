/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.net.Uri
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.Engine
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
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
) {
    private var active: DialogHost? = null
    val showing: Boolean get() = active != null

    fun open(url: String, listen: Boolean, pipeline: String) {
        if (showing || !host.trusts(url) || !host.allowsLoad(url)) return
        if (pipeline == "last_used" && host.openAssist(listen) {}) return
        val address = Uri.parse(url).buildUpon().appendQueryParameter("conversation", "1").build().toString()
        val dialog = DialogHost(address, listen, pipeline)
        val page = engine.open(activity, dialog, background)
        dialog.page = page
        active = dialog
        container.addView(page.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        page.load(address)
    }

    fun close(): Boolean {
        val dialog = active ?: return false
        active = null
        container.removeView(dialog.page.view)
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
        private var connected: PagePort? = null

        override fun onPageStart(url: String) {}
        override fun onLocationChange(url: String?) {}
        override fun onFirstPaint() {}
        override fun onPageStop(success: Boolean) { if (!success) dismiss() }
        override fun onContentGone(killed: Boolean) = dismiss()
        override fun onBlocked(reason: String) = dismiss()

        private fun dismiss() { if (active === this) close() }

        override fun allowsLoad(url: String) = FrontendUrls.sameOrigin(url, address) && host.allowsLoad(url)

        override fun onConnect(port: PagePort) {
            val url = port.url ?: return
            if (active !== this || !port.topLevel || !allowsLoad(url) || !host.trusts(url)) return
            if (connected == null && Uri.parse(url).getQueryParameter("conversation") == "1") {
                port.post(JSONObject().put("type", "assist").put("start_listening", listen).put("pipeline_id", pipeline))
            }
            connected = port
            host.onConnect(port)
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
