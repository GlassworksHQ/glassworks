/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.BarGauge
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.DatePickerDialog
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlButton
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TextButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.barColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What a press on a tile's feature may no longer do once something changed under it (#4133's review). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TilePressTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val opened = ArrayList<String>()
    private val entries = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val services = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private var connected = true
    private val session = testSession(
        store = store,
        haConfig = { JSONObject().put("version", "2026.12.0") },
        openMoreInfo = { opened += it },
        haConnected = { connected },
        callService = { d, s, data, _ -> calls += "$d.$s $data" },
        callServiceThen = { d, s, data, _, done -> calls += "$d.$s $data"; done(true) },
        callWs = { msg, done ->
            when (msg.optString("type")) {
                "config/entity_registry/get" -> entries += done
                "get_services" -> services += done
                else -> done(false, null, null)
            }
        },
    )
    private val page = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    @After
    fun tearDown() {
        HaCodeDialog.lastView = null
        HaCodeDialog.lastShown = null
    }

    private fun put(id: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, attributes.toMap()))
        idle()
    }

    private fun idle(ms: Long = 0) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun ctx() = testContext(activity, store, session = session)

    /** [card] on the page, under those already there. */
    private fun <T : View> add(card: T): T {
        page.addView(card, LinearLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (page.parent == null) activity.setContentView(FrameLayout(activity).apply { addView(page) })
        lay()
        return card
    }

    private fun lay() {
        idle()
        val root = page.parent as View
        root.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 900, 700)
        idle()
    }

    private fun tile(id: String, feature: String) =
        add(TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"$id","features":[$feature]}"""))))

    private fun press(v: View) {
        v.performClick()
        idle()
    }

    private fun text(tile: View, i: Int = 0) = all(tile).filterIsInstance<TextButtonGroup>().single().at(i)
    private fun icon(tile: View, i: Int) = all(tile).filterIsInstance<ButtonGroup>().single().getChildAt(i)

    private fun answer(waiting: MutableList<(Boolean, Any?, JSONObject?) -> Unit>, result: String?, error: String? = null) {
        waiting.removeAt(0)(result != null, result?.let(::JSONObject), error?.let { JSONObject().put("code", it) })
        idle()
    }

    private fun lock(state: String = "locked") = put("lock.a", state, "supported_features" to 1, "code_format" to "^\\d{4}$")
    private val hasCode = """{"options":{"lock":{"default_code":"1234"}}}"""

    /** Two taps on "Open door", which then waits for the lock's registry entry. */
    private fun askToOpen(tile: View) {
        press(text(tile))
        idle(500)
        press(text(tile))
        assertEquals("it still waits", emptyList<String>(), calls.filter { "open" in it })
    }

    @Test
    fun lockTakesBackAnOpenThatStillWaitsWhereverItIsPressed() {
        lock()
        val door = tile("lock.a", """{"type":"lock-open-door"}""")
        val buttons = tile("lock.a", """{"type":"lock-commands"}""")
        askToOpen(door)
        lock("unlocked")
        press(icon(buttons, 0))
        answer(entries, hasCode)
        assertEquals("the door doesn't open after Lock", emptyList<String>(), calls)
        answer(entries, hasCode)
        assertEquals(listOf("""lock.lock {"entity_id":"lock.a"}"""), calls)

        // Lock in an entities row, then in More Info.
        calls.clear()
        lock()
        val row = add(EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["lock.a"]}"""))))
        idle(2_500)
        askToOpen(door)
        lock("unlocked")
        press(all(row).first { it.isClickable && it.contentDescription?.toString()?.startsWith("Lock") == true })
        answer(entries, hasCode)
        assertEquals(emptyList<String>(), calls)
        answer(entries, hasCode)
        assertEquals(listOf("""lock.lock {"entity_id":"lock.a"}"""), calls)

        calls.clear()
        lock("unknown")
        idle(2_500)
        askToOpen(door)
        val sheet = MoreInfoSheet(ctx()) {}
        (page.parent as ViewGroup).addView(sheet)
        sheet.show("lock.a")
        lay()
        press(all(sheet).filterIsInstance<HaControlButton>().first { it.isShown && it.contentDescription == "Lock" })
        answer(entries, hasCode)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun anyCardsLockTakesBackAnOpenThatStillWaits() {
        lock()
        put("light.desk", "on")
        val door = tile("lock.a", """{"type":"lock-open-door"}""")
        fun card(json: String) = add(TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))))
        val others = listOf(
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","target":{"entity_id":["lock.b","lock.a"]}}}"""),
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","data":{"entity_id":"lock.a, lock.b"}}}"""),
            card("""{"type":"tile","entity":"lock.a","tap_action":{"action":"toggle"}}"""),
            // Anything but plain locks may mean this one too.
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","target":{"area_id":"hall"}}}"""),
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","target":{"entity_id":"lock.b","label_id":["doors"]}}}"""),
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","data":{"entity_id":"all"}}}"""),
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","target":{"entity_id":["lock.b","group.doors"]}}}"""),
            card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock"}}"""),
        )
        for ((i, other) in others.withIndex()) {
            lock()
            askToOpen(door)
            lock("unlocked")
            press(other)
            answer(entries, hasCode)
            assertEquals("card $i: ${calls.size}", 1, calls.size)
            assertTrue("card $i: $calls", calls.single().startsWith("lock.lock"))
            calls.clear()
            idle(2_500)
        }
        // Another lock's button takes nothing back.
        lock()
        askToOpen(door)
        press(card("""{"type":"tile","entity":"light.desk","tap_action":{"action":"perform-action","perform_action":"lock.lock","target":{"entity_id":"lock.b"}}}"""))
        answer(entries, hasCode)
        assertEquals(listOf("""lock.open {"entity_id":"lock.a"}"""), calls.filter { "open" in it })
    }

    @Test
    fun aDoorAsksAgainWhenItsTileWaited() {
        lock()
        val tile = tile("lock.a", """{"type":"lock-open-door"}""")
        val ask = text(tile).contentDescription
        for (waits in listOf<(Boolean) -> Unit>(tile::setViewHidden, tile::setCulled)) {
            press(text(tile))
            assertTrue("it asks", text(tile).contentDescription != ask)
            // Another view, the screen off or the screensaver, and back: the tile stays in the window all the while.
            waits(true)
            idle(600)
            waits(false)
            assertTrue(tile.isAttachedToWindow)
            assertEquals(ask, text(tile).contentDescription)
            press(text(tile))
            assertTrue("the first tap asks", entries.isEmpty() && calls.isEmpty())
            idle(6_000)
        }
    }

    @Test
    fun aDoorIsNotDoneWithoutAConnection() {
        put("lock.a", "locked", "supported_features" to 1)
        val tile = tile("lock.a", """{"type":"lock-open-door"}""")
        fun done() = all(tile).filterIsInstance<TextButtonGroup>().single().visibility == View.INVISIBLE
        fun open() {
            press(text(tile))
            idle(500)
            press(text(tile))
        }
        connected = false
        open()
        assertEquals("asked for, which shows why it can't", 1, calls.size)
        assertFalse(done())
        connected = true
        open()
        assertTrue(done())
    }

    private fun script(more: String = "") = put("script.goodnight", "off").let { tile("script.goodnight", """{"type":"button"$more}""") }

    @Test
    fun aRenamedScriptsFieldsAreThoseOfItsOwnName() {
        val tile = script()
        press(text(tile))
        answer(entries, """{"unique_id":"bedtime"}""")
        answer(services, """{"script":{"goodnight":{"fields":{}},"bedtime":{"fields":{"room":{"required":true}}}}}""")
        assertEquals(listOf("script.goodnight"), opened)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aScriptRunsOnlyByWhatItsFieldsAreNow() {
        val tile = script()
        fun pressWith(fields: String) {
            press(text(tile))
            answer(entries, """{"unique_id":"goodnight"}""")
            assertEquals("asked anew", 1, services.size)
            answer(services, """{"script":{"goodnight":{"fields":$fields}}}""")
        }
        pressWith("""{"room":{"required":false}}""")
        assertEquals(1, calls.size)
        idle(3_000)
        pressWith("""{"room":{"required":false},"level":{"required":true}}""")
        assertEquals("a field more since, and nothing fills it", 1, calls.size)
        assertEquals(listOf("script.goodnight"), opened)
    }

    @Test
    fun aScriptHomeAssistantDoesntListRunsAndOneThatCantBeReadDoesnt() {
        val tile = script()
        press(text(tile))
        answer(entries, null, "not_found")
        answer(services, """{"script":{}}""")
        assertEquals("as in Home Assistant", 1, calls.size)
        press(text(tile))
        answer(entries, null, "timeout")
        press(text(tile))
        answer(entries, null, "not_found")
        answer(services, null)
        assertEquals(1, calls.size)
        assertEquals(listOf("script.goodnight", "script.goodnight"), opened)
    }

    @Test
    fun aPresetThatChangesUnderTheFingerDoesntStart() {
        put("timer.tea", "idle")
        val tile = tile("timer.tea", """{"type":"timer-presets"}""")
        fun presets(list: String) {
            answer(entries, """{"options":{"timer":{"presets":$list}}}""")
            lay()
        }
        val entry = entries.single()
        presets("[60]")
        val b = text(tile)
        fun touch(action: Int) {
            MotionEvent.obtain(1000L, 1000L, action, b.width / 2f, b.height / 2f, 0).let { b.dispatchTouchEvent(it); it.recycle() }
            idle()
        }
        touch(MotionEvent.ACTION_DOWN)
        entries += entry
        presets("[300]")
        touch(MotionEvent.ACTION_UP)
        assertEquals(emptyList<String>(), calls)
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("""timer.start {"entity_id":"timer.tea","duration":300}"""), calls)
    }

    @Test
    fun aMowerThatCantDockOrStopAnyMoreIsntToldTo() {
        put("lawn_mower.a", "mowing", "supported_features" to 15)
        val tile = tile("lawn_mower.a", """{"type":"lawn-mower-commands","commands":["dock","stop"]}""")
        val (dock, stop) = icon(tile, 0) to icon(tile, 1)
        // The press comes before the tile is drawn again.
        store.putLocal(EntityState("lawn_mower.a", "mowing", mapOf("supported_features" to 1)))
        dock.performClick()
        stop.performClick()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun buttonsPastTheTileStayInSightOnceItsIconFits() {
        put("vacuum.a", "cleaning", "supported_features" to 0x3FFF)
        val config = """{"type":"tile","entity":"vacuum.a","features":[{"type":"vacuum-commands","commands":["start_pause","stop","clean_spot","locate","return_home"]}]}"""
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(config)))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(40, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        fun wide(px: Int) {
            idle()
            tile.layoutParams.width = px
            all(tile).forEach(View::forceLayout)
            tile.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            tile.layout(0, 0, px, tile.measuredHeight)
        }
        val group = all(tile).filterIsInstance<ButtonGroup>().single()
        fun past() = Rect(0, 0, 1, 1).also { tile.offsetDescendantRectToMyCoords(group.getChildAt(4), it) }.left >= tile.width
        fun cutBy() = generateSequence(group as View) { v -> (v.parent as? View)?.takeIf { v !== tile } }.filterIsInstance<ViewGroup>().filter { it.clipChildren }.map { it.javaClass.simpleName }.toList()
        for (px in listOf(40, 120, 40, 120)) {
            wide(px)
            assertTrue("$px: the last button is past the tile", past())
            assertTrue("$px", tile.contentSpills)
            assertEquals("$px: nothing cuts it", emptyList<String>(), cutBy())
        }
        wide(400)
        assertFalse(past())
        assertFalse(tile.contentSpills)
        assertTrue("it clips again", tile.clipChildren)
    }

    @Test
    fun thePickerStandsBesideItsButtonInAWindowThatStartsElsewhere() {
        val at = Rect(300, 200, 500, 242)
        fun panel(left: Int, top: Int): Rect {
            val layer = DatePickerDialog(ctx(), null, {}, anchor = at).Layer(wide = true)
            activity.setContentView(FrameLayout(activity).apply { addView(layer, FrameLayout.LayoutParams(900 - left, 640 - top).apply { leftMargin = left; topMargin = top }) })
            lay(layer.parent as View)
            val on = IntArray(2).also(layer.getChildAt(0)::getLocationOnScreen)
            return Rect(on[0], on[1], on[0] + layer.getChildAt(0).width, on[1] + layer.getChildAt(0).height)
        }
        val plain = panel(0, 0)
        assertEquals("centered on the button", at.centerX(), plain.centerX())
        assertEquals(plain, panel(30, 24))
    }

    private fun lay(root: View) {
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        root.layout(root.left, root.top, root.left + 900, root.top + 640)
    }

    @Test
    fun aGaugesSeeThroughColorHasAnEvenFainterTrack() {
        val gauge = BarGauge(ctx()).apply { layout(0, 0, 100, 42) }
        fun track(color: Int): Int {
            gauge.show(0.5, color)
            val b = Bitmap.createBitmap(100, 42, Bitmap.Config.ARGB_8888).also { gauge.draw(Canvas(it)) }
            return b.getPixel(80, 21)
        }
        assertEquals("nothing at all", 0, track(Color.TRANSPARENT))
        assertEquals(51f, Color.alpha(track(Color.RED)).toFloat(), 1f)
        assertEquals("a half of 20 %", 26f, Color.alpha(track(0x80FF0000.toInt())).toFloat(), 1f)
    }

    @Test
    fun aGaugesSeverityWrittenAsATextCountsForNothingAsInHomeAssistant() {
        // hui-bar-gauge-card-feature.ts: `typeof level === "number" && value >= level`. A segment's `from` has no such test.
        val c = ctx()
        assertNull(barColor(c, JSONObject("""{"severity":{"green":"0","red":"50"}}"""), 64.0))
        assertEquals(c.theme.color("success-color"), barColor(c, JSONObject("""{"severity":{"green":0,"red":"50"}}"""), 64.0))
        assertEquals(Color.GREEN, barColor(c, JSONObject("""{"segments":[{"from":"50","color":"#00ff00"}]}"""), 64.0))
    }

    @Test
    fun draggedTapsOnFeatureButtonsDoNotFire() {
        fun dragInside(v: View) {
            val w = v.width.toFloat()
            val y = v.height / 2f
            val x0 = (w * 0.1f).coerceAtLeast(1f)
            val x1 = (w * 0.9f).coerceAtMost(w - 1f)
            assertTrue("button wide enough to drag past touch slop: $w", x1 - x0 > 20f)
            MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, x0, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            MotionEvent.obtain(1000L, 1020L, MotionEvent.ACTION_MOVE, x1, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            MotionEvent.obtain(1000L, 1040L, MotionEvent.ACTION_UP, x1, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            idle()
        }

        put("media_player.tv", "playing", "supported_features" to 21181, "volume_level" to 0.5, "is_volume_muted" to false)
        val playback = tile("media_player.tv", """{"type":"media-player-playback","controls":["media_play_pause"]}""")
        dragInside(icon(playback, 0))
        assertEquals("drag on media-player-playback must not fire", emptyList<String>(), calls)

        val volSlider = tile("media_player.tv", """{"type":"media-player-volume-slider","show_mute_button":true}""")
        dragInside(icon(volSlider, 0))
        assertEquals("drag on media-player-volume-slider mute must not fire", emptyList<String>(), calls)

        put("vacuum.bot", "docked", "supported_features" to 0x3FFF)
        val vacuum = tile("vacuum.bot", """{"type":"vacuum-commands","commands":["start_pause"]}""")
        dragInside(icon(vacuum, 0))
        assertEquals("drag on vacuum-commands must not fire", emptyList<String>(), calls)

        put("alarm_control_panel.home", "triggered", "supported_features" to 3)
        val alarm = tile("alarm_control_panel.home", """{"type":"alarm-modes"}""")
        dragInside(icon(alarm, 0))
        assertEquals("drag on alarm-modes disarm must not fire", emptyList<String>(), calls)
        put("alarm_control_panel.home", "disarmed", "supported_features" to 3)
        lay()
        dragInside(all(alarm).filterIsInstance<HaControlSelect>().single().getChildAt(0))
        assertEquals("drag on alarm-modes select must not fire", emptyList<String>(), calls)

        try {
            HaDisplay.applyAreas(JSONArray("""[{"area_id":"den","name":"Den"}]"""))
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "light.desk").put("ai", "den"))))
            put("light.desk", "off")
            val area = add(AreaCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"area","area":"den","display_type":"compact","features":[{"type":"area-controls","controls":["light"]}]}"""))))
            dragInside(icon(area, 0))
            assertEquals("drag on area-controls must not fire", emptyList<String>(), calls)
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun staleVacuumAndMediaPlayerClicksDoNotFire() {
        put("vacuum.bot", "cleaning", "supported_features" to 0x3FFF)
        val vac = tile("vacuum.bot", """{"type":"vacuum-commands","commands":["start_pause","stop"]}""")
        val (startPause, stop) = icon(vac, 0) to icon(vac, 1)
        // State flips before the click lands: pause is no longer what start_pause would do, and stop is disabled when docked.
        store.putLocal(EntityState("vacuum.bot", "docked", mapOf("supported_features" to 0x3FFF)))
        startPause.performClick()
        stop.performClick()
        assertEquals("stale vacuum clicks must not fire", emptyList<String>(), calls)

        put("media_player.tv", "playing", "supported_features" to 21181, "volume_level" to 0.5, "is_volume_muted" to false)
        val playback = tile("media_player.tv", """{"type":"media-player-playback","controls":["power","media_play_pause"]}""")
        val (power, playPause) = icon(playback, 0) to icon(playback, 1)
        val slider = tile("media_player.tv", """{"type":"media-player-volume-slider","show_mute_button":true}""")
        val mute = icon(slider, 0)
        // Player goes unavailable before the clicks land.
        store.putLocal(EntityState("media_player.tv", "unavailable", mapOf("supported_features" to 21181)))
        power.performClick()
        playPause.performClick()
        mute.performClick()
        assertEquals("stale media-player clicks must not fire", emptyList<String>(), calls)
    }
}
