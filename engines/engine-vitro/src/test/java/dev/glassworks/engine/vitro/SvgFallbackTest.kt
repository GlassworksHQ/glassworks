/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.SvgFallback
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The SVG pictures a session found Vitro can't draw as HA does, by URL, and the cards they send to HA's frontend (#1804). */
class SvgFallbackTest {
    @After fun forget() = SvgFallback.clear()

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test fun aPictureIsKnownByItsUrlAsTheBrowserReadsIt() {
        assertTrue(SvgFallback.record("/local/plan.svg", "a filter"))
        assertFalse("once is enough", SvgFallback.record(" /local/plan.svg\n", "animation"))
        assertEquals("a filter", SvgFallback.reason("/local/pl\tan.svg "))
        assertNull(SvgFallback.reason("/local/other.svg"))
    }

    @Test fun aCardWhosePictureIsOneNamesIt() {
        SvgFallback.record("/local/plan.svg", "a filter")
        assertEquals("`picture` `image` is an SVG with a filter, which Vitro doesn't draw as HA does",
            SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}""")))
        assertEquals("`picture-elements` `image` is an SVG with a filter, which Vitro doesn't draw as HA does",
            SvgFallback.cardReason(card("""{"type": "picture-elements", "image": "/local/plan.svg", "elements": []}""")))
        assertEquals("`entities` `footer.image` is an SVG with a filter, which Vitro doesn't draw as HA does",
            SvgFallback.cardReason(card("""{"type": "entities", "entities": ["light.a"], "footer": {"type": "picture", "image": "/local/plan.svg"}}""")))
    }

    @Test fun anotherPictureOrNoneIsNoReason() {
        assertNull("nothing learned", SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}""")))
        SvgFallback.record("/local/plan.svg", "a filter")
        assertNull(SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/other.svg"}""")))
        assertNull("a header that isn't a picture", SvgFallback.cardReason(card("""{"type": "entities", "entities": ["light.a"], "header": {"type": "buttons", "entities": ["light.a"], "image": "/local/plan.svg"}}""")))
        assertNull(SvgFallback.cardReason(card("""{"type": "tile", "entity": "light.a"}""")))
    }
}
