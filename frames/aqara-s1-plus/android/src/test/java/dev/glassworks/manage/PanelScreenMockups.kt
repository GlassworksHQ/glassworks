/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the panel says on its screen for All panels and remote control ([IdentifyOverlay], [RemoteBanner]), made-up names. Skipped unless asked, as [CodeOverlayMockups]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelScreenMockups {
    @Before fun interFromSources() = Mockup.interFromSources()

    @Test fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify", Mockup.show(IdentifyOverlay.build(a, "Kitchen panel", "192.0.2.41") {}))
        // Remote control's banner, over a stand-in for the dashboard; without touch there's no Stop.
        Mockup.save("watch-banner", Mockup.show(android.widget.FrameLayout(a).apply {
            setBackgroundColor(0xFF2B3040.toInt())
            addView(RemoteBanner.build(a, "Alex", {}, watches = true), android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL))
        }))
        for ((name, stop) in listOf("remote-banner" to {}, "remote-banner-no-touch" to null)) {
            Mockup.save(name, Mockup.show(android.widget.FrameLayout(a).apply {
                setBackgroundColor(0xFF2B3040.toInt())
                addView(RemoteBanner.build(a, "Alex", stop), android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL))
            }))
        }
        for ((name, host, dismiss) in listOf(
            Triple("adb-banner", "alex@laptop", {}),
            Triple("adb-banner-unnamed", null, {}),
            Triple("adb-banner-no-touch", "alex@laptop", null),
        )) {
            Mockup.save(name, Mockup.show(android.widget.FrameLayout(a).apply {
                setBackgroundColor(0xFF2B3040.toInt())
                addView(AdbRequestBanner.build(a, host, dismiss), android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL))
            }))
        }
    }

    /** The ADB request banner fits inside a narrow screen without clipping its Dismiss button. */
    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun theAdbBannerFitsItsWindow() {
        val v = AdbRequestBanner.build(Mockup.activity(), "alex@workstation.local", {}) as android.view.ViewGroup
        val most = { px: Int -> android.view.View.MeasureSpec.makeMeasureSpec(px, android.view.View.MeasureSpec.AT_MOST) }
        v.measure(most(720), most(1280))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val pill = v.getChildAt(0) as android.view.ViewGroup
        org.junit.Assert.assertTrue("${pill.top}..${pill.bottom} in ${v.height}", pill.top >= 0 && pill.bottom <= v.height && pill.left >= 0 && pill.right <= v.width)
        val dismiss = pill.getChildAt(pill.childCount - 1)
        org.junit.Assert.assertTrue("Dismiss is all there: ${dismiss.right} in ${pill.width}", dismiss.right <= pill.width && dismiss.width >= dismiss.minimumWidth && dismiss.width > 60)
    }

    /** The whole pill is in its window (an emulator run cut its lower edge off, 2026-12-24), a long name on a phone too. */
    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun theBannerFitsItsWindow() {
        val v = RemoteBanner.build(Mockup.activity(), "Alexandra Montgomery-Fitzgerald of the second floor", {}) as android.view.ViewGroup
        val most = { px: Int -> android.view.View.MeasureSpec.makeMeasureSpec(px, android.view.View.MeasureSpec.AT_MOST) }
        v.measure(most(720), most(1280))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val pill = v.getChildAt(0) as android.view.ViewGroup
        org.junit.Assert.assertTrue("${pill.top}..${pill.bottom} in ${v.height}", pill.top >= 0 && pill.bottom <= v.height && pill.left >= 0 && pill.right <= v.width)
        val words = pill.getChildAt(1) as android.widget.TextView
        org.junit.Assert.assertTrue(words.lineCount > 1)
        org.junit.Assert.assertEquals(words.length(), words.layout.getLineEnd(words.lineCount - 1))
        val stop = pill.getChildAt(pill.childCount - 1)
        org.junit.Assert.assertTrue("Stop is all there: ${stop.right} in ${pill.width}, ${stop.width} wide", stop.right <= pill.width && stop.width >= stop.minimumWidth && stop.width > 60)
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun narrow() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Mockup.activity()
        Mockup.save("identify-narrow", Mockup.show(IdentifyOverlay.build(a, "Upstairs hallway by the window", "192.0.2.42") {}), 720, 1280)
    }
}
