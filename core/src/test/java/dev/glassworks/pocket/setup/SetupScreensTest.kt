/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.Glassworks
import dev.glassworks.GlassworksApp
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketParts
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var controller: ActivityController<PocketSetupActivity>
    private lateinit var activity: PocketSetupActivity
    private var kind = ""

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        runCatching { controller.pause().stop().destroy() }
    }

    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun field(name: String) = PocketSetupActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun go(step: String) {
        val type = field("step").type
        PocketSetupActivity::class.java.getDeclaredMethod("go", type, String::class.java).apply { isAccessible = true }
            .invoke(activity, type.enumConstants!!.first { it.toString() == step }, null)
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())
    private val window get() = activity.window.decorView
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
        assertTrue("$kind $name: all of it can be reached", content.height <= scene.height || scene.canScrollVertically(1) || scene.canScrollVertically(-1))
        val first = views(scene).filterIsInstance<TextView>().first { it.isShown }
        val seen = Rect()
        assertTrue("$kind $name: it starts with its question in view", first.getGlobalVisibleRect(seen) && seen.height() == first.height)
        save(name)
    }

    private val sunset = JSONObject("""{"default_theme":"Sunset","themes":{"Sunset":{"primary-color":"#f59e5b","accent-color":"#2dd4bf","modes":{"dark":{},"light":{}}}}}""")
    private fun outline(json: String) = DashboardOutline.of(JSONObject("""{"views":[{"sections":[$json]},{"title":"More"}]}"""))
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

    private fun walk(kind: String, launch: Boolean = false) {
        this.kind = kind
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar) // the app's manifest has it
        activity = controller.setup().get()
        pass(4_000)
        val start = views(window).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "Get started" }
        val bounds = Rect()
        assertTrue("$kind: Get started is in reach", start.getGlobalVisibleRect(bounds) &&
            bounds.width() == start.width && bounds.height() == start.height && start.height / activity.resources.displayMetrics.density >= 47.5f)
        save("0-welcome")
        assertTrue(start.performClick())
        look("1-choose", "How will you use Glassworks?")
        FirstRun.pickPocket(app, true)
        go("FIND")
        look("2-find", "Looking for your home")
        @Suppress("UNCHECKED_CAST") val homes = field("homes").get(activity) as MutableMap<String, HaDiscovery.Found>
        homes[home.url] = home
        go("FOUND")
        look("3-found", "There it is")
        homes["b"] = HaDiscovery.Found("Lake House", "http://192.0.2.10:8123")
        go("FOUND")
        look("4-several", "Which one is yours?")
        homes.remove("b")
        go("LOST")
        look("5-lost", "Where's your home?")
        PocketSetupActivity::class.java.getDeclaredMethod("checkAddress", String::class.java).apply { isAccessible = true }.invoke(activity, "my home")
        look("6-lost-wrong", "Where's your home?")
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
        go("PICK")
        look("9-pick", "Which one opens first?")
        val row = views(window).filterIsInstance<CardRow>().last()
        row.fling(20_000) // however hard
        assertEquals("$kind: one flick, one card", 1, row.chosen)
        row.fling(-20_000)
        row.card(1).performClick()
        look("9-pick-second", "Which one opens first?")
        assertTrue(views(scene).filterIsInstance<TextView>().any { it.text.toString() == "Open Upstairs" })
        if (!launch) return
        views(scene).filterIsInstance<TextView>().first { it.text.toString() == "Open Upstairs" }.performClick()
        for ((at, wait) in listOf("a" to 420L, "b" to 460L, "c" to 260L, "d" to 420L, "e" to 280L)) { pass(wait); save("launch-$at") }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-xhdpi") fun aPhone() = walk("phone", launch = true)
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun theSmallestPhone() = walk("small")
    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun aPhoneOnItsSide() = walk("side", launch = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun aTablet() = walk("tablet")
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun largeText() {
        RuntimeEnvironment.setFontScale(2f)
        walk("large")
    }
}
