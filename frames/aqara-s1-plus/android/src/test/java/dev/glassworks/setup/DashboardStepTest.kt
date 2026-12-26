/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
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
    fun button(text: String) = SetupEyes.button(screen, text)
    fun tap(text: String) = SetupEyes.tap(screen, text)

    /** The small screens of the dashboards, by name: they're drawn, so a name is what TalkBack reads. */
    fun card(name: String): View = SetupEyes.views(row).first { it !== row && it.contentDescription == name }
    val row get() = SetupEyes.views(screen).filterIsInstance<DashboardCarousel>().single()
    fun choose(name: String) {
        assertTrue(card(name).performClick())
        Mockup.idle()
    }
    val go get() = SetupEyes.texts(screen).single { it.startsWith("Open") }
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
        tap("Continue")
        assertTrue(card("Default").isSelected)
        assertTrue(label("Home Assistant chooses which dashboard opens for this account.").isShown)
        error = "Try saving again."
        tap("Open")
        assertTrue(label("Try saving again.").isShown)
        assertFalse(step.done())
        assertFalse(advanced)
        error = null
        tap("Open")
        assertEquals(listOf("Default" to "vitro", "Default" to "vitro"), saves)
        assertTrue(advanced)
    }

    @Test fun previewDoesNotSaveOrAnswer() = with(DashboardFixture()) {
        show(preview = true)
        tap("Browser")
        tap("Continue")
        choose("Energy")
        tap("Open Energy")
        assertTrue(saves.isEmpty())
        assertFalse(answered)
    }

    @Test fun liveChecksAndNewDashboardsKeepTheUsersChoiceAcrossModeChanges() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default", "Tablet"), dashboard = "Tablet", compatibility = emptyMap())
        show()
        tap("Continue")
        assertTrue(card("Tablet").isSelected)
        assertTrue(label("Compatibility is unknown. You can still choose this dashboard.").isShown)
        choose("Default")
        options = initial.copy(dashboard = "Tablet", compatibility = initial.compatibility + ("Default" to 2))
        screen.tick()
        assertTrue(card("Default").isSelected)
        assertTrue(label("Vitro opens 2 cards in the browser and draws the rest.").isShown)
        choose("Energy")
        assertTrue(label("This view opens in Home Assistant. Other views can still use Vitro.").isShown)
        tap("‹  Vitro Beta")
        tap("Browser")
        tap("Continue")
        assertTrue(card("Energy").isSelected)
        assertTrue(label("Browser opens this dashboard in Home Assistant.").isShown)
        tap("Open Energy")
        assertEquals(listOf("Energy" to "browser"), saves)
    }

    @Test fun aRemovedDashboardCannotBeSavedByATapBetweenRefreshes() = with(DashboardFixture()) {
        show()
        tap("Continue")
        choose("Tablet")
        options = initial.copy(dashboards = listOf("Default"))
        tap("Open Tablet")
        assertTrue(saves.isEmpty())
        assertFalse(answered)
        assertTrue(card("Default").isSelected)
        assertEquals("Open", go)
    }

    @Test fun aLateListCanResolveTheSavedUrlToItsName() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default", "Custom"), dashboard = "Custom", compatibility = emptyMap())
        show()
        tap("Continue")
        assertTrue(card("Custom").isSelected)
        options = initial.copy(dashboard = "Music")
        screen.tick()
        Mockup.idle()
        assertTrue(card("Music").isSelected)
        tap("Open Music")
        assertEquals(listOf("Music" to "vitro"), saves)
    }

    private fun DashboardFixture.swipe(by: Float) {
        val start = SystemClock.uptimeMillis()
        val x = row.width * 0.6f
        fun touch(k: Int, action: Int) {
            val event = MotionEvent.obtain(start, start + k * 20L, action, x + by * k / 10f, row.height / 2f, 0)
            row.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(0, MotionEvent.ACTION_DOWN)
        for (i in 1..10) touch(i, MotionEvent.ACTION_MOVE)
        touch(10, MotionEvent.ACTION_UP)
        Mockup.idle()
    }

    @Test fun aSwipeGoesRoundTheDashboardsWhileChecksArrive() = with(DashboardFixture()) {
        show()
        tap("Continue")
        Mockup.layout(screen)
        swipe(-row.width * 0.5f)
        assertTrue("the next one", card("Tablet").isSelected)
        swipe(row.width * 0.5f)
        swipe(row.width * 0.5f)
        assertTrue("round to the last", card("Cameras").isSelected)
        options = initial.copy(compatibility = initial.compatibility + ("Cameras" to 0))
        screen.tick()
        Mockup.idle()
        assertTrue(card("Cameras").isSelected)
        assertTrue(label("Vitro can draw the opening view without a browser.").isShown)
        tap("Open Cameras")
        assertEquals(listOf("Cameras" to "vitro"), saves)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun aTabletAsksTheSameTwoThings() = with(DashboardFixture()) {
        show(tablet = true)
        tap("Browser")
        tap("Continue")
        choose("Music")
        tap("Open Music")
        assertEquals(listOf("Music" to "browser"), saves)
        assertTrue(advanced)
    }
}
