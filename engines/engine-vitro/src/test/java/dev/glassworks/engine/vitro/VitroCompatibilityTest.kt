/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VitroCompatibilityTest {
    private fun check(views: String, user: String = "alex", resources: String = "[]", budget: Int = 4) =
        VitroCompatibility.openingView(budget, "http://homeassistant.local:8123", user, JSONArray(resources), JSONObject("""{"views":[$views]}"""))

    @Test fun onlyTheOpeningViewForThisUserCounts() {
        val views = """
            {"visible":false,"cards":[{"type":"map"}]},
            {"visible":[{"user":"alex"}],"cards":[{"type":"tile","entity":"light.desk"}]},
            {"cards":[{"type":"vertical-stack","cards":[{"type":"custom:example-card"},{"type":"custom:another-card"}]}]},
            {"cards":[{"type":"map"}]}
        """
        assertEquals(0, check(views))
        assertEquals(2, check(views, user = "sam"))
        assertEquals(-1, check(views, user = "sam", budget = 1))
    }

    @Test fun sameOriginIframeAndMapNeedTheFrontend() {
        assertEquals(-1, check("""{"cards":[{"type":"map"}]}"""))
        assertEquals(-1, check("""{"cards":[{"type":"iframe","url":"http://homeassistant.local:8123/other"}]}"""))
        assertEquals(1, check("""{"cards":[{"type":"iframe","url":"https://example.com/"}]}"""))
    }

    @Test fun bubbleRequiresItsScriptAndAnAmbiguousModuleCheckStaysUnknown() {
        val styled = """{"cards":[{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","styles":".bubble-icon { color: red; }"}]}"""
        val script = """[{"url":"/local/bubble-card.js?v=1","type":"module"}]"""
        assertEquals(-1, check(styled))
        assertEquals(1, check(styled, resources = script))
        assertEquals(-1, check(styled, resources = """[{"url":"/local/bubble-card.js","type":"css"}]"""))
        assertNull(check("""{"cards":[{"type":"custom:bubble-card","card_type":"button","entity":"light.desk"}]}""", resources = script))
    }

    @Test fun noUsableOpeningViewGivesNoEstimate() {
        assertNull(check(""))
        assertNull(check("""{"visible":false}"""))
        assertNull(check("""{"strategy":{"type":"original-states"}}"""))
        assertNull(check("""null,{"cards":[]}"""))
    }

    @Test fun originalStatesOnANonOpeningViewDoesNotMakeTheOpeningViewUnchecked() {
        val views = """
            {"cards":[{"type":"tile","entity":"light.desk"}]},
            {"strategy":{"type":"original-states"}}
        """
        assertEquals(0, check(views))
    }
}
