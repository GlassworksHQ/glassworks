/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MushroomLockCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.floor

/**
 * A Mushroom button's icon where GeckoView draws it: `--control-icon-size` (half the 42 CSS px control) is 31.5 device
 * px at density 1.5, centered in the button with its origin floored to a whole px (`floor((63 - 31.5) / 2)` = 15).
 * Device parity run 47610793206, `s-mushroom-lock-icon_type-none` at every width: Vitro's 31 px box, centered by
 * integer division, put the glyph 0.71 px lower and 3.7 % lighter, its only ink besides the text (ink 20.3 %).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomButtonIconTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /**
     * The official catalog, loaded before the card is built. [MdiIcons.init] parses it on a background thread, and until
     * it's in, an icon gets the built-in stand-in (a different lock: 39 px apart at this size) and is redrawn later
     * from a main-looper post. When the catalog landed after the card's stand-in and its idle, but before the
     * expected glyph was looked up, the two locks differed: 1 CI run in 7 (#1882). [MdiIcons.catalogSize] waits for it.
     */
    @Before fun icons() {
        MdiIcons.init(activity)
        assertTrue("the official MDI catalog loaded", MdiIcons.catalogSize() > 0)
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pixels(draw: (Canvas) -> Unit, w: Int, h: Int): IntArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp))
        return IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
    }

    @Test fun theLockButtonsGlyphIsDrawnAtHalfTheControlHeightFromAFlooredOrigin() {
        store.putLocal(EntityState("lock.front_door", "unlocked", mapOf("friendly_name" to "Front Door Lock", "supported_features" to 0)))
        val ctx = ctx()
        assertEquals("the test runs at the S1's density", 1.5f, ctx.dp, 0f)
        val card = MushroomLockCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-lock-card", "entity": "lock.front_door", "icon_type": "none"}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(324f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val button = all(card).filterIsInstance<FrameLayout>().single { b ->
            b.visibility == View.VISIBLE && b.childCount == 1 && (b.getChildAt(0) as? MdiIconView)?.icon == "mdi:lock"
        }
        val icon = button.getChildAt(0) as MdiIconView
        assertEquals("the button is the 42 px control", 63, button.height)
        // The glyph as GeckoView places it: 31.5 px, its origin floored in the button.
        val side = 31.5f
        val dx = floor((button.width - side) / 2f)
        val dy = floor((button.height - side) / 2f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val expected = pixels({ c -> c.drawPath(MdiIcons.placed(MdiIcons.pathFor("mdi:lock"), side / 24f, dx, dy), paint) }, button.width, button.height)
        icon.tintColor = Color.WHITE
        val actual = pixels({ c ->
            c.translate(icon.left.toFloat(), icon.top.toFloat())
            icon.draw(c)
        }, button.width, button.height)
        assertTrue("the glyph drew something", actual.any { Color.alpha(it) > 0 })
        val differing = expected.indices.count { expected[it] != actual[it] }
        assertEquals("pixels that differ from GeckoView's placement", 0, differing)
    }
}
