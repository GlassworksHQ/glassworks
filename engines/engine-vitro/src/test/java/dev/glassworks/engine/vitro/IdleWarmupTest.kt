/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleWarmup
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** What idle time loads off the main thread before the first page is prepared. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdleWarmupTest {
    private val source = HaIntl.source

    @After fun done() {
        HaIntl.source = source
        HaLocale.reset()
    }

    /** A class that was renamed would be left out without a word: a name that can't be loaded is skipped. */
    @Test fun everyClassOnTheListIsThere() {
        assertEquals(emptyList<String>(), IdleWarmup.WARMUP_CLASSES.filter { runCatching { Class.forName(it) }.isFailure })
    }

    @Test fun stopsBetweenClassesWhenAnotherOneTakesOver() {
        var asked = 0
        assertFalse(IdleWarmup.warmShared { ++asked == 3 })
        assertEquals(3, asked)
        assertTrue(IdleWarmup.warmShared { false })
    }

    /** The time format of a user's clock is read on the warmup's thread, so the first clock finds it read. */
    @Test fun theFirstClockFindsItsTimeFormatRead() {
        for ((locale, name) in listOf(FrontendLocale(language = "de") to "timeSeconds.h23", FrontendLocale(language = "en", timeFormat = "12") to "timeSeconds.h12")) {
            val read = CopyOnWriteArrayList<Pair<String, Thread>>()
            HaIntl.source = object : HaIntl.Source {
                override fun data(tag: String): HaIntl.Data {
                    val data = source.data(tag)
                    return object : HaIntl.Data by data {
                        override fun dateFormat(name: String) = data.dateFormat(name).also { read += name to Thread.currentThread() }
                    }
                }
            }
            HaLocale.set(locale, notify = false)
            val worker = thread { IdleWarmup.warmShared { false } }.also { it.join(20_000) }
            assertEquals(listOf(name to worker), read.toList())
            read.clear()
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            ClockCardView(testContext(activity), LovelaceParser.parseCard(JSONObject("""{"type":"clock","clock_size":"large","show_seconds":true}""")))
            assertTrue("the clock asks for the one that was read: $read", read.isNotEmpty() && read.all { it.first == name })
        }
    }
}
