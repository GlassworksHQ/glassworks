/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A Mushroom template card whose height is its content's (in a grid card or a stack) is as tall as GeckoView draws
 * it at density 1.5 (device parity run, `mushroom-template-empty-parts`: HA's grid 179.2 px tall, Vitro's 182):
 * `.container`'s `margin: -1px` against the 1 px border GeckoView draws, snapped as ha-tile-container's, and a
 * vertical card's 22.4 and 14.4 px info lines at their fractional tops (`template-card.ts`, `ha-tile-info.ts`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class MushroomTemplateHeightTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** The card's height at its content's, 150 CSS px wide. */
    private fun height(json: String): Int {
        val c = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(c)
        ShadowLooper.idleMainLooper()
        c.measure(View.MeasureSpec.makeMeasureSpec(225, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return c.measuredHeight
    }

    @Test
    fun aHorizontalCardIsItsRowLessTheContainersMargin() {
        // 56 px content (84 device px), -1.5 px of margin on each side over a 1 px border: 83.
        assertEquals(83, height("""{"type": "custom:mushroom-template-card", "primary": "Living Room", "secondary": "Lights off"}"""))
    }

    @Test
    fun aVerticalCardStacksItsLinesAtTheirFractionalTops() {
        // 10 + 22.4 + 14.4 + 10 px (85.2 device px) less 1: 84.2, drawn 84, where whole lines gave 86.
        assertEquals(84, height("""{"type": "custom:mushroom-template-card", "vertical": true, "primary": "Kitchen", "secondary": "2 lights on"}"""))
    }
}
