package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.ImageView

/**
 * A still picture of the page that was on screen, held over the page while a browser engine loads the next one
 * ([dev.glassworks.engine.Page.keepsPageThroughLoad] false): a browser's next document paints its own first screen
 * (Home Assistant's launch screen) before it's ready, and without this the page would go blank under the
 * [LoadingBar]. MainActivity takes it with [dev.glassworks.engine.Page.capture] when the page change starts and drops
 * it when the new page says it's ready, or when the connecting screen takes over.
 *
 * It holds one bitmap at the screen's size (about 4 MB on the S1) and recycles it when it goes. Touches on it go
 * nowhere: the page they would land on is gone, and the new one isn't drawn yet.
 */
class PageHold(context: Context) : ImageView(context) {

    private var picture: Bitmap? = null

    /** A picture is on screen (it may be fading out). */
    val isShowing get() = picture != null && visibility == View.VISIBLE

    init {
        scaleType = ScaleType.FIT_XY
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = View.GONE
    }

    /** Shows [b], which this view now owns (it recycles it), in place of any picture before it. */
    fun show(b: Bitmap) {
        animate().cancel()
        val old = picture
        picture = b
        setImageBitmap(b)
        old?.takeIf { it !== b }?.recycle()
        alpha = 1f
        visibility = View.VISIBLE
    }

    /** A page change came while the picture fades out: it stays, as it was. */
    fun keep() {
        if (picture == null) return
        animate().cancel()
        alpha = 1f
        visibility = View.VISIBLE
    }

    /** Drops the picture: a short fade into the page under it when [fade], at once otherwise. */
    fun hide(fade: Boolean) {
        if (picture == null) return
        animate().cancel()
        if (fade && isAttachedToWindow && visibility == View.VISIBLE) {
            animate().alpha(0f).setDuration(FADE_MS).withEndAction { release() }.start()
        } else {
            release()
        }
    }

    private fun release() {
        visibility = View.GONE
        setImageDrawable(null)
        picture?.recycle()
        picture = null
    }

    override fun onDetachedFromWindow() {
        animate().cancel()
        release() // an activity that goes leaves no screen-sized bitmap behind
        super.onDetachedFromWindow()
    }

    companion object {
        private const val FADE_MS = 150L
    }
}
