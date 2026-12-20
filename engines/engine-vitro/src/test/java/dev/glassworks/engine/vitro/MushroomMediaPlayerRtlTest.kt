/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GapRow
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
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
 * Horizontal Mushroom media player mirrors in a right-to-left HA language on a panel without `supportsRtl` (#3106):
 * icon on the right, name/state to its left (right-aligned), then the volume slider and mute button on the left. In
 * English it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MushroomMediaPlayerRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun mediaCard(): MushroomMediaPlayerCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.living_room_speaker", "idle",
                    mapOf(
                        "volume_level" to 0.31,
                        "is_volume_muted" to false,
                        "media_content_type" to "music",
                        "device_class" to "speaker",
                        "friendly_name" to "Living Room Speaker",
                        "supported_features" to 8323007,
                    ),
                ),
            )
        }
        val raw = JSONObject(
            """
            {
              "type": "custom:mushroom-media-player-card",
              "entity": "media_player.living_room_speaker",
              "layout": "horizontal",
              "show_volume_level": true,
              "volume_controls": ["volume_set", "volume_mute"]
            }
            """.trimIndent(),
        )
        return MushroomMediaPlayerCardView(ctx(store), CardConfig("custom:mushroom-media-player-card", raw))
    }

    @Test
    fun hebrewMirrorsHorizontalMediaPlayerControls() {
        hebrew()
        val card = show(mediaCard()) as MushroomMediaPlayerCardView
        val views = all(card)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Living Room Speaker" }
        val slider = views.filterIsInstance<HaHorizontalSliderView>().single()
        val mute = views.first { it.contentDescription == "Mute" }
        val icon = card.iconView

        assertTrue("card icon sits right of name in Hebrew (${x(icon)} vs ${x(name)})", x(icon) > x(name))
        assertEquals("name aligns right in Hebrew", Gravity.RIGHT, name.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("controls sit left of name in Hebrew (${x(slider)} vs ${x(name)})", x(slider) < x(name))
        assertTrue("mute button sits left of volume slider in Hebrew (${x(mute)} vs ${x(slider)})", x(mute) < x(slider))
    }

    @Test
    fun englishKeepsHorizontalMediaPlayerLeftToRight() {
        val card = show(mediaCard()) as MushroomMediaPlayerCardView
        val views = all(card)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Living Room Speaker" }
        val slider = views.filterIsInstance<HaHorizontalSliderView>().single()
        val mute = views.first { it.contentDescription == "Mute" }
        val icon = card.iconView

        assertTrue("card icon sits left of name in English (${x(icon)} vs ${x(name)})", x(icon) < x(name))
        assertTrue("controls sit right of name in English (${x(slider)} vs ${x(name)})", x(slider) > x(name))
        assertTrue("mute button sits right of volume slider in English (${x(mute)} vs ${x(slider)})", x(mute) > x(slider))
    }

    @Test
    fun hebrewPutsHorizontalControlsGapOnLeftSide() {
        hebrew()
        val card = show(mediaCard()) as MushroomMediaPlayerCardView
        val slider = all(card).filterIsInstance<HaHorizontalSliderView>().single()
        // slider -> volumeGroup -> row -> controls (direct child of header).
        val controls = ((slider.parent as View).parent as View).parent as View
        val lp = controls.layoutParams as ViewGroup.MarginLayoutParams
        assertTrue("horizontal controls gap sits on leftMargin in Hebrew (left=${lp.leftMargin})", lp.leftMargin > 0)
        assertEquals("horizontal controls rightMargin is 0 in Hebrew", 0, lp.rightMargin)
    }

    @Test
    fun hebrewGapRowReflectsFractionalEdgesBeforeSnapping() {
        hebrew()
        val row = GapRow(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            geckoBox = { doubleArrayOf(0.0, 0.0, 9.0) }
            addView(View(activity), LinearLayout.LayoutParams(0, 40, 1f))
            addView(View(activity), LinearLayout.LayoutParams(0, 40, 1f))
        }
        show(row, widthPx = 100)
        // room = 100 - 9 = 91; cell 0 raw edges are [0.0, 45.5]. Reflecting before snapping gives [54.5, 100.0] -> [55, 100].
        assertEquals("cell 0 reflected fractional edge snaps half up (54.5 -> 55)", 55, row.getChildAt(0).left)
        assertEquals("cell 0 width matches snapped edge", 45, row.getChildAt(0).width)
    }
}
