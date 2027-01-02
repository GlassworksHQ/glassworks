/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.GlassworksApp
import dev.glassworks.engine.vitro.model.MediaEnv
import dev.glassworks.frame.Input
import dev.glassworks.platform.Platform

/**
 * The browser window Home Assistant's page would have where [VitroView] is: its whole size, the sidebar and the header
 * included, however much of the display that is (#4159). Its media queries (columns, the header, `screen` conditions, a
 * web card's) and its `vw` and `vh` ask for this. Only a sections grid measures its own room, less the sidebar's.
 *
 * Before the first layout, and for a card outside a [VitroView] (tests), it's the display's.
 */
class HostViewport internal constructor(private val resources: Resources, internal val page: View? = null) {
    private var laidOutWidth = 0
    private var laidOutHeight = 0

    /** The view roots that hear of a new size: the [page], whose size it is, and a view over its screensaver ([IdleBlock]). */
    internal val roots = ArrayList(listOfNotNull(page))

    /** Whether the soft keyboard is open over the [page] (a test says it itself). */
    internal var keyboardOpen: () -> Boolean = { page?.keyboardOpen() == true }

    /** Whether GeckoView sees `@media (hover: hover)` on this device (a test says it itself). */
    internal var canHover: () -> Boolean = {
        (page?.context?.applicationContext as? GlassworksApp)?.glassworks?.frame?.input != Input.NONE && BrowserPointer.hover()
    }
        set(value) { field = value; cachedHover = null }

    /** Whether GeckoView sees `@media (prefers-color-scheme: dark)` (`GeckoSystemStateListener.isNightMode`, app config). */
    internal var prefersDark: () -> Boolean = {
        ((page?.context?.applicationContext?.resources ?: resources).configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
        set(value) { field = value; cachedDark = null }

    /** Registers [InputManager.InputDeviceListener] while the page is attached and hover was queried (a test captures it). */
    internal var watchInputDevices: (InputManager.InputDeviceListener) -> (() -> Unit)? = { listener ->
        val im = page?.context?.getSystemService(InputManager::class.java)
        if (im != null) {
            runCatching {
                im.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
                val unwatch: () -> Unit = { runCatching { im.unregisterInputDeviceListener(listener) } }
                unwatch
            }.getOrNull()
        } else null
    }

    @Volatile private var cachedHover: Boolean? = null
    @Volatile private var cachedDark: Boolean? = null
    private var hoverAsked = false
    private var lastAttachedHover: Boolean? = null
    private var unwatchInput: (() -> Unit)? = null
    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = inputDevicesChanged()
        override fun onInputDeviceRemoved(deviceId: Int) = inputDevicesChanged()
        override fun onInputDeviceChanged(deviceId: Int) = inputDevicesChanged()
    }

    init {
        page?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = onAttach()
            override fun onViewDetachedFromWindow(v: View) = onDetach()
        })
    }

    /** Cached `@media (hover: hover)` answer; reads input devices once until a device is added, removed or changed. */
    internal fun hover(): Boolean {
        cachedHover?.let { return it }
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        val value = canHover()
        cachedHover = value
        if (onMain) {
            hoverAsked = true
            if (page?.isAttachedToWindow == true && unwatchInput == null) unwatchInput = watchInputDevices(inputListener)
        } else if (page != null) {
            Handler(Looper.getMainLooper()).post {
                hoverAsked = true
                if (page.isAttachedToWindow && unwatchInput == null) unwatchInput = watchInputDevices(inputListener)
            }
        }
        return value
    }

    /** Cached `@media (prefers-color-scheme: dark)` answer; reads night mode again only after a configuration change. */
    internal fun dark(): Boolean = cachedDark ?: prefersDark().also { cachedDark = it }

    internal fun mediaEnv(): MediaEnv = MediaEnv(widthCss, heightCss, ::hover, ::dark)

    /** Clears the cached color scheme when the page's configuration changes (e.g. night mode). */
    internal fun configurationChanged() {
        cachedDark = null
    }

    /** Re-reads hover when Android reports an input device added, removed or changed, and refreshes the page if it flipped. */
    internal fun inputDevicesChanged() {
        val was = cachedHover
        val now = canHover()
        cachedHover = now
        if (was != null && was != now) (page as? VitroView)?.refreshScreen()
    }

    private fun onAttach() {
        if (!hoverAsked) return
        if (unwatchInput == null) unwatchInput = watchInputDevices(inputListener)
        val prev = lastAttachedHover
        lastAttachedHover = null
        if (prev != null && hover() != prev) (page as? VitroView)?.refreshScreen()
    }

    private fun onDetach() {
        lastAttachedHover = cachedHover
        unwatchInput?.invoke()
        unwatchInput = null
        cachedHover = null
        cachedDark = null
    }

    val widthPx: Int get() = if (laidOutWidth > 0) laidOutWidth else resources.displayWidthPx
    val heightPx: Int get() = if (laidOutHeight > 0) laidOutHeight else resources.displayHeightPx

    val widthCss: Float get() = css(widthPx)
    val heightCss: Float get() = css(heightPx)

    /** [px] in GeckoView's CSS px, its `innerWidth`: at 2.625x, 1920 px are 736, as Gecko rounds the density ([GeckoTextCut.appUnitsPerDevPx]). */
    internal fun css(px: Int): Float = px * GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density) / 60f

    /** In whole CSS px. */
    val widthDp: Int get() = widthCss.toInt()
    val heightDp: Int get() = heightCss.toInt()

    /** `(max-width: 450px), (max-height: 500px)`: Home Assistant's `mobile-aware-mixin`, its toasts and its chip rows. */
    val phoneSized: Boolean get() = widthCss <= 450f || heightCss <= 500f

    /**
     * The page is measured at [width] by [height] px: tells every [FollowsViewport] under [roots] if that's another size,
     * before they're measured themselves, so they and what they change are drawn at the new size at once. Nothing under
     * the page changes its size, so this can't come round again. A keyboard that opens may make the page lower: its height
     * stays then, so no condition turns while someone types.
     */
    internal fun resized(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width == laidOutWidth && height == laidOutHeight) return
        if (width == laidOutWidth && height < laidOutHeight && keyboardOpen()) return
        val was = widthPx to heightPx
        laidOutWidth = width
        laidOutHeight = height
        if (was == width to height) return
        roots.toList().forEach(::tell)
        watchers.toList().forEach { it() }
    }

    private val watchers = ArrayList<() -> Unit>()

    /** [onChange] at each new size, for what isn't a view ([FollowsViewport]), until what this returns is called. Main thread. */
    internal fun watch(onChange: () -> Unit): () -> Unit {
        watchers += onChange
        return { watchers -= onChange }
    }

    private fun tell(view: View) {
        (view as? FollowsViewport)?.viewportChanged()
        if (view !is ViewGroup) return
        // Collected first: what a view does when it's told may add or remove its siblings.
        val children = List(view.childCount, view::getChildAt)
        for (child in children) tell(child)
    }
}

