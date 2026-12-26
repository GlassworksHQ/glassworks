/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.SvgFallback
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SVG pictures a session found Vitro can't draw as HA does, by their full URL (HA's origin and the path, as the
 * browser reads it), and the cards they send to HA's frontend (#1804).
 */
class SvgFallbackTest {
    @After fun forget() = SvgFallback.clear()

    private val a = "http://192.0.2.10:8123"
    private val b = "http://192.0.2.20:8123"
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test fun inlineFallbackFollowsPictureSourcesOnly() {
        val uri = "data:image/svg+xml,%3Csvg%2F%3E"
        SvgFallback.record(SvgFallback.inlineKey(uri), "a slow draw")
        val plan = card("""{"type":"picture-elements","elements":[{"type":"image","state_image":{"on":"$uri"}}]}""")
        val selector = card("""{"type":"picture","image":{"media_content_id":"$uri"}}""")
        val header = card("""{"type":"entities","header":{"type":"picture","image":"$uri"}}""")
        for (config in listOf(plan, selector, header)) {
            val why = requireNotNull(SvgFallback.cardReason(config, a))
            assertTrue(why.contains("a slow draw"))
            assertFalse(why.contains(uri))
        }
        assertNull(SvgFallback.cardReason(card("""{"type":"markdown","content":"$uri"}"""), a))
        assertNull(SvgFallback.cardReason(card("""{"type":"picture","image":{"media_content_id":"/local/photo.jpg","metadata":{"image":"$uri"}}}"""), a))
        assertNull(SvgFallback.cardReason(card("""{"type":"button","tap_action":{"data":{"image":"$uri"}}}"""), a))
    }

    @Test fun aRefusedInlineBackgroundInCssFindsTheSamePictureAsTheLoader() {
        val uri = "data:image/svg+xml,%3Csvg%20xmlns=%22http://www.w3.org/2000/svg%22/%3E"
        SvgFallback.record(SvgFallback.inlineKey(uri), "a slow draw")
        fun background(image: String) = JSONObject().put("background", """center / cover url("$image")""")
        val why = requireNotNull(SvgFallback.backgroundReason(background(uri)))
        assertTrue(why.contains("a slow draw"))
        assertFalse(why.contains(uri))
        assertNull(SvgFallback.backgroundReason(background("/local/other.svg")))
    }

    @Test fun aPictureIsKnownByItsFullUrl() {
        assertTrue(SvgFallback.record("$a/local/plan.svg", "a filter"))
        assertFalse("once is enough", SvgFallback.record("$a/local/plan.svg", "animation"))
        assertEquals("a filter", SvgFallback.reason("$a/local/plan.svg"))
        assertNull(SvgFallback.reason("$a/local/other.svg"))
    }

    @Test fun aCardWhosePictureIsOneNamesItHowEverItsWritten() {
        SvgFallback.record("$a/local/plan.svg", "a filter")
        val why = "`picture` `image` is an SVG with a filter, which Vitro doesn't draw as HA does"
        assertEquals(why, SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}"""), a))
        assertEquals("its full URL", why, SvgFallback.cardReason(card("""{"type": "picture", "image": "$a/local/plan.svg"}"""), a))
        assertEquals("as the browser reads it", why, SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/pl\tan.svg "}"""), a))
        assertEquals("`picture-elements` `image` is an SVG with a filter, which Vitro doesn't draw as HA does",
            SvgFallback.cardReason(card("""{"type": "picture-elements", "image": "/local/plan.svg", "elements": []}"""), a))
        assertEquals("`entities` `footer.image` is an SVG with a filter, which Vitro doesn't draw as HA does",
            SvgFallback.cardReason(card("""{"type": "entities", "entities": ["light.a"], "footer": {"type": "picture", "image": "/local/plan.svg"}}"""), a))
    }

    @Test fun anotherHomeAssistantDoesntInheritIt() {
        // Server A rejected its /local/plan.svg: server B's file of the same path is B's own (CodeRabbit on #1811).
        SvgFallback.record("$a/local/plan.svg", "a filter")
        assertNull(SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}"""), b))
        assertNull("no Home Assistant, no picture of its own", SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}"""), null))
        assertEquals("a filter", SvgFallback.reason("$a/local/plan.svg"))
    }

    @Test fun anotherPictureOrNoneIsNoReason() {
        assertNull("nothing learned", SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/plan.svg"}"""), a))
        SvgFallback.record("$a/local/plan.svg", "a filter")
        assertNull(SvgFallback.cardReason(card("""{"type": "picture", "image": "/local/other.svg"}"""), a))
        assertNull("a header that isn't a picture", SvgFallback.cardReason(card("""{"type": "entities", "entities": ["light.a"], "header": {"type": "buttons", "entities": ["light.a"], "image": "/local/plan.svg"}}"""), a))
        assertNull(SvgFallback.cardReason(card("""{"type": "tile", "entity": "light.a"}"""), a))
    }
}
