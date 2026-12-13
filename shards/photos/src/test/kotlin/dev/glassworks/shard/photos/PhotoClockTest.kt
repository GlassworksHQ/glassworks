/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class PhotoClockTest {
    private val device get() = RuntimeEnvironment.getApplication()
    private val morning = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.DECEMBER, 13, 5, 4)
    }.time

    private fun time(language: String) = photoTime(device, Locale.forLanguageTag(language), morning)
        .replace('\u202f', ' ').replace('\u00a0', ' ')

    @Test fun automaticClockUsesThePanelsLanguageOnTheSameDevice() {
        Settings.System.putString(device.contentResolver, Settings.System.TIME_12_24, null)
        assertEquals("05:04", time("de"))
        assertEquals("5:04 AM", time("en-US"))
    }

    @Test fun androidsExplicitChoiceOverridesTheLanguageDefault() {
        Settings.System.putString(device.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals("05:04", time("en-US"))
        Settings.System.putString(device.contentResolver, Settings.System.TIME_12_24, "12")
        assertEquals("5:04 AM", time("de"))
    }
}
