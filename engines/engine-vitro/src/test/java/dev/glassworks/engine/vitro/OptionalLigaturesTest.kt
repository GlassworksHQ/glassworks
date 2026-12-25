/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.LogbookValueText
import dev.glassworks.engine.vitro.cards.TodoText
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.cssWrap
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.optionalLigaturesMatter
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

/**
 * CSS turns a text's optional ligatures off under any letter spacing (cssFontFeatures), and Android 10's minikin
 * shapes a text with feature settings again on every measure and draw (it keeps no cache for it). Vitro turns them off
 * only where they could join a pair: in the faces whose only ones are "fi" and "fl", a text that has one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class OptionalLigaturesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** The pairs of printable ASCII and Latin-1 characters [face] shapes differently with its optional ligatures off. */
    private fun ligatures(face: Typeface): Set<String> {
        val chars = ((0x21..0x7E) + (0xA0..0x17F)).map { it.toChar() }
        val on = TextPaint().apply { typeface = face; textSize = 40f }
        val off = TextPaint().apply { typeface = face; textSize = 40f; fontFeatureSettings = NO_OPTIONAL_LIGATURES }
        val a = FloatArray(2)
        val b = FloatArray(2)
        val found = sortedSetOf<String>()
        for (x in chars) for (y in chars) {
            val s = charArrayOf(x, y)
            on.getTextRunAdvances(s, 0, 2, 0, 2, false, a, 0)
            off.getTextRunAdvances(s, 0, 2, 0, 2, false, b, 0)
            if (a[0] != b[0] || a[1] != b[1]) found += String(s)
        }
        return found
    }

    @Test fun theFacesTakenAsFiFlOnlyJoinNoOtherPair() {
        val faces = mapOf(
            "Roboto 400" to VitroFonts.system(400), "Roboto 500" to VitroFonts.system(500), "Roboto 700" to VitroFonts.system(700),
            "Inter 400" to VitroFonts.typeface(activity, 400, 14f), "Inter 600" to VitroFonts.typeface(activity, 600, 24f),
            "serif" to VitroFonts.typeface(activity, 400, 14f, fontFamily = "serif"),
            "monospace" to VitroFonts.typeface(activity, 400, 14f, fontFamily = "monospace"),
        )
        for ((name, face) in faces) {
            assertTrue("$name is taken as fi/fl only", VitroFonts.fiFlOnly(face))
            val found = ligatures(face)
            assertTrue("$name joins only fi and fl: $found", found.all { it == "fi" || it == "fl" })
        }
        // The scan sees ligatures at all: Roboto joins "fi".
        assertTrue(ligatures(VitroFonts.system(400)).contains("fi"))
    }

    @Test fun cursiveJoinsMoreAndKeepsTheRuleOnEveryText() {
        val cursive = VitroFonts.typeface(activity, 400, 14f, fontFamily = "cursive")
        assertFalse(VitroFonts.fiFlOnly(cursive))
        assertTrue("Android's cursive joins more than fi and fl", ligatures(cursive).any { it != "fi" && it != "fl" })
        assertTrue(optionalLigaturesMatter("Kitchen", cursive))
    }

    @Test fun aSpacedTextTurnsLigaturesOffOnlyWhenItHasAPairToJoin() {
        val v = GeckoCutText(activity).apply { cssTypeface = VitroFonts.system(400) }
        v.setCssLetterSpacing(0.007f)
        v.text = "Living Room Light"
        assertNull("nothing to join: plain settings, minikin's cache", v.fontFeatureSettings)
        v.text = "Office Blinds"
        assertEquals(NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
        v.text = "Kitchen"
        assertNull(v.fontFeatureSettings)
        // Another face: cursive joins "th" too, and any text keeps the rule.
        v.cssTypeface = VitroFonts.typeface(activity, 400, 14f, fontFamily = "cursive")
        assertEquals(NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
        // No spacing: the text's own settings alone.
        v.cssTypeface = VitroFonts.system(400)
        v.text = "Office"
        v.setCssLetterSpacing(0f)
        assertNull(v.fontFeatureSettings)
    }

    @Test fun aTextsOwnFeaturesStay() {
        val v = GeckoCutText(activity).apply { cssTypeface = VitroFonts.system(400); fontFeatureSettings = "'tnum'" }
        v.setCssLetterSpacing(0.03f)
        v.text = "12:30"
        assertEquals("'tnum'", v.fontFeatureSettings)
        v.text = "fluff 12:30"
        assertEquals("$NO_OPTIONAL_LIGATURES, 'tnum'", v.fontFeatureSettings)
    }

    @Test fun aPlainTextViewKeepsTheRuleOnEveryText() {
        // Only a GeckoCutText picks by its text; a TextWatcher would make a plain one's text editable, which doesn't ellipsize.
        val v = TextView(activity).apply { cssTypeface = VitroFonts.system(400) }
        v.text = "Living Room Light"
        v.setCssLetterSpacing(0.007f)
        assertEquals(NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
    }

    /** GeckoView's lines are as wide as their letters, so "Main Office" takes two where it fits on one with "ffi" joined (#3509). */
    @Test fun aTextThatWrapsBreaksWhereItsLettersApartDo() {
        val ctx = testContext(activity)
        val wrapping = mapOf(
            "GeckoWrapText" to GeckoWrapText(activity),
            "a block" to cssBlockText(ctx, 14f, 0),
            "a label that wraps" to cssText(ctx, 14f, 0).apply { cssWrap() },
            "a to-do item" to TodoText(activity).apply { cssWrap() },
            "a logbook value" to LogbookValueText(activity).apply { cssWrap() },
        )
        for ((what, v) in wrapping) {
            v.cssTypeface = VitroFonts.system(400)
            v.setTextSize(TypedValue.COMPLEX_UNIT_PX, 60f)
            v.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) // a second text asks for them
            fun wide(features: String?) = TextPaint(v.paint).apply { fontFeatureSettings = features }.measureText("Main Office")
            val box = ceil(wide(null)).toInt()
            assertTrue("$what: the letters apart need more than $box", wide(NO_OPTIONAL_LIGATURES) > box + 1)
            fun lines(text: String): Int {
                v.text = text
                v.measure(View.MeasureSpec.makeMeasureSpec(box, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                return v.layout.lineCount
            }
            assertEquals(what, 2, lines("Main Office"))
            assertEquals("$what: nothing to join", 1, lines("Main Desk"))
            assertNull("$what: so nothing Android 10 would shape again each time", v.fontFeatureSettings)
        }
    }

    /** A clamped text shows less than it has: the letters it measures with are the whole text's all along. */
    @Test fun aCutTextKeepsTheLettersOfAllOfIt() {
        val v = GeckoWrapText(activity).apply { cssTypeface = VitroFonts.system(400); clampLines = 1; text = "Living room and the office" }
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertFalse("cut before the pair: ${v.text}", "f" in v.text)
            assertEquals(NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
        }
        v.setCssLetterSpacing(0f)
        assertEquals("no spacing changes nothing", NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
    }

    @Test fun anUnspacedLineSetAsASpacedOneDoesTheSame() {
        val v = GeckoCutText(activity).apply { cssTypeface = VitroFonts.system(400); cssNoOptionalLigatures() }
        v.text = "Office"
        assertEquals(NO_OPTIONAL_LIGATURES, v.fontFeatureSettings)
        v.text = "Hallway"
        assertNull(v.fontFeatureSettings)
    }
}
