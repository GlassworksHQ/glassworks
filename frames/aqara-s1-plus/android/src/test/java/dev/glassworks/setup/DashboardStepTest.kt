/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import dev.glassworks.pane.PaneChoice
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal class DashboardFixture {
    val initial = DashboardChoices(
        "vitro", listOf("Default", "Tablet", "Energy", "Climate", "Music", "Cameras"), "Default",
        mapOf("Tablet" to 1, "Energy" to -1, "Climate" to 0, "Music" to 0),
    )
    var options: DashboardChoices? = initial
    var error: String? = null
    val saves = mutableListOf<Pair<String, String>>()
    var answered = false
    var advanced = false
    val step = DashboardStep({ options }, { answered }, { answered = true }) { dashboard, engine ->
        saves.add(dashboard to engine)
        error
    }
    lateinit var screen: SetupOverlay

    fun show(tablet: Boolean = false, preview: Boolean = false) {
        val a = Mockup.activity()
        val panes = listOf(SetupPane(PaneChoice("Voice", "Assist", on = { true }, apply = { null }), emptyList()))
        screen = SetupOverlay(a, if (tablet) TestFrames.tablet(a) else TestFrames.s1(), panes, listOf(step))
        a.setContentView(screen)
        screen.onStepDone = { check(answered); advanced = true }
        screen.render(SetupOverlay.Model(
            step.id, setOf("wifi", "signin", "ha", "panes"), HaOrderCases.online, HaOrderCases.HA_URL, "mdns",
            panelIp = null, signedIn = true, preview = preview,
        ))
        Mockup.idle()
        if (tablet) Mockup.layout(screen, 1280, 800) else Mockup.layout(screen)
    }

    fun label(text: String) = Mockup.label(screen, text)
    private fun ancestors(text: String) = generateSequence<View>(label(text)) { it.parent as? View }
    fun button(text: String) = ancestors(text).first { it.isClickable }
    fun tap(text: String) {
        assertTrue(button(text).performClick())
        Mockup.idle()
    }
    val grid get() = ancestors("Default").filterIsInstance<ScrollView>().first()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardStepTest {
    @Before fun prepare() = Mockup.interFromSources()

    @Test fun unsignedInStepStaysPendingUntilSettled() = with(DashboardFixture()) {
        options = null
        assertFalse(step.done())
        options = initial
        assertFalse(step.done())
        assertNull(step.ops.getValue("answer").run(JSONObject()))
        assertTrue(step.done())
        assertTrue(saves.isEmpty())
    }

    @Test fun withNothingToPickContinueGoesOn() = with(DashboardFixture()) {
        options = null
        show()
        assertTrue(label("No dashboards are available yet.").isShown)
        assertFalse(step.done())
        tap("Continue")
        assertTrue(step.done())
        assertTrue(advanced)
        assertTrue(saves.isEmpty())
    }

    @Test fun aPreviewWithNothingToPickAnswersNothing() = with(DashboardFixture()) {
        options = null
        show(preview = true)
        tap("Continue")
        assertFalse(answered)
    }

    @Test fun oneDashboardStillOffersBothModesAndASaveFailureCanBeRetried() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default"), engine = "browser")
        show()
        assertTrue(button("Browser").isSelected)
        tap("Vitro")
        tap("Choose dashboard")
        assertTrue(button("Default").isSelected)
        assertTrue(label("Home Assistant chooses which dashboard opens for this account.").isShown)
        error = "Try saving again."
        tap("Continue")
        assertTrue(label("Try saving again.").isShown)
        assertFalse(step.done())
        assertFalse(advanced)
        error = null
        tap("Continue")
        assertEquals(listOf("Default" to "vitro", "Default" to "vitro"), saves)
        assertTrue(advanced)
    }

    @Test fun previewDoesNotSaveOrAnswer() = with(DashboardFixture()) {
        show(preview = true)
        tap("Browser")
        tap("Choose dashboard")
        tap("Energy")
        tap("Continue")
        assertTrue(saves.isEmpty())
        assertFalse(answered)
    }

    @Test fun liveChecksAndNewDashboardsKeepTheUsersChoiceAcrossModeChanges() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default", "Tablet"), dashboard = "Tablet", compatibility = emptyMap())
        show()
        tap("Choose dashboard")
        assertTrue(button("Tablet").isSelected)
        assertTrue(label("Unchecked").isShown)
        tap("Default")
        options = initial.copy(dashboard = "Tablet", compatibility = initial.compatibility + ("Default" to 2))
        screen.tick()
        assertTrue(button("Default").isSelected)
        assertTrue(label("2 cards in browser").isShown)
        assertTrue(label("1 card in browser").isShown)
        tap("Energy")
        assertTrue(label("This view opens in Home Assistant. Other views can still use Vitro.").isShown)
        tap("‹  Vitro Beta")
        tap("Browser")
        tap("Choose dashboard")
        assertTrue(button("Energy").isSelected)
        assertTrue(label("Browser opens this dashboard in Home Assistant.").isShown)
        tap("Continue")
        assertEquals(listOf("Energy" to "browser"), saves)
    }

    @Test fun aRemovedDashboardCannotBeSavedByATapBetweenRefreshes() = with(DashboardFixture()) {
        show()
        tap("Choose dashboard")
        tap("Tablet")
        options = initial.copy(dashboards = listOf("Default"))
        tap("Continue")
        assertTrue(saves.isEmpty())
        assertFalse(answered)
        assertTrue(button("Default").isSelected)
    }

    @Test fun aLateListCanResolveTheSavedUrlToItsName() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default", "Custom"), dashboard = "Custom", compatibility = emptyMap())
        show()
        tap("Choose dashboard")
        assertTrue(button("Custom").isSelected)
        options = initial.copy(dashboard = "Music")
        screen.tick()
        Mockup.idle()
        assertTrue(button("Music").isSelected)
        assertTrue(grid.scrollY > 0)
        tap("Continue")
        assertEquals(listOf("Music" to "vitro"), saves)
    }

    @Test fun scrollToTheLastRowAndSelectWhileChecksArrive() = with(DashboardFixture()) {
        show()
        tap("Choose dashboard")
        Mockup.layout(screen)
        val start = SystemClock.uptimeMillis()
        val x = grid.width / 2f
        val y = grid.height * 0.9f
        fun touch(k: Int, action: Int) {
            val event = MotionEvent.obtain(start, start + k * 20L, action, x, y - k * grid.height * 0.08f, 0)
            grid.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(0, MotionEvent.ACTION_DOWN)
        for (i in 1..10) touch(i, MotionEvent.ACTION_MOVE)
        touch(11, MotionEvent.ACTION_UP)
        Mockup.idle()
        val offset = grid.scrollY
        assertTrue(offset > 0)
        tap("Cameras")
        options = initial.copy(compatibility = initial.compatibility + ("Cameras" to 0))
        screen.tick()
        Mockup.idle()
        assertEquals(offset, grid.scrollY)
        assertTrue(button("Cameras").isSelected)
        assertTrue(label("Vitro can draw the opening view without a browser.").isShown)
        tap("Continue")
        assertEquals(listOf("Cameras" to "vitro"), saves)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletCanChangeBothChoicesOnOneScreen() = with(DashboardFixture()) {
        show(tablet = true)
        tap("Browser")
        tap("Music")
        tap("Continue")
        assertEquals(listOf("Music" to "browser"), saves)
        assertTrue(advanced)
    }
}
