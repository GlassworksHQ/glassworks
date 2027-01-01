/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.MoreInfoMembers
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The members section of HA's More Info dialog (#1894, `more-info-content.ts`, frontend 20261125.5): a group's or a
 * scene's members as tiles under the dialog's control, drawn by the sheet instead of handing the dialog to HA.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoMembersTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val frontend = ArrayList<String>()
    private val services = ArrayList<String>()

    @After fun tearDown() = HaDisplay.reset()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, attrs.toMap()))

    private fun registry(json: String) = HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(json)))

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { domain, service, data, _ -> services += "$domain.$service ${data?.optString("entity_id")}" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callWs = { _, _ -> }, subscribeWs = { _, _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(id: String): MoreInfoSheet {
        val sheet = MoreInfoSheet(ctx()) {}.apply { inFrontend = { e, view, reason -> frontend += "$e $view $reason" } }
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    /** The member tiles the sheet shows: each one's entity and features. */
    private fun tiles(sheet: MoreInfoSheet) = all(sheet).filterIsInstance<TileCardView>().filter { it.isShown }
        .map { t -> t.config.raw.getString("entity") to (0 until t.config.raw.getJSONArray("features").length()).map { t.config.raw.getJSONArray("features").getJSONObject(it).getString("type") } }

    private fun light(id: String, vararg modes: String) =
        put(id, "on", "friendly_name" to id, "supported_color_modes" to modes.toList(), "brightness" to 128)

    @Test
    fun theMembersAreTheRegistrysThenTheStatesGroupEntitiesThenItsEntityIdWithoutTheHiddenOnes() {
        registry("""[{"ei": "light.b", "hb": true}]""")
        fun ids(vararg attrs: Pair<String, Any?>) = MoreInfoMembers.memberIds("light.group", EntityState("light.group", "on", attrs.toMap()))
        assertEquals(listOf("light.a", "light.c"), ids("entity_id" to listOf("light.a", "light.b", "light.c")))
        assertEquals(listOf("light.x"), ids("group_entities" to listOf("light.x"), "entity_id" to listOf("light.a")))
        assertEquals(listOf("light.a"), ids("entity_id" to JSONArray().put("light.a")))
        assertNull(ids())
        assertNull(ids("entity_id" to "light.a"))
        // A legacy group lists its members in its own dialog.
        assertNull(MoreInfoMembers.memberIds("group.all", EntityState("group.all", "on", mapOf("entity_id" to listOf("light.a")))))
    }

    @Test
    fun aMemberTakesHasFeatureForTheLightsMainControl() {
        put("cover.blind", "open", "supported_features" to 15)
        put("cover.garage", "open", "supported_features" to 3)
        put("light.rgb", "on", "supported_color_modes" to listOf("hs", "color_temp"))
        put("light.white", "on", "supported_color_modes" to listOf("brightness"))
        put("light.onoff", "on", "supported_color_modes" to listOf("onoff"))
        put("switch.plug", "on")
        fun f(id: String, control: String = MoreInfoMembers.BRIGHTNESS) = MoreInfoMembers.feature(store[id], control)
        assertEquals("cover-position", f("cover.blind"))
        assertNull(f("cover.garage"))
        assertEquals("light-brightness", f("light.rgb"))
        assertEquals("light-color", f("light.rgb", MoreInfoMembers.COLOR))
        assertEquals("light-color-temp", f("light.rgb", MoreInfoMembers.COLOR_TEMP))
        // A light without that control keeps its brightness, and one without brightness gets nothing.
        assertEquals("light-brightness", f("light.white", MoreInfoMembers.COLOR_TEMP))
        assertNull(f("light.onoff"))
        assertNull(f("switch.plug"))
    }

    @Test
    fun theTilesNameTheDeviceAndTheAreaOnlyWhereTheMembersDiffer() {
        HaDisplay.applyDevices(JSONArray("""[{"id": "d-1", "name": "Desk", "area_id": "office"}, {"id": "d-2", "name": "Shelf", "area_id": "hall"}]"""))
        registry("""[{"ei": "light.a", "di": "d-1", "en": "Lamp"}, {"ei": "light.b", "di": "d-2", "en": "Lamp"}, {"ei": "light.c", "di": "d-1", "en": "Strip"}, {"ei": "light.d", "di": "d-1", "en": "Lamp"}]""")
        light("light.a", "brightness")
        light("light.b", "brightness")
        light("light.c", "brightness")
        light("light.d", "brightness")
        fun of(vararg ids: String) = MoreInfoMembers.tiles(ids.toList(), MoreInfoMembers.BRIGHTNESS, store).first()
        // Two devices, one name: the device alone, and the area beside the state.
        val twoDevices = of("light.a", "light.b")
        assertEquals("""[{"type":"device"}]""", twoDevices.getJSONArray("name").toString())
        assertEquals("""["state","area_name"]""", twoDevices.getJSONArray("state_content").toString())
        // One device: the entity's own name (the device's would say nothing), one area: the state alone.
        val oneDevice = of("light.a", "light.c")
        assertEquals("""[{"type":"entity"}]""", oneDevice.getJSONArray("name").toString())
        assertEquals("""["state"]""", oneDevice.getJSONArray("state_content").toString())
        assertEquals("inline", oneDevice.getString("features_position"))
        assertEquals(12, oneDevice.getJSONObject("grid_options").getInt("columns"))
        // One device, one name: the entity's name still, so the tile has a label.
        assertEquals("""[{"type":"entity"}]""", of("light.a", "light.d").getJSONArray("name").toString())
        // Names and devices both differ: both.
        assertEquals("""[{"type":"device"},{"type":"entity"}]""", of("light.b", "light.c").getJSONArray("name").toString())
    }

    @Test
    fun aScenesDialogDrawsItsMembersAsTilesAndStaysInTheSheet() {
        put("scene.movie", "2026-11-12T10:00:00+00:00", "friendly_name" to "Movie", "entity_id" to listOf("light.a", "switch.b", "light.gone", "cover.c"))
        light("light.a", "brightness")
        put("switch.b", "off", "friendly_name" to "Plug")
        put("cover.c", "open", "friendly_name" to "Blind", "supported_features" to 15)
        val sheet = open("scene.movie")
        assertEquals(emptyList<String>(), frontend)
        // A member with no state has no tile.
        assertEquals(listOf("light.a" to listOf("light-brightness"), "switch.b" to emptyList(), "cover.c" to listOf("cover-position")), tiles(sheet))
        // A member that comes later joins them when the scene changes.
        put("light.gone", "off", "friendly_name" to "Back", "supported_color_modes" to listOf("brightness"))
        put("scene.movie", "2026-11-12T10:05:00+00:00", "friendly_name" to "Movie", "entity_id" to listOf("light.a", "switch.b", "light.gone", "cover.c"))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a", "switch.b", "light.gone", "cover.c"), tiles(sheet).map { it.first })
    }

    @Test
    fun aScenesControlIsItsStateCardSceneRow() {
        // HA has no more-info-scene: ha-more-info-info draws state-card-scene (state-info, then a plain Activate).
        put("scene.movie", "2026-11-12T10:00:00+00:00", "friendly_name" to "Movie", "entity_id" to listOf("light.a"))
        val sheet = open("scene.movie")
        assertEquals(listOf("scene"), all(sheet).filterIsInstance<MoreInfoStateCard>().map { it.shownType })
        (all(sheet).filterIsInstance<TextView>().single { it.text == "Activate" }.parent as View).performClick()
        assertEquals(listOf("scene.turn_on scene.movie"), services)
    }

    @Test
    fun aLateGroupStateShowsTheMemberTiles() {
        light("light.a", "brightness")
        val sheet = open("light.group")
        assertTrue(tiles(sheet).isEmpty())
        put("light.group", "on", "entity_id" to listOf("light.a"), "supported_color_modes" to listOf("brightness"))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a" to listOf("light-brightness")), tiles(sheet))
        sheet.dismiss()
    }

    /** hui-section's grid: every member 56 px tall and 8 px from the next, each edge rounded where it falls and not one by one. */
    private fun membersStandWhereHasGridPutsThem(dp: Float) {
        val n = 12
        activity.resources.displayMetrics.density = dp
        put("scene.movie", "2026-11-12T10:00:00+00:00", "friendly_name" to "Movie", "entity_id" to (1..n).map { "light.m$it" })
        for (i in 1..n) light("light.m$i", "brightness")
        val cards = all(open("scene.movie")).filterIsInstance<TileCardView>().filter { it.isShown }
        assertEquals(n, cards.size)
        fun edge(css: Int) = Math.round(css * dp)
        assertEquals((0 until n).map { edge(it * 64) to edge(it * 64 + 56) }, cards.map { it.top to it.bottom })
        // The section ends where its last member does: what's under it doesn't move either.
        assertEquals(edge(n * 64 - 8), (cards.last().parent as View).height)
    }

    @Test @Config(qualifiers = "w900dp-h1600dp-mdpi")
    fun theMembersStandWhereHasGridPutsThemAt1x() = membersStandWhereHasGridPutsThem(1f)

    @Test @Config(qualifiers = "w900dp-h1600dp-213dpi")
    fun theMembersStandWhereHasGridPutsThemAt213Dpi() = membersStandWhereHasGridPutsThem(213f / 160f)

    @Test @Config(qualifiers = "w900dp-h1600dp-213dpi")
    fun theMembersStandWhereHasGridPutsThemAtFourThirds() = membersStandWhereHasGridPutsThem(4f / 3f)

    @Test @Config(qualifiers = "w900dp-h1600dp-hdpi")
    fun theMembersStandWhereHasGridPutsThemAt1Point5x() = membersStandWhereHasGridPutsThem(1.5f)

    @Test @Config(qualifiers = "w900dp-h1600dp-xhdpi")
    fun theMembersStandWhereHasGridPutsThemAt2x() = membersStandWhereHasGridPutsThem(2f)

    @Test @Config(qualifiers = "w900dp-h1600dp-420dpi")
    fun theMembersStandWhereHasGridPutsThemAt2Point625x() = membersStandWhereHasGridPutsThem(2.625f)

    @Test
    fun aLightGroupsMembersFollowItsMainControl() {
        put("light.group", "on", "friendly_name" to "Group", "supported_color_modes" to listOf("hs", "color_temp"), "brightness" to 200,
            "entity_id" to listOf("light.a", "light.b"))
        light("light.a", "hs", "color_temp")
        light("light.b", "brightness")
        val sheet = open("light.group")
        assertEquals(emptyList<String>(), frontend)
        assertEquals(listOf("light.a" to listOf("light-brightness"), "light.b" to listOf("light-brightness")), tiles(sheet))
        // The dock's temperature button: the members that take a temperature show its slider, the rest their brightness.
        val buttons = all(sheet).filterIsInstance<LightModeButton>()
        buttons[2].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a" to listOf("light-color-temp"), "light.b" to listOf("light-brightness")), tiles(sheet))
        buttons[0].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a" to listOf("light-brightness"), "light.b" to listOf("light-brightness")), tiles(sheet))
    }

    @Test
    fun anEntityWithoutMembersHasNoSection() {
        light("light.desk", "brightness")
        assertTrue(tiles(open("light.desk")).isEmpty())
        put("light.empty", "on", "friendly_name" to "Empty", "supported_color_modes" to listOf("brightness"), "entity_id" to emptyList<String>())
        assertTrue(tiles(open("light.empty")).isEmpty())
    }

    @Test
    fun theSectionFollowsItsMembersAtOnceAndLetsGoWhenClosed() {
        // Codacy on #1901: each tile follows its member, and the section its listed members, with no change of the
        // group's and no 30 s tick.
        put("scene.movie", "2026-11-12T10:00:00+00:00", "friendly_name" to "Movie", "entity_id" to listOf("light.a", "light.late"))
        light("light.a", "brightness")
        val sheet = open("scene.movie")
        fun tileTexts(id: String) = all(all(sheet).filterIsInstance<TileCardView>().single { it.config.raw.getString("entity") == id })
            .filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
        assertTrue(tileTexts("light.a").toString(), "On" in tileTexts("light.a"))
        put("light.a", "off", "friendly_name" to "light.a", "supported_color_modes" to listOf("brightness"))
        ShadowLooper.idleMainLooper()
        assertTrue(tileTexts("light.a").toString(), "Off" in tileTexts("light.a"))
        // A member whose state arrives gets its tile then.
        light("light.late", "brightness")
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("light.a", "light.late"), tiles(sheet).map { it.first })
        // Closed (out of the window), nothing follows the members any more.
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertEquals(0, store.listenerCount("light.a") + store.listenerCount("light.late"))
    }

    @Test
    fun colorModeKeepsTheMemberScrubberAndBrightnessFallbackNative() {
        put("light.group", "on", "friendly_name" to "Group", "supported_color_modes" to listOf("hs", "color_temp"), "brightness" to 200,
            "entity_id" to listOf("light.a", "light.b"))
        light("light.a", "hs", "color_temp")
        light("light.b", "brightness")
        val sheet = open("light.group")
        val buttons = all(sheet).filterIsInstance<LightModeButton>()
        buttons[2].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), frontend)
        buttons[1].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), frontend)
        assertEquals(listOf("light.a" to listOf("light-color"), "light.b" to listOf("light-brightness")), tiles(sheet))
        val hue = all(sheet).single { it.isShown && it.contentDescription == "Hue" }
        assertTrue(hue.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals(listOf("light.turn_on light.a"), services)
    }

    @Test
    fun noColorMemberNoHandOff() {
        put("light.group", "on", "friendly_name" to "Group", "supported_color_modes" to listOf("hs"), "brightness" to 200,
            "entity_id" to listOf("light.b"))
        light("light.b", "brightness")
        val sheet = open("light.group")
        all(sheet).filterIsInstance<LightModeButton>()[1].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), frontend)
        assertEquals(listOf("light.b" to listOf("light-brightness")), tiles(sheet))
    }

    @Test
    fun memberTilesUseGridCardLayoutSoInlineSlidersMatchHuiSection() {
        put("scene.movie", "2026-11-12T10:00:00+00:00", "friendly_name" to "Movie", "entity_id" to listOf("light.a"))
        light("light.a", "brightness")
        val sheet = open("scene.movie")
        val tile = all(sheet).filterIsInstance<TileCardView>().single()
        assertEquals("grid", tile.cardContext.cardLayout)
    }

    @Test fun before202611ALightHasNoControlWhileTheGroupIsInColorMode() {
        val hue = EntityState("light.a", "on", mapOf("supported_color_modes" to listOf("hs"), "brightness" to 128))
        assertEquals("light-color", MoreInfoMembers.feature(hue, MoreInfoMembers.COLOR))
        assertNull(MoreInfoMembers.feature(hue, MoreInfoMembers.COLOR, memberColor = false))
        assertEquals("light-brightness", MoreInfoMembers.feature(hue, MoreInfoMembers.BRIGHTNESS, memberColor = false))
    }

}
