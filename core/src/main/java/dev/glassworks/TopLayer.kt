/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.isPressOrMove
import dev.glassworks.engine.isTyped

/**
 * A layer with the screen to itself ([CoversScreen.hidesBehind], a call, a shard's own screen) takes every touch until it's gone. So
 * nothing that lies lower in [root] can be read by a screen reader, have the focus or hear a key either: one height decides all three.
 */
internal class TopLayer(
    private val root: FrameLayout,
    private val overlays: () -> List<PaneOverlay>,
    private val extensions: () -> PanelExtensions.Layer?,
    /** The setup screen or a menu that's open over the panes' layers, the highest of them. */
    private val menu: () -> View?,
) {
    /** A menu over such a layer covers it too. */
    private val floor: Float?
        get() = (overlays().mapNotNull { o -> o.view?.takeIf { (it as? CoversScreen)?.hidesBehind == true }?.z } +
            listOfNotNull(extensions()?.hidesBelow)).maxOrNull()?.let { maxOf(it, menu()?.z ?: it) }

    private fun under(v: View, floor: Float): Boolean {
        var at = v
        while (at.parent !== root) at = at.parent as? View ?: return false
        return at.z < floor
    }

    /** Takes what lies under such a layer out of [views]. */
    fun keepReachable(views: MutableList<View>) {
        val floor = floor ?: return
        views.removeAll { under(it, floor) }
    }

    /** The keys pressed for a layer, each a device and its code: their release is for it as well, or for nobody once it's gone. */
    private val taken = HashSet<Pair<Int, Int>>()

    /**
     * True for a key that isn't for what has the focus. The layer on top hears it first, unless a [menu] lies over them. Like
     * a finger that's down already, a key pressed before the layer came is let go where it was pressed.
     */
    fun takesKey(event: KeyEvent): Boolean {
        val key = event.deviceId to event.keyCode
        val press = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (press) taken -= key
        else if (key !in taken) return event.action == KeyEvent.ACTION_DOWN && floor?.let { f -> root.findFocus()?.let { under(it, f) } } == true
        if (event.action == KeyEvent.ACTION_UP) taken -= key
        val top = if (menu() != null) null else overlays().mapNotNull { it.view }
            .filter { v -> (v as? CoversScreen)?.let { it.coversScreen || it.hidesBehind } == true }.maxByOrNull { it.z } as? CoversScreen
        val heard = top?.takesKey(event) == true
        if (!press) return true
        if (!heard && !bringsFocusUp(event)) return false
        taken += key
        return true
    }

    /** With the focus still under such a layer, a key moves it up there and does nothing else. Esc goes on as Back then. */
    private fun bringsFocusUp(event: KeyEvent): Boolean {
        val floor = floor ?: return false
        if (!event.isTyped() && !event.isPressOrMove() && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return false
        if (root.findFocus()?.let { !under(it, floor) } == true) return false
        val found = (0 until root.childCount).map(root::getChildAt).filter { it.z >= floor && it.visibility == View.VISIBLE }
            .sortedBy { it.z }.any { it.requestFocus() }
        return !found || event.keyCode != KeyEvent.KEYCODE_ESCAPE
    }
}
