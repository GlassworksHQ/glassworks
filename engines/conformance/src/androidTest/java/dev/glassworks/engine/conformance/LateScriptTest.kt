/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Web cards whose script file Home Assistant serves only a while after the dashboard (#5450), as after a power cut: they're drawn
 * once it's there, in the pages that waited for it. On this run's real Gecko, since it's the browser that has to ask for a
 * failed file again and that says which script failed: one that ran half and threw didn't, and never runs twice.
 */
@RunWith(AndroidJUnit4::class)
class LateScriptTest : EngineHarness() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.vitro(ha)

    override fun server() = FakeHomeAssistant().apply {
        files[HALF] = "fetch(new URL('ran-half', import.meta.url)); customElements.define('acme-half-card', $CARD); throw new Error('made up');"
        resources = JSONArray("""[{"url": "$LATE", "type": "module"}, {"url": "$HALF", "type": "module"}]""")
        dashboard = """{"views": [{"path": "home", "cards": [
            {"type": "custom:acme-late-card", "entity": "light.lounge_lamp", "name": "one"},
            {"type": "custom:acme-late-card", "entity": "light.lounge_lamp", "name": "two"},
            {"type": "custom:acme-half-card", "entity": "light.lounge_lamp", "name": "half"}]}]}"""
    }

    private fun times(page: String) = ha.pages.count { it == "/hacsfiles/acme/$page" }

    @Test fun theCardsAreDrawnOnceTheirScriptIsThere() {
        load(open(), Subjects.dashboard(ha))
        await("each web card's page asks for the late file", LONG_MS) { ha.missed.count { it == LATE } >= 3 }
        await("the card whose script ran half is drawn: ${ha.pages}", LONG_MS) { times("drew-half") == 1 }
        // Past the first try, two seconds after the files failed.
        SystemClock.sleep(4_000)
        assertEquals(0, times("drew-one") + times("drew-two"))

        ha.files[LATE] = "customElements.define('acme-late-card', $CARD);"
        await("both cards are drawn: ${ha.pages}", LONG_MS) { times("drew-one") == 1 && times("drew-two") == 1 }
        SystemClock.sleep(2_000)
        assertEquals("each page ran the half script once: none loaded again, none got it twice", 3, times("ran-half"))
        assertEquals("the cards are the same", 3, ha.pages.count { it.startsWith("/hacsfiles/acme/drew-") })
    }

    private companion object {
        const val LATE = "/hacsfiles/acme/late.js"
        const val HALF = "/hacsfiles/acme/half.js"

        /** A legacy emulator without a graphics card takes its time to start a content process. */
        const val LONG_MS = 90_000L

        /** A card that says when it first got its states: the fake Home Assistant sees it through the island's proxy. */
        const val CARD = "class extends HTMLElement { setConfig(c) { this.config = c; } " +
            "set hass(h) { if (!this.drew) { this.drew = true; this.textContent = 'drawn'; fetch(new URL('drew-' + this.config.name, import.meta.url)); } } }"
    }
}
