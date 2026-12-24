/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MoreInfoRoute
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #1907: a vacuum that cleans by area (`CLEAN_AREA`) gets Vitro's own More Info, with HA's "Cleaning · By area" row
 * opening its clean-areas view (`ha-more-info-view-vacuum-clean-areas`, frontend 20261125.5): the areas mapped to the
 * vacuum's segments (its registry entry's `options.vacuum.area_mapping`), grouped by floor in the floor registry's order,
 * picked in order (a badge with each one's place), and "Start cleaning" calling `vacuum.clean_area` with them in that
 * order. Mapping segments to areas edits configuration: HA's frontend does it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoVacuumCleanAreasTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject?>>()
    /** Each hand-off to HA's dialog: the view it opens on. */
    private val handedOff = ArrayList<String>()
    private val store = EntityStore()

    /** What `config/entity_registry/get` answers for the vacuum: its segments' area mapping ([mapping]'s areas). */
    private var mapping: List<String> = listOf("kitchen", "hall", "office")
    private var admin = false

    /** How `config/entity_registry/get` answers: at once (null), never yet ([held] keeps the answer), or refused. */
    private var entryAnswer: String? = null
    private var held: ((Boolean, Any?, JSONObject?) -> Unit)? = null

    /** How Home Assistant answers `vacuum.clean_area`: it takes it. */
    private var service: ((ServiceCallOutcome, JSONObject?) -> Unit) -> Unit = { it(ServiceCallOutcome.ACCEPTED, null) }

    @After fun forget() = HaDisplay.reset()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun sheet(features: Int = CLEAN_AREA or START or STATE or FAN_SPEED): MoreInfoSheet {
        HaDisplay.applyAreas(JSONArray(
            """[{"area_id": "office", "name": "Office", "floor_id": "first"},
               {"area_id": "kitchen", "name": "Kitchen", "icon": "mdi:stove", "floor_id": "ground"},
               {"area_id": "garage", "name": "Garage", "floor_id": "ground"},
               {"area_id": "hall", "name": "Hall", "floor_id": "ground"},
               {"area_id": "shed", "name": "Shed"}]""",
        ))
        // `hass.floors`, which the panel follows once an area is on a floor.
        HaDisplay.applyFloors(JSONArray(FLOORS))
        store.putLocal(EntityState(ID, "docked", mapOf(
            "supported_features" to features, "friendly_name" to "Robot",
            "fan_speed" to "standard", "fan_speed_list" to listOf("quiet", "standard"),
        )))
        val session = VitroSession(
            haBase = FakeHaServer.BASE, store = store,
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s" to data },
            callServiceWithError = { d, s, data, _, done -> calls += "$d.$s" to data; service(done) },
            callWs = { msg, done -> answer(msg, done) },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("id", "u1").put("is_admin", admin) },
        )
        val ctx = VitroCardContext(session, CardScope(context = activity, theme = ThemeResolver.resolve(ThemeCatalog(), true), build = ViewBuildTag(emptyList())))
        return MoreInfoSheet(ctx) {}.also {
            it.inFrontend = { _, view, _ -> handedOff += view }
            it.show(ID)
            idle()
        }
    }

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.optString("type")) {
            "config/entity_registry/get" -> when (entryAnswer) {
                "held" -> { held = done }
                "refused" -> done(false, null, JSONObject().put("code", "not_found").put("message", "Entity not found"))
                else -> {
                    val areaMapping = JSONObject()
                    mapping.forEach { areaMapping.put(it, JSONArray().put("seg-$it")) }
                    val options = JSONObject().put("vacuum", JSONObject().put("area_mapping", areaMapping))
                    done(true, JSONObject().put("entity_id", ID).put("options", options), null)
                }
            }
            else -> done(false, null, null)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(v: View): Boolean = v.visibility == View.VISIBLE && (v.parent as? View)?.let(::shown) ?: true
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { shown(it) && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun MoreInfoSheet.named(label: String) = all(this).single { shown(it) && it.contentDescription?.toString() == label }
    // The deepest clickable view holding the words (the sheet and its panel, which hold everything, take taps too).
    private fun MoreInfoSheet.byArea() = all(this).last { shown(it) && it.isClickable && all(it).any { t -> t is TextView && t.text == "By area" } }
    private fun MoreInfoSheet.areaCard(name: String) = named(name)

    private fun MoreInfoSheet.openAreas(): MoreInfoSheet {
        byArea().performClick()
        idle()
        return this
    }

    @Test
    fun aVacuumThatCleansByAreaOpensVitrosOwnMoreInfo() {
        val s = EntityState(ID, "docked", mapOf("supported_features" to (CLEAN_AREA or START or STATE)))
        assertNull(MoreInfoRoute.handOff(ID, s))
        // The maintainer's vacuum (#1907).
        assertNull(MoreInfoRoute.handOff(ID, EntityState(ID, "docked", mapOf("supported_features" to 31676))))
    }

    @Test
    fun theMainViewHasACleaningByAreaRowBesideTheFanSpeed() {
        val s = sheet()
        assertTrue(s.texts().containsAll(listOf("Cleaning", "By area")))
        // Without CLEAN_AREA, no row.
        assertFalse("By area" in sheet(START or STATE or FAN_SPEED).texts())
    }

    private fun MoreInfoSheet.sizeTo(width: Int, height: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    private fun MoreInfoSheet.bounds(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theMainSheetStillFillsTheSpaceBelowTheHandle() {
        val sheet = sheet()
        sheet.sizeTo(720, 1280)
        assertEquals(48, sheet.surface.top)
        assertEquals(sheet.height, sheet.bounds(all(sheet).filterIsInstance<ScrollView>().single()).bottom)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun startCleaningFollowsTheAreasUntilTheListHasToScroll() {
        val sheet = sheet().openAreas()
        val areas = all(sheet).filterIsInstance<VacuumCleanAreasView>().single()
        sheet.sizeTo(720, 1280)
        assertEquals("the divider follows the list", sheet.bounds(areas).bottom, sheet.bounds(areas.footer).top)
        assertTrue("space stays below the action", sheet.bounds(areas.footer).bottom < sheet.height)
        sheet.sizeTo(720, 360)
        val footer = sheet.bounds(areas.footer)
        assertEquals("divider, padding and button fit", 1 + 2 * 16 + 40, footer.height())
        assertEquals("the action stays in reach", sheet.height, footer.bottom)
        val scroll = all(sheet).filterIsInstance<ScrollView>().single()
        assertTrue(scroll.canScrollVertically(1))
        scroll.scrollTo(0, areas.height)
        assertEquals("the end of the list is reachable", footer.top, sheet.bounds(areas).bottom)
        assertEquals(footer, sheet.bounds(areas.footer))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWideDialogWrapsTheListAndFooterTogether() {
        val sheet = sheet().openAreas()
        val areas = all(sheet).filterIsInstance<VacuumCleanAreasView>().single()
        sheet.sizeTo(1280, 800)
        assertEquals(40, sheet.surface.top)
        assertEquals(sheet.bounds(areas).bottom, sheet.bounds(areas.footer).top)
        assertEquals(sheet.bounds(areas.footer).bottom, sheet.surface.bottom)
        val height = sheet.surface.height
        sheet.sizeTo(1280, 1200)
        assertEquals(height, sheet.surface.height)
    }

    @Test
    fun theAreaViewListsTheMappedAreasByFloorInTheRegistriesOrder() {
        val s = sheet().openAreas()
        val texts = s.texts()
        assertTrue("its title", "Clean areas" in texts)
        assertTrue("the entity's name over it", "Robot" in texts)
        // Floors in the floor registry's order, each with its mapped areas in the area registry's order; the garage
        // isn't mapped, the office is on the first floor.
        val order = listOf("Ground floor", "Kitchen", "Hall", "First floor", "Office")
        assertEquals(order, texts.filter { it in order })
        assertFalse("Garage" in texts)
        assertTrue("The order in which areas are cleaned may not be supported by your vacuum." in texts)
        assertTrue("Start cleaning" in texts)
        assertFalse("nothing picked: it can't start", s.named("Start cleaning").isEnabled)
        assertFalse("no History in a child view", all(s).any { shown(it) && it.contentDescription == "History" })
        assertTrue("back, not close", all(s).any { shown(it) && it.contentDescription == "Back to info" })
    }

    @Test
    @Config(qualifiers = "w1080dp-h1280dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theTwoFloorDialogSnapsTheCardsAndFooterToGeckosEdges() {
        val sheet = sheet().openAreas()
        sheet.sizeTo(1620, 1920)
        val areas = all(sheet).filterIsInstance<VacuumCleanAreasView>().single()
        // GeckoView at 1.5x, two floors with one grid row each. The 1 CSS px borders occupy one device px.
        val first = sheet.bounds(sheet.areaCard("Kitchen"))
        val second = sheet.bounds(sheet.areaCard("Office"))
        val footer = sheet.bounds(areas.footer)
        assertEquals(listOf(228, 386, 453, 611, 683, 792),
            listOf(first.top, first.bottom, second.top, second.bottom, footer.top, sheet.surface.bottom))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theEmptyStatesLinesAreGeckoViewsNormalLines() {
        mapping = emptyList()
        admin = true
        val texts = all(sheet().openAreas()).filterIsInstance<TextView>()
        val title = texts.single { it.text.toString() == "No areas mapped" }
        val text = texts.single { it.text.startsWith("Map your vacuum") }
        // #2908: HA's `<p>`s are on `line-height: normal` lines. At 2x GeckoView gives a 14 CSS px Roboto line 37 device px
        // (HA's reference has the paragraph's two lines 18 CSS px apart), and the 16 px title its own normal line.
        val fm = title.paint.fontMetrics
        assertEquals(CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, title.textSize)[0].toInt(), measuredHeight(title, 420 * 2))
        assertEquals(2, measuredHeight(text, 420 * 2).let { text.lineCount })
        assertEquals(74, measuredHeight(text, 420 * 2))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theEmptyStateIs420CssPxOfTextInsideItsPadding() {
        mapping = emptyList()
        admin = true
        val s = sheet().openAreas()
        s.sizeTo(1280 * 2, 800 * 2)
        val text = all(s).filterIsInstance<TextView>().single { it.text.startsWith("Map your vacuum") }
        // `.empty { max-width: 420px; padding: 32px 16px }`, content-box: the text gets the whole 420 px (#2908).
        assertEquals(420 * 2, text.width)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theEmptyStatesConfigureCogIs18Px() {
        mapping = emptyList()
        admin = true
        val configure = all(sheet().openAreas()).filterIsInstance<HaButton>().single { shown(it) }
        val cog = all(configure).filterIsInstance<MdiIconView>().single { shown(it) }
        // `.empty ha-button { --mdc-icon-size: 18px }` (#2908): not ha-icon's 24 px.
        val lp = cog.layoutParams
        assertEquals(listOf(18 * 2, 18 * 2), listOf(lp.width, lp.height))
    }

    private fun measuredHeight(view: View, width: Int): Int {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return view.measuredHeight
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theOrderHintKeepsGeckoViewsNormalLineHeightEvenWhenItWraps() {
        val hint = all(sheet().openAreas()).filterIsInstance<TextView>().single { it.text.startsWith("The order in which") }
        // At 2x, GeckoView gives the 12 CSS px hint 16 CSS px per line.
        assertEquals(32, measuredHeight(hint, 548 * 2))
        val wrapped = measuredHeight(hint, 200 * 2)
        assertTrue(hint.lineCount > 1)
        assertEquals(32 * hint.lineCount, wrapped)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFloorRowContainsBothItsNormalTextLineAndItsMiddleAlignedIcon() {
        val floor = all(sheet().openAreas()).filterIsInstance<TextView>().single { it.text.toString() == "Ground floor" }
        // The two section headings each consume 20.3 CSS px in the tablet's clean-areas dialog.
        assertEquals(41, measuredHeight(floor.parent as View, 548 * 2))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun otherAreasTakesOnlyTheNormalTextLineWithoutAFloorIcon() {
        mapping = listOf("kitchen", "shed")
        val other = all(sheet().openAreas()).filterIsInstance<TextView>().single { it.text.toString() == "Other areas" }
        // At 2x a 14 CSS px Roboto line takes 37 device px. No icon extends below it.
        assertEquals(37, measuredHeight(other.parent as View, 548 * 2))
    }

    @Test
    fun areasArePickedInOrderAndStartCleaningSendsThemSo() {
        val s = sheet().openAreas()
        s.areaCard("Office").performClick()
        s.areaCard("Kitchen").performClick()
        s.areaCard("Hall").performClick()
        s.areaCard("Hall").performClick() // picked again: off
        idle()
        assertTrue("Office is first", s.areaCard("Office").isSelected && all(s.areaCard("Office")).any { it is TextView && it.text == "1" })
        assertTrue(s.areaCard("Kitchen").isSelected && all(s.areaCard("Kitchen")).any { it is TextView && it.text == "2" })
        assertFalse(s.areaCard("Hall").isSelected)
        val start = s.named("Start cleaning (2)")
        assertTrue(start.isEnabled)
        start.performClick()
        idle()
        assertEquals("vacuum.clean_area", calls.single().first)
        val data = calls.single().second!!
        assertEquals(ID, data.getString("entity_id"))
        assertEquals(listOf("office", "kitchen"), data.getJSONArray("cleaning_area_id").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertTrue("back to the main view", "By area" in s.texts())
    }

    @Test
    fun allAreasPicked() {
        val s = sheet().openAreas()
        listOf("Kitchen", "Hall", "Office").forEach { s.areaCard(it).performClick() }
        idle()
        assertTrue(s.named("Start cleaning (3)").isEnabled)
    }

    @Test
    fun oneFloorAloneHasNoLabelAndAnAreaWithNoFloorIsUnderOtherAreas() {
        mapping = listOf("kitchen", "hall")
        assertFalse("Ground floor" in sheet().openAreas().texts())
        mapping = listOf("kitchen", "shed")
        val texts = sheet().openAreas().texts()
        val order = listOf("Ground floor", "Kitchen", "Other areas", "Shed")
        assertEquals(order, texts.filter { it in order })
    }

    @Test
    fun noAreasMappedSaysSoAndOnlyAnAdminCanConfigureItInHomeAssistant() {
        mapping = emptyList()
        val texts = sheet().openAreas().texts()
        assertTrue("No areas mapped" in texts)
        assertTrue("Ask an administrator to map your vacuum's segments to areas." in texts)
        assertFalse("Configure" in texts)
        assertFalse("Start cleaning" in texts)

        admin = true
        val s = sheet().openAreas()
        assertTrue("Map your vacuum's segments to areas in your home to start cleaning by area." in s.texts())
        all(s).last { shown(it) && it.isClickable && all(it).any { t -> t is TextView && t.text == "Configure" } }.performClick()
        // HA's settings view, whose "Segment mapping" row opens the mapping (an admin's, as this is).
        assertEquals("mapping segments to areas is HA's", listOf("settings"), handedOff)
    }

    @Test
    fun anAdminWithAMappingGetsTheMappingButtonInTheHeaderWhichIsHomeAssistants() {
        assertFalse(all(sheet().openAreas()).any { it.contentDescription == "Configure area mapping" && shown(it) })
        admin = true
        val s = sheet().openAreas()
        s.named("Configure area mapping").performClick()
        assertEquals(listOf("settings"), handedOff)
    }

    // #3657: `_startCleaning` waits for Home Assistant.

    /** The clean-areas view with Office picked and "Start cleaning" tapped, Home Assistant's answer still to come. */
    private fun starting(): Pair<MoreInfoSheet, (ServiceCallOutcome, JSONObject?) -> Unit> {
        lateinit var answer: (ServiceCallOutcome, JSONObject?) -> Unit
        service = { answer = it }
        val s = sheet().openAreas()
        s.areaCard("Office").performClick()
        s.named("Start cleaning (1)").performClick()
        idle()
        return s to answer
    }

    @Test
    fun startCleaningWaitsForTheAnswerAndSendsOnce() {
        val (s, answer) = starting()
        val start = s.named("Start cleaning (1)")
        assertFalse("off while the call is on its way", start.isEnabled)
        assertTrue("still open", "Kitchen" in s.texts())
        start.performClick()
        s.areaCard("Hall").performClick()
        assertFalse("another pick doesn't turn it back on", s.named("Start cleaning (2)").isEnabled)
        assertEquals(1, calls.size)
        answer(ServiceCallOutcome.ACCEPTED, null)
        idle()
        assertTrue("back to the main view", "By area" in s.texts())
    }

    @Test
    fun aRefusedStartKeepsTheViewOpenAndSaysWhy() {
        val (s, answer) = starting()
        answer(ServiceCallOutcome.REFUSED, JSONObject().put("code", "home_assistant_error").put("message", "The dustbin is full"))
        idle()
        assertTrue(s.texts().toString(), "The dustbin is full" in s.texts())
        // `_error` takes the place of the areas and the footer, and a registry change doesn't bring them back.
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "office", "name": "Study", "floor_id": "first"}]"""))
        store.putLocal(store[ID]!!.copy(state = "error"))
        idle()
        assertTrue("The dustbin is full" in s.texts())
        assertFalse(s.texts().any { it == "Office" || it == "Study" || it == "By area" || it.startsWith("Start cleaning") })
    }

    @Test
    fun aStartWhoseConnectionWasLostSaysSoToo() {
        val (s, answer) = starting()
        answer(ServiceCallOutcome.UNKNOWN, null)
        idle()
        assertTrue(s.texts().toString(), "Failed to start cleaning" in s.texts())
    }

    @Test
    fun anAnswerAfterGoingBackClosesNothing() {
        for (outcome in listOf(ServiceCallOutcome.ACCEPTED, ServiceCallOutcome.REFUSED)) {
            val (s, answer) = starting()
            s.named(HaText.ui("ui.dialogs.more_info_control.back_to_info")).performClick()
            idle()
            assertTrue("By area" in s.texts())
            // The view opened again is another one: the first one's answer isn't its own.
            s.openAreas()
            answer(outcome, JSONObject().put("message", "Too late"))
            idle()
            assertTrue(s.texts().toString(), "Kitchen" in s.texts())
            assertFalse("Too late" in s.texts())
        }
    }

    @Test
    fun aSpinnerUntilTheEntryAnswersThenTheAreas() {
        entryAnswer = "held"
        val s = sheet().openAreas()
        assertTrue("HA's spinner", all(s).any { shown(it) && it is dev.glassworks.engine.vitro.cards.HaSpinner })
        assertFalse("no areas, no Start cleaning yet", s.texts().any { it == "Kitchen" || it.startsWith("Start cleaning") })
        held!!(true, JSONObject().put("options", JSONObject().put("vacuum", JSONObject().put("area_mapping", JSONObject().put("kitchen", JSONArray())))), null)
        idle()
        assertFalse(all(s).any { shown(it) && it is dev.glassworks.engine.vitro.cards.HaSpinner })
        assertTrue(s.texts().containsAll(listOf("Kitchen", "Start cleaning")))
    }

    @Test
    fun aRefusedEntrySaysWhyInHasAlert() {
        entryAnswer = "refused"
        val texts = sheet().openAreas().texts()
        assertTrue("HA's ha-alert with the error's message", "Entity not found" in texts)
        assertFalse(texts.any { it.startsWith("Start cleaning") })
        assertFalse("No areas mapped" in texts)
    }

    @Test
    fun aFloorsIconIsItsOwnElseItsLevelsElseAHouse() {
        fun icon(icon: String?, level: Int?) = dev.glassworks.engine.vitro.data.VacuumAreas.floorIcon(
            dev.glassworks.engine.vitro.data.VacuumAreas.Floor("f", "F", icon, level))
        assertEquals("mdi:stairs-up", icon("mdi:stairs-up", 1))
        assertEquals("mdi:home-floor-0", icon(null, 0))
        assertEquals("mdi:home-floor-1", icon(null, 1))
        assertEquals("mdi:home-floor-2", icon(null, 2))
        assertEquals("mdi:home-floor-3", icon(null, 3))
        assertEquals("mdi:home-floor-negative-1", icon(null, -1))
        assertEquals("a level HA has no icon for", "mdi:home", icon(null, 4))
        assertEquals("no level", "mdi:home", icon(null, null))
    }

    @Test
    fun registriesThatComeAfterTheEntryAreShownWhenTheCardsRedraw() {
        val s = sheet()
        // The area registry read again, empty (a reconnect), as the view opens: nothing mapped it knows of.
        HaDisplay.applyAreas(JSONArray())
        s.openAreas()
        assertTrue("No areas mapped" in s.texts())
        // Then it comes in, and the cards redraw (the store's renotify, as display data arriving does).
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "kitchen", "name": "Kitchen", "floor_id": "ground"}, {"area_id": "hall", "name": "Hall", "floor_id": "ground"}]"""))
        store.renotifyAll()
        idle()
        val texts = s.texts()
        assertTrue(texts.containsAll(listOf("Kitchen", "Hall", "Start cleaning")))
        assertFalse("No areas mapped" in texts)
    }

    @Test
    fun anAreaRenamedWhileTheViewIsOpenShowsItsNewNameAndIconAndStaysPicked() {
        val s = sheet().openAreas()
        s.areaCard("Kitchen").performClick()
        idle()
        // The area registry read again with the kitchen renamed and its icon changed (HA's area_registry_updated).
        HaDisplay.applyAreas(JSONArray(
            """[{"area_id": "office", "name": "Office", "floor_id": "first"},
               {"area_id": "kitchen", "name": "Cuisine", "icon": "mdi:pot-steam", "floor_id": "ground"},
               {"area_id": "garage", "name": "Garage", "floor_id": "ground"},
               {"area_id": "hall", "name": "Hall", "floor_id": "ground"},
               {"area_id": "shed", "name": "Shed"}]""",
        ))
        store.renotifyAll()
        idle()
        val texts = s.texts()
        assertTrue("its new name", "Cuisine" in texts)
        assertFalse("not its old one", "Kitchen" in texts)
        assertTrue("still picked", s.areaCard("Cuisine").isSelected)
        assertTrue(s.named("Start cleaning (1)").isEnabled)
    }

    @Test
    fun backReturnsToTheMainView() {
        val s = sheet().openAreas()
        s.named("Back to info").performClick()
        idle()
        val texts = s.texts()
        assertTrue("By area" in texts)
        assertFalse("Clean areas" in texts)
        assertTrue("close again", all(s).any { shown(it) && it.contentDescription == "Close" })
    }

    private companion object {
        const val ID = "vacuum.robot"
        const val FAN_SPEED = 32
        const val STATE = 4096
        const val START = 8192
        const val CLEAN_AREA = 16384
        const val FLOORS = """[{"floor_id": "ground", "name": "Ground floor", "level": 0, "icon": null},
            {"floor_id": "first", "name": "First floor", "level": 1, "icon": null}]"""
    }
}
