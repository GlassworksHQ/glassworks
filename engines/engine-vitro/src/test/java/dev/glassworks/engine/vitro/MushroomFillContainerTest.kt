/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Mushroom 5.3.0 `utils/card-styles.ts` height rules (#4234):
 * - Shell cards (`ha-card { height: auto }`) keep their own height beside a taller card unless `fill_container: true`
 *   or inside a Sections grid (`:host([layout="grid"])`).
 * - Empty space below a short card has no surface, ripple, or tap target.
 * - `mushroom-template-card` always has `ha-card { height: 100% }`; `mushroom-title-card` follows `pg` (`height: auto`
 *   outside `layout="grid"`); `mushroom-chips-card` has no fill/tap in empty space.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomFillContainerTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun seed() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk Lamp", "brightness" to 200, "supported_color_modes" to listOf("brightness"))))
        store.putLocal(EntityState("light.porch", "off", mapOf("friendly_name" to "Porch Light")))
        store.putLocal(EntityState("sensor.hall", "21.4", mapOf("friendly_name" to "Hall Temp", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("switch.gate", "on", mapOf("friendly_name" to "Gate")))
        store.putLocal(EntityState("cover.blinds", "open", mapOf("friendly_name" to "Blinds", "current_position" to 60, "supported_features" to 15)))
        store.putLocal(EntityState("fan.office", "on", mapOf("friendly_name" to "Office Fan", "percentage" to 50, "supported_features" to 1)))
        store.putLocal(EntityState("number.volume", "42", mapOf("friendly_name" to "Gain", "min" to 0, "max" to 100, "step" to 1)))
        store.putLocal(EntityState("vacuum.bot", "docked", mapOf("friendly_name" to "Bot", "supported_features" to 12)))
        store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("friendly_name" to "Home Alarm", "supported_features" to 3)))
        ShadowLooper.idleMainLooper()
    }

    private fun renderDashboard(dashboardJson: String, width: Int = 500, height: Int = 900, onAction: (String) -> Unit = {}): VitroView {
        seed()
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply {
            useTestSession(callService = { domain, service, _, _ -> onAction("$domain.$service") })
            holdFirstBuildForStatesMs = 0
        }
        activity.setContentView(vitro)
        vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboardJson)), null)
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vitro.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            vitro.layout(0, 0, width, height)
        }
        return vitro
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun dispatchTap(target: View, x: Float, y: Float): Boolean {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0)
        val handledDown = target.dispatchTouchEvent(down)
        val handledUp = target.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        ShadowLooper.idleMainLooper()
        return handledDown || handledUp
    }

    private val tallSibling = """
        {"type":"vertical-stack","cards":[
            {"type":"tile","entity":"light.porch"},
            {"type":"tile","entity":"sensor.hall"},
            {"type":"tile","entity":"switch.gate"},
            {"type":"tile","entity":"cover.blinds"}
        ]}
    """.trimIndent()

    private fun lightCard(fill: Boolean, controls: Boolean = true) = """
        {"type":"custom:mushroom-light-card","entity":"light.desk","fill_container":$fill,
         "show_brightness_control":$controls,
         "tap_action":{"action":"call-service","service":"light.toggle","target":{"entity_id":"light.desk"}}}
    """.trimIndent()

    private fun entityCard(fill: Boolean) = """
        {"type":"custom:mushroom-entity-card","entity":"light.desk","fill_container":$fill,
         "tap_action":{"action":"call-service","service":"light.toggle","target":{"entity_id":"light.desk"}}}
    """.trimIndent()

    @Test
    fun horizontalStackKeepsNaturalHeightWithoutFillContainerAndIgnoresTapsBelow() {
        val calls = ArrayList<String>()
        val vFalse = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[${lightCard(false)},$tallSibling]}]}]}""",
            onAction = { calls += it },
        )
        val rowFalse = allViews(vFalse).filterIsInstance<HorizontalStackRow>().first()
        val cardFalse = allViews(rowFalse).filterIsInstance<MushroomLightCardView>().single()
        assertTrue("row is taller than the short card (${cardFalse.height} < ${rowFalse.height})", cardFalse.height < rowFalse.height - 40)
        assertEquals("short card stays top-aligned", 0, cardFalse.top)

        // Empty space below the short card belongs to nobody: no tap handled, no service call.
        val emptyY = cardFalse.bottom + 20f
        assertTrue("empty space falls inside the row", emptyY < rowFalse.height)
        assertFalse("touch below short card must not be handled", dispatchTap(rowFalse, cardFalse.left + cardFalse.width / 2f, emptyY))
        assertTrue("no action fires in empty space", calls.isEmpty())

        // With fill_container: true, the same card fills the row and taps in the lower half fire.
        val vTrue = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[${lightCard(true)},$tallSibling]}]}]}""",
            onAction = { calls += it },
        )
        val rowTrue = allViews(vTrue).filterIsInstance<HorizontalStackRow>().first()
        val cardTrue = allViews(rowTrue).filterIsInstance<MushroomLightCardView>().single()
        assertEquals("fill_container: true stretches to full row height", rowTrue.height, cardTrue.height)
        assertTrue("touch in lower stretched area hits the card", dispatchTap(rowTrue, cardTrue.left + cardTrue.width / 2f, emptyY))
        assertEquals(listOf("light.toggle"), calls)

        // Same for Mushroom cards rendered by TileCardView (e.g. mushroom-entity-card, control-less light/fan/cover).
        calls.clear()
        val tileFalse = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[${entityCard(false)},$tallSibling]}]}]}""",
            onAction = { calls += it },
        )
        val tileRowFalse = allViews(tileFalse).filterIsInstance<HorizontalStackRow>().first()
        val entityFalse = allViews(tileRowFalse).filterIsInstance<TileCardView>().single { it.cardType == "custom:mushroom-entity-card" }
        assertTrue("TileCardView mushroom card keeps natural height (${entityFalse.height} < ${tileRowFalse.height})", entityFalse.height < tileRowFalse.height - 40)
        assertFalse("touch below short entity card ignored", dispatchTap(tileRowFalse, entityFalse.left + entityFalse.width / 2f, entityFalse.bottom + 20f))
        assertTrue("no action fires below short entity card", calls.isEmpty())

        val tileTrue = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[${entityCard(true)},$tallSibling]}]}]}""",
            onAction = { calls += it },
        )
        val tileRowTrue = allViews(tileTrue).filterIsInstance<HorizontalStackRow>().first()
        val entityTrue = allViews(tileRowTrue).filterIsInstance<TileCardView>().single { it.cardType == "custom:mushroom-entity-card" }
        assertEquals("TileCardView mushroom card with fill_container: true fills row", tileRowTrue.height, entityTrue.height)
        assertTrue("touch in lower stretched entity card hits", dispatchTap(tileRowTrue, entityTrue.left + entityTrue.width / 2f, entityFalse.bottom + 20f))
        assertEquals(listOf("light.toggle"), calls)
    }

    @Test
    fun gridCardNonSquareAndSquareRespectFillContainer() {
        for (square in listOf(false, true)) {
            val calls = ArrayList<String>()
            val vFalse = renderDashboard(
                """{"views":[{"cards":[{"type":"grid","columns":2,"square":$square,"cards":[${lightCard(false)},$tallSibling]}]}]}""",
                onAction = { calls += it },
            )
            val gridFalse = allViews(vFalse).filterIsInstance<GridCardLayout>().first()
            val cardFalse = allViews(gridFalse).filterIsInstance<MushroomLightCardView>().single()
            val rowH = gridFalse.rowHeights.first()
            assertTrue("square=$square: fill_container=false keeps natural height (${cardFalse.height} < $rowH)", cardFalse.height < rowH - 40)
            assertFalse("square=$square: tap below card ignored", dispatchTap(gridFalse, cardFalse.left + cardFalse.width / 2f, cardFalse.bottom + 20f))
            assertTrue("square=$square: no call below card", calls.isEmpty())

            val vTrue = renderDashboard(
                """{"views":[{"cards":[{"type":"grid","columns":2,"square":$square,"cards":[${lightCard(true)},$tallSibling]}]}]}""",
                onAction = { calls += it },
            )
            val gridTrue = allViews(vTrue).filterIsInstance<GridCardLayout>().first()
            val cardTrue = allViews(gridTrue).filterIsInstance<MushroomLightCardView>().single()
            assertEquals("square=$square: fill_container=true fills grid row", gridTrue.rowHeights.first(), cardTrue.height)
        }
    }

    @Test
    fun sectionsGridStretchesDirectChildWhileStackInsideSectionFollowsFillContainer() {
        // Direct child of a Sections grid receives layout="grid": stretches to its multi-row cell even with fill_container: false.
        val direct = renderDashboard(
            """{"views":[{"type":"sections","sections":[{"type":"grid","cards":[
                {"type":"custom:mushroom-light-card","entity":"light.desk","show_brightness_control":true,"fill_container":false,"grid_options":{"columns":6,"rows":3}}
            ]}]}]}""",
        )
        val directCard = allViews(direct).filterIsInstance<MushroomLightCardView>().single()
        assertTrue("direct sections card fills 3-row cell (${directCard.height} >= 180)", directCard.height >= 180)

        // Stack inside a section does not forward layout="grid": fill_container: false keeps own height, true stretches.
        val stackInSec = renderDashboard(
            """{"views":[{"type":"sections","sections":[{"type":"grid","cards":[
                {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[${lightCard(false)},$tallSibling]},
                {"type":"horizontal-stack","grid_options":{"columns":12,"rows":"auto"},"cards":[${lightCard(true)},$tallSibling]}
            ]}]}]}""",
        )
        val rows = allViews(stackInSec).filterIsInstance<HorizontalStackRow>()
        val cards = allViews(stackInSec).filterIsInstance<MushroomLightCardView>()
        assertEquals(2, rows.size)
        assertEquals(2, cards.size)
        assertTrue("stack in section: false stays short (${cards[0].height} < ${rows[0].height})", cards[0].height < rows[0].height - 40)
        assertEquals("stack in section: true fills row", rows[1].height, cards[1].height)
    }

    @Test
    fun layoutCardConditionalAutoEntitiesAndStackInCardFollowFillContainer() {
        // 1. layout-card grid-layout: no layout="grid", so false keeps own height and true fills row.
        val lcFalse = renderDashboard(
            """{"views":[{"type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr"},"cards":[${lightCard(false)},$tallSibling]}]}""",
        )
        val lcTrue = renderDashboard(
            """{"views":[{"type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr"},"cards":[${lightCard(true)},$tallSibling]}]}""",
        )
        val lcCardFalse = allViews(lcFalse).filterIsInstance<MushroomLightCardView>().single()
        val lcCardTrue = allViews(lcTrue).filterIsInstance<MushroomLightCardView>().single()
        assertTrue("layout-card: false (${lcCardFalse.height}) < true (${lcCardTrue.height})", lcCardFalse.height < lcCardTrue.height - 40)

        // 2. conditional inside horizontal-stack
        fun cond(fill: Boolean) = """{"type":"conditional","conditions":[{"condition":"state","entity":"light.desk","state":"on"}],"card":${lightCard(fill)}}"""
        val condView = renderDashboard(
            """{"views":[{"cards":[
                {"type":"horizontal-stack","cards":[${cond(false)},$tallSibling]},
                {"type":"horizontal-stack","cards":[${cond(true)},$tallSibling]}
            ]}]}""",
        )
        val condRows = allViews(condView).filterIsInstance<HorizontalStackRow>()
        val condCards = allViews(condView).filterIsInstance<MushroomLightCardView>()
        assertTrue("conditional in stack: false stays short", condCards[0].height < condRows[0].height - 40)
        assertEquals("conditional in stack: true fills row", condRows[1].height, condCards[1].height)

        // 3. auto-entities inside horizontal-stack
        val aeCardFalse = """{"type":"custom:auto-entities","card":{"type":"grid","columns":1,"square":false},"card_param":"cards","filter":{"include":[{"entity_id":"light.desk","options":{"type":"custom:mushroom-light-card","show_brightness_control":true,"fill_container":false}}]}}"""
        val aeCardTrue = """{"type":"custom:auto-entities","card":{"type":"grid","columns":1,"square":false},"card_param":"cards","filter":{"include":[{"entity_id":"light.desk","options":{"type":"custom:mushroom-light-card","show_brightness_control":true,"fill_container":true}}]}}"""
        val aeView = renderDashboard(
            """{"views":[{"cards":[
                {"type":"horizontal-stack","cards":[$aeCardFalse,$tallSibling]},
                {"type":"horizontal-stack","cards":[$aeCardTrue,$tallSibling]}
            ]}]}""",
        )
        val aeRows = allViews(aeView).filterIsInstance<HorizontalStackRow>()
        val aeCards = allViews(aeView).filterIsInstance<MushroomLightCardView>()
        assertTrue("auto-entities in stack: false stays short (${aeCards[0].height} < ${aeRows[0].height})", aeCards[0].height < aeRows[0].height - 40)
        assertEquals("auto-entities in stack: true fills row", aeRows[1].height, aeCards[1].height)

        // 4. stack-in-card (mode: horizontal, keep background)
        val sicView = renderDashboard(
            """{"views":[{"cards":[
                {"type":"custom:stack-in-card","mode":"horizontal","keep":{"background":true},"cards":[${lightCard(false)},$tallSibling]},
                {"type":"custom:stack-in-card","mode":"horizontal","keep":{"background":true},"cards":[${lightCard(true)},$tallSibling]}
            ]}]}""",
        )
        val sicCards = allViews(sicView).filterIsInstance<MushroomLightCardView>()
        assertTrue("stack-in-card horizontal: false (${sicCards[0].height}) < true (${sicCards[1].height})", sicCards[0].height < sicCards[1].height - 40)
    }

    @Test
    fun nonShellMushroomCardsFollowTheirOwnHeightRules() {
        // mushroom-template-card always has `ha-card { height: 100% }` in Mushroom 5.3.0.
        val tplView = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[
                {"type":"custom:mushroom-template-card","primary":"Template","icon":"mdi:star"},
                $tallSibling
            ]}]}]}""",
        )
        val tplRow = allViews(tplView).filterIsInstance<HorizontalStackRow>().first()
        val tplCard = allViews(tplView).filterIsInstance<TileCardView>().single { it.cardType == "custom:mushroom-template-card" }
        assertEquals("mushroom-template-card always stretches in horizontal-stack", tplRow.height, tplCard.height)

        // mushroom-title-card uses pg (`height: auto` outside layout="grid"), unless card_mod sets a non-auto height.
        val titleView = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[
                {"type":"custom:mushroom-title-card","title":"Hello"},
                $tallSibling
            ]}]}]}""",
        )
        val titleRow = allViews(titleView).filterIsInstance<HorizontalStackRow>().first()
        val titleCard = allViews(titleView).filterIsInstance<MushroomTitleCardView>().single()
        assertTrue("mushroom-title-card keeps natural height in stack (${titleCard.height} < ${titleRow.height})", titleCard.height < titleRow.height - 40)

        // A pinned mushroom-title-card with an explicit card_mod height keeps its 200 px height (not shrunk to natural).
        val pinnedTitle = renderDashboard(
            """{"views":[{"cards":[
                {"type":"custom:mushroom-title-card","title":"Pinned","card_mod":{"style":"ha-card { position: fixed; bottom: 0; left: 0; width: 300px; height: 200px; }"}}
            ]}]}""",
        )
        val pinnedCard = allViews(pinnedTitle).filterIsInstance<MushroomTitleCardView>().single()
        assertEquals("pinned mushroom-title-card keeps explicit 200 px height", 200, pinnedCard.height)

        // In a horizontal-stack, a mushroom-title-card with card_mod `height: 100%` fills the taller row.
        val stretchedTitle = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[
                {"type":"custom:mushroom-title-card","title":"Tall","card_mod":{"style":"ha-card { height: 100%; }"}},
                $tallSibling
            ]}]}]}""",
        )
        val stretchedRow = allViews(stretchedTitle).filterIsInstance<HorizontalStackRow>().first()
        val stretchedCard = allViews(stretchedTitle).filterIsInstance<MushroomTitleCardView>().single()
        assertEquals("mushroom-title-card with card_mod height: 100% fills stack row", stretchedRow.height, stretchedCard.height)

        // mushroom-chips-card has transparent surface and ignores taps in empty space below chips.
        val calls = ArrayList<String>()
        val chipsView = renderDashboard(
            """{"views":[{"cards":[{"type":"horizontal-stack","cards":[
                {"type":"custom:mushroom-chips-card","chips":[{"type":"entity","entity":"light.desk","tap_action":{"action":"call-service","service":"light.toggle","target":{"entity_id":"light.desk"}}}]},
                $tallSibling
            ]}]}]}""",
            onAction = { calls += it },
        )
        val chipsRow = allViews(chipsView).filterIsInstance<HorizontalStackRow>().first()
        val chipsCard = allViews(chipsView).filterIsInstance<MushroomChipsCardView>().single()
        assertFalse("empty space under chips does not handle taps", dispatchTap(chipsRow, chipsCard.left + 20f, chipsRow.height - 10f))
        assertTrue("no action fires below chips", calls.isEmpty())
    }

    @Test
    fun sevenRemainingShellCardsRouteFillContainerNatively() {
        val cases = listOf(
            "custom:mushroom-alarm-control-panel-card" to "alarm_control_panel.home",
            "custom:mushroom-cover-card" to "cover.blinds",
            "custom:mushroom-entity-card" to "light.desk",
            "custom:mushroom-fan-card" to "fan.office",
            "custom:mushroom-light-card" to "light.desk",
            "custom:mushroom-number-card" to "number.volume",
            "custom:mushroom-vacuum-card" to "vacuum.bot",
        )
        for ((type, entity) in cases) {
            assertTrue("$type fill_container: true native", NativeOptions.cardReasons(type, JSONObject("""{"type":"$type","entity":"$entity","fill_container":true}""")).isEmpty())
            assertTrue("$type fill_container: false native", NativeOptions.cardReasons(type, JSONObject("""{"type":"$type","entity":"$entity","fill_container":false}""")).isEmpty())
            assertTrue("$type fill_container: invalid falls back", NativeOptions.cardReasons(type, JSONObject("""{"type":"$type","entity":"$entity","fill_container":"yes"}""")).isNotEmpty())
        }
    }
}
