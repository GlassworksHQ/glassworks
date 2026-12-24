/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.provider.Settings
import android.text.Spanned
import android.text.style.RelativeSizeSpan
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

    @Test fun theLargeClocksHalfOfTheDayIsSmall() {
        Settings.System.putString(device.contentResolver, Settings.System.TIME_12_24, "12")
        val text = largeTime(device, Locale.US, morning) as Spanned
        val small = text.getSpans(0, text.length, RelativeSizeSpan::class.java).single()
        assertEquals("with its space", " AM", text.substring(text.getSpanStart(small), text.getSpanEnd(small)).replace('\u202f', ' ').replace('\u00a0', ' '))
        Settings.System.putString(device.contentResolver, Settings.System.TIME_12_24, "24")
        assertEquals(0, (largeTime(device, Locale.US, morning) as Spanned).getSpans(0, 5, RelativeSizeSpan::class.java).size)
    }
}
