/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.OpenDecoders
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Language
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayStage
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardOverlaysTest {
    @get:Rule val frames = FreshFrames()
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = lazy { org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup() }
    private val layer = FrameLayout(app)
    private var quiet = false
    private var wakes = 0
    private val manager = ShardOverlays().apply { attach(layer, { quiet }, { wakes++ }) }
    private val host = manager.Host("hello", "Hello") { it() }
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val urgent = OverlayOptions(urgent = true, wakeScreen = true)

    private fun timedFrames() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
    }

    private fun advance(ms: Int) = repeat(ms / 5) { loop.idleFor(Duration.ofMillis(5)) }

    @After fun stop() {
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        manager.detach(layer)
        if (controller.isInitialized()) controller.value.pause().stop().destroy()
        loop.idle()
        OpenDecoders.forgetForTests()
        Language.reset()
    }

    @Test fun aCardIsWhereItShowsAndNowhereElse() {
        val activity = controller.value.get()
        val window = FrameLayout(activity)
        activity.setContentView(window)
        val cards = ShardOverlays().apply { attach(window, { quiet }, {}) }
        loop.idle()
        val at = IntArray(2).also(window::getLocationInWindow)
        val middle = at[0] + window.width - 75f to at[1] + 65f
        assertFalse(cards.cardAt(middle.first, middle.second))
        val card = cards.Host("hello", "Hello") { it() }.showText("Title", "Message", OverlayOptions(5_000))
        loop.idle()
        assertTrue(cards.cardAt(middle.first, middle.second))
        assertFalse("the dashboard beside it", cards.cardAt(at[0] + 2f, at[1] + 2f))
        card.dismiss()
        assertFalse(cards.cardAt(middle.first, middle.second))
    }

    private fun place(w: Int = 1440, h: Int = 720): ShardCard {
        layer.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layer.layout(0, 0, w, h)
        return (layer.getChildAt(0) as FrameLayout).getChildAt(0) as ShardCard
    }

    @Test @Config(qualifiers = "mdpi")
    fun tallCardsFitLeftOrUnderOrWaitAndClearTheDockAndLiveRow() {
        val view = View(app).apply { minimumHeight = 600 }
        val handle = host.show(view, OverlayOptions(5000))
        val card = place()
        assertEquals(1064, card.left)
        manager.keepClear(RectF(1064f, 16f, 1424f, 210f), null, null)
        assertEquals(696, place().left)
        // Under a notification's card on a square panel it scrolls in what's left. Only without room for that it waits.
        manager.keepClear(RectF(12f, 12f, 468f, 210f), null, null)
        assertEquals(View.VISIBLE, place(480, 480).visibility)
        assertEquals(218 to 468, card.top to card.bottom)
        manager.keepClear(RectF(12f, 12f, 468f, 400f), null, null)
        assertEquals(View.INVISIBLE, place(480, 480).visibility)
        assertFalse(handle.isShowing)
        manager.keepClear(null, RectF(170f, 12f, 310f, 58f), RectF(110f, 66f, 370f, 112f))
        place(480, 480)
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(120, card.top)
        assertEquals(468, card.bottom)
        assertTrue(handle.isShowing)
        manager.keepClear(null, null, null)
        assertEquals(12, place(480, 480).top)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun backSkipsCardsWaitingForRoomEvenBeforeTheirFirstLayout() {
        layer.layout(0, 0, 480, 480)
        manager.keepClear(RectF(12f, 12f, 468f, 352f), null, null)
        val options = OverlayOptions(5000)
        val short = host.show(View(app).apply { minimumHeight = 10 }, options)
        val other = manager.Host("scanner", "Scanner") { it() }
        val tall = other.show(View(app).apply { minimumHeight = 420 }, options)
        assertFalse(tall.isShowing)
        assertTrue(short.isShowing)
        assertTrue(manager.back())
        assertFalse(short.isShowing)
        assertFalse(manager.back())
        loop.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, layer.childCount)
        assertFalse(tall.isShowing)
        manager.keepClear(null, null, null)
        assertTrue(tall.isShowing)
        assertTrue(manager.back())
        assertFalse(tall.isShowing)
    }

    @Test fun onlyAnUrgentCardAsksForRoomUntilItIsGoneForGood() {
        val heard = mutableListOf<Boolean>()
        controller.value.get().setContentView(layer)
        manager.onUrgent = { heard += it }
        timedFrames()
        host.showText("Title", "Message", OverlayOptions(5_000)).dismiss()
        assertEquals(emptyList<Boolean>(), heard)
        val call = host.show(View(app), urgent)
        call.update(View(app), urgent)
        assertEquals(listOf(true), heard)
        advance(600)
        call.dismiss()
        assertEquals("it still fades", listOf(true), heard)
        advance(600)
        assertEquals(listOf(true, false), heard)
    }

    /** #5539: a call's picture is decoded in the shard, and ends when its view leaves the window. */
    @Test fun aCallsCardGoesBeforeTheAppEndsAndTheShardGetsTimeToFreeItsDecoder() {
        val window = FrameLayout(controller.value.get())
        controller.value.get().setContentView(window)
        val cards = ShardOverlays().apply { attach(window, { quiet }, {}) }
        loop.idle()
        var dismissals = 0
        val call = cards.Host("intercom", "Intercom") { it() }
        val picture = View(app)
        val options = OverlayOptions(urgent = true, ownDismiss = true, onDismissed = { dismissals++ })
        call.show(picture, options)
        loop.idle()
        assertTrue(picture.isAttachedToWindow)
        var ended = false
        OpenDecoders.releaseThen { ended = true }
        assertFalse("off the screen at once, whatever its stage does on the way out", picture.isAttachedToWindow)
        loop.idleFor(Duration.ofMillis(ShardOverlays.PICTURE_ENDS_MS - 50))
        assertFalse(ended)
        assertEquals(1, dismissals)
        assertFalse("no new card comes up meanwhile", call.show(View(app), options).isShowing)
        loop.idleFor(Duration.ofMillis(50))
        assertTrue(ended)
        cards.detach(window)
    }

    @Test fun aSmallCardStaysSmallWhileTheAppEnds() {
        val small = View(app)
        val card = host.show(small, OverlayOptions(5_000))
        val other = OpenDecoders.opened("test") { }
        var ended = false
        OpenDecoders.releaseThen { ended = true }
        val picture = View(app)
        card.update(picture, urgent)
        assertNull("no picture starts", picture.parent)
        assertNotNull("the card stays", small.parent)
        assertFalse(manager.urgentShowing())
        other.close()
        loop.idle()
        assertTrue("and it adds no wait", ended)
    }

    @Test fun onlyACardThatFillsTheScreenHoldsUpTheEnd() {
        val short = host.showText("Title", "Message", urgent)
        assertFalse("the panel's own words", OpenDecoders.any)
        short.dismiss()
        val view = View(app)
        val card = host.show(view, OverlayOptions(5_000))
        assertFalse("a small card", OpenDecoders.any)
        card.update(view, urgent)
        assertTrue(OpenDecoders.any)
        card.update(view, OverlayOptions(5_000))
        loop.idleFor(Duration.ofMillis(ShardOverlays.PICTURE_ENDS_MS))
        assertFalse("small again", OpenDecoders.any)
        card.update(view, urgent)
        card.update(View(app), urgent)
        card.dismiss()
        assertTrue("just gone: its decoder may still be open", OpenDecoders.any)
        loop.idleFor(Duration.ofMillis(ShardOverlays.PICTURE_ENDS_MS))
        assertFalse(OpenDecoders.any)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun aWaitingCardCanBecomeAnUrgentStage() {
        layer.layout(0, 0, 480, 480)
        manager.keepClear(RectF(12f, 12f, 468f, 460f), null, null)
        val view = View(app)
        val handle = host.show(view, OverlayOptions(5000))
        assertFalse(handle.isShowing)
        handle.update(view, urgent)
        assertTrue(handle.isShowing)
        assertTrue(manager.urgentShowing())
        assertTrue(manager.back())
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun dismissalBySwipeCrossBackAndTalkBackRunsOnceEach() {
        Language.setProfile("de")
        var dismissed = 0
        repeat(4) { i ->
            val handle = host.showText("Gruß", "Willkommen", OverlayOptions(5000) { dismissed++ })
            val card = place()
            assertEquals("Schließen", card.cross.contentDescription)
            assertTrue(card.cross.width >= 44 && card.cross.height >= 44)
            when (i) {
                0 -> swipe(card, 20f)
                1 -> card.cross.performClick()
                2 -> assertTrue(manager.back())
                else -> assertTrue(card.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null))
            }
            assertFalse(handle.isShowing)
            handle.dismiss()
            loop.idle()
            assertEquals(i + 1, dismissed)
        }
    }

    private fun swipe(card: ShardCard, y: Float) {
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(0, 0, action, x, y, 0)
            card.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 40f)
        send(MotionEvent.ACTION_MOVE, 100f)
        send(MotionEvent.ACTION_MOVE, 160f)
        send(MotionEvent.ACTION_UP, 160f)
    }

    @Test @Config(qualifiers = "mdpi")
    fun theShardKeepsItsOwnDragAndAButtonOnAnOldWideTallViewIsReachable() {
        val slider = android.widget.SeekBar(app)
        val handle = host.show(slider, OverlayOptions(5000))
        val card = place()
        swipe(card, card.across.top + 55f)
        assertTrue(handle.isShowing)
        var dragged = false
        val custom = View(app).apply {
            minimumHeight = 80
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_MOVE) dragged = true
                true
            }
        }
        handle.update(custom, OverlayOptions(5000))
        place()
        swipe(card, 80f)
        assertTrue(dragged && handle.isShowing)
        val button = TextView(app).apply { text = "Done" }
        val wide = FrameLayout(app).apply {
            layoutParams = FrameLayout.LayoutParams(520, 850)
            addView(button, FrameLayout.LayoutParams(80, 48, android.view.Gravity.BOTTOM or android.view.Gravity.RIGHT))
        }
        handle.update(wide, OverlayOptions(5000))
        place(480, 480)
        assertEquals(520, wide.width)
        assertTrue(card.across.canScrollHorizontally(1))
        val down = card.across.parent as android.widget.ScrollView
        assertTrue(down.canScrollVertically(1))
        card.across.scrollTo(520, 0)
        down.scrollTo(0, 850)
        assertEquals(card.across.width, button.right - card.across.scrollX)
        assertEquals(down.height, button.bottom - down.scrollY)
        swipe(card, 100f)
        assertTrue(handle.isShowing)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun largeGermanTextWrapsAndNoTouchCardsLeaveOnTheirOwn() {
        RuntimeEnvironment.setFontScale(1.3f)
        try {
            Language.setProfile("de")
            manager.input = Input.NONE
            val title = "Wohnzimmerbeleuchtungssteuerung".repeat(3)
            val handle = host.showText(title, "Bitte warten", OverlayOptions(1000))
            val card = place(480, 480)
            assertEquals(View.GONE, card.cross.visibility)
            val label = texts(card).single { it.text == title }
            assertTrue(label.lineCount > 1)
            assertEquals(title.length, label.layout.getLineEnd(label.lineCount - 1))
            loop.idleFor(1, TimeUnit.SECONDS)
            assertFalse(handle.isShowing)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "mdpi")
    fun promotingAndReturningRestoresEachSizeWithoutRestylingTheShardsOwnText() {
        val theme = PanelShardTheme(app)
        val title = theme.title(app, "Call")
        val body = theme.body(app, "Kitchen")
        val plain = TextView(app).apply { textSize = 21f }
        val view = LinearLayout(app).apply { addView(title); addView(body); addView(plain) }
        val card = host.show(view, OverlayOptions(5000))
        fun sizes() = listOf(title.textSize, body.textSize, plain.textSize)
        assertEquals(listOf(18f, 14f, 21f), sizes())
        card.update(view, urgent)
        assertEquals(listOf(26f, 19f, 21f), sizes())
        card.update(view, OverlayOptions(5000))
        assertEquals(listOf(18f, 14f, 21f), sizes())
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun tallCardsUseTheRoomOnEitherSideOfTheTimerDock() {
        host.show(View(app).apply { minimumHeight = 960 }, OverlayOptions(5000))
        for ((w, h) in listOf(480 to 480, 1440 to 720)) {
            val margin = if (w == 480) 12 else 16
            val dock = RectF(w - 180f, 16f, w - 16f, 64f)
            manager.keepClear(null, dock, null)
            val card = place(w, h)
            assertEquals(View.VISIBLE, card.visibility)
            assertEquals(72, card.top)
            assertEquals(h - margin, card.bottom)
            manager.keepClear(null, RectF(w - 180f, h - 64f, w - 16f, h - 16f), null)
            place(w, h)
            assertEquals(View.VISIBLE, card.visibility)
            assertEquals(margin, card.top)
            assertEquals(h - 72, card.bottom)
            assertTrue((card.across.parent as View).canScrollVertically(1))
        }
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun aNestedWideRowCanScrollAndOnlyANewViewResetsBothAxes() {
        fun wrapper() = FrameLayout(app).apply {
            setPadding(7, 0, 9, 0)
            addView(FrameLayout(app).apply {
                addView(TextView(app).apply { text = "Done" }, FrameLayout.LayoutParams(80, 48, android.view.Gravity.RIGHT))
            }, FrameLayout.LayoutParams(520, 900).apply { setMargins(3, 0, 5, 0) })
        }
        val options = OverlayOptions(5000)
        val view = wrapper()
        val handle = host.show(view, options)
        val card = place(480, 480)
        val down = card.across.parent as View
        card.across.scrollTo(999, 0)
        down.scrollTo(0, 75)
        handle.update(view, options)
        place(480, 480)
        assertEquals(544 - card.across.width, card.across.scrollX)
        assertEquals(75, down.scrollY)
        handle.update(wrapper(), options)
        place(480, 480)
        assertEquals(0, card.across.scrollX)
        assertEquals(0, down.scrollY)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun theShardKeepsItsOwnTypePaddingAndColorsAcrossDismissalAndTheStage() {
        val theme = PanelShardTheme(app)
        val title = theme.title(app, "Kitchen").apply {
            textSize = 44f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.1f
            setTextColor(Color.RED)
        }
        val fill = GradientDrawable()
        val button = theme.button(app, "Start", ButtonKind.PRIMARY).apply {
            background = fill
            setPadding(0, 0, 0, 0)
            minimumHeight = 75
        }
        val view = LinearLayout(app).apply { addView(title); addView(button) }
        fun checkCard() {
            assertEquals(44f, title.textSize, 0f)
            assertSame(android.graphics.Typeface.MONOSPACE, title.typeface)
            assertEquals(0.1f, title.letterSpacing, 0f)
            assertEquals(Color.RED, title.currentTextColor)
            assertSame(fill, button.background)
            assertEquals(0, button.paddingLeft)
            assertEquals(75, button.minimumHeight)
        }
        val options = OverlayOptions(5000)
        host.show(view, options).dismiss()
        checkCard()
        val handle = host.show(view, options)
        checkCard()
        handle.update(view, urgent)
        assertEquals(44f, title.textSize, 0f)
        assertNotSame(fill, button.background)
        handle.update(view, options)
        checkCard()
        handle.update(view, urgent)
        handle.dismiss()
        checkCard()
    }

    @Test @Config(sdk = [23, 34], qualifiers = "w1440dp-h720dp-land-mdpi")
    @Suppress("DEPRECATION")
    fun aNewCardOrReplacementSpeaksOnceAndATickingLabelStaysQuiet() {
        val screen = Screen()
        val manager = screen.activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java)!!
        val accessibility = shadowOf(manager)
        accessibility.setEnabled(true)
        fun said() = accessibility.sentAccessibilityEvents.filter {
            it.eventType == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT
        }.map { it.text.joinToString("") }
        val options = OverlayOptions(5000)
        val host = screen.overlays.Host("hello", "Hello") { it() }
        fun label() = PanelShardTheme(screen.activity).title(screen.activity, "Ready")
        val first = label()
        val card = host.show(first, options)
        screen.layout()
        val surface = (screen.shards.getChildAt(0) as FrameLayout).getChildAt(0)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, surface.accessibilityLiveRegion)
        assertEquals(listOf("Hello, Ready"), said())
        first.text = "4"
        card.update(first, options)
        screen.layout()
        assertEquals(1, said().size)
        card.update(label(), options)
        screen.layout()
        assertEquals(listOf("Hello, Ready", "Hello, Ready"), said())
        screen.overlays.detach(screen.shards)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "w1440dp-h720dp-land-mdpi")
    @Suppress("DEPRECATION")
    fun announcementsIncludeCustomTitlesButOnlyReadTheBodyOfShowText() {
        val screen = Screen()
        val ctx = screen.activity
        val accessibility = shadowOf(ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)!!)
        accessibility.setEnabled(true)
        val theme = PanelShardTheme(ctx)
        val options = OverlayOptions(5000)
        val wifi = screen.overlays.Host("guestwifi", "Guest Wi-Fi") { it() }
        val password = theme.body(ctx, "Example only")
        val card = wifi.show(LinearLayout(ctx).apply {
            contentDescription = "Private details"
            addView(View(ctx).apply { contentDescription = "Scan code" })
            addView(LinearLayout(ctx).apply {
                addView(theme.title(ctx, "Birch Guest"))
                addView(password)
                addView(theme.body(ctx, "Scan with your phone"))
            })
        }, options)
        screen.layout()
        assertEquals("Example only", password.text.toString())
        card.dismiss()
        val intercom = screen.overlays.Host("intercom", "Intercom") { it() }
        intercom.show(LinearLayout(ctx).apply {
            addView(theme.title(ctx, "Pair with Kitchen"))
            addView(theme.body(ctx, "Check the pairing code"))
            addView(theme.button(ctx, "Confirm", ButtonKind.PRIMARY))
        }, options)
        screen.layout()
        intercom.showText("Paired", "You can call Kitchen", options)
        screen.layout()
        assertEquals(listOf("Guest Wi-Fi, Birch Guest", "Intercom, Pair with Kitchen", "Intercom, Paired, You can call Kitchen"),
            accessibility.sentAccessibilityEvents.filter {
                it.eventType == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT
            }.map { it.text.joinToString("") })
        screen.overlays.detach(screen.shards)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "mdpi")
    fun dismissKeepsEditsMadeWhileTheCardWasShowing() {
        val theme = PanelShardTheme(app)
        val title = theme.title(app, "Title")
        val body = theme.body(app, "Body")
        val button = theme.button(app, "Action", ButtonKind.PRIMARY)
        val view = LinearLayout(app).apply { addView(title); addView(body); addView(button) }
        val card = host.show(view, OverlayOptions(5000))
        assertEquals(18f, title.textSize, 0f)
        title.textSize = 30f
        title.typeface = android.graphics.Typeface.MONOSPACE
        title.letterSpacing = 0.1f
        button.setPadding(1, 2, 3, 4)
        button.minimumHeight = 53
        card.dismiss()
        assertEquals(30f, title.textSize, 0f)
        assertSame(android.graphics.Typeface.MONOSPACE, title.typeface)
        assertEquals(0.1f, title.letterSpacing, 0f)
        assertEquals(53, button.minimumHeight)
        assertEquals(3, button.paddingRight)
        assertEquals(19f, body.textSize, 0f)
        assertEquals(16f, button.textSize, 0f)
    }

    @Test @Config(sdk = [23, 34], qualifiers = "w1440dp-h720dp-land-mdpi")
    fun aNotificationMovesTheCardByTranslationUnlessMotionIsOff() {
        val screen = Screen()
        timedFrames()
        val cards = screen.overlays
        val handle = cards.Host("hello", "Hello") { it() }.showText("Title", "Body", OverlayOptions(5000))
        screen.layout()
        advance(300)
        val card = (screen.shards.getChildAt(0) as FrameLayout).getChildAt(0)
        val column = RectF(1064f, 16f, 1424f, 210f)
        cards.keepClear(column, null, null)
        assertEquals(218, card.top)
        assertEquals(16f, card.y, 0.1f)
        advance(120)
        assertTrue(card.y in 20f..214f)
        advance(145)
        assertEquals(218f, card.y, 0.1f)
        cards.keepClear(null, null, null)
        assertEquals(218f, card.y, 0.1f)
        advance(270)
        assertEquals(16f, card.y, 0.1f)
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            cards.keepClear(column, null, null)
            assertEquals(218f, card.y, 0.1f)
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
        handle.dismiss()
        cards.detach(screen.shards)
    }

    @Test fun quietHoldsOrdinaryOverlaysWithoutWakingAndUrgentOnesStillShow() {
        quiet = true
        val other = manager.Host("call", "Call") { it() }
        val greeting = host.showText("Title", "Message", OverlayOptions(5_000, wakeScreen = true))
        assertFalse(greeting.isShowing)
        assertEquals(0, wakes)
        val call = other.show(FrameLayout(app), urgent)
        assertTrue(call.isShowing)
        assertEquals(1, wakes)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertTrue(greeting.isShowing)
        assertEquals(2, wakes)
        quiet = true
        loop.idleFor(4, TimeUnit.SECONDS)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(greeting.isShowing)
        assertTrue(call.isShowing)
        assertEquals(1, layer.childCount)
    }

    @Test fun eachShardHasItsOwnRollingLimitIncludingUrgentRequests() {
        repeat(6) { assertTrue(host.show(View(app), if (it % 2 == 0) urgent else OverlayOptions(500)).isShowing) }
        assertEquals(1, layer.childCount)
        var refused = 0
        assertFalse(host.show(View(app), OverlayOptions(urgent = true) { refused++ }).isShowing)
        loop.idle()
        assertEquals(1, refused)
        assertTrue(manager.Host("call", "Call") { it() }.show(View(app), urgent).isShowing)
        loop.idleFor(60, TimeUnit.SECONDS)
        assertTrue(host.show(View(app), urgent).isShowing)
    }

    @Test fun ordinaryOverlaysHaveABoundedDeadlineEvenAcrossUpdates() {
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions() }
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions(0) }
        val first = FrameLayout(app)
        val overlay = host.show(first, OverlayOptions(Long.MAX_VALUE))
        loop.idleFor(299, TimeUnit.SECONDS)
        assertTrue(overlay.isShowing)
        overlay.update(View(app), urgent)
        assertNull(first.parent)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(overlay.isShowing)
    }

    @Test fun thePanelOwnsTheNameAndCloseEvenForCustomContent() {
        Language.setProfile("de")
        var closed = 0
        val first = host.show(View(app), OverlayOptions(1_000) { closed++ })
        val second = host.show(FrameLayout(app), OverlayOptions(urgent = true) { closed++ })
        first.dismiss()
        assertFalse(first.isShowing)
        val labels = texts(layer)
        assertTrue(labels.any { it.text.toString() == "Hello" })
        labels.single { it.text.toString() == "Schließen" }.performClick()
        second.dismiss()
        loop.idle()
        assertEquals(2, closed)
        assertEquals(0, layer.childCount)
        host.stop()
        assertFalse(host.show(View(app), urgent).isShowing)
    }

    @Test fun customButtonAndBackEachDismissAnUrgentCardExactlyOnce() {
        Language.setProfile("en")
        var closed = 0
        val options = OverlayOptions(urgent = true, ownDismiss = true) { closed++ }
        val decline = TextView(app).apply { text = "Decline" }
        val call = host.show(decline, options)
        decline.setOnClickListener { call.dismiss() }
        assertEquals(listOf("Hello", "Decline"), visibleLabels())
        decline.performClick()
        assertFalse(manager.back())
        loop.idle()
        assertEquals(1, closed)
        val next = host.show(View(app), options)
        assertTrue(manager.back())
        next.dismiss()
        loop.idle()
        assertEquals(2, closed)
    }

    @Test fun textAlwaysHasCloseAndAnUpdatedCustomActionKeepsTheOriginalCap() {
        Language.setProfile("en")
        val own = OverlayOptions(Long.MAX_VALUE, ownDismiss = true)
        val overlay = host.showText("Title", "Body", own)
        assertTrue("×" in visibleLabels())
        overlay.update(View(app), own)
        assertFalse("×" in visibleLabels())
        loop.idleFor(299, TimeUnit.SECONDS)
        overlay.update(View(app), urgent)
        assertTrue("Close" in visibleLabels())
        overlay.update(View(app), own)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(overlay.isShowing)
    }

    @Test fun backOnlyDismissesTheTopVisibleCardEvenWhenQuietReordersThem() {
        quiet = true
        val waiting = host.show(View(app), OverlayOptions(5_000, ownDismiss = true))
        assertFalse(manager.back())
        val call = manager.Host("call", "Call") { it() }.show(View(app), urgent)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertTrue(waiting.isShowing)
        assertTrue(manager.back())
        assertFalse(waiting.isShowing)
        assertTrue(call.isShowing)
        assertTrue(manager.back())
        assertFalse(manager.back())
    }

    private fun visibleLabels() = texts(layer).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** The activity's layers (MainActivity): the shard layer at 8 dp, the settings menu over it at 24 dp. */
    private inner class Screen {
        val activity = controller.value.get()
        private val dp = activity.resources.displayMetrics.density
        val shards = object : FrameLayout(activity) {
            override fun getWindowVisibility() = VISIBLE // Robolectric reports GONE even on a resumed activity.
        }.apply { elevation = 8f * dp }
        var menuTouches = 0
        val menu = View(activity).apply {
            elevation = 24f * dp
            isClickable = true
            setOnTouchListener { _, _ -> menuTouches++; true }
        }
        val root = FrameLayout(activity).apply {
            addView(shards, FrameLayout.LayoutParams(-1, -1))
            addView(menu, FrameLayout.LayoutParams(-1, -1))
        }
        val overlays = ShardOverlays().apply {
            // What MainActivity does: the menu closes for an urgent card.
            attach(shards, { false }, {}, { menu.visibility = View.GONE })
        }

        init {
            activity.setContentView(root)
            layout()
        }

        fun texts(text: String) = texts(root).filter { it.text.toString() == text }

        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1440, 720)
        }

        fun touch(x: Float, y: Float, action: Int) {
            val t = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(t, t, action, x, y, 0)
            root.dispatchTouchEvent(event)
            event.recycle()
        }

        /** A tap at the middle of [v], as the screen would deliver it: to the root, which picks the topmost child. */
        fun tap(v: View) {
            layout()
            val at = IntArray(2).also(v::getLocationInWindow)
            val rootAt = IntArray(2).also(root::getLocationInWindow)
            val x = (at[0] - rootAt[0] + v.width / 2).toFloat()
            val y = (at[1] - rootAt[1] + v.height / 2).toFloat()
            touch(x, y, MotionEvent.ACTION_DOWN)
            touch(x, y, MotionEvent.ACTION_UP)
            // A view's click runs posted after the touch's up.
            loop.idle()
        }
    }

    private fun stage(root: View): OverlayStage? = when (root) {
        is OverlayStage -> root
        is ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { stage(root.getChildAt(it)) }
        else -> null
    }

    @Test @Config(sdk = [23, 34])
    fun releasedIntercomGetsTheWholeStageWithItsOriginalAnswerAndDecline() {
        val screen = Screen()
        val ctx = screen.activity
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        val theme = PanelShardTheme(ctx)
        var answered = 0
        // Intercom 1.1.0 supplies a vertical LinearLayout without layout params and two filled SDK buttons.
        val answer = theme.button(ctx, "Answer", ButtonKind.POSITIVE).apply { setOnClickListener { answered++ } }
        val decline = theme.button(ctx, "Decline", ButtonKind.NEGATIVE)
        val old = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(theme.title(ctx, "Someone's calling"))
            addView(theme.body(ctx, "Kitchen"))
            addView(LinearLayout(ctx).apply {
                addView(answer, LinearLayout.LayoutParams(0, theme.buttonHeightPx, 1f))
                addView(decline, LinearLayout.LayoutParams(0, theme.buttonHeightPx, 1f))
            }, -1, -2)
        }
        val overlay = call.show(old, OverlayOptions(urgent = true, wakeScreen = true, ownDismiss = true))
        screen.layout()
        val stage = checkNotNull(stage(screen.root))
        assertEquals(OverlayStage.Veil.FULL, stage.veilKind)
        assertEquals(1440, stage.width)
        assertEquals(720, stage.height)
        assertTrue(old.width <= 520 * ctx.resources.displayMetrics.density)
        val at = IntArray(2).also(screen.shards::getLocationInWindow)
        assertTrue(screen.overlays.cardAt(at[0] + 1f, at[1] + 1f))
        assertTrue(screen.overlays.cardAt(at[0] + 1439f, at[1] + 719f))
        assertTrue(screen.overlays.urgentShowing("other"))
        assertFalse(screen.overlays.urgentShowing("intercom"))
        var dashboardTouches = 0
        screen.root.setOnTouchListener { _, _ -> dashboardTouches++; true }
        screen.touch(2f, 2f, MotionEvent.ACTION_DOWN)
        screen.touch(2f, 2f, MotionEvent.ACTION_UP)
        assertEquals(0, dashboardTouches)
        screen.tap(answer)
        assertEquals(1, answered)
        assertTrue(screen.overlays.back())
        assertFalse(overlay.isShowing)
        assertFalse(screen.overlays.urgentShowing())
        assertEquals(0, stage.lampBytes)
        screen.overlays.detach(screen.shards)
    }

    @Test fun promotingTheSameViewOnlyUsesTheFullWidthForAnExplicitMatchParentHeight() {
        val screen = Screen()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        val dp = screen.activity.resources.displayMetrics.density
        for (wide in listOf(false, true)) {
            val view = TextView(screen.activity).apply {
                text = "Kitchen"
                if (wide) layoutParams = FrameLayout.LayoutParams(-1, -1)
            }
            val overlay = call.show(view, OverlayOptions(5_000))
            screen.layout()
            val ordinaryHeight = view.height
            overlay.update(view, urgent)
            screen.layout()
            assertEquals(if (wide) screen.root.width - (32 * dp).toInt() else (520 * dp).toInt(), view.width)
            if (!wide) assertEquals(ordinaryHeight, view.height)
            overlay.dismiss()
        }
        screen.overlays.detach(screen.shards)
    }

    @Test fun aPressOnTheLastCallCannotReachTheNextCallOrTheDashboard() {
        val screen = Screen()
        timedFrames()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        var dashboard = 0
        screen.root.setOnTouchListener { _, _ -> dashboard++; true }
        val options = OverlayOptions(urgent = true, ownDismiss = true)
        val first = View(screen.activity).apply { minimumHeight = 200; isClickable = true }
        val overlay = call.show(first, options)
        screen.layout()
        screen.touch(720f, 360f, MotionEvent.ACTION_DOWN)
        var presses = 0
        val next = View(screen.activity).apply {
            minimumHeight = 200
            setOnClickListener { presses++; postDelayed({ overlay.dismiss() }, 400L) }
        }
        overlay.update(next, options)
        screen.layout()
        screen.touch(720f, 360f, MotionEvent.ACTION_UP)
        loop.idle()
        assertEquals(0, presses)
        screen.tap(next)
        advance(10) // Dispatch the posted click after the first traversal.
        assertEquals(1, presses)
        // On a busy panel the SIP thread confirms Decline well after the original touch.
        advance(400)
        assertFalse(overlay.isShowing)
        fun tap() {
            screen.layout()
            screen.touch(720f, 360f, MotionEvent.ACTION_DOWN)
            screen.touch(720f, 360f, MotionEvent.ACTION_UP)
        }
        tap()
        assertEquals(0, dashboard)
        advance(240)
        assertEquals(View.GONE, checkNotNull(stage(screen.root)).visibility)
        tap()
        assertEquals(0, dashboard)
        advance(80)
        tap()
        assertTrue(dashboard > 0)
        screen.overlays.detach(screen.shards)
    }

    @Test @Config(qualifiers = "w1440dp-h720dp-land-mdpi")
    fun quietMotionGuardsOnlyTheOldCardForTwoHundredMillisEvenWithoutAnimation() {
        val screen = Screen()
        screen.menu.visibility = View.GONE
        timedFrames()
        val cards = screen.overlays
        val host = cards.Host("hello", "Hello") { it() }
        val options = OverlayOptions(5000)
        try {
            for (scale in listOf(1f, 0f)) {
                Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
                val handle = host.showText("Title", "Body", options)
                screen.layout()
                val card = (screen.shards.getChildAt(0) as FrameLayout).getChildAt(0)
                assertEquals(if (scale == 0f) 1f else 0f, card.alpha, 0f)
                advance(300)
                handle.update(TextView(app).apply { text = "Changed" }, options)
                screen.layout()
                assertEquals(1f, card.alpha, 0f)
                assertFalse(screen.shards.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0)))
                handle.dismiss()
                assertTrue(cards.guards(1200f, 38f))
                assertFalse(cards.guards(20f, 38f))
                advance(195)
                assertTrue(cards.guards(1200f, 38f))
                advance(10)
                assertFalse(cards.guards(1200f, 38f))
            }
        } finally {
            cards.detach(screen.shards)
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test @Config(qualifiers = "w1440dp-h720dp-land-mdpi")
    fun liftingOnThePreviousCardsCrossCannotDismissAnUpdate() {
        val screen = Screen()
        screen.menu.visibility = View.GONE
        val options = OverlayOptions(5000)
        val host = screen.overlays.Host("hello", "Hello") { it() }
        val overlay = host.showText("Title", "Message", options)
        screen.layout()
        screen.touch(1390f, 40f, MotionEvent.ACTION_DOWN)
        overlay.update(TextView(app).apply { text = "Updated" }, options)
        screen.layout()
        screen.touch(1390f, 40f, MotionEvent.ACTION_UP)
        loop.idle()
        assertTrue(overlay.isShowing)
        screen.overlays.detach(screen.shards)
    }

    @Test fun onlyTheEmptyStageFadesOutAndBackDoesNotReachTheDashboard() {
        val screen = Screen()
        timedFrames()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        val view = TextView(screen.activity).apply { text = "Kitchen" }
        val overlay = call.show(view, urgent)
        val stage = checkNotNull(stage(screen.root))
        assertEquals(0f, stage.content.alpha, 0f)
        advance(140)
        assertTrue(stage.content.alpha in 0.1f..0.9f)
        advance(105)
        assertTrue(stage.content.alpha < 1f) // 245 ms into the 260 ms entrance.
        advance(35)
        assertEquals(1f, stage.content.alpha, 0f)
        assertTrue(screen.overlays.back())
        assertFalse(overlay.isShowing)
        assertNull(view.parent)
        assertEquals(0, stage.content.childCount)
        advance(100)
        assertTrue(stage.content.alpha in 0.01f..0.99f)
        assertTrue(screen.overlays.back())
        assertTrue(screen.overlays.cardAt(1f, 1f))
        advance(65)
        assertTrue(stage.content.alpha > 0f) // 165 ms into the 180 ms exit.
        assertSame(stage, stage(screen.root))
        advance(35)
        assertEquals(0, screen.shards.childCount)
        assertEquals(0, stage.lampBytes)
        assertFalse(screen.overlays.back())
        screen.overlays.detach(screen.shards)
    }

    @Test fun aNewCallCanBeAnsweredOnItsFirstFrameEvenDuringTheLastFade() {
        val screen = Screen()
        timedFrames()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        val first = call.show(View(screen.activity), urgent)
        advance(140)
        first.dismiss()
        assertTrue(screen.overlays.back())
        var answered = false
        val answer = PanelShardTheme(app).button(app, "Answer", ButtonKind.POSITIVE).apply {
            setOnClickListener { answered = true }
        }
        val next = call.show(answer, urgent)
        assertEquals(1, screen.shards.childCount)
        screen.tap(answer)
        advance(10)
        assertTrue(answered)
        advance(350)
        assertTrue(next.isShowing)
        next.dismiss()
        screen.overlays.detach(screen.shards)
        assertEquals(0, screen.shards.childCount)
        advance(350)
        assertFalse(screen.overlays.cardAt(1f, 1f))
    }

    @Test fun failureMessageStaysOnTopOfTheLeavingStage() {
        val screen = Screen()
        timedFrames()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        call.show(View(screen.activity), urgent)
        advance(320)
        val message = call.showText("Kitchen", "Unavailable", OverlayOptions(8_000))
        assertTrue(message.isShowing)
        assertEquals(2, screen.shards.childCount)
        advance(250)
        assertNull(stage(screen.root))
        assertTrue(message.isShowing)
        assertTrue(screen.overlays.back())
        assertFalse(message.isShowing)
        screen.overlays.detach(screen.shards)
    }

    @Test fun slowerFadeKeepsTheStagePastTheDoubleTapGuard() {
        val screen = Screen()
        timedFrames()
        val scale = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        scale.invoke(null, 2f)
        try {
            val call = screen.overlays.Host("intercom", "Intercom") { it() }
            val overlay = call.show(View(screen.activity), urgent)
            advance(550)
            val stage = checkNotNull(stage(screen.root))
            screen.tap(stage)
            overlay.dismiss()
            advance(340)
            assertSame(stage, stage(screen.root))
            assertEquals(View.VISIBLE, stage.visibility)
            assertTrue(stage.content.alpha > 0f)
            advance(40)
            assertEquals(0, screen.shards.childCount)
        } finally {
            scale.invoke(null, 1f)
            screen.overlays.detach(screen.shards)
        }
    }

    @Test fun reducedMotionStillBlocksASecondTapForThreeHundredMilliseconds() {
        val screen = Screen()
        timedFrames()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val call = screen.overlays.Host("intercom", "Intercom") { it() }
            var dashboard = false
            screen.root.setOnTouchListener { _, _ -> dashboard = true; true }
            val overlay = call.show(View(screen.activity), urgent)
            val stage = checkNotNull(stage(screen.root))
            screen.tap(stage)
            overlay.dismiss()
            assertEquals(View.GONE, stage.visibility)
            advance(290)
            screen.tap(screen.root)
            assertFalse(dashboard)
            advance(20)
            screen.tap(screen.root)
            assertTrue(dashboard)
            assertEquals(0, screen.shards.childCount)
        } finally {
            screen.overlays.detach(screen.shards)
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun reducedMotionSkipsBothFades() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val screen = Screen()
        try {
            val call = screen.overlays.Host("intercom", "Intercom") { it() }
            val overlay = call.show(View(screen.activity), urgent)
            assertEquals(1f, checkNotNull(stage(screen.root)).content.alpha, 0f)
            overlay.dismiss()
            assertEquals(0, screen.shards.childCount)
        } finally {
            screen.overlays.detach(screen.shards)
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun onlyUrgentCustomViewsUseStageColorsAndTheSameViewCanGoBackToGlass() {
        val theme = PanelShardTheme(app)
        val view = LinearLayout(app)
        val title = theme.title(app, "Kitchen")
        val body = theme.body(app, "Someone's calling")
        val buttons = ButtonKind.entries.associateWith { theme.button(app, it.name, it) }
        view.addView(title)
        view.addView(body)
        buttons.values.forEach(view::addView)
        val plain = OverlayOptions(5000)
        val overlay = host.showText("Title", "Body", urgent)
        assertNull(stage(layer))
        for (ground in listOf(0xff647888.toInt(), 0xff767676.toInt(), Color.BLACK, Color.WHITE)) {
            manager.theme = { Themes.Pick(Themes.ha(Themes.Palette(Color.CYAN, Color.YELLOW, ground)), Themes.luminance(ground) < 0.18) }
            overlay.update(view, urgent)
            val look = checkNotNull(stage(layer)).look
            assertEquals(ground, look.ground)
            assertEquals(look.ink, title.currentTextColor)
            assertEquals(look.hint, body.currentTextColor)
            for ((kind, button) in buttons) {
                val fill = (button.background as GradientDrawable).color!!.defaultColor
                assertTrue(kind.name, Themes.contrast(button.currentTextColor, fill) >= 4.5)
                if (kind == ButtonKind.POSITIVE) assertEquals(if (look.isLight) 0xff15803d.toInt() else 0xff34d399.toInt(), fill)
            }
            overlay.update(view, plain)
            assertNull(stage(layer))
            assertEquals(theme.textPrimary, title.currentTextColor)
            assertEquals(theme.textSecondary, body.currentTextColor)
        }
    }

    @Test fun anUrgentCardClosesTheSettingsMenuAndTakesTheTap() {
        val screen = Screen()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        var answered = 0
        val answer = TextView(screen.activity).apply { text = "Answer"; setOnClickListener { answered++ } }
        val card = call.show(FrameLayout(screen.activity).apply { addView(answer, 400, 120) }, urgent)
        loop.idle()
        assertTrue(card.isShowing)
        assertEquals("the menu closed for it", View.GONE, screen.menu.visibility)
        screen.tap(answer)
        assertEquals(1, answered)
        assertEquals(0, screen.menuTouches)

        // The person opens the menu again mid-call: an update to the call's card leaves it open.
        screen.menu.visibility = View.VISIBLE
        card.update(FrameLayout(screen.activity), urgent)
        assertEquals(View.VISIBLE, screen.menu.visibility)
        screen.overlays.detach(screen.shards)
    }

    @Test fun anOrdinaryCardWaitsUnderTheSettingsMenu() {
        val screen = Screen()
        val pairing = screen.overlays.Host("intercom", "Intercom") { it() }
        var confirmed = 0
        val confirm = TextView(screen.activity).apply { text = "Confirm"; setOnClickListener { confirmed++ } }
        val card = pairing.show(FrameLayout(screen.activity).apply { addView(confirm, 400, 120) }, OverlayOptions(5_000))
        loop.idle()
        assertTrue(card.isShowing)
        assertEquals(View.VISIBLE, screen.menu.visibility)
        screen.tap(confirm)
        assertEquals("the menu is on top and takes the tap", 0, confirmed)
        assertTrue(screen.menuTouches > 0)
        screen.overlays.detach(screen.shards)
    }

    @Test fun aShowingCardUpdatesLiveWhenHomeAssistantColorsArrive() {
        val prefs = dev.glassworks.KioskPrefs(app)
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val overlay = host.showText("Guest Wi-Fi", "Scan to join", OverlayOptions(5_000))
        assertTrue(overlay.isShowing)
        val title = texts(layer).single { it.text.toString() == "Guest Wi-Fi" }
        assertEquals("starts neutral dark before HA sends colors", dev.glassworks.theme.Themes.INK_LIGHT, title.currentTextColor)
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        loop.idle()
        assertEquals("switches live to light HA ink", dev.glassworks.theme.Themes.INK_DARK, title.currentTextColor)
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
        loop.idle()
        assertEquals("switches live back to dark HA ink", dev.glassworks.theme.Themes.INK_LIGHT, title.currentTextColor)
        overlay.dismiss()
    }

    @Test fun aCardWithTheShardsOwnViewKeepsItsColorsUntilItGetsANewOne() {
        val prefs = dev.glassworks.KioskPrefs(app)
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val theme = PanelShardTheme(app)
        val overlay = host.show(theme.body(app, "Point the panel at a code"), OverlayOptions(5_000))
        val close = texts(layer).single { it.text.toString() == "×" }
        val before = close.currentTextColor
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        loop.idle()
        assertEquals("its card stays with its words", before, close.currentTextColor)
        overlay.update(theme.body(app, "Got it"), OverlayOptions(5_000))
        assertEquals("a new view brings the new colors", dev.glassworks.ui.OverlayLook(prefs.overlayPick.palette).glassMu, close.currentTextColor)
        assertTrue(before != close.currentTextColor)
        overlay.dismiss()
    }

    /** A notification's card makes room for it, once it knows how much. */
    @Test @Config(qualifiers = "mdpi")
    fun aSmallCardSaysTheRoomItNeedsAndACallDoesnt() {
        val told = ArrayList<android.util.Size?>()
        manager.onRoom = { told += it }
        val handle = host.show(View(app).apply { minimumHeight = 200 }, OverlayOptions(5_000))
        place(480, 480)
        loop.idle()
        assertEquals(468, told.last()!!.width)
        assertTrue("${told.last()}", told.last()!!.height in 200..320)
        handle.update(View(app), urgent)
        layer.layout(0, 0, 480, 480)
        loop.idle()
        assertEquals(null, told.last())
        handle.dismiss()
    }

    /** What a shard says about a tap on its settings page is said there, also under Do not disturb. Another shard's card and a call stay under the menu. */
    @Test fun aCardAboutATapInTheSettingsMenuShowsOverIt() {
        val screen = Screen()
        fun over(text: String) = screen.texts(text).any { v -> generateSequence(v as View) { it.parent as? View }.first { it.parent === screen.root }.z > screen.menu.z }
        val call = screen.overlays.Host("phone", "Phone") { it() }.show(TextView(app).apply { text = "On a call" }, urgent)
        screen.menu.visibility = View.VISIBLE // opened again during the call
        val intercom = screen.overlays.Host("intercom", "Intercom") { it() }
        screen.overlays.asked("intercom") // in Manage, with the menu closed
        screen.overlays.menuShowing(true)
        val other = screen.overlays.Host("scanner", "Scanner") { it() }.showText("Ready", "Hold a code up", OverlayOptions(60_000))
        loop.idle()
        assertFalse(screen.overlays.overMenu)
        screen.overlays.asked("intercom")
        // A notification's card is under the menu: nothing to keep clear of.
        screen.overlays.keepClear(RectF(0f, 0f, 1440f, 700f), null, null)
        val card = intercom.showText("Kitchen", "That's no panel's address", OverlayOptions(60_000))
        loop.idle()
        assertTrue(card.isShowing && screen.overlays.overMenu)
        assertTrue("Kitchen's only", over("That's no panel's address") && !over("Hold a code up") && !over("On a call"))
        assertTrue("the call goes on", call.isShowing)
        screen.layout()
        val close = screen.texts("×").last { v -> generateSequence(v as View) { it.parent as? View }.first { it.parent === screen.root }.z > screen.menu.z }
        screen.tap(close)
        assertFalse("its cross takes the tap", card.isShowing)
        assertEquals(0, screen.menuTouches)
        assertFalse(screen.overlays.overMenu)
        intercom.showText("Kitchen", "That's no panel's address", OverlayOptions(60_000))
        screen.overlays.menuShowing(false)
        loop.idle()
        assertFalse("the menu is gone", screen.overlays.overMenu)
        assertTrue("it's among the others", screen.texts("That's no panel's address").isNotEmpty() && !over("That's no panel's address"))
        other.dismiss()
        call.dismiss()
        screen.overlays.detach(screen.shards)
    }

    @Test fun anAnswerToATapDoesntWaitForDoNotDisturb() {
        quiet = true
        layer.layout(0, 0, 1440, 720)
        manager.menuShowing(true)
        assertFalse(host.showText("Title", "Message", OverlayOptions(5_000)).isShowing)
        manager.asked("hello")
        assertTrue(host.showText("Title", "Message", OverlayOptions(5_000)).isShowing)
    }
}
