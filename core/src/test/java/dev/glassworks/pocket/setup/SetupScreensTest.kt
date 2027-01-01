/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.Glassworks
import dev.glassworks.GlassworksApp
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.NoHome
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketParts
import dev.glassworks.testing.FreshFrames
import dev.glassworks.testing.RepoFiles
import dev.glassworks.setup.HomeSearch
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import dev.glassworks.welcome.WelcomeScene
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/** The app as it is before it knows what it is: nobody may ask it for its runtime yet. */
class FreshApp : Application(), GlassworksApp {
    override val glassworks: Glassworks get() = error("nothing of the panel or of Pocket is made before the answer")
    override val pocket = PocketParts(PocketActivity::class.java, panelEntry = "dev.glassworks.Panel", pocketEntry = "dev.glassworks.Pocket")
}

/**
 * Every screen of the setup, on the screens people have: a phone, the smallest one, large text, a phone on its side and a
 * tablet. What can be tapped is large enough and can be reached. With -Ps1MockupDir=<dir> each is written there too:
 *   ./gradlew :glassworks-core:testDebugUnitTest --tests '*SetupScreensTest' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = FreshApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupScreensTest {
    @get:Rule val frames = FreshFrames()
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var controller: ActivityController<PocketSetupActivity>
    private lateinit var activity: PocketSetupActivity
    private var kind = ""
    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        // As in the panel's LightInPlace, Robolectric may expect blue first in a native bitmap.
        if (picture(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) Uplight.picture = { w, h, rgba ->
            for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
            picture(w, h, rgba)
        }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
        wifi(true)
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        runCatching { controller.pause().stop().destroy() }
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
    }

    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun field(name: String) = PocketSetupActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun go(step: String) {
        val type = field("step").type
        PocketSetupActivity::class.java.getDeclaredMethod("go", type).apply { isAccessible = true }
            .invoke(activity, type.enumConstants!!.first { it.toString() == step })
    }
    private val finder get() = field("finder").get(activity) as HomeSearch

    /** The search, where an address is typed. */
    private fun type() { go("FIND"); finder.ask(); pass(32) }

    private fun wifi(on: Boolean) {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(if (on) android.net.NetworkCapabilities.TRANSPORT_WIFI else android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        cm.allNetworks.forEach { shadowOf(cm).setNetworkCapabilities(it, caps) }
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())
    private val window get() = activity.window.decorView
    private val stage get() = views(window).filterIsInstance<SetupStage>().single()
    private val lamp get() = stage.sky.lamp
    private val scene get() = views(window).filterIsInstance<SetupScene>().last()

    private fun save(name: String) {
        val dir = System.getProperty("s1.mockupDir") ?: return
        val b = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        window.draw(Canvas(b))
        File(dir, "setup").apply { mkdirs() }.let { File(it, "$kind-$name.png") }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Waits until it stands still, checks it, and keeps its picture. */
    private fun look(name: String, title: String) {
        pass(1_400)
        assertEquals(title, scene.title)
        val dp = activity.resources.displayMetrics.density
        for (v in views(scene).filter { it.isShown && it.hasOnClickListeners() && it !is DashboardCard }) {
            assertTrue("$kind $name: ${(v as? TextView)?.text} is ${v.height / dp} dp high", v.height >= 47.5 * dp)
            assertTrue("$kind $name: ${(v as? TextView)?.text} is as wide as it needs", v.width >= 47.5 * dp)
        }
        // Everything said fits its box: nothing is cut off, whatever the text's size. What's below the screen is a scroll away.
        for (t in views(scene).filterIsInstance<TextView>().filter { it.isShown && it.layout != null }) {
            assertTrue("$kind $name: \"${t.text}\" is cut off", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
        }
        val content = scene.column
        if (lamp.shows > 0f) {
            if (stage.beside) assertTrue("$kind $name: the lamp stays on the plates' side", lamp.x < scene.left)
            else assertTrue("$kind $name: the light is above the words", lamp.y < scene.top + scene.contentTop)
        }
        assertTrue("$kind $name: all of it can be reached", content.height <= scene.height || scene.canScrollVertically(1) || scene.canScrollVertically(-1))
        val first = views(scene).filterIsInstance<TextView>().first { it.isShown }
        val seen = Rect()
        assertTrue("$kind $name: it starts with its question in view", first.getGlobalVisibleRect(seen) && seen.height() == first.height)
        save(name)
    }

    private val sunset = JSONObject("""{"default_theme":"Sunset","themes":{"Sunset":{"primary-color":"#f59e5b","accent-color":"#2dd4bf","modes":{"dark":{},"light":{}}}}}""")
    private fun outline(json: String) = DashboardOutline.of(JSONObject("""{"views":[{"sections":[$json]},{"title":"More"}]}"""))!!
    private fun alex(dashboards: Int = 3) = HomeAccount("Alex", "Maple Street", HomeLook.of(sunset, null, night = true), listOf(
        HomeAccount.Dashboard("home-main", "Home", default = true, outline = outline("""{"cards":[{"type":"heading","heading":"Living room"},{"type":"tile","entity":"light.ceiling"},
            {"type":"tile","entity":"light.reading_lamp"},{"type":"tile","entity":"cover.blinds"},{"type":"tile","entity":"media_player.speaker"}]},
            {"cards":[{"type":"heading","heading":"Front door"},{"type":"tile","entity":"lock.front_door","grid_options":{"columns":12}}]},
            {"cards":[{"type":"heading","heading":"Climate"},{"type":"tile","entity":"climate.thermostat","grid_options":{"columns":12}},{"type":"history-graph","title":"Temperature today"}]}""")),
        HomeAccount.Dashboard("upstairs", "Upstairs", outline("""{"cards":[{"type":"heading","heading":"Bedroom"},{"type":"tile","entity":"light.bedside"},
            {"type":"tile","entity":"cover.blinds"},{"type":"tile","entity":"light.wardrobe"},{"type":"tile","entity":"climate.radiator"},{"type":"picture-entity","entity":"camera.landing"}]},
            {"cards":[{"type":"heading","heading":"Study"},{"type":"tile","entity":"light.desk_lamp","grid_options":{"columns":12}},{"type":"entities","title":"Desk","entities":["switch.fan","switch.printer"]}]}""")),
        HomeAccount.Dashboard("energy", "Energy", outline("""{"cards":[{"type":"heading","heading":"Today"},{"type":"history-graph","title":"Solar"},
            {"type":"history-graph","title":"Used"},{"type":"tile","entity":"weather.home"},{"type":"markdown","title":"Tariff"}]}""")),
    ).take(dashboards))

    private val home = HaDiscovery.Found("Maple Street", "http://homeassistant.local:8123")

    private fun welcome(kind: String, wait: Long = 4_000): WelcomeScene {
        this.kind = kind
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar) // the app's manifest has it
        activity = controller.setup().get()
        pass(wait)
        return views(window).filterIsInstance<WelcomeScene>().single()
    }

    @Test @Config(sdk = [30], qualifiers = "w900dp-h500dp-land-mdpi") fun wrappedTitleOnAWideTablet() {
        RuntimeEnvironment.setFontScale(2f)
        val welcome = welcome("wide-large")
        val bottom = welcome.mark.top + 109f * welcome.mark.unit
        assertEquals("the room stays lit", 1f, lamp.lit, .01f)
        assertTrue("the steps still go below the plates", !stage.beside)
        assertEquals("the mark makes room for the line", 1f, lamp.shows, .01f)
        val title = views(welcome).filterIsInstance<TextView>().first { "Glassworks" in it.text }
        assertTrue("the title wraps", title.lineCount > 1)
        assertTrue("light between the mark and the words", lamp.y in (bottom + 14f)..(title.top - 29f))
        save("title")
    }

    @Test @Config(qualifiers = "w540dp-h484dp-land-mdpi") fun aShorterWindowMovesTheLineBelowTheButton() {
        val welcome = welcome("short-wide")
        val start = views(welcome).filterIsInstance<TextView>().single { it.text.toString() == "Get started" }
        val top = welcome.mark.top
        assertTrue(!stage.beside && lamp.y < start.top)
        assertEquals(1f, lamp.shows, .01f)
        navigationBar(16)
        assertTrue(stage.beside)
        assertTrue("the mark gets its space back", welcome.mark.top > top)
        assertEquals(1f, lamp.shows, .01f)
        assertTrue("the line clears the button", lamp.y >= start.bottom + 8f)
    }

    /** A small square panel: Android's bars made it wider than high, and it was laid out as a phone on its side. */
    private fun square(top: Int, bottom: Int) {
        welcome("square-$top-$bottom")
        assertTrue(views(window).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Get started" }.performClick())
        stage.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, top, 0, bottom)).build())
        pass(3_400)
        save("1-choose")
        assertTrue("the words are under the plates", !stage.beside)
        val names = views(scene).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("a panel first: $names", names.indexOf("Wall panel") in 0 until names.indexOf("Glassworks Pocket"))
        look("1-choose", "How will you use Glassworks?")
        for (t in views(scene).filterIsInstance<TextView>().filter { it.isShown }) assertTrue("'${t.text}' takes ${t.lineCount} lines", t.lineCount <= 2)
        FirstRun.pickPocket(app, true)
        type()
        look("5-address", "Where's your home?")
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        field("account").set(activity, alex())
        go("PICK")
        look("9-pick", "Which one opens first?")
    }
    @Test @Config(qualifiers = "w480dp-h480dp-notlong-mdpi") fun aSquarePanelIsUpright() = square(24, 0)
    @Test @Config(qualifiers = "w480dp-h480dp-notlong-mdpi") fun alsoWithBothOfAndroidsBars() = square(24, 48)

    /** Sideways the picture was as wide as all of its place and more: cut in the middle, and nothing said there are others. */
    private fun sideways(kind: String) {
        welcome(kind)
        go("CHOOSE"); pass(2_000)
        FirstRun.pickPocket(app, true)
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        field("account").set(activity, alex())
        go("PICK")
        look("9-pick", "Which one opens first?")
        assertTrue(stage.beside)
        val row = views(window).filterIsInstance<CardRow>().last()
        val dp = activity.resources.displayMetrics.density
        fun at(i: Int) = row.card(i).run { left + (parent as View).left - row.scrollX }
        assertTrue("the whole card is there: ${at(0)} and ${row.card(0).width} in ${row.width}", at(0) >= 0 && at(0) + row.card(0).width <= row.width)
        assertTrue("and the next one's edge: ${at(1)} in ${row.width}", at(1) <= row.width - 10 * dp)
        row.card(1).performClick()
        look("9-pick-second", "Which one opens first?")
    }
    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun thePickSideways() = sideways("pick-sideways")
    @Test @Config(qualifiers = "w568dp-h320dp-land-xhdpi") fun thePickOnASmallPhoneSideways() = sideways("pick-small-sideways")

    /** An address with a path, and a login page that isn't Home Assistant's: both say what to do, in both languages. */
    private fun whatToDo(kind: String) {
        welcome(kind)
        go("CHOOSE"); pass(2_000)
        FirstRun.pickPocket(app, true)
        try {
            for (language in listOf("en", "de")) {
                Language.setProfile(language)
                go("CHOOSE"); type(); pass(1_400)
                views(scene).filterIsInstance<EditText>().single().setText("http://homeassistant.local:8123/lovelace/0")
                finder.submit()
                pass(1_400)
                save("10-path-$language")
                for (t in views(scene).filterIsInstance<TextView>().filter { it.isShown && it.layout != null })
                    assertTrue("$kind $language: \"${t.text}\" is cut off", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
                field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name))
                go("SIGN")
                pass(640)
                PocketSetupActivity::class.java.getDeclaredMethod("loginProblem", String::class.java).apply { isAccessible = true }.invoke(activity, NoHome.UNAVAILABLE.text)
                pass(16) // the page itself would come next, and this app has no browser
                save("11-not-there-$language")
                for (t in views(window).filterIsInstance<SignInSheet>().single().let(::views).filterIsInstance<TextView>().filter { it.isShown && it.layout != null })
                    assertTrue("$kind $language: \"${t.text}\" is cut off", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
                go("CHOOSE")
            }
        } finally { Language.setProfile(null) }
    }
    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun whatToDoOnAPhone() = whatToDo("do-phone")
    @Test @Config(qualifiers = "w480dp-h480dp-notlong-mdpi") fun whatToDoOnASquare() = whatToDo("do-square")
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun whatToDoOnATablet() = whatToDo("do-tablet")

    private fun navigationBar(inset: Int) {
        stage.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 0, 0, inset)).build())
        pass(1_200)
    }

    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun welcomeLeavesRoomForTheNavigationBar() {
        welcome("navigation")
        assertEquals("the line starts below the button", 1f, lamp.shows, .01f)
        val start = views(window).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Get started" }
        val inset = (32 * activity.resources.displayMetrics.density).toInt()
        navigationBar(inset)
        assertTrue("no line under the button or navigation", lamp.shows == 0f || lamp.y in start.bottom.toFloat()..(stage.height - inset).toFloat())
        assertEquals("the room stays lit", 1f, lamp.lit, .01f)
    }

    private fun wordsStayWhole(page: View) {
        val labels = views(page).filterIsInstance<TextView>().filter { it.isShown && (page is SetupScene || "Glassworks" in it.text) }
        assertTrue(labels.isNotEmpty())
        for (label in labels) {
            val text = label.text
            for (line in 1 until label.lineCount) {
                val at = label.layout.getLineStart(line)
                if (at in 1 until text.length) assertTrue("$kind: a word broke in $text", !text[at - 1].isLetterOrDigit() || !text[at].isLetterOrDigit())
            }
        }
    }

    @Test @Config(sdk = [30], qualifiers = "fr-w320dp-h568dp-xhdpi")
    fun theFrenchQuestionStaysWholeAndChoicesGetTheirPicturesBackInAWiderWindow() {
        RuntimeEnvironment.setFontScale(2f)
        val page = welcome("french")
        assertTrue(views(page).filterIsInstance<TextView>().single { it.text.toString() == "Commencer" }.performClick())
        pass(2_000)
        val question = scene
        assertEquals("Comment vas-tu utiliser Glassworks ?", question.title)
        wordsStayWhole(question)
        val pictures = views(question).filterIsInstance<ModePicture>()
        val labels = views(question).filterIsInstance<TextView>()
        val heading = labels.first()
        val full = question.ui.text(27f).textSize
        assertTrue(heading.textSize > 27 * question.ui.dp && heading.textSize < full)
        assertEquals(2, pictures.size)
        assertTrue(pictures.all { it.visibility == View.GONE })
        val sizes = labels.drop(1).map { it.textSize }
        val wide = (480 * question.ui.dp).toInt()
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        question.measure(exact(wide), exact(question.height))
        question.layout(0, 0, wide, question.height)
        assertEquals(full, heading.textSize, .01f)
        assertTrue(pictures.all { it.visibility == View.VISIBLE })
        assertEquals(sizes, labels.drop(1).map { it.textSize })
        wordsStayWhole(question)
    }

    /** Each reason an address didn't work, under the field with the address still in it, in every language there is. */
    private fun reasons(kind: String) {
        welcome(kind)
        FirstRun.pickPocket(app, true)
        try {
            for (language in Languages.tags) {
                Language.setProfile(language)
                go("CHOOSE")
                type()
                pass(1_400)
                val field = views(scene).filterIsInstance<EditText>().single()
                field.setText("https://homeassistant.local:8123")
                for (why in NoHome.values()) {
                    finder.answered(why.text)
                    pass(100)
                    val said = views(scene).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == why.text }
                    for (t in views(scene).filterIsInstance<TextView>().filter { it.isShown && it.layout != null })
                        assertTrue("$kind $language $why: \"${t.text}\" is cut off", t.layout.height + t.paddingTop + t.paddingBottom <= t.height + 1)
                    val seen = Rect()
                    assertTrue("$kind $language $why: all of it is in view", said.getGlobalVisibleRect(seen) && seen.height() == said.height)
                    assertEquals("https://homeassistant.local:8123", field.text.toString())
                    if (language != "en" && language != "de") continue
                    pass(1_300) // the light follows the words, and stands still again
                    if (lamp.shows > 0f) assertTrue("$kind $language $why: the light is above the words", lamp.y < scene.top + scene.contentTop)
                    save("6-why-$language-${why.name.lowercase()}")
                }
            }
        } finally { Language.setProfile(null) }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun reasonsOnAPhone() = reasons("phone")
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun reasonsOnTheSmallestPhone() = reasons("small")

    private fun walk(kind: String, launch: Boolean = false) {
        val welcome = welcome(kind)
        val large = kind.startsWith("large")
        assertEquals(SetupLight.BRAND, lamp.colors)
        assertEquals("$kind: the room stays lit", 1f, lamp.lit, .01f)
        // On Android 11 and 12 double-size text can take the whole height of the smallest phone.
        if (large && welcome.mark.unit * 98f < 56f * activity.resources.displayMetrics.density) {
            assertEquals("no line without a mark", 0f, lamp.shows, .01f)
        } else assertEquals("$kind: the lamp is on at rest", 1f, lamp.shows, .01f)
        if (!stage.beside && lamp.shows > 0f) {
            val dp = activity.resources.displayMetrics.density
            val bottom = welcome.mark.top + 109f * welcome.mark.unit
            assertTrue("$kind: the lamp is below the mark", lamp.y >= bottom + 14f * dp - 1f)
            val title = views(welcome).filterIsInstance<TextView>().first { "Glassworks" in it.text }
            assertTrue("$kind: the heading has room below the light", lamp.y <= title.top - 30f * dp + 1f)
            if (kind == "phone") assertTrue("the light still clears the plates", lamp.y >= bottom + 23f * dp)
        }
        val start = views(window).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Get started" }
        val bounds = Rect()
        assertTrue("$kind: Get started is in reach", start.getGlobalVisibleRect(bounds) &&
            bounds.width() == start.width && bounds.height() == start.height && start.height / activity.resources.displayMetrics.density >= 47.5f)
        if (large) wordsStayWhole(welcome)
        save("0-welcome")
        assertTrue(start.performClick())
        look("1-choose", "How will you use Glassworks?")
        if (large) wordsStayWhole(scene) else assertEquals("$kind: light follows the plates", 1f, lamp.shows, .01f)
        FirstRun.pickPocket(app, true)
        go("FIND")
        look("2-find", "Looking for your home")
        pass(5_000)
        look("2-still", "Still looking")
        pass(5_000)
        look("2-nothing", "Where's your home?")
        wifi(false)
        pass(5_000)
        look("2-away", "Where's your home?")
        assertTrue(views(scene).filterIsInstance<TextView>().any { it.text.startsWith("You're not on Wi-Fi.") })
        wifi(true)
        @Suppress("UNCHECKED_CAST") val homes = field("homes").get(activity) as MutableMap<String, HaDiscovery.Found>
        homes[home.url] = home
        go("FIND")
        look("3-found", "There it is")
        homes["b"] = HaDiscovery.Found("Lake House", "http://192.0.2.10:8123")
        go("FIND")
        look("4-several", "Which one is yours?")
        homes.remove("b")
        type()
        look("5-lost", "Where's your home?")
        val example = views(scene).filterIsInstance<EditText>().single()
        assertEquals(if (large) "https://ha.test" else "https://home.example.com", example.hint.toString())
        assertTrue("$kind: the example fits the field", example.paint.measureText(example.hint.toString()) <=
            example.width - example.compoundPaddingLeft - example.compoundPaddingRight)
        PocketSetupActivity::class.java.getDeclaredMethod("checkAddress", String::class.java).apply { isAccessible = true }.invoke(activity, "my home")
        look("6-lost-wrong", "Where's your home?")
        example.setText("homeassistant.local")
        finder.onAddress = {}
        finder.submit()
        look("6-connecting", "Connecting to homeassistant.local")
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        go("SIGN")
        pass(640)
        val dp = activity.resources.displayMetrics.density
        for (v in views(views(window).filterIsInstance<SignInSheet>().single()).filter { it.isShown && it.hasOnClickListeners() }) {
            assertTrue("$kind sign in: ${v.contentDescription} is ${v.height / dp} dp high", v.height >= 47.5 * dp)
        }
        save("7-sign-in")
        field("account").set(activity, alex())
        go("HELLO")
        look("8-hello", "Hi, Alex")
        assertEquals("$kind: the home's colors", SetupLight.of("#f59e5b", "#2dd4bf"), lamp.colors)
        go("PICK")
        look("9-pick", "Which one opens first?")
        assertEquals("$kind: no line through a dashboard", 0f, lamp.shows, .01f)
        val row = views(window).filterIsInstance<CardRow>().last()
        row.fling(20_000) // however hard
        assertEquals("$kind: one flick, one card", 1, row.chosen)
        row.fling(-20_000)
        row.card(1).performClick()
        look("9-pick-second", "Which one opens first?")
        assertTrue(views(scene).filterIsInstance<TextView>().any { it.text.toString() == "Open Upstairs" })
        if (!launch) return
        views(scene).filterIsInstance<TextView>().first { it.text.toString() == "Open Upstairs" }.performClick()
        for ((at, wait) in listOf("a" to 420L, "b" to 460L, "c" to 260L, "d" to 420L, "e" to 280L)) {
            pass(wait)
            if (kind == "phone" && at == "a") assertEquals("the line waits for the card to land", 0f, lamp.shows, .01f)
            if (at == "c") assertEquals("$kind: the light returns under the stack", 1f, lamp.shows, .01f)
            save("launch-$at")
        }
    }

    /** How far the plate is from its place, in dp, when the dashboard comes down on it, with a frame every [frame] ms. */
    private fun offAsItLands(frame: Long): Float {
        welcome("lands")
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        field("account").set(activity, alex())
        go("PICK")
        pass(3_000)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(frame))
        views(scene).filterIsInstance<TextView>().first { it.text.startsWith("Open ") }.performClick()
        val dp = activity.resources.displayMetrics.density
        var was: DashboardLeaf.Place? = null
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(frame))
            val leaf = views(window).filterIsInstance<DashboardLeaf>().singleOrNull() ?: return@repeat
            val now = leaf.place
            if (leaf.isShown && now != null && now === was) { // it lies there until it opens
                val at = plates.now
                return kotlin.math.hypot(at.left + 60 * at.unit - now.m[4] - leaf.left, at.top + 11 * at.unit - now.m[5] - leaf.top) / dp
            }
            was = now
        }
        error("the dashboard never came down")
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun theDashboardComesDownOnItsPlate() = offAsItLands(16).let { assertTrue("$it dp off", it < 5f) }

    /** A slow phone draws about 15 frames a second. A long frame counts for a short one there, for the dashboard as for the plates. */
    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun onASlowPhoneToo() = offAsItLands(67).let { assertTrue("$it dp off", it < 5f) }

    private val plates get() = views(window).filterIsInstance<dev.glassworks.setup.SetupStage>().single()

    private fun found() {
        @Suppress("UNCHECKED_CAST") (field("homes").get(activity) as MutableMap<String, HaDiscovery.Found>)[home.url] = home
        go("FIND")
    }

    /** The stack is the wall panel's own ([dev.glassworks.setup.SetupStage]): its rings, its glass, its way of taking a home. */
    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun itLooksForAHomeAsAWallPanelDoes() {
        welcome("stack")
        go("CHOOSE"); pass(1_500)
        assertEquals("a slow phone draws plain rings", dev.glassworks.setup.SetupMove.of(app), plates.can)
        assertEquals(0, plates.ringsOut)
        FirstRun.pickPocket(app, true)
        go("FIND"); pass(400)
        assertTrue("rings go out", plates.ringsOut > 0)
        val at = plates.now.run { left to top }
        found(); pass(200)
        assertEquals("the last ring is still on its way in", 0f, plates.litNow(0), 0f)
        pass(700)
        assertEquals("and lights the lowest plate", listOf(1f, 0f, 0f), (0..2).map(plates::litNow))
        pass(1_500)
        assertTrue("it went where the words leave room", at != plates.now.run { left to top })
        assertEquals(0, plates.ringsOut)
        assertTrue("nothing draws for nothing", !plates.running)
        go("SIGN"); pass(1_500)
        assertEquals("the same plate, lit the same", listOf(1f, 0f, 0f), (0..2).map(plates::litNow))
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        field("account").set(activity, alex())
        go("HELLO"); pass(2_500)
        assertEquals(listOf(1f, 1f, 0f), (0..2).map(plates::litNow))
    }

    /** Two titles were readable through each other: the old one even waited for the delay it had come in with. */
    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun oldWordsAreGoneBeforeTheNextOnesCanBeRead() {
        welcome("stack")
        go("CHOOSE"); pass(1_500)
        FirstRun.pickPocket(app, true)
        fun changes(what: String, step: () -> Unit) {
            val old = scene
            step()
            val new = scene
            assertTrue(what, old !== new)
            var ms = 0
            while (new.alpha < 1f || new.translationY != 0f) {
                pass(16); ms += 16
                assertTrue("$what, $ms ms: ${old.alpha} and ${new.alpha}", old.parent == null || minOf(old.alpha, new.alpha) < .05f)
                assertTrue("$what takes no longer than it did", ms <= 780)
            }
            assertTrue("$what: the old ones are gone", old.parent == null)
        }
        changes("looking") { go("FIND") }
        pass(1_000)
        changes("found") { found() }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun aHomesColorsComeOverThePlatesWithTheRoom() {
        welcome("stack")
        plates.can = dev.glassworks.setup.SetupMove.ALL
        go("CHOOSE"); pass(1_500)
        FirstRun.pickPocket(app, true)
        found(); pass(1_500)
        go("SIGN"); pass(1_500)
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        field("account").set(activity, alex())
        fun drawn() = window.draw(Canvas(Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)))
        go("HELLO")
        repeat(10) { pass(96); drawn() }
        assertTrue("on their way", plates.toneSets > 1)
        repeat(16) { pass(96); drawn() }
        assertEquals("they have them", 1, plates.toneSets)
        assertTrue(lamp.colors != dev.glassworks.ui.SetupLight.BRAND)
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun theStackRestsWhileNobodySeesIt() {
        welcome("stack")
        go("CHOOSE"); pass(1_500)
        FirstRun.pickPocket(app, true)
        go("FIND"); pass(400)
        assertTrue(plates.running && plates.ringsOut > 0)
        stage.screen(false)
        assertTrue("the screen is off", !plates.running)
        stage.screen(true); pass(400)
        assertTrue("and looks on afterwards", plates.running && plates.ringsOut > 0)
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun withMotionOffAHomeIsLitAtOnce() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        welcome("stack", wait = 64)
        FirstRun.pickPocket(app, true)
        go("FIND"); pass(400)
        assertEquals(0, plates.ringsOut)
        assertTrue(!plates.running)
        found(); pass(32)
        assertEquals(1f, plates.litNow(0), 0f)
    }

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun theAddressHintIsReadableBesideTheLamp() {
        RuntimeEnvironment.setFontScale(2f)
        welcome("hint")
        FirstRun.pickPocket(app, true)
        type()
        pass(2_000)
        val field = views(scene).filterIsInstance<EditText>().single()
        assertTrue(stage.beside)
        assertEquals(1f, lamp.shows, .01f)
        assertTrue("the address is empty", field.text.isEmpty() && !field.hint.isNullOrEmpty())
        field.isCursorVisible = false
        readable(field)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun theFirstChoiceIsReadableInTheGlow() {
        RuntimeEnvironment.setFontScale(2f)
        val welcome = welcome("choice")
        assertTrue(views(welcome).filterIsInstance<TextView>().single { it.text.toString() == "Get started" }.performClick())
        pass(2_000)
        readable(views(scene).filterIsInstance<TextView>().single { it.text.toString() == "Your dashboards in an app you carry." })
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun aFoundHomesAddressIsReadable() {
        RuntimeEnvironment.setFontScale(2f)
        welcome("found")
        FirstRun.pickPocket(app, true)
        @Suppress("UNCHECKED_CAST") (field("homes").get(activity) as MutableMap<String, HaDiscovery.Found>)[home.url] = home
        go("FIND")
        pass(2_000)
        readable(views(scene).filterIsInstance<TextView>().single { it.text.toString() == "homeassistant.local:8123" })
    }

    /** Two draws of the same view. Compare the ink to the background only where the letters actually fall. */
    private fun readable(label: TextView) {
        assertEquals("the room is lit", 1f, lamp.lit, .01f)
        val bounds = Rect()
        if (!label.getGlobalVisibleRect(bounds) || bounds.height() < label.height) {
            label.requestRectangleOnScreen(Rect(0, 0, label.width, label.height), true)
            pass(64)
        }
        assertTrue("the label is in view", label.getGlobalVisibleRect(bounds) && bounds.width() == label.width && bounds.height() == label.height)
        val xy = IntArray(2)
        label.getLocationInWindow(xy)
        val bitmap = Bitmap.createBitmap(label.width, label.height, Bitmap.Config.ARGB_8888)
        fun draw() = IntArray(label.width * label.height).also {
            bitmap.eraseColor(Color.TRANSPARENT)
            window.draw(Canvas(bitmap).apply { translate(-xy[0].toFloat(), -xy[1].toFloat()) })
            bitmap.getPixels(it, 0, label.width, 0, 0, label.width, label.height)
        }
        val shown = draw()
        val ink = if (label is EditText) label.currentHintTextColor else label.currentTextColor
        if (label is EditText) label.setHintTextColor(Color.TRANSPARENT) else label.setTextColor(Color.TRANSPARENT)
        val backing = draw()
        var lowest = Double.POSITIVE_INFINITY
        for (i in shown.indices) {
            val pixel = backing[i]
            if (pixel == shown[i]) continue
            assertEquals("opaque background", 255, Color.alpha(pixel))
            lowest = minOf(lowest, Themes.contrast(ink, pixel))
        }
        assertTrue("the label has contrast $lowest", lowest.isFinite() && lowest >= 4.5)
    }

    @Test @Config(qualifiers = "de-w360dp-h740dp-night-xhdpi") fun aLongerTitleWithMotionOff() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val welcome = welcome("de", wait = 64)
        val title = views(welcome).filterIsInstance<TextView>().first { "Willkommen" in it.text }
        val dp = activity.resources.displayMetrics.density
        assertEquals(1f, lamp.shows, .01f)
        assertTrue(lamp.y <= title.top - 30f * dp + 1f)
        save("0-welcome")
        assertTrue(views(welcome).filterIsInstance<TextView>().single { it.text.toString() == "Los geht's" }.performClick())
        pass(64)
        val y = lamp.y
        look("1-choose", "Wie möchtest du Glassworks nutzen?")
        assertEquals("the line is already at rest", y, lamp.y, .01f)
        FirstRun.pickPocket(app, true)
        type()
        look("5-lost", "Wo ist dein Zuhause?")
        val address = views(scene).filterIsInstance<EditText>().single()
        assertTrue(address.requestFocus())
        address.setText("homeassistant.local")
        address.setSelection(address.length())
        val keys = (280 * dp).toInt()
        stage.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, keys)).build())
        pass(64)
        assertEquals("the line goes out at once", 0f, lamp.shows, .01f)
        val bounds = Rect()
        assertTrue(address.getGlobalVisibleRect(bounds) && bounds.height() == address.height && bounds.bottom <= window.height - keys)
        save("keyboard")
    }

    /** The made-up home the wall panel's DashboardStepMockups has too, on the same screens. Only for its pictures. */
    private fun madeUp(kind: String) {
        assumeTrue(System.getProperty("s1.mockupDir") != null)
        val made = JSONObject(RepoFiles.inModule("src/test/resources/dev/glassworks/dashboard/made-up.json").readText())
        welcome("")
        FirstRun.pickPocket(app, true)
        field("home").set(activity, SetupHome(home.url, HaDiscovery.SOURCE_MDNS, home.name, StoredAuth(home.url, "${home.url}/glassworks/", "made-up")))
        for (night in listOf(true, false)) {
            this.kind = "pocket-$kind-${if (night) "dark" else "light"}"
            fun of(name: String) = DashboardOutline.of(made.getJSONObject(name))!!
            field("account").set(activity, HomeAccount("Alex", "Maple Street", HomeLook.of(made.getJSONObject("themes"), null, night), listOf(
                HomeAccount.Dashboard("home", "", DashboardOutline.ofRooms(made.getJSONArray("areas"), made.getJSONArray("floors"))!!, default = true),
                HomeAccount.Dashboard("home-main", "Tablet", of("home")), HomeAccount.Dashboard("energy", "Energy", of("energy")))))
            go("PICK")
            pass(1_400)
            save("default")
            views(window).filterIsInstance<CardRow>().last().card(1).performClick()
            pass(1_400)
            save("tablet")
        }
    }
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun madeUpOnASquare() = madeUp("480x480")
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun madeUpOnAPanel() = madeUp("1440x720")
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun madeUpOnATablet() = madeUp("1280x800")
    @Test @Config(qualifiers = "w375dp-h667dp-xhdpi") fun madeUpOnAPhone() = madeUp("750x1334")

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun aPhone() = walk("phone", launch = true)
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun theSmallestPhone() = walk("small")
    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun aPhoneOnItsSide() = walk("side", launch = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun aTablet() = walk("tablet")
    @Test @Config(sdk = [30, 34], qualifiers = "w320dp-h568dp-xhdpi") fun largeText() {
        RuntimeEnvironment.setFontScale(2f)
        walk(if (android.os.Build.VERSION.SDK_INT == 30) "large11" else "large")
    }
}
