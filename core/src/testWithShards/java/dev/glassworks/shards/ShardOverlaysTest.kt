/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.animation.ValueAnimator
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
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
        Language.reset()
    }

    @Test fun aCardIsWhereItShowsAndNowhereElse() {
        val activity = controller.value.get()
        val window = FrameLayout(activity)
        activity.setContentView(window)
        val cards = ShardOverlays().apply { attach(window, { quiet }, {}) }
        loop.idle()
        val at = IntArray(2).also(window::getLocationInWindow)
        val middle = at[0] + window.width / 2f to at[1] + window.height / 2f
        assertFalse(cards.cardAt(middle.first, middle.second))
        val card = cards.Host("hello", "Hello") { it() }.showText("Title", "Message", OverlayOptions(5_000))
        loop.idle()
        assertTrue(cards.cardAt(middle.first, middle.second))
        assertFalse("the dashboard beside it", cards.cardAt(at[0] + 2f, at[1] + 2f))
        card.dismiss()
        assertFalse(cards.cardAt(middle.first, middle.second))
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
        assertTrue("Close" in visibleLabels())
        overlay.update(View(app), own)
        assertFalse("Close" in visibleLabels())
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
        val shards = FrameLayout(activity).apply { elevation = 8f * dp }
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
        val close = texts(layer).single { it.text.toString() == "Close" }
        val before = close.currentTextColor
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        loop.idle()
        assertEquals("its card stays with its words", before, close.currentTextColor)
        overlay.update(theme.body(app, "Got it"), OverlayOptions(5_000))
        assertEquals("a new view brings the new colors", dev.glassworks.ui.OverlayLook(prefs.overlayPick.palette).colors.tx, close.currentTextColor)
        assertTrue(before != close.currentTextColor)
        overlay.dismiss()
    }
}
