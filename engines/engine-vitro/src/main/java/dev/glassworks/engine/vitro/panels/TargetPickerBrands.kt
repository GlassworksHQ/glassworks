/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Bitmap
import android.net.Uri
import android.widget.ImageView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * HA's brands-url.ts (frontend 20261125.1). One request shared by the open picker's device rows.
 * The token stays with the picker. The session's image loader coalesces requests and caches the
 * decoded icons by full URL, including the home, integration, theme and token.
 */
internal class TargetPickerBrands(private val ctx: VitroCardContext, private val changed: () -> Unit) {
    // ListView binds new rows during a resize. Paint a known image in that very frame, without
    // retaining it after the shared image cache releases it.
    private val icons = mutableMapOf<String, WeakReference<Bitmap>>()
    private var token: String? = null
    private var closed = false
    private var attempts = 0
    private val fetch = Runnable {
        ctx.callWs(JSONObject().put("type", "brands/access_token")) { ok, result, _ ->
            val next = if (ok) (result as? JSONObject)?.opt("token") as? String else null
            ctx.main.post { received(next?.takeIf { it.isNotBlank() }) }
        }
    }

    fun start() = fetch.run()

    fun close() {
        closed = true
        token = null
        ctx.main.removeCallbacks(fetch)
    }

    private fun received(next: String?) {
        if (closed) return
        if (next != null || token != null) {
            // Once connected, HA refreshes twice an hour, keeping the last answer on a failed refresh.
            ctx.main.postDelayed(fetch, REFRESH_MS)
            if (next != null && next != token) {
                icons.clear()
                token = next
                changed()
            }
        } else if (attempts < RETRIES_MS.size) {
            // After an HA restart the command may not be registered yet.
            ctx.main.postDelayed(fetch, RETRIES_MS[attempts++])
        }
    }

    fun icon(domain: String): ImageView? {
        val current = token ?: return null
        val image = ImageView(ctx.context)
        icons[domain]?.get()?.takeUnless { it.isRecycled }?.let {
            image.setImageBitmap(it)
            return image
        }
        val name = if (ctx.theme.dark) "dark_icon.png" else "icon.png"
        val path = "/api/brands/integration/$domain/$name?token=${Uri.encode(current)}"
        // The proxy uses only its own query parameter. Never send the panel's Authorization header.
        ctx.loadImage(path, public = true, fullColor = true) { bitmap ->
            if (bitmap != null && current == token) {
                icons[domain] = WeakReference(bitmap)
                image.setImageBitmap(bitmap)
            }
        }
        return image
    }

    companion object {
        private const val REFRESH_MS = 30 * 60 * 1000L
        private val RETRIES_MS = longArrayOf(500, 1000, 2000, 5000, 10000, 15000)
    }
}
