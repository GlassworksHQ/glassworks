/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.HaStringCompare
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * #1604: HA sorts a generated dashboard's names with `stringCompare` (src/common/string/compare.ts, frontend
 * 20261125.1), which its generator calls with no language: `new Intl.Collator(undefined, { numeric: true })`, ICU's
 * numeric collation in the browser's own language, in a stable sort.
 * `collation.json` is that order per language, as node's ICU sorts it (tools/vitro-parity/collation-oracle.mjs).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaStringCollationTest {
    private val fixture = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/original-states/collation.json").readText())
    private val names = fixture.getJSONArray("names").let { a -> (0 until a.length()).map { a.getString(it) } }


    @Test fun namesSortAsHasIcuCollatorSortsThemInEachLanguage() {
        val sorted = fixture.getJSONObject("sorted")
        for (lang in sorted.keys()) {
            val expected = sorted.getJSONArray(lang).let { a -> (0 until a.length()).map { a.getString(it) } }
            assertEquals("$lang (ICU ${fixture.optString("icu")})", expected, names.sortedWith(HaStringCompare(Locale.forLanguageTag(lang))))
        }
    }
}
