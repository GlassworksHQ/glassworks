package dev.glassworks.notifications

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Language
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shards.RunningShard
import dev.glassworks.shards.ShardCatalog
import dev.glassworks.shards.ShardOverlays
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardServices
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.ActionReport
import dev.glassworks.notifications.Sound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import dev.glassworks.KioskPrefs
import dev.glassworks.testing.EndsScreens
import dev.glassworks.theme.Themes
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.OverlayStage
import org.junit.Rule
import java.time.Duration
import java.util.concurrent.CompletableFuture
import dev.glassworks.ui.LightInPlace

/** The overlay sends taps back to the hub, opens and closes full-screen views, and handles Back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class NotificationOverlayTest {
    @get:Rule val lightInPlace = LightInPlace()
    @get:Rule val screens = EndsScreens()
    @get:Rule val frames = FreshFrames()
    private val hub = NotificationsHub()
    private val reports = mutableListOf<ActionReport>()
    private val pages = mutableListOf<String?>()
    private val center = NotificationCenter(
        NotificationStore({ 0L }),
        object : NotificationOutputs {
            override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                hub.publish(NotificationsHub.State(cards, page, list))
            override fun wake(overNight: Boolean) {}
            override fun play(sound: Sound, critical: Boolean) {}
        },
        { reports += it }, { false }, { "http://homeassistant.local:8123" }, { 0L }, { _, _ -> CompletableFuture<Unit>() },
    ).also { hub.attach(it) }

    @org.junit.After fun tearDown() = Language.reset()

    /** The overlay's clock. The store's stays at 0, so a view with a timeout of 90 s ends at 90 000. */
    private var t = 0L

    /** Hands a change to the main thread, as the apps do, instead of drawing it at once. */
    private var drawLater = false

    private val overlay = Mockup.show(FrameLayout(Mockup.activity())).let { root ->
        NotificationOverlay(root.context, hub, images = null, now = { t }).also {
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            // Robolectric's window stays GONE; a resumed activity's window on the panel is VISIBLE (the screen on).
            it.dispatchWindowVisibilityChanged(View.VISIBLE)
            it.onPage = { url -> pages += url }
            hub.addListener { s -> if (drawLater) it.post { it.update(s) } else it.update(s) }
        }
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun click(text: String) {
        Mockup.layout(overlay.rootView)
        views(overlay).filterIsInstance<TextView>().first { it.text.toString() == text && it.isShown }.performClick()
        Mockup.idle()
    }

    /** "Show all" had the focus as the alert came over it: Enter is for the alert's own button then. */
    @Test
    fun aKeyboardIsAtTheAlertsButtonAndNotBehindIt() {
        center.handle("One", "First", "{}")
        center.handle("Two", "Second", "{}")
        Mockup.layout(overlay.rootView)
        fun label(text: String) = views(overlay).filterIsInstance<TextView>().first { it.isShown && it.text.toString().trim(' ', '·') == text }
        val showAll = generateSequence(label("Show all") as View) { it.parent as? View }.first { it.isFocusable }
        assertTrue(showAll.requestFocus())
        center.handle("Water in the cellar", "Alarm", """{"priority":"critical"}""")
        Mockup.layout(overlay.rootView)
        Mockup.idle()
        overlay.requestFocus()
        assertTrue("the focus is on ${overlay.findFocus()}", label("Dismiss").isFocused)
        val stops = ArrayList<View>().also { overlay.addFocusables(it, View.FOCUS_FORWARD) }
        assertEquals("nothing else can be reached", listOf<View>(label("Dismiss")), stops)
        click("Dismiss")
        assertTrue("the cards are back in reach", ArrayList<View>().also { overlay.addFocusables(it, View.FOCUS_FORWARD) }.contains(showAll))
    }

    @Test
    fun aButtonReportsAndCloses() {
        center.handle("Someone is at the door", "Doorbell", """{"tag":"doorbell","actions":[{"action":"open_gate","title":"Open the gate"}]}""")
        click("Open the gate")
        assertEquals(listOf("open_gate" to "doorbell"), reports.map { it.action to it.tag })
        assertTrue(hub.state.cards.isEmpty())
    }

    /** The color a label is written in, now. */
    private fun ink(text: String): Int {
        Mockup.layout(overlay.rootView)
        return views(overlay).filterIsInstance<TextView>().first { it.isShown && (it.text.toString() == text || it.text.toString().equals(text, ignoreCase = true)) }.currentTextColor
    }

    @Test
    fun everythingFollowsTheTheme() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val before = prefs.overlayTheme
        try {
            center.handle("Rinsing", "Washer", """{"live_update":true,"tag":"w","critical_text":"Rinse"}""")
            center.handle("On the porch", "Parcel", "")
            Mockup.layout(overlay.rootView)
            assertEquals(Themes.INK_LIGHT, ink("Parcel"))
            assertEquals(Themes.INK_LIGHT, ink("Rinse"))

            prefs.overlayTheme = "dune/light" // on the Appearance page, with both on screen
            Mockup.idle()
            assertEquals(Themes.INK_DARK, ink("Parcel"))
            assertEquals(Themes.INK_DARK, ink("Rinse"))
            overlay.openList()
            assertEquals(Themes.INK_DARK, ink("Do not disturb"))
            prefs.overlayTheme = "dune/dark"
            Mockup.idle()
            assertEquals("the open list too", Themes.INK_LIGHT, ink("Do not disturb"))
            overlay.closeList()

            prefs.overlayTheme = "dune/light"
            Mockup.idle()
            center.handle("The leak sensor turned on.", "Water under the sink", """{"priority":"critical"}""")
            assertEquals(Themes.INK_DARK, ink("Water under the sink"))
            assertEquals("only the dot is rose", ink("Water under the sink"), ink("Critical"))
        } finally { prefs.overlayTheme = before }
    }

    @Test
    fun theCrossDismisses() {
        center.handle("m", "Washer", "")
        click("×")
        assertTrue(hub.state.list.isEmpty())
        assertTrue(reports.isEmpty())
    }

    @Test @Config(sdk = [23, 34])
    fun theNewestCardLeavesTheDashboardUsableAndDismissesBySwipeOrTalkBack() {
        center.handle("m", "First", "")
        center.handle("m", "Second", "")
        val one = """{"actions":[{"action":"lock","title":"Lock"}]}"""
        center.handle("m", "Third", one)
        layout()
        assertTrue(shownText().containsAll(listOf("Third", "Dismiss", "Lock", "2 more")))
        assertFalse(shownText().any { it in listOf("First", "Second", "×") })
        assertFalse(tap(overlay, 20f, 200f))
        gesture(shown("Third"), dx = 180f)
        assertTrue(shownText().containsAll(listOf("Second", "1 more")))
        val card = views(overlay).single { it.javaClass.simpleName == "NotificationCard" }
        assertTrue(card.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertEquals("First", hub.state.list.single().notification.title)
        assertTrue(reports.isEmpty())
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun aSquareCardAvoidsTheTimerAndTheOpenPillsWaitForRoom() {
        fun square() = Mockup.layout(overlay.rootView, 480, 480)
        center.handle("m", "Washer", """{"live_update":true,"tag":"washer"}""")
        center.handle("m", "Door", "")
        overlay.keepClear = android.graphics.RectF(180f, 12f, 300f, 58f)
        square()
        fun card() = bounds(views(overlay).single { it.javaClass.simpleName == "NotificationCard" })
        assertEquals(android.graphics.Rect(12, 66, 468, card().bottom), card())
        assertFalse(views(overlay).any { it.contentDescription == "Washer" && it.isShown })
        overlay.keepClear = null
        square()
        assertEquals(12, card().top)
        hub.dismiss(hub.state.cards.single().id)
        square()
        assertTrue(views(overlay).any { it.contentDescription == "Washer" && it.isShown })
    }

    /** Two timers from other rooms on a small square panel (#5424): nothing on the dashboard's title, and both can be read. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the plain mode's letters are 1 px wide
    fun twoBadgesOnASquarePanelLeaveTheTitleFree() {
        fun send(title: String, tag: String, extra: String) =
            center.handle("", title, """{"live_update":true,"tag":"$tag","critical_text":"$extra"}""")
        fun pill(title: String): View {
            Mockup.layout(overlay.rootView, 480, 480)
            return views(overlay).single { it.isShown && it.contentDescription?.startsWith(title) == true }
        }
        fun name(title: String) = (pill(title) as ViewGroup).getChildAt(0) as TextView
        send("Paused · Rice", "b", "4:33")
        send("Pasta\u00a0· Kitchen", "a", "7:32")
        assertEquals("the room goes first", listOf("PASTA", "PAUSED · RICE"), listOf("Pasta", "Paused").map { name(it).text.toString() })
        for (n in listOf("Pasta", "Paused")) assertEquals("$n is not cut", 0, name(n).layout.getEllipsisCount(0))
        assertEquals("a screen reader still says it", "Pasta\u00a0· Kitchen, 7:32", pill("Pasta").contentDescription)
        assertEquals(bounds(pill("Pasta")).top, bounds(pill("Paused")).top)
        assertTrue("${bounds(pill("Pasta"))}", bounds(pill("Pasta")).left >= 96 && bounds(pill("Paused")).right <= 384)

        send("Pausiert · Kartoffelgratin mit Bergkäse", "b", "1:12:33")
        send("Kartoffelgratin mit Bergkäse\u00a0· Arbeitszimmer im Dachgeschoss", "a", "1:11:53")
        val (one, two) = listOf(pill("Kartoffel"), pill("Pausiert")).map(::bounds)
        assertTrue("one above the other: $one $two", two.top >= one.bottom + 6)
        assertTrue("$one $two", minOf(one.left, two.left) >= 96 && maxOf(one.right, two.right) <= 384)
        assertTrue("enough of the name to know the timer", name("Pausiert").layout.getEllipsisStart(0) >= "PAUSIERT · KAR".length)
        pill("Pausiert").performClick()
        Mockup.layout(overlay.rootView, 480, 480)
        val card = bounds(views(overlay).single { it.javaClass.simpleName == "ExpandedCard" })
        assertTrue("the card is below both: $card", card.top >= two.bottom + 6 && card.bottom <= 480)
    }

    @Test @Config(qualifiers = "w1440dp-h720dp-land-mdpi")
    fun shardsAndNotificationsOnAWidePanel() = shardAndNotification(1440, 720)

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun shardsAndNotificationsOnASquarePanel() = shardAndNotification(480, 480)

    @Test @Config(qualifiers = "w480dp-h900dp-port-mdpi")
    fun shardsAndNotificationsUpright() = shardAndNotification(480, 900)

    private fun shardAndNotification(w: Int, h: Int) {
        val app = RuntimeEnvironment.getApplication()
        val layer = FrameLayout(overlay.context)
        val root = overlay.parent as FrameLayout
        root.addView(layer, 0, FrameLayout.LayoutParams(-1, -1))
        val cards = ShardOverlays().apply { attach(layer, { false }, {}) }
        overlay.onOccupied = cards::keepClear
        lateinit var panel: ShardContext
        val shard = object : Shard {
            override fun start(context: ShardContext) { panel = context }
            override fun stop() {}
        }
        val prefs = app.getSharedPreferences("corner", 0)
        val pane = ShardPane(
            RunningShard("hello", shard, javaClass.classLoader!!, null, "Hello", emptyList()),
            ShardCatalog("hello", emptyMap()), prefs, app.filesDir,
            ShardSecrets("hello", prefs, dev.glassworks.secrets.SecretStore { null }),
            ShardServices(app, { error("unused") }, {}, {}, { _, _ -> }, {}, {}, overlays = cards),
        )
        pane.start()
        try {
            for (notesFirst in listOf(true, false)) {
                fun place() = repeat(2) { Mockup.layout(root, w, h) }
                fun notifyDoor() {
                    center.handle("On the porch", "Parcel", "")
                    place()
                }
                if (notesFirst) notifyDoor()
                val card = panel.overlays.showText("Greeting", "Welcome", OverlayOptions(5000))
                place()
                if (!notesFirst) notifyDoor()
                val note = bounds(views(overlay).single { it.javaClass.simpleName == "NotificationCard" })
                val surface = views(layer).single { it is dev.glassworks.ui.QuietCard }
                val edge = if (h == 480) 12 else 16
                assertEquals(w - edge, note.right)
                assertEquals(edge, note.top)
                assertTrue(surface.isShown)
                assertEquals(note.bottom + 8, surface.top)
                assertEquals(w - edge, surface.right)
                assertEquals(if (h == 480) 456 else 360, surface.width)
                assertEquals(note.left, surface.left)
                hub.dismiss(hub.state.cards.single().id)
                place()
                assertEquals(edge, surface.top)
                card.dismiss()
            }
        } finally {
            pane.stop()
            cards.detach(layer)
        }
    }

    @Test fun heldCountsNeverIncludeTheFrontCardOrQueuedViews() {
        center.handle("m", "First", "")
        center.handle("m", "Second", "")
        center.handle("m", "Third", "")
        val (a, b, c) = hub.state.cards
        val held = c.copy(held = true)
        overlay.update(NotificationsHub.State(cards = listOf(a, b), list = listOf(a, b, held)))
        assertTrue(shownText().contains("2 more"))
        val queued = b.copy(notification = b.notification.copy(url = "http://homeassistant.local/garage"))
        overlay.update(NotificationsHub.State(cards = listOf(a), list = listOf(a, queued, held)))
        assertTrue(shownText().contains("1 more"))
        overlay.update(NotificationsHub.State(cards = listOf(a, b), list = listOf(a, b, held), doNotDisturb = true))
        assertTrue(shownText().contains("  ·  1 held"))
        overlay.update(NotificationsHub.State(cards = listOf(a), list = listOf(a, held)))
        assertTrue(shownText().contains("1 more"))
        t += 16_000
        overlay.update(NotificationsHub.State(cards = listOf(a), list = listOf(a, held)))
        assertTrue(shownText().contains("2 notifications"))
    }

    @Test fun selectingAnOlderCardAndClosingTheDrawerFromOutside() {
        center.handle("m", "First", "")
        center.handle("m", "Second", "")
        overlay.openList()
        layout()
        assertTrue(tap(overlay, 50f, 50f))
        assertFalse(overlay.listOpen)
        overlay.openList()
        layout()
        gesture(shown("First"))
        assertFalse(overlay.listOpen)
        assertTrue(shownText().containsAll(listOf("First", "1 more")))
        center.handle("m", "Third", "")
        assertTrue(shownText().containsAll(listOf("Third", "2 more")))
    }

    @Test fun aPressCannotAnswerTheReplacementOrTapThroughTheClosingCard() {
        val action = """{"tag":"door","actions":[{"action":"lock","title":"Lock"}]}"""
        center.handle("m", "First", action)
        layout()
        gesture(shown("Lock")) { center.handle("m", "Second", action) }
        assertTrue(reports.isEmpty())
        assertTrue(shownText().contains("Second"))
        val b = bounds(shown("Dismiss"))
        shown("Dismiss").performClick()
        assertTrue(tap(overlay, b.exactCenterX(), b.exactCenterY()))
        pass(300)
        assertFalse(tap(overlay, b.exactCenterX(), b.exactCenterY()))
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun onlyTheSurfacesThatFitClearOfTheDockStayVisible() {
        center.handle("m", "Door", "")
        fun place(top: Float) {
            overlay.keepClear = android.graphics.RectF(0f, top, 480f, 480f)
            Mockup.layout(overlay.rootView, 480, 480)
        }
        place(180f)
        val card = views(overlay).single { it.javaClass.simpleName == "NotificationCard" }
        assertTrue(card.isShown && bounds(card).bottom <= 172)
        place(80f)
        assertFalse(card.isShown)
        assertTrue(bounds(shown("1 notification")).bottom <= 72)
        place(30f)
        assertFalse(views(overlay).any { it is TextView && it.isShown })
        place(80f)
        overlay.update(hub.state.copy(doNotDisturb = true))
        place(80f)
        assertTrue(bounds(shown("Do not disturb")).bottom <= 72)
        place(245f)
        assertTrue(views(overlay).any { it is TextView && it.text == "Door" && it.isShown })
    }

    @Test fun anOpenActivityLetsTheFirstTapReachTheTimerAndNotifications() {
        live("Washer", "washer", message = "Rinsing")
        gesture(badge("Washer")!!)
        overlay.keepClear = android.graphics.RectF(0f, 0f, 150f, 100f)
        layout()
        assertFalse(tap(overlay, 70f, 60f))
        assertTrue(expanded)
        center.handle("m", "First", "")
        center.handle("m", "Door", """{"tag":"door","sticky":true,"actions":[{"action":"lock","title":"Lock"}]}""")
        pass(300)
        layout()
        gesture(shown("Lock"))
        assertEquals(listOf("lock" to "door"), reports.map { it.action to it.tag })
        assertTrue(expanded)
        gesture(shown("1 more"))
        assertTrue(overlay.listOpen)
    }

    @Test fun anOpenActivityLetsTheFirstTapReachDoNotDisturb() {
        live("Washer", "washer")
        gesture(badge("Washer")!!)
        overlay.update(hub.state.copy(doNotDisturb = true))
        layout()
        gesture(shown("Do not disturb"))
        assertTrue(overlay.listOpen)
    }

    @Test fun openActivityStaysBelowItsPillAndClosesWithATapBesideIt() {
        live("Washer", "washer", message = "Rinsing")
        gesture(badge("Washer")!!)
        val pill = bounds(badge("Washer")!!)
        val card = bounds(shown("Rinsing").parent.parent.parent as View)
        assertTrue(card.top > pill.bottom && card.contains(pill.centerX(), card.centerY()))
        assertTrue(tap(overlay, 30f, 400f))
        assertFalse(expanded)
        gesture(badge("Washer")!!)
        assertTrue(badge("Washer")!!.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertTrue(hub.state.live.isEmpty())
        assertEquals(1, hub.state.list.size)
    }

    @Test
    fun aButtonWithAUriOpensItFullScreen() {
        center.handle("m", "Garage", """{"actions":[{"action":"look","title":"Look","uri":"/lovelace/garage"}]}""")
        click("Look")
        assertEquals(listOf<String?>("http://homeassistant.local:8123/lovelace/garage"), pages)
        assertEquals("Garage", hub.state.page?.notification?.title)
    }

    @Test
    fun aPageOpensAndBackNowReturns() {
        center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","timeout":90}""")
        assertTrue(overlay.interruptsIdle)
        assertEquals(listOf<String?>("http://homeassistant.local:8123/dashboard-door/0"), pages)
        click("Back now")
        assertEquals(listOf("http://homeassistant.local:8123/dashboard-door/0", null), pages)
        assertNull(hub.state.page)
        assertFalse(overlay.interruptsIdle)
    }

    /** #230: the open view keeps the screen; its one button says Next while another waits, and opens it. */
    @Test
    fun nextOpensTheViewThatWaits() {
        center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","timeout":90}""")
        center.handle("Open for 20 minutes", "Garage", """{"url":"/garage/0"}""")
        assertEquals(listOf<String?>("http://homeassistant.local:8123/dashboard-door/0"), pages)
        assertEquals("Next in 1:30  ·  1 more waiting", shownText().first { it.startsWith("Next in") })
        assertFalse("the bar counts it, not the pill", shownText().any { it.contains("Show all") })
        click("Next")
        assertEquals("http://homeassistant.local:8123/garage/0", pages.last())
        click("Back now")
        assertEquals(null, pages.last())
        assertNull(hub.state.page)
    }

    /** #230: a half view takes the dashboard's picture, then moves the page into the right half, over the bar's 72 dp. */
    @Test
    fun aHalfViewOpensInADialogOverThePictureOfTheDashboard() {
        val events = halfHooks()
        center.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0","timeout":90,"size":"half"}""")
        assertEquals(
            listOf("capture", "area Rect(720, 0 - 1440, 612)", "page http://homeassistant.local:8123/dashboard-door/0"),
            events,
        )
        assertTrue(shownText().contains("Closes in 1:30"))
        click("Close")
        assertEquals(listOf("page null", "area null"), events.drop(3).sortedDescending())
        assertNull(hub.state.page)
    }

    /**
     * On a portrait screen (a tablet, the Mirror) the half view is the bottom half: the page above its bar,
     * the bar at the foot, a tap on the dashboard above closes it, and a tap in the sheet goes to the page.
     */
    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun onAPortraitScreenTheHalfViewIsTheBottomHalf() {
        val events = halfHooks()
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half","timeout":90}""")
        center.handle("m", "Garage", """{"url":"/garage/0","size":"half"}""")
        assertEquals(listOf("capture", "area Rect(0, 640 - 800, 1208)", "page http://homeassistant.local:8123/dashboard-door/0"), events)
        Mockup.layout(overlay.rootView, 800, 1280)
        val bar = views(overlay).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Next" }
        val at = IntArray(2).also { bar.getLocationInWindow(it) }
        assertTrue("the bar is at the foot, under the page: y=${at[1]}", at[1] >= 1208 && at[1] + bar.height <= 1280)
        assertTrue(views(overlay).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "Next in 1:30  ·  1 more waiting" })
        val behind = views(overlay).first { it.javaClass.simpleName == "HalfDialog" }
        assertFalse("in the sheet: the page's", tap(behind, 400f, 900f))
        assertEquals("Doorbell", hub.state.page?.notification?.title)
        assertTrue("above the sheet: next", tap(behind, 400f, 300f))
        assertEquals("Garage", hub.state.page?.notification?.title)
        assertEquals("the same dialog: no second capture or move", 1, events.count { it == "capture" })
    }

    @Test
    fun aTapOutsideAHalfViewClosesItAndATapInsideGoesToThePage() {
        halfHooks()
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half"}""")
        center.handle("m", "Garage", """{"url":"/garage/0","size":"half"}""")
        Mockup.layout(overlay.rootView)
        val behind = views(overlay).first { it.javaClass.simpleName == "HalfDialog" }
        assertFalse("inside: the page's", tap(behind, 1000f, 300f))
        assertEquals("Doorbell", hub.state.page?.notification?.title)
        assertTrue(tap(behind, 200f, 300f))
        assertEquals("outside: next", "Garage", hub.state.page?.notification?.title)
        assertEquals(listOf("http://homeassistant.local:8123/dashboard-door/0", "http://homeassistant.local:8123/garage/0"), pages)
    }

    /** #230: on a frame without touch, a view's screen has nothing to tap: no button, and taps outside do nothing. */
    @Test
    fun withoutTouchNothingOnAViewTakesATap() {
        overlay.input = Input.NONE
        halfHooks()
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half","timeout":90}""")
        center.handle("m", "Garage", """{"url":"/garage/0","timeout":60}""")
        Mockup.layout(overlay.rootView)
        assertEquals(emptyList<View>(), views(overlay).filter { it.isShown && (it.isClickable || it.hasOnClickListeners()) }.toList())
        assertTrue(shownText().contains("Next in 1:30  ·  1 more waiting"))
        assertFalse(shownText().any { it in setOf("Next", "Close", "Back now") })
        val behind = views(overlay).first { it.javaClass.simpleName == "HalfDialog" }
        assertFalse(tap(behind, 200f, 300f))
        assertEquals("Doorbell", hub.state.page?.notification?.title)
    }

    /** Nothing shown on a screen without touch that takes a tap: no view, card, pill or stage is clickable. */
    private fun clickableShown() = views(overlay).filter { it.isShown && (it.isClickable || it.hasOnClickListeners()) }.toList()

    /**
     * The Mirror's "OK" (2026-11-20): the panel's own test notification is a card with Home Assistant's button OK. Without
     * touch the card has no buttons and no close; with touch it keeps both.
     */
    @Test
    fun withoutTouchACardHasNoButtonsAndNoClose() {
        overlay.input = Input.NONE
        center.handle(NotificationsHub.TEST_MESSAGE, NotificationsHub.TEST_TITLE, NotificationsHub.TEST_DATA)
        center.handle("m", "Doorbell", """{"priority":"high","tag":"door","actions":[{"action":"open_gate","title":"Open the gate"}]}""")
        val shown = shownText()
        assertTrue(shown.contains("Doorbell"))
        assertFalse(shown.toString(), shown.any { it in setOf("OK", "Open the gate", "×") })
        assertEquals(emptyList<View>(), clickableShown())
        overlay.input = Input.TOUCH
        overlay.update(hub.state)
        assertTrue("with touch: the front card's button and its close", shownText().containsAll(listOf("Open the gate", "Dismiss")))
    }

    /**
     * The Mirror's pill (2026-11-20): folded cards stay in the list, and the pill counted them for good. Without touch
     * nobody can open the list, so a card folds and nothing is left; with touch the pill is there, as before.
     */
    @Test
    fun withoutTouchFoldedCardsLeaveNoPill() {
        overlay.input = Input.NONE
        center.handle("Done. 1 h 32 min.", "Washing machine", "")
        center.handle("Put the green bin out tonight.", "Bin day", """{"priority":"low"}""")
        assertTrue(shownText().contains("Bin day"))
        assertTrue(overlay.interruptsIdle)
        assertFalse(shownText().contains("Washing machine"))
        assertFalse("two notifications: no pill", shownText().any { it.contains("Show all") })
        t = (Delivery.FOLD_NORMAL_S + 1) * 1000L
        overlay.update(hub.state)
        assertEquals("both folded; the list keeps them", 2, hub.state.list.size)
        assertFalse("the screensaver can return", overlay.interruptsIdle)
        val shown = shownText()
        assertFalse(shown.toString(), shown.any { it.contains("notification") || it.contains("Show all") })
        assertEquals(emptyList<View>(), clickableShown())
        overlay.input = Input.TOUCH
        overlay.update(hub.state)
        assertTrue("with touch the pill counts them", shownText().contains("2 notifications"))
        assertFalse("the count alone leaves the screensaver alone", overlay.interruptsIdle)
        overlay.openList()
        assertTrue(overlay.interruptsIdle)
        overlay.closeList()
        assertFalse(overlay.interruptsIdle)
    }

    /** Without touch the critical stage has no buttons, Dismiss included: Home Assistant clears it, or its timeout. */
    @Test
    fun withoutTouchTheCriticalStageHasNoButtons() {
        val ordinary = overlay.elevation
        center.handle("The kitchen smoke alarm went off.", "Smoke in the kitchen",
            """{"priority":"critical","tag":"smoke","actions":[{"action":"silence","title":"Silence"}]}""")
        assertTrue("with touch", shownText().containsAll(listOf("Silence", "Dismiss")))
        overlay.input = Input.NONE
        overlay.update(hub.state)
        val shown = shownText()
        assertTrue(shown.contains("Smoke in the kitchen"))
        assertEquals("setup stays accessible without touch", ordinary, overlay.elevation, 0f)
        assertFalse(shown.toString(), shown.any { it == "Silence" || it == "Dismiss" })
        assertEquals(emptyList<View>(), clickableShown())
    }

    /** Do not disturb's pill without touch: that it is on, with no held count pointing at a list nobody can open. */
    @Test
    fun withoutTouchDoNotDisturbsPillIsAPlainStatus() {
        val held = NotificationStore.Entry(1, Notification("Garage door open", "m"), 0L, Delivery.of(Priority.NORMAL, doNotDisturb = true))
        val dnd = NotificationsHub.State(list = listOf(held), doNotDisturb = true)
        overlay.update(dnd)
        assertTrue("with touch", shownText().contains("  ·  1 held"))
        overlay.input = Input.NONE
        overlay.update(dnd)
        assertTrue(shownText().contains("Do not disturb"))
        assertFalse(shownText().any { it.contains("held") })
        assertEquals(emptyList<View>(), clickableShown())
    }

    /** #230: a critical one with a view is the stage, with "Open the view" first; there is no such button without touch. */
    @Test
    fun aCriticalOneOpensItsViewFromTheStage() {
        center.handle("The kitchen smoke alarm went off.", "Smoke in the kitchen", """{"priority":"critical","url":"/fire/0"}""")
        assertTrue("the stage, not the view", pages.isEmpty())
        overlay.input = Input.NONE
        overlay.update(hub.state)
        Mockup.layout(overlay.rootView)
        assertFalse(shownText().contains(NotificationOverlay.OPEN_THE_VIEW))
        overlay.input = Input.TOUCH
        overlay.update(hub.state)
        click(NotificationOverlay.OPEN_THE_VIEW)
        assertEquals(listOf<String?>("http://homeassistant.local:8123/fire/0"), pages)
        assertTrue(hub.state.cards.isEmpty())
        assertTrue(shownText().contains("Back now"))
    }

    /** A picture that never comes doesn't hold the view: past the deadline it opens over the backdrop; a late one is let go. */
    @Test
    fun aLateCaptureOpensTheViewWithoutThePicture() {
        val events = halfHooks()
        var deliver: ((Bitmap?) -> Unit)? = null
        overlay.capturePage = { done -> events += "capture"; deliver = done }
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half","timeout":90}""")
        assertEquals("waiting for the picture", listOf("capture"), events)
        Mockup.idle()
        // By now the overlay has had a layout in Robolectric's window, which is shorter than the panel: place by its size.
        val area = NotificationOverlay.dialogRect(overlay.width, overlay.height).apply { bottom -= 108 }
        assertEquals(listOf("capture", "area $area", "page http://homeassistant.local:8123/dashboard-door/0"), events)
        assertTrue(shownText().contains("Closes in 1:30"))
        val late = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        deliver!!(late)
        assertTrue("a late picture is recycled, not shown", late.isRecycled)
        assertEquals(3, events.size)
    }

    /** With the screen off the activity is stopped and GeckoView holds the capture: the deadline counts from the screen on. */
    @Test
    fun theDeadlineWaitsForTheScreen() {
        val events = halfHooks()
        var deliver: ((Bitmap?) -> Unit)? = null
        overlay.capturePage = { done -> events += "capture"; deliver = done }
        overlay.dispatchWindowVisibilityChanged(View.GONE)
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half","timeout":90}""")
        Mockup.idle()
        assertEquals("the screen is off: still waiting", listOf("capture"), events)
        overlay.dispatchWindowVisibilityChanged(View.VISIBLE)
        val picture = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        deliver!!(picture)
        assertEquals(3, events.size)
        assertFalse("the picture came in time and is shown", picture.isRecycled)
    }

    /** The maintainer on #429: the bar slides over the time left in one animation, and stops when the view closes. */
    @Test
    fun theBarSlidesOverTheTimeLeftAndStopsOnClose() {
        t = 12_000
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","timeout":90}""")
        val bar = timeLeft()
        val slide = slide(bar)!!
        assertTrue(slide.isRunning)
        assertEquals("over the 78 s left", 78_000L, slide.duration)
        assertEquals("from where the time is", 78f / 90, fill(bar).scaleX, 0.001f)
        assertEquals(0f, fill(bar).pivotX)
        Mockup.layout(overlay.rootView)
        assertTrue("laid out: the fill has its pixels", fill(bar).width > 0)
        // Seek the animation itself: Robolectric's vsync shadow moves the clock on each frame, so idling runs it fast.
        slide.currentPlayTime = 39_000
        assertEquals("halfway, linear, in whole pixels of the fill", 39f / 90, fill(bar).scaleX, 1f / fill(bar).width)
        assertTrue("the text still says the time", shownText().contains("Back to your dashboard in 1:18"))
        assertTrue("the tick doesn't rebuild the bar", timeLeft() === bar)
        click("Back now")
        assertFalse("cancelled on close", slide.isStarted)
        assertNull(slide(bar))
    }

    @Test
    fun theBarStopsWithTheScreenAndKeepsRealTimeAtAnyAnimationScale() {
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half","timeout":90}""")
        val bar = timeLeft()
        val first = slide(bar)!!
        overlay.dispatchWindowVisibilityChanged(View.GONE)
        assertFalse("nothing moves on a sleeping panel", first.isStarted)
        assertNull(slide(bar))
        t = 30_000
        animationScale(2f)
        try {
            overlay.dispatchWindowVisibilityChanged(View.VISIBLE)
            val again = slide(bar)!!
            assertEquals("60 s left, at twice the animation scale: half the duration", 30_000L, again.duration)
            assertEquals(60f / 90, fill(bar).scaleX, 0.001f)
        } finally {
            animationScale(1f)
        }
    }

    @Test
    fun withAnimationsOffTheBarStepsEachSecond() {
        animationScale(0f)
        try {
            center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","timeout":90}""")
            val bar = timeLeft()
            assertNull("no animation", slide(bar))
            assertEquals(1f, fill(bar).scaleX, 0.001f)
            t = 30_000
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
            assertEquals("stepped with the text", 60f / 90, fill(bar).scaleX, 0.001f)
            assertTrue(shownText().contains("Back to your dashboard in 1:00"))
        } finally {
            animationScale(1f)
        }
    }

    /** CodeRabbit on #429: Battery Saver turns animators off past the setting (it stays 1): the bar steps, it doesn't empty. */
    @Test
    fun whenTheSystemEndsTheAnimationEarlyTheBarStepsFromWhereItIs() {
        val effective = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        effective.invoke(null, 0f)
        try {
            center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","timeout":90}""")
            val bar = timeLeft()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertNull("the animation ended at once and let go", slide(bar))
            assertEquals("not empty: where the time is", 1f, fill(bar).scaleX, 0.001f)
            t = 30_000
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_100))
            assertEquals("steps with the text", 60f / 90, fill(bar).scaleX, 0.001f)
        } finally {
            effective.invoke(null, 1f)
        }
    }

    /** CodeRabbit on #429: on a narrow portrait screen the stage's buttons wrap, and each, Dismiss too, keeps its one line. */
    @Test
    @Config(qualifiers = "w480dp-h800dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onANarrowScreenTheStageButtonsWrapAndKeepTheirWidth() {
        val buttons = stageButtons(720, 1200)
        assertTrue("more than one row: ${buttons.map { it.second }}", buttons.map { it.second }.distinct().size > 1)
        for ((b, _) in buttons) {
            assertEquals("${b.text} on one line", 1, b.lineCount)
            val at = IntArray(2).also { b.getLocationInWindow(it) }
            assertTrue("${b.text} on screen: ${at[0]}..${at[0] + b.width}", at[0] >= 0 && at[0] + b.width <= 720)
        }
        assertEquals("the same order: Dismiss last", "Dismiss", buttons.last().first.text.toString())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onTheS1TheStageButtonsStayInOneRow() {
        val buttons = stageButtons(1440, 720)
        assertEquals(1, buttons.map { it.second }.distinct().size)
        assertEquals(listOf(NotificationOverlay.OPEN_THE_VIEW, "Close the valve", "Call", "Silence", "Dismiss"), buttons.map { it.first.text.toString() })
    }

    /** A critical one with a view and three buttons, laid out at [w] x [h]: each button and the top of its row. */
    private fun stageButtons(w: Int, h: Int): List<Pair<TextView, Int>> {
        center.handle(
            "The leak sensor turned on.", "Water under the sink",
            """{"priority":"critical","url":"/leak/0","actions":[{"action":"valve","title":"Close the valve"},{"action":"call","title":"Call"},{"action":"silence","title":"Silence"}]}""",
        )
        Mockup.layout(overlay.rootView, w, h)
        val row = views(overlay).filterIsInstance<TextView>().first { it.text.toString() == "Dismiss" && it.isShown }.parent as ViewGroup
        return (0 until row.childCount).map { row.getChildAt(it) as TextView }
            .map { b -> b to IntArray(2).also { b.getLocationInWindow(it) }[1] }
    }

    /** The system's animator duration scale (Developer options, or 0 with Remove animations): the setting, as the system keeps it. */
    private fun animationScale(scale: Float) {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    private fun timeLeft(): ViewGroup = views(overlay).filterIsInstance<ViewGroup>().single { it.javaClass.simpleName == "TimeLeft" && it.isAttachedToWindow }
    private fun fill(bar: ViewGroup): View = bar.getChildAt(0)
    private fun slide(bar: ViewGroup): ValueAnimator? =
        bar.javaClass.getDeclaredField("animator").apply { isAccessible = true }.get(bar) as ValueAnimator?

    @Test
    fun thePictureIsLetGoWhenTheViewClosesAndWhenTheOverlayGoes() {
        val pictures = mutableListOf<Bitmap>()
        halfHooks()
        overlay.capturePage = { done -> done(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888).also { pictures += it }) }
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half"}""")
        assertFalse(pictures[0].isRecycled)
        click("Close")
        Mockup.idle()
        assertTrue("recycled after Close", pictures[0].isRecycled)
        center.handle("m", "Garage", """{"url":"/garage/0","size":"half"}""")
        assertFalse(pictures[1].isRecycled)
        (overlay.parent as ViewGroup).removeView(overlay)
        assertTrue("recycled when the overlay goes", pictures[1].isRecycled)
    }

    /** The S1 run's finding B (2026-11-16): a queued half view after a half view keeps the picture at its original brightness. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aQueuedHalfViewKeepsTheUndimmedPicture() {
        val events = halfHooks()
        overlay.capturePage = { done ->
            events += "capture"
            done(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
        }
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0","size":"half"}""")
        center.handle("m", "Garage", """{"url":"/garage/0","size":"half"}""")
        click("Next")
        Mockup.idle()
        assertEquals("Garage", hub.state.page?.notification?.title)
        assertEquals("one picture, kept", 1, events.count { it == "capture" })
        val behind = views(overlay).first { it.javaClass.simpleName == "HalfDialog" }
        assertTrue(behind.isShown)
        val drawn = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        behind.draw(Canvas(drawn))
        val left = drawn.getPixel(200, 300)
        assertEquals(Color.RED, left)
        assertEquals("the dialog lets the page show", 0, Color.alpha(drawn.getPixel(1000, 300)))
    }

    private fun halfHooks(): MutableList<String> {
        val events = mutableListOf<String>()
        overlay.capturePage = { done -> events += "capture"; done(Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)) }
        overlay.onPageArea = { area -> events += "area $area" }
        overlay.onPage = { url -> pages += url; events += "page $url" }
        return events
    }

    private fun shownText(): List<String> {
        Mockup.layout(overlay.rootView)
        return views(overlay).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    }

    /** A tap at ([x], [y]) on [v]: whether it took it. */
    private fun tap(v: View, x: Float, y: Float): Boolean {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val took = v.dispatchTouchEvent(down)
        if (took) v.dispatchTouchEvent(MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, x, y, 0))
        Mockup.idle()
        return took
    }

    @Test
    fun backClosesTheListThenThePage() {
        center.handle("m", "Doorbell", """{"url":"/dashboard-door/0"}""")
        overlay.openList()
        assertTrue(overlay.back())
        assertFalse(overlay.listOpen)
        assertTrue(overlay.back())
        assertNull(hub.state.page)
        assertFalse("nothing left to close", overlay.back())
    }

    @Test
    fun theCriticalStageAlwaysHasDismiss() {
        center.handle("Under the sink", "Water leak", """{"priority":"critical","actions":[{"action":"close_valve","title":"Close the valve"}]}""")
        assertTrue(overlay.interruptsIdle)
        click("Dismiss")
        assertFalse(overlay.interruptsIdle)
        assertTrue(hub.state.cards.isEmpty())
        assertTrue("dismissing isn't a button press", reports.isEmpty())
    }

    /** CodeRabbit on #228: with a long title, a long message and three buttons, Dismiss stays on the 480 dp screen. */
    @Test
    fun aLongCriticalAlertKeepsItsButtonsOnScreen() {
        center.handle(
            "The leak sensor under the kitchen sink turned on at 14:32. The main valve is still open, and the " +
                "dishwasher is running. Water is reaching the floor near the fridge.",
            "Water under the kitchen sink and behind the dishwasher",
            """{"priority":"critical","actions":[{"action":"a","title":"Close the valve"},{"action":"b","title":"Call"},{"action":"c","title":"Silence"}]}""",
        )
        Mockup.layout(overlay.rootView)
        val dismiss = views(overlay).filterIsInstance<TextView>().first { it.text.toString() == "Dismiss" }
        val at = IntArray(2).also { dismiss.getLocationInWindow(it) }
        assertTrue("Dismiss has its height (${dismiss.height})", dismiss.height > 0)
        assertTrue("Dismiss ends on screen (${at[1] + dismiss.height} ≤ ${Mockup.H})", at[1] + dismiss.height <= Mockup.H)
    }

    /** CodeRabbit on #228: a picture that arrives after the overlay left the window is dropped. */
    @Test
    fun aLatePictureAfterDetachIsDropped() {
        val release = java.util.concurrent.CountDownLatch(1)
        val root = Mockup.show(FrameLayout(Mockup.activity()))
        val o = NotificationOverlay(root.context, hub, images = dev.glassworks.notifications.NotificationImages {
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            dev.glassworks.notifications.ImageFetch.Failed(HaImages.SLOW)
        }, now = { 0L })
        root.addView(o, FrameLayout.LayoutParams(-1, -1))
        hub.addListener { s -> o.update(s) }
        center.handle("m", "Porch", """{"image":"/api/camera_proxy/camera.porch"}""")
        root.removeView(o)
        release.countDown()
        repeat(10) { Thread.sleep(30); Mockup.idle() }
        val pictures = NotificationOverlay::class.java.getDeclaredField("pictures").apply { isAccessible = true }.get(o) as Map<*, *>
        assertTrue("nothing stored after detach", pictures.isEmpty())
    }

    /** Verifier: the list keeps its scroll position when a notification comes or goes. */
    @Test
    fun theListKeepsItsScroll() {
        repeat(12) { center.handle("Message $it", "Notification $it", """{"tag":"t$it"}""") }
        overlay.openList()
        Mockup.idle(); Mockup.layout(overlay.rootView)
        // The newest cards also scroll. Find the list by an older entry that only appears there.
        fun list() = generateSequence(Mockup.label(overlay, "Notification 6").parent) { it.parent }
            .filterIsInstance<android.widget.ScrollView>().first()
        list().scrollTo(0, 300)
        assertEquals(300, list().scrollY)
        center.handle("Message new", "Notification new", """{"actions":[{"action":"later","title":"Later"}]}""")
        Mockup.layout(overlay.rootView); Mockup.idle(); Mockup.layout(overlay.rootView)
        assertEquals(300, list().scrollY)
    }

    private val stage get() = views(overlay).filterIsInstance<OverlayStage>().single()
    private val dot get() = (Mockup.label(stage, "Critical").parent as ViewGroup).getChildAt(0)
    private val announcement get() = views(stage).single { it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE }

    @Test fun aCriticalAlertClosesTheListAndKeepsItClosedUntilAnswered() {
        center.handle("On the porch", "Parcel", "")
        overlay.openList()
        layout()
        val listRow = shown("Do not disturb")
        center.handle("Under the sink", "Water leak", """{"priority":"critical"}""")
        layout()
        pass(400)
        assertFalse(overlay.listOpen)
        assertFalse(listRow.isAttachedToWindow)
        assertEquals("Critical. Water leak. Under the sink", announcement.contentDescription)
        overlay.openList()
        assertFalse(overlay.listOpen)
        gesture(shown("Dismiss"))
        assertEquals("Parcel", hub.state.list.single().notification.title)
        overlay.openList()
        assertTrue(overlay.listOpen)
    }

    @Test @Config(sdk = [23, 34])
    fun turningOffAnimationsFinishesEntryAndStopsThePulse() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        center.handle("Under the sink", "Water leak", """{"priority":"critical"}""")
        layout()
        try {
            pass(64)
            assertTrue(stage.content.alpha > 0f && stage.content.alpha < 1f)
            assertNull(announcement.contentDescription)
            animationScale(0f)
            pass(80)
            assertEquals(1f, stage.content.alpha, 0f)
            assertEquals("Critical. Water leak. Under the sink", announcement.contentDescription)
            animationScale(1f)
            pass(450)
            assertEquals(1f, dot.alpha, 0f)
            overlay.update(hub.state)
            pass(350)
            assertTrue(dot.alpha < 1f)
            animationScale(0f)
            pass(100)
            assertEquals(1f, dot.alpha, 0f)
            animationScale(1f)
            pass(450)
            assertEquals(1f, dot.alpha, 0f)
        } finally { animationScale(1f) }
    }

    @Test @Config(sdk = [23, 34])
    fun onlyTheDotPulsesAndItRestsInTheDark() {
        var screen = false
        overlay.screenOn = { screen }
        center.handle("Under the sink", "Water leak", """{"priority":"critical"}""")
        layout()
        assertEquals(OverlayStage.Veil.FULL, stage.veilKind)
        assertEquals(1f, dot.alpha, 0f)
        screen = true
        overlay.update(hub.state)
        pass(400)
        val first = dot.alpha
        pass(450)
        assertNotEquals(first, dot.alpha)
        assertEquals(1f, stage.content.alpha, 0f)
        screen = false
        overlay.update(hub.state)
        pass(400)
        assertEquals(1f, dot.alpha, 0f)
        screen = true
        overlay.update(hub.state)
        pass(350)
        assertTrue(dot.alpha < 1f)
        overlay.dispatchWindowVisibilityChanged(View.INVISIBLE)
        pass(300)
        assertEquals(1f, dot.alpha, 0f)
        overlay.dispatchWindowVisibilityChanged(View.VISIBLE)
        pass(300)
        assertTrue(dot.alpha < 1f)
        click("Dismiss")
        assertFalse(stage.isShown)
        assertEquals(0, stage.content.childCount)
        assertEquals(0, stage.lampBytes)
    }

    @Test @Config(sdk = [23, 34])
    fun reducedMotionAndTheSameAnnouncementNextTime() {
        animationScale(0f)
        try {
            repeat(2) {
                center.handle("Under the sink", "Water leak", """{"priority":"critical"}""")
                layout()
                val words = announcement
                assertEquals("Critical. Water leak. Under the sink", words.contentDescription)
                assertEquals(1f, stage.content.alpha, 0f)
                pass(500)
                assertEquals(1f, dot.alpha, 0f)
                click("Dismiss")
                assertNull(words.contentDescription)
                assertFalse(stage.isShown)
            }
        } finally { animationScale(1f) }
    }

    @Test @Config(sdk = [23, 34])
    fun criticalDismissStillWorksWhenOfflineSetupCoversTheDashboard() {
        val root = overlay.parent as FrameLayout
        val ordinary = overlay.elevation
        val cover = View(root.context).apply {
            elevation = 22 * resources.displayMetrics.density // offline relays over Wi-Fi setup
            isClickable = true
        }
        center.handle("Kitchen", "Water leak", """{"priority":"critical"}""")
        layout()
        pass(400)
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        layout()
        val b = bounds(shown("Dismiss"))
        assertTrue(tap(root, b.exactCenterX(), b.exactCenterY()))
        assertTrue("the alert received the tap", hub.state.cards.isEmpty())
        assertEquals("ordinary notifications stay behind setup", ordinary, overlay.elevation, 0f)
    }

    @Test fun aPressOnOneAlertCannotAnswerAnotherOrPassThroughTheClosingStage() {
        center.handle("Kitchen", "Water leak", """{"priority":"critical"}""")
        layout()
        pass(400)
        assertTrue(tap(overlay, 4f, 4f))
        assertEquals(1, hub.state.cards.size)
        gesture(shown("Dismiss")) {
            center.handle("Hall", "Smoke", """{"priority":"critical","actions":[{"action":"mute","title":"Mute"}]}""")
            layout()
        }
        assertEquals(2, hub.state.cards.size)
        click("Mute")
        assertEquals("Water leak", hub.state.cards.single().notification.title)
        assertEquals(1, reports.size)
        val dismiss = shown("Dismiss")
        val b = bounds(dismiss)
        dismiss.performClick()
        assertTrue(hub.state.cards.isEmpty())
        assertTrue("a second tap stays here", tap(overlay, b.exactCenterX(), b.exactCenterY()))
        assertFalse(overlay.isShown)
    }

    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longWordsShrinkThenScrollAndANonTouchScreenShowsEveryPage() {
        val title = "Wasser unter der Spüle und hinter der Geschirrspülmaschine"
        val message = "Das Wasser läuft bis zum Kühlschrank. ".repeat(24)
        val e = NotificationStore({ 0L }).post(Notification(title, message, priority = Priority.CRITICAL), false).entry
        val state = NotificationsHub.State(cards = listOf(e), list = listOf(e))
        fun square() = Mockup.layout(overlay, 480, 480)
        fun body() = Mockup.label(overlay, title).parent.parent as android.widget.ScrollView
        hub.publish(state)
        square()
        Mockup.assertFullText(Mockup.label(overlay, title))
        Mockup.assertFullText(Mockup.label(overlay, message))
        assertTrue(body().canScrollVertically(1))
        assertTrue(bounds(shown("Dismiss")).bottom <= 480)
        body().scrollTo(0, 300)
        overlay.update(state)
        square()
        assertEquals(300, body().scrollY)
        overlay.input = Input.NONE
        overlay.update(state)
        square()
        assertEquals(0, body().scrollY)
        pass(8500)
        assertTrue(body().scrollY > 0)
    }

    // ------------------------------------------------------------------ live activities

    private val moreInfo = mutableListOf<String>()

    /** Lays the overlay out at this test's screen size, and lets what that posted run. */
    private fun layout() {
        val portrait = overlay.resources.configuration.screenWidthDp == 500
        fun once() = if (portrait) Mockup.layout(overlay.rootView, 750, 1334) else Mockup.layout(overlay.rootView)
        once()
        shadowOf(Looper.getMainLooper()).idle()
        once()
    }

    private fun live(title: String, tag: String, extra: String = "", message: String = "") {
        overlay.onMoreInfo = { moreInfo += it }
        center.handle(message, title, """{"live_update":true,"tag":"$tag"$extra}""")
        layout()
    }

    /** The badge or the card whose description starts with [title]. */
    private fun badge(title: String): View? {
        layout()
        return views(overlay).firstOrNull { it.isShown && it.contentDescription?.startsWith(title) == true }
    }

    private fun bounds(v: View) = android.graphics.Rect().also { v.getDrawingRect(it); overlay.offsetDescendantRectToMyCoords(v, it) }

    /** A finger down on [v]'s middle, moved by ([dx], [dy]) and lifted, after [holdMs]. */
    private fun gesture(v: View, dx: Float = 0f, dy: Float = 0f, holdMs: Long = 0, meanwhile: () -> Unit = {}) {
        val b = bounds(v)
        fun send(action: Int, k: Float) = MotionEvent.obtain(0, 0, action, b.exactCenterX() + dx * k, b.exactCenterY() + dy * k, 0).let { overlay.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (holdMs > 0) pass(holdMs)
        meanwhile()
        if (dx != 0f || dy != 0f) for (k in listOf(0.5f, 1f)) send(MotionEvent.ACTION_MOVE, k)
        send(MotionEvent.ACTION_UP, 1f)
        pass(500)
        layout()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private val expanded get() = views(overlay).any { it.isShown && it.contentDescription == "Collapse" }

    @Test
    fun aTapExpandsABadgeAndItCollapsesByItselfFifteenSecondsAfterTheLastTouch() {
        live("Washer", "washer", ""","actions":[{"action":"pause","title":"Pause"}]""", message = "Rinsing")
        assertFalse(shownText().contains("Rinsing"))
        gesture(badge("Washer")!!)
        assertTrue(shownText().containsAll(listOf("Washer", "Rinsing", "Pause")))
        pass(10_000)
        live("Washer", "washer", message = "Spinning")
        assertTrue("it follows its updates", expanded && shownText().contains("Spinning"))
        pass(5_000)
        assertFalse("an update is no touch", expanded)
        assertEquals("back to the badge", "Washer", badge("Washer")!!.contentDescription)
        gesture(badge("Washer")!!)
        pass(10_000)
        gesture(views(overlay).first { it is TextView && it.text.startsWith("Live") }, dy = 60f)
        pass(14_000)
        assertTrue("a touch starts the time over", expanded)
    }

    @Test
    fun theCrossASwipeAndTheEndOfTheActivityCloseTheCard() {
        live("Washer", "washer", message = "Rinsing")
        gesture(badge("Washer")!!)
        click("×")
        assertFalse(expanded)
        gesture(badge("Washer")!!)
        gesture(views(overlay).first { it is TextView && it.text == "Rinsing" }, dy = -200f)
        assertFalse(expanded)
        assertEquals("swiping the card hides nothing", 1, hub.state.live.size)
        gesture(badge("Washer")!!)
        assertTrue(expanded)
        center.handle("clear_notification", "", """{"tag":"washer"}""")
        assertFalse(expanded)
        assertNull(badge("Washer"))
    }

    @Test
    fun aTapOnTheCardOpensItsPageElseMoreInfoElseCloses() {
        live("Washer", "washer", ""","url":"/lovelace/laundry","entity_id":"sensor.washer"""", message = "Rinsing")
        assertTrue("a live url never opens by itself", pages.isEmpty())
        gesture(badge("Washer")!!)
        gesture(views(overlay).first { it is TextView && it.text == "Rinsing" })
        assertEquals(listOf<String?>("http://homeassistant.local:8123/lovelace/laundry"), pages)
        assertTrue(moreInfo.isEmpty())
        overlay.back()

        live("Washer", "washer", ""","entity_id":"sensor.washer"""", message = "Rinsing")
        gesture(badge("Washer")!!)
        gesture(views(overlay).first { it is TextView && it.text == "Rinsing" })
        assertEquals(listOf("sensor.washer"), moreInfo)

        live("Washer", "washer", message = "Rinsing")
        gesture(badge("Washer")!!)
        gesture(views(overlay).first { it is TextView && it.text == "Rinsing" })
        assertFalse(expanded)
        assertEquals(1, moreInfo.size)
    }

    @Test
    fun holdingABadgeOpensMoreInfoOrTheCardWithoutAnEntity() {
        live("Washer", "washer", ""","entity_id":"sensor.washer"""")
        gesture(badge("Washer")!!, holdMs = 600)
        assertEquals(listOf("sensor.washer"), moreInfo)
        assertFalse(expanded)
        live("Dryer", "dryer")
        gesture(badge("Dryer")!!, holdMs = 600)
        assertTrue(expanded)
    }

    @Test fun liftingTheFirstFingerDoesNotTurnTheSecondIntoASwipe() {
        fun fingers(v: View) {
            fun send(action: Int, vararg ids: Int) {
                val props = Array(ids.size) { MotionEvent.PointerProperties().apply { id = ids[it] } }
                val coords = Array(ids.size) { MotionEvent.PointerCoords().apply { x = 5f + ids[it] * 150f; y = 5f } }
                val e = MotionEvent.obtain(0, 10, action, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
                v.dispatchTouchEvent(e)
                e.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 0)
            send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1)
            send(MotionEvent.ACTION_POINTER_UP, 0, 1)
            send(MotionEvent.ACTION_MOVE, 1)
            send(MotionEvent.ACTION_UP, 1)
            pass(300)
        }
        live("Washer", "washer")
        fingers(badge("Washer")!!)
        assertFalse(expanded)
        assertEquals(1, hub.state.live.size)
        center.handle("m", "Door", "")
        layout()
        fingers(views(overlay).single { it.javaClass.simpleName == "NotificationCard" })
        assertEquals(1, hub.state.cards.size)
    }

    @Test fun shortDragsFollowTheFingerAndReturnUnlessMotionIsOff() {
        live("Washer", "washer")
        center.handle("m", "Door", "")
        layout()
        pass(300)
        val card = views(overlay).single { it.javaClass.simpleName == "NotificationCard" }
        val washer = badge("Washer")!!
        try {
            for (scale in listOf(1f, 0f)) {
                animationScale(scale)
                for (v in listOf(card, washer)) {
                    fun send(action: Int, x: Float) {
                        val e = MotionEvent.obtain(0, 10, action, x, 5f, 0)
                        v.dispatchTouchEvent(e)
                        e.recycle()
                    }
                    send(MotionEvent.ACTION_DOWN, 5f)
                    send(MotionEvent.ACTION_MOVE, 45f)
                    assertEquals(40f * scale, v.translationX, 0f)
                    send(MotionEvent.ACTION_UP, 45f)
                    pass(300)
                    assertEquals(0f, v.translationX, 0f)
                }
            }
        } finally { animationScale(1f) }
    }

    @Test @Config(sdk = [23, 34])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dismissedPillsKeepMovingAlongTheSwipeAndGuardTheOldSpotEvenWithMotionOff() {
        // Step through the fade instead of letting Robolectric finish it at the first idle.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        fun swipe(tag: String, dx: Float, dy: Float, animate: Boolean) {
            animationScale(if (animate) 1f else 0f)
            live(tag, tag)
            pass(300)
            val pill = badge(tag)!!
            val b = bounds(pill)
            fun send(action: Int, x: Float, y: Float) {
                val e = MotionEvent.obtain(0, 10, action, b.exactCenterX() + x, b.exactCenterY() + y, 0)
                overlay.dispatchTouchEvent(e)
                e.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 0f, 0f)
            send(MotionEvent.ACTION_MOVE, dx, dy)
            if (animate) {
                assertEquals(dx, pill.translationX, .1f)
                assertEquals(dy, pill.translationY, .1f)
            }
            send(MotionEvent.ACTION_UP, dx, dy)
            assertTrue(hub.state.live.isEmpty())
            if (animate) {
                repeat(6) { pass(16) }
                val moved = pill.translationX * dx + pill.translationY * dy
                assertTrue("the pill keeps moving: $tag at ${pill.translationX}, ${pill.translationY}, alpha ${pill.alpha}", moved > dx * dx + dy * dy)
                assertTrue("the pill fades as it moves: ${pill.alpha}", pill.alpha in 0.01f..0.99f)
            } else assertFalse(pill.isAttachedToWindow)
            assertTrue(tap(overlay, b.exactCenterX(), b.exactCenterY()))
            pass(200)
            assertFalse(pill.isAttachedToWindow)
            assertFalse(tap(overlay, b.exactCenterX(), b.exactCenterY()))
        }
        try {
            swipe("washer", -150f, 0f, true)
            swipe("dryer", 150f, 0f, true)
            swipe("car", 0f, -55f, true)
            swipe("oven", 150f, 0f, false)
        } finally { animationScale(1f) }
    }

    @Test
    fun aSwipeSidewaysOrUpHidesABadgeAndAShortOneSpringsBack() {
        live("Washer", "washer")
        live("Dryer", "dryer")
        gesture(badge("Washer")!!, dx = 40f)
        assertEquals(2, hub.state.live.size)
        assertEquals(0f, badge("Washer")!!.translationX, 0f)
        gesture(badge("Washer")!!, dx = 200f)
        assertEquals(listOf("Dryer"), hub.state.live.map { it.notification.title })
        gesture(badge("Dryer")!!, dy = -200f)
        assertTrue(hub.state.live.isEmpty())
        assertEquals("both stay in the list", 2, hub.state.list.size)
    }

    @Test
    fun anUpdateUnderAFingerDoesNotLoseTheTouch() {
        live("Washer", "washer", ""","critical_text":"40%"""")
        gesture(badge("Washer")!!, dx = 200f) { live("Washer", "washer", ""","critical_text":"41%"""") }
        assertTrue("the swipe hid the activity as it is now", hub.state.live.isEmpty())
        live("Dryer", "dryer", ""","critical_text":"40%"""")
        gesture(badge("Dryer")!!, dx = 40f) { live("Dryer", "dryer", ""","critical_text":"41%"""") }
        assertEquals("drawn once the finger lifts", "Dryer, 41%", badge("Dryer")!!.contentDescription)
    }

    @Test
    fun moreThanThreeGoBehindACountThatOpensTheList() {
        for (t in listOf("Washer", "Dryer", "Car", "Parcel", "Oven")) live(t, t.lowercase())
        assertEquals(listOf("Oven", "Parcel", "Car", "+2"), shownText())
        click("+2")
        assertTrue(overlay.listOpen)
        assertNull("the row goes while the list is open", views(overlay).firstOrNull { it.isShown && it is TextView && it.text == "+2" })
        assertFalse("only live ones: nothing to clear", shownText().contains("Clear all"))
        assertFalse("and nothing to count", shownText().any { it.contains("Show all") })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the plain mode's letters are 1 px wide
    fun theRowStaysBesideTheCardsAndOutOfTheTimersWay() {
        live("Washer", "washer")
        val alone = bounds(badge("Washer")!!)
        assertEquals(overlay.width / 2f, alone.exactCenterX(), 1f)
        overlay.keepClear = android.graphics.RectF(600f, 20f, 840f, 180f)
        assertTrue("below the dock", bounds(badge("Washer")!!).top >= 180)
        overlay.keepClear = android.graphics.RectF(0f, 20f, 100f, 180f)
        assertEquals("a dock at the side is in nobody's way", alone, bounds(badge("Washer")!!))
        overlay.keepClear = null
        center.handle("m", "Door", "")
        // What the 360 dp card and its margin leave of 960 dp, at 1.5 px a dp.
        assertEquals("centred in what the card leaves", (960 - 376) * 1.5f / 2, bounds(badge("Washer")!!).exactCenterX(), 1f)
        for (title in listOf("Dryer", "Car", "Parcel")) live(title, title.lowercase())
        val row = views(overlay).filter { it.isShown && it.contentDescription != null && it.contentDescription != "Close" }.map(::bounds).toList()
        assertTrue("$row", row.first().left >= 24 && row.last().right <= (960 - 376) * 1.5f)
    }

    @Test
    @Config(qualifiers = Mockup.PORTRAIT)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the plain mode's letters are 1 px wide
    fun inPortraitTheRowWaitsForTheCardsAndSitsUnderThePill() {
        for (t in listOf("Washing machine", "Tumble dryer", "Car in the garage")) live(t, t, ""","critical_text":"About 20 min left"""")
        val row = views(overlay).filter { it.isShown && it.contentDescription != null }.map(::bounds).toList()
        assertTrue("$row fits ${overlay.width}", row.all { it.left >= 0 && it.right <= overlay.width })
        center.handle("m", "Door", "")
        center.handle("m", "Gate", "")
        assertNull(badge("Car"))
        pass(16_000).also { t += 16_000 }
        overlay.update(hub.state)
        val under = bounds(badge("Car")!!)
        val pill = bounds(views(overlay).first { it is TextView && it.isShown && it.text == "2 notifications" })
        assertTrue("the pill that stays ($pill) doesn't hide the badges ($under)", under.top >= pill.bottom)
    }

    @Test
    fun withoutTouchTheBadgesTakeNoTap() {
        overlay.input = Input.NONE
        for (t in listOf("Washer", "Dryer", "Car", "Parcel")) live(t, t.lowercase())
        assertEquals(listOf("Parcel", "Car", "Dryer", "+1"), shownText())
        assertTrue(clickableShown().isEmpty())
        val b = bounds(badge("Car")!!)
        assertFalse(overlay.takesTouchOverIdle(b.exactCenterX(), b.exactCenterY()))
    }

    @Test
    fun aClockStepsInPlaceAndOnlyWhileTheScreenIsOn() {
        var on = true
        overlay.screenOn = { on }
        live("Washer", "washer", ""","chronometer":true,"when":3725,"when_relative":true""")
        val pill = badge("Washer")!!
        val value = views(pill).filterIsInstance<TextView>().last()
        assertEquals("1:02:05", value.text.toString())
        t = 1_000
        pass(1_000)
        assertEquals("1:02:04", value.text.toString())
        assertEquals("Washer, 1:02:04", pill.contentDescription)
        assertTrue("the same views", badge("Washer") === pill)
        on = false
        overlay.update(hub.state)
        val dark = views(badge("Washer")!!).filterIsInstance<TextView>().last()
        t = 60_000
        pass(60_000)
        assertEquals("no steps in the dark", "1:02:04", dark.text.toString())
    }

    @Test
    fun aViewOrACriticalAlertHidesTheBadges() {
        live("Washer", "washer")
        center.handle("m", "Smoke", """{"tag":"smoke","priority":"critical"}""")
        assertNull(badge("Washer"))
        center.handle("clear_notification", "", """{"tag":"smoke"}""")
        assertTrue(badge("Washer") != null)
        center.handle("m", "Door", """{"url":"/dashboard-door/0"}""")
        assertNull(badge("Washer"))
    }

    private fun shown(text: String) = views(overlay).first { it.isShown && it is TextView && it.text.toString() == text }

    @Test
    fun aBadgeSwipesUpWithinTheScreen() {
        live("Washer", "washer")
        gesture(badge("Washer")!!, dy = -27f) // past Robolectric's 24 px touch slop, short of half the way up
        assertEquals("a nudge springs back", 1, hub.state.live.size)
        gesture(badge("Washer")!!, dy = -bounds(badge("Washer")!!).exactCenterY())
        assertTrue("the finger can't go past the top edge", hub.state.live.isEmpty())
    }

    @Test
    fun aLiveUpdateDoesNotLoseATouchOnSomethingElse() {
        fun update() = live("Washer", "washer", ""","critical_text":"${t++}%"""")
        update()
        center.handle("m", "Door", """{"tag":"door","actions":[{"action":"open","title":"Open"}]}""")
        layout()
        gesture(shown("Open")) { update() }
        assertEquals("a card's button", listOf("open" to "door"), reports.map { it.action to it.tag })

        center.handle("m", "Smoke", """{"tag":"smoke","priority":"critical"}""")
        layout()
        gesture(shown("Dismiss")) { update() }
        assertTrue("the critical alert's", hub.state.cards.isEmpty())

        center.handle("m", "Porch", """{"url":"/dashboard-door/0"}""")
        layout()
        gesture(shown("Back now")) { update() }
        assertNull("the view's", hub.state.page)

        gesture(badge("Washer")!!, dx = 200f)
        overlay.openList()
        layout()
        gesture(shown("Washer")) { update() }
        assertFalse("a row of the list", overlay.listOpen)
        assertEquals(1, hub.state.live.size)

        overlay.openList()
        layout()
        gesture(shown("Notifications")) { live("Washer: done", "washer") }
        assertTrue("the list shows what changed once the finger lifts", shownText().contains("Washer: done"))
    }

    @Test
    fun theCardGoesBesideATimerBoardThatLeavesNoRoomUnderIt() {
        live("Washer", "washer", ""","image":"/local/washer.png"""", message = "Rinsing")
        gesture(badge("Washer")!!)
        fun card() = bounds(views(overlay).first { it.isShown && it is TextView && it.text == "Rinsing" }.parent.parent.parent as View)
        val alone = card()
        val board = android.graphics.RectF(495f, 24f, 945f, 510f) // five timers on the S1
        overlay.keepClear = board
        layout()
        assertTrue("${card()} beside $board", card().right <= board.left && card().left >= 0 && card().width() >= 240 * 1.5f)
        overlay.keepClear = null
        layout()
        assertEquals(alone, card())
    }

    @Test fun theLiveClockResumesAfterTheTimerBoardSqueezesTheCardToTheLeft() {
        live("Washer", "washer", ""","chronometer":true,"when":0,"when_relative":true""")
        center.handle("m", "Door", "")
        assertNotNull(badge("Washer"))
        overlay.keepClear = android.graphics.RectF(760f, 15f, 1440f, 705f)
        assertNull(badge("Washer"))
        t += 60_000
        pass(2_000)
        overlay.keepClear = null
        val back = badge("Washer")!!.contentDescription
        t += 1_000
        pass(1_100)
        assertNotEquals(back, badge("Washer")!!.contentDescription)
    }

    @Test
    fun theBadgesWaitWhileTheTimersLeaveNoRoom() {
        live("Washer", "washer", ""","chronometer":true,"when":0,"when_relative":true""")
        // Six timers on the S1 with Hide timers up, at the top and at the bottom.
        for (timers in listOf(android.graphics.RectF(495f, 27f, 945f, 670f), android.graphics.RectF(495f, 50f, 945f, 693f))) {
            overlay.keepClear = timers
            assertNull("$timers", badge("Washer"))
            t += 60_000
            pass(3_000)
            val waiting = views(overlay).first { it.contentDescription?.startsWith("Washer") == true }
            val stopped = waiting.contentDescription
            overlay.keepClear = null
            val back = badge("Washer")
            assertNotNull("back once there is room", back)
            assertNotEquals("its clock stood still while nobody saw it, and has caught up", stopped, back!!.contentDescription)
        }
    }

    @Test
    fun aNewThemeKeepsTheOpenListWhereItWasScrolled() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        val before = prefs.overlayTheme
        try {
            for (i in 1..12) center.handle("m", "Door $i", "")
            overlay.openList()
            layout()
            fun list() = generateSequence(shown("Door 6").parent) { it.parent }.filterIsInstance<android.widget.ScrollView>().first()
            list().scrollTo(0, 200)
            prefs.overlayTheme = "dune/light"
            Mockup.idle()
            layout()
            assertEquals(Themes.INK_DARK, ink("Door 6"))
            assertEquals(200, list().scrollY)
        } finally { prefs.overlayTheme = before }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // the pill's real width
    fun theCardGoesLeftOfATimerBoardWhileAFoldedNotificationsPillIsAtTheRight() {
        live("Washer", "washer", ""","image":"/local/washer.png"""", message = "Rinsing")
        for (s in listOf("Door", "Gate")) center.handle("m", s, "")
        pass(16_000).also { t += 16_000 }
        overlay.update(hub.state)
        layout()
        assertTrue(shownText().contains("2 notifications"))
        val board = android.graphics.RectF(495f, 24f, 945f, 510f) // five timers on the S1
        overlay.keepClear = board
        gesture(badge("Washer")!!)
        val card = bounds(shown("Rinsing").parent.parent.parent as View)
        assertTrue("$card beside $board", card.right <= board.left && card.left >= 0 && card.width() >= 240 * 1.5f)
    }

    @Test
    fun anActivityBehindTheCountShowsWhenItIsTappedInTheList() {
        for (s in listOf("Washer", "Dryer", "Car", "Parcel")) live(s, s.lowercase())
        assertNull(badge("Washer"))
        click("+1")
        layout()
        val row = shown("Washer")
        // The fourth row is under the fold: scrolled to, as a person would.
        val list = generateSequence(row.parent) { it.parent }.filterIsInstance<android.widget.ScrollView>().first()
        list.scrollTo(0, list.getChildAt(0).height)
        assertTrue("on screen", bounds(list).contains(bounds(row)))
        gesture(row)
        assertFalse(overlay.listOpen)
        assertEquals(listOf("Washer", "Parcel", "Car", "+1"), shownText())
    }

    @Test
    fun aTouchActsOnWhatHomeAssistantSentLast() {
        val pause = ""","actions":[{"action":"pause","title":"Pause","uri":"/lovelace/pause"}]"""
        live("Washer", "washer", pause)
        gesture(badge("Washer")!!)
        gesture(shown("Pause")) { live("Washer", "washer") }
        assertTrue("the button is gone: no page and no event", pages.isEmpty() && reports.isEmpty())

        live("Washer", "washer", pause)
        gesture(shown("Pause")) { live("Washer", "washer", pause.replace("lovelace/pause", "lovelace/laundry")) }
        assertEquals(listOf("pause" to "washer"), reports.map { it.action to it.tag })
        assertEquals("its link as it is now", listOf<String?>("http://homeassistant.local:8123/lovelace/laundry"), pages)
        overlay.back()
        pages.clear()
        layout()
        click("×")

        live("Dryer", "dryer", ""","url":"/lovelace/old"""", message = "Drying")
        gesture(badge("Dryer")!!)
        gesture(shown("Drying")) { live("Dryer", "dryer", message = "Drying") }
        assertTrue("the card's link is gone", pages.isEmpty())

        gesture(badge("Dryer")!!) {
            center.handle("clear_notification", "", """{"tag":"dryer"}""")
            live("Dryer", "dryer", message = "Drying")
        }
        assertFalse("a tap as it ended doesn't expand the next one", expanded)
    }

    @Test
    fun aSwipeCountsWhileAnUpdateWaitsToBeDrawn() {
        live("Washer", "washer")
        drawLater = true
        gesture(badge("Washer")!!, dx = 200f) { center.handle("m", "Washer: 50%", """{"live_update":true,"tag":"washer"}""") }
        assertTrue(hub.state.live.isEmpty())
    }

    @Test
    fun openingAnotherFromTheListClosesTheCard() {
        live("Washer", "washer", message = "Rinsing")
        live("Dryer", "dryer")
        gesture(badge("Dryer")!!, dx = 200f)
        gesture(badge("Washer")!!)
        overlay.openList()
        layout()
        gesture(shown("Dryer"))
        assertFalse(expanded)
        assertEquals(listOf("Dryer", "Washer"), shownText())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the plain mode's letters are 1 px wide
    fun aClockThatGetsWiderMakesTheRowFindItsPlaceAgain() {
        live("Dryer", "dryer")
        live("Washer", "washer", ""","chronometer":true,"when":-3599,"when_relative":true""")
        val before = bounds(badge("Washer")!!)
        val dock = android.graphics.RectF(0f, 20f, before.left - 1f, 180f)
        overlay.keepClear = dock
        assertEquals("just beside the dock", before, bounds(badge("Washer")!!))
        pass(700)
        gesture(badge("Dryer")!!, dx = 40f) {
            t += 1_000
            pass(400) // the step comes while the finger is down, before it counts as held
            assertEquals("nothing moves under a finger", before, bounds(badge("Washer")!!))
        }
        val after = badge("Washer")!!
        assertEquals("Washer, 1:00:00", after.contentDescription)
        assertTrue("${bounds(after)} clear of $dock", bounds(after).left >= dock.right || bounds(after).top >= dock.bottom)
    }

    /** CodeRabbit on #3969: updates that come faster than the picture loads left the card without one. */
    @Test
    fun aLiveCardKeepsItsPictureThroughUpdates() {
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val asked = java.util.concurrent.LinkedBlockingQueue<String>()
        val answers = java.util.concurrent.Semaphore(0)
        val root = overlay.parent as FrameLayout
        val o = NotificationOverlay(root.context, hub, images = dev.glassworks.notifications.NotificationImages { url ->
            asked += url
            answers.acquire()
            dev.glassworks.notifications.ImageFetch.Ok(png, "image/png")
        }, now = { t })
        root.removeView(overlay)
        root.addView(o, FrameLayout.LayoutParams(-1, -1))
        o.dispatchWindowVisibilityChanged(View.VISIBLE)
        hub.addListener { s -> o.update(s) }
        fun print(percent: Int, camera: String = "printer") = center.handle("", "Print", """{"live_update":true,"tag":"print","image":"/api/camera_proxy/camera.$camera","progress":$percent,"progress_max":100}""")
        fun settle() { Mockup.layout(root.rootView); shadowOf(Looper.getMainLooper()).idle(); Mockup.layout(root.rootView) }
        fun picture() = views(o).any { it.isShown && it.javaClass.simpleName == "Rounded" }
        fun until(what: String, ok: () -> Boolean) {
            val end = System.currentTimeMillis() + 5_000
            while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(5); settle() }
        }
        fun next(): String { until("a picture is asked for") { asked.isNotEmpty() }; return asked.remove() }
        print(1)
        settle()
        views(o).first { it.isShown && it.contentDescription?.startsWith("Print") == true }.performClick()
        settle()
        assertTrue(next().endsWith("camera.printer"))
        // The update comes first, then the picture asked for before it.
        print(2); settle()
        assertTrue("one at a time", asked.isEmpty())
        answers.release()
        until("the picture is there") { picture() }
        assertTrue("then the update's", next().endsWith("camera.printer"))
        print(3); settle()
        assertTrue("it stays while the next one loads", picture())
        answers.release(2)
        assertTrue(next().endsWith("camera.printer"))
        settle()
        // Another address: the old picture isn't its.
        print(4, camera = "door"); settle()
        assertFalse("not the other camera's picture", picture())
        assertTrue(next().endsWith("camera.door"))
        answers.release()
        until("the new address's picture") { picture() }
        Thread.sleep(50); settle()
        assertTrue("nothing changed: nothing more to load", asked.isEmpty())
    }

    @Test
    fun anOverlayMadeLaterShowsWhatIsAlreadyThere() {
        live("Washer", "washer")
        val root = overlay.parent as FrameLayout
        root.removeView(overlay)
        val next = NotificationOverlay(root.context, hub, images = null, now = { t })
        root.addView(next, FrameLayout.LayoutParams(-1, -1))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(views(next).any { it.contentDescription == "Washer" })
    }

    private fun cut(v: TextView) = (0 until v.layout.lineCount).sumOf { v.layout.getEllipsisCount(it) }

    /** The half view's bar is 240 dp wide on a square panel: its title, the time and the whole button are on the screen. */
    private fun halfBarFits(w: Int, h: Int, language: String, close: String, closes: String) {
        Language.setProfile(language)
        val events = halfHooks()
        center.handle("m", "Türklingel am Seiteneingang", """{"url":"/dashboard-door/0","timeout":90,"size":"half"}""")
        repeat(2) { Mockup.layout(overlay.rootView, w, h); shadowOf(Looper.getMainLooper()).idle() }
        Mockup.layout(overlay.rootView, w, h)
        val button = bounds(shown(close))
        val time = bounds(shown(closes))
        val title = bounds(shown("Türklingel am Seiteneingang"))
        val where = "$w x $h, $language: title $title, time $time, button $button"
        for (r in listOf(button, time, title)) assertTrue(where, r.left >= w / 2 && r.right <= w && r.bottom <= overlay.height)
        assertTrue("$where: words to read", title.width() >= w / 2 * 2 / 5 - 20)
        assertEquals("$where: the whole time", 0, cut(shown(closes) as TextView))
        assertFalse(where, android.graphics.Rect.intersects(button, time) || android.graphics.Rect.intersects(button, title))
        val page = Regex("area Rect\\(\\d+, 0 - \\d+, (\\d+)\\)").findAll(events.joinToString()).last().groupValues[1].toInt()
        assertTrue("$where: the page ends at $page, over the bar", page <= minOf(title.top, button.top) && page >= overlay.height / 2)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aHalfViewsBarFitsASquarePanel() = halfBarFits(480, 480, "de", "Schließen", "Schließt in 1:30")

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi", fontScale = 2f) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aHalfViewsBarFitsASquarePanelWithLargeText() = halfBarFits(480, 480, "de", "Schließen", "Schließt in 1:30")

    @Test @Config(qualifiers = "w480dp-h480dp-hdpi", fontScale = 2f) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aHalfViewsBarFitsADenserSquarePanelWithLargeText() = halfBarFits(720, 720, "pt-BR", "Fechar", "Fecha em 1:30")

    /** At 200 % on a square panel the heading stays whole and the list has most of the sheet. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi", fontScale = 2f) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theListHasRoomWithLargeText() {
        Language.setProfile("de")
        for (title in listOf("Paket an der Haustür", "Garage offen", "Fenster offen")) center.handle("Seit 20 Minuten.", title, "")
        overlay.openList()
        Mockup.layout(overlay.rootView, 480, 480)
        val heading = views(overlay).filterIsInstance<TextView>().first { it.text.toString() == "Benachrichtigungen" }
        assertEquals("in one piece", 1, heading.lineCount)
        val list = views(overlay).filterIsInstance<android.widget.ScrollView>().first { it.isShown && it.width > 300 }
        assertTrue("the list has ${list.height} px", list.height >= 240)
        val clear = bounds(shown("Alle löschen"))
        assertFalse("$clear", android.graphics.Rect.intersects(clear, bounds(heading)))
        assertTrue(views(list).any { (it as? TextView)?.text?.toString() == NotificationsDefinition.KEPT })
    }

    /** A card can stay for hours: it says how old it is, and a screen reader doesn't hear each minute. */
    @Test
    fun aCardGetsOlderOnTheScreen() {
        center.handle("m", "Washer", """{"priority":"high"}""")
        layout()
        assertTrue("${shownText()}", "Important · now" in shownText())
        fun says() = views(overlay).single { it.javaClass.simpleName == "NotificationCard" }.accessibilityLiveRegion
        for (v in listOf(View.GONE, View.VISIBLE)) overlay.dispatchWindowVisibilityChanged(v)
        assertEquals("a card that turned the screen on is still read out", View.ACCESSIBILITY_LIVE_REGION_POLITE, says())
        t = 125_000
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(61))
        assertTrue("${shownText()}", "Important · 2 min ago" in shownText())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, says())
        // Under the list nobody sees it: it counts on once it's back.
        fun line() = views(overlay).filterIsInstance<TextView>().single { it.text.startsWith("Important · ") }.text.toString()
        overlay.openList()
        t = 300_000
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(3))
        assertEquals("Important · 2 min ago", line())
        overlay.closeList()
        assertEquals("Important · 5 min ago", line())
    }

    /** A shard's pairing code under a card that takes the screen, and a shard's own screen with its close button in the corner. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theCardLeavesRoomForAShard() {
        center.handle((1..30).joinToString(" ") { "A long message that fills the card." }, "Washer", "")
        fun card(): android.graphics.Rect { Mockup.layout(overlay.rootView, 480, 480); return bounds(views(overlay).single { it.javaClass.simpleName == "NotificationCard" }) }
        val alone = card()
        assertTrue("$alone", alone.bottom > 300)
        overlay.room(android.util.Size(468, 300), false)
        assertTrue("${card()}", card().bottom <= 240 && shown("×").isShown)
        overlay.room(null, true)
        assertTrue("${card()}", card().top >= 12 + 56)
        overlay.room(null, false)
        assertEquals(alone, card())
    }

    /** Both layers as on a panel: the notification gives way, and another panel's code comes to rest whole under it. */
    @Test @Config(qualifiers = "w480dp-h536dp-mdpi", fontScale = 2f) @GraphicsMode(GraphicsMode.Mode.NATIVE) // 480 under Robolectric's title bar
    fun aPairingCodeIsWholeUnderANotification() {
        val layer = FrameLayout(overlay.context)
        (overlay.parent as ViewGroup).addView(layer, 0, FrameLayout.LayoutParams(-1, -1))
        val shards = dev.glassworks.shards.ShardOverlays().apply { attach(layer, { false }, {}) }
        overlay.onOccupied = { column, dock, live -> shards.keepClear(column, dock, live) }
        shards.onRoom = { overlay.room(it, false) }
        center.handle("It has been open for 20 minutes. Rain is expected within the hour, so close it before you leave the house.", "The garage door is open",
            """{"actions":[{"action":"a","title":"Close it"}]}""")
        fun pass(ms: Long) { Mockup.layout(overlay.rootView, 480, 536); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms)) }
        pass(500)
        fun card(of: View, name: String) = views(of).single { it.javaClass.simpleName == name }.let { v ->
            android.graphics.Rect(0, 0, v.width, v.height).also { (of as ViewGroup).offsetDescendantRectToMyCoords(v, it); it.offset(v.translationX.toInt(), v.translationY.toInt()) }
        }
        val alone = card(overlay, "NotificationCard")
        // Core keeps a shard's side of it to itself.
        val told: (() -> Unit) -> Unit = { it() }
        val intercom = Class.forName("dev.glassworks.shards.ShardOverlays\$Host").constructors.single { it.parameterCount == 5 }
            .newInstance(shards, "intercom", "Intercom", null, told) as dev.glassworks.shard.OverlayHost
        // A little taller than what the notification leaves of its own accord, whatever the font.
        intercom.show(View(overlay.context).apply { minimumHeight = 150 }, dev.glassworks.shard.OverlayOptions(60_000))
        val seen = (1..8).map { pass(100); card(overlay, "NotificationCard") to card(layer, "ShardCard") }
        val (note, code) = seen.last()
        assertEquals("$seen", 12 to 468, note.left to note.right)
        assertTrue("the notification gives way: $alone, $seen", note.bottom < alone.bottom)
        assertTrue("$seen", code.top >= note.bottom && code.bottom <= 468)
        assertTrue("$seen", views(layer).filterIsInstance<android.widget.ScrollView>().none { it.canScrollVertically(1) })
        assertEquals("$seen", seen.last(), seen[5])
        shards.detach(layer)
    }

    /** A line of its own size, not the picture's empty frame, and words a person can use. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun aPictureThatCantBeShownTakesALineAndSaysWhatToDo() {
        for ((problem, says) in listOf(
            java.net.SocketTimeoutException("timeout") to "No picture: Home Assistant took too long to send it",
            java.net.ConnectException("refused") to "No picture: check that Home Assistant is running and this panel is online",
        )) {
            val images = HaImages({ "http://homeassistant.local:8123" }, { "made-up" }, { _, _, _ -> throw problem })
            val held = java.util.concurrent.CountDownLatch(1)
            val root = Mockup.show(FrameLayout(Mockup.activity()))
            val o = NotificationOverlay(root.context, hub, { url -> held.await(); images.fetch(url) }, { 0L })
            root.addView(o, FrameLayout.LayoutParams(-1, -1))
            o.dispatchWindowVisibilityChanged(View.VISIBLE)
            center.handle("On the porch", "Parcel", """{"image":"/api/camera_proxy/camera.porch"}""")
            o.update(hub.state)
            fun says() = views(o).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
            assertFalse("${says()}", "Loading" in says())
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
            assertTrue("${says()}", "Loading" in says())
            held.countDown()
            val end = System.currentTimeMillis() + 5_000
            while (says !in says() && System.currentTimeMillis() < end) { Thread.sleep(10); Mockup.idle() }
            assertTrue("${says()}", says in says())
            Mockup.layout(o.rootView, 480, 480)
            val line = views(o).filterIsInstance<TextView>().single { it.text.toString() == says }
            assertTrue("${line.height} px", line.height < 100)
            hub.clearAll()
        }
    }

    /** "+2" is drawn: Android scrolls a single centered line to its words right before the first frame, which a picture taken without one doesn't show. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi", fontScale = 2f) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theNumberOfMoreBadgesIsDrawn() {
        for (n in 1..4) center.handle("", "A washing machine with a long name $n", """{"live_update":true,"tag":"t$n","critical_text":"32:0$n"}""")
        Mockup.layout(overlay.rootView, 480, 480)
        val more = views(overlay).filterIsInstance<TextView>().single { it.isShown && it.text.startsWith("+") }
        more.forceLayout()
        more.measure(View.MeasureSpec.makeMeasureSpec(more.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(more.height, View.MeasureSpec.EXACTLY))
        more.viewTreeObserver.dispatchOnPreDraw()
        val b = Bitmap.createBitmap(more.width, more.height, Bitmap.Config.ARGB_8888)
        more.draw(android.graphics.Canvas(b).apply { translate(-more.scrollX.toFloat(), 0f) })
        val light = (0 until b.width).sumOf { x -> (0 until b.height).count { y -> android.graphics.Color.red(b.getPixel(x, y)) > 200 } }
        assertTrue("$light light pixels, scrolled to ${more.scrollX} of ${more.layout.width}, ${more.text}", light > 20)
    }

    /** A keyboard or a remote shows where it is, and a finger never sees that. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theButtonWithTheFocusHasALineAroundIt() {
        center.handle("m", "Door", """{"actions":[{"action":"lock","title":"Lock"}]}""")
        layout()
        for (v in listOf(shown("Lock"), shown("Dismiss"))) {
            fun picture() = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
            val without = picture()
            assertTrue(v.requestFocusFromTouch())
            assertFalse(without.sameAs(picture()))
            v.clearFocus()
        }
    }
}
