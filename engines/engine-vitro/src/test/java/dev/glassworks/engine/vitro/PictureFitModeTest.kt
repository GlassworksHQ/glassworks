/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `fit_mode` (`cover`, `contain`, `fill`) on `picture-entity` and `picture-glance` cards (#3356). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureFitModeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun makeCtx(): VitroCardContext {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        }
        val session = VitroSession(
            haBase = "http://homeassistant.local:8123",
            store = store,
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), dark = true), ViewBuildTag()))
    }

    private fun imageViewOf(root: View): ImageView {
        if (root is ImageView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i)
                if (child is ImageView) return child
            }
        }
        error("No ImageView in $root")
    }

    @Test
    fun pictureEntityMapsFitModeToImageViewScaleType() {
        val cases = listOf(
            null to ImageView.ScaleType.CENTER_CROP,
            "cover" to ImageView.ScaleType.CENTER_CROP,
            "contain" to ImageView.ScaleType.FIT_CENTER,
            "fill" to ImageView.ScaleType.FIT_XY,
        )
        for ((mode, expected) in cases) {
            val raw = JSONObject().put("type", "picture-entity").put("entity", "light.desk").put("image", "/local/a.png")
            if (mode != null) raw.put("fit_mode", mode)
            val card = PictureCardView(makeCtx(), LovelaceParser.parseCard(raw))
            assertEquals("picture-entity fit_mode=$mode", expected, imageViewOf(card).scaleType)
        }
        // Null fit_mode falls back to cover.
        val nullMode = JSONObject("""{"type":"picture-entity","entity":"light.desk","image":"/local/a.png","fit_mode":null}""")
        assertEquals(ImageView.ScaleType.CENTER_CROP, imageViewOf(PictureCardView(makeCtx(), LovelaceParser.parseCard(nullMode))).scaleType)
    }

    @Test
    fun pictureGlanceMapsFitModeToImageViewScaleType() {
        val cases = listOf(
            null to ImageView.ScaleType.CENTER_CROP,
            "cover" to ImageView.ScaleType.CENTER_CROP,
            "contain" to ImageView.ScaleType.FIT_CENTER,
            "fill" to ImageView.ScaleType.FIT_XY,
        )
        for ((mode, expected) in cases) {
            val raw = JSONObject("""{"type":"picture-glance","image":"/local/a.png","entities":["light.desk"]}""")
            if (mode != null) raw.put("fit_mode", mode)
            val card = PictureCardView(makeCtx(), LovelaceParser.parseCard(raw))
            assertEquals("picture-glance fit_mode=$mode", expected, imageViewOf(card).scaleType)
        }
    }

    @Test
    fun pictureCardIgnoresFitMode() {
        val raw = JSONObject("""{"type":"picture","image":"/local/a.png","fit_mode":"contain"}""")
        val card = PictureCardView(makeCtx(), LovelaceParser.parseCard(raw))
        assertEquals(ImageView.ScaleType.CENTER_CROP, imageViewOf(card).scaleType)
    }

    @Test
    fun nativeOptionsAcceptsCoverContainFillAndRejectsUnknown() {
        for (type in listOf("picture-entity", "picture-glance")) {
            for (mode in listOf("cover", "contain", "fill")) {
                val raw = JSONObject().put("type", type).put("image", "/local/a.png").put("fit_mode", mode)
                if (type == "picture-entity") raw.put("entity", "light.desk") else raw.put("entities", org.json.JSONArray().put("light.desk"))
                assertTrue("$type fit_mode=$mode", NativeOptions.cardReasons(type, raw).isEmpty())
            }
            val bad = JSONObject().put("type", type).put("image", "/local/a.png").put("fit_mode", "scale-down")
            if (type == "picture-entity") bad.put("entity", "light.desk") else bad.put("entities", org.json.JSONArray().put("light.desk"))
            assertFalse("$type fit_mode=scale-down", NativeOptions.cardReasons(type, bad).isEmpty())
        }
    }
}
