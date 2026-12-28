/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Verifies #4894: an empty `icon: ""` draws identically to `icon: null` (and to a missing `icon` everywhere except
 * `weblink` and `cast`, where both `""` and `null` replace the spread default with an empty padded icon slot), while
 * whitespace-only `" "` stays rejected by [NativeOptions] because JavaScript treats `" "` as truthy.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class EmptyIconTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun storeWithEntities(): EntityStore = EntityStore().apply {
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk Lamp", "icon" to "mdi:desk-lamp", "brightness" to 180)))
        putLocal(EntityState("sensor.room_temp", "21.5", mapOf("friendly_name" to "Room Temp", "unit_of_measurement" to "°C", "device_class" to "temperature")))
        putLocal(EntityState("person.alex", "home", mapOf("friendly_name" to "Alex", "entity_picture" to "/local/alex.png")))
        markSnapshot(setOf("light.desk", "sensor.room_temp", "person.alex"))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun renderBitmap(view: View, widthPx: Int = 480): Bitmap {
        activity.setContentView(view)
        idleMainLooper()
        val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(wSpec, hSpec)
        val h = view.measuredHeight.coerceAtLeast(1)
        view.layout(0, 0, widthPx, h)
        idleMainLooper()
        return Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun withIcon(base: JSONObject, mode: String): JSONObject = JSONObject(base.toString()).apply {
        when (mode) {
            "missing" -> remove("icon")
            "null" -> put("icon", JSONObject.NULL)
            "empty" -> put("icon", "")
        }
    }

    private fun assertDrawsSame(label: String, build: (String) -> View, modes: List<String> = listOf("missing", "null", "empty")) {
        val first = renderBitmap(build(modes.first()))
        for (m in modes.drop(1)) {
            val next = renderBitmap(build(m))
            assertEquals("$label ($m width)", first.width, next.width)
            assertEquals("$label ($m height)", first.height, next.height)
            assertTrue("$label ($m pixels differ from ${modes.first()})", first.sameAs(next))
        }
    }

    @Test
    fun cardsDrawEmptyIconSameAsNullAndMissing() {
        val store = storeWithEntities()
        val ctx = testContext(activity, store)

        assertDrawsSame("tile", { m ->
            TileCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"tile","entity":"light.desk"}"""), m)))
        })
        assertDrawsSame("heading", { m ->
            HeadingCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"heading","heading":"Living Room"}"""), m)))
        })
        assertDrawsSame("entity", { m ->
            EntityCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"entity","entity":"sensor.room_temp"}"""), m)))
        })
        assertDrawsSame("sensor", { m ->
            EntityCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"sensor","entity":"sensor.room_temp"}"""), m)))
        })
        assertDrawsSame("light", { m ->
            LightCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"light","entity":"light.desk"}"""), m)))
        })
        assertDrawsSame("entities-header-no-title", { m ->
            EntitiesCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"entities","entities":["sensor.room_temp"]}"""), m)))
        })
        assertDrawsSame("entities-header-with-title", { m ->
            EntitiesCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"entities","title":"Room","entities":["sensor.room_temp"]}"""), m)))
        })
    }

    @Test
    fun headingBadgesDrawEmptyIconSameAsNullAndMissing() {
        val store = storeWithEntities()
        val ctx = testContext(activity, store)

        assertDrawsSame("heading-entity-badge", { m ->
            val badge = withIcon(JSONObject("""{"type":"entity","entity":"light.desk"}"""), m)
            HeadingCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Room"}""").put("badges", JSONArray().put(badge))))
        })
        assertDrawsSame("heading-button-badge", { m ->
            val badge = withIcon(JSONObject("""{"type":"button","text":"Off"}"""), m)
            HeadingCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Room"}""").put("badges", JSONArray().put(badge))))
        })
        // Heading card with icon: "" must not add a card-level icon view.
        val heading = HeadingCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Room","icon":""}""")))
        assertEquals(emptyList<MdiIconView>(), all(heading).filterIsInstance<MdiIconView>())
    }

    @Test
    fun statisticCardDrawsEmptyIconSameAsNullWithAndWithoutEntityState() {
        val store = storeWithEntities()
        val ctx = testContext(activity, store)

        // With live state: shows the entity's icon.
        assertDrawsSame("statistic-with-state", { m ->
            StatisticCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"statistic","entity":"sensor.room_temp","stat_type":"mean"}"""), m)))
        })
        val withState = StatisticCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"statistic","entity":"sensor.room_temp","stat_type":"mean","icon":""}""")))
        val iconWithState = all(withState).filterIsInstance<MdiIconView>().single()
        assertEquals(View.VISIBLE, iconWithState.visibility)
        assertEquals("mdi:thermometer", iconWithState.icon)

        // External statistic (no stateObj): icon view is GONE, matching HA's empty ha-state-icon.
        assertDrawsSame("statistic-external", { m ->
            StatisticCardView(ctx, LovelaceParser.parseCard(withIcon(JSONObject("""{"type":"statistic","entity":"energy:grid_total","stat_type":"sum"}"""), m)))
        })
        val external = StatisticCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"statistic","entity":"energy:grid_total","stat_type":"sum","icon":""}""")))
        val iconExternal = all(external).filterIsInstance<MdiIconView>().single()
        assertEquals(View.GONE, iconExternal.visibility)
    }

    @Test
    fun entitiesRowsDrawEmptyIconSameAsNullAndKeepEntityPictures() {
        val store = storeWithEntities()
        val ctx = testContext(activity, store)

        fun cardWithRow(row: JSONObject): View =
            EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"entities"}""").put("entities", JSONArray().put(row))))

        // Rows where missing, null, and "" all draw identically:
        val sameAllThree = listOf(
            "entity" to JSONObject("""{"entity":"light.desk"}"""),
            "entity-sensor" to JSONObject("""{"entity":"sensor.room_temp"}"""),
            "attribute" to JSONObject("""{"type":"attribute","entity":"light.desk","attribute":"brightness"}"""),
            "simple-entity" to JSONObject("""{"type":"simple-entity","entity":"light.desk"}"""),
            "toggle-entity" to JSONObject("""{"type":"toggle-entity","entity":"light.desk"}"""),
            "button-with-entity" to JSONObject("""{"type":"button","entity":"light.desk","name":"Run"}"""),
            "button-no-entity" to JSONObject("""{"type":"button","name":"Run"}"""),
            "call-service" to JSONObject("""{"type":"call-service","name":"Wake","action":"homeassistant.update_entity"}"""),
            "perform-action" to JSONObject("""{"type":"perform-action","name":"Wake","action":"homeassistant.update_entity"}"""),
            "text" to JSONObject("""{"type":"text","name":"Note","text":"Bins"}"""),
        )
        for ((label, base) in sameAllThree) {
            assertDrawsSame("row-$label", { m -> cardWithRow(withIcon(base, m)) })
        }

        // Plain entity row with entity_picture: icon: "" must NOT suppress the entity picture (matches state-badge.ts).
        val personRow = EntityRowConfig.parse(JSONObject("""{"entity":"person.alex","icon":""}"""))!!
        assertNull(personRow.icon)
        assertEquals("/local/alex.png", EntityRowSupport.rowPictureUrl(personRow, store["person.alex"]))

        // weblink and cast spread defaults (`{ icon: "mdi:link", ...config }`):
        // missing keeps the default icon, while BOTH "" and null replace it with an empty padded icon box.
        for ((type, defaultIcon, base) in listOf(
            Triple("weblink", "mdi:link", JSONObject("""{"type":"weblink","name":"Help","url":"/config"}""")),
            Triple("cast", "mdi:television", JSONObject("""{"type":"cast","name":"TV","view":0}""")),
        )) {
            assertEquals(defaultIcon, EntityRowConfig.parse(withIcon(base, "missing"))!!.icon)
            assertNull(EntityRowConfig.parse(withIcon(base, "null"))!!.icon)
            assertNull(EntityRowConfig.parse(withIcon(base, "empty"))!!.icon)
            assertDrawsSame("row-$type-null-vs-empty", { m -> cardWithRow(withIcon(base, m)) }, listOf("null", "empty"))
            val withDefault = renderBitmap(cardWithRow(withIcon(base, "missing")))
            val withEmpty = renderBitmap(cardWithRow(withIcon(base, "empty")))
            assertFalse("row-$type: empty icon must not draw default $defaultIcon", withDefault.sameAs(withEmpty))
        }
    }

    @Test
    fun whitespaceOnlyIconStillFallsBackToWebEngine() {
        val spaceCards = listOf(
            "tile" to JSONObject("""{"type":"tile","entity":"light.desk","icon":" "}"""),
            "heading" to JSONObject("""{"type":"heading","heading":"Room","icon":" "}"""),
            "entity" to JSONObject("""{"type":"entity","entity":"sensor.room_temp","icon":" "}"""),
            "sensor" to JSONObject("""{"type":"sensor","entity":"sensor.room_temp","icon":" "}"""),
            "light" to JSONObject("""{"type":"light","entity":"light.desk","icon":" "}"""),
            "statistic" to JSONObject("""{"type":"statistic","entity":"sensor.room_temp","stat_type":"mean","icon":" "}"""),
            "entities" to JSONObject("""{"type":"entities","title":"Room","icon":" ","entities":["light.desk"]}"""),
            "entities" to JSONObject("""{"type":"entities","entities":[{"entity":"light.desk","icon":" "}]}"""),
            "entities" to JSONObject("""{"type":"entities","entities":[{"type":"weblink","name":"Help","url":"/config","icon":" "}]}"""),
            "entities" to JSONObject("""{"type":"entities","entities":[{"type":"cast","name":"TV","view":0,"icon":" "}]}"""),
        )
        for ((type, raw) in spaceCards) {
            val reasons = NativeOptions.cardReasons(type, raw)
            assertTrue("$type with icon:' ' must fall back: $reasons", reasons.isNotEmpty())
        }
    }
}
