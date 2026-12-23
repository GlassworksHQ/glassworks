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
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/**
 * Mushroom 5.3.0's shape icon as the device parity run compares it with HA's: its symbol's size (`--icon-symbol-size`,
 * `utils/theme.ts`), the `.shape.disabled` look every card's `renderIcon` gives an entity that isn't active
 * (`shared/shape-icon.ts`), and the select's arrow, which HA paints over the menu's fill
 * (`ha-control-select-menu`, `ha-svg-icon`'s `position: relative`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomShapeParityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs))
        ShadowLooper.idleMainLooper()
    }

    private fun layout(v: View, w: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun symbol(card: MushroomShellCardView): MdiIconView =
        (card.iconView as FrameLayout).getChildAt(0) as MdiIconView

    private fun shapeFill(card: MushroomShellCardView): Int =
        (card.iconView.background as GradientDrawable).color!!.defaultColor

    /** The disabled color on HA's dark theme (`--rgb-disabled`: `--default-disabled`, 111, 111, 111). */
    private val disabled = Color.rgb(111, 111, 111)

    /** `--shape-color-disabled`: the disabled color at 20 %. */
    private val disabledFill = Color.argb(51, 111, 111, 111)

    @Test
    fun theShapesSymbolIsTwoThirdsOfItsSize() {
        // `--icon-symbol-size: 0.667em` of the shape's `font-size: var(--icon-size)` (36 px): 24 px, which GeckoView
        // drew as a 30 device px bulb where Vitro's 22 px drew 27.
        put("light.desk", "on", mapOf("supported_color_modes" to listOf("onoff")))
        val card = MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.desk"}"""))
        layout(card, (324 * 1.5f).toInt())
        val icon = symbol(card)
        assertEquals((36f * 0.667f * 1.5f).toInt(), icon.width)
        assertEquals(icon.width, icon.height)
    }

    /** state-info.ts's lines (20 and 16 px) and state-item.ts's 10 px of padding and gap, on a card drawn as a tile (#4001). */
    @Test
    fun aCardDrawnAsATileKeepsMushroomsLines() {
        put("sensor.hall", "21")
        fun at(more: String): List<Int> {
            val card = TileCardView(ctx(), card("""{"type": "custom:mushroom-entity-card", "entity": "sensor.hall"$more}"""))
            layout(card, (324 * 1.5f).toInt())
            fun top(v: View) = GeckoSnap.topIn(v, card)
            return listOf(card.height, top(card.titleView), card.titleView.height, top(card.stateView), card.stateView.height)
        }
        assertEquals("beside the 54 px icon, centered on it", listOf(84, 15, 30, 45, 24), at(""))
        assertEquals("15 px under the icon", listOf(153, 84, 30, 114, 24), at(""", "layout": "vertical""""))
        assertEquals("an icon alone has no gap under it", 84, at(""", "layout": "vertical", "primary_info": "none", "secondary_info": "none"""").first())
    }

    @Test
    fun anUnavailableNumberDrawsTheDisabledShape() {
        // number-card.ts renderIcon: `.disabled=${!isActive(stateObj)}`: `--icon-color-disabled` on
        // `--shape-color-disabled`, not the secondary text color on a faint disc.
        put("number.level", "unavailable")
        val card = MushroomNumberCardView(ctx(), card("""{"type": "custom:mushroom-number-card", "entity": "number.level"}"""))
        assertEquals(disabled, symbol(card).tintColor)
        assertEquals(disabledFill, shapeFill(card))
    }

    @Test
    fun anUnavailableSelectDrawsTheDisabledShapeWhateverItsIconColor() {
        // select-card.ts renderIcon sets `--icon-color` and `--shape-color` inline; `.shape.disabled` reads the
        // `-disabled` variables, which it doesn't set.
        put("select.mode", "unavailable", mapOf("options" to listOf("eco", "comfort")))
        val plain = MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.mode"}"""))
        val red = MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.mode", "icon_color": "red"}"""))
        for (c in listOf(plain, red)) {
            assertEquals(disabled, symbol(c).tintColor)
            assertEquals(disabledFill, shapeFill(c))
        }
        // Available again, it takes its icon color back.
        put("select.mode", "eco", mapOf("options" to listOf("eco", "comfort")))
        assertEquals(Color.rgb(244, 67, 54), symbol(red).tintColor)
    }

    @Test
    fun theSelectsArrowDrawsOverTheMenusFill() {
        // ha-control-select-menu's `.select-anchor::before` covers the value (225 reads 194 on the dark theme), but
        // the arrow is an `ha-svg-icon` (`position: relative`), painted after it at the full text color.
        put("select.mode", "eco", mapOf("options" to listOf("eco", "comfort")))
        val card = MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.mode"}"""))
        layout(card, (324 * 1.5f).toInt())
        val box = all(card).filterIsInstance<HaSelectMenuBox>().single()
        val bmp = Bitmap.createBitmap(box.width, box.height, Bitmap.Config.ARGB_8888)
        box.draw(Canvas(bmp))
        fun brightest(v: View): Int {
            val r = Rect()
            v.getDrawingRect(r)
            box.offsetDescendantRectToMyCoords(v, r)
            r.intersect(0, 0, bmp.width, bmp.height)
            var max = 0
            for (y in r.top until r.bottom) for (x in r.left until r.right) max = maxOf(max, Color.red(bmp.getPixel(x, y)))
            return max
        }
        val text = Color.red(ctx().theme.primaryTextColor)
        val arrow = all(box).filterIsInstance<MdiIconView>().single()
        assertEquals("the arrow at the full text color", text.toFloat(), brightest(arrow).toFloat(), 3f)
        val value = all(box).filterIsInstance<TextView>().single()
        assertTrue("the value under the fill", brightest(value) < text - 10)
    }
}
