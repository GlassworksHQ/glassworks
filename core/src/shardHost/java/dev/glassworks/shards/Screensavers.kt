/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.ScreensaverHost

private val panelText = Catalog("panel")

/** One registration per shard session. A retained media reader expires with its view. */
internal class IdleHost(
    val id: String,
    val name: String,
    private val network: Boolean,
    private val starting: () -> Boolean,
    private val guard: (() -> Unit) -> Unit,
) : ScreensaverHost {
    private lateinit var screensaver: Screensaver
    val registered get() = ::screensaver.isInitialized
    private var frame: FrameLayout? = null
    val showing: Boolean get() = frame != null
    private var over: AutoCloseable? = null
    @Volatile private var access: HomeAssistantMedia? = null
    private val rate = PhotoRate()

    override fun register(screensaver: Screensaver) {
        check(Looper.myLooper() == Looper.getMainLooper() && starting() && !registered)
        this.screensaver = screensaver
    }

    /**
     * [above] puts what Core shows over the shard's view into the layer it gets, until that's closed. [wake]: someone
     * closed the screensaver without a touch Core sees first, with TalkBack.
     */
    fun show(root: FrameLayout, above: (FrameLayout) -> AutoCloseable? = { null }, wake: () -> Unit = {}) {
        if (frame != null) return
        val reader = HaPhotos(rate) { reader -> network && access === reader }
        // Keep even an elevated child below the other overlays by nesting it inside Core's layer.
        val layer = FrameLayout(root.context).apply {
            elevation = 6f * resources.displayMetrics.density
            setBackgroundColor(android.graphics.Color.BLACK)
            // Core takes a gesture that starts here ([WakeTouch]), and ends one that began on the dashboard. What still gets here
            // stops at this layer: what it would hit is out of sight.
            setOnClickListener { wake() }
            // TalkBack's double tap comes as a click, not a touch. It says "Screensaver, double-tap to close".
            contentDescription = panelText("panel.screensaver.name")
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, panelText("panel.screensaver.close")))
                }
            }
        }
        frame = layer
        access = reader
        guard {
            val view = screensaver.create(root.context, reader)
            if (frame === layer) {
                layer.addView(view, -1, -1)
                root.addView(layer, -1, -1)
                // TalkBack goes on here: it could still press what it stood on.
                layer.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
        if (layer.parent == null) hide() else over = above(layer)
    }

    fun hide() {
        val layer = frame ?: return
        frame = null
        access = null
        (layer.parent as? FrameLayout)?.removeView(layer)
        over?.close()
        over = null
        guard { screensaver.onHidden() }
    }
}

/** Main thread. The screen policy owns time and power. This never wakes a display or extends its deadline. */
internal class IdleDisplay(
    private val root: FrameLayout,
    private val selected: () -> IdleHost?,
    private val delayMs: Long,
    private val covered: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    /** What Core shows over the shard's view ([IdleHost.show]). */
    private val above: (FrameLayout) -> AutoCloseable? = { null },
    /** Someone closed it with TalkBack: as good as a touch to the screen's own clock. */
    private val woken: () -> Unit = {},
    /**
     * A shard shows something full screen in the screensaver's place ([FullScreens]). That's no interruption: when it goes,
     * a screensaver that's due comes straight back, without its delay again.
     */
    private val replaced: () -> Boolean = { false },
    /**
     * The screensaver hides the page from its next frame on (true), or is about to go (false): the page can stop
     * drawing meanwhile, and is up to date before anyone sees it again (#3942).
     */
    private val coversPage: (Boolean) -> Unit = {},
) : ViewTreeObserver.OnPreDrawListener {
    private var active: IdleHost? = null
    private var earliest = 0L

    private var interrupted = false

    /** How long the panel had been idle at the last count. */
    var idleFor = 0L
        private set

    val showing: Boolean get() = active != null

    // A long call or notification can cover the entire delay without ever waking the display.
    // Count from the first uncovered tick, even if there wasn't a view to dismiss.
    private fun interrupted(): Boolean {
        val blocked = covered()
        if (interrupted && !blocked) earliest = now() + delayMs
        interrupted = blocked
        return blocked
    }

    fun idle(elapsed: Long) {
        idleFor = elapsed
        if (replaced()) {
            leave()
            return
        }
        if (elapsed == 0L) {
            // The count starts anew and says by itself when it's due: a screen that went dark can come back to the screensaver,
            // whatever was in front as it did.
            interrupted = false
            earliest = 0
            leave()
            return
        }
        if (interrupted()) {
            dismiss()
            return
        }
        if (elapsed < delayMs) {
            leave()
            return
        }
        val provider = selected()
        if (active === provider) return
        dismiss()
        if (provider == null || now() < earliest) return
        active = provider
        root.viewTreeObserver.addOnPreDrawListener(this)
        provider.show(root, above) {
            dismiss()
            woken()
        }
        if (provider.showing) coversPage(true) else dismiss()
    }

    /** Stop hidden work before the covering overlay draws, even between policy ticks. */
    override fun onPreDraw(): Boolean {
        if (replaced()) leave() else if (interrupted() || active !== selected()) dismiss()
        return true
    }

    fun dismiss(): Boolean {
        if (!leave()) return false
        earliest = now() + delayMs
        return true
    }

    /** What took its place is gone: a screensaver that's due shows now, not a moment after the dashboard did. */
    fun resume() = idle(idleFor)

    /** Takes it down without starting its delay again. */
    fun leave(): Boolean {
        val provider = active ?: return false
        active = null
        root.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        coversPage(false)
        provider.hide()
        return true
    }
}

/** Swallow the whole gesture that revealed the dashboard, even if preferences change before UP. */
internal class WakeTouch {
    private var consuming = false

    inline fun consume(action: Int, dismiss: () -> Boolean): Boolean {
        if (action == MotionEvent.ACTION_DOWN) consuming = dismiss()
        val handled = consuming
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) consuming = false
        return handled
    }
}
