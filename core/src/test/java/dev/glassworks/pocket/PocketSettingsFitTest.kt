/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.testing.RepoFiles
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Pocket's settings in the sidebar's width and in the drawer's, with everything open: each word can be read, and each button hit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketSettingsFitTest {
    private val load = Inter.load
    private val names = (1..6).map { "Conservatory and upstairs bedrooms — $it" }

    @Before fun font() { Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() } }

    @After fun reset() {
        Inter.load = load
        Language.reset()
        Dashboards.clear()
    }

    private class Shown(val settings: PocketSettings, private val widthDp: Int) {
        private val dp = settings.resources.displayMetrics.density
        fun layout() = apply {
            val w = (widthDp * dp).toInt()
            val h = (900 * dp).toInt()
            repeat(2) {
                settings.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                settings.layout(0, 0, w, h)
            }
        }
        fun all(v: View = settings): List<View> = if (v.visibility != View.VISIBLE) emptyList() else
            listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        fun texts() = all().filterIsInstance<TextView>()
        fun tap(words: String) = apply {
            generateSequence<View>(texts().first { it.text.toString() == words }) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
            layout()
        }
        fun dp(px: Int) = px / dp
    }

    private fun show(widthDp: Int = 256, dashboard: String = "Default", vitro: Boolean = true): Shown {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val homes = listOf(Home("a", "Harbour House", address = HomeAddress("http://homeassistant.local:8123", "")), Home("b", "Cabin", address = HomeAddress("http://cabin.local:8123", "")))
        val now = PocketSettings.Now({ homes[0] }, { homes }, { dashboard }, vitro, "1.3.0", homeAssistantApp = true, anotherOpens = true)
        val settings = PocketSettings(activity, now, OverlayLook(Themes.DEFAULT.palette), object : PocketSettings.Actions {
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
        activity.setContentView(settings)
        ShadowLooper.idleMainLooper()
        return Shown(settings, widthDp).layout()
    }

    /** In the narrowest sidebar that PocketMenu opens them over, in the usual one and in their own drawer. */
    private fun everyState(check: (where: String, shown: Shown) -> Unit) {
        val languages = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")
        for (scale in listOf(1f, 2f)) for (language in languages) listOf(if (scale > 1f) 244 else 200, 256, 320).forEach { check("$language at $scale in $it dp", allOpen(scale, language, it)) }
    }

    private fun allOpen(scale: Float, language: String, width: Int): Shown {
        RuntimeEnvironment.setFontScale(scale)
        Language.setProfile(language)
        val t = Catalog("pocket")
        return show(width, vitro = width == 256).apply { listOf("pocket.wall", "pocket.signOut", "pocket.homes.remove").forEach { tap(t(it)) } }
    }

    @Test fun everyWordAndSignIsThereInEveryLanguage() {
        val wrong = sortedSetOf<String>()
        everyState { where, shown ->
            // The open home's own name and address, and at the largest text a long choice, shorten in their one line.
            val shortens = setOf("Harbour House", "homeassistant.local") + if ("at 2.0" in where) setOf("Predeterminado") else emptySet()
            for (v in shown.texts().filter { it.text.toString() !in shortens }) {
                val lines = v.layout ?: continue
                val label = generateSequence<View>(v) { it.parent as? View }.any { it.hasOnClickListeners() }
                for (i in 0 until lines.lineCount) {
                    if (lines.getEllipsisCount(i) > 0) wrong += "$where: cut: ${v.text}"
                    val end = lines.getLineEnd(i)
                    if (label && i < lines.lineCount - 1 && v.text[end - 1] !in " \n-\u00a0\u200b") wrong += "$where: broken: ${v.text}"
                }
            }
            for (v in shown.all().filterIsInstance<PocketSettings.Sign>()) {
                val row = v.parent as View
                if (v.left < 0 || v.right > row.width) wrong += "$where: a sign at ${shown.dp(v.left)} of ${shown.dp(row.width)} dp"
            }
        }
        if (wrong.isNotEmpty()) System.err.println(wrong.joinToString("\n"))
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun whatCanBeTappedIsLargeEnough() {
        val small = sortedSetOf<String>()
        everyState { where, shown ->
            for (v in shown.all()) if (v.hasOnClickListeners() && shown.dp(v.height) < 44f) small += "$where: ${(v as? TextView)?.text} ${shown.dp(v.height)} dp"
        }
        assertTrue(small.joinToString("\n"), small.isEmpty())
    }

    @Test fun twoDashboardsThatStartAlikeCanBeToldApart() {
        Dashboards.report(names.mapIndexed { n, name -> Dashboard("dashboard-$n", name) })
        for (width in listOf(256, 320)) {
            val shown = show(width).tap("Opens with")
            for (name in names) {
                val v = shown.texts().single { it.text.toString() == name }
                assertTrue("$name in $width dp", (0 until v.lineCount).all { v.layout.getEllipsisCount(it) == 0 } && v.layout.height <= v.height)
            }
        }
    }

    /** Beside the label at the usual size, under it where it doesn't fit there. */
    @Test fun whatItOpensWithIsAlwaysToBeSeen() {
        fun Shown.place() = texts().single { it.text.toString() == "Default" }.let { v ->
            assertTrue("all of it", v.width >= v.paint.measureText("Default") && v.layout.getEllipsisCount(0) == 0)
            val label = texts().single { it.text.toString() == "Opens with" }
            fun top(x: View) = IntArray(2).also(x::getLocationInWindow)[1]
            top(v) >= top(label) + label.height
        }
        assertEquals("beside", false, show().place())
        RuntimeEnvironment.setFontScale(2f)
        for (width in listOf(256, 320)) assertEquals("under, in $width dp", true, show(width).place())
    }

    @Test fun theTwoEnginesAreAsWideAsEachOtherUntilOneNeedsMore() {
        fun widths() = show().let { s -> listOf("Vitro", "Browser").map { name -> s.texts().single { it.text.toString() == name }.also { v -> assertEquals(name, 1, v.lineCount) }.width } }
        widths().let { (vitro, browser) -> assertEquals(vitro.toFloat(), browser.toFloat(), 1f) }
        RuntimeEnvironment.setFontScale(2f)
        widths().let { (vitro, browser) -> assertTrue("$vitro and $browser", browser > vitro) }
    }
}
