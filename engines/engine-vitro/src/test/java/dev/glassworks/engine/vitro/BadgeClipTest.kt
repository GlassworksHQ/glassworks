/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Badges that sit past their shape's edge (HA's `ha-tile-badge` and Mushroom's `mushroom-badge-icon`, both 3 px over its
 * top right) must draw whole: no ancestor between the badge and the card may clip it, by `clipChildren` or
 * `clipToPadding`. A static parity case missed it once (the Mushroom shell cut the disc's top 3 px flat), so this walks
 * the view tree instead of reading pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BadgeClipTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Kitchen pendant") + attrs))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun laidOut(card: View, w: Int = 600, h: Int = 300): View {
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, w, card.measuredHeight)
        return card
    }

    /** The shown badge of [card]: the 16 px box holding the badge's glyph [icon]. */
    private fun badge(card: View, icon: String): View {
        val dp = activity.resources.displayMetrics.density
        fun shown(v: View): Boolean = v.visibility == View.VISIBLE && (v === card || (v.parent as? View)?.let(::shown) == true)
        val glyph = all(card).filterIsInstance<MdiIconView>().single { it.icon == icon && shown(it) && (it.parent as View).width == Math.round(16 * dp) }
        return glyph.parent as View
    }

    /**
     * Fails when an ancestor of [view] up to [root] cuts any of it: a parent with `clipChildren` clips each child to the
     * child's bounds, and one with `clipToPadding` and some padding clips its children to its padding box.
     */
    private fun assertNotClipped(view: View, root: View) {
        val r = Rect(0, 0, view.width, view.height)
        var child: View = view
        var parent = view.parent as ViewGroup
        r.offset(child.left, child.top)
        while (true) {
            // r is now in parent's coordinates.
            if (parent.clipChildren && child !== view) {
                val bounds = Rect(child.left, child.top, child.right, child.bottom)
                assertTrue("${child.javaClass.simpleName} (in ${parent.javaClass.simpleName}) clips the badge: $r outside $bounds", bounds.contains(r))
            }
            // ViewGroup clips to its padding only when it has some (FLAG_PADDING_NOT_NULL).
            val padded = parent.paddingLeft != 0 || parent.paddingTop != 0 || parent.paddingRight != 0 || parent.paddingBottom != 0
            if (parent.clipToPadding && padded) {
                val pad = Rect(parent.paddingLeft, parent.paddingTop, parent.width - parent.paddingRight, parent.height - parent.paddingBottom)
                assertTrue("${parent.javaClass.simpleName}'s padding clips the badge: $r outside $pad", pad.contains(r))
            }
            if (parent === root) return
            child = parent
            parent = parent.parent as ViewGroup
            r.offset(child.left, child.top)
        }
    }

    @Test
    fun mushroomsUnavailableBadgeDrawsWholeOnACardWithControls() {
        put("light.kitchen", "unavailable", mapOf("supported_color_modes" to listOf("brightness")))
        // With the name and state hidden, the state item is the shape's own 36 px (as on a panel, where the two lines
        // are 36 px too; Robolectric's font metrics make them taller), so the badge's 3 px overflow leaves it.
        for (layout in listOf("default", "horizontal", "vertical")) for (hide in listOf("", """, "hide_name": true, "hide_state": true""")) {
            val c = laidOut(MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.kitchen",
                "show_brightness_control": true, "layout": "$layout"$hide}""")))
            assertNotClipped(badge(c, "mdi:help"), c)
        }
    }

    @Test
    fun mushroomsBadgesDrawWholeOnTheClimateAndSelectCards() {
        put("climate.hall", "unavailable")
        val climate = laidOut(MushroomClimateCardView(ctx(), card("""{"type": "custom:mushroom-climate-card", "entity": "climate.hall", "hide_name": true, "hide_state": true}""")))
        assertNotClipped(badge(climate, "mdi:help"), climate)
        put("select.mode", "unavailable", mapOf("options" to listOf("a", "b")))
        val select = laidOut(MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.mode", "hide_name": true, "hide_state": true}""")))
        assertNotClipped(badge(select, "mdi:help"), select)
    }

    @Test
    fun badgesDrawWholeOnCardsDrawnWithTheTilesParts() {
        put("sensor.attic", "unavailable")
        val entity = laidOut(TileCardView(ctx(), card("""{"type": "custom:mushroom-entity-card", "entity": "sensor.attic"}""")))
        assertNotClipped(badge(entity, "mdi:help"), entity)
        val tile = laidOut(TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.attic"}""")))
        assertNotClipped(badge(tile, "mdi:exclamation-thick"), tile)
        val vertical = laidOut(TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.attic", "vertical": true}""")))
        assertNotClipped(badge(vertical, "mdi:exclamation-thick"), vertical)
        val template = laidOut(TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "primary": "Mail",
            "icon": "mdi:mailbox", "badge_icon": "mdi:email"}""")))
        assertNotClipped(badge(template, "mdi:email"), template)
    }

    @Test
    fun theGuardSeesAClip() {
        // The guard itself: a badge hanging out of a clipping parent fails it.
        val outer = android.widget.FrameLayout(activity)
        val inner = android.widget.FrameLayout(activity)
        val b = View(activity)
        inner.addView(b, android.widget.FrameLayout.LayoutParams(16, 16).apply { topMargin = -3 })
        outer.addView(inner, android.widget.FrameLayout.LayoutParams(40, 40).apply { topMargin = 10 })
        laidOut(outer, 100, 100)
        val failed = runCatching { assertNotClipped(b, outer) }.isFailure
        assertEquals(true, failed)
    }
}
