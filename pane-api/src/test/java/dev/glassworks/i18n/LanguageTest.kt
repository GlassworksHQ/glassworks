/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Which language the panel speaks, and the one change signal. */
class LanguageTest {
    private var changes = 0
    private val listener: () -> Unit = { changes++ }

    @Before fun setUp() {
        Language.android = { Locale.forLanguageTag("sv-SE") }
        Language.reset()
        Language.addListener(listener)
    }

    @After fun tearDown() {
        Language.removeListener(listener)
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun androidBeforeSignInThenTheProfile() {
        assertEquals("sv", Language.current)
        Language.setProfile("de")
        assertEquals("de", Language.current)
        Language.setProfile(null) // signed out
        assertEquals("sv", Language.current)
    }

    @Test
    fun aProfileLanguageGlassworksLacksFallsToAndroidThenEnglish() {
        Language.setProfile("fi")
        assertEquals("sv", Language.current)
        Language.android = { Locale.JAPANESE }
        Language.refresh()
        assertEquals("en", Language.current)
    }

    @Test
    fun byTagThenByLanguage() {
        val have = listOf("en", "de", "pt-BR", "fr")
        assertEquals("de", Language.pick(listOf("ja", "de-CH", "fr"), have))
        assertEquals("pt-BR", Language.pick(listOf("pt-PT"), have))
        assertEquals("pt-BR", Language.pick(listOf("pt"), have))
        assertEquals("pt-BR", Language.pick(listOf("PT-br"), have))
        assertEquals("pt-BR", Language.pick(listOf("pt_BR"), have))
        assertEquals("en", Language.pick(listOf("ja", "ko", null, ""), have))
        assertEquals("fr", Language.pick(emptyList(), have, fallback = "fr"))
    }

    @Test
    fun androidsTagAsABrowserSaysIt() {
        assertEquals("de-CH", Language.tagOf(Locale.forLanguageTag("de-CH")))
        assertEquals("zh-CN", Language.tagOf(Locale.forLanguageTag("zh-Hans-CN")))
        @Suppress("DEPRECATION") assertEquals("he", Language.tagOf(Locale("iw")))
        assertEquals("en", Language.tagOf(Locale.ROOT))
    }

    @Test
    fun oneSignalPerChangeAndNoneWithout() {
        assertEquals("sv", Language.current)
        Language.setProfile("de")
        Language.setProfile("de")
        Language.setProfile("de-AT") // still German
        assertEquals(1, changes)
        Language.setProfile("fr")
        assertEquals(2, changes)
        Language.refresh()
        assertEquals(2, changes)
    }
}
