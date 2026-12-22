/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A view's Bubble Card pop-ups, in both of Bubble's formats ([BubblePopUps]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubblePopUpModelTest {
    private fun of(view: String): Map<String, BubblePopUp> = BubblePopUps.of(LovelaceParser.parseView(0, JSONObject(view)))
    private fun card(raw: String) = LovelaceParser.parseCard(JSONObject(raw))
    private fun BubblePopUp.types() = content.map { it.raw.optString("name").ifEmpty { it.type } }

    private val tile = """{"type": "tile", "entity": "light.a", "name": "One"}"""
    private val note = """{"type": "markdown", "content": "Two"}"""
    private fun popUp(hash: String = "#kitchen", cards: String? = null) =
        """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "$hash"${cards?.let { ", \"cards\": [$it]" }.orEmpty()}}"""

    @Test
    fun aNewPopUpHoldsItsOwnCards() {
        val p = of("""{"cards": [$tile, ${popUp(cards = "$tile, $note")}]}""").values.single()
        assertEquals("#kitchen", p.hash)
        assertFalse(p.old)
        assertEquals(listOf("One", "markdown"), p.types())
        assertEquals("empty, not old", false, of("""{"cards": [${popUp(cards = "")}]}""").values.single().old)
    }

    @Test
    fun anOldPopUpsContentIsTheRestOfItsStack() {
        for (stack in listOf("vertical-stack", "grid", "custom:stack-in-card")) {
            val p = of("""{"cards": [{"type": "$stack", "cards": [${popUp()}, $tile, $note]}]}""").values.single()
            assertTrue(stack, p.old)
            assertEquals(stack, listOf("One", "markdown"), p.types())
        }
        val later = of("""{"cards": [{"type": "vertical-stack", "cards": [$tile, ${popUp()}]}]}""").values.single()
        assertEquals("the pop-up needn't come first", listOf("One"), later.types())
    }

    @Test
    fun popUpsAreFoundInSectionsAndInsideOtherCards() {
        val view = """{"type": "sections", "sections": [
            {"type": "grid", "cards": [$tile, ${popUp("#one", tile)}]},
            {"type": "grid", "cards": [{"type": "conditional", "conditions": [], "card": {"type": "vertical-stack", "cards": [${popUp("#two")}, $tile]}}]}]}"""
        assertEquals(listOf("#one", "#two"), of(view).keys.toList())
    }

    @Test
    fun onlyAHashAsBubbleComparesItOpensOne() {
        assertEquals(emptySet<String>(), of("""{"cards": [${popUp("kitchen", "")}, ${popUp("", "")}, ${popUp("#", "")}]}""").keys)
        val twice = of("""{"cards": [${popUp(cards = tile)}, ${popUp(cards = note)}]}""")
        assertEquals("the later card registers last", listOf("markdown"), twice.getValue("#kitchen").types())
    }

    @Test
    fun aPopUpAndTheStackOfAnOldOneDrawNothingInTheirView() {
        assertTrue(BubblePopUps.drawsNothing(card(popUp(cards = tile))))
        assertTrue(BubblePopUps.drawsNothing(card(popUp())))
        assertTrue(BubblePopUps.drawsNothing(card("""{"type": "vertical-stack", "cards": [${popUp()}, $tile]}""")))
        assertFalse("a new pop-up in a stack leaves the stack's cards", BubblePopUps.drawsNothing(card("""{"type": "vertical-stack", "cards": [${popUp(cards = tile)}, $tile]}""")))
        assertFalse(BubblePopUps.drawsNothing(card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.a"}""")))
    }
}
