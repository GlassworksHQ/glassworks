/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import org.junit.Assert.assertEquals
import org.junit.Test

/** A shard's words follow the panel's language with the panel's own fallback. */
class ShardCatalogTest {
    private val catalogs = mapOf(
        "en" to mapOf("t" to "Hello", "n" to "{count, plural, one {# wave} other {# waves}}", "only.en" to "English only"),
        "de" to mapOf("t" to "Hallo", "n" to "{count, plural, one {# Winken} other {# Winken}}", "bad" to "{oops"),
    )

    private fun words(panel: String, android: String = "en") = ShardCatalog("hello", catalogs, { panel }, { android })

    @Test fun `the panel's language when the shard has it`() {
        assertEquals("de", words("de").language)
        assertEquals("Hallo", words("de")("t"))
        assertEquals("1.200 Winken", words("de")("n", "count" to 1200))
    }

    @Test fun `else Android's, else English`() {
        assertEquals("de", words("fr", android = "de").language)
        assertEquals("en", words("fr", android = "ja").language)
        assertEquals("Hello", words("fr")("t"))
    }

    @Test fun `a key the language lacks or can't parse is English's, and one English lacks is the key`() {
        assertEquals("English only", words("de")("only.en"))
        assertEquals("nope", words("de")("nope"))
        assertEquals("bad", words("de")("bad"))
    }
}
