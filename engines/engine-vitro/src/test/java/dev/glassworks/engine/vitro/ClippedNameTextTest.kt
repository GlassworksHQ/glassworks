/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.util.TypedValue
import dev.glassworks.engine.vitro.cards.ClippedNameText
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A logbook name cut bare at its box ([ClippedNameText]): which of its letters the device run reads as shown, from where
 * GeckoView lays each one out (`GeckoBareCut`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ClippedNameTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    /** The letters whose middle lies in the box, 0 to [boxPx], as the dump reads them ([ShownChars]). */
    private fun shown(view: ClippedNameText, boxPx: Float): String = buildString {
        for (i in view.text.indices) {
            val (l, r) = view.drawnSpan(i) ?: continue
            if ((l + r) / 2 in 0f..boxPx) append(view.text[i])
        }
    }

    /** A name in a Hebrew page ([rtl]: HA's `direction: rtl`, from the page's language) or an English one. */
    private fun name(text: String, rtl: Boolean, boxCss: Float): ClippedNameText {
        val density = activity.resources.displayMetrics.density
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        return ClippedNameText(activity, density).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f * density)
            setText(text)
            fitName(boxCss)
        }
    }

    /**
     * #3110's run (#3116): in a Hebrew page, "דלת" cut bare at a 6 CSS px box shows its first letter, on the right, where
     * GeckoView starts a right-to-left line. Read from the left as a left-to-right page lays it out, the dump kept its
     * last letter, "ת", where the strip showed "ד".
     */
    @Test
    fun aRightToLeftPagesNameCutBareShowsItsFirstLetters() {
        val density = activity.resources.displayMetrics.density
        assertEquals("ד", shown(name("דלת", rtl = true, boxCss = 6f), 6f * density))
    }

    /** In a left-to-right page the same name shows its visual left, its last letter, as GeckoView draws it (#3035). */
    @Test
    fun aLeftToRightPagesHebrewNameCutBareShowsItsVisualLeft() {
        val density = activity.resources.displayMetrics.density
        assertEquals("ת", shown(name("דלת", rtl = false, boxCss = 6f), 6f * density))
    }
}
