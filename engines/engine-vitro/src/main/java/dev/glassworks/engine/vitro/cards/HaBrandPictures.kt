/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.net.Uri
import android.widget.ImageView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * The integrations' pictures: HA's brands-url.ts (frontend 20261125.1), for `ha-domain-icon` with `brand-fallback` and the
 * target picker's device rows. One request for whoever holds it: an open picker, a logbook, an entry's detail.
 * The token stays with them. The session's image loader coalesces requests and caches the
 * decoded icons by full URL, including the home, integration, theme and token.
 */
internal class HaBrandPictures(private val ctx: VitroCardContext, private val changed: () -> Unit) {
    // ListView binds new rows during a resize. Paint a known image in that very frame, without
    // retaining it after the shared image cache releases it.
    private val icons = mutableMapOf<String, WeakReference<Bitmap>>()
    private var token: String? = null

    /**
     * The integrations whose picture waits for one of [AT_ONCE] loads, each with where it goes. The image loader keeps
     * what it was given, so a logbook of many integrations would stand before the next screen's pictures, also once it's
     * closed.
     */
    private val waiting = LinkedHashMap<String, MutableList<ImageView>>()
    private var loading = 0
    private var closed = false
    private var attempts = 0
    private var refreshing = false
    private var generation = 0
    private var unwatch: (() -> Unit)? = null
    private val fetch = Runnable {
        val current = generation
        ctx.callWs(JSONObject().put("type", "brands/access_token")) { ok, result, _ ->
            val next = if (ok) (result as? JSONObject)?.opt("token") as? String else null
            ctx.main.post {
                if (current == generation) received(ok, next?.takeIf { it.isNotBlank() })
            }
        }
    }

    fun start() {
        // connection-mixin.ts stops refresh on disconnect and fetches again on ready.
        unwatch = ctx.watchConnection { connected ->
            ctx.main.post {
                if (closed) return@post
                stopFetching()
                if (connected) fetch.run()
            }
        }
        fetch.run()
    }

    private fun stopFetching() {
        generation++
        attempts = 0
        refreshing = false
        ctx.main.removeCallbacks(fetch)
    }

    fun close() {
        closed = true
        unwatch?.invoke()
        unwatch = null
        token = null
        waiting.clear()
        stopFetching()
    }

    private fun received(ok: Boolean, next: String?) {
        if (ok || refreshing) {
            // A successful call starts the interval even with an empty token. Refresh failures keep it running.
            refreshing = true
            ctx.main.postDelayed(fetch, REFRESH_MS)
            if (ok && next != token) {
                icons.clear()
                waiting.clear()
                token = next
                changed()
            }
        } else if (attempts < RETRIES_MS.size) {
            // After an HA restart the command may not be registered yet.
            ctx.main.postDelayed(fetch, RETRIES_MS[attempts++])
        }
    }

    /** [domain]'s picture, filled in once it's read; null until Home Assistant's token is here ([changed] then) and for no domain. */
    fun icon(domain: String): ImageView? {
        if (!INTEGRATION_DOMAIN.matches(domain)) return null
        if (token == null) return null
        val image = ImageView(ctx.context)
        icons[domain]?.get()?.takeUnless { it.isRecycled }?.let {
            image.setImageBitmap(it)
            return image
        }
        waiting.getOrPut(domain) { ArrayList() } += image
        next()
        return image
    }

    /** Where [domain]'s picture is for now, for a caller that loads it itself. Only this address needs no token of the panel's. */
    fun address(domain: String): String? {
        val current = token?.takeIf { INTEGRATION_DOMAIN.matches(domain) } ?: return null
        val name = if (ctx.theme.dark) "dark_icon.png" else "icon.png"
        return "/api/brands/integration/$domain/$name?token=${Uri.encode(current)}"
    }

    private fun next() {
        while (loading < AT_ONCE) {
            val (domain, images) = waiting.entries.firstOrNull() ?: return
            waiting.remove(domain)
            load(domain, images)
        }
    }

    private fun load(domain: String, images: List<ImageView>) {
        val current = token
        val path = address(domain) ?: return
        loading++
        // The proxy uses only its own query parameter. Never send the panel's Authorization header.
        ctx.loadImage(path, public = true, fullColor = true) { bitmap ->
            if (bitmap != null && current == token) {
                icons[domain] = WeakReference(bitmap)
                images.forEach { it.setImageBitmap(bitmap) }
            }
            loading--
            next()
        }
    }

    companion object {
        /** What an integration's domain can be, so nothing else gets into an address. */
        val INTEGRATION_DOMAIN = Regex("[a-z0-9_]+")

        /** One of the image loader's three threads stays free for everything else. */
        private const val AT_ONCE = 2
        private const val REFRESH_MS = 30 * 60 * 1000L
        private val RETRIES_MS = longArrayOf(500, 1000, 2000, 5000, 10000, 15000)
    }
}
