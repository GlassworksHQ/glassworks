/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.StartupDeferral
import org.junit.Assert.assertEquals
import org.junit.Test

class StartupDeferralTest {
    private val deferral = StartupDeferral(true)
    private val aside = ArrayList<String>()
    private val sent = ArrayList<String>()
    private fun flush() { sent += aside; aside.clear() }
    private fun load(id: String, meanwhile: () -> Unit = {}) = deferral.loadIcons(
        listOf(id), { wait -> meanwhile(); if (wait) aside += id else sent += id }, ::flush,
    )

    @Test fun iconsPutAsideAsThePageIsPaintedGoOutAllTheSame() {
        load("light.a")
        load("light.b") { deferral.onFirstPaint(::flush) }
        assertEquals(listOf("light.a", "light.b") to emptyList<String>(), sent to aside)
        load("light.c")
        assertEquals(listOf("light.a", "light.b", "light.c"), sent)
    }

    @Test fun andAsAVisibleCardTurnsOutToNeedThem() {
        load("light.a") { deferral.requireIcons(::flush) }
        assertEquals(listOf("light.a"), sent)
    }

    @Test fun elseTheyWaitForThePaint() {
        load("light.a")
        assertEquals(emptyList<String>(), sent)
        deferral.onFirstPaint(::flush)
        assertEquals(listOf("light.a"), sent)
    }
}
