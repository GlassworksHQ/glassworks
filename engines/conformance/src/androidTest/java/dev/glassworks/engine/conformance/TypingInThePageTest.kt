/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.glassworks.engine.Page
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoView

/**
 * What somebody types in a web page counts as using the panel (#4190), and what the page's own script writes doesn't. With Gecko's
 * real connection to the keyboard, asked for and called as Android does it for one: no keyboard of the emulator's is needed.
 */
abstract class TypingInThePageTest : EngineHarness() {
    /** What the page last said: which field has the focus, what's in the first one, how long the password is. */
    private fun said() = ha.pages.lastOrNull { it.startsWith("/typed/") }.orEmpty()

    private fun gecko(v: View): GeckoView? = v as? GeckoView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { gecko(g.getChildAt(it)) } }

    private fun tap(view: View, cssY: Int) {
        val at = IntArray(2)
        onMain { view.getLocationOnScreen(at) }
        val density = view.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + 60 * density, at[1] + cssY * density, 0)
            instrumentation.sendPointerSync(e)
            e.recycle()
            SystemClock.sleep(60)
        }
    }

    /** The connection a keyboard gets for the field in focus, and [act] on it where Android calls it. */
    private fun keyboard(view: GeckoView, act: (InputConnection) -> Unit) {
        var connection: InputConnection? = null
        await("Gecko gives the keyboard a connection") { onMain { connection = view.onCreateInputConnection(EditorInfo()) }; connection != null }
        connection!!.handler!!.post { act(connection!!) }
    }

    @Test fun onlyWhatSomebodyTypesCounts() {
        assumeFalse("not tried with the legacy GeckoView yet", Subjects.legacyGecko)
        val page: Page = open()
        load(page, "${ha.origin}${FakeHomeAssistant.TYPING_PAGE}")
        await("the page's script writes in its own field: ${said()}") { "own" in said() }
        await("nothing over the page") { var over = true; onMain { over = page.showsLoading }; !over }
        val view = gecko(page.view)!!
        SystemClock.sleep(1_000)

        tap(view, cssY = 30)
        await("the first field has the focus: ${said()}") { "/text/" in said() }
        keyboard(view) { k -> k.beginBatchEdit(); k.getTextBeforeCursor(10, 0); k.setSelection(0, 0); k.finishComposingText(); k.endBatchEdit() }
        SystemClock.sleep(3_000)
        assertEquals("nobody typed: a script writes, a keyboard is merely open", 0, host.count(RecordingHost.TYPED))

        keyboard(view) { it.commitText("milk", 1) }
        await("it's in the page: ${said()}") { "/milk/" in said() }
        await("and counts") { host.count(RecordingHost.TYPED) == 1 }

        // Another field: Gecko starts its input over, with a new connection.
        tap(view, cssY = 90)
        await("the password has the focus: ${said()}") { "/password/" in said() }
        SystemClock.sleep(500)
        keyboard(view) { it.commitText("1234", 1) }
        await("four characters: ${said()}") { "/milk/4/" in said() }
        await("a password counts too") { host.count(RecordingHost.TYPED) == 2 }
    }
}

@RunWith(AndroidJUnit4::class)
class GeckoTypingInThePageTest : TypingInThePageTest() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.gecko(ha)
}

/** Home Assistant's own page with Vitro on. */
@RunWith(AndroidJUnit4::class)
class VitroTypingInThePageTest : TypingInThePageTest() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.vitro(ha)
}
