/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The box Mushroom's info lines are cut at, as GeckoView lays it out at 1.5x (the device parity run's web dump): the
 * card's width less the border GeckoView draws (1 px), plus mushroom-card's `margin: calc(-1 * var(--ha-card-border-
 * width, 1px))` on each side (1.5 px), less the padding, icon and gap. At 150 CSS px that's 127 px for an entity card,
 * and in a two-column grid card, whose cells are 106.5 px, 77.5 px for a template card's text alone and 83.5 for a
 * vertical one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class MushroomInfoBoxTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(): VitroCardContext {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.long_name", "21.4", mapOf(
            "friendly_name" to "Upstairs Guest Bedroom Reading Nook Temperature Next To The Window",
            "unit_of_measurement" to "°C",
        )))
        return VitroCardContext(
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
    }

    private fun card(ctx: VitroCardContext, json: String) = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))

    private fun View.laidOut(cssWidth: Int): View {
        val dp = activity.resources.displayMetrics.density
        measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
        return this
    }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun View.text(s: String): TextView = texts(this).first { it.text.toString() == s }

    /** The width a line is cut at: its exact box, else its own. */
    private fun TextView.box(): Float = (this as? GeckoCutText)?.exactBox ?: (width - compoundPaddingLeft - compoundPaddingRight).toFloat()

    @Test
    fun anEntityCardsInfoRunsPastTheCardsBorder() {
        // w150/m-mushroom-entity-sensor-long-name: GeckoView's info is 127 px (225 - 2 + 3, less 15 + 54 + 15 + 15).
        // Vitro lays it out in the card's own 126 px and cuts it at GeckoView's.
        val card = card(context(), """{"type": "custom:mushroom-entity-card", "entity": "sensor.long_name"}""").laidOut(150)
        val name = card.text("Upstairs Guest Bedroom Reading Nook Temperature Next To The Window")
        assertEquals(126, name.width)
        assertEquals(127f, name.box(), 0f)
        assertEquals(127f, card.text("21.4\u00A0°C").box(), 0f)
    }

    @Test
    fun aTemplateCardInAGridCardIsCutAtItsTracksExactBox() {
        val ctx = context()
        val dp = activity.resources.displayMetrics.density
        // hui-grid-card: two `minmax(0, 1fr)` tracks 8 px apart, 106.5 device px each in 225.
        val grid = GridCardLayout(activity, columns = 2, gap = (8 * dp).toInt(), square = false)
        grid.addView(card(ctx, """{"type": "custom:mushroom-template-card", "primary": "Living Room", "secondary": "Lights off"}"""),
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.addView(card(ctx, """{"type": "custom:mushroom-template-card", "vertical": true, "primary": "Kitchen", "secondary": "2 lights on"}"""),
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.laidOut(150)
        assertEquals(106.5f, grid.track, 0f)
        assertEquals(106.5f, GridCardLayout.exactWidth(grid.getChildAt(0))!!, 0f)
        // w150/mushroom-template-empty-parts: the text alone, 10 px on each side, in GeckoView's 107.5 px container.
        assertEquals(77.5f, grid.text("Living Room").box(), 0f)
        assertEquals(77.5f, grid.text("Lights off").box(), 0f)
        // A vertical card's info: 8 px on each side.
        assertEquals(83.5f, grid.text("Kitchen").box(), 0f)
        assertEquals(83.5f, grid.text("2 lights on").box(), 0f)
    }

    @Test
    fun aCardOutsideAGridCardHasNoTrack() {
        val card = card(context(), """{"type": "custom:mushroom-template-card", "primary": "Living Room"}""").laidOut(150)
        assertNull(GridCardLayout.exactWidth(card))
    }
}
