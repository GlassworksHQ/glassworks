/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.app.Application
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaloMathTest {
    @Test fun onlyDocksInTheWayMoveThePanel() {
        fun bottom(dock: RectF?) = HaloMath.bottom(480f, 12f, 90f, 300f, 62f, dock, 16f)
        assertEquals(468f, bottom(null))
        assertEquals(468f, bottom(RectF(50f, 20f, 430f, 80f)))
        assertEquals(468f, bottom(RectF(406f, 400f, 470f, 460f)))
        assertEquals(384f, bottom(RectF(405f, 400f, 470f, 460f)))
        assertEquals(384f, bottom(RectF(10f, 400f, 470f, 460f)))
    }
}
