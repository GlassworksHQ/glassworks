/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The keypad for a code on pages of several sizes (CSS px) and densities, with a short and a long title, for a PR's screenshots.
 * Only with `-PvitroMockupDir=<dir>` (`./gradlew :engine-vitro:testDebugUnitTest --tests '*CodeDialogMockups*' -PvitroMockupDir=<dir>`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeDialogMockups {
    private val dir: String? = System.getProperty("vitro.mockupDir")

    @Test
    fun keypads() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        for ((w, h, density) in listOf(
            Triple(480, 480, 1f), Triple(480, 480, 1.5f), Triple(320, 320, 1.5f), Triple(480, 800, 1f), Triple(960, 540, 1f), Triple(480, 440, 1f), Triple(640, 360, 1f),
        )) {
            draw(w, h, density, "short", "Disarm")
            draw(w, h, density, "long", "Disarm the alarm of the house and of the garden house behind it")
        }
    }

    private fun draw(w: Int, h: Int, density: Float, name: String, title: String) {
        RuntimeEnvironment.setQualifiers("w${w}dp-h${h}dp-${if (w > h) "land" else "port"}-${(density * 160).roundToInt()}dpi")
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        MdiIcons.init(activity)
        MdiIcons.catalogSize()
        val view = EnterCodeView(testContext(activity, theme = testTheme(dark = false)), numeric = true, title = title, submitText = "Disarm", onSubmit = {}, onCancel = {})
        val width = (w * density).roundToInt()
        val height = (h * density).roundToInt()
        repeat(2) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            ShadowLooper.idleMainLooper()
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFFFAFAFA.toInt())
        view.draw(canvas)
        File(dir!!).mkdirs()
        File(dir, "code-${w}x$h-${density}x-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
