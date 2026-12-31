/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** "Media players", Home Assistant's dialog that groups speakers (`dialog-join-media-players.ts`, #4416). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupSpeakersDialogTest {
    private var activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val answers = ArrayDeque<(ServiceCallOutcome, JSONObject?) -> Unit>()
    private val followed = ArrayList<Set<String>>()
    private var following = 0
    private val opened = ArrayList<String>()
    private var version = "2026.12.2"
    private val session = testSession(
        store = store, haConfig = { JSONObject().put("version", version) }, openMoreInfo = { opened += it },
        callServiceWithError = { d, s, data, target, done -> calls += "$d.$s ${target!!["entity_id"]} ${data!!.optJSONArray("group_members") ?: ""}".trim(); answers += done },
        followWhile = { ids -> followed += ids; following++; { following-- } },
    )

    @Before fun home() {
        MdiIcons.init(activity)
        MdiIcons.catalogSize()
        HaDisplay.applyDevices(JSONArray("""[{"id":"a1","name":"One SL"},{"id":"a2","name":"Move"},{"id":"a3","name":"Den speaker"}]"""))
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"kitchen","name":"Kitchen"},{"area_id":"bath","name":"Bathroom"}]"""))
        registry()
        speaker("media_player.kitchen", "playing", "group_members" to listOf("media_player.kitchen", "media_player.bath", "media_player.elsewhere"))
        speaker("media_player.bath", "paused")
        speaker("media_player.den", "idle")
        speaker("media_player.tv", "idle")
        speaker("media_player.old", "idle", features = 4)
        store.putLocal(EntityState("sensor.kitchen", "1", mapOf("supported_features" to GROUPING)))
    }

    @After fun close() {
        ShadowDialog.getShownDialogs().forEach { runCatching { it.dismiss() } }
        HaDisplay.reset()
    }

    /** Home Assistant's registry comes, with [more] in it. */
    private fun registry(vararg more: JSONObject) {
        val entities = listOf(
            entity("media_player.kitchen", "sonos", "Kitchen", "a1", "kitchen"), entity("media_player.bath", "sonos", "Bath speaker", "a2", "bath").put("np", "device"),
            entity("media_player.den", "sonos", null, "a3", null), entity("media_player.tv", "cast", "TV", null, null),
            entity("media_player.old", "sonos", "Old one", null, null), entity("media_player.gone", "sonos", "Gone", null, null), entity("sensor.kitchen", "sonos", "Level", null, null),
        )
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(entities + more)))
        store.renotifyAll()
        idle()
    }

    private fun entity(id: String, platform: String, name: String?, device: String?, area: String?) =
        JSONObject().put("ei", id).put("pl", platform).apply { name?.let { put("en", it) }; device?.let { put("di", it) }; area?.let { put("ai", it) } }

    private fun speaker(id: String, state: String, vararg more: Pair<String, Any?>, features: Int = GROUPING) {
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to id, "supported_features" to features) + more))
        idle()
    }

    private fun idle() = ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private val isOpen get() = GroupSpeakersDialog.lastShown?.isShowing == true
    private fun open(id: String = "media_player.kitchen", dark: Boolean = true): GroupSpeakersDialog.Speakers {
        GroupSpeakersDialog.show(testContext(activity, store, session = session, theme = ThemeResolver.resolve(ThemeCatalog(), dark)), id)
        idle()
        assertTrue(isOpen)
        return GroupSpeakersDialog.lastView!!
    }

    private fun GroupSpeakersDialog.Speakers.on() = rows.filter { it.value.switch.isOn }.keys.map { it.substringAfter('.') }
    private fun answer(outcome: ServiceCallOutcome = ServiceCallOutcome.ACCEPTED, words: String? = null) {
        answers.removeFirst()(outcome, words?.let { JSONObject().put("message", it) })
        idle()
    }

    @Test fun itListsTheSpeakersThatCanPlayAlong() {
        val d = open()
        assertEquals("this one first, then its integration's that can be grouped", listOf("kitchen", "bath", "den"), d.rows.keys.map { it.substringAfter('.') })
        assertEquals("on as the group is", listOf("kitchen", "bath"), d.on())
        assertFalse("this one stays in it", d.rows.getValue("media_player.kitchen").switch.isEnabled)
        assertEquals(listOf("Kitchen", "Bath speaker", "Den speaker"), d.rows.values.map { it.name.text.toString() })
        assertEquals(listOf("Kitchen", "Bathroom ▸ Move", ""), d.rows.values.map { it.place.text.toString() })
        assertEquals("a name without a place is alone", View.GONE, d.rows.getValue("media_player.den").place.visibility)
        assertEquals("the dashboard may not show them", setOf("kitchen", "bath", "den", "old", "gone").map { "media_player.$it" }.toSet(), followed.single())
    }

    /** Device px at 1.5, as Home Assistant's dialog has them on an emulator: the "▸" comes from a font that reaches further. */
    @Test @Config(sdk = [27, 34]) fun aLineWithAnArrowIsAsTallAsHomeAssistants() {
        val rows = open().rows
        assertEquals(28, rows.getValue("media_player.kitchen").place.height)
        assertEquals("Bathroom ▸ Move", rows.getValue("media_player.bath").place.text.toString())
        assertEquals(30, rows.getValue("media_player.bath").place.height)
    }

    @Test @Config(qualifiers = "w1080dp-h900dp-384dpi")
    fun theSpaceBetweenSpeakersDoesNotLoseTheFractionAtEachRow() {
        val rows = open().rows.values.toList()
        val dp = activity.resources.displayMetrics.density
        val list = rows.first().parent as ViewGroup
        val above = (list.layoutParams as ViewGroup.MarginLayoutParams).topMargin
        // 68 px before the divider, 24 px above the first name and 16 px between rows.
        var space = above
        for ((index, row) in rows.withIndex()) {
            space += row.paddingTop
            assertEquals(Math.round((92 + 16 * index) * dp) - Math.round(68 * dp), space)
            space += row.paddingBottom
        }
    }

    /** 681.5 px from the top is 682 on Home Assistant's page: Android's center would be 681. */
    @Test fun theHalfPixelOfTheMiddleGoesDown() {
        val d = open()
        for (more in 0..1) {
            val w = d.panel.width + 210 + more
            val h = d.panel.height + 340 + more
            d.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            d.layout(0, 0, w, h)
            assertEquals((w - d.panel.width + 1) / 2 to (h - d.panel.height + 1) / 2, d.panel.left to d.panel.top)
        }
    }

    @Test fun aSpeakerOutsideTheRegistryIsAlone() {
        speaker("media_player.new", "idle")
        assertEquals(setOf("media_player.new"), open("media_player.new").rows.keys)
    }

    @Test fun applyJoinsThenTakesOutWhoLeft() {
        val d = open()
        d.rows.getValue("media_player.den").switch.performClick()
        d.rows.getValue("media_player.bath").switch.performClick()
        d.apply.performClick()
        assertEquals("who has no row stays in it", listOf("""media_player.join media_player.kitchen ["media_player.elsewhere","media_player.den"]"""), calls)
        assertFalse("once", d.apply.isEnabled)
        assertTrue(isOpen)
        answer()
        assertEquals("media_player.unjoin media_player.bath", calls.last())
        assertTrue("until it's out too", isOpen)
        answer()
        assertFalse(isOpen)
        assertEquals(2, calls.size)
        assertEquals("nothing is followed any more", 0, following)
    }

    @Test fun aTapAfterApplyCannotRemoveAnotherSpeaker() {
        val d = open()
        d.rows.getValue("media_player.den").switch.performClick()
        d.apply.performClick()
        d.rows.getValue("media_player.bath").switch.performClick()
        answer()
        assertEquals(listOf("""media_player.join media_player.kitchen ["media_player.bath","media_player.elsewhere","media_player.den"]"""), calls)
        assertFalse(isOpen)
    }

    @Test fun switchesAndSelectAllWaitForTheLastReplyAndReturnOnFailure() {
        val d = open()
        d.rows.getValue("media_player.bath").switch.performClick()
        d.apply.performClick()
        d.selectAll.performClick()
        d.apply.performClick()
        assertEquals(1, calls.size)
        assertFalse(d.selectAll.isEnabled)
        speaker("media_player.gone", "idle")
        idle()
        assertTrue(d.rows.values.none { it.switch.isEnabled })
        answer()
        assertEquals("media_player.unjoin media_player.bath", calls.last())
        assertFalse(d.rows.getValue("media_player.den").switch.isEnabled)
        answer(ServiceCallOutcome.REFUSED, "Try again")
        assertTrue(d.selectAll.isEnabled && d.apply.isEnabled)
        assertTrue(d.rows.getValue("media_player.den").switch.isEnabled)
        assertFalse(d.rows.getValue("media_player.kitchen").switch.isEnabled)
        assertEquals(listOf("kitchen"), d.on())
    }

    @Test fun aLateDepartureFailureCannotReopenEditingDuringARetry() {
        speaker("media_player.kitchen", "playing", "group_members" to listOf("media_player.bath", "media_player.den"))
        val d = open()
        d.rows.getValue("media_player.den").switch.performClick()
        d.rows.getValue("media_player.bath").switch.performClick()
        d.apply.performClick()
        answer()
        assertEquals(listOf("media_player.unjoin media_player.bath", "media_player.unjoin media_player.den"), calls.drop(1))
        answer(ServiceCallOutcome.REFUSED, "Try again")
        d.apply.performClick()
        answer(ServiceCallOutcome.REFUSED, "Late failure")
        assertFalse(d.apply.isEnabled)
        assertEquals(View.GONE, d.error.visibility)
        answer(ServiceCallOutcome.REFUSED, "Retry failed")
        assertTrue(d.apply.isEnabled)
        assertEquals("Retry failed", d.error.contentDescription)
    }

    @Test fun aRefusalWithoutWordsUsesHomeAssistantsTranslationSinceJanuary() {
        version = "2027.1.0b0"
        val d = open()
        try {
            HaText.install("de", mapOf("ui.errors.supervisor.unknown_error" to "Unbekannter Fehler"))
            d.rows.getValue("media_player.bath").switch.performClick()
            d.apply.performClick()
            answers.removeFirst()(ServiceCallOutcome.REFUSED, JSONObject().put("message", 123))
            idle()
            assertEquals("Unbekannter Fehler", d.error.contentDescription)
            for (body in listOf("Try again", JSONObject().put("message", "Try again"))) {
                d.apply.performClick()
                answers.removeFirst()(ServiceCallOutcome.REFUSED, JSONObject().put("body", body).put("message", "Other"))
                idle()
                assertEquals("Try again", d.error.contentDescription)
            }
            d.apply.performClick()
            answer(ServiceCallOutcome.REFUSED, "Busy")
            assertEquals("Busy", d.error.contentDescription)
        } finally {
            HaText.reset()
        }
    }

    @Test fun aRefusedJoinTakesNobodyOut() {
        val d = open()
        d.rows.getValue("media_player.bath").switch.performClick()
        d.apply.performClick()
        answer(ServiceCallOutcome.REFUSED, "Not now")
        assertEquals("no unjoin", 1, calls.size)
        assertTrue(isOpen)
        assertEquals(View.VISIBLE, d.error.visibility)
        assertEquals("Not now", d.error.contentDescription)
        assertTrue("and it can be tried again", d.apply.isEnabled)
        d.apply.performClick()
        assertEquals("the words go meanwhile", View.GONE, d.error.visibility)
        answer(ServiceCallOutcome.UNKNOWN)
        assertEquals(HaText.ui("ui.notification_toast.connection_lost"), d.error.contentDescription)
        assertEquals(2, calls.size)
    }

    @Test fun closedBeforeTheAnswerNothingMoreIsSent() {
        val d = open()
        d.rows.getValue("media_player.bath").switch.performClick()
        d.apply.performClick()
        d.cancel.performClick()
        idle()
        assertFalse(isOpen)
        answer()
        assertEquals(1, calls.size)
    }

    @Test fun selectAllAndClosingInAnyWay() {
        val ways = mapOf<String, (GroupSpeakersDialog.Speakers) -> Unit>(
            "Cancel" to { it.cancel.performClick() }, "the close button" to { it.closeButton.performClick() }, "the scrim" to { it.performClick() },
            "Back" to { d -> for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) d.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_BACK)) },
            "its window gone" to { GroupSpeakersDialog.lastShown!!.dismiss() },
        )
        for ((how, way) in ways) {
            val d = open()
            d.selectAll.performClick()
            assertEquals(listOf("kitchen", "bath", "den"), d.on())
            way(d)
            idle()
            assertFalse("$how closes it", isOpen)
            assertEquals("$how sends nothing", emptyList<String>(), calls)
            assertEquals(how, 0, following)
        }
    }

    @Test fun theStatesChangeNamesAndIconsAndNoSwitch() {
        val d = open()
        speaker("media_player.kitchen", "unavailable", "group_members" to listOf("media_player.kitchen", "media_player.den"))
        speaker("media_player.bath", "playing")
        assertEquals("as they were", listOf("kitchen", "bath"), d.on())
        assertEquals("one that's unavailable keeps its row", 3, d.rows.size)
        store.applyCompressedEvent(JSONObject("""{"r":["media_player.bath"]}"""))
        idle()
        assertEquals("one that's gone doesn't", listOf("kitchen", "den"), d.rows.keys.map { it.substringAfter('.') })
        speaker("media_player.gone", "idle")
        assertEquals("one that comes gets one", listOf("kitchen", "den", "gone"), d.rows.keys.map { it.substringAfter('.') })
        d.apply.performClick()
        assertEquals("but was on, so it's in the call", """media_player.join media_player.kitchen ["media_player.bath","media_player.elsewhere"]""", calls.single())
    }

    /** Just after a start: the dialog is there before Home Assistant's registry is. */
    @Test fun theRegistryMayComeLater() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()))
        val d = open()
        assertEquals(setOf("media_player.kitchen"), d.rows.keys)
        registry()
        assertEquals("they come", listOf("kitchen", "bath", "den"), d.rows.keys.map { it.substringAfter('.') })
        assertEquals("on as the group is", listOf("kitchen", "bath"), d.on())
        assertEquals("followed from then on, and nothing twice", 1, following)
        assertTrue("media_player.den" in followed.last())
        registry(entity("media_player.new", "sonos", "New one", null, null))
        speaker("media_player.new", "idle")
        assertEquals("one that's added while it's open", listOf("kitchen", "bath", "den", "new"), d.rows.keys.map { it.substringAfter('.') })
        d.cancel.performClick()
        idle()
        assertEquals(0, following)
    }

    @Test fun selectAllTakesNobodyOutForBeingLate() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()))
        val d = open()
        d.selectAll.performClick()
        d.apply.performClick()
        answer()
        assertEquals("before the registry: the group as it is, and no unjoin", listOf("""media_player.join media_player.kitchen ["media_player.bath","media_player.elsewhere"]"""), calls)
        assertFalse(isOpen)
        calls.clear()
        registry()
        store.applyCompressedEvent(JSONObject("""{"r":["media_player.bath"]}"""))
        idle()
        val e = open()
        e.selectAll.performClick()
        e.apply.performClick()
        assertEquals("a member whose state isn't in yet stays; one of another integration goes, as in Home Assistant", """media_player.join media_player.kitchen ["media_player.den","media_player.bath"]""", calls.single())
    }

    /** `--ha-switch-min-touch-size`, 40 px: 8 px over and under the switch, also in a row that's no taller than it. */
    @Test fun aTapBesideTheSwitchIsItsOwn() {
        val d = open()
        val switch = d.rows.getValue("media_player.den").switch
        val at = android.graphics.Rect(0, 0, switch.width, switch.height).also { d.offsetDescendantRectToMyCoords(switch, it) }
        fun tap(y: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(now, now, a, at.exactCenterX(), y.toFloat(), 0).let { d.dispatchTouchEvent(it); it.recycle() }
            idle()
        }
        val reach = Math.round(8 * activity.resources.displayMetrics.density)
        for ((y, on) in listOf(at.top - reach to true, at.bottom + reach - 1 to false, at.centerY() to true)) {
            tap(y)
            assertEquals("$y", on, switch.isOn)
        }
        tap(at.bottom + reach + 2)
        assertTrue("no further", switch.isOn)
        assertTrue(isOpen)
    }

    private fun join(on: View): View {
        val named = all(on).filter { it.contentDescription != null }
        return named.singleOrNull { it.hasOnClickListeners() && it.contentDescription.toString() == HaText.ui("ui.card.media_player.join") } ?: error("no Join in ${named.map { it.contentDescription }}")
    }

    @Test fun moreInfoAndTheMediaCardOpenIt() {
        val sheet = MoreInfoSheet(testContext(activity, store, session = session, viewIndex = -1)) {}
        activity.setContentView(sheet)
        sheet.show("media_player.kitchen")
        idle()
        val card = MediaControlCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject("""{"type":"media-control","entity":"media_player.kitchen"}""")))
        join(sheet).performClick()
        idle()
        assertTrue(isOpen)
        GroupSpeakersDialog.lastView!!.cancel.performClick()
        idle()
        // The card shows its buttons for a player that has controls: here pause and play.
        speaker("media_player.kitchen", "playing", features = GROUPING or 1 or 16384)
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(700, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        join(card).performClick()
        idle()
        assertTrue(isOpen)
        assertEquals("no way round by More Info", emptyList<String>(), opened)
    }

    @Test fun cancelButtonDrawsKeyboardFocusRingOutsidePillButNotInTouchMode() {
        val d = open(dark = true)
        val cancel = d.cancel
        val footer = cancel.parent as ViewGroup
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val surface = theme.color("card-background-color")
        val ring = theme.color("ha-color-focus")
        val beforeW = cancel.width
        val beforeH = cancel.height

        fun renderPanel(): Bitmap = Bitmap.createBitmap(d.panel.width, d.panel.height, Bitmap.Config.ARGB_8888).apply {
            d.panel.draw(Canvas(this))
        }
        val baseX = footer.left
        val baseY = footer.top

        // 1. Keyboard focus (not in touch mode): ring drawn outside pill, fill untinted, size unchanged.
        cancel.setDropdownTouchMode(tap = false)
        assertTrue(cancel.requestFocus())
        assertTrue(cancel.isFocused && !cancel.isInTouchMode)
        assertEquals("focus does not change pill width", beforeW, cancel.width)
        assertEquals("focus does not change pill height", beforeH, cancel.height)

        val focusedBmp = renderPanel()
        assertEquals("pill interior stays untinted on focus", surface, focusedBmp.getPixel(baseX + cancel.left + cancel.paddingLeft / 2, baseY + cancel.top + cancel.height / 2))
        // At 1.5x (hdpi): 2 CSS px gap (dy=1..3) and 2 CSS px solid ring (dy=4..6) outside the pill.
        for (dy in 1..7) {
            val expected = if (dy in 4..6) ring else surface
            assertEquals("top offset $dy", expected, focusedBmp.getPixel(baseX + cancel.left + cancel.width / 2, baseY + cancel.top - dy))
            assertEquals("bottom offset $dy", expected, focusedBmp.getPixel(baseX + cancel.left + cancel.width / 2, baseY + cancel.bottom - 1 + dy))
        }
        focusedBmp.recycle()

        // 2. Hover and press still work on the quiet button while keyboard-focused.
        cancel.isHovered = true
        idle()
        val hoverBmp = renderPanel()
        assertEquals("hover fill", theme.color("ha-color-fill-primary-quiet-hover"), hoverBmp.getPixel(baseX + cancel.left + cancel.paddingLeft / 2, baseY + cancel.top + cancel.height / 2))
        assertEquals("ring stays visible while hovered", ring, hoverBmp.getPixel(baseX + cancel.left + cancel.width / 2, baseY + cancel.top - 5))
        hoverBmp.recycle()

        cancel.isPressed = true
        idle()
        val pressBmp = renderPanel()
        assertEquals("press fill", theme.color("ha-color-fill-primary-quiet-active"), pressBmp.getPixel(baseX + cancel.left + cancel.paddingLeft / 2, baseY + cancel.top + cancel.height / 2))
        pressBmp.recycle()
        cancel.isPressed = false
        cancel.isHovered = false
        idle()

        // 3. Touch mode: even if focused, no focus ring draws (never on a touch wall panel).
        fun View.switchTouchMode(tap: Boolean) {
            setDropdownTouchMode(tap)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                viewTreeObserver,
                "dispatchOnTouchModeChanged",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, tap),
            )
        }
        cancel.isFocusableInTouchMode = true
        cancel.switchTouchMode(true)
        assertTrue(cancel.isFocused && cancel.isInTouchMode)
        val touchBmp = renderPanel()
        for (dy in 1..7) {
            assertEquals("touch mode draws no ring at offset $dy", surface, touchBmp.getPixel(baseX + cancel.left + cancel.width / 2, baseY + cancel.top - dy))
        }
        touchBmp.recycle()

        // 4. Leaving focus removes the ring even back in keyboard mode.
        cancel.switchTouchMode(false)
        assertTrue(d.apply.requestFocus())
        assertFalse(cancel.isFocused)
        val blurBmp = renderPanel()
        for (dy in 1..7) {
            assertEquals("unfocused draws no ring at offset $dy", surface, blurBmp.getPixel(baseX + cancel.left + cancel.width / 2, baseY + cancel.top - dy))
        }
        blurBmp.recycle()
    }

    /** For the PR and beside Home Assistant's own, only with `-PvitroMockupDir=<dir>`. */
    @Test fun pictures() {
        val dir = System.getProperty("vitro.mockupDir")
        assumeTrue(dir != null)
        for ((name, qualifiers) in listOf("s1" to "w960dp-h480dp-land-hdpi", "big" to "w1200dp-h900dp-land-mdpi", "tall" to "w411dp-h800dp-port-xhdpi")) for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val d = open(dark = dark)
            val bitmap = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
            d.draw(Canvas(bitmap))
            File(dir!!, "speakers-$name-${if (dark) "dark" else "light"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            d.cancel.performClick()
            idle()
        }
    }

    private companion object {
        const val GROUPING = 524288
    }
}
