/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.web.HaPageData
import org.json.JSONObject

internal interface CameraViewport {
    fun picture(width: Int, height: Int, video: Boolean)
    fun resize()
    fun safeArea(area: SafeArea, edgeToEdge: Boolean = true)
}

/**
 * A camera's dialog: the live picture (HA's `ha-camera-stream`: WebRTC, HLS, then MJPEG, snapshots every 1.5 s if none
 * plays) with its stream connection button and, for two-way streams, a microphone row. It has no history (HA's
 * `_shouldShowHistory`).
 *
 * HA 20261125.1 more-info-camera.ts mounts ha-camera-player even for a still. HA handles its zoom,
 * fullscreen, stream badge and audio controls. Keep the native Talk session on two-way cameras.
 */
internal object MoreInfoCameraPresenter : MoreInfoPresenter {
    override val domains: Set<String> = setOf("camera")
    override val padding = MoreInfoPadding.CAMERA
    override val hasHistoryTab: Boolean = false

    /** The hand-off's reason for a two-way camera. */
    const val TWO_WAY = "camera's two-way audio"

    private const val PLAYER = "camera player controls"

    // ha-camera-stream never requests capabilities for a still, even if this camera used to stream.
    override fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state) ?: if (state != null && !state.supports(CameraStreamChoice.FEATURE_STREAM)) PLAYER else null

    override fun handOff(entityId: String, state: EntityState?, store: EntityStore?): String? =
        playerGap(entityId, state, store, canTalk = false)

    fun playerGap(entityId: String, state: EntityState?, store: EntityStore?, canTalk: Boolean): String? {
        handOff(entityId, state)?.let { return it }
        if (state == null || store == null) return null
        return when (CameraKnowledge.of(store).twoWayAudio(entityId)) {
            true -> if (canTalk) null else TWO_WAY
            false -> PLAYER
            null -> null // The open sheet follows the answer.
        }
    }

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val ctx = host.ctx
        // 20261125.5 (HA #56199): in the bottom sheet the player fills the sheet's height, the picture fitted in its
        // middle (`ha-camera-player[fill]`), with the Talk row under it. Before 2026.12 (HaChange.CAMERA_MORE_INFO_FILL)
        // the picture's ratio sizes the player there too.
        val fill = host.bottomSheet && HaRelease.has(HaChange.CAMERA_MORE_INFO_FILL, ctx.haConfig())
        val image = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        // The stream sits over its poster. The feed starts once the sheet is in a window
        // that shows, pauses while the window is hidden (the screen off, the app in the background) and goes on when it
        // shows again, as on the picture cards.
        var feedRef: LiveCameraFeed? = null
        // Posted, so the first state bind lands first; until then the feed waits.
        var bound = false
        var open = true
        var started = false
        var windowVisible = false
        fun follow() {
            val f = feedRef ?: return
            if (!open || !bound) return
            runCatching {
                if (windowVisible) {
                    if (!started) {
                        started = true
                        f.start()
                    } else {
                        f.setActive(true)
                    }
                } else if (started) {
                    f.setActive(false)
                }
            }
        }
        val streamHost = object : FrameLayout(ctx.context) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                // Android calls back on attach only when the window isn't GONE: read it here.
                windowVisible = windowVisibility == VISIBLE
                follow()
            }

            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                windowVisible = visibility == VISIBLE
                follow()
            }
        }
        val knowledge = CameraKnowledge.of(ctx.store)
        val badge = CameraStreamBadge(ctx) { knowledge.capabilities(entityId) }
        streamHost.setOnGuardedClick { badge.toggle() }
        VitroAccess.notAControl(streamHost)
        var row: CameraTalkRow? = null
        var micState = CameraMicrophone.State.OFF
        var fullscreen = false
        lateinit var overlay: CameraPlayerOverlay
        val ratios = HaPageData.prefs(ctx.context, HaPageData.CAMERA_PREFS)
        // Android also accepts hosts such as home_assistant. Never keep URL credentials in a preference key.
        val origin = OAuth.origin(ctx.haBase) ?: OAuth.authority(ctx.haBase)?.takeUnless { '@' in it }
        val ratioKey = origin?.let { "$it/$entityId" }
        val frame = object : FrameLayout(ctx.context), CameraViewport {
            // ha-camera-player._aspectRatio: prefer the last stream over a poster until the new stream draws.
            private val previous = ratioKey?.let { ratios.getFloat(it, 0f) }?.takeIf { it.isFinite() && it > 0f }
                ?: (ctx.pageStorage()?.opt("cameraAspectRatios") as? String)
                ?.takeIf { it.isNotBlank() }?.let {
                    runCatching { JSONObject(it).optDouble(entityId).toFloat() }.getOrNull()
                }?.takeIf { it.isFinite() && it > 0f }
            private var aspect = previous ?: 16f / 9f
            private var hasVideo = false
            private var supportsTalk = false
            private var microphone = false
            private var limit = host.cameraBounds(aspect, microphone)

            override fun picture(width: Int, height: Int, video: Boolean) {
                if (width <= 0 || height <= 0 || (!video && hasVideo)) return
                overlay.picture(width, height)
                // HA sizes the dialog from a stored ratio, but pans within the actual poster until video arrives.
                if (!video && previous != null) return
                hasVideo = video
                val ratio = width.toFloat() / height
                if (video && ratioKey != null && ratios.getFloat(ratioKey, 0f) != ratio) {
                    ratios.edit().putFloat(ratioKey, ratio).apply()
                }
                if (aspect == ratio) return
                aspect = ratio
                resize()
            }

            fun showMicrophone() {
                supportsTalk = true
                updateRow()
            }

            private var safe = SafeArea.NONE
            private var edgeToEdge = false

            override fun safeArea(area: SafeArea, edgeToEdge: Boolean) {
                if (safe == area && this.edgeToEdge == edgeToEdge) return
                val bottomChanged = safe.bottom != area.bottom
                safe = area
                this.edgeToEdge = edgeToEdge
                placeControls()
                if (fullscreen && microphone && bottomChanged) resize()
            }

            // The picture and its zoom viewport keep the whole width and height.
            // In fullscreen, the header is gone so the top inset also applies to overlay and badge.
            // Only the lower of the two rows needs space for the bottom system bar or cutout.
            private fun placeControls() {
                val area = if (fullscreen || edgeToEdge) safe else SafeArea.NONE
                val top = if (fullscreen) area.top else 0
                overlay.setPadding(area.left, top, area.right, if (microphone) 0 else area.bottom)
                val params = badge.layoutParams as FrameLayout.LayoutParams
                val start = ctx.px(8f) + if (layoutDirection == LAYOUT_DIRECTION_RTL) area.right else area.left
                val topMargin = ctx.px(8f) + top
                if (params.marginStart != start || params.topMargin != topMargin) {
                    params.marginStart = start
                    params.topMargin = topMargin
                    badge.layoutParams = params
                }
                row?.apply {
                    minimumHeight = ctx.px(CameraTalkRow.HEIGHT_DP) + area.bottom
                    setPadding(area.left, 0, area.right, area.bottom)
                }
            }

            fun updateRow() {
                // Keep Stop and the recording indicator reachable even in player-only fullscreen.
                val live = micState == CameraMicrophone.State.CONNECTING || micState == CameraMicrophone.State.ON
                val show = supportsTalk && (!fullscreen || live)
                if (show != microphone) {
                    microphone = show
                    row?.visibility = if (show) VISIBLE else GONE
                    resize()
                }
                placeControls()
            }

            override fun resize() {
                limit = host.cameraBounds(aspect, microphone)
                requestLayout()
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val height = when {
                    fullscreen -> limit
                    fill && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
                    else -> minOf(limit, Math.round(MeasureSpec.getSize(widthMeasureSpec) / aspect))
                }
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                // The browser snaps each of the dialog's edges but draws the picture at its own width rounded, so a
                // fractional dialog (1333.33 px in 1334) shows the player's black in its last column (#2880).
                val picture = host.dialogWidthPx.takeIf { it > 0f }?.let { minOf(measuredWidth, Math.round(it)) } ?: measuredWidth
                if (picture < measuredWidth) for (v in arrayOf(image, streamHost)) {
                    v.measure(MeasureSpec.makeMeasureSpec(picture, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
                }
            }
        }.apply {
            keepScreenOn = true
            setBackgroundColor(Color.BLACK)
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(streamHost, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(badge, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                topMargin = ctx.px(8f); marginStart = ctx.px(8f)
            })
        }
        // `ha-camera-player._muted`: a new dialog starts with sound, and one that was muted stays so while it's open.
        var muted = false
        val page = ctx.session.cameraTalk?.takeIf { ctx.session.canTalk }
        fun hear() { feedRef?.sound?.muted = muted || page?.quiet != false }
        overlay = CameraPlayerOverlay(ctx, badge, image, streamHost, host::dialogEndFraction, { muted = it; hear() }) { full ->
            fullscreen = full
            host.cameraFullscreen(if (full) ({ overlay.setFullscreen(false) }) else null)
            frame.updateRow()
            frame.resize()
        }
        frame.addView(overlay, 2, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (fill) host.fillHeight()
        host.body.addView(frame, if (fill) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        var picture: String? = ctx.store[entityId]?.entityPicture
        // It comes first for a video slot: with every slot held by the cards behind, it takes one of theirs.
        val feed = LiveCameraFeed(ctx, entityId, { picture }, host = streamHost, cardType = "more-info",
            foreground = true, still = image, fit = CameraFit("contain"),
            onVideoSize = { width, height -> frame.picture(width, height, video = true) }) { bmp ->
            frame.picture(bmp.width, bmp.height, video = false)
            image.setImageBitmap(bmp)
        }
        feedRef = feed
        feed.onStreamStatus = badge::update
        if (page != null) {
            feed.sound.onSound = overlay::hasSound
            page.onQuiet = ::hear
        }
        hear()
        var rtc = false
        var unavailable = initial?.state == "unavailable"
        var micLevel = 0f
        fun refresh() { row?.update(micState, micLevel, rtc, unavailable) }
        // What a talking player reports: whether its stream is a WebRTC peer's, which has the microphone
        // (LiveCameraFeed.onMicrophone), and the microphone's state and level (CameraTalk). The parity harness reports
        // both with no microphone (CameraTalkRow.probeMicrophone, #2880).
        fun peer(webRtc: Boolean) { rtc = webRtc }
        fun render(state: CameraMicrophone.State, level: Float) {
            micState = state
            frame.updateRow()
            micLevel = level
            refresh()
        }
        val talk = page?.open(ctx.haBase, ::render)
        if (talk != null) {
            row = CameraTalkRow(ctx, { state, level -> peer(true); render(state, level) }, talk::toggle).apply {
                visibility = View.GONE
                onError = { ctx.showToast(dev.glassworks.engine.vitro.ui.HaToast(it)) }
            }
            host.body.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            feed.onTalkUnavailable = {
                ctx.main.post {
                    if (open && !host.isDismissed && host.trace == null) host.inFrontend(entityId, "info", "More Info: $TWO_WAY")
                }
            }
            feed.onMicrophone = { mic ->
                peer(mic != null)
                talk.attach(mic)
                refresh()
            }
        }
        // A cached answer can arrive during mount. Post once for both the feed and the connection listener.
        var talkConfirmed = false
        var pending = false
        fun routePlayer() {
            if (pending) return
            pending = true
            ctx.main.post {
                pending = false
                if (!open || host.isDismissed || host.trace != null) return@post
                val state = ctx.store[entityId] ?: return@post
                // Re-read after the post. A reconnect may have invalidated the answer, or the first
                // state may now offer a stream. Keep the still (or the existing peer) while waiting.
                val reason = playerGap(entityId, state, ctx.store, talk != null) ?: when {
                    knowledge.twoWayAudio(entityId) == true -> null
                    feed.capabilitiesFailed && !talkConfirmed -> PLAYER
                    else -> return@post
                }
                // Remember only the route we take. A reply discarded on reconnect leaves Talk intact.
                talkConfirmed = reason == null
                if (reason != null) {
                    talk?.stop()
                    host.inFrontend(entityId, "info", "More Info: $reason")
                } else {
                    frame.showMicrophone()
                }
            }
        }
        val stopListening = knowledge.whenAnswered(entityId, ::routePlayer)
        val stopConfig = ctx.watchConfig { config ->
            ctx.main.post {
                if (!open || host.isDismissed) return@post
                badge.onReleaseChanged(config)
                overlay.onReleaseChanged(config)
            }
        }
        if (host.canOpenFrontend) {
            feed.deferToFrontend = {
                val defer = talk == null || knowledge.twoWayAudio(entityId) != true
                if (defer) routePlayer()
                defer
            }
        }
        ctx.main.post {
            bound = true
            follow()
        }
        return object : MoreInfoBinding {
            private var stream = initial.supports(CameraStreamChoice.FEATURE_STREAM)

            override fun bind(state: EntityState?) {
                // Watch only STREAM. Toggling unrelated camera features must not rebuild a talking peer.
                val offersStream = state.supports(CameraStreamChoice.FEATURE_STREAM)
                if (state != null && stream != offersStream) {
                    stream = offersStream
                    routePlayer()
                }
                picture = state?.entityPicture
                unavailable = state == null || state.state == "unavailable"
                refresh()
            }

            override fun release() {
                open = false
                frame.keepScreenOn = false
                overlay.release(dismissing = host.isDismissed)
                badge.release()
                stopConfig()
                stopListening()
                if (talk != null) page.dismiss(talk)
                feed.stop()
            }
        }
    }
}
