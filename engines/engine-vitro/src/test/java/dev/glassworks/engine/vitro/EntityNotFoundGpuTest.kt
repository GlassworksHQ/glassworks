/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs

/**
 * HA's "Entity not found" warning shows on the hardware path (a panel's), not only in a software draw (#1114).
 *
 * A card whose entity is missing when the view opens draws the warning from its first frame, and so never runs
 * View.draw, which is where Android sets the background's bounds and builds the outline again. Its outline stayed
 * empty, and with clipToOutline on, hardware drawing skips a view with an empty outline as one with nothing to draw:
 * the card was blank on the device run's emulator while the host harness (software) showed the warning. These capture
 * the window through Robolectric's hardware renderer (PixelCopy), as [ScrollPathTest] does for the outline clip.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class EntityNotFoundGpuTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun forget() {
        HaDisplay.reset()
        System.clearProperty("robolectric.pixelCopyRenderMode")
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("id", "u-admin").put("is_admin", true) },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    /** HA's subscription has answered for [ids]: one without a state doesn't exist ("Entity not found"). */
    private fun answered(vararg ids: String) {
        val owner = Any()
        store.resetSnapshot(owner)
        store.markSnapshot(ids.toSet(), owner)
    }

    private val cards = listOf(
        """{"type": "tile", "entity": "light.kitchen"}""",
        """{"type": "tile", "entity": "light.kitchen", "features": [{"type": "light-brightness"}]}""",
        """{"type": "button", "entity": "light.kitchen"}""",
        """{"type": "entity", "entity": "light.kitchen"}""",
        """{"type": "gauge", "entity": "light.kitchen"}""",
    )

    private fun build(json: String): CardSurface {
        val config = LovelaceParser.parseCard(JSONObject(json))
        val ctx = ctx()
        return when (config.type) {
            "tile" -> TileCardView(ctx, config)
            "button" -> ButtonCardView(ctx, config)
            "entity" -> EntityCardView(ctx, config)
            "gauge" -> GaugeCardView(ctx, config)
            else -> error(config.type)
        }.also { it.applyCardMod(config) }
    }

    private fun show(card: CardSurface) {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(COLUMN, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
    }

    /** [card] as the window's hardware path draws it (PixelCopy), and as a software draw of the card alone. */
    private fun gpuAndSoftware(card: CardSurface): Pair<IntArray, IntArray> {
        val loc = IntArray(2).also { card.getLocationInWindow(it) }
        val win = activity.window.decorView
        val bmp = Bitmap.createBitmap(win.width, win.height, Bitmap.Config.ARGB_8888)
        var done = false
        android.view.PixelCopy.request(activity.window, bmp, { done = true }, android.os.Handler(Looper.getMainLooper()))
        idle()
        assertTrue("PixelCopy answered", done)
        val gpu = IntArray(card.width * card.height).also { bmp.getPixels(it, 0, card.width, loc[0], loc[1], card.width, card.height) }
        // The software draw over the window's own background, as the hardware path shows it.
        val sw = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(sw)
        win.background?.let { bg -> bg.setBounds(-loc[0], -loc[1], win.width - loc[0], win.height - loc[1]); bg.draw(c) }
        card.draw(c)
        val software = IntArray(card.width * card.height).also { sw.getPixels(it, 0, card.width, 0, 0, card.width, card.height) }
        return gpu to software
    }

    /** The share of pixels where the two captures differ by more than the rasterizers' rounding. */
    private fun differs(a: IntArray, b: IntArray): Double {
        var n = 0
        for (i in a.indices) {
            if ((0..16 step 8).any { sh -> abs(((a[i] ushr sh) and 0xFF) - ((b[i] ushr sh) and 0xFF)) > 8 }) n++
        }
        return n.toDouble() / a.size
    }

    @Test
    fun aCardWhoseEntityIsMissingFromTheStartDrawsTheWarningOnTheGpu() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        answered("light.kitchen")
        val report = ArrayList<String>()
        for (json in cards) {
            val card = build(json)
            show(card)
            assertNotNull("$json: the warning is in the card's place", card.entityNotFoundView)
            val (gpu, software) = gpuAndSoftware(card)
            val d = differs(gpu, software)
            if (d > 0.02) report += "$json: %.1f%% of its pixels differ from the software draw".format(d * 100)
        }
        assertTrue("the hardware path draws other than the software draw (blank warnings):\n" + report.joinToString("\n"), report.isEmpty())
    }

    @Test
    fun aCardThatDrewItsEntityDrawsTheWarningOnTheGpuOnceItIsRemoved() {
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        answered("light.kitchen")
        val report = ArrayList<String>()
        for (json in cards) {
            store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 166)))
            val card = build(json)
            show(card)
            gpuAndSoftware(card)
            store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf("light.kitchen"))))
            idle()
            assertNotNull("$json: the warning is in the card's place", card.entityNotFoundView)
            val (gpu, software) = gpuAndSoftware(card)
            val d = differs(gpu, software)
            if (d > 0.02) report += "$json: %.1f%% of its pixels differ from the software draw".format(d * 100)
        }
        assertTrue("the hardware path draws other than the software draw:\n" + report.joinToString("\n"), report.isEmpty())
    }

    private companion object {
        /** A masonry column on the S1: 960 dp in three, at density 1.5. */
        const val COLUMN = 476
    }
}
