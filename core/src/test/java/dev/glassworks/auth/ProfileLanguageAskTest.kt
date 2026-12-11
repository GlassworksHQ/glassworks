/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.junit.Assert.assertEquals
import org.junit.Test

/** One Home Assistant's token never goes to another's address: the profile language is asked for one sign-in. */
class ProfileLanguageAskTest {
    private val first = StoredAuth("http://homeassistant.local:8123", "http://192.0.2.10:8080/", "REFRESH-A")
    private val other = StoredAuth("http://192.0.2.20:8123", "http://192.0.2.10:8080/", "REFRESH-B")
    private var stored: StoredAuth? = first
    private val reads = ArrayList<Pair<String, String>>()
    private val answers = ArrayList<HaGatewayClient.ProfileLanguage?>()
    private var tokenArrives: ((String?) -> Unit)? = null
    private var thread: (() -> Unit)? = null

    private fun ask() = ProfileLanguageAsk.ask(
        stored = { stored },
        token = { tokenArrives = it },
        background = { thread = it },
        read = { base, token -> reads += base to token; HaGatewayClient.ProfileLanguage("de") },
        done = { answers += it },
    )

    @Test fun theSignInsOwnHomeAssistantGetsItsToken() {
        ask(); tokenArrives!!("TOKEN-A"); thread!!()
        assertEquals(listOf(first.haBase to "TOKEN-A"), reads)
        assertEquals(listOf(HaGatewayClient.ProfileLanguage("de")), answers)
    }

    @Test fun aSignInThatChangesBeforeTheTokenArrivesSendsNothing() {
        ask()
        stored = other // signed in again, to another Home Assistant, while the token was on its way
        tokenArrives!!("TOKEN-A")
        assertEquals(null, thread)
        assertEquals(emptyList<Pair<String, String>>(), reads)
        assertEquals(listOf<HaGatewayClient.ProfileLanguage?>(null), answers)
    }

    @Test fun aSignInThatChangesBeforeTheSocketOpensSendsNothing() {
        ask(); tokenArrives!!("TOKEN-A")
        stored = null // signed out while the thread started
        thread!!()
        assertEquals(emptyList<Pair<String, String>>(), reads)
        assertEquals(listOf<HaGatewayClient.ProfileLanguage?>(null), answers)
    }

    @Test fun noSignInOrNoTokenAsksNothing() {
        stored = null
        ask()
        assertEquals(null, tokenArrives)
        stored = first
        ask(); tokenArrives!!(null)
        assertEquals(emptyList<Pair<String, String>>(), reads)
        assertEquals(listOf<HaGatewayClient.ProfileLanguage?>(null, null), answers)
    }
}
