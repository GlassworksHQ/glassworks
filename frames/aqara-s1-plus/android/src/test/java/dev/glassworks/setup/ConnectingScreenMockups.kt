/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.ViewGroup
import dev.glassworks.auth.HaAuth
import dev.glassworks.i18n.Language
import dev.glassworks.ui.Mockup
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Connecting screen states across panel shapes (#4926): 480x480 without a boot scale floor,
 * 1440x720 (S1), 1080x1920 upright, plus German and 1.3x font scale on 480x480.
 *
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ConnectingScreenMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectingScreenMockups {

    @Before fun prepare() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    private fun states(): List<Pair<String, LoadingOverlay.State>> = listOf(
        "connecting" to LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"),
        "offline" to LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
        "unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", SystemClock.elapsedRealtime() + 15_000L),
        "denied" to LoadingOverlay.State.Offline(
            title = HaAuth.deniedTitle(),
            detail = HaAuth.deniedMessage("User is not active"),
            action = HaAuth.deniedRetry(),
            secondaryAction = HaAuth.deniedSwitchAccount(),
        ),
    )

    private fun renderAll(prefix: String, w: Int, h: Int, floor: Float = 0f) {
        for ((name, state) in states()) {
            val a = Mockup.activity()
            val o = LoadingOverlay(a, scaleFloor = floor)
            a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
            o.show(state)
            o.previewBoot(LoadingOverlay.BOOT_END_MS)
            o.previewPhase(0.3f)
            Mockup.layout(o, w, h)
            // Single-line un-ellipsized TextViews centre their horizontal scroll in onPreDraw at the final size.
            Mockup.label(o, o.lineText).onPreDraw()
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            o.draw(Canvas(b))
            val out = File(Mockup.dir!!).apply { mkdirs() }
            File(out, "$prefix-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    fun square480() = renderAll("square-480", 480, 480)

    @Test
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    fun square480German() {
        Language.setProfile("de")
        try {
            renderAll("square-480-de", 480, 480)
        } finally {
            Language.reset()
        }
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    fun square480FontScale13() {
        RuntimeEnvironment.setFontScale(1.3f)
        Language.setProfile("de")
        try {
            renderAll("square-480-de-fs13", 480, 480)
        } finally {
            Language.reset()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    fun nspanelGen2() = renderAll("nspanel-gen2", 480, 480, floor = 1.1f)

    @Test
    fun wide1440() = renderAll("wide-1440", 1440, 720)

    @Test
    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun upright1080() = renderAll("upright-1080", 1080, 1920)
}
