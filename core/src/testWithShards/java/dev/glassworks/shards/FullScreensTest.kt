/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.shard.FullScreen
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A shard's full screen: over the dashboard, in the screensaver's place, and gone without a trace. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FullScreensTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private var clock = 0L
    private val screens = FullScreens { clock }
    private val root = FrameLayout(app).apply { addView(View(app)) }
    private var changes = 0
    private val music = screens.Host("music") { runCatching(it) }

    private class Screen(val broken: Boolean = false) : FullScreen {
        val said = ArrayList<String>()
        override fun create(context: Context): View { said += "create"; check(!broken); return View(context) }
        override fun onHidden() { said += "hidden" }
        override fun onDismissed() { said += "dismissed" }
    }

    @Test fun `it covers the dashboard and takes the touches that miss`() {
        screens.attach(root) { changes++ }
        val s = Screen()
        assertTrue(music.show(s))
        assertTrue(music.isShowing && screens.showing)
        val layer = root.getChildAt(1)
        assertTrue(layer.isClickable)
        assertEquals("over the screensaver's 6 dp, under the overlays' 8 dp", 7f, layer.elevation, 0f)
        music.close()
        music.close()
        assertEquals(1, root.childCount)
        assertEquals(listOf("create", "hidden"), s.said)
        assertEquals(2, changes)
    }

    @Test fun `Back closes it as a person would`() {
        screens.attach(root) {}
        assertFalse("nothing to close", screens.back())
        val s = Screen()
        music.show(s)
        assertTrue(screens.back())
        assertFalse(music.isShowing)
        assertEquals(listOf("create", "hidden", "dismissed"), s.said)
    }

    @Test fun `by the time a shard hears it's gone, its host says so too, and a new activity is no goodbye`() {
        screens.attach(root) {}
        val said = ArrayList<Boolean>()
        val s = object : FullScreen {
            override fun create(context: Context) = View(context)
            override fun onHidden() { said += music.isShowing }
        }
        music.show(s)
        screens.detach(root)
        screens.attach(root) {}
        music.close()
        assertEquals(listOf(true, false), said)
    }

    @Test fun `a new activity gets it again, and one asked for without an activity waits`() {
        val s = Screen()
        assertTrue(music.show(s))
        assertEquals(emptyList<String>(), s.said)
        screens.attach(root) {}
        assertEquals(listOf("create"), s.said)
        screens.detach(root)
        assertFalse(screens.showing)
        assertTrue("the shard still wants it", music.isShowing)
        val next = FrameLayout(app)
        screens.attach(next) {}
        assertEquals(listOf("create", "hidden", "create"), s.said)
        assertEquals(1, next.childCount)
        screens.detach(root) // the old activity's late goodbye
        assertTrue(screens.showing)
    }

    @Test fun `one shard's at a time, six a minute, and none once it stopped or fails`() {
        screens.attach(root) {}
        val other = screens.Host("other") { runCatching(it) }
        assertTrue(music.show(Screen()))
        assertFalse(other.show(Screen()))
        repeat(FullScreens.MAX_SHOWS - 1) { assertTrue(music.show(Screen())) }
        assertFalse(music.show(Screen()))
        assertTrue("a refusal changes nothing", music.isShowing)
        clock += 60_000
        assertFalse("a view that couldn't be made", music.show(Screen(broken = true)))
        assertFalse(music.isShowing)
        assertEquals(1, root.childCount)
        assertTrue(music.show(Screen()))
        music.stop()
        assertFalse(screens.showing)
        assertFalse(music.show(Screen()))
        assertTrue(other.show(Screen()))
        music.stop()
        assertTrue("a late stop leaves another's alone", other.isShowing)
    }

    @Test fun `it takes the screensaver's place, which is back at once when nobody touched the panel`() {
        val saver = IdleHost("photos", "Photos", false, { true }, { it() }).apply {
            register(object : Screensaver { override fun create(context: Context, media: HomeAssistantMedia) = View(context) })
        }
        val covers = ArrayList<Boolean>()
        val display = IdleDisplay(root, { saver }, 60_000, { false }, { clock }, coversPage = { covers += it }, replaced = { screens.showing })
        screens.attach(root) { if (screens.showing) display.leave() else display.resume() }
        clock = 200_000
        display.idle(120_000)
        assertTrue(display.showing)
        music.show(Screen())
        assertFalse("not under it", display.showing)
        display.idle(180_000)
        assertFalse(display.showing)
        music.close()
        assertTrue("due all along, so the dashboard doesn't flash", display.showing)
        display.idle(0)
        music.show(Screen())
        music.close()
        assertFalse("someone touched the panel: the dashboard", display.showing)
        assertEquals(listOf(true, false, true, false), covers)
    }
}