/** Whether the soft keyboard covers part of this view's window. Before Android 11 only its size tells: far more than Android's bars. */
private fun View.keyboardOpen(): Boolean {
    if (Platform.hasWindowInsetsController) return rootWindowInsets?.let(Platform::imeBottom) ?: 0 > 0
    val visible = Rect().also(::getWindowVisibleDisplayFrame)
    return !visible.isEmpty && rootView.height - visible.height() > KEYBOARD_CSS * resources.displayMetrics.density
}

private const val KEYBOARD_CSS = 120f

/** The window of the page this card is in; the display outside a page (tests). */
internal val VitroCardContext.viewport: HostViewport get() = session.viewport ?: HostViewport(context.resources)

/** A view that reads its page's [viewport] and must look again when the page has another size. */
interface FollowsViewport {
    fun viewportChanged()
}

/**
 * Builds [container]'s view (its index [viewIndex]) again once the page has a size at which [answer], what its columns were
 * built from, is another: a turn, a split screen, a host that grows. Posted; a layout at the same
 * answer does nothing, nor does one that came back to it before the build, and the new tree starts from the new one.
 */
internal fun VitroView.rebuildWhenOther(container: View, viewIndex: Int, answer: () -> Any) {
    if (viewIndex < 0) return
    val built = answer()
    var asked = false
    val check = Runnable {
        if (asked || answer() == built) return@Runnable
        asked = true
        post {
            asked = false
            // Two answers of one view can change at once: the first build takes the [container] out, and is enough.
            if (container.isAttachedToWindow && answer() != built) rebuildForColumns(viewIndex)
        }
    }
    container.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> check.run() }
    if (container.isAttachedToWindow) addScreenCheck(check)
    container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = addScreenCheck(check)
        override fun onViewDetachedFromWindow(v: View) = removeScreenCheck(check)
    })
}
