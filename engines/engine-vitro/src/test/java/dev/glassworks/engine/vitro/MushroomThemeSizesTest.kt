/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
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
 * Mushroom 5.3.0 `utils/theme.ts` size variables (#3802):
 * `--mush-spacing`, `--mush-icon-size`, `--mush-icon-symbol-size`,
 * `--mush-card-primary-*`, `--mush-card-secondary-*`,
 * `--mush-control-*`, and `--mush-badge-*`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomThemeSizesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun seed() {
        store.putLocal(
            EntityState(
                "light.desk",
                "on",
                mapOf("friendly_name" to "Desk Lamp", "brightness" to 180, "supported_color_modes" to listOf("brightness")),
            ),
        )
        store.putLocal(
            EntityState(
                "light.missing",
                "unavailable",
                mapOf("friendly_name" to "Porch", "supported_color_modes" to listOf("brightness")),
            ),
        )
        store.putLocal(
            EntityState(
                "climate.hall",
                "heat",
                mapOf(
                    "friendly_name" to "Hall",
                    "hvac_modes" to listOf("off", "heat"),
                    "min_temp" to 7,
                    "max_temp" to 30,
                    "target_temp_step" to 0.5,
                    "current_temperature" to 20.0,
                    "temperature" to 21.5,
                    "supported_features" to 385,
                ),
            ),
        )
        store.putLocal(
            EntityState("select.mode", "Eco", mapOf("friendly_name" to "Mode", "options" to listOf("Eco", "Boost"))),
        )
        ShadowLooper.idleMainLooper()
    }

    private fun ctx(vars: Map<String, String> = emptyMap()): VitroCardContext {
        seed()
        val theme = if (vars.isEmpty()) {
            ThemeResolver.resolve(ThemeCatalog(), true)
        } else {
            val catalog = ThemeCatalog.parse(
                JSONObject().put("themes", JSONObject().put("MushTest", JSONObject(vars))).put("default_theme", "MushTest"),
            )
            ThemeResolver.resolve(catalog, true, "MushTest")
        }
        return VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = theme,
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun place(v: View, w: Int = 360) {
        activity.setContentView(FrameLayout(activity).apply { addView(v) })
        ShadowLooper.idleMainLooper()
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun shellCardAppliesSpacingIconInfoControlAndBadgeThemeSizes() {
        val custom = ctx(
            mapOf(
                "mush-spacing" to "18px",
                "mush-icon-size" to "48px",
                "mush-icon-symbol-size" to "0.5em",
                "mush-card-primary-font-size" to "18px",
                "mush-card-primary-font-weight" to "700",
                "mush-card-primary-line-height" to "26px",
                "mush-card-primary-color" to "#112233",
                "mush-card-primary-letter-spacing" to "1.8px",
                "mush-card-secondary-font-size" to "15px",
                "mush-card-secondary-font-weight" to "600",
                "mush-card-secondary-line-height" to "22px",
                "mush-card-secondary-color" to "#445566",
                "mush-card-secondary-letter-spacing" to "0.6px",
                "mush-control-height" to "54px",
                "mush-control-border-radius" to "4px",
                "mush-control-button-ratio" to "1.5",
                "mush-control-icon-size" to "0.5em",
                "mush-control-spacing" to "16px",
                "mush-badge-size" to "22px",
                "mush-badge-icon-size" to "0.5em",
                "mush-badge-border-radius" to "4px",
            ),
        )
        val light = MushroomLightCardView(
            custom,
            LovelaceParser.parseCard(
                JSONObject("""{"type":"custom:mushroom-light-card","entity":"light.missing","show_brightness_control":true}"""),
            ),
        )
        place(light)

        // Icon shape & symbol (0.5em of 48px = 24px).
        val shape = light.iconView as ViewGroup
        assertEquals("icon width", 48, shape.width)
        assertEquals("icon height", 48, shape.height)
        val symbol = shape.getChildAt(0)
        assertEquals("icon symbol width", 24, symbol.width)
        assertEquals("icon symbol height", 24, symbol.height)

        // Badge (22px, 0.5em = 11px icon, 4px rounded rect).
        val badge = (shape.parent as ViewGroup).getChildAt(1) as ViewGroup
        assertEquals(View.VISIBLE, badge.visibility)
        assertEquals("badge width", 22, badge.width)
        assertEquals("badge height", 22, badge.height)
        val badgeIcon = badge.getChildAt(0)
        assertEquals("badge icon width", 11, badgeIcon.width)
        assertEquals("badge icon height", 11, badgeIcon.height)
        val badgeBg = badge.background as GradientDrawable
        assertEquals("badge shape is rectangle for 4px radius", GradientDrawable.RECTANGLE, badgeBg.shape)

        // Primary & secondary info typography.
        val texts = all(light).filterIsInstance<TextView>()
        val primary = texts.first { it.text.toString() == "Porch" }
        val secondary = texts.first { it.text.toString() == "Unavailable" }
        assertEquals(18f, primary.textSize, 0.5f)
        assertEquals(Color.parseColor("#112233"), primary.currentTextColor)
        assertEquals(26, primary.height)
        assertEquals(1.8f / 18f, primary.letterSpacing, 0.01f)
        assertEquals(15f, secondary.textSize, 0.5f)
        assertEquals(Color.parseColor("#445566"), secondary.currentTextColor)
        assertEquals(22, secondary.height)
        assertEquals(0.6f / 15f, secondary.letterSpacing, 0.01f)

        // Control height & spacing (slider height = 54px, actions padding = 16px).
        val slider = all(light).filterIsInstance<HaHorizontalSliderView>().single()
        assertEquals("slider height", 54, slider.height)
        val actions = slider.parent.parent as View
        assertEquals("actions left padding", 16, actions.paddingLeft)
        assertEquals("actions bottom padding", 16, actions.paddingBottom)
    }

    @Test
    fun horizontalLayoutUsesIconSizeAndSpacingForControlsAndAppliesButtonRatio() {
        val custom = ctx(
            mapOf(
                "mush-spacing" to "14px",
                "mush-icon-size" to "44px",
                "mush-control-height" to "60px",
                "mush-control-button-ratio" to "1.5",
                "mush-control-spacing" to "20px",
                "mush-control-border-radius" to "3px",
                "mush-control-icon-size" to "0.5em",
            ),
        )
        val climate = MushroomClimateCardView(
            custom,
            LovelaceParser.parseCard(
                JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.hall","layout":"horizontal","show_temperature_control":true,"hvac_modes":["off","heat"]}"""),
            ),
        )
        place(climate, w = 500)

        // In horizontal layout, --control-height becomes --icon-size (44px) and button width is 44 * 1.5 = 66px.
        val switchBtn = all(climate).first { it.contentDescription == "HVAC modes" } as ViewGroup
        assertEquals("horizontal control height = icon-size", 44, switchBtn.height)
        assertEquals("button width = controlHeight * ratio", 66, switchBtn.width)
        val icon = switchBtn.getChildAt(0) as MdiIconView
        assertEquals("control icon = 0.5em of 44px", 22f, icon.glyphPx, 0.5f)
        val bg = switchBtn.background as GradientDrawable
        assertEquals(GradientDrawable.RECTANGLE, bg.shape)
    }

    @Test
    fun tileBackedMushroomEntityCardAppliesSpacingIconInfoAndBadgeThemeSizes() {
        val compact = ctx(
            mapOf(
                "mush-spacing" to "4px",
                "mush-icon-size" to "28px",
                "mush-icon-symbol-size" to "16px",
                "mush-card-primary-font-size" to "13px",
                "mush-card-primary-line-height" to "16px",
                "mush-card-primary-color" to "#223344",
                "mush-card-secondary-font-size" to "11px",
                "mush-card-secondary-line-height" to "12px",
                "mush-card-secondary-color" to "#556677",
                "mush-badge-size" to "18px",
                "mush-badge-icon-size" to "10px",
                "mush-badge-border-radius" to "3px",
            ),
        )
        val entity = TileCardView(
            compact,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-entity-card","entity":"light.missing"}""")),
        )
        place(entity)

        // Compact spacing (4px) + 28px icon shrinks card below default 56px.
        assertTrue("compact mushroom entity card shrinks below 56px (got ${entity.height})", entity.height < 48)

        val iconWrap = all(entity).single { entity.isIconView(it) } as ViewGroup
        val iconFrame = iconWrap.parent as ViewGroup
        assertEquals("entity icon shape width", 28, iconFrame.width)
        assertEquals("entity icon shape height", 28, iconFrame.height)
        val symbol = iconWrap.getChildAt(0)
        assertEquals("entity icon symbol width", 16, symbol.width)
        assertEquals("entity icon symbol height", 16, symbol.height)

        assertEquals(13f, entity.titleView.textSize, 0.5f)
        assertEquals(Color.parseColor("#223344"), entity.titleView.currentTextColor)
        assertEquals(16, entity.titleView.height)
        assertEquals(11f, entity.stateView.textSize, 0.5f)
        assertEquals(Color.parseColor("#556677"), entity.stateView.currentTextColor)
        assertEquals(12, entity.stateView.height)

        // Unavailable badge on tile-backed Mushroom card.
        val badge = iconFrame.getChildAt(iconFrame.childCount - 1) as ViewGroup
        assertEquals(View.VISIBLE, badge.visibility)
        assertEquals(18, badge.width)
        assertEquals(18, badge.height)
        assertEquals(10, badge.getChildAt(0).width)
        assertEquals(GradientDrawable.RECTANGLE, (badge.background as GradientDrawable).shape)

        // Standard HA tile card must ignore --mush-* variables.
        val haTile = TileCardView(
            compact,
            LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.desk"}""")),
        )
        place(haTile)
        assertTrue("HA tile keeps >= 56px height", haTile.height >= 56)
        assertEquals(14f, haTile.titleView.textSize, 0.5f)
    }

    @Test
    fun selectCardFollowsControlHeightAndBorderRadius() {
        val custom = ctx(
            mapOf(
                "mush-control-height" to "50px",
                "mush-control-border-radius" to "4px",
                "mush-control-spacing" to "16px",
            ),
        )
        val select = MushroomSelectCardView(
            custom,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-select-card","entity":"select.mode"}""")),
        )
        place(select)
        val menu = all(select).filterIsInstance<HaSelectMenuBox>().single()
        assertEquals("select height = control-height", 50, menu.height)
    }

    @Test
    fun narrowHorizontalCardCentersOverflowingIconAndGap() {
        val custom = ctx(mapOf("mush-spacing" to "16px", "mush-icon-size" to "46px"))
        val light = MushroomLightCardView(
            custom,
            LovelaceParser.parseCard(
                JSONObject("""{"type":"custom:mushroom-light-card","entity":"light.desk","layout":"horizontal","show_brightness_control":true}"""),
            ),
        )
        place(light, w = 150)
        // stateItem gets half of (150 - 16) = 67 px; icon (46) + gap (16) = 62 px centered inside 67 px -> left ~ 3 px,
        // matching mushroom-state-item's `justify-content: center` instead of pinning at paddingLeft (16 px).
        val iconFrame = light.iconView.parent as View
        assertTrue("overflowing horizontal icon centers left of padding (got ${iconFrame.left})", iconFrame.left in 0..6)
    }

    @Test
    fun themePrimaryLineHeightWinsForLatinAndHebrewNames() {
        val custom = ctx(mapOf("mush-card-primary-line-height" to "28px"))
        fun card(name: String): TileCardView = TileCardView(
            custom,
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-entity-card","entity":"light.desk","name":"$name"}""")),
        ).also { place(it) }
        fun baselineInCard(card: TileCardView): Int {
            var y = card.titleView.drawnBaseline
            var v: View = card.titleView
            while (v !== card) {
                y += v.top
                v = v.parent as View
            }
            return y
        }
        val latin = card("Kitchen")
        val hebrew = card("מטבח")
        assertEquals("Latin title obeys --mush-card-primary-line-height", 28, latin.titleView.height)
        assertEquals("Hebrew title obeys --mush-card-primary-line-height", 28, hebrew.titleView.height)
        assertEquals("Hebrew and Latin titles share the same baseline", baselineInCard(latin), baselineInCard(hebrew))
    }
}
