/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a `box-shadow` is to Vitro, by the cases it shares with the site's checker and the audit script. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CssShadowTest {
    @Test fun eachCaseIsWhatABrowserMakesOfIt() {
        val cases = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/compat/box-shadow-cases.json")!!.readText()).getJSONArray("cases")
        assertTrue(cases.length() > 60)
        for (i in 0 until cases.length()) {
            val css = cases.getJSONObject(i).getString("css")
            val kind = cases.getJSONObject(i).getString("kind").uppercase()
            assertEquals(css, kind, CssShadow.kind(css).name)
            if ("var(" !in css.lowercase()) assertEquals("$css: its layers", kind == "READ", CssShadow.read(css) != null)
            if (kind == "INVALID") assertEquals("$css: no shadow", 0f, ThemeResolver.parseBoxShadowElevationDp(css), 0f)
        }
    }

    @Test fun aCalculatedBlurBelowZeroIsNone() {
        assertEquals(listOf(0f, 0f, 0f), CssShadow.read("0 0 calc(-5px) red")!!.single().lengths)
    }

    /** Where the font size isn't known, an em is left to the browser; a rem is Home Assistant's 14 px everywhere. */
    @Test fun anEmNeedsAFontSize() {
        assertEquals(20f, CssShadow.read("0 0 1em red", em = 20f)!!.single().lengths[2])
        assertEquals(null, CssShadow.read("0 0 1em red", em = Float.NaN))
        assertEquals(14f, CssShadow.read("0 0 1rem red", em = Float.NaN)!!.single().lengths[2])
    }

    @Test fun minMaxClampEvaluateWithEm() {
        assertEquals(4f, CssShadow.read("0 0 min(4px, 1em) red", em = 14f)!!.single().lengths[2])
        assertEquals(2f, CssShadow.read("0 0 min(4px, 1em) red", em = 2f)!!.single().lengths[2])
        assertEquals(14f, CssShadow.read("0 0 max(4px, 1em) red", em = 14f)!!.single().lengths[2])
        assertEquals(8f, CssShadow.read("0 0 clamp(2px, 1em, 8px) red", em = 14f)!!.single().lengths[2])
    }
}
