/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * HA's tile clips nothing at its card's edges (`ha-card` has no `overflow: hidden`): in a grid card's 44 px column at
 * 150 px the 36 px icon and its unavailable badge show past the card's right edge (device parity run,
 * `w150/t-grid-available-to-unavailable`, where Vitro cut the badge at the card's edge). A tile whose icon fits keeps
 * its clip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class TileIconSpillTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = "http://homeassistant.local:8123", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { "made-up-token" }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun tile(widthPx: Int, state: String): TileCardView {
        store.putLocal(EntityState("light.kitchen", state, mapOf("friendly_name" to "Kitchen Pendant", "supported_color_modes" to listOf("brightness"))))
        val t = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen"}""")))
        shadowOf(Looper.getMainLooper()).idle()
        t.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        t.layout(0, 0, t.measuredWidth, t.measuredHeight)
        return t
    }

    @Test fun anIconWiderThanItsNarrowCardShowsPastTheCardsEdge() {
        // The grid card's column at 150 px: 44 CSS px, 66 device px at 1.5. The icon ends at 46, its badge at 49.
        val t = tile(66, "unavailable")
        assertTrue("the icon and its badge reach past the card's right edge", t.iconSpills)
        assertFalse("nothing clips them at the card's bounds", t.clipChildren)
        assertFalse("nor at its rounded outline", t.clipToOutline)
    }

    @Test fun aTileWhoseIconFitsKeepsItsClip() {
        val t = tile(225, "unavailable")
        assertFalse(t.iconSpills)
        assertTrue(t.clipChildren)
    }

    @Test fun aTileThatWidensTakesItsClipBack() {
        val t = tile(66, "on")
        assertTrue("the icon alone (46 px) is wider than 44", t.iconSpills)
        t.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        t.layout(0, 0, t.measuredWidth, t.measuredHeight)
        assertFalse(t.iconSpills)
        assertTrue(t.clipChildren)
        assertTrue("the padding box clips again too, as unspillContent puts it back", t.clipToPadding)
    }

    @Test fun aSpillingTileTellsItsViewSoItsLayerFollows() {
        // Not clipping to its padding while the icon spills, and back to what it was once it fits.
        val t = tile(66, "on")
        assertTrue(t.iconSpills)
        assertFalse("the padding box's clip comes off with the spill", t.clipToPadding)
        t.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        t.layout(0, 0, t.measuredWidth, t.measuredHeight)
        assertTrue(t.clipToPadding)
        assertFalse(t.contentSpills)
    }

    /** Device parity run, `x-census-mushroom-template-cardmod-stat`: 16 px of padding in a 56 px card push the second line over its end. */
    @Test fun aPaddedTemplateCardsTextShowsPastTheCard() {
        fun card(padding: Int): TileCardView {
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-template-card", "primary": "1234.5 W", "secondary": "Solar", "card_mod": {"style": "ha-card { padding: ${padding}px !important; }"}}"""))
            val t = TileCardView(ctx, config)
            t.applyCardMod(config)
            shadowOf(Looper.getMainLooper()).idle()
            repeat(2) {
                t.measure(MeasureSpec.makeMeasureSpec(747, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(84, MeasureSpec.EXACTLY))
                t.layout(0, 0, 747, 84)
            }
            return t
        }
        val padded = card(16)
        assertTrue(padded.contentSpills)
        assertFalse("nothing clips it at the card's bounds", padded.clipChildren)
        assertFalse(padded.clipToPadding)
        assertFalse("nor in the row", padded.mushroom!!.row.clipChildren)
        assertFalse("one that fits keeps its clip", card(0).contentSpills)
    }
}
