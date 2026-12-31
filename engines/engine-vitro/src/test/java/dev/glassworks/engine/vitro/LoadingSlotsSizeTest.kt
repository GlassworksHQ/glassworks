/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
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
import java.util.concurrent.TimeUnit

/** Only a card that is as large without its state as with it may wait in its place. Any other keeps the view waiting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h1200dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoadingSlotsSizeTest {
    private val room = "light.room"
    private val below = """{"type":"tile","entity":"sensor.below"}"""

    private inner class Page(view: String, theme: JSONObject? = null) {
        private val activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        private val store = EntityStore()
        val page = VitroView(activity, store, 0xff111111.toInt())
        val built get() = page.viewCache.isNotEmpty()

        init {
            store.putLocal(EntityState("sensor.below", "1", emptyMap()))
            page.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }))
            page.holdFirstBuildForStatesMs = 1_000
            if (theme != null) page.setThemes(ThemeCatalog.parse(JSONObject().put("default_theme", "Large")
                .put("default_dark_theme", "Large").put("themes", JSONObject().put("Large", theme).put("Unit", JSONObject().put("ha-font-size-l", "40px")))))
            activity.setContentView(page, FrameLayout.LayoutParams(400, 1200))
            page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
            layout()
        }

        fun layout() {
            ShadowLooper.idleMainLooper(0, TimeUnit.MILLISECONDS)
            page.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, 400, 1200)
        }

        /** The state, with a name far longer than the entity's id and all a light can do. */
        fun arrive() {
            store.putLocal(EntityState(room, "45", mapOf(
                "friendly_name" to "The long name of the lamp beside the window in the living room", "unit_of_measurement" to "kWh",
                "brightness" to 128, "supported_color_modes" to listOf("brightness"),
            )))
            layout()
        }

        private fun cards(v: View): List<CardSurface> = if (v is CardSurface) listOf(v) else
            (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { cards(g.getChildAt(it)) } }.orEmpty()

        val waiting get() = cards(page).filter { it.loadingSlot != null }

        fun places(): List<List<Int>> = cards(page).map { c ->
            val at = IntArray(2).also(c::getLocationInWindow)
            listOf(at[0], at[1], c.width, c.height)
        }

        fun close() = page.closeIslands()
    }

    private fun masonry(card: String) = """{"type":"masonry","cards":[$card,$below]}"""
    private fun section(card: String, rows: String?) = JSONObject(card).also { c ->
        if (rows != null) c.put("grid_options", JSONObject("""{"columns":12,"rows":$rows}"""))
    }.let { """{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[$it,$below]}]}""" }

    private fun staysInPlace(view: String, theme: JSONObject? = null) {
        val p = Page(view, theme)
        assertTrue("built while it waits: $view", p.built)
        assertEquals("one card waits: $view", 1, p.waiting.size)
        val before = p.places()
        p.arrive()
        assertTrue(p.waiting.isEmpty())
        assertEquals("nothing moves: $view", before, p.places())
        p.close()
    }

    private fun waitsForTheState(view: String, theme: JSONObject? = null) {
        val p = Page(view, theme)
        assertTrue("not built on a guess: $view", !p.built)
        p.arrive()
        assertTrue("built with its state: $view", p.built)
        p.close()
    }

    private val sameSize = listOf(
        """{"type":"tile","entity":"$room"}""",
        """{"type":"tile","entity":"$room","name":[{"type":"device"},{"type":"entity"}]}""",
        """{"type":"tile","entity":"$room","vertical":true}""",
        """{"type":"tile","entity":"$room","vertical":true,"name":"","hide_state":true}""",
        """{"type":"entity","entity":"$room"}""",
        """{"type":"button","entity":"$room","name":"A name that takes more than one line in a card this wide, state or not"}""",
        """{"type":"button","entity":"$room","show_name":false}""",
    )

    private val otherSize = listOf(
        """{"type":"tile","entity":"$room","features":[{"type":"light-brightness"}]}""",
        """{"type":"tile","entity":"$room","vertical":true,"primary":null,"name":null}""",
        """{"type":"entity","entity":"$room","footer":{"type":"picture","image":"/local/a.png"}}""",
        """{"type":"button","entity":"$room","name":"Room","show_state":true}""",
        """{"type":"button","entity":"$room"}""",
        """{"type":"gauge","entity":"$room"}""",
    )

    @Test fun aCardOfTheSameSizeWaitsInItsPlaceInMasonry() = sameSize.forEach { staysInPlace(masonry(it)) }

    @Test fun aCardOfTheSameSizeWaitsInItsPlaceInAnAutoRow() = sameSize.forEach { staysInPlace(section(it, "\"auto\"")) }

    @Test fun aFixedSlotHoldsAnyOfThem() = (sameSize + otherSize).forEach { staysInPlace(section(it, "4")) }

    @Test fun aCardThatGrowsWithItsStateKeepsMasonryWaiting() = otherSize.forEach { waitsForTheState(masonry(it)) }

    @Test fun aCardThatGrowsWithItsStateKeepsAnAutoRowWaiting() = otherSize.forEach { waitsForTheState(section(it, "\"auto\"")) }

    /** The unit comes with the state. Larger than the 28 px value, it makes the line taller. */
    @Test fun anEntityCardWaitsOnlyWhereItsUnitIsLargerThanItsValue() {
        fun size(px: Int) = JSONObject().put("ha-font-size-l", "${px}px")
        val entity = """{"type":"entity","entity":"$room"}"""
        for (layout in listOf<(String) -> String>(::masonry, { section(it, "\"auto\"") })) {
            staysInPlace(layout(entity), size(18))
            waitsForTheState(layout(entity), size(40))
            waitsForTheState(layout("""{"type":"entity","entity":"$room","card_mod":{"style":"ha-card { --ha-font-size-l: 40px; }"}}"""))
            waitsForTheState(layout(entity), JSONObject().put("card-mod-theme", "Large").put("card-mod-card", "ha-card { --ha-font-size-l: 40px; }"))
        }
        staysInPlace(section(entity, "4"), size(40))
        // The value has a size of its own (#4804).
        for (layout in listOf<(String) -> String>(::masonry, { section(it, "\"auto\"") })) {
            fun sizes(unit: Int, value: Int) = size(unit).put("ha-font-size-3xl", "${value}px")
            staysInPlace(layout(entity), sizes(40, 48))
            waitsForTheState(layout(entity), sizes(16, 14))
            staysInPlace(layout(entity), JSONObject().put("ha-font-size-scale", "2"))
            waitsForTheState(layout("""{"type":"entity","entity":"$room","card_mod":{"style":"ha-card { --ha-font-size-3xl: 12px; }"}}"""))
            waitsForTheState(layout(entity), JSONObject().put("card-mod-theme", "Large").put("card-mod-card", "ha-card { --ha-font-size-3xl: {{ 40 }}px; }"))
        }
    }

    /** What the card will read: its own theme, its `card_mod` and the theme's `card-mod-card`, with the rule for its class. */
    @Test fun anEntityCardsUnitIsMeasuredInTheSizeTheCardItselfGets() {
        fun card(more: String) = """{"type":"entity","entity":"$room",$more}"""
        fun mod(css: String) = """"card_mod":{"style":"$css"}"""
        val classes = JSONObject().put("card-mod-theme", "Large").put("card-mod-card", ":host(.big) ha-card { --ha-font-size-l: 40px; }")
        for (layout in listOf<(String) -> String>(::masonry, { section(it, "\"auto\"") })) {
            waitsForTheState(layout(card(""""theme":"Unit"""")), JSONObject().put("ha-font-size-l", "16px"))
            staysInPlace(layout(card(mod("ha-card { --ha-font-size-l: 18px; }"))))
            staysInPlace(layout(card(mod("ha-card { --ha-font-size-l: 18px; }"))), JSONObject().put("ha-font-size-l", "40px"))
            waitsForTheState(layout(card(""""card_mod":{"class":"big"}""")), classes)
            staysInPlace(layout(card(""""card_mod":{"class":"other"}""")), classes)
            // While a template in it is unanswered, the card is built without its own style, and Home Assistant's answer brings all of it.
            fun byUnit(px: Int) = JSONObject().put("card-mod-theme", "Large").put("card-mod-card", "ha-card { --ha-font-size-l: var(--unit, ${px}px); }")
            staysInPlace(layout(card(mod("ha-card { --unit: 18px; }"))), byUnit(40))
            waitsForTheState(layout(card(mod("ha-card { --unit: 18px; color: {{ 'red' }}; }"))), byUnit(40))
            waitsForTheState(layout(card(mod("ha-card { --unit: 40px; color: {{ 'red' }}; }"))), byUnit(18))
            staysInPlace(layout(card(mod("ha-card { color: {{ 'red' }}; }"))))
            waitsForTheState(layout(card(mod("ha-card { color: {{ 'red' }}; }"))), byUnit(40))
            waitsForTheState(layout(card(""""card_mod":{"class":"big","style":"ha-card { color: {{ 'red' }}; }"}""")), classes)
            // What a template comes to isn't known yet.
            waitsForTheState(layout(card(mod("ha-card { --ha-font-size-l: {{ 18 }}px; }"))))
        }
    }

    @Test fun columnsAsWideAsTheirTextWait() {
        for (type in listOf("sidebar", "custom:grid-layout")) waitsForTheState("""{"type":"$type","cards":[${sameSize[0]},$below]}""")
    }

    @Test fun aGridCardWaitsForTheStatesInside() = waitsForTheState(masonry("""{"type":"grid","columns":2,"cards":[${sameSize[0]},$below]}"""))

    @Test fun anotherUseOfTheEntityKeepsTheViewWaiting() {
        val tile = sameSize[0]
        val conditional = """{"type":"conditional","conditions":[{"condition":"state","entity":"$room","state":"on"}],"card":$below}"""
        for (other in listOf(
            """{"type":"vertical-stack","cards":[$conditional]}""",
            """{"type":"vertical-stack","cards":[$tile]}""",
            """{"type":"entities","entities":["$room"]}""",
            """{"type":"entity-filter","entities":["$room"],"state_filter":["on"]}""",
            """{"type":"heading","heading":"Room","badges":[{"type":"entity","entity":"$room"}]}""",
            """{"type":"tile","entity":"sensor.below","visibility":[{"condition":"state","entity":"$room","state":"on"}]}""",
        )) waitsForTheState(masonry("$tile,$other"))
        waitsForTheState("""{"type":"masonry","badges":[{"type":"entity","entity":"$room"}],"cards":[$tile,$below]}""")
        waitsForTheState(masonry("""{"type":"tile","entity":"$room","tap_action":{"action":"more-info","entity":"$room"}}"""))
    }

    @Test fun twoCardsOfTheirOwnMayWaitForTheSameEntity() {
        val p = Page(masonry("${sameSize[0]},${sameSize[4]}"))
        assertEquals(2, p.waiting.size)
        p.arrive()
        assertTrue(p.waiting.isEmpty())
        assertTrue(p.places().size == 3)
        p.close()
    }
}
