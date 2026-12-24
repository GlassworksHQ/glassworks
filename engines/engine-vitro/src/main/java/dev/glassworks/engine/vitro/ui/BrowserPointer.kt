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

    private val FINE = intArrayOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_STYLUS, InputDevice.SOURCE_TOUCHPAD, InputDevice.SOURCE_TRACKBALL)
    private val COARSE = intArrayOf(InputDevice.SOURCE_TOUCHSCREEN, InputDevice.SOURCE_JOYSTICK)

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
}

/**
 * Whether HA's page in GeckoView on this device styles for a coarse pointer (the chart legend's 40 px rows): never
 * on a frame without touch ([dev.glassworks.frame.Frame.input]), else as GeckoView reads Android's input devices
 * ([BrowserPointer]). A touchscreen that also takes a stylus, as the emulator's does, is a fine pointer there, and
 * HA draws for a mouse.
 */
internal fun Activity.touchScreen(): Boolean =
    (applicationContext as? GlassworksApp)?.glassworks?.frame?.input != Input.NONE && BrowserPointer.coarse()
