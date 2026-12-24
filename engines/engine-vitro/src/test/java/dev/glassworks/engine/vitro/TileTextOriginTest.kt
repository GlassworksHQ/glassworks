/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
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
 * #2230: GeckoView lays a tile card's 1 px border out as one device px and `ha-tile-container`'s margin as -1 CSS px,
 * so the tile's content starts at a fraction of a px (14.5 px into the card at 1.5x). It snaps the icon's box, but
 * draws the name and state glyphs from there: a More Info group member's "Desk" at 494.5 device px where Vitro drew
 * 495 (device run 49121203837). The lines carry that fraction as their draw-time origin: −0.5 px for a card at a whole
 * px, 0 for one whose fraction lands the content on a whole px (a w150 horizontal stack's second tile, at 118.5).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TileTextOriginTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx(): VitroCardContext {
        val store = EntityStore().apply {
            for (n in listOf("a", "b")) putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to "Lamp ${n.uppercase()}")))
        }
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun tile(ctx: VitroCardContext, entity: String) =
        TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$entity"}""")))

    /** The tile's name and state lines. */
    private fun lines(t: TileCardView) = listOf("titleView", "stateView").map {
        TileCardView::class.java.getDeclaredField(it).apply { isAccessible = true }.get(t) as GeckoCutText
    }

    private fun lay(root: View, width: Int) {
        ShadowLooper.idleMainLooper()
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 300)
    }

    @Test
    fun aTilesNameAndStateAreDrawnFromItsContentsExactOrigin() {
        val ctx = ctx()
        val a = tile(ctx, "light.a")
        val b = tile(ctx, "light.b")
        val r = HorizontalStackRow(activity, Math.round(8 * dp)).apply {
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(Math.round(8 * dp), 0) }
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            for (c in listOf(a, b)) addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        // 225 px (150 CSS) less a 12 px gap: the first card at 0, the second at exactly 118.5.
        lay(r, 225)
        // The content 1 − 1.5 + 15 = 14.5 px into the card: laid out at 15, drawn from 14.5.
        for (t in lines(a)) assertEquals("the first tile's '${t.text}'", -0.5f, t.textOriginPx, 1e-4f)
        // 118.5 + 14.5 = 133.0: laid out and drawn at the same whole px.
        for (t in lines(b)) assertEquals("the second tile's '${t.text}'", 0f, t.textOriginPx, 1e-4f)
        // Laid out again: the same origins, nothing accumulated, and no View transform.
        lay(r, 225)
        for (t in lines(a)) assertEquals(-0.5f, t.textOriginPx, 1e-4f)
        for (t in lines(a) + lines(b)) assertEquals(0f, t.translationX)
    }
}
