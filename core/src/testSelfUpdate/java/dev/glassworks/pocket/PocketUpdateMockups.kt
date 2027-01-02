/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Pocket's settings with each state of an update. Skipped unless -Ps1MockupDir says where the pictures go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketUpdateMockups {
    private val dir = System.getProperty("s1.mockupDir")

    @After fun reset() {
        Language.reset()
        RuntimeEnvironment.setFontScale(1f)
    }

    private val looks = mapOf(
        "light" to OverlayLook(Themes.haPalette(Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()), accentChosen = false)),
        "dark" to OverlayLook(Themes.haPalette(Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()), accentChosen = false)),
    )

    private fun save(name: String, look: OverlayLook, updates: PocketUpdates?, heightDp: Int = 760) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val home = Home("home", "Harbour House", address = HomeAddress("http://homeassistant.local:8123", ""))
        val now = PocketSettings.Now({ home }, { listOf(home) }, { "Default" }, true, "1.3.0", true, false, updates)
        val settings = PocketSettings(activity, now, look, object : PocketSettings.Actions {
            override fun back() = Unit
            override fun openWith(option: String) = Unit
            override fun drawWithVitro(on: Boolean) = Unit
            override fun openHomeAssistantApp() = Unit
            override fun useAsWallPanel() = Unit
            override fun signOut() = Unit
            override fun openHome(id: String) = Unit
            override fun addHome() = Unit
            override fun addresses() = Unit
            override fun removeHome() = Unit
        })
        activity.setContentView(settings)
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        val w = (WIDTH_DP * dp).toInt()
        val h = (heightDp * dp).toInt()
        settings.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        settings.layout(0, 0, w, h)
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        settings.draw(Canvas(image))
        File(dir!!, "settings").apply { mkdirs() }.resolve("$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun states() {
        assumeTrue(dir != null)
        for ((look, colors) in looks) {
            save("$look-before", colors, null)
            for ((name, state) in UpdateStates.all) save("$look-$name", colors, UpdateStates.updates(state))
        }
    }

    @Test fun longWordsAndLargeText() {
        assumeTrue(dir != null)
        Language.setProfile("de")
        for (name in listOf("available", "permission", "failed-release")) save("de-$name", looks.getValue("light"), UpdateStates.updates(UpdateStates.all.getValue(name)))
        RuntimeEnvironment.setFontScale(2f)
        for (name in listOf("available", "permission", "failed-release")) save("de-200-$name", looks.getValue("dark"), UpdateStates.updates(UpdateStates.all.getValue(name)))
    }

    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    fun germanAtThreeXAndLargeText() {
        assumeTrue(dir != null)
        Language.setProfile("de")
        RuntimeEnvironment.setFontScale(2f)
        for (name in listOf("available", "permission", "failed-network", "failed-release", "downloading")) {
            save("de-3x-200-$name", looks.getValue("dark"), UpdateStates.updates(UpdateStates.all.getValue(name)))
        }
    }

    private companion object {
        /** Home Assistant's drawer, which the settings lie over. */
        const val WIDTH_DP = 256
    }
}
