/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.view.InputDevice
import dev.glassworks.GlassworksApp
import dev.glassworks.frame.Input

/**
 * Whether HA's page in GeckoView on this device matches `@media (pointer: coarse)`, decided as GeckoView decides it
 * from Android's input devices (`GeckoAppShell.getAllPointerCapabilities` and `getPointerCapabilities`, GeckoView 159).
 *
 * A device counts when it's a pointer (`InputDeviceUtils.isPointerTypeDevice`: any of the pointer, trackball, position
 * or joystick class bits). It's a fine pointer if it has a mouse, stylus, touchpad or trackball source, and only
 * otherwise a coarse one, if it's a touchscreen or a joystick. A touchscreen that also takes a stylus is fine: the
 * Android emulator's touchscreens do (sources `0x5002`), so HA's page there draws for a mouse. The primary pointer is
 * fine when any device is, as Blink also picks it, so the page is coarse only where every pointer is coarse.
 */
object BrowserPointer {
    private const val POINTER_CLASSES = 0x1E
    private const val COARSE_BIT = 1
    private const val FINE_BIT = 2
    private const val HOVER_BIT = 4

    private val FINE = intArrayOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_STYLUS, InputDevice.SOURCE_TOUCHPAD, InputDevice.SOURCE_TRACKBALL)
    private val COARSE = intArrayOf(InputDevice.SOURCE_TOUCHSCREEN, InputDevice.SOURCE_JOYSTICK)
    private val HOVER = intArrayOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_TOUCHPAD, InputDevice.SOURCE_TRACKBALL, InputDevice.SOURCE_JOYSTICK)

    private fun has(sources: Int, source: Int) = sources and source == source

    /** Whether a page sees a coarse primary pointer on a device whose input devices have these [sources]. */
    fun coarse(sources: List<Int>): Boolean {
        val pointers = sources.filter { it and POINTER_CLASSES != 0 }
        val fine = pointers.any { s -> FINE.any { has(s, it) } }
        val coarse = pointers.any { s -> COARSE.any { has(s, it) } }
        return coarse && !fine
    }

    /** [coarse] for this device's input devices now. */
    fun coarse(): Boolean = coarse(InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it)?.sources })

    /**
     * Whether a page sees `@media (hover: hover)` on a device whose input devices have these [sources]
     * (`GeckoAppShell.getPointerCapabilities` + `nsLookAndFeel.cpp` `PrimaryPointerCapabilities`, GeckoView 159).
     * A stylus is fine but does not hover; any coarse device drops hover from the primary pointer.
     */
    fun hover(sources: List<Int>): Boolean {
        var all = 0
        for (s in sources) {
            if (s and POINTER_CLASSES == 0) continue
            if (FINE.any { has(s, it) }) all = all or FINE_BIT
            else if (COARSE.any { has(s, it) }) all = all or COARSE_BIT
            if (HOVER.any { has(s, it) }) all = all or HOVER_BIT
        }
        val primary = if (all and COARSE_BIT != 0) COARSE_BIT else all
        return primary and HOVER_BIT != 0
    }

    /** [hover] for this device's input devices now. */
    fun hover(): Boolean = hover(InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it)?.sources })
}

/**
 * Whether HA's page in GeckoView on this device styles for a coarse pointer (the chart legend's 40 px rows): never
 * on a frame without touch ([dev.glassworks.frame.Frame.input]), else as GeckoView reads Android's input devices
 * ([BrowserPointer]). A touchscreen that also takes a stylus, as the emulator's does, is a fine pointer there, and
 * HA draws for a mouse.
 */
internal fun Activity.touchScreen(): Boolean =
    (applicationContext as? GlassworksApp)?.glassworks?.frame?.input != Input.NONE && BrowserPointer.coarse()
