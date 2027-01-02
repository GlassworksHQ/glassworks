/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleMediaCover
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.CoverFade
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.BubbleMedia
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.SnapshotFetch
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** Bubble Card 3.4.3's media player as a card (#3362): what each part does, and what a new track costs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class BubbleMediaPlayerTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val did = ArrayList<String>()
    private var answer: ((Boolean) -> Unit)? = null
    private val all = 1 + 4 + 8 + 16 + 32 + 128 + 256 + 4096 + 16384

    private fun put(state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState("media_player.tv", state, mapOf("friendly_name" to "TV", "supported_features" to all, "volume_level" to 0.4) + attrs))

    private val ctx = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> did += "$d.$s ${data!!.keys().asSequence().sorted().joinToString { "$it=${data.get(it)}" }}" },
        callServiceThen = { d, s, data, _, done -> did += "$d.$s ${data!!.keys().asSequence().sorted().joinToString { "$it=${data.get(it)}" }}"; answer = done },
        navigate = { did += "to $it" }, openMoreInfo = { did += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun build(more: String = "", width: Int = 400): BubbleCardView {
        val v = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "media-player", "entity": "media_player.tv" $more}""")))
        val page = object : FrameLayout(activity) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean { if (ev.actionMasked == MotionEvent.ACTION_DOWN) Attention.touched(); return super.dispatchTouchEvent(ev) }
        }
        activity.setContentView(page)
        page.addView(v, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT))
        lay(v)
        return v
    }

    private fun lay(v: View) {
        val page = v.parent as View
        page.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 960, 600)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun BubbleCardView.shows() = media!!.buttons.filter { it.value.visibility == View.VISIBLE }.keys.joinToString(" ")
    private fun BubbleCardView.press(name: String) { media!!.buttons.getValue(name).performClick() }
    /** Home Assistant says no, on the socket's own thread as it does. */
    private fun refuse() {
        val at = Thread.currentThread()
        Thread { check(Thread.currentThread() !== at); answer!!(false) }.apply { start(); join() }
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun took(): List<String> = did.toList().also { did.clear() }

    /** A finger down at ([x], [y]) on the page, along [to], and up. */
    private fun touch(v: View, x: Float, y: Float, vararg to: Pair<Float, Float>, up: Boolean = true) {
        val page = v.parent as View
        fun send(a: Int, px: Float, py: Float) = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), a, px, py, 0).let { page.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, x, y)
        for ((px, py) in to) send(MotionEvent.ACTION_MOVE, px, py)
        val (ex, ey) = to.lastOrNull() ?: (x to y)
        if (up) send(MotionEvent.ACTION_UP, ex, ey)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun at(v: View, inside: View): Pair<Float, Float> {
        val r = android.graphics.Rect(0, 0, inside.width, inside.height)
        (v.parent as ViewGroup).offsetDescendantRectToMyCoords(inside, r)
        return r.exactCenterX() to r.exactCenterY()
    }

    @Test fun eachButtonSendsItsCall() {
        val id = "entity_id=media_player.tv"
        put("playing")
        val v = build()
        assertEquals("power previous next volume play", v.shows())
        for (name in listOf("power", "previous", "next", "play")) v.press(name)
        assertEquals(listOf("turn_off", "media_previous_track", "media_next_track", "media_pause").map { "media_player.$it $id" }, took())
        put("paused"); lay(v)
        v.press("play")
        assertEquals(listOf("media_player.media_play $id"), took())
        put("off"); lay(v)
        assertEquals("power", v.shows())
        v.press("power")
        assertEquals(listOf("media_player.turn_on $id"), took())
        put("unavailable"); lay(v)
        assertEquals("", v.shows())
        assertEquals(0.5f, v.alpha, 0f)
    }

    @Test fun theIconOpensMoreInfoAndTheCardDoesNothing() {
        put("playing")
        val v = build()
        assertNull("no action of its own", v.buttonTarget)
        assertFalse("and no hold", v.iconTarget!!.isLongClickable)
        touch(v, at(v, v.iconTarget!!).first, at(v, v.iconTarget!!).second)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(listOf("info media_player.tv"), took())
        val set = build(""", "button_action": {"tap_action": {"action": "navigate", "navigation_path": "/tv"}}""")
        set.buttonTarget!!.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(listOf("to /tv"), took())
    }

    @Test fun theVolumeGoesOutOnceWhenTheFingerLifts() {
        put("playing")
        val v = build()
        v.press("volume"); lay(v)
        val slider = v.media!!.slider!!
        assertTrue(slider.isOpen)
        assertEquals("the rest is see-through", 0f, v.media!!.buttons.getValue("play").alpha, 0f)
        assertEquals("40 %", slider.track.number.text.replace("%", " %").replace("  ", " "))
        // From 8 + 36 + 8 to 400 - 52: 296 px.
        val (_, y) = at(v, slider.track)
        touch(v, 52f + 148, y, 52f + 200 to y, 52f + 222 to y)
        assertEquals(listOf("media_player.volume_set entity_id=media_player.tv, volume_level=0.75"), took())
        assertTrue("a touch on it keeps it open", slider.isOpen)
        assertEquals(75.0, slider.track.percentage, 0.5)
        refuse()
        assertEquals("refused: what Home Assistant has", 40.0, slider.track.percentage, 0.5)
        touch(v, 52f + 148, y)
        took()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BubbleSliderFrame.ANSWER_MS - 100))
        assertEquals(50.0, slider.track.percentage, 0.5)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals("no answer: the same", 40.0, slider.track.percentage, 0.5)
        // The card's `min_volume` and `max_volume` bound it.
        val bounded = build(""", "min_volume": 20, "max_volume": 60""")
        bounded.press("volume"); lay(bounded)
        touch(bounded, 52f + 148, y)
        assertEquals(listOf("media_player.volume_set entity_id=media_player.tv, volume_level=0.4"), took())
    }

    /** Where Home Assistant's page has them (Chromium, frontend 20261125.5, 484 px wide), and what an open slider hides. */
    @Test fun theOpenSliderStandsWhereBubblePutsIt() {
        put("playing"); store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        fun boxes(v: BubbleCardView) = v.media!!.slider!!.let { s -> (0 until 3).map { i -> s.getChildAt(i).let { listOf(it.left, it.top, it.width, it.height) } } }
        val rows = build(""", "card_layout": "large", "rows": 2, "sub_button": {"main": [{"entity": "switch.fan", "icon": "mdi:fan"}], "bottom": [{"entity": "switch.fan", "show_name": true}]}""", width = 484)
        assertEquals(120, rows.height)
        val layer = rows.subLayer!!
        val (end, bottom) = layer.views.values.toList()
        assertEquals("before the card's own buttons", listOf(214, 10, 36, 36), listOf(end.left, end.top, end.width, end.height))
        assertEquals("from edge to edge", listOf(8, 76, 468, 36), listOf(bottom.left, bottom.top, bottom.width, bottom.height))
        assertEquals(listOf(434, 7, 42, 42), rows.media!!.buttons.getValue("play").let { listOf(it.left, it.top, it.width, it.height) })
        rows.press("volume"); lay(rows)
        assertEquals(listOf(listOf(8, 7, 42, 42), listOf(58, 7, 368, 42), listOf(434, 7, 42, 42)), boxes(rows))
        assertEquals("the one at the end is hidden, the bottom one isn't", 0f to 1f, end.alpha to bottom.alpha)
        val one = build(""", "card_layout": "large"""", width = 484).also { it.press("volume"); lay(it) }
        assertEquals(listOf(listOf(8, 7, 42, 42), listOf(58, 7, 368, 42), listOf(434, 7, 42, 42)), boxes(one))
    }

    /** Where [v] stands on the card, in px from its start: its left edge and its right one. */
    private fun BubbleCardView.across(v: View) = at(this, v).first.let { (it - v.width / 2f).toInt() to (it + v.width / 2f).toInt() }

    @Test fun onANarrowCardTheButtonsStandAfterItsSubButtons() {
        put("playing")
        val round = """{"entity": "media_player.tv", "icon": "mdi:cog"}"""
        // `.bubble-sub-button-container`: 36 px each and 8 px between them, drawn 8 px before their place in the row.
        val v = build(""", "sub_button": [$round, $round]""", width = 200)
        fun subs(c: BubbleCardView) = c.subLayer!!.atEnd.map { c.across(it) }
        assertEquals(listOf(62 to 98, 106 to 142), subs(v))
        assertEquals("the row's 70 px, then theirs", 150 to 186, v.across(v.media!!.buttons.getValue("power")))
        val wide = build(""", "sub_button": [$round, $round]""", width = 400)
        assertEquals(listOf(92 to 128, 136 to 172), subs(wide))
        assertEquals(180 to 216, wide.across(wide.media!!.buttons.getValue("power")))
        // `.fixed-top .bubble-content-container { overflow: hidden }`: with some along the bottom, even the icon gives way.
        val pinned = build(""", "sub_button": {"main": [$round], "bottom": [$round]}""", width = 200)
        assertEquals(listOf(-8 to 28), subs(pinned))
        assertEquals(36 to 72, pinned.across(pinned.media!!.buttons.getValue("power")))
        assertTrue("and is cut", (pinned.iconTarget!!.parent as ViewGroup).clipToPadding)
    }

    @Test fun theNameAndTheSubButtonsMoveWithTheButtons() {
        val states = listOf("off", "idle", "playing", "off", "playing")
        fun now(state: String) = put(state, "media_title" to "Feeling Good", "media_artist" to "Nina Simone")
        for (more in listOf("", """, "sub_button": [{"entity": "media_player.tv", "icon": "mdi:cog"}]""")) {
            fun places(v: BubbleCardView): Map<String, Any> {
                val row = v.iconTarget!!.parent as ViewGroup
                return (0 until row.childCount).filter { row.getChildAt(it).visibility == View.VISIBLE }.associate { "part $it" to v.across(row.getChildAt(it)) } +
                    v.subLayer?.atEnd.orEmpty().mapIndexed { i, s -> "sub $i" to v.across(s) } +
                    v.media!!.buttons.filter { it.value.visibility == View.VISIBLE }.map { it.key to v.across(it.value) }
            }
            val built = states.map { now(it); places(build(more)) }
            now(states[0])
            val v = build(more)
            assertEquals("the buttons that come and go", 3, built.map { it.size }.toSet().size)
            for ((i, state) in states.withIndex()) { now(state); lay(v); assertEquals("$more $state", built[i], places(v)) }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun linesThatWrapStayInTheMiddle() {
        val long = "Concerto for Two Violins in D minor, BWV 1043: II. Largo ma non tanto"
        put("playing", "media_title" to long, "media_artist" to long)
        val v = build(""", "scrolling_effect": false""")
        val info = v.media!!.info
        // Two lines of 14 px each, with 2 px over and under both: taller than the card, which cuts them at both ends alike.
        assertEquals(64, info.height)
        assertEquals("the middle of a 50 px card", 25f, at(v, info).second, 0.5f)
    }

    @Test fun muteWaitsForTheTap() {
        put("playing")
        val v = build()
        v.press("volume"); lay(v)
        val mute = v.media!!.slider!!.getChildAt(0)
        val (x, y) = at(v, mute)
        touch(v, x, y, up = false)
        assertEquals("nothing as the finger comes down", emptyList<String>(), took())
        touch(v, x, y, x to y + 60)
        assertEquals("nor for a scroll", emptyList<String>(), took())
        mute.performClick()
        assertEquals(listOf("media_player.volume_mute entity_id=media_player.tv, is_volume_muted=true"), took())
        put("playing", "is_volume_muted" to true); lay(v)
        mute.performClick()
        assertEquals(listOf("media_player.volume_mute entity_id=media_player.tv, is_volume_muted=false"), took())
    }

    @Test fun theSliderClosesOnItsCrossAndOnATouchElsewhere() {
        put("playing")
        val v = build()
        assertNull("none until it's asked for", v.media!!.slider)
        v.press("volume"); v.press("volume")
        val slider = v.media!!.slider!!
        for (close in listOf<() -> Unit>({ slider.getChildAt(2).performClick() }, { touch(v, 800f, 500f) }, { touch(v, 3f, 3f) }, { put("off"); lay(v) })) {
            put("playing"); lay(v)
            v.press("volume"); lay(v)
            assertTrue(slider.isOpen)
            close()
            assertFalse(slider.isOpen)
            assertEquals(1f, v.media!!.buttons.getValue("play").alpha, 0f)
        }
        assertEquals("closing sends nothing", emptyList<String>(), took())
    }

    @Test fun anotherCardThatWakesThePageLeavesItOpen() {
        put("playing")
        val v = build()
        v.press("volume"); lay(v)
        Attention.here(); lay(v)
        assertTrue("nobody touched anything", v.media!!.slider!!.isOpen)
        touch(v, 800f, 500f)
        assertFalse(v.media!!.slider!!.isOpen)
    }

    @Test fun theNumberIsTheVolumeThereIs() {
        put("playing", "volume_level" to 0.8)
        val v = build(""", "max_volume": 50""")
        v.press("volume"); lay(v)
        val track = v.media!!.slider!!.track
        fun number() = track.number.text.filter { it.isDigit() }
        assertEquals("louder than the slider goes, and it says so", "80" to 100.0, number() to track.percentage)
        val (_, y) = at(v, track)
        touch(v, 52f + 148, y)
        assertEquals("25", number())
        refuse()
        assertEquals("80", number())
        put("playing", "volume_level" to 0.9); lay(v)
        assertEquals("90", number())
    }

    @Test fun aKeyOnTheSliderMovesItsNumberAndNothingTakesItBack() {
        put("playing")
        val v = build()
        v.press("volume"); lay(v)
        val track = v.media!!.slider!!.track
        fun number() = track.number.text.filter { it.isDigit() }
        fun key(action: Int) = android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_DPAD_RIGHT).let { if (action == android.view.KeyEvent.ACTION_DOWN) track.track.onKeyDown(it.keyCode, it) else track.track.onKeyUp(it.keyCode, it) }
        val (_, y) = at(v, track)
        touch(v, 52f + 148, y) // 50%, which nobody answers
        took()
        key(android.view.KeyEvent.ACTION_DOWN); key(android.view.KeyEvent.ACTION_DOWN)
        assertEquals("52", number())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BubbleSliderFrame.ANSWER_MS + 1_000))
        assertEquals("a key still down", "52", number())
        key(android.view.KeyEvent.ACTION_UP)
        assertEquals(listOf("media_player.volume_set entity_id=media_player.tv, volume_level=0.52"), took())
        key(android.view.KeyEvent.ACTION_DOWN); track.track.stopEditing()
        assertEquals("let go of: what Home Assistant has", "40", number())
    }

    @Test fun whatTheSliderHidesGetsItsOwnPlaceBackForTalkBack() {
        put("playing")
        val v = build(""", "sub_button": [{"icon": "mdi:cog", "tap_action": {"action": "none"}}, {"icon": "mdi:cog"}]""")
        fun read() = v.subLayer!!.atEnd.map { it.importantForAccessibility } + v.media!!.buttons.values.map { it.importantForAccessibility }
        val before = read()
        assertEquals("one that isn't a control", View.IMPORTANT_FOR_ACCESSIBILITY_NO, before[0])
        v.press("volume"); lay(v)
        assertEquals(setOf(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS), read().toSet())
        v.media!!.slider!!.close()
        assertEquals(before, read())
    }

    @Test fun aNewTrackIsOnlyDrawnAgain() {
        put("playing", "media_title" to "Feeling Good", "media_artist" to "Nina Simone")
        val v = build()
        fun lines() = v.media!!.info.let { i -> (0 until i.childCount).map { i.getChildAt(it) as BubbleTextLine } }
        assertEquals(listOf("Feeling Good", "Nina Simone"), lines().map { it.line })
        assertEquals("in the name's place", View.VISIBLE, v.media!!.info.visibility)
        assertEquals("two lines of 14 px, 2 px round each", 36, lines().let { it[1].bottom - it[0].top } + 4)
        assertFalse(v.isLayoutRequested)
        put("playing", "media_title" to "My Baby Just Cares for Me", "media_artist" to "Nina")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("My Baby Just Cares for Me", lines()[0].line)
        assertFalse("no layout for another title", v.isLayoutRequested)
        put("idle", "media_title" to "My Baby Just Cares for Me"); lay(v)
        assertEquals("idle: the name", View.GONE, v.media!!.info.visibility)
    }

    // ---- the cover

    private class Loads { val asked = ArrayList<Triple<String, SnapshotFetch, (Bitmap?) -> Unit>>(); var side = 0 }

    private fun art(color: Int, w: Int = 40, h: Int = 40) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun cover(loads: Loads, icon: CoverFade, card: FrameLayout): BubbleMediaCover {
        card.addView(icon, FrameLayout.LayoutParams(40, 40))
        activity.setContentView(card)
        return BubbleMediaCover(ctx, card, forceIcon = false, icon, behind = null, iconCss = 42f, fetchPicture = { url, request, side, done -> loads.side = side; loads.asked += Triple(url, request, done) })
            .apply { pictureOf = { it.attributes["entity_picture"] as String? } }
    }

    private fun BubbleMediaCover.play(url: String?, title: String, state: String = "playing") {
        val s = EntityState("media_player.tv", state, mapOf("entity_picture" to url, "media_title" to title))
        render(s, BubbleMedia(JSONObject(), s))
    }

    @Test fun aCoverIsNeverAnotherTracks() {
        val loads = Loads(); val icon = CoverFade(activity, 1f); val c = cover(loads, icon, FrameLayout(activity))
        c.play("/a", "A")
        assertEquals("small from the start", 168, loads.side)
        val red = art(Color.RED); loads.asked[0].third(red)
        assertSame(red, icon.cover)
        // B is asked for, then C before B arrives: B's picture is for nobody.
        c.play("/b", "B"); c.play("/c", "C")
        assertTrue("B's request is given up", loads.asked[1].second.cancelled)
        loads.asked[1].third(art(Color.GREEN))
        assertSame("still A's, for a moment", red, icon.cover)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BubbleMediaCover.STALE_MS + 50))
        assertNull("but not for longer", icon.cover)
        val blue = art(Color.BLUE); loads.asked[2].third(blue)
        assertSame(blue, icon.cover)
        // D's fails: C's goes.
        c.play("/d", "D"); loads.asked[3].third(null)
        assertNull(icon.cover)
        assertEquals("not asked for again at once", 4, loads.asked.size.also { c.play("/d", "D") })
        c.play("/e", "E"); loads.asked[4].third(art(Color.YELLOW))
        c.play(null, "E", "off")
        assertNull(icon.cover)
    }

    @Test fun aPictureThatComesAfterItsTitleIsShown() {
        val loads = Loads(); val icon = CoverFade(activity, 1f); val c = cover(loads, icon, FrameLayout(activity))
        fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        c.play("/a", "A"); val a = art(Color.RED); loads.asked[0].third(a)
        // B's title, still with A's picture, and then its own.
        c.play("/a", "B"); val again = art(Color.RED); loads.asked[1].third(again)
        assertSame(again, icon.cover)
        assertFalse("the same picture doesn't fade", icon.fading)
        c.play("/b", "B")
        assertEquals("/b", loads.asked.last().first)
        assertSame("what shows stays for a moment", again, icon.cover)
        val b = art(Color.BLUE); loads.asked[2].third(b)
        assertSame(b, icon.cover)
        assertFalse("nor does a picture that comes late", icon.fading)
        // Another address for a picture that is B's: it stays however long that takes.
        c.play("/b-large", "B"); wait(BubbleMediaCover.STALE_MS + 50)
        assertSame(b, icon.cover)
        // One that was another track's goes in time.
        c.play("/b-large", "C"); loads.asked.last().third(art(Color.BLUE)); c.play("/c", "C"); wait(BubbleMediaCover.STALE_MS + 50)
        assertNull(icon.cover)
        loads.asked.last().third(b)
        assertSame(b, icon.cover)
    }

    @Test fun aHiddenCardLoadsNothingUntilItShows() {
        val loads = Loads(); val icon = CoverFade(activity, 1f); val card = FrameLayout(activity); val c = cover(loads, icon, card)
        c.play("/a", "A"); loads.asked[0].third(art(Color.RED))
        card.visibility = View.GONE
        c.play("/b", "B"); c.play("/c", "C")
        assertEquals(listOf("/a"), loads.asked.map { it.first })
        assertNull("another track's doesn't wait to be seen", icon.cover)
        card.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(1, loads.asked.size)
        card.visibility = View.VISIBLE
        card.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("the last one, once", listOf("/a", "/c"), loads.asked.map { it.first })
    }

    @Test fun aWideCoverIsLargeEnoughForItsCircle() {
        val loads = Loads(); val icon = CoverFade(activity, 1f); val c = cover(loads, icon, FrameLayout(activity))
        c.play("/wide", "A"); loads.asked[0].third(art(Color.RED, 160, 80))
        assertEquals("as it came: the circle is 42 px", 160 to 80, icon.cover!!.let { it.width to it.height })
        c.play("/square", "B"); loads.asked[1].third(art(Color.RED, 160, 160))
        assertEquals("and never twice what it needs", 80 to 80, icon.cover!!.let { it.width to it.height })
    }

    @Test fun aCardOutOfItsWindowLoadsNothing() {
        val loads = Loads(); val icon = CoverFade(activity, 1f); val card = FrameLayout(activity); val c = cover(loads, icon, card)
        c.play("/a", "A")
        activity.setContentView(FrameLayout(activity))
        assertTrue(loads.asked[0].second.cancelled)
        c.play("/b", "B")
        assertEquals("nothing while it's away", 1, loads.asked.size)
        activity.setContentView(card)
        assertEquals("the one there is now, when it's back", "/b", loads.asked.last().first)
        assertEquals(2, loads.asked.size)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun theBlurredCoverIsAFewPixelsAndFaintAtItsEdges() {
        val b = BubbleMediaCover.blurred(art(Color.RED), 400f, 56f)
        assertEquals(50 to 7, b.width to b.height)
        fun alpha(x: Int, y: Int) = Color.alpha(b.getPixel(x, y)) / 255f
        // A 56 px box under a blur of 50 px: erf(28 / 50√2) of it is left in the middle, half of erf(56 / 50√2) at its edge.
        assertEquals(0.42f, alpha(25, 3), 0.03f)
        assertEquals(0.38f, alpha(25, 0), 0.03f)
        assertTrue("fainter towards the sides", alpha(0, 3) < alpha(25, 3) * 0.6f)
        assertEquals("its color stays", 255 to 0, Color.red(b.getPixel(25, 3)) to Color.blue(b.getPixel(25, 3)))
    }
}
