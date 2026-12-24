/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.app.Activity
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.glassworks.engine.Page
import dev.glassworks.platform.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    /** The window as MainActivity has it. */
    @Suppress("DEPRECATION")
    private fun behindTheBars() = onMain {
        val window = activity.window
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (!Platform.hideSystemBarsWithInsets(window)) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        }
    }

    private fun loading(page: Page): Boolean {
        var loading = true
        onMain { loading = page.showsLoading }
        return loading
    }

    private fun tap(page: Page, cssY: Int) {
        val at = IntArray(2)
        onMain { page.view.getLocationOnScreen(at) }
        val x = at[0] + page.view.width / 4f
        val y = at[1] + cssY * activity.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            instrumentation.sendPointerSync(e)
            e.recycle()
            SystemClock.sleep(60)
        }
    }

    @Test fun aFieldAtThePagesBottomShowsAboveTheKeyboard() {
        // An emulator has a keyboard of its own, and Android's hint about full screen takes the first tap.
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("settings put secure immersive_mode_confirmations confirmed")
        val page = open()
        activity = page.view.context as Activity
        behindTheBars()
        load(page, "${ha.origin}${FakeHomeAssistant.KEYBOARD_PAGE}")
        await("the page says its sizes") { said() != null }
        // Vitro keeps its own view over a page that opens, and a touch is that view's until it goes.
        await("nothing over the page") { !loading(page) }
        SystemClock.sleep(1_000)
        val before = said()!!
        val window = page.view.height
        repeat(2) { time ->
            tap(page, (before.top + before.bottom) / 2)
            await("time $time: the page is laid out above the keyboard, ${ha.pages.takeLast(3)}") { said()!!.run { focused && height < before.height * 9 / 10 } }
            SystemClock.sleep(500)
            val open = said()!!
            assertTrue("the field shows: ${open.top} to ${open.bottom} of ${open.height}", open.top >= 0 && open.bottom <= open.height)
            assertEquals("the page's view keeps its size", window, page.view.height)
            shell("input keyevent 4")
            await("time $time: as it was, ${ha.pages.takeLast(3)}") { said()!!.height == before.height }
            // The page has its room back as the keyboard begins to slide away: a tap now would be the keyboard's.
            SystemClock.sleep(1_500)
        }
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
