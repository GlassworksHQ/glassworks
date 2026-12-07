/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Mushroom's media buttons on a narrow card. `mushroom-button-group` gives each button `width: 0; flex-shrink: 1`
 * (shared/button-group.ts), so six of them with their 10 px gaps in a 150 px card are a few px wide each, and nothing
 * clips the 21 px icon inside: each draws whole, over its button's edges (device parity run 47894086359,
 * `w150/mushroom-media-paused-every-control`: Vitro cut each icon to its sliver, ink 38.2 %).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomMediaPlayerNarrowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @Before fun icons() = MdiIcons.init(activity)

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test fun aSliverOfAButtonStillDrawsItsWholeIcon() {
        // Paused, with every feature: power, shuffle, previous, play, next and repeat.
        store.putLocal(EntityState("media_player.den", "paused", mapOf("friendly_name" to "Den Speaker", "supported_features" to 0x7FFFFF,
            "shuffle" to true, "repeat" to "one")))
        val ctx = ctx()
        val card = MushroomMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
               "media_controls": ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"], "volume_controls": ["volume_mute"]}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(150f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val play = all(card).filterIsInstance<FrameLayout>().single { b -> b.childCount == 1 && (b.getChildAt(0) as? MdiIconView)?.icon == "mdi:play" }
        val icon = ctx.dp * 21f
        assertTrue("the button is a sliver narrower than its icon (${play.width} px)", play.width < icon / 2)

        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        // The play button's center in the card, and the band its icon covers if it draws whole.
        val loc = IntArray(2).also { var v: View = play; var x = 0; var y = 0
            while (v !== card) { x += v.left; y += v.top; v = v.parent as View }; it[0] = x; it[1] = y }
        val cx = loc[0] + play.width / 2
        val cy = loc[1] + play.height / 2
        // Light pixels (the white glyph) beside the sliver, where only the icon's overflow can draw.
        val beside = ((cx - (icon / 2).toInt() + 1)..(cx - play.width / 2 - 2)) + ((cx + play.width / 2 + 2)..(cx + (icon / 2).toInt() - 1))
        val lit = beside.count { x -> (cy - 3..cy + 3).any { y -> bmp.getPixel(x, y).let { Color.red(it) > 150 && Color.green(it) > 150 } } }
        assertTrue("the icon draws past its button's edges as in HA ($lit lit columns beside a ${play.width} px button)", lit >= 4)
    }
}
