package dev.glassworks.engine.gecko

import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.InputDeviceBuilder
import org.robolectric.shadows.ShadowInputEvent

/** Keys as Android sends them for a device: somebody's [keyboard], or a panel's own [parts] (its buttons, a radar, a remote's arrows). */
class KeyDevices(context: Context) {
    private val devices = shadowOf(context.getSystemService(InputManager::class.java))
    private fun add(id: Int, name: String, type: Int) = id.also { devices.addInputDevice(InputDeviceBuilder.newBuilder().setId(id).setName(name).setSources(InputDevice.SOURCE_KEYBOARD).setKeyboardType(type).build()) }
    private val keyboardId = add(701, "USB keyboard", InputDevice.KEYBOARD_TYPE_ALPHABETIC)
    private val virtualId = add(KeyCharacterMap.VIRTUAL_KEYBOARD, "Virtual", InputDevice.KEYBOARD_TYPE_ALPHABETIC)
    private val partsId = add(702, "gpio_keys", InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC)

    fun keyboard(action: Int, code: Int, repeat: Int = 0) = key(action, code, repeat, keyboardId)
    fun parts(action: Int, code: Int) = key(action, code, 0, partsId)
    /** `adb shell input keyevent`, say. */
    fun injected(action: Int, code: Int) = key(action, code, 0, virtualId)
    fun withoutDevice(action: Int, code: Int) = key(action, code, 0, 799)
    private fun key(action: Int, code: Int, repeat: Int, device: Int) = SystemClock.uptimeMillis().let { KeyEvent(it, it, action, code, repeat, 0, device, 0) }.also {
        // Android looks an event's device up by its id; Robolectric's event has to be told.
        Shadow.extract<ShadowInputEvent>(it).setDevice(InputDevice.getDevice(device))
    }
}
