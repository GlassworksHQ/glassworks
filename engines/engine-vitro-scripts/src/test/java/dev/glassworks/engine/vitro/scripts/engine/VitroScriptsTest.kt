/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts.engine

import android.os.Build
import dev.glassworks.engine.vitro.scripts.ScriptCards
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An app that has the engine and runs on Android 6 or 7 too (the S1's legacy test app) is there as one without it. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class VitroScriptsTest {
    @After fun none() { ScriptCards.provider = null; ScriptCards.prepare = null }

    @Test @Config(sdk = [23, 25, 26, 34]) fun `the engine is there from Android 8 on`() {
        VitroScripts.register()
        assertEquals(Build.VERSION.SDK_INT >= 26, ScriptCards.provider != null)
        assertEquals(Build.VERSION.SDK_INT >= 26, ScriptCards.prepare != null)
    }
}
