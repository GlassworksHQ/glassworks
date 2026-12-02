/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Bubble Card's name with `scrolling_effect: false`, which Bubble sets to `-webkit-line-clamp: 2` (`text-scrolling.js`'s
 * `applyNonScrollingLayout`), laid out as GeckoView does at the S1's 1.5x (device parity case
 * m-bubble-state-wrap-sensor-long-name, #1311). Native graphics: the line breaks need real text widths.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class BubbleWrapTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun bubble(name: String): BubbleCardView {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.t", "21.42", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C", "device_class" to "temperature"), lastChanged = (NOW - 120_000L) / 1000.0))
        }
        val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "sensor.t", "scrolling_effect": false, "name": "$name"}"""
        return BubbleCardView(context(store), LovelaceParser.parseCard(JSONObject(json))).also { ShadowLooper.idleMainLooper() }
    }

    /** The card laid out [cssWidth] CSS px wide (at 1.5x), and its name line. */
    private fun BubbleCardView.nameAt(cssWidth: Int): BubbleTextLine {
        val dp = activity.resources.displayMetrics.density
        measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((56 * dp).toInt(), View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
        fun walk(v: View): BubbleTextLine? {
            if (v is BubbleTextLine && v.wholeText.startsWith("Upstairs")) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return walk(this)!!
    }

    @Test
    fun aWrappedNameEndsItsSecondLineWithItsOwnWordsNotAFillOfTheNext() {
        // At 150 px "Upstairs" fills the first line and "Guest" the second (the next word, "Bedroom", didn't fit it), and
        // GeckoView puts the "…" after "Guest": the device drew "Upstairs / Guest…". Android's END ellipsis drew "Guest Bed…".
        val name = "Upstairs Guest Bedroom Reading Nook Temperature Next To The Window By The Big Old Oak Desk"
        val b = bubble(name)
        val narrow = b.nameAt(150)
        assertEquals(name, narrow.wholeText.toString())
        assertEquals("Upstairs\nGuest…", narrow.text.toString())
        assertEquals(2, narrow.lineCount)
        // What TalkBack reads is the whole name.
        assertEquals(name, narrow.contentDescription.toString())
    }

    @Test
    fun aWrappedNameWideEnoughForTwoFullLinesKeepsAsMuchOfItsSecondAsFitsBeforeTheEllipsis() {
        // The device at 324 px: "…Window By Th…", the second line's own "The" trimmed for the "…".
        val b = bubble("Upstairs Guest Bedroom Reading Nook Temperature Next To The Window By The Big Old Oak Desk")
        val lines = b.nameAt(324).text.toString().split('\n')
        assertEquals(2, lines.size)
        assertTrue(lines[1], lines[1].endsWith("…") && lines[1].length > 20)
        // A name that fits one line is left as it is.
        val short = bubble("Upstairs Lamp")
        assertEquals("Upstairs Lamp", short.nameAt(324).text.toString())
    }

    private companion object {
        const val NOW = 1_794_478_080_000L
    }
}
