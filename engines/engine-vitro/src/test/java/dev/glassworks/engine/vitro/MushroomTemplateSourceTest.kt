/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The arms of Mushroom 5.3.0's template card that act rather than draw (engines/engine-vitro/docs/source-audit/mushroom.md):
 * no default hold action, and no button without a card action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomTemplateSourceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val moreInfo = mutableListOf<String>()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test
    fun noHoldActionByDefaultSoALongPressIsTheTap() {
        store.putLocal(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch")))
        val c = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.porch", "primary": "Porch"}"""))
        assertTrue(c.isClickable)
        assertFalse(c.isLongClickable)
        c.performClick()
        assertEquals(listOf("light.porch"), moreInfo)
        val held = TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "entity": "light.porch",
            "hold_action": {"action": "more-info"}}"""))
        assertTrue(held.isLongClickable)
    }

    @Test
    fun withoutAnEntityOrAnActionTheCardIsNotAButton() {
        // setConfig sets tap_action only with an entity: without one, _hasCardAction is false.
        assertFalse(TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "primary": "Hello"}""")).isClickable)
        assertTrue(TileCardView(ctx(), card("""{"type": "custom:mushroom-template-card", "primary": "Hello",
            "tap_action": {"action": "navigate", "navigation_path": "/lovelace/0"}}""")).isClickable)
    }
}
