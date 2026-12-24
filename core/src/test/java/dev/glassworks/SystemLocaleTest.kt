/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemLocaleTest {
    @Test
    fun parsesPlainLanguageTags() {
        assertEquals("en-US", SystemLocale.parse("en-US")!!.toLanguageTag())
        assertEquals("pt-BR", SystemLocale.parse("pt-BR")!!.toLanguageTag())
        assertEquals("de", SystemLocale.parse("de")!!.toLanguageTag())
    }

    @Test
    fun refusesAnythingElse() {
        assertNull(SystemLocale.parse(""))
        assertNull(SystemLocale.parse("en_US"))
        assertNull(SystemLocale.parse("en-US; reboot"))
        assertNull(SystemLocale.parse("x"))
    }
}
