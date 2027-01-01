/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.auth.HaAuth.Checked
import dev.glassworks.testing.RepoFiles
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The order on screen, including the controls available to TalkBack and keyboard users. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeAddressesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val load = Inter.load
    private val local = "http://homeassistant.local:8123"
    private val away = "https://harbour.example"
    private val backup = "https://backup.example"
    private var home = Home("harbour", address = HomeAddress(local, "manual"), alternatives = listOf(
        HomeRoute(Where.AWAY, HomeAddress(away, HomeFacts.SOURCE, checked = true)),
        manualRoute(Where.AWAY, backup, false),
    ))
    private val checked = mutableListOf<String>()
    private val actions = object : HomeAddresses.Actions {
        override fun check(where: Where, urls: List<String>, done: (Checked) -> Unit): () -> Unit {
            checked += urls
            done(Checked.Same(urls.first()))
            return {}
        }
        override fun set(previous: HomeRoute?, route: HomeRoute): Boolean {
            home = home.replaceRoute(previous, route)
            return true
        }
        override fun signInThere(previous: HomeRoute?, route: HomeRoute) = error("unexpected sign-in")
        override fun heard() = true
        override fun inUse() = away
        override fun shift(route: HomeRoute, by: Int) { home = home.shift(route.url, by) }
        override fun forget(route: HomeRoute) { home = home.replaceRoute(route, null) }
        override fun restoreSuggestions() = Unit
        override fun mayBeHere(): HomeNetwork? = null
        override fun here(on: HomeNetwork) = false
        override fun vpn(home: Boolean) = Unit
        override fun back() = Unit
    }
    private var look = OverlayLook(Themes.Palette(Glass.SKY, Glass.VIOLET, Glass.BG))
    private val screen by lazy {
        Inter.load = { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes() }
        HomeAddresses(app, look, { home }, actions)
    }

    @After fun restore() { Inter.load = load }

    private fun layout() {
        val display = app.resources.displayMetrics
        fun size(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        screen.measure(size(display.widthPixels), size(display.heightPixels))
        screen.layout(0, 0, screen.measuredWidth, screen.measuredHeight)
    }

    private fun views(v: View = screen): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun text(words: String) = views().filterIsInstance<TextView>().single { it.text.toString() == words }

    private fun screenshot(name: String) {
        val dir = System.getProperty("s1.mockupDir") ?: return
        val image = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
        screen.draw(Canvas(image))
        File(dir, "pocket-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun priorityAndCurrentConnectionAreIndependent() {
        layout()
        screenshot("order")
        fun button(label: String) = views().single { it.contentDescription == label }
        fun displayed() = views().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.startsWith("http") }
        assertEquals(listOf(local, away, backup), displayed())
        assertEquals(text(away).parent, text("In use").parent)
        assertTrue(views().none { it.contentDescription == "Move $local up" || it.contentDescription == "Move $backup down" })
        assertTrue(button("Move $away up").performClick())
        layout()
        assertTrue(screen.reordered)
        assertEquals(listOf(away, local, backup), displayed())
        assertEquals(text(away).parent, text("In use").parent)
        assertEquals("Address 1 of 3", text("1").contentDescription)
        assertTrue(button("Move $local down").performClick())
        assertEquals(listOf(away, backup, local), displayed())
        assertEquals(local, home.base)
    }

    private fun edit(url: String) {
        layout()
        generateSequence<View>(text(url)) { it.parent as? View }.first { it.isClickable }.performClick()
        layout()
    }

    /** The field's own example went as soon as somebody typed. */
    @Test fun whatIsNoAddressGetsAnExampleOfOne() {
        val original = home
        for ((address, example) in listOf(away to "https://home.example.com", local to "homeassistant.local:8123")) {
            edit(address)
            views().filterIsInstance<EditText>().single().setText("not an address")
            text("Save").performClick()
            layout()
            assertTrue(example, text("That doesn't look like an address. Try something like $example.").isShownIn(screen))
            screen.back()
        }
        assertTrue(checked.isEmpty())
        assertEquals(original, home)
    }

    private fun View.isShownIn(all: View) = generateSequence(this) { if (it === all) null else it.parent as? View }.all { it.visibility == View.VISIBLE }

    @Test fun aPathCannotReplaceASavedAddress() {
        val original = home
        edit(away)
        val field = views().filterIsInstance<EditText>().single()
        val paste = "https://homeassistant.local/ha/"
        field.setText(paste)
        assertTrue(text("Save").performClick())
        assertTrue(checked.isEmpty())
        assertEquals(original, home)
        assertEquals(paste, field.text.toString())
    }

    @Test fun aLocalOnlyAccountCannotForgetItsLastLocalAddress() {
        home = home.copy(localOnly = true)
        edit(local)
        screenshot("restricted")
        assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == "Forget this address" })
        assertTrue(screen.back())
        home = home.copy(alternatives = home.alternatives + manualRoute(Where.AT_HOME, "http://cabin.local:8123", false))
        edit(local)
        assertEquals(View.VISIBLE, text("Forget this address").visibility)
    }

    @Test fun checkingASuggestionKeepsItsSourceAndFollowsFutureChanges() {
        val suggestion = home.alternatives.first().checked(false)
        home = home.copy(alternatives = listOf(suggestion))
        edit(away)
        assertTrue(text("Save").performClick())
        assertEquals(away, checked.first())
        assertEquals(suggestion.checked(true), home.alternatives.single())
        assertEquals(View.VISIBLE, text("From Home Assistant").visibility)
        val reported = HomeFacts(null, backup, null, null).learntBy(home)
        assertEquals(listOf(backup), reported.alternatives.map { it.url })
        assertFalse(reported.alternatives.single().address.checked)
    }

    @Test fun aPrefilledHttpAddressRequiresExplicitConsentForUseAway() {
        val old = "http://harbour.example:8123"
        home = home.copy(alternatives = listOf(manualRoute(Where.AWAY, old, false)))
        edit(old)
        screenshot("http")
        val field = views().filterIsInstance<EditText>().single()
        field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        assertFalse(home.alternatives.single().address.plain)
        assertTrue(text("Allow HTTP away from home").performClick())
        assertTrue(home.alternatives.single().address.plain)
        assertTrue(HomeReach.mayCarry(home, old, HomeNetwork(any = true)))
        assertTrue(checked.isEmpty())
    }

    @Test fun aLocalNameSavedAsAnAwayAddressDoesNotOfferHttpAway() {
        val old = "http://inside.home.arpa:8123"
        home = home.copy(alternatives = listOf(manualRoute(Where.AWAY, old, false)))
        layout()
        screenshot("local-only")
        assertEquals(View.VISIBLE, text("That address only works at home.").visibility)
        edit(old)
        assertTrue(views().filterIsInstance<TextView>().none { it.text.toString() == "Allow HTTP away from home" })
        assertTrue(text("Save").performClick())
        assertFalse(home.alternatives.single().address.plain)
        assertTrue(checked.isEmpty())
    }

    @Test fun anExistingOriginIsRejectedBeforeAnyRequests() {
        layout()
        text("Add an address").performClick()
        layout()
        screenshot("add")
        generateSequence<View>(text("Away from home")) { it.parent as? View }.first { it.isClickable }.performClick()
        views().filterIsInstance<EditText>().single().setText("$away/")
        text("Save").performClick()
        assertEquals(View.VISIBLE, text("This address is already on the list.").visibility)
        assertTrue(checked.isEmpty())
        assertTrue(screen.back())
        assertFalse(screen.back())
        assertEquals(3, home.routes.size)
    }

    @Test @Config(qualifiers = "de-w320dp-h568dp-xhdpi") fun controlsAndNamesFitOnASmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        home = home.replaceRoute(null, manualRoute(Where.AWAY, "https://a-long-hostname-for-this-home.example:8443", false))
        layout()
        screenshot("order-large")
        val controls = views().filter { it.isClickable && it.contentDescription?.contains("http") == true }
        assertEquals(6, controls.size)
        val finger = 48 * app.resources.displayMetrics.density
        assertTrue(controls.all { it.isFocusable && it.width >= finger && it.height >= finger })
        for (route in home.routes) {
            val label = text(route.url)
            assertTrue(label.width > 0)
            assertEquals(route.url.length, label.layout.getLineEnd(label.lineCount - 1))
            assertTrue(label.layout.height <= label.height)
        }
    }

    /** Opened from the settings of a light dashboard, it's in their colors, and everything on it can be read. */
    @Test fun itIsReadableInALightDashboardsColors() {
        look = OverlayLook(Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()))
        layout()
        screenshot("order-light")
        val ground = (screen.background as android.graphics.drawable.ColorDrawable).color
        assertEquals("the settings' own ground", look.colors.bg, ground)
        for (t in views().filterIsInstance<TextView>().filter { it.text.isNotBlank() }) {
            assertTrue("${t.text}: ${Themes.contrast(t.currentTextColor or (0xff shl 24), ground)}", Themes.contrast(t.currentTextColor or (0xff shl 24), ground) >= 4.5)
        }
    }
}
