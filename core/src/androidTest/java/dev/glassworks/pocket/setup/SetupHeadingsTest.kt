/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.welcome.WelcomeScene
import java.util.Locale
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Android 10 rounds the advances of individual letters differently from the host's text renderer. */
@RunWith(AndroidJUnit4::class)
class SetupHeadingsTest {
    @Test fun largeFrenchHeadingsFitAtFractionalDensity() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val check = FutureTask {
            val app = runner.targetContext
            val config = Configuration(app.resources.configuration).apply {
                setLocale(Locale.FRENCH)
                densityDpi = 420
                fontScale = 2f
            }
            val context = ContextThemeWrapper(app.createConfigurationContext(config), android.R.style.Theme_Material_NoActionBar)
            val previous = Language.profile
            try {
                Language.setProfile("fr")
                val choice = SetupScene(context, Catalog("pocket")("pocket.setup.choose"))
                val question = choice.heading() as TextView
                val welcome = WelcomeScene(context, fitTitleWords = true).apply {
                    pocketLampBelowButton = false
                    show(button = true, still = true)
                }
                try {
                    for (width in listOf(320, 480, 320)) {
                        choice.place(width, 568)
                        wholeWords(question)
                        welcome.place(width, if (width == 320) 568 else 808)
                        val layers = (0 until welcome.childCount).map { welcome.getChildAt(it) }
                            .filterIsInstance<TextView>().filter { "Glassworks" in it.text }
                        assertEquals(2, layers.size)
                        layers.forEach(::wholeWords)
                        assertEquals(layers[0].textSize, layers[1].textSize, 0f)
                    }
                } finally {
                    welcome.gone()
                }
            } finally {
                Language.setProfile(previous)
            }
        }
        runner.runOnMainSync(check)
        check.get()
    }

    private fun View.place(w: Int, h: Int) {
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * resources.displayMetrics.density).roundToInt(), View.MeasureSpec.EXACTLY)
        measure(exact(w), exact(h))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun wholeWords(label: TextView) {
        val text = label.text
        assertTrue(label.lineCount > 0)
        for (line in 1 until label.lineCount) {
            val at = label.layout.getLineStart(line)
            if (at in 1 until text.length) {
                assertTrue("Word split at $at in $text", !text[at - 1].isLetterOrDigit() || !text[at].isLetterOrDigit())
            }
        }
    }
}
