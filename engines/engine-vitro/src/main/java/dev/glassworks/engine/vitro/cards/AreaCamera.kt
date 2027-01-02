/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.ui.DashboardCamera
import dev.glassworks.engine.vitro.ui.DashboardCover
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.findVitroView
import dev.glassworks.engine.vitro.ui.isCoveredByOverlay
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.engine.vitro.ui.onScreenAfterPopUpSlide
import dev.glassworks.engine.vitro.ui.openingPopUp
import kotlin.math.roundToInt

/** hui-image shows the same unavailable camera in area and picture cards. */
internal fun cameraPlaceholder(ctx: VitroCardContext): FrameLayout? {
    if (!HaRelease.has(HaChange.CAMERA_PLACEHOLDER, ctx.haConfig())) return null
    return picturePlaceholder(ctx, "mdi:video-off-outline")
}

internal fun picturePlaceholder(ctx: VitroCardContext, iconName: String) = FrameLayout(ctx.context).apply {
    visibility = View.GONE
    val icon = MdiIconView(ctx.context)
    addView(icon, FrameLayout.LayoutParams(ctx.px(40f), ctx.px(40f), Gravity.CENTER))
    fun paint() {
        setBackgroundColor(ctx.localFill("ha-color-fill-neutral-normal-resting", ctx.theme.color("ha-color-fill-neutral-normal-resting")))
        icon.setIcon(iconName, ctx.secondaryInk)
    }
    paint()
    ctx.onColors(this) { paint() }
}

/** The area's hui-image. Only the picture needs to intersect the viewport, independently of the tile below. */
internal class AreaCamera(
    private val ctx: VitroCardContext,
    private val card: AreaCardView,
    private val live: Boolean,
) : FrameLayout(ctx.context), DashboardCamera {
    private val still = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val host = FrameLayout(context)
    private val placeholder = cameraPlaceholder(ctx)
    private var entity: String? = null
    private var feed: LiveCameraFeed? = null
    private val rect = Rect()
    private val scroll = ViewTreeObserver.OnScrollChangedListener { updatePlayback() }
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { updatePlayback() }
    private var hasPicture = false
    private var hasSource = false
    private var snapshotFailed = false
    private var windowVisible = false
    var paused = false
        set(value) {
            field = value
            updatePlayback()
        }

    init {
        visibility = GONE
        addView(still)
        addView(host)
        placeholder?.let { addView(it) }
    }

    private var coveredBySheet = false

    private val media = DashboardCover.Media(::updatePlayback)

    override fun setCoveredBySheet(covered: Boolean) {
        coveredBySheet = covered
        feed?.setCovered(covered)
    }

    override fun recheckVisibility() = updatePlayback()

    val hasLiveCamera get() = live && visibility != GONE

    private fun pictureReady() {
        hasPicture = true
        placeholder?.visibility = GONE
    }

    // A live frame hides a missing or failed poster without making that poster usable.
    private fun showMissingPicture() {
        val missing = snapshotFailed || !hasSource || (hasPicture && still.drawable == null)
        placeholder?.visibility = if (missing) VISIBLE else GONE
    }

    fun bind(id: String?) {
        val unavailable = placeholder != null && id != null && ctx.store[id]?.state == "unavailable"
        val next = id?.takeUnless { unavailable }
        val source = next != null && !ctx.store[next]?.entityPicture.isNullOrBlank()
        if (entity != next) {
            snapshotFailed = false
            feed?.stop()
            still.setImageDrawable(null)
            entity = next
            if (next != null) hasPicture = false
            feed = next?.let {
                LiveCameraFeed(ctx, it, { ctx.store[it]?.entityPicture }, stream = live, host = host,
                    fit = CameraFit("cover"), cardType = "area", still = still) { bitmap ->
                    snapshotFailed = false
                    still.setImageBitmap(bitmap)
                    pictureReady()
                }.also { camera ->
                    camera.onSnapshotError = {
                        if (camera.shownKind == null) {
                            snapshotFailed = true
                            placeholder?.visibility = VISIBLE
                        }
                    }
                    if (live) camera.onFrameVisibility = { visible ->
                        if (visible) pictureReady() else showMissingPicture()
                    }
                    if (coveredBySheet) camera.setCovered(true)
                }
            }
        } else if (source && !hasSource) {
            feed?.pictureAvailable()
        }
        hasSource = source
        if (feed?.shownKind == null) showMissingPicture() else placeholder?.visibility = GONE
        val wasLive = hasLiveCamera
        visibility = if (id == null) GONE else VISIBLE
        if (wasLive != hasLiveCamera) ViewportCull.contentChanged(card)
        updatePlayback()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Without an explicit ratio (grid or panel), hui-image initially reserves 56.25% of its
        // width. The picture slot clips that box. Once loaded it keeps the last image height.
        placeholder?.let {
            val initial = !hasPicture && (ctx.cardLayout == "grid" || ctx.cardLayout == "panel")
            it.layoutParams.height = if (initial) (MeasureSpec.getSize(widthMeasureSpec) * 9f / 16f).roundToInt()
                else LayoutParams.MATCH_PARENT
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var unwatchGate: (() -> Unit)? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val owner = findVitroView()
        media.attach(owner)
        coveredBySheet = owner?.isCoveredByOverlay(this) == true
        feed?.setCovered(coveredBySheet)
        viewTreeObserver.addOnScrollChangedListener(scroll)
        viewTreeObserver.addOnGlobalLayoutListener(layout)
        windowVisible = windowVisibility == VISIBLE
        var gateRan = false
        unwatchGate?.invoke()
        unwatchGate = ctx.whileShown.eachTime {
            gateRan = true
            if (isAttachedToWindow) updatePlayback()
        }
        if (!gateRan) updatePlayback()
    }

    override fun onDetachedFromWindow() {
        unwatchGate?.invoke()
        unwatchGate = null
        media.detach()
        viewTreeObserver.removeOnScrollChangedListener(scroll)
        viewTreeObserver.removeOnGlobalLayoutListener(layout)
        windowVisible = false
        feed?.stop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        updatePlayback()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updatePlayback()
    }

    private fun updatePlayback() {
        val camera = feed ?: return
        card.guardedCallback("camera") {
            val awake = !paused && !media.asleep && windowVisible && isShown && ctx.whileShown.now
            if (awake) camera.prefetchOnOpen()
            if (awake && !camera.isRunning && CameraRest.layoutPendingInsideView(this)) return@guardedCallback
            val opening = openingPopUp()
            val inView = if (opening != null) onScreenAfterPopUpSlide(opening, rootView.height) else cameraVisible(rect)
            val visible = awake && inView
            if (visible) camera.start()
            // setActive also stops the snapshot timer when the header scrolls out of view.
            camera.setActive(visible)
        }
    }
}
