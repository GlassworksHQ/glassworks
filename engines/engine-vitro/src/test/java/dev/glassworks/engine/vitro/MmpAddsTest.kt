/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * mini-media-player's shortcuts, speaker list and text field under a finger: a shortcut can open a lock, so one tap is one
 * call and anything less is none. What each call holds is [MmpCommandsOracleTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MmpAddsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private var moreInfo = 0
    private val den = "media_player.den"
    private val hall = "media_player.hall"

    private fun player(state: String = "playing", vararg group: String, id: String = den, title: String = "Evening Tide") =
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to "Den", "media_title" to title, "group_members" to group.toList())))

    private lateinit var page: ScrollView

    /** The card on a page that scrolls, as a dashboard does. */
    private fun card(options: String, width: Int = 500): MiniMediaPlayerCardView {
        if (store[den] == null) player()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s $data" }, navigate = {}, openMoreInfo = { moreInfo++ },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val card = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "$den", $options}""")))
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; addView(card, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)); addView(View(activity), LinearLayout.LayoutParams(500, 3000)) }
        page = ScrollView(activity).apply { addView(column) }
        activity.setContentView(FrameLayout(activity).apply { addView(page, FrameLayout.LayoutParams(500, 600)) })
        ShadowLooper.idleMainLooper()
        return card
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun named(card: View, name: String) = all(card).first { it.contentDescription?.toString() == name && it.isShown }

    private fun touch(vararg at: Pair<Float, Float>) {
        val down = SystemClock.uptimeMillis()
        at.forEachIndexed { i, (x, y) ->
            val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i == at.size - 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
            MotionEvent.obtain(down, down + i * 20L, action, x, y, 0).also { page.dispatchTouchEvent(it); it.recycle() }
        }
        // Until the page has stopped: one that still coasts after a swipe takes the next tap for itself, and whether it does
        // depends on what other tests left of the last velocity.
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
    }

    private fun middle(v: View): Pair<Float, Float> {
        val a = IntArray(2).also(v::getLocationInWindow)
        val b = IntArray(2).also(page::getLocationInWindow)
        return a[0] - b[0] + v.width / 2f to a[1] - b[1] + v.height / 2f
    }

    private fun tap(v: View) = middle(v).let { touch(it, it) }

    private val lock = """"shortcuts": {"buttons": [{"type": "service", "id": "lock.open", "name": "Front door", "data": {"entity_id": "lock.front"}}, {"type": "music", "id": "a", "name": "Music"}]}"""

    @Test
    fun oneTapOnAShortcutIsOneCall() {
        val c = card(lock)
        tap(named(c, "Front door"))
        assertEquals(listOf("""lock.open {"entity_id":"lock.front"}"""), calls)
        assertEquals("and not the card's own tap", 0, moreInfo)
    }

    @Test
    fun aScrollOrADragOffAShortcutSendsNothing() {
        val c = card(lock)
        val (x, y) = middle(named(c, "Front door"))
        touch(x to y, x to y - 30, x to y - 80, x to y - 80)
        assertTrue("the page scrolled", page.scrollY > 0)
        page.scrollTo(0, 0)
        touch(x to y, x + 4 to y, x + 400 to y, x + 400 to y)
        assertEquals("a drag that ends off it, or on another one", emptyList<String>(), calls)
        tap(named(c, "Front door"))
        assertEquals("it still works", 1, calls.size)
    }

    private val speakers = """"speaker_group": {"expanded": true, "entities": [{"entity_id": "$den", "name": "Den"}, {"entity_id": "$hall", "name": "Hall"}]}"""
    private fun switchOf(row: View) = all(row).filterIsInstance<HaSwitchView>().single()

    @Test
    fun aSwitchMovesWhenHomeAssistantSaysSo() {
        val c = card(speakers)
        val row = named(c, "Hall")
        tap(row)
        assertEquals(listOf("""media_player.join {"entity_id":"$den","group_members":"$hall"}"""), calls)
        assertFalse(switchOf(row).isOn)
        player("playing", den, hall)
        ShadowLooper.idleMainLooper()
        assertTrue(switchOf(row).isOn)
        tap(row)
        assertEquals("""media_player.unjoin {"entity_id":"$hall"}""", calls.last())
        assertTrue("until it reports it", switchOf(row).isOn)
    }

    /** Another speaker takes the group over while the list is open: nothing here changes the others any more, at once. */
    @Test
    fun whoMayChangeTheGroupFollowsItsMaster() {
        player("playing", den, hall)
        val c = card(speakers)
        val row = named(c, "Hall")
        assertTrue(row.isEnabled && named(c, "Group all").isEnabled && named(c, "Ungroup").isShown)
        player("playing", hall, den)
        ShadowLooper.idleMainLooper()
        assertFalse(row.isEnabled)
        assertFalse(named(c, "Group all").isEnabled)
        assertTrue("Ungroup is gone", all(c).none { it.contentDescription == "Ungroup" && it.isShown })
        for (v in listOf(row, named(c, "Den"), named(c, "Group all"))) tap(v)
        assertEquals("a switch or button that's off sends nothing", emptyList<String>(), calls)
        assertEquals("and its touch never reaches the card", 0, moreInfo)
        tap(named(c, "Leave"))
        assertEquals(listOf("""media_player.unjoin {"entity_id":"$den"}"""), calls)
    }

    /** The tap lands before the card has drawn the new group: it uses Home Assistant's. */
    @Test
    fun aTapUsesTheGroupOfThatMoment() {
        player("playing", den, hall)
        val c = card(speakers)
        val (row, all) = named(c, "Hall") to named(c, "Group all")
        store.putLocal(EntityState(den, "playing", mapOf("friendly_name" to "Den", "group_members" to listOf(hall, den))))
        row.performClick()
        all.performClick()
        assertEquals("another speaker is the master now", emptyList<String>(), calls)
        ShadowLooper.idleMainLooper()
        store.putLocal(EntityState(den, "playing", mapOf("friendly_name" to "Den", "group_members" to emptyList<String>())))
        row.performClick()
        assertEquals("alone again: Hall joins", listOf("""media_player.join {"entity_id":"$den","group_members":"$hall"}"""), calls)
    }

    @Test
    fun anotherPlayerCanManageTheGroup() {
        player("playing", "media_player.server", id = "media_player.server")
        val c = card(speakers.replace("\"expanded\"", "\"group_mgmt_entity\": \"media_player.server\", \"expanded\""))
        player("playing", "media_player.server", den, id = "media_player.server")
        ShadowLooper.idleMainLooper()
        assertTrue("its group's list and size", switchOf(named(c, "Den")).isOn)
        assertTrue(all(c).filterIsInstance<TextView>().any { it.text.toString() == "Den +1" })
        tap(named(c, "Hall"))
        assertEquals(listOf("""media_player.join {"entity_id":"media_player.server","group_members":"$hall"}"""), calls)
    }

    @Test
    fun theListSendsWhatIsPickedAndNothingForTheCurrentOne() {
        store.putLocal(EntityState(den, "playing", mapOf("friendly_name" to "Den", "source" to "TV")))
        val c = card(""""shortcuts": {"label": "Sources", "attribute": "source", "list": [{"type": "source", "id": "TV", "name": "Television", "icon": "mdi:television"}, {"type": "source", "id": "Radio", "name": "Radio"}]}""")
        val list = all(c).filterIsInstance<TextView>().first { it.text.toString() == "TV" }.parent as View
        tap(list)
        assertEquals("opening it sends nothing", emptyList<String>(), calls)
        activity.shownDropdown().dropdownRows()[0].performClick()
        assertEquals("the current one", emptyList<String>(), calls)
        tap(list)
        activity.shownDropdown().dropdownRows()[1].performClick()
        assertEquals(listOf("""media_player.select_source {"entity_id":"$den","source":"Radio"}"""), calls)
        assertEquals(0, moreInfo)
    }

    @Test
    fun theGroupButtonOpensAndClosesTheList() {
        val c = card(speakers.replace("true", "false"))
        fun open() = all(c).any { it.contentDescription == "Hall" && it.isShown }
        val before = c.height
        assertFalse(open())
        tap(named(c, "Speaker group"))
        assertTrue(open() && c.height > before + 100)
        player("playing", den, hall)
        ShadowLooper.idleMainLooper()
        assertTrue("it stays open as the player changes", open())
        tap(named(c, "Speaker group"))
        assertTrue(!open() && c.height == before)
        assertEquals(0, moreInfo)
    }

    @Test
    fun aTextGoesOutOnceAndIsWrittenNowhereElse() {
        ShadowLog.reset()
        val c = card(""""tts": {"platform": "alexa"}""")
        val field = all(c).filterIsInstance<EditText>().single()
        val send = named(c, "Send")
        tap(send)
        field.setText("   ")
        tap(send)
        assertEquals("an empty text isn't sent", emptyList<String>(), calls)
        field.setText("The spare key is under the pot")
        player("paused", title = "Another track")
        ShadowLooper.idleMainLooper()
        assertEquals("it stays while the player changes", "The spare key is under the pot", field.text.toString())
        tap(send)
        assertEquals(1, calls.size)
        assertEquals("The spare key is under the pot", JSONObject(calls[0].substringAfter(' ')).getString("message"))
        assertEquals("", field.text.toString())
        tap(send)
        assertEquals("once", 1, calls.size)
        assertTrue("not in the log", ShadowLog.getLogs().none { "spare key" in it.msg.orEmpty() || "spare key" in it.throwable?.toString().orEmpty() })
        assertEquals(0, moreInfo)
    }

    private val field get() = all(page).filterIsInstance<EditText>().single()

    /** Types on, as a keyboard does: at the end of what's there. */
    private fun type(words: String) {
        field.requestFocus()
        field.append(words)
    }

    private fun done() {
        field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        ShadowLooper.idleMainLooper()
    }

    /** Send alone sends: not the keyboard's Done, nor leaving the field. Both keep the text, and so does typing on after them. */
    @Test
    fun onlySendSendsTheText() {
        val c = card(""""tts": {"platform": "alexa"}""")
        type("Dinner is ready")
        done()
        assertEquals("Done keeps it", "Dinner is ready", field.text.toString())
        type(" at 8")
        field.clearFocus()
        ShadowLooper.idleMainLooper()
        assertEquals("so does leaving the field", "Dinner is ready at 8", field.text.toString())
        assertEquals(emptyList<String>(), calls)
        tap(named(c, "Send"))
        assertEquals("Dinner is ready at 8", JSONObject(calls.single().substringAfter(' ')).getString("message"))
    }

    /** What hides the card takes an unsent text with it, one that Done or leaving the field had kept too. */
    @Test
    fun anUnsentTextGoesWithTheCardAndNoOlderOneComesBack() {
        val c = card(""""tts": {"platform": "alexa"}""")
        val view = c.parent as View
        fun hideAndShow(what: View) = { what.visibility = View.GONE; ShadowLooper.idleMainLooper(); what.visibility = View.VISIBLE }
        val off = {
            val parent = c.parent as ViewGroup
            parent.removeView(c)
            ShadowLooper.idleMainLooper()
            parent.addView(c, 0)
        }
        for ((how, go) in listOf("another view" to hideAndShow(view), "a condition" to hideAndShow(c), "Home Assistant's page" to hideAndShow(page), "off the window" to off)) {
            // Still typing after a Done; then left alone after one.
            for (typing in listOf(true, false)) {
                type("Dinner is ready")
                done()
                if (typing) type(" at 8, not 7")
                go()
                ShadowLooper.idleMainLooper()
                assertEquals("$how, still typing: $typing", "", field.text.toString())
                tap(named(c, "Send"))
                assertEquals("$how: nothing to send", emptyList<String>(), calls)
            }
        }
    }

    /**
     * The screen turning off hides the window's root, which takes the focus off nothing in it; a card scrolled away isn't
     * hidden. So the text stays, in a field that's being typed in and in one that was left.
     */
    @Test
    @Config(sdk = [23, 34])
    fun anUnsentTextStaysWhileTheScreenIsOffOrTheCardIsScrolledAway() {
        card(""""tts": {"platform": "alexa"}""")
        val window = activity.window.decorView
        type("Dinner is ready")
        done()
        type(" at 8")
        for (typing in listOf(true, false)) {
            if (!typing) field.clearFocus()
            ShadowLooper.idleMainLooper()
            assertEquals(typing, field.isFocused)
            window.visibility = View.INVISIBLE
            ShadowLooper.idleMainLooper()
            assertFalse(field.isShown)
            assertEquals("the screen is off, still typing: $typing", "Dinner is ready at 8", field.text.toString())
            window.visibility = View.VISIBLE
            ShadowLooper.idleMainLooper()
            assertEquals("the screen is on, still typing: $typing", "Dinner is ready at 8", field.text.toString())
            assertEquals("the keyboard's field is still the one", typing, field.isFocused)
            page.scrollTo(0, 2000)
            ShadowLooper.idleMainLooper()
            page.scrollTo(0, 0)
            ShadowLooper.idleMainLooper()
            assertEquals("scrolled away, still typing: $typing", "Dinner is ready at 8", field.text.toString())
        }
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aPastedLineBreakIsTakenOut() {
        val c = card(""""tts": {"platform": "alexa"}""")
        val clips = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clips.setPrimaryClip(android.content.ClipData.newPlainText("text", "Dinner\r\nis ready\n"))
        field.requestFocus()
        field.onTextContextMenuItem(android.R.id.paste)
        assertEquals("as a browser's one-line input does", "Dinneris ready", field.text.toString())
        tap(named(c, "Send"))
        assertEquals("Dinneris ready", JSONObject(calls.single().substringAfter(' ')).getString("message"))
    }

    /** `hide_when_off` takes the shortcuts away while a finger is on one: letting go sends nothing. */
    @Test
    fun aShortcutThatGoesUnderTheFingerSendsNothing() {
        val hiding = lock.replace("{\"buttons\"", "{\"hide_when_off\": true, \"list\": [{\"type\": \"music\", \"id\": \"b\", \"name\": \"Later\"}], \"buttons\"")
        for (state in listOf("off", "unavailable")) for (name in listOf("Front door", "Shortcuts...")) {
            player("playing")
            val c = card(hiding)
            val v = named(c, name)
            val (x, y) = middle(v)
            val down = SystemClock.uptimeMillis()
            MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0).also { page.dispatchTouchEvent(it); it.recycle() }
            player(state)
            ShadowLooper.idleMainLooper()
            assertFalse(v.isShown)
            MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, x, y, 0).also { page.dispatchTouchEvent(it); it.recycle() }
            ShadowLooper.idleMainLooper()
            // And with the new state there but not drawn yet.
            player("playing")
            ShadowLooper.idleMainLooper()
            store.putLocal(EntityState(den, state, mapOf("friendly_name" to "Den")))
            v.performClick()
            ShadowLooper.idleMainLooper()
            assertEquals("$name, $state", emptyList<String>(), calls)
            assertTrue("no menu", org.robolectric.Shadows.shadowOf(activity.application).latestPopupWindow?.isShowing != true)
        }
    }

    /** The open list has its icons at the card's scale, 0.6 of its unit, 8 px from their names and in the names' color, the current one too. */
    @Test
    fun theListsIconsFollowTheCardsScale() {
        store.putLocal(EntityState(den, "playing", mapOf("friendly_name" to "Den", "source" to "TV")))
        val c = card(""""scale": 1.5, "shortcuts": {"attribute": "source", "list": [{"type": "source", "id": "TV", "name": "Television", "icon": "mdi:television"}, {"type": "source", "id": "Radio", "name": "Radio", "icon": "mdi:radio"}]}""")
        tap(named(c, "TV"))
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(listOf("mdi:television", "mdi:radio"), rows.map { (it.getChildAt(0) as MdiIconView).icon })
        for (row in rows) {
            val icon = row.getChildAt(0) as MdiIconView
            val name = row.getChildAt(1) as TextView
            assertEquals(36 to 36, icon.width to icon.height)
            assertEquals("${name.text}: the room between them", 8, name.left - icon.right)
            assertEquals("${name.text}: one color", name.currentTextColor, icon.tintColor)
        }
    }

    /** The player moves on while the menu is open: what's current is what it is at the pick (dropdown.js:29-31). */
    @Test
    fun theListsCurrentEntryIsTheOneAtThePick() {
        fun on(source: String) { store.putLocal(EntityState(den, "playing", mapOf("friendly_name" to "Den", "source" to source))); ShadowLooper.idleMainLooper() }
        on("TV")
        val c = card(""""shortcuts": {"attribute": "source", "list": [{"type": "source", "id": "TV", "name": "Television"}, {"type": "source", "id": "Radio", "name": "Radio"}]}""")
        tap(named(c, "TV"))
        val menu = activity.shownDropdown().dropdownRows()
        on("Radio")
        assertEquals("the button says so to TalkBack", "Radio", named(c, "Radio").contentDescription)
        menu[0].performClick()
        assertEquals("back to what it was", listOf("""media_player.select_source {"entity_id":"$den","source":"TV"}"""), calls)
        calls.clear()
        tap(named(c, "Radio"))
        val again = activity.shownDropdown().dropdownRows()
        on("TV")
        again[0].performClick()
        assertEquals("it's there already", emptyList<String>(), calls)
    }

    /** In a 150 px card a browser breaks between words only, and keeps the field at its `<input>`'s width. */
    @Test
    fun aNarrowCardBreaksBetweenWordsAndKeepsTheField() {
        player("playing", den, hall)
        val c = card(speakers.replace("\"Hall\"", "\"Conservatory\"") + """, "tts": {"platform": "alexa"}""", width = 150)
        val texts = all(c).filterIsInstance<TextView>().filter { it.isShown }
        fun lines(words: String) = texts.first { it.text.toString() == words }.let { t -> (0 until t.lineCount).map { t.text.substring(t.layout.getLineStart(it), t.layout.getLineEnd(it)).trim() } }
        assertEquals(listOf("GROUP", "MANAGEMENT"), lines("GROUP MANAGEMENT"))
        assertEquals(listOf("Conservatory"), lines("Conservatory"))
        assertEquals(listOf("GROUP", "ALL"), lines("GROUP ALL"))
        assertEquals(listOf("UNGROUP"), lines("UNGROUP"))
        assertEquals("172 px and its sides", 204, all(c).filterIsInstance<EditText>().single().width)
        assertEquals("Send is down to its padding", 11, named(c, "Send").width)
    }

    @Test
    fun hideWhenOffHidesAndTheRestStaysUsable() {
        player("off")
        val hidden = card(lock.replace("{\"buttons\"", "{\"hide_when_off\": true, \"buttons\""))
        assertTrue(all(hidden).none { it is TextView && it.text.toString() == "Front door" && it.isShown })
        tap(named(card(lock), "Music"))
        assertEquals(listOf("""media_player.play_media {"entity_id":"$den","media_content_type":"music","media_content_id":"a"}"""), calls)
    }
}
