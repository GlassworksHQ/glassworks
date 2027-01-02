/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import dev.glassworks.dashboard.DashboardHome
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.PaneChoice
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Mockup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.ref.WeakReference

/** Made-up dashboards, for the pictures of them. */
internal object MadeUp {
    private val made = JSONObject(RepoFiles.inModule("src/test/resources/dev/glassworks/dashboard/made-up.json").readText())
    private fun of(name: String) = DashboardOutline.of(made.getJSONObject(name))!!
    val TABLET = of("home")
    val ENERGY = of("energy")
    fun fresh() = of("home")
    val MUSIC = of("music")
    /** Home Assistant's own Home. */
    val ROOMS = DashboardOutline.ofRooms(made.getJSONArray("areas"), made.getJSONArray("floors"))!!
    fun look(night: Boolean = true) = HomeLook.of(made.getJSONObject("themes"), null, night)
    val SUNSET = look()
}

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
    /** What's kept between the two questions. */
    var display: String? = null
    val step = DashboardStep({ options }, { answered }, { answered = true }, { display }, { display = it }) { dashboard, engine ->
        saves.add(dashboard to engine)
        error
    }
    lateinit var screen: SetupOverlay

    fun show(tablet: Boolean = false, preview: Boolean = false, w: Int = if (tablet) 1280 else Mockup.W, h: Int = if (tablet) 800 else Mockup.H) {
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
        Mockup.layout(screen, w, h)
    }

    fun label(text: String) = Mockup.label(screen, text)
    fun button(text: String) = SetupEyes.button(screen, text)
    fun tap(text: String) = SetupEyes.tap(screen, text)

    /** A dashboard's row. */
    fun card(name: String): View = SetupEyes.button(screen, name)

    /** The one the stack holds a picture of. */
    val held get() = (SetupEyes.stage(screen).holding as? SetupStage.Held.Dashboard)?.name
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
    @get:Rule val lightInPlace = LightInPlace()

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

    /** The app restarts between the two questions: the second one is up again, with the first one's answer. */
    @Test fun aRestartBetweenTheQuestionsKeepsTheFirstAnswer() {
        val before = DashboardFixture()
        with(before) {
            options = initial.copy(engine = "browser")
            show()
            tap("Faster")
            tap("Continue")
            assertEquals("vitro", display)
        }
        with(DashboardFixture()) {
            options = initial.copy(engine = "browser")
            display = before.display
            show()
            assertTrue(label("Which dashboard opens first?").isShown)
            tap(go)
            assertEquals(listOf("Default" to "vitro"), saves)
        }
        with(DashboardFixture()) {
            display = before.display
            show()
            tap("Back")
            assertEquals("asked again", null, display)
            assertTrue(label("Familiar or faster?").isShown)
        }
    }

    @Test fun withNothingToPickContinueGoesOn() = with(DashboardFixture()) {
        options = null
        show()
        assertTrue(label("Your dashboard is ready").isShown)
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

    @Test fun theSketchCacheKeepsOnlyTwoBoundedPictures() {
        RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-420dpi")
        val sketch = DashboardSketch(Mockup.activity())
        val first = sketch.of("Room")
        assertTrue(first.width <= 720 && first.height <= 720)
        assertSame(first, sketch.of("Room"))
        sketch.of("Tablet")
        sketch.of("Energy")
        assertFalse(first === sketch.of("Room"))
    }

    @Test fun withoutTheHomesColorsItFollowsDarkMode() {
        RuntimeEnvironment.setQualifiers("+night")
        val sketch = DashboardSketch(RuntimeEnvironment.getApplication())
        fun page() = sketch.of("Room").let { it.getPixel(1, it.height - 2) }
        assertEquals(HomeLook.of(null, null, true).page, page())
        RuntimeEnvironment.setQualifiers("+notnight")
        assertEquals(HomeLook.of(null, null, false).page, page())
    }

    /** A look through a long list, with what's known coming in bit by bit: a panel with 1 GB keeps the pictures it shows. */
    @Test fun picturesThatAreGoneLeaveMemory() = with(DashboardFixture()) {
        val names = List(16) { "Room $it" }
        val seen = ArrayList<WeakReference<Bitmap>>()
        val canvas = Canvas(Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888))
        fun look() {
            Mockup.idle()
            screen.draw(canvas)
            val now = (SetupEyes.stage(screen).holding as SetupStage.Held.Dashboard).picture
            if (seen.none { it.get() === now }) seen += WeakReference(now)
        }
        fun knows(home: Boolean, outlines: Boolean) {
            // Read anew each time, as every batch is.
            options = initial.copy(dashboards = names, dashboard = names[0], home = if (home) DashboardHome(MadeUp.look(), "") else null,
                outlines = if (outlines) names.associateWith { MadeUp.fresh() } else emptyMap())
            screen.tick()
            look()
        }
        options = initial.copy(dashboards = names, dashboard = names[0])
        show()
        tap("Continue")
        for (name in names) {
            knows(home = false, outlines = false)
            choose(name)
            look()
            knows(home = true, outlines = false)
            repeat(3) { knows(home = true, outlines = true) }
        }
        repeat(5) { System.gc(); System.runFinalization(); Thread.sleep(20) }
        val left = seen.mapNotNull { it.get() }
        println("MEMORY made=${seen.size} left=${left.size} MB=${left.sumOf { it.allocationByteCount } / 1_048_576f}")
        assertTrue("${left.size} of ${seen.size}", left.size <= 3)
        // The one before without its colors, then this one without, with, and as itself. Read again it looks the same: not drawn anew.
        assertEquals(names.size * 4 - 1, seen.size)
    }

    @Test fun aLateSketchReplacesOnlyThePicture() = with(DashboardFixture()) {
        show()
        tap("Continue")
        choose("Tablet")
        val before = (SetupEyes.stage(screen).holding as SetupStage.Held.Dashboard).picture
        options = initial.copy(outlines = mapOf("Tablet" to MadeUp.TABLET))
        screen.tick()
        Mockup.idle()
        assertFalse(before === (SetupEyes.stage(screen).holding as SetupStage.Held.Dashboard).picture)
        assertTrue(card("Tablet").isSelected)
        tap("Open Tablet")
        assertEquals(listOf("Tablet" to "vitro"), saves)
    }

    /** Home Assistant opens a dashboard by itself: the picture is of that one, in the home's colors, whatever draws it. */
    @Test fun theDefaultIsDrawnAsTheOneThatOpens() = with(DashboardFixture()) {
        show()
        fun picture() = (SetupEyes.stage(screen).holding as SetupStage.Held.Dashboard).picture
        fun corner() = picture().let { it.getPixel(it.width / 2, it.height - 2) }
        val blank = picture()
        options = initial.copy(outlines = mapOf("Default" to MadeUp.TABLET), home = DashboardHome(MadeUp.SUNSET, "Tablet"))
        screen.tick()
        Mockup.idle()
        val known = picture()
        assertFalse(blank === known)
        assertEquals("the home's page color", MadeUp.SUNSET.page, corner())
        assertEquals("Default", held)
        tap("Familiar")
        assertSame("the same with either engine", known, picture())
        val titles = listOf("home", "lovelace", "energy").map { path ->
            options = initial.copy(outlines = mapOf("Default" to MadeUp.TABLET), home = DashboardHome(MadeUp.SUNSET, "", path))
            screen.tick()
            Mockup.idle()
            picture().let { b -> IntArray(b.width * b.height / 10).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height / 10) }.toList() }
        }
        assertEquals("Home, Overview, and no wrong name for another page", 3, titles.toSet().size)
    }

    /** It's made on another thread, so it may come a moment after the picture. */
    @Test fun theLightGoesUpToWhicheverIsChosen() = with(DashboardFixture()) {
        show()
        tap(Catalog("onboarding")("onboarding.continue"))
        fun lit(): Boolean {
            val at = SetupEyes.stage(screen).heldAt!!
            val b = Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(b))
            fun light(x: Float) = b.getPixel(x.toInt(), (at.bottom + 45).toInt()).let { Color.green(it) + Color.blue(it) }
            return light(at.centerX()) > light(at.left) + 30
        }
        for (name in listOf("Default", "Tablet", "Energy", "Default")) {
            choose(name)
            val until = System.nanoTime() + 5_000_000_000
            while (!lit() && System.nanoTime() < until) { Thread.sleep(10); Mockup.idle() }
            assertTrue(name, lit())
            repeat(3) { Mockup.idle() }
            assertTrue("$name: and it stays", lit())
        }
    }

    /** #4936: the sketch drawn for the screen as it was got squashed into the new one. */
    @Test fun theSketchIsDrawnAnewWhenThePanelTurns() = with(DashboardFixture()) {
        fun picture() = (SetupEyes.stage(screen).holding as SetupStage.Held.Dashboard).picture
        show()
        val across = picture()
        assertEquals(listOf(720, 360), listOf(across.width, across.height))
        RuntimeEnvironment.setQualifiers("w480dp-h960dp-port-hdpi")
        Mockup.layout(screen, 720, 1440)
        Mockup.idle()
        assertEquals("upright, without anybody touching it", listOf(360, 720), picture().let { listOf(it.width, it.height) })
        RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-hdpi")
        Mockup.layout(screen)
        Mockup.idle()
        assertEquals("and back", listOf(720, 360), picture().let { listOf(it.width, it.height) })
        val now = picture()
        Mockup.layout(screen)
        screen.tick()
        Mockup.idle()
        assertSame("the same screen: the same picture", now, picture())
    }

    @Test fun oneDashboardStillOffersBothModesAndASaveFailureCanBeRetried() = with(DashboardFixture()) {
        options = initial.copy(dashboards = listOf("Default"), engine = "browser")
        show()
        assertTrue(button("Familiar").isSelected)
        tap("Faster")
        tap("Continue")
        assertTrue(card("Default").isSelected)
        assertTrue(label("Home Assistant picks which one opens. You can choose another in Settings.").isShown)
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
        tap("Familiar")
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
        assertTrue(label("Some cards may open the familiar way.").isShown)
        choose("Default")
        options = initial.copy(dashboard = "Tablet", compatibility = initial.compatibility + ("Default" to 2))
        screen.tick()
        assertTrue(card("Default").isSelected)
        assertTrue(label("2 cards here open the familiar way.").isShown)
        choose("Energy")
        assertTrue(label("This one opens the familiar way.").isShown)
        SetupEyes.button(screen, "Back").performClick()
        Mockup.idle()
        assertTrue("the arrow leads to the question before", label("Familiar or faster?").isShown)
        tap("Familiar")
        tap("Continue")
        assertTrue(card("Energy").isSelected)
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

    /** The picture beside them is of the one that's picked, also while the checks still come in. */
    @Test fun theStackHoldsUpTheOneThatIsPicked() = with(DashboardFixture()) {
        show()
        assertEquals("already beside the question before it", "Default", held)
        tap("Continue")
        assertEquals("Default", held)
        choose("Tablet")
        assertEquals("Tablet", held)
        choose("Cameras")
        options = initial.copy(compatibility = initial.compatibility + ("Cameras" to 0))
        screen.tick()
        Mockup.idle()
        assertTrue(card("Cameras").isSelected)
        assertEquals("Cameras", held)
        assertEquals("one is checked", 1, listOf("Default", "Tablet", "Cameras").count { card(it).isSelected })
        tap("Open Cameras")
        assertEquals(listOf("Cameras" to "vitro"), saves)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun aTabletAsksTheSameTwoThings() = with(DashboardFixture()) {
        show(tablet = true)
        tap("Familiar")
        tap("Continue")
        choose("Music")
        tap("Open Music")
        assertEquals(listOf("Music" to "browser"), saves)
        assertTrue(advanced)
    }
}
