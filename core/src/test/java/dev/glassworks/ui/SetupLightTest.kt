/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The light of someone's theme in setup, and the icons that are lit in it (#1878). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupLightTest {
    @Test fun aThemesTwoColorsAreItsLight() {
        val l = SetupLight.of("#fbbf6b", "rgb(45, 212, 191)")!!
        assertEquals(0xFFFBBF6B.toInt(), l.a)
        assertEquals(0xFF2DD4BF.toInt(), l.b)
        assertEquals("the middle is between them", 0xFF94CA95.toInt(), l.middle)
        assertEquals(0xFFFF0000.toInt(), SetupLight.of("#f00", null)!!.b)
        assertEquals(0xFF38BDF8.toInt(), SetupLight.of("#38BDF8ff", null)!!.a)
    }

    /** Gray, near black, a variable or nothing: the brand's light stays. */
    @Test fun whatCantGlowIsNoLight() {
        for (c in listOf(null, "", "var(--accent-color)", "#444444", "#101820", "#e0e0e0", "red", "#12345")) assertNull("$c", SetupLight.of(c, c))
        assertEquals("one that glows is enough", 0xFF2DD4BF.toInt(), SetupLight.of("#222", "#2dd4bf")!!.a)
    }

    @Test fun everyIconIsALineInsideItsGrid() {
        for (i in LineIcon.entries) {
            val d = i.drawable(0)
            d.bounds = Rect(0, 0, 240, 240)
            val path = LineIcon.Tinted::class.java.getDeclaredField("fitted").apply { isAccessible = true }.get(d) as Path
            val lines = PathMeasure(path, false)
            var length = 0f
            do length += lines.length while (lines.nextContour())
            assertTrue("$i has lines, $length long", length > 100f)
            val r = android.graphics.RectF().also { path.computeBounds(it, true) }
            assertTrue("$i: $r", r.left >= 15f && r.top >= 15f && r.right <= 225f && r.bottom <= 225f)
        }
    }
}
