/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.hawebrtc

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.VideoFrame

/** One decoder, one producer per picture. Keep the last texture under the hole for an immediate fallback. */
internal class TrialVideoOutput(context: Context, scaling: VideoScaling) : VideoOutput {
    private val texture = VideoTextureView(context, scaling)
    private val surface = VideoSurfaceView(context, scaling)
    override val view = FrameLayout(context).apply {
        addView(texture)
        surface.visibility = View.GONE
        addView(surface)
    }

    @Volatile private var useSurface = false
    @Volatile private var initialized = false
    private var closed = false
    var onSurfacePicture: ((Boolean) -> Unit)? = null
    @Volatile override var onDrawn: FrameDrawn? = null

    init {
        surface.onSurface = { ready -> if (!ready) fallBack() }
        texture.onDrawn = FrameDrawn { w, h -> if (!useSurface) onDrawn?.onDrawn(w, h) }
        surface.onDrawn = FrameDrawn { w, h ->
            if (useSurface) {
                onSurfacePicture?.invoke(true)
                onDrawn?.onDrawn(w, h)
            }
        }
    }

    override var scaling: VideoScaling
        get() = texture.scaling
        set(value) { texture.scaling = value; surface.scaling = value }
    override var rendering: Boolean
        get() = texture.rendering
        set(value) { texture.rendering = value; surface.rendering = value }
    override val surfaceReady get() = texture.surfaceReady
    override var onSurface: ((Boolean) -> Unit)?
        get() = texture.onSurface
        set(value) { texture.onSurface = value }

    override fun init(egl: EglBase.Context) {
        texture.init(egl)
        try {
            surface.init(egl)
            initialized = true
        } catch (_: RuntimeException) {
            runCatching { surface.release() }
        }
    }

    /** The player closes the view on main before it queues EGL teardown on the worker. */
    fun closeOnMain() {
        closed = true
        fallBack()
        onSurfacePicture = null
    }

    override fun release() {
        try {
            if (initialized) {
                initialized = false
                surface.release()
            }
        } finally {
            texture.release()
        }
    }

    /** Main thread. Only switch after a real texture picture. Surface alpha stays zero up to its first swap. */
    fun switchToSurface(enabled: Boolean): Boolean {
        // Success on either arm requires both renderers and the opaque texture fallback.
        val ready = !closed && initialized && texture.drawnOnce && texture.isOpaque && rendering
        useSurface = enabled && ready
        if (!useSurface) surface.alpha = 0f
        surface.visibility = if (useSurface) View.VISIBLE else View.GONE
        return ready
    }

    fun fallBack() {
        if (!useSurface) return
        switchToSurface(false)
        onSurfacePicture?.invoke(false)
    }

    override fun onFrame(frame: VideoFrame) {
        if (useSurface) surface.onFrame(frame) else texture.onFrame(frame)
    }
}
