/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.BrowserPointer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [BrowserPointer]: `(pointer: coarse)` as GeckoView reads it from Android's input devices' sources. */
class BrowserPointerTest {
    private val touchscreen = 0x1002
    private val touchscreenWithStylus = 0x80005002.toInt() // the API 29 emulator's virtio_input_multi_touch
    private val keyboard = 0x301
    private val mouse = 0x2002
    private val touchpad = 0x100008

    @Test
    fun aPanelWithOnlyATouchscreenIsCoarse() {
        assertTrue(BrowserPointer.coarse(listOf(keyboard, touchscreen)))
    }

    @Test
    fun theEmulatorsStylusTouchscreenIsFine() {
        assertFalse(BrowserPointer.coarse(listOf(touchscreenWithStylus, keyboard, touchscreenWithStylus)))
    }

    @Test
    fun anyFinePointerWinsAsBlinksPrimaryPointerDoes() {
        assertFalse(BrowserPointer.coarse(listOf(touchscreen, mouse)))
        assertFalse(BrowserPointer.coarse(listOf(touchscreen, touchpad)))
    }

    @Test
    fun noPointerIsNotCoarse() {
        assertFalse(BrowserPointer.coarse(listOf(keyboard)))
        assertFalse(BrowserPointer.coarse(emptyList()))
    }
}
