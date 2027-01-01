/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.glassworks.engine.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a page starts besides showing itself, with taps and Gecko's own answers: the whole screen for a part of it, a file to
 * save, a file to pick, and a link that leads nowhere.
 */
@RunWith(AndroidJUnit4::class)
class PageAsksTest : EngineHarness() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.gecko(ha)

    private lateinit var page: Page

    private fun tap(cssY: Int) {
        val at = IntArray(2)
        onMain { page.view.getLocationOnScreen(at) }
        val density = page.view.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + 60 * density, at[1] + cssY * density, 0)
            instrumentation.sendPointerSync(e)
            e.recycle()
            SystemClock.sleep(60)
        }
    }

    private fun opened() {
        assumeFalse("Pocket has the current GeckoView", Subjects.legacyGecko)
        host.tellsOfFiles = true
        page = open()
        load(page, "${ha.origin}$PAGE")
        await("nothing over the page") { var over = true; onMain { over = page.showsLoading }; !over }
        assertEquals(View.VISIBLE, page.view.visibility)
        SystemClock.sleep(1_000)
        host.events.clear()
    }

    private fun kinds() = host.events.filter { it.kind in listOf(RecordingHost.START, RecordingHost.STOP, RecordingHost.UNAVAILABLE, RecordingHost.LOCATION) }

    @Test fun theWholeScreenIsSaidAndGivenBack() {
        opened()
        repeat(2) {
            tap(cssY = 40)
            await("a part of the page has the whole screen: $host") { host.leaveFullScreen != null }
            SystemClock.sleep(1_000)
            onMain { host.leaveFullScreen!!() }
            await("and gives it back: $host") { host.leaveFullScreen == null }
            SystemClock.sleep(1_000)
        }
        assertEquals(listOf("true", "false", "true", "false"), host.events.filter { it.kind == RecordingHost.FULL_SCREEN }.map { it.value })
        assertEquals("no page came or went", emptyList<Any>(), kinds())
    }

    /** The load went well, as Gecko sees it, and the page that was there stays. */
    private fun aFileIsSaid(cssY: Int, from: String) {
        opened()
        tap(cssY)
        await("the load ends: $host") { host.count(RecordingHost.STOP) > 0 }
        SystemClock.sleep(1_000)
        assertEquals(listOf("start($from$FILE)", "unavailable(DOWNLOAD)", "stop(true)"), kinds().map { it.toString() })
        assertTrue("the page stays", there())
    }

    @Test fun aFileIsSaidAndThePageStays() = aFileIsSaid(cssY = 140, from = ha.origin)
    @Test fun aFileOfAnotherSiteIsSaidAndThePageStays() = aFileIsSaid(cssY = 540, from = ha.origin.replace("127.0.0.1", "localhost"))

    @Test fun aFilePickerIsSaidAndCanceled() {
        opened()
        repeat(2) { n ->
            tap(cssY = 240)
            await("the picker is said: $host") { host.count(RecordingHost.UNAVAILABLE, "UPLOAD") == n + 1 }
            SystemClock.sleep(1_000)
        }
        assertEquals("the page stays", listOf("unavailable(UPLOAD)", "unavailable(UPLOAD)"), kinds().map { it.toString() })
    }

    /** The page is on screen: its first part has its color. */
    private fun there(): Boolean {
        val picture = capture(page)!!
        val density = page.view.resources.displayMetrics.density
        return picture.getPixel((150 * density).toInt(), (70 * density).toInt()) == Color.rgb(0, 128, 128)
    }

    /** A failed link is a start and a failed stop, and no more is said of it. */
    private fun aLinkFails(cssY: Int, url: String) {
        opened()
        assertTrue(there())
        tap(cssY)
        await("the load fails: $host") { host.count(RecordingHost.STOP, "false") == 1 }
        SystemClock.sleep(1_000)
        assertEquals(listOf("start($url)", "stop(false)"), kinds().map { it.toString() })
    }

    @Test fun aLinkOnTheSameSiteThatFailsLeavesThePage() {
        aLinkFails(cssY = 340, url = REFUSED)
        assertTrue(there())
    }

    /** Gecko has already taken the page away for the other site's, and doesn't say so. Pocket opens it again (PageOutings). */
    @Test fun aLinkToAnotherSiteThatFailsLeavesAnEmptyPage() {
        aLinkFails(cssY = 440, url = UNKNOWN)
        assertFalse(there())
        load(page, "${ha.origin}$PAGE")
        await("the page comes back") { there() }
    }

    companion object {
        const val PAGE = "/auth/asks"
        const val FILE = "/auth/made-up-file"

        /** Above the ports Gecko won't ask at all, and nobody's on the emulator. */
        private const val REFUSED = "http://127.0.0.1:49151/help"
        private const val UNKNOWN = "http://missing.invalid/help"
        const val BODY = """<!doctype html><meta name=viewport content="width=device-width"><style>body{margin:0}div,a,input{display:block;position:absolute;left:0;width:200px;height:80px}</style>
<div id=whole style="top:0;background:teal">whole</div><a href="$FILE" style="top:100px">file</a><input type=file style="top:200px"><a href="$REFUSED" style="top:300px">refused</a><a href="$UNKNOWN" style="top:400px">unknown</a><a id=other style="top:500px">file there</a>
<script>document.getElementById('whole').onclick=function(){this.requestFullscreen()};document.getElementById('other').href='http://localhost:'+location.port+'$FILE'</script>"""
    }
}
