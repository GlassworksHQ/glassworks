/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import dev.glassworks.Glassworks
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.device.DeviceHost
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The video pane as an app builds it: its definition, the pane for the device, and its overlay. The S1 app, the generic
 * app and the Shelly XL app all build it here, so they can't drift apart. Each app keeps one [VideoHub].
 */
object VideoWiring {

    fun definition(file: SharedPreferences, hub: VideoHub, nodeName: () -> String?) = VideoDefinition(file, hub, nodeName)

    fun pane(glassworks: Glassworks, host: DeviceHost, hub: VideoHub, haBase: () -> String?): VideoPane {
        val ctx = host.paneContext
        val main = Handler(Looper.getMainLooper())
        val engine = ExoVideoEngine(ctx.context, "Glassworks/${ctx.build.versionName}")
        val screen = glassworks.screen
        return VideoPane(
            ctx, hub, engine,
            // The controller calls these on the main thread, as the screen policy wants.
            screen = object : VideoScreen {
                override fun wake() = screen.wake(REASON)
                override fun keepOn(on: Boolean) = screen.stayOn(REASON, on)
            },
            haBase = haBase,
            // Always posted, never run inline: the pane's start and stop then keep their order on the main thread.
            main = { block -> main.post(block) },
            schedule = { ms, block ->
                val r = Runnable(block)
                main.postDelayed(r, ms)
                val cancel: () -> Unit = { main.removeCallbacks(r) }
                cancel
            },
            release = engine::release,
            // Senders see the panel under its Home Assistant name, and the app's version in their device info.
            newFcast = { cast, changed -> FcastSource(ctx.context, { ctx.device.friendlyName }, ctx.build.versionName, cast, changed) },
        )
    }

    /** The player over the dashboard. Put it under the notifications and the voice orb: a doorbell still shows. */
    fun overlay(glassworks: Glassworks, host: OverlayHost, hub: VideoHub, file: SharedPreferences): PaneOverlay {
        val activity: Activity = host.activity
        val prefs = VideoPrefs(file)
        val master = glassworks.volume(activity)
        val view = VideoOverlay(activity, hub).apply {
            input = glassworks.frame.input
            fit = { prefs.fit }
            volume = object : VideoVolume {
                override val level get() = master.level
                override val muted get() = master.muted
                override fun set(level: Float) = master.set(level)
                override fun mute(on: Boolean) = master.mute(on)
            }
            artwork = ::fetchArtwork
            attachSurface = hub::surface
            detachSurface = hub::detachSurface
        }
        val listener: (VideoState) -> Unit = { s -> host.post { view.update(s) } }
        hub.addListener(listener)
        view.update(hub.state)
        return object : PaneOverlay {
            override val view = view
            override val layoutParams = FrameLayout.LayoutParams(-1, -1)
            override fun screenChanged() {
                if (!glassworks.screen.screenOn) view.screenOff()
                view.refresh()
            }
            override fun back() = view.back()
            override fun destroy() {
                hub.removeListener(listener)
                view.release()
            }
        }
    }

    private const val REASON = "video"
    private const val ARTWORK_MAX_PX = 288
    private const val ARTWORK_MAX_BYTES = 4 * 1024 * 1024
    private val fetcher by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "video-artwork").apply { isDaemon = true } } }

    /** The item's cover, fetched off the main thread and scaled down to the card's size; null if it can't be read. */
    private fun fetchArtwork(url: String, done: (Bitmap?) -> Unit) {
        fetcher.execute {
            val bmp = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8_000; c.readTimeout = 8_000
                try {
                    if (c.responseCode !in 200..299) return@runCatching null
                    // contentLength, not contentLengthLong (API 24): -1 when unknown, and the read below caps it anyway.
                    if (c.contentLength > ARTWORK_MAX_BYTES) return@runCatching null
                    // At most 4 MB, whatever the server says: a sender on the network could point at an endless stream.
                    val bytes = c.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > ARTWORK_MAX_BYTES) return@runCatching null
                        }
                        out.toByteArray()
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    // Both sides bounded: a 32768×256 strip must not decode at full width for a 72 dp cover.
                    while (bounds.outWidth / sample > ARTWORK_MAX_PX * 2 || bounds.outHeight / sample > ARTWORK_MAX_PX * 2) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                } finally { c.disconnect() }
            }.getOrNull()
            done(bmp)
        }
    }
}
