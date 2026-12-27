/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AreaControlsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val ctx = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, callService = { domain, service, data, _ ->
            calls += "$domain.$service:" + data!!.getJSONArray("entity_id").join(",").replace("\"", "")
        }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { cardLayout = "grid" }

    @After
    fun close() {
        HaText.reset()
        HaDisplay.reset()
    }

    private fun config(options: String, features: String = """{"type":"area-controls"}""") =
        LovelaceParser.parseCard(JSONObject("""{"type":"area","area":"den",$options,"features":[$features]}"""))

    private fun show(controls: String? = null, inline: Boolean = false, rows: Int = 1): AreaCardView {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"den","name":"Den"}]"""))
        val entities = JSONArray()
        for ((id, state) in mapOf("switch.outlet" to "off", "fan.desk" to "off", "light.desk" to "on",
            "light.wall" to "off", "light.skip" to "on", "light.hidden" to "on", "cover.blind" to "open",
            "cover.shutter" to "closing", "cover.curtain" to "closed")) {
            entities.put(JSONObject().put("ei", id).put("ai", "den").put("hb", id == "light.hidden"))
            store.putLocal(EntityState(id, state, mapOf("device_class" to id.substringAfter('.'))))
        }
        HaDisplay.applyRegistry(JSONObject().put("entities", entities))
        store.putLocal(EntityState("button.remote", "unknown", emptyMap()))
        store.markSnapshot(emptySet())
        val feature = JSONObject().put("type", "area-controls")
        if (controls != null) feature.put("controls", JSONArray(controls))
        val c = config(""""display_type":"compact","features_position":"${if (inline) "inline" else "bottom"}","exclude_entities":["light.skip"]""", List(rows) { feature }.joinToString(","))
        return AreaCardView(ctx, c).also {
            activity.setContentView(it)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun buttons(v: View): List<View> = when (v) {
        is ButtonGroup -> List(v.childCount) { v.getChildAt(it) }
        is ViewGroup -> (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun areaAndExplicitActionsUseHaLabelsAndStayNamedBeforeTranslationsArrive() {
        val controls = """["light","cover-blind","button.remote"]"""
        val labels = mapOf("ui.card_features.area_controls.light.off" to "Licht ausschalten",
            "ui.card_features.area_controls.cover-blind.off" to "Jalousien schließen",
            "ui.card.common.turn_off" to "Ausschalten")
        // Mask the test-only English resources to simulate the first start with no cached strings.
        HaText.install("en", labels.mapValues { "" })
        assertEquals(listOf("Toggle light", "Close cover", "Toggle Remote"),
            buttons(show(controls)).map { it.contentDescription })
        HaText.install("de", labels)
        assertEquals(labels.values.toList(), buttons(show(controls)).map { it.contentDescription })
    }

    @Test
    fun defaultsTakeTheFirstFourAvailableGroupsInFrontendOrder() {
        val buttons = buttons(show())
        assertEquals(listOf("Turn off area lights", "Turn on area fans", "Close area shutters", "Close area blinds"),
            buttons.map { it.contentDescription })
        buttons.forEach { it.performClick() }
        assertEquals(listOf("light.turn_off:light.desk,light.wall", "fan.turn_on:fan.desk",
            "cover.stop_cover:cover.shutter", "cover.close_cover:cover.blind"), calls)
    }

    @Test
    fun configuredOrderHasNoCapAndFollowsExplicitEntitiesOutsideTheArea() {
        val card = show("""["switch",{"entity_id":"button.remote"},"cover-curtain","fan","light","light.skip","light.missing"]""")
        val controls = buttons(card)
        assertEquals(5, controls.size)
        controls.forEach { it.performClick() }
        assertEquals(listOf("switch.turn_on:switch.outlet", "button.press:button.remote", "cover.open_cover:cover.curtain",
            "fan.turn_on:fan.desk", "light.turn_off:light.desk,light.wall"), calls)
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        store.putLocal(EntityState("light.missing", "on", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(6, buttons(card).size)
        buttons(card)[4].performClick()
        assertEquals("light.turn_on:light.desk,light.wall", calls.last())
    }

    @Test
    fun groupStateFollowsCoverMotionThenOpenThenClosed() {
        val card = show("""["cover-blind"]""")
        for ((state, action) in mapOf("opening" to "stop_cover", "closing" to "stop_cover", "open" to "close_cover",
            "closed" to "open_cover", "unknown" to "open_cover", "unavailable" to "open_cover")) {
            store.putLocal(EntityState("cover.blind", state, mapOf("device_class" to "blind")))
            shadowOf(Looper.getMainLooper()).idle()
            buttons(card).single().performClick()
            assertEquals("cover.$action:cover.blind", calls.last())
        }
    }

    @Test
    fun anEmptyFeatureRegainsItsButtonHeightWhenItsEntityAppears() {
        val card = show("""["switch.remote"]""")
        assertTrue(buttons(card).isEmpty())
        store.putLocal(EntityState("switch.remote", "on", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        val button = buttons(card).single()
        assertEquals(ctx.px(42f), (button.parent as View).layoutParams.height)
        assertEquals("Turn off", button.contentDescription)
        button.performClick()
        assertEquals(listOf("switch.turn_off:switch.remote"), calls)
    }

    @Test
    fun inlineUsesTheFirstSlotAndPairsRemainingFeaturesBelow() {
        val inline = """"features_position":"inline""""
        val compact = """"display_type":"compact""""
        val three = List(3) { """{"type":"area-controls"}""" }.joinToString()
        assertEquals(HaGridSize(6, 2), HaGridSize.of(config(compact)))
        assertEquals(HaGridSize(12, 1), HaGridSize.of(config("$compact,$inline")))
        assertEquals(HaGridSize(12, 4), HaGridSize.of(config(inline)))
        assertEquals(HaGridSize(12, 5), HaGridSize.of(config(inline, three)))
        assertEquals(HaGridSize(6, 3), HaGridSize.of(config("""$compact,$inline,"vertical":true""")))
        assertEquals(HaGridSize(3, 3), HaGridSize.minimums(config("""$compact,$inline,"vertical":true""")))
        assertEquals(2.0, HaCardSize.of(config("$compact,$inline", three)), 0.0)
        assertTrue(AreaCardConfig.readsAreaEntities(config(compact).raw))
    }

    @Test
    fun focusStaysOnTheSameControlWhenANeighborAppearsAndDisappears() {
        val card = show("""["switch","light.remote","switch","cover-blind"]""")
        assertTrue(buttons(card)[1].requestFocusFromTouch())
        val remote = EntityState("light.remote", "on", emptyMap())
        store.putLocal(remote)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, buttons(card).size)
        assertTrue("switch after insertion", buttons(card)[2].isFocused)
        assertTrue(store.revertLocal(remote.entityId, remote))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, buttons(card).size)
        assertTrue("switch after removal", buttons(card)[1].isFocused)
        buttons(card)[1].performClick()
        assertEquals(listOf("switch.turn_on:switch.outlet"), calls)
    }

    private fun checkActiveControl(id: String, state: String) {
        store.putLocal(EntityState(id, state, emptyMap()))
        val control = buttons(show("""[{"entity_id":"$id"}]""")).single()
        assertEquals("Turn off", control.contentDescription)
        control.performClick()
        assertEquals(listOf("${id.substringBefore('.')}.turn_off:$id"), calls)
    }

    @Test
    fun explicitPlayingPlayerTurnsOff() = checkActiveControl("media_player.tv", "playing")

    @Test
    fun explicitHeatingClimateTurnsOff() = checkActiveControl("climate.den", "heat")

    @Test
    fun aGroupWhoseStateChangedSinceItWasDrawnSendsNothing() {
        // #3488: an open cover offers Close. Moving by the time of the tap, it makes that Stop, which isn't drawn yet.
        val card = show("""["cover-blind"]""")
        val button = buttons(card).single()
        store.putLocal(EntityState("cover.blind", "opening", mapOf("device_class" to "blind")))
        button.performClick()
        assertEquals("the drawn command isn't the group's any more", emptyList<String>(), calls)
        shadowOf(Looper.getMainLooper()).idle()
        buttons(card).single().performClick()
        assertEquals(listOf("cover.stop_cover:cover.blind"), calls)
        // Its state is what counts, not its entities' other news.
        store.putLocal(EntityState("cover.blind", "opening", mapOf("device_class" to "blind", "current_position" to 40)))
        buttons(card).single().performClick()
        assertEquals(2, calls.size)
    }

    @Test
    fun aGroupWaitsForHomeAssistantsAnswerBeforeItSends() {
        val card = show("""["light",{"entity_id":"button.remote"}]""")
        val (group, single) = buttons(card)
        // The view changed: the states are the ones known before, HA's answer is on its way.
        val owner = Any()
        store.resetSnapshot(owner)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("looks as it does in HA", group.isEnabled && group.isClickable)
        group.performClick()
        assertEquals(emptyList<String>(), calls)
        // A single entity's own button can't miss any.
        single.performClick()
        assertEquals(listOf("button.press:button.remote"), calls)
        // Part of the answer (the entities of another view) isn't all of them.
        store.markSnapshot(setOf("light.desk"), owner)
        group.performClick()
        assertEquals(1, calls.size)

        // The answer has a light the store didn't. The same button sends at once, before the card renders again.
        val answer = JSONObject()
        for (id in listOf("light.desk", "light.wall", "light.late")) answer.put(id, JSONObject().put("s", "on"))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.desk","ai":"den"},{"ei":"light.late","ai":"den"},
            {"ei":"light.disabled","ai":"den"},{"ei":"light.wall","ai":"den"}]}"""))
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        store.applyCompressedEvent(JSONObject().put("a", answer), snapshotScope = emptySet())
        store.markSnapshot(emptySet(), owner)
        group.performClick()
        // light.disabled is in the registry and has no state: HA leaves it out too.
        assertEquals("light.turn_off:light.desk,light.late,light.wall", calls.last())
        assertTrue("same button", buttons(card).first() === group)

        // The connection came back: its new subscription has to answer too.
        val again = Any()
        store.resetSnapshot(again)
        group.performClick()
        assertEquals(2, calls.size)
        store.markSnapshot(emptySet(), again)
        group.performClick()
        assertEquals(3, calls.size)
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun inlineTrackIsHalfOfTheContainerInsideCardModPadding() {
        fun slot(padding: Int): Pair<View, View> {
            val card = show(inline = true)
            card.setPadding(padding, 0, padding, 0)
            card.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, 600, 60)
            val slot = buttons(card).first().parent.parent as View
            return slot to slot.parent as View
        }
        val (plain, whole) = slot(0)
        val (inset, container) = slot(24)
        // 50% of the container ha-card's padding leaves, less the same 15 px: 24 px less than half of the whole card.
        assertEquals(plain.width - 24, inset.width)
        assertEquals("ends with the container", whole.width - plain.right, container.width - inset.right)
    }

    @Test
    fun areaMembershipIncludesTheDevicesAreaAndExcludesConfigEntities() {
        val card = show("""["switch","light"]""")
        HaDisplay.applyDevices(JSONArray("""[{"id":"lamp","area_id":"den"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"switch.outlet","ai":"den","ec":0},{"ei":"light.desk","di":"lamp"}]}"""))
        store.putLocal(EntityState("light.desk", "on", emptyMap()))
        shadowOf(Looper.getMainLooper()).idle()
        buttons(card).single().performClick()
        assertEquals(listOf("light.turn_off:light.desk"), calls)
    }

    private fun inlineCard(width: Int): AreaCardView = show(inline = true).apply {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(ctx.px(60f), View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowInlineNameFitsUpToTheFeatureTrack() {
        val card = inlineCard(ctx.px(150f))
        val slot = buttons(card).first().parent.parent as View
        val info = (slot.parent as ViewGroup).getChildAt(1) as ViewGroup
        val name = info.getChildAt(0) as TextView
        // GeckoView gives the 37.125 px run 37.5 px between the content insets.
        assertEquals(38, info.width)
        assertEquals("Den", name.text.toString())
        assertEquals(0, name.layout.getEllipsisCount(0))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun stackedInlineControlsStayOnTheirTrackWhenInfoCollapses() {
        ctx.cardLayout = null
        ctx.viewType = "sections"
        // Two 71 CSS px cards in a 150 px stack. ha-tile-container lets the icon overflow.
        // The 213 device pixels left after the gap divide into 106 and 107.
        for ((width, start) in listOf(106 to 77, 107 to 78)) {
            val card = inlineCard(width)
            val slot = buttons(card).first().parent.parent as View
            assertEquals(start, slot.left)
            assertEquals(0, (slot.parent as ViewGroup).getChildAt(1).width)
        }
    }

    @Test
    fun fourInlineButtonsShrinkToTheIconWidthThenSpill() {
        val card = inlineCard(ctx.px(246f))
        assertEquals(List(4) { ctx.px(20f) }, buttons(card).map { it.width })
        assertTrue(card.contentSpills)
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun nestedDividersUseTheSameSectionGapAsTheInlineSlot() {
        ctx.cardLayout = null
        for ((type, inset) in listOf("sections" to 16, "masonry" to 12)) {
            ctx.viewType = type
            val card = show("""["light"]""", inline = true, rows = 3)
            card.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, 500, 120)
            val lowerRow = buttons(card)[1].parent.parent.parent as ViewGroup
            val gutter = lowerRow.getChildAt(1) as ViewGroup
            assertEquals(type, inset, gutter.getChildAt(0).left)
            assertEquals(type, inset * 2, gutter.width)
        }
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun nestedInlineGroupInheritsTheSectionGapAndCanSpillIntoTheStackGap() {
        ctx.cardLayout = null
        ctx.viewType = "sections"
        val card = show(inline = true)
        (card.parent as ViewGroup).removeView(card)
        val stack = HorizontalStackRow(activity, ctx.px(8f))
        stack.addView(card)
        stack.addView(View(activity))
        fun resize(width: Int) {
            stack.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(width.toFloat()), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ctx.px(60f), View.MeasureSpec.EXACTLY))
            stack.layout(0, 0, stack.measuredWidth, stack.measuredHeight)
        }
        resize(500)
        assertTrue("clipped by stack", !stack.clipChildren)
        val group = buttons(card).first().parent as ButtonGroup
        val slot = group.parent as View
        assertEquals(108, slot.width)
        resize(1200)
        assertTrue(stack.clipChildren && !card.contentSpills)
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun inlineSlotExtendsAcrossTheBorderAndButtonsStopAt48() {
        val width = ctx.px(600f)
        val card = inlineCard(width)
        val group = buttons(card).first().parent as ButtonGroup
        val slot = group.parent as View
        val container = slot.parent.parent as View
        val margin = (container.layoutParams as ViewGroup.MarginLayoutParams).rightMargin
        assertTrue(margin < 0)
        assertEquals(285, slot.width)
        assertEquals(List(4) { ctx.px(48f) }, buttons(card).map { it.width })
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun pictureHeightInAStackUsesInnerWidthAndBothTileMargins() {
        HaDisplay.reset() // with another test's areas in, this one's isn't found
        ctx.cardLayout = null
        val card = AreaCardView(ctx, config(""""display_type":"picture","features_position":"inline""""))
        card.measure(View.MeasureSpec.makeMeasureSpec(369, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        // HA's 246 CSS px track at 1.5×: 367 inner px at 16:9 + 84 row + 2 border - 3 margin.
        assertEquals(289, card.measuredHeight)
    }
}
