/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.drawsShadow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w960dp-h1200dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShadowPaneTest {
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }

    @Test fun seeThrough() = shadowsBehindAndLayersBack("transparent")

    @Test fun filled() = shadowsBehindAndLayersBack("rgb(30, 44, 66)")

    private fun shadowsBehindAndLayersBack(fill: String) = Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
        val tile = """{"type":"tile","entity":"light.a"}"""
        val theme = ThemeCatalog("ring", themes = mapOf("ring" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-background" to fill, "ha-card-box-shadow" to "0 0 0 6px rgb(255,0,0)", "ha-card-border-width" to "0px"))))
        val v = VitroView(activity.get(), store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.ALL
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setThemes(theme)
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"masonry","cards":[$tile,{"type":"vertical-stack","cards":[$tile,{"type":"horizontal-stack","cards":[$tile,$tile]}]},$tile]}]}""")), null)
        }
        activity.get().setContentView(v)
        repeat(4) {
            ShadowLooper.idleMainLooper()
            v.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
            v.layout(0, 0, 960, 1200)
            v.viewTreeObserver.dispatchOnGlobalLayout()
        }
        val cards = ParityViews.all(v).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }.toList()
        assertEquals(5, cards.size)
        assertTrue("no elevation", cards.all { it.elevation == 0f })
        assertTrue("none draws its own", cards.none { it.drawsShadow })
        val bmp = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        for (c in cards) {
            val b = Rect(0, 0, c.width, c.height).also { v.offsetDescendantRectToMyCoords(c, it) }
            for ((x, y) in listOf(b.left - 4 to b.centerY(), b.right + 3 to b.centerY(), b.centerX() to b.top - 4, b.centerX() to b.bottom + 3)) {
                if (x !in 0 until 960 || y !in 0 until 1200) continue
                assertEquals("round ${b.toShortString()} at $x, $y", Color.RED, bmp.getPixel(x, y))
            }
        }
        // Each top card, a stack as one, has a layer round it.
        fun layers(c: View) = generateSequence(c) { it.parent as? View }.takeWhile { it !== v }.count { it.layerType == View.LAYER_TYPE_HARDWARE }
        assertEquals(List(5) { 1 }, cards.map(::layers))
        println("layers " + ParityViews.all(v).filter { it.layerType == View.LAYER_TYPE_HARDWARE }.map { it.javaClass.simpleName + " " + it.width + "x" + it.height }.toList())
    }
}
