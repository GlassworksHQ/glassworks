/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.setup.ShardsNote
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The buttons on the cards beside the settings corner keep the room around their words whatever theme they take. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HintButtonsTest {
    private val picks = listOf(Themes.Pick(Themes.GLASSWORKS, dark = true), Themes.Pick(Themes.GLASSWORKS, dark = false), Themes.Pick(Themes.AURORA, dark = true))

    @Test fun gotItKeepsItsRoomInEveryTheme() = atEachDensity { a ->
        var pick = picks.first()
        val hint = CornerHint(a).apply { theme = { pick } }
        hint.show(true)
        eachTheme({ pick = it; hint.applyTheme() }, hint, "Got it", top = 15f)
    }

    @Test fun theShardsNoteKeepsItsRoomInEveryTheme() = atEachDensity { a ->
        var pick = picks.first()
        val note = ShardsNote(a).apply { theme = { pick } }
        note.show(ShardsNote.Says("Photos is ready", "Starts after a restart.", emptyList(), restart = true))
        eachTheme({ pick = it; note.applyTheme() }, note, "Got it", top = 10f)
    }

    private fun eachTheme(take: (Themes.Pick) -> Unit, card: View, says: String, top: Float) {
        val g = Glass(card.context)
        val button = views(card).filterIsInstance<TextView>().single { it.text.toString() == says }
        for (pick in picks) {
            val before = button.background
            take(pick)
            if (pick !== picks.first()) assertNotSame("${pick.id}: it took the theme", before, button.background)
            card.measure(makeMeasureSpec(g.px(800f), EXACTLY), makeMeasureSpec(g.px(480f), EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val at = "${pick.id} at ${g.dp}"
            assertEquals(at, listOf(g.px(18f), g.px(top), g.px(18f), g.px(top)), listOf(button.paddingLeft, button.paddingTop, button.paddingRight, button.paddingBottom))
            val words = button.paint.measureText(says)
            assertTrue("$at: ${button.width} px for $words px of words", button.width >= words + 2 * g.px(18f))
            assertTrue("$at: a finger's height, ${button.height}", button.height >= g.px(48f))
        }
    }

    private fun atEachDensity(check: (Activity) -> Unit) {
        for (density in listOf("mdpi", "tvdpi", "hdpi", "xhdpi", "420dpi")) {
            RuntimeEnvironment.setQualifiers("w960dp-h600dp-land-$density")
            Robolectric.buildActivity(Activity::class.java).setup().use { check(it.get()) }
        }
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
}
