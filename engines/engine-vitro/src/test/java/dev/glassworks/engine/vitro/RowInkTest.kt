/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.LogbookList
import dev.glassworks.engine.vitro.cards.LogbookNode
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.cards.WeatherRow
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A stack answers after its children have bound their data, and can take the answer back (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RowInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val now = 1_794_499_680_000L
    private val store = EntityStore().apply {
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        putLocal(EntityState("fan.desk", "off", emptyMap()))
        putLocal(EntityState("sensor.room", "21", mapOf("unit_of_measurement" to "°C")))
        putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 16, "humidity" to 64)))
        markSnapshot(emptySet())
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private var service: ((Boolean) -> Unit)? = null
    private val session = view.useTestSession(testSession(store,
        now = { now },
        haConfig = { JSONObject().put("version", "2026.12.0") },
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
        callServiceThen = { _, _, _, _, done -> service = done },
        subscribeWs = { msg, event, _ ->
            if (msg.optString("type") == "logbook/event_stream") {
                val events = JSONArray()
                for (i in 40 downTo 1) {
                    events.put(JSONObject().put("entity_id", "light.desk").put("state", "on").put("when", now / 1000.0 - i * 60))
                }
                event(JSONObject().put("events", events))
            }
            {}
        },
    ))
    private val ctx = testContext(activity, store, session = session)

    @After fun reset() { HaDisplay.reset() }

    private fun layout(root: View) {
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idle()
            root.measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
    }

    private fun stack(json: String, check: (View, (String) -> Unit) -> Unit) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[$json]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            activity.setContentView(root)
            layout(root)
            check(root) { css ->
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()


    @Test fun logbookRecolorsVisibleRowsWithoutMovingTheList() = stack(
        """{"type":"logbook","entities":["light.desk"],"title":"Activity"}""",
    ) { root, send ->
        val list = root.all<LogbookList>().single()
        // Drive the actual list. A parent measure can replace a pending setSelectionFromTop.
        list.scrollListBy(260)
        val first = list.firstVisiblePosition
        assertTrue("expected a scrolled list, got $first of ${list.count} at ${list.height}px", first > 0)
        val row = list.getChildAt(0)
        val top = row.top
        val dot = row.all<LogbookNode>().single()
        val text = row.all<TextView>().first { it.text.isNotEmpty() }
        val header = root.all<MdiIconView>().first { it.icon.contains("chevron") }
        fun colors() = listOf(dot.color, text.currentTextColor, header.tintColor)
        val before = colors()
        val css = "--primary-text-color: red; --state-light-active-color: lime;"
        send(css)
        assertEquals(listOf(Color.GREEN, Color.RED, Color.RED), colors())
        send(css)
        send("")
        assertEquals(before, colors())
        assertEquals(first, list.firstVisiblePosition)
        assertEquals(row, list.getChildAt(0))
        assertEquals(top, row.top)
    }

    @Test fun graphsUseSecondaryForStatusAndPrimaryForTheLink() = stack(
        """{"type":"history-graph","title":"Past","entities":["sensor.room"]},
           {"type":"statistics-graph","title":"Totals","entities":["sensor.room"]}""",
    ) { root, send ->
        val arrows = root.all<MdiIconView>().filter { it.icon.contains("chevron") }
        val info = root.all<TextView>().filter { it.text.toString() !in listOf("Past", "Totals") }
        assertEquals(2, arrows.size)
        assertTrue(info.size >= 2)
        fun colors() = arrows.map { it.tintColor } + info.map { it.currentTextColor }
        val before = colors()
        send("--primary-text-color: red; --secondary-text-color: cyan;")
        assertEquals(List(2) { Color.RED } + List(info.size) { Color.CYAN }, colors())
        send("")
        assertEquals(before, colors())
    }

    @Test fun weatherIconStillFollowsTheReadingAfterAnUpdate() = stack(
        """{"type":"entities","entities":["weather.home"]}""",
    ) { root, send ->
        val row = root.all<WeatherRow>().single()
        fun colors() = listOf(row.extra.currentTextColor, row.extraIcon.tintColor)
        val before = colors()
        send("--secondary-text-color: cyan;")
        assertEquals(listOf(Color.CYAN, Color.CYAN), colors())
        store.putLocal(EntityState("weather.home", "rainy", mapOf("temperature" to 14, "humidity" to 85)))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertEquals("85%", row.extra.text.toString())
        assertEquals(listOf(Color.CYAN, Color.CYAN), colors())
        send("")
        assertEquals(before, colors())
    }

    @Test fun areaButtonsKeepTheirTargetsAndStateColors() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"den","name":"Den"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.desk","ai":"den"},{"ei":"fan.desk","ai":"den"}]}"""))
        stack("""{"type":"area","display_type":"compact","area":"den","features":[{"type":"area-controls","controls":["light","fan"]}]}""") { root, send ->
            val group = root.all<ButtonGroup>().single()
            val icons = group.all<MdiIconView>()
            val before = icons.map { it.tintColor }
            send("--primary-text-color: red; --state-light-active-color: lime;")
            assertEquals(listOf(Color.GREEN, Color.RED), icons.map { it.tintColor })
            send("")
            assertEquals(icons, group.all<MdiIconView>())
            assertEquals(before, icons.map { it.tintColor })
        }
    }

    @Test fun badgePaintsAndTheVisibleServiceResultFollowTheirOwnVariables() = stack(
        """{"type":"picture-elements","image":"/local/blank.png","elements":[
          {"type":"state-badge","entity":"sensor.room","style":{"left":"25%","top":"50%"}},
          {"type":"service-button","title":"Read","action":"scene.turn_on","style":{"left":"70%","top":"50%"}}
        ]}""",
    ) { root, send ->
        val badge = root.all<PictureStateBadge>().single()
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        root.all<HaButton>().single().performClick()
        checkNotNull(service).invoke(true)
        shadowOf(Looper.getMainLooper()).idle()
        val icon = root.all<MdiIconView>().single { it.icon == "mdi:check-bold" }
        fun colors(): List<Int> {
            bitmap.eraseColor(Color.TRANSPARENT)
            badge.draw(Canvas(bitmap))
            return badge.textPaints.drop(1).map { it.color } + listOf(bitmap.getPixel(badge.width / 2, 1), icon.tintColor)
        }
        val before = colors()
        send("--label-badge-text-color: red; --ha-label-badge-label-color: lime; --label-badge-red: blue; --white-color: cyan;")
        assertEquals(listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN), colors())
        send("")
        assertEquals(before, colors())
        assertEquals(View.VISIBLE, icon.visibility)
    }
}
