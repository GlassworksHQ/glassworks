/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.app.Activity
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.glassworks.engine.Page
import dev.glassworks.engine.hideBars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The on-screen keyboard over a web page, in a window behind the system bars as the app's is (#4204): the page is laid out
 * above it, so what somebody types into shows, a dialog at the page's bottom too, and is as it was once the keyboard is gone.
 */
abstract class KeyboardRoomTest : EngineHarness() {
    private lateinit var activity: Activity

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }

    /** What the page last said of itself ([FakeHomeAssistant.KEYBOARD_PAGE]), CSS px: how tall it's laid out, and its field's top and bottom. */
    private class Said(val height: Int, val top: Int, val bottom: Int, val focused: Boolean)
    private fun said(): Said? = ha.pages.lastOrNull { it.startsWith("/said/") }?.split('/')?.let { Said(it[2].toInt(), it[3].toInt(), it[4].toInt(), it[5] == "INPUT") }

    /** The app's window: what its theme and manifest say (WindowLikeTheAppsTest holds this test's to them), and the bars as MainActivity hides them. */
    private fun behindTheBars() = onMain {
        assertTrue("a full-screen window, as the app's theme makes it", activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0)
        activity.window.hideBars()
    }

    private fun loading(page: Page): Boolean {
        var loading = true
        onMain { loading = page.showsLoading }
        return loading
    }

    private fun tap(view: View, down: Float) {
        val at = IntArray(2)
        onMain { view.getLocationOnScreen(at) }
        tapScreen(at[0] + view.width / 4f, at[1] + down)
    }

    private fun tapScreen(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            instrumentation.sendPointerSync(e)
            e.recycle()
            SystemClock.sleep(60)
        }
    }

    /** Runs [block] with Android's own secure [settings], and puts back what they were: later tests run on the same device. */
    private fun withSettings(settings: Map<String, String>, block: () -> Unit) {
        val were = settings.keys.associateWith { shell("settings get secure $it").trim() }
        try {
            settings.forEach { (k, v) -> shell("settings put secure $k $v") }
            block()
        } finally {
            were.forEach { (k, v) -> shell(if (v == "null") "settings delete secure $k" else "settings put secure $k $v") }
        }
    }

    /** Whether this device brings up a keyboard at all: for a plain field of Android's own, over the page and gone again. */
    private fun hasAKeyboard(): Boolean {
        lateinit var field: EditText
        onMain { field = EditText(activity).also { activity.addContentView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200)) } }
        SystemClock.sleep(1_000)
        tap(field, 100f)
        val shows = keyboardShows()
        if (shows) {
            shell("input keyevent 4")
            await("the plain field's keyboard goes") { !keyboardUp() }
        }
        onMain { (field.parent as ViewGroup).removeView(field) }
        return shows
    }

    /** Where on the screen Android says the window stops being visible: the keyboard's top. Asked here, not through the app's reader. */
    private fun visibleBottom(): Int {
        val visible = Rect()
        onMain { activity.window.decorView.getWindowVisibleDisplayFrame(visible) }
        return visible.bottom
    }

    private fun keyboardUp() = "mInputShown=true" in shell("dumpsys input_method")

    /** Whether Android has its keyboard up. It comes a moment after the field has the focus. */
    private fun keyboardShows(): Boolean {
        val until = SystemClock.uptimeMillis() + KEYBOARD_MS
        while (SystemClock.uptimeMillis() < until) {
            if (keyboardUp()) return true
            SystemClock.sleep(500)
        }
        return false
    }

    /** Left out only where Android itself brings no keyboard up, for its own field either. All else fails the test. */
    @Test fun aFieldAtThePagesBottomShowsAboveTheKeyboard() {
        assumeFalse("not tried with the legacy GeckoView yet", Subjects.legacyGecko)
        // An emulator has a keyboard of its own, and Android's hint about full screen takes the first tap.
        withSettings(mapOf("show_ime_with_hard_keyboard" to "1", "immersive_mode_confirmations" to "confirmed")) { typesInThePage(FakeHomeAssistant.KEYBOARD_PAGE) }
    }

    /** A field inside an inner scrollable dialog that overflows once the keyboard shrinks the page (#5569). */
    @Test fun aFieldInAScrollableDialogShowsAboveTheKeyboard() {
        assumeFalse("not tried with the legacy GeckoView yet", Subjects.legacyGecko)
        withSettings(mapOf("show_ime_with_hard_keyboard" to "1", "immersive_mode_confirmations" to "confirmed")) { typesInThePage(FakeHomeAssistant.KEYBOARD_SCROLL_PAGE) }
    }

    /** Whether the keyboard is up and the page's field shows whole above it, on a page that got lower than [before]; and where each is. */
    private fun above(before: Said, pageTop: Int, density: Float): Pair<Boolean, String> {
        val now = said()!!
        val keyboard = visibleBottom()
        // The page says whole CSS px: one of them is the difference rounding makes.
        val field = pageTop + now.bottom * density
        val shows = now.height < before.height && now.top >= 0 && field <= keyboard + density && keyboard < pageTop + before.height * density
        return shows to "keyboard from $keyboard, field to $field, page ${now.top} to ${now.bottom} of ${now.height}, ${before.height} before"
    }

    private fun typesInThePage(path: String) {
        val page = open()
        activity = page.view.context as Activity
        behindTheBars()
        assumeTrue("this device has no on-screen keyboard", hasAKeyboard())
        load(page, "${ha.origin}$path")
        await("the page says its sizes") { said() != null }
        // Vitro keeps its own view over a page that opens, and a touch is that view's until it goes.
        await("nothing over the page") { !loading(page) }
        SystemClock.sleep(1_000)
        val before = said()!!
        val window = page.view.height
        val density = activity.resources.displayMetrics.density
        val at = IntArray(2)
        onMain { page.view.getLocationOnScreen(at) }
        repeat(2) { time ->
            tap(page.view, (before.top + before.bottom) / 2 * density)
            await("time $time: the tap reaches the field, ${ha.pages.takeLast(3)}") { said()!!.focused }
            assertTrue("time $time: the field has the focus, and the page asks for no keyboard", keyboardShows())
            // The keyboard can come up in steps, and get higher once it's there (its suggestions): the page follows to the last one.
            // How long it took is in the log and in a failure, so a slow page doesn't hide behind the wait.
            val asked = SystemClock.uptimeMillis()
            while (!above(before, at[1], density).first && SystemClock.uptimeMillis() < asked + SETTLES_MS) SystemClock.sleep(100)
            val took = "after ${SystemClock.uptimeMillis() - asked} ms"
            Log.i("EngineContract", "time $time: the page is above the keyboard or given up on $took")
            repeat(2) {
                val (shows, places) = above(before, at[1], density)
                assertTrue("time $time: the field shows above the keyboard $took, $places", shows)
                SystemClock.sleep(1_000)
            }
            assertEquals("the page's view keeps its size", window, page.view.height)
            shell("input keyevent 4")
            await("time $time: as it was, ${ha.pages.takeLast(3)}") { said()!!.height == before.height }
            // The page has its room back as the keyboard begins to slide away: a tap now would be the keyboard's.
            SystemClock.sleep(1_500)
        }
    }

    private companion object {
        const val KEYBOARD_MS = 15_000L
        const val SETTLES_MS = 10_000L
    }
}

@RunWith(AndroidJUnit4::class)
class GeckoKeyboardRoomTest : KeyboardRoomTest() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.gecko(ha)
}

/** Home Assistant's own page with Vitro on: another browser view, beside Vitro's. */
@RunWith(AndroidJUnit4::class)
class VitroKeyboardRoomTest : KeyboardRoomTest() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.vitro(ha)
}
