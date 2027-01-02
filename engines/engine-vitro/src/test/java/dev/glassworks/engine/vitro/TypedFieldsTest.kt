/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.rebuildForColumns
import dev.glassworks.engine.vitro.ui.rebuildForFonts
import dev.glassworks.engine.vitro.ui.rebuildForTheme
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What somebody types in a card stays as its view is built again under them (#4061). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TypedFieldsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    private fun state(id: String, state: String, vararg attributes: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf(*attributes)))

    private fun config(cards: String, path: String = "home") =
        LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","path":"$path","cards":[$cards]},{"title":"Other","path":"other","cards":[{"type":"markdown","content":"Other"}]}]}"""))

    private fun page(cards: String): VitroView {
        state("todo.shopping", "0", "supported_features" to 127)
        state("input_text.note", "old", "min" to 0, "max" to 100, "mode" to "text")
        state("input_number.level", "5", "min" to 0, "max" to 10, "step" to 1, "mode" to "box")
        state("input_datetime.alarm", "06:30:00", "has_time" to true, "has_date" to false, "hour" to 6, "minute" to 30)
        state("alarm_control_panel.home", "disarmed", "code_format" to "text", "supported_features" to 3)
        state("alarm_control_panel.keys", "disarmed", "code_format" to "number", "supported_features" to 3)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(callService = { d, s, data, _ -> calls += "$d.$s $data" }, fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.setDashboard(config(cards), "home")
        activity.setContentView(vv)
        settle(vv)
        return vv
    }

    private fun settle(vv: VitroView) {
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1440, 720)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun <T : View> VitroView.all(type: Class<T>): List<T> {
        val found = ArrayList<T>()
        fun look(v: View) {
            if (type.isInstance(v)) found += type.cast(v)!!
            if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i))
        }
        look(viewCache[currentViewIndex]!!)
        return found
    }

    private val VitroView.fields get() = all(EditText::class.java)

    private fun EditText.type(text: String, from: Int = text.length, to: Int = from) {
        assertTrue(requestFocus())
        setText(text)
        setSelection(from, to)
        (this as TypingField).typedAt = SystemClock.uptimeMillis()
    }

    private fun assertHolds(field: EditText, text: String, from: Int, to: Int = from) {
        assertEquals(text, field.text.toString())
        assertTrue("it has the focus", field.isFocused)
        assertEquals("the cursor", from to to, field.selectionStart to field.selectionEnd)
    }

    /** [rebuild] builds the view again, and the one field, [text] typed in it, is another one that holds the same. */
    private fun VitroView.keeps(why: String, text: String, from: Int, to: Int = from, field: () -> EditText = { fields.single() }, rebuild: () -> Unit) {
        val old = field()
        old.type(text, from, to)
        rebuild()
        assertNotSame("$why: a new field", old, field())
        assertHolds(field(), text, from, to)
        settle(this)
        assertHolds(field(), text, from, to)
        assertEquals("$why sends nothing", emptyList<String>(), calls)
    }

    @Test
    fun aStateThatLandsLeavesTheTextAlone() {
        val vv = page("""$TODO,$LATE""")
        vv.keeps("a state", "Milk and br", 4, 8) { state("light.late", "on"); ShadowLooper.idleMainLooper() }
    }

    @Test
    fun soDoTheThemeTheLanguageTheFontsAndTheWidth() {
        val vv = page(TODO)
        vv.keeps("the theme", "Milk", 2) { vv.rebuildForTheme() }
        vv.keeps("the fonts", "Milk", 3) { vv.rebuildForFonts() }
        vv.keeps("the width", "Milk", 1) { vv.rebuildForColumns(0) }
        vv.keeps("the language", "Milk", 0) { vv.setLocale(FrontendLocale(language = "de"), "UTC", HaText.wording) }
    }

    /** Android closes the keyboard once no text field has the focus, and looks at any time in a build. */
    @Test
    fun aTextFieldHasTheFocusAllAlong() {
        val vv = page(TODO)
        vv.fields.single().type("Milk")
        val children = vv.childCount
        val without = ArrayList<String>()
        vv.viewTreeObserver.addOnGlobalFocusChangeListener { _, new -> if (new?.onCheckIsTextEditor() != true) without += "$new" }
        vv.rebuildForTheme()
        assertEquals(emptyList<String>(), without)
        assertTrue(vv.fields.single().isFocused)
        // A card that's gone leaves nothing behind that takes the keys.
        vv.setDashboard(config("""{"type":"markdown","content":"New"}"""), "home")
        assertFalse(vv.findFocus()?.onCheckIsTextEditor() == true)
        settle(vv)
        assertEquals(children, vv.childCount)
    }

    @Test
    fun eachKindOfRowKeepsWhatWasTyped() {
        for ((entity, typed) in listOf("input_text.note" to "new", "input_number.level" to "7.5")) {
            val vv = page(row(entity))
            vv.keeps(entity, typed, 1) { vv.rebuildForTheme() }
        }
        val vv = page(row("input_datetime.alarm"))
        vv.fields[0].type("07")
        vv.keeps("the time", "45", 1, field = { vv.fields[1] }) { vv.rebuildForTheme() }
        assertEquals("07", vv.fields[0].text.toString())
    }

    /** Sent as it would have been from the old field, and only then. */
    @Test
    fun theTextGoesOutOnceAsTheNewFieldIsLeft() {
        val vv = page(row("input_text.note"))
        vv.keeps("the row", "new", 3) { vv.rebuildForTheme() }
        vv.fields.single().onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertTrue(calls.single(), calls.single().startsWith("input_text.set_value") && "\"new\"" in calls.single())
    }

    @Test
    fun aValueFromTheServerDoesNotTakeThePlaceOfWhatIsTyped() {
        val vv = page(row("input_text.note"))
        vv.keeps("the row", "mine", 4) { state("input_text.note", "theirs", "mode" to "text"); vv.rebuildForTheme() }
    }

    @Test
    fun aFieldWithNothingTypedKeepsItsFocusAndShowsTheNewValue() {
        val vv = page(row("input_text.note"))
        assertTrue(vv.fields.single().requestFocus())
        state("input_text.note", "theirs", "mode" to "text")
        vv.rebuildForTheme()
        assertEquals("theirs", vv.fields.single().text.toString())
        assertTrue(vv.fields.single().isFocused)
        settle(vv)
        assertEquals(emptyList<String>(), calls)
    }

    /** A Japanese reading, a swiped word: it can't be composed on in another field, so it stays as it reads. */
    @Test
    fun aWordStillBeingComposedStaysWithTheCursorAfterIt() {
        val vv = page(TODO)
        val old = vv.fields.single()
        old.type("パンとぎゅうにゅう", 5)
        val keyboard = old.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!
        keyboard.setComposingRegion(3, 9)
        assertEquals(9, BaseInputConnection.getComposingSpanEnd(old.text))
        vv.rebuildForTheme()
        val new = vv.fields.single()
        assertHolds(new, "パンとぎゅうにゅう", 9)
        assertEquals("nothing is composed there", -1, BaseInputConnection.getComposingSpanEnd(new.text))
    }

    @Test
    fun aCodeGoesOverInTheSameTurnOnly() {
        val vv = page("""{"type":"alarm-panel","entity":"alarm_control_panel.home"}""")
        vv.keeps("the alarm", "abc1", 4) { vv.rebuildForTheme() }
        // The view waits for the resources: nobody's code waits with it.
        vv.awaitFreshResources()
        ShadowLooper.idleMainLooper()
        vv.resourcesList = listOf(LovelaceResource("/local/new.js", "module"))
        settle(vv)
        assertEquals("", vv.fields.single().text.toString())
    }

    @Test
    fun aCodeOnTheKeypadGoesOverToo() {
        val vv = page("""{"type":"alarm-panel","entity":"alarm_control_panel.keys"}""")
        fun dots() = vv.all(TextView::class.java).map { it.text.toString() }.filter { it.isNotEmpty() && it.all { c -> c == '•' || c == '●' } }
        vv.all(View::class.java).first { it.isClickable && it.contentDescription == "4" }.performClick()
        val before = dots()
        assertEquals(1, before.size)
        vv.rebuildForTheme()
        assertEquals(before, dots())
    }

    @Test
    fun otherTextWaitsForAViewThatIsBuiltLater() {
        val vv = page(TODO)
        vv.fields.single().type("Milk")
        vv.awaitFreshResources()
        ShadowLooper.idleMainLooper()
        vv.resourcesList = listOf(LovelaceResource("/local/new.js", "module"))
        settle(vv)
        assertEquals("Milk", vv.fields.single().text.toString())
        assertFalse("its keyboard closed long ago", vv.fields.single().isFocused)
    }

    @Test
    fun eachOfTwoEqualCardsKeepsItsOwn() {
        val vv = page("$TODO,$TODO")
        vv.fields[0].type("Milk")
        vv.fields[1].type("Bread", 2)
        vv.rebuildForTheme()
        assertEquals("Milk", vv.fields[0].text.toString())
        assertHolds(vv.fields[1], "Bread", 2)
    }

    @Test
    fun aDashboardReadAgainKeepsTheTextOfACardThatIsTheSame() {
        val vv = page(TODO)
        vv.keeps("moved down", "Milk", 4) { vv.setDashboard(config("""{"type":"markdown","content":"New"},$TODO"""), "home") }
        // Which of two equal ones it was, nobody can tell.
        vv.setDashboard(config("$TODO,$TODO"), "home")
        assertEquals(listOf("", ""), vv.fields.map { it.text.toString() })
        vv.fields[1].type("Bread")
        vv.setDashboard(config("$TODO,$TODO,{\"type\":\"markdown\",\"content\":\"New\"}"), "home")
        assertEquals(listOf("", ""), vv.fields.map { it.text.toString() })
        settle(vv)
        vv.setDashboard(config(TODO), "home")
        vv.fields.single().type("Eggs")
        vv.setDashboard(config("""{"type":"todo-list","entity":"todo.shopping","title":"Changed"}"""), "home")
        assertEquals("", vv.fields.single().text.toString())
    }

    @Test
    fun nothingGoesToAnotherDashboardViewOrServer() {
        val vv = page(TODO)
        vv.fields.single().type("Milk")
        vv.viewCache.forgetViewState()
        vv.setDashboard(config(TODO), "home")
        assertEquals("another dashboard", "", vv.fields.single().text.toString())
        vv.keeps("the one after", "Eggs", 2) { vv.rebuildForTheme() }

        vv.resetForServer()
        vv.resourcesList = emptyList()
        vv.setDashboard(config(TODO), "home")
        settle(vv)
        assertEquals("another server", "", vv.fields.single().text.toString())

        vv.fields.single().type("Bread")
        vv.setDashboard(config(TODO, path = "elsewhere"), "elsewhere")
        assertEquals("another view", "", vv.fields.single().text.toString())
    }

    /** The view is built in slices with frames between: the card somebody types in doesn't wait for one. */
    @Test
    fun aCardFarDownComesInTheSameTurn() {
        val long = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val vv = page("$long,$TODO,$long")
        var t = 0L
        vv.scheduler.sliceClock = { t += 5; t }
        vv.keeps("a slice", "Milk", 3) {
            vv.rebuildForTheme()
            assertTrue("the rest follows", vv.scheduler.building != null)
        }
    }

    /** Built with what was known, left, and dropped as its states land: the text comes back as the view does. */
    @Test
    fun aViewLeftBeforeItsStatesLandedKeepsItsText() {
        val vv = page("""$TODO,$LATE""")
        vv.fields.single().type("Milk")
        vv.navigateToView("other"); settle(vv)
        state("light.late", "on")
        settle(vv)
        assertEquals("it was dropped", null, vv.viewCache[0])
        vv.navigateToView("home"); settle(vv)
        assertEquals("Milk", vv.fields.single().text.toString())
    }

    private fun VitroView.slowly() { var t = 0L; scheduler.sliceClock = { t += 5; t } }

    /** The focus goes to hold the keyboard, and nobody left the field: whatever happens to it then, nothing is sent. */
    @Test
    fun aFieldThatHandsItsTextOverSendsNothingWhereverItIs() {
        for ((entity, typed) in listOf("input_text.note" to "new", "input_number.level" to "7.5", "input_datetime.alarm" to "07")) {
            val vv = page(row(entity))
            vv.fields[0].type(typed)
            vv.typedFields.note()
            settle(vv)
            assertEquals("$entity is still on the page", emptyList<String>(), calls)
            vv.typedFields.forget()
        }
    }

    /** A pop-up is made again only once its view is whole, frames later. Its text and the focus go over then. */
    @Test
    fun aPopUpsFieldKeepsItsTextAndSendsNothingAsItsViewIsBuiltAgain() {
        val long = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val popUp = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#kitchen","name":"Kitchen","cards":[${row("input_text.note")}]}"""
        val vv = page(TODO)
        vv.resourcesList = dev.glassworks.engine.vitro.model.LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        vv.setDashboard(config("$TODO,$long,$popUp"), "home")
        settle(vv)
        vv.fields.single().setText("Milk")
        vv.popUps.follow(vv.dashboard!!.views[0], "https://ha.example/lovelace/home#kitchen")
        settle(vv)
        fun field(): EditText {
            val found = ArrayList<EditText>()
            fun look(v: View) { if (v is EditText) found += v; if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i)) }
            look(vv.popUps.content!!)
            return found.single()
        }
        val old = field()
        old.type("half a wo", 4)
        vv.slowly()
        vv.rebuildForTheme()
        assertTrue("the view takes more than one turn", vv.scheduler.building != null)
        settle(vv)
        settle(vv)
        assertNotSame("the pop-up was made again", old, field())
        assertHolds(field(), "half a wo", 4)
        assertEquals(emptyList<String>(), calls)
        // A web card in it that gets a new page has only its view built again, in one go ([VitroView.buildAgainWith]).
        val second = field()
        vv.renderView(vv.currentViewIndex, forceRebuild = true, pushHistory = false, inPlace = true)
        settle(vv)
        settle(vv)
        assertNotSame(second, field())
        assertHolds(field(), "half a wo", 4)
        assertEquals(emptyList<String>(), calls)
        assertEquals("the view's own text stays", "Milk", vv.fields.single().text.toString())
    }

    /** What holds the keyboard goes, whatever happens to the cards that were to take its place. */
    @Test
    fun aPopUpThatCannotBeBuiltLeavesNothingBehind() {
        val vv = page(TODO)
        vv.fields.single().type("Milk")
        val before = vv.childCount
        val failed = runCatching { vv.typedFields.across(vv.viewCache[0]!!) { assertEquals("the keyboard is held", before + 1, vv.childCount); error("made up") } }
        assertEquals("made up", failed.exceptionOrNull()?.message)
        assertEquals(before, vv.childCount)
    }

    /** The panel's Android turns dark as somebody types, and the dashboard follows two minutes after the last letter (#1878). */
    @Test
    fun androidsDarkModeLeavesTheTextAlone() {
        val long = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        for (slices in listOf(false, true)) {
            val vv = page("$TODO,$TODO,$long")
            fun android(night: Int) {
                val c = Configuration(activity.resources.configuration)
                c.uiMode = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                @Suppress("DEPRECATION") activity.resources.updateConfiguration(c, null)
                vv.dispatchConfigurationChanged(c)
            }
            android(Configuration.UI_MODE_NIGHT_NO)
            assertFalse(vv.darkMode)
            vv.fields[0].type("Bread")
            val old = vv.fields[1]
            old.type("Milk", 2)
            if (slices) vv.slowly()
            android(Configuration.UI_MODE_NIGHT_YES)
            ShadowLooper.idleMainLooper(100, TimeUnit.SECONDS)
            assertFalse("still typing", vv.darkMode)
            while (!vv.darkMode) ShadowLooper.shadowMainLooper().runOneTask()
            assertNotSame(old, vv.fields[1])
            assertEquals("Bread", vv.fields[0].text.toString())
            assertHolds(vv.fields[1], "Milk", 2)
            assertEquals("and when it was typed", (old as TypingField).typedAt, (vv.fields[1] as TypingField).typedAt)
            assertEquals("in slices", slices, vv.scheduler.building != null)
            // Sent, while the rest of the view is still to come: it isn't there again once all of it is.
            if (slices) vv.fields[1].setText("")
            settle(vv)
            settle(vv)
            assertEquals(null, vv.scheduler.building)
            assertEquals(listOf("Bread", if (slices) "" else "Milk"), vv.fields.map { it.text.toString() })
            assertEquals(emptyList<String>(), calls)
        }
    }

    /** Every view's texts are kept as the theme changes: another one's too, and to no twin once the dashboard is read again. */
    @Test
    fun aThemeChangeKeepsAnotherViewsTextButForNoTwin() {
        for (cards in listOf(TODO, "$TODO,$TODO")) for (again in listOf(false, true)) {
            val vv = page(cards)
            vv.fields.last().setText("Milk")
            vv.navigateToView("other"); settle(vv)
            vv.rebuildForTheme(); settle(vv)
            if (again) { vv.setDashboard(config(cards), "other"); settle(vv) }
            vv.navigateToView("home"); settle(vv)
            assertEquals("$cards, read again: $again", if (again && cards != TODO) "" else "Milk", vv.fields.last().text.toString())
        }
    }

    private fun clock(format: String, vv: VitroView? = null) {
        HaLocale.set(FrontendLocale(timeFormat = format))
        vv?.setLocale(HaLocale.current, "UTC", HaText.wording)
    }

    /** 1:30 PM, and somebody types a 2: it stays the afternoon, though the value is a morning's by now. */
    @Test
    fun aTimeKeepsItsHalfOfTheDay() {
        val before = HaLocale.current
        try {
            clock("12")
            val vv = page(row("input_datetime.alarm"))
            fun time(t: String) = state("input_datetime.alarm", t, "has_time" to true, "has_date" to false)
            time("13:30:00")
            settle(vv)
            assertEquals("1", vv.fields[0].text.toString())
            vv.fields[0].type("2")
            time("01:30:00")
            vv.rebuildForTheme()
            assertEquals("2", vv.fields[0].text.toString())
            // Another clock meanwhile: the same time on it.
            clock("24", vv)
            assertEquals(listOf("14", "30"), vv.fields.map { it.text.toString() })
            clock("12", vv)
            assertEquals(listOf("2", "30"), vv.fields.map { it.text.toString() })
            vv.fields[0].onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)
            ShadowLooper.idleMainLooper()
            assertTrue("$calls", calls.single().let { it.startsWith("input_datetime.set_datetime") && "14:30:00" in it })
        } finally { HaLocale.set(before) }
    }

    /** The other of two equal cards wasn't there yet: nobody could say the text's own card isn't the one that's gone. */
    @Test
    fun aTextDoesNotGoToATwinThatWasNotBuiltYet() {
        // More than fits on the first screen, in the columns of a page 1440 px wide.
        val long = (1..160).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val vv = page(TODO)
        vv.slowly()
        vv.setDashboard(config("$TODO,$long,$TODO"), "home")
        assertTrue("not all of it in one turn", vv.scheduler.building != null)
        vv.fields.single().type("Milk")
        vv.setDashboard(config("$long,$TODO"), "home")
        settle(vv)
        settle(vv)
        assertEquals(null, vv.scheduler.building)
        assertEquals("", vv.fields.single().text.toString())
    }

    /** As on screen: a dashboard read again gives a text back only to the one card it can be. */
    @Test
    fun aDroppedViewsTextGoesToNoTwinAfterTheDashboardIsReadAgain() {
        for ((had, has, want) in listOf(
            Triple("$TODO,$TODO", "$TODO,$TODO,$TODO", listOf("", "", "")),
            Triple("$TODO,$TODO", TODO, listOf("")),
            Triple(TODO, "$TODO,$TODO", listOf("", "")),
            Triple(TODO, """{"type":"markdown","content":"New"},$TODO""", listOf("Milk")),
        )) {
            val vv = page(had)
            vv.fields.last().setText("Milk")
            vv.navigateToView("other"); settle(vv)
            vv.keptViews.drop(0)
            vv.setDashboard(config(has), "other"); settle(vv)
            vv.navigateToView("home"); settle(vv)
            assertEquals("$had, then $has", want, vv.fields.map { it.text.toString() })
        }
    }

    /** A saved dashboard's cards are all new ones: none of them is waited for, so a long view still comes in slices. */
    @Test
    fun aSavedDashboardIsStillBuiltInSlices() {
        val long = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val vv = page("$long,$TODO")
        vv.fields.single().type("Milk")
        vv.slowly()
        vv.setDashboard(config("$long,$TODO"), "home")
        assertTrue("not all of it in one turn", vv.scheduler.building!!.steps.size > 5)
        settle(vv)
        settle(vv)
        assertEquals("Milk", vv.fields.single().text.toString())
    }

    @Test
    fun aCardInAStackFarDownComesInTheSameTurnToo() {
        val long = (1..40).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val vv = page("""$long,{"type":"vertical-stack","cards":[{"type":"horizontal-stack","cards":[$TODO]}]},$long""")
        vv.slowly()
        vv.keeps("a slice", "Milk", 3) {
            vv.rebuildForTheme()
            assertTrue("the rest follows", vv.scheduler.building != null)
        }
    }

    @Test
    fun aTextIsNeverInALogOrACrashReport() {
        val typed = Typed(listOf("1234"), secret = true, focused = 0, from = 0, to = 4)
        assertFalse("1234" in typed.toString())
    }

    private companion object {
        /** Drawn one way with its light's state and another without, so its view is built again as that lands. */
        const val LATE = """{"type":"custom:mushroom-light-card","entity":"light.late","show_brightness_control":true}"""
        const val TODO = """{"type":"todo-list","entity":"todo.shopping"}"""
        fun row(entity: String) = """{"type":"entities","entities":["$entity"]}"""
    }
}
