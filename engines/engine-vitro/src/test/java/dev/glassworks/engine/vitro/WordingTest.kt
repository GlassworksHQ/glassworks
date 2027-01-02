/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Home Assistant's words come in while a page is drawn with the ones Vitro has: it's drawn again only for a word that's another one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class WordingTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    @Before fun setUp() { HaDisplay.reset(); HaText.reset(); HaText.useClasspathEnglish = false; HaText.nothingGiven() }
    @After fun tearDown() { HaText.useClasspathEnglish = true; HaText.reset(); HaText.nothingGiven() }

    private val open = "ui.card.cover.open_cover"

    /** Whether the words somebody has are others once [strings] are in. */
    private fun changes(language: String, vararg strings: Pair<String, String>): Boolean {
        val before = HaText.wording
        HaText.install(language, strings.toMap())
        return HaText.wording != before
    }

    @Test fun theSameWordsAreNoChange() {
        assertEquals("Open cover", HaText.ui(open))
        assertEquals(false, changes("en", open to "Open cover", "ui.other" to "Nobody asked for it"))
        assertEquals("another word for one that was drawn", true, changes("en", open to "Open the cover"))
        assertEquals("Open the cover", HaText.ui(open))
        assertEquals("and it's gone again", true, changes("en"))
    }

    @Test fun aWordThereWasNoneForIsAChange() {
        assertNull(HaText.word("ui.new"))
        assertEquals(false, changes("en", "ui.newer" to "Newer"))
        assertEquals(true, changes("en", "ui.new" to "New"))
    }

    /** Somebody asks for a word while the new ones are just put in: whoever drew the old one still hears that it's another one. */
    @Test fun aWordAskedForInBetweenIsNotTakenForTheOldOne() {
        val old = listOf(open, "ui.card.cover.close_cover").associateWith { HaText.ui(it) }
        val asks = CountDownLatch(1)
        val asked = CountDownLatch(1)
        // The change itself is the first to look at the new words. That one is as it was, and the other is asked for before it's looked at.
        val words = object : AbstractMap<String, String>() {
            private var first: String? = null
            override val entries = old.entries
            override fun get(key: String): String? {
                if (key !in old) return null
                if (first == null) {
                    first = key
                    val other = old.keys.single { it != key }
                    val reader = thread { asks.countDown(); HaText.word(other); asked.countDown() }
                    assertTrue(asks.await(5, TimeUnit.SECONDS))
                    // It has its word, or waits for this change to be over.
                    val late = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (asked.count > 0 && reader.state != Thread.State.BLOCKED) { assertTrue("it never got there", System.nanoTime() < late); Thread.sleep(1) }
                }
                return if (key == first) old[key] else "Another word"
            }
        }
        val before = HaText.wording
        HaText.install("en", words)
        assertTrue("it was asked for", asked.await(5, TimeUnit.SECONDS))
        assertEquals(before + 1, HaText.wording)
    }

    @Test fun anotherLanguageAndAWebPageAreAlwaysOne() {
        assertEquals(true, changes("de"))
        assertEquals(false, changes("de", "ui.x" to "X"))
        HaText.forAPage()
        assertEquals("the page has all of them", true, changes("de", "ui.x" to "Y"))
        assertEquals("the very same", false, changes("de", "ui.x" to "Y"))
    }

    @Test fun aPageIsBuiltAgainOnlyForAWordItShows() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        store.applyCompressedEvent(JSONObject("""{"a": {"cover.a": {"s": "open", "a": {"supported_features": 3, "friendly_name": "Blind"}}}}"""), emptySet())
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [{"type": "tile", "entity": "cover.a", "features": [{"type": "cover-open-close"}]}]}]}""")), null)
        val page = vv.viewCache.getValue(0)
        fun install(word: String) {
            HaText.install("en", mapOf(open to word, "ui.card.cover.stop_cover" to "Stop cover", "ui.card.cover.close_cover" to "Close cover"))
            vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
        }
        install("Open cover")
        assertEquals("the very same words", 0, vv.localeRebuilds)
        assertSame(page, vv.viewCache.getValue(0))
        install("Open the cover")
        assertEquals(1, vv.localeRebuilds)
        assertNotSame(page, vv.viewCache.getValue(0))
        assertTrue(HaText.wording > 0)
    }
}
