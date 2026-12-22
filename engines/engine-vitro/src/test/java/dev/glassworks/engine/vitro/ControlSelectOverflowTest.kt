/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * `ha-control-select` in a row too narrow for its icons (a thermostat's seven modes at 150 px): nothing in its styles clips
 * an option's content, so each icon is whole over its neighbours and past the row's ends, and as every option is a
 * stacking context of its own (`z-index: 0`), a later one paints over an earlier one, its fill included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ControlSelectOverflowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private lateinit var select: HaControlSelect

    private fun ctx(dark: Boolean) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** The icons load on a thread of their own, and [MdiIcons.catalogSize] waits for them: until then an icon draws a stand-in. */
    @Before
    fun icons() {
        MdiIcons.init(activity)
        assertTrue("the icons loaded", MdiIcons.catalogSize() > 0)
    }

    @After
    fun english() = HaLocale.set(FrontendLocale(), notify = false)

    /**
     * Two options [option] CSS px wide each, a square over a bar, with [selected] selected, in a box as wide as they are
     * in the middle of a 60 px host: the host's pixels.
     */
    private fun draw(selected: String?, dark: Boolean = false, option: Float = 12f): Bitmap {
        val ctx = ctx(dark)
        select = HaControlSelect(ctx).apply {
            // The square is 15 px wide of the icon's 20, the bar 11.7 px by 1.7.
            setOptions(listOf("square" to "mdi:square", "bar" to "mdi:minus").map { (value, icon) -> HaControlSelect.Option(value, icon, null, value) {} })
            bind(selected, FILL, unavailable = false)
        }
        val width = (option * 2 * ctx.dp).roundToInt()
        val host = FrameLayout(activity).apply {
            clipChildren = false
            val column = FrameLayout(activity).apply { addView(select, FrameLayout.LayoutParams(width, ctx.px(42f))) }
            addView(column, FrameLayout.LayoutParams(width, ctx.px(42f), Gravity.CENTER))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(host, FrameLayout.LayoutParams(ctx.px(60f), ctx.px(42f))) })
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        return Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888).also { host.draw(Canvas(it)) }
    }

    /** The color [x] CSS px from the row's left, [up] CSS px over the middle of its height. */
    private fun Bitmap.at(x: Float, up: Float): Int = getPixel(width / 2 - select.width / 2 + (x * 2).roundToInt(), height / 2 - (up * 2).roundToInt())

    @Test
    fun anIconIsWholeWhereItsOptionIsNarrower() {
        for (dark in listOf(false, true)) {
            val shown = draw(null, dark)
            val ink = shown.at(6f, 5f)
            // The square runs from 1.5 px before the row to 1.5 px into the bar's option.
            for (x in listOf(-1f, 1f, 11f, 13f)) assertEquals("$x px, dark $dark", ink, shown.at(x, 5f))
            assertEquals(0, shown.at(-2f, 5f))
            // The bar runs from 12.1 to 23.9 px: past its option's padding on both sides.
            for (x in listOf(13f, 23f)) assertEquals("$x px, dark $dark", ink, shown.at(x, 0f))
        }
    }

    @Test
    fun aLaterOptionPaintsOverAnEarlierOne() {
        // The selected bar's fill is over the end of the square.
        assertEquals(FILL, draw("bar").at(13f, 5f))
        // The selected square's own color is over its fill, past it over the bar's option, and before the row.
        val square = draw("square")
        for (x in listOf(-1f, 1f, 11f, 13f)) assertEquals("$x px", Color.WHITE, square.at(x, 5f))
        assertEquals(FILL, square.at(6f, 12f))
    }

    @Test
    fun inARightToLeftPageTheOptionsAreMirroredAndTheirOrderIsNot() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        // The square is on the right now, its option 12 to 24 px: 10.5 to 25.5 px.
        val shown = draw("square")
        for (x in listOf(11f, 13f, 23f, 25f)) assertEquals("$x px", Color.WHITE, shown.at(x, 5f))
        assertEquals(FILL, draw("bar").at(11f, 5f))
    }

    @Test
    fun onlyARowItsIconsPassSpillsOutOfItsCard() {
        fun column() = select.parent as FrameLayout
        draw(null)
        assertFalse(column().clipChildren)
        draw(null, option = 24f)
        assertTrue(column().clipChildren)
    }

    private companion object {
        const val FILL = 0xFF2266AA.toInt()
    }
}
