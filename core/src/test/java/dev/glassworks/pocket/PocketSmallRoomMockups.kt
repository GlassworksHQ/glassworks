/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.testing.RepoFiles
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Pocket where there's little room: a low window, large letters, a sidebar drawn small. Skipped unless -Ps1MockupDir says where the pictures go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketSmallRoomMockups {
    private val dir = System.getProperty("s1.mockupDir")
    private val load = Inter.load
    private val t = Catalog("pocket")
    private val dark = OverlayLook(Themes.haPalette(Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()), accentChosen = false))
    private val light = OverlayLook(Themes.haPalette(Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()), accentChosen = false))

    @Before fun setUp() {
        assumeTrue(dir != null)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() }
    }

    @After fun reset() {
        ShadowChoreographer.setPaused(false)
        Inter.load = load
        Language.reset()
        Dashboards.clear()
    }

    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun save(name: String, v: View) {
        val image = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(image))
        File(dir!!, "small-room").apply { mkdirs() }.resolve("$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun tap(all: View, words: String) {
        val v = views(all).filterIsInstance<TextView>().first { it.text.toString() == words }
        generateSequence<View>(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
    }

    private fun settings(activity: Activity, look: OverlayLook): PocketSettings {
        val homes = listOf(Home("a", "Harbour House", address = HomeAddress("http://homeassistant.local:8123", "")), Home("b", "Cabin", address = HomeAddress("http://cabin.local:8123", "")))
        val now = PocketSettings.Now({ homes[0] }, { homes }, { "Default" }, true, "1.3.0", homeAssistantApp = false, anotherOpens = true)
        return PocketSettings(activity, now, look, object : PocketSettings.Actions {
            override fun back() = Unit
            override fun openWith(option: String) = Unit
            override fun drawWithVitro(on: Boolean) = Unit
            override fun openHomeAssistantApp() = Unit
            override fun useAsWallPanel() = Unit
            override fun signOut() = Unit
            override fun openHome(id: String) = Unit
            override fun addHome() = Unit
            override fun addresses() = Unit
            override fun removeHome() = Unit
        })
    }

    /** The settings 256 dp wide, with [open] tapped in turn, from [down] dp. */
    private fun drawer(name: String, heightDp: Int, look: OverlayLook, down: Int = 0, vararg open: String) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val v = settings(activity, look)
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams((256 * dp).toInt(), (heightDp * dp).toInt())) })
        pass(64)
        for (words in open) { tap(v, words); pass(400) }
        views(v).filterIsInstance<android.widget.ScrollView>().single().scrollTo(0, (down * dp).toInt())
        pass(64)
        save(name, v)
    }

    @Test fun settingsInTheSidebar() {
        Dashboards.report((1..6).map { Dashboard("dashboard-$it", "Conservatory and upstairs bedrooms — $it") })
        drawer("4-dashboards", 620, dark, 180, "Opens with")
        Language.setProfile("de")
        drawer("12-rows-de", 420, light, 2_000)
        RuntimeEnvironment.setFontScale(2f)
        drawer("5-remove-de-200", 450, dark, 5_000, t("pocket.homes.remove"))
        Language.setProfile("en")
        drawer("10-opens-with-200", 760, dark)
    }

    /** The dashboard at 1x on a 2x screen, which draws its full sidebar 128 dp wide. */
    @Test fun aSidebarDrawnSmall() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity).apply { setBackgroundColor(0xff111111.toInt()) }
        val sidebar = View(activity).apply { setBackgroundColor(0xff1c1c1c.toInt()) }
        val menu = PocketMenu(activity, { 1f }) {}
        root.addView(sidebar, FrameLayout.LayoutParams(256, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root)
        pass(64)
        val v = settings(activity, dark)
        menu.open(v, SidebarPlace(sidebar) { true })
        pass(600)
        tap(v, "Remove this home")
        pass(400)
        views(v).filterIsInstance<android.widget.ScrollView>().single().fullScroll(View.FOCUS_DOWN)
        pass(600)
        save("2-zoom-1x", root)
    }

    private fun question(name: String, second: Boolean = false, end: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val loading = PocketLoading(activity, { null }, {})
        val root = FrameLayout(activity).apply { addView(loading) }
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        pass(48)
        loading.connecting("homeassistant.local")
        loading.clock.start()
        pass(4_000)
        if (second) loading.stuck(dev.glassworks.auth.HaAuth.deniedTitle(), dev.glassworks.auth.HaAuth.deniedMessage("User is not active"), dev.glassworks.auth.HaAuth.deniedRetry(), 1L, dev.glassworks.auth.HaAuth.deniedSwitchAccount(), {}) {}
        else loading.stuck(t("pocket.reach.new", "home" to "Harbour House"), t("pocket.reach.new.why"), t("pocket.reach.here"), 1L) {}
        loading.elsewhere(t("pocket.addresses.title"), true)
        pass(1_500)
        if (end) { views(loading).filterIsInstance<android.widget.ScrollView>().forEach { it.scrollTo(0, 100_000) }; pass(64) }
        root.measure(MeasureSpec.makeMeasureSpec(root.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(root.height, MeasureSpec.EXACTLY))
        save(name, root)
    }

    @Test @Config(qualifiers = "w360dp-h330dp-xhdpi") fun aNewNetworkInALowWindow() {
        question("1-question")
        question("1-question-end", end = true)
        Language.setProfile("de")
        question("1-refused-de", second = true)
        question("1-refused-de-end", second = true, end = true)
    }

    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun aNewNetworkInAFlatWindow() {
        question("1-question-flat")
        question("1-question-flat-end", end = true)
        question("1-refused-flat", second = true)
    }

    /** The words as the app says them, under the prompt they answer. The bubble is drawn here: Android's own isn't the app's to draw. */
    @Test fun theWallPanelAwayFromHome() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val v = settings(activity, dark)
        val dp = activity.resources.displayMetrics.density
        val root = FrameLayout(activity)
        root.addView(v)
        val words = RepoFiles.inModule("src/main/resources/dev/glassworks/i18n/pocket/en.json").readText().let { org.json.JSONObject(it) }.run { optString("pocket.wall.notHome").ifEmpty { getString("pocket.notDone") } }
        root.addView(TextView(activity).apply {
            text = words
            textSize = 14f
            setTextColor(0xff1b1b1f.toInt())
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 24 * dp; setColor(0xffe4e2e6.toInt()) }
            setPadding((20 * dp).toInt(), (14 * dp).toInt(), (20 * dp).toInt(), (14 * dp).toInt())
        }, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (64 * dp).toInt(); marginStart = (24 * dp).toInt(); marginEnd = (24 * dp).toInt() })
        activity.setContentView(root)
        pass(64)
        tap(v, "Use as a wall panel")
        pass(400)
        save("8-wall-panel-away", root)
    }
}
