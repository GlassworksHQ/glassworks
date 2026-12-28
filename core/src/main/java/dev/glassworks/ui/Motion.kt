/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import dev.glassworks.platform.AppWindow
import dev.glassworks.platform.Platform

/** Whether the screens animate: one answer for every view that loops. */
object Motion {
    /**
     * Whether animations run: the system's animator duration scale (Developer options, and 0 with Remove
     * animations), read from the setting, since ValueAnimator.areAnimatorsEnabled is API 26 and the legacy build
     * runs on API 23. From Android 8 on it's asked too ([AppWindow.animates]): a battery saver ends every animation while
     * the setting still says they're on.
     *
     * A view that loops (a ValueAnimator with an INFINITE repeat count) starts only when this is true, and draws a
     * still frame otherwise. Android 8 and later end such an animator at once when the scale is 0. Android 6 and 7
     * don't: the loop runs a whole cycle on every frame, forever, so the main thread is drawing all the time.
     * Android 6 and 7 are the legacy build's floor. There, the core's MainActivity never let its main thread go
     * idle with animations off, so Espresso couldn't launch it on CI's API 23 emulator (core-emulators.yml).
     */
    fun animatorsOn(context: Context): Boolean = AppWindow.animates && runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)

    /** The system's animator duration scale (0 when animations are off). */
    fun durationScale(context: Context): Float {
        if (!AppWindow.animates) return 0f
        val setting = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (setting <= 0f) return 0f
        return maxOf(setting, AppWindow.durationScale)
    }

    /**
     * A slow panel: Android calls it a low-memory device, or the app runs as a 32-bit process (the Aqara S1 Plus). It
     * keeps the moves that say something, and leaves out those that draw the whole screen again or never end.
     */
    fun slow(context: Context): Boolean = "64" !in Platform.processAbi || lowMemory(context)

    /** Android calls it a low-memory device. */
    fun lowMemory(context: Context): Boolean = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
}
