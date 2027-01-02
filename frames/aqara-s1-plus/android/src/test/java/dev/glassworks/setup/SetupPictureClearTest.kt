/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.testing.EndsScreens
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The picture on setup's radio pages has the room over the words, or beside them. The devices around the stack and their
 * lines stood behind the title, the card and Continue on an upright panel whenever the radio's page was the first one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupPictureClearTest {
    @get:Rule val screens = EndsScreens()
    @get:Rule val light = LightInPlace()
    @Before fun font() = Mockup.interFromSources()
    @After fun language() = Language.setProfile(null)

    private fun wrong(on: RadioPages.Screen, language: String, page: RadioPages.Page, first: Boolean): List<String> {
        val s = RadioPages.show(on, language, page, first = first)
        val at = "$on, $language, $page${if (first) " as setup's first page" else ""}"
        val stage = SetupEyes.stage(s)
        val tiles = stage.around
        // The stack is 104 units wide and about 98 high, in the middle of its box of 120.
        val stack = stage.box.let { b -> RectF(b.left + 8 * b.unit, b.top + 11 * b.unit, b.left + 112 * b.unit, b.top + 109 * b.unit) }
        val picture = tiles.map { "a device" to it } + tiles.map { "a line" to RectF(minOf(it.centerX(), stack.centerX()), minOf(it.centerY(), stack.centerY()), maxOf(it.centerX(), stack.centerX()), maxOf(it.centerY(), stack.centerY())) } + ("the stack" to stack)
        val column = SetupEyes.scroll(s).parent as View
        // What there is to read, to tap and to see: the words, the buttons, and whatever has a ground of its own, as the card has.
        val words = SetupEyes.views(column).filter { it.isShown && (it is TextView && it.text.isNotBlank() || it.isClickable || it.background != null) }
            .map { it to SetupEyes.seen(s, it) }.filter { (_, r) -> !r.isEmpty }.toList()
        val wrong = ArrayList<String>()
        // The question fills a square screen: nothing stands around the small stack there.
        val none = page == RadioPages.Page.QUESTION && on.over && on.w > on.h * .8f
        if (tiles.size != if (none) 0 else if (on.over) 4 else 5) wrong += "$at: ${tiles.size} devices"
        for ((what, r) in picture) for ((v, w) in words) if (RectF.intersects(r, RectF(w))) wrong += "$at: $what $r is behind ${(v as? TextView)?.text ?: v.javaClass.simpleName} $w"
        for ((i, r) in tiles.withIndex()) {
            if (r.left < 0 || r.top < 0 || r.right > on.w || r.bottom > on.h) wrong += "$at: a device $r is past the edge"
            for (o in tiles.drop(i + 1)) if (RectF.intersects(r, o)) wrong += "$at: two devices lie over each other"
        }
        screens.end()
        return wrong
    }

    private fun check(vararg pages: RadioPages.Page, first: Boolean) = assertEquals("", RadioPages.SCREENS.flatMap { on ->
        listOf("en", "de").flatMap { language -> pages.flatMap { wrong(on, language, it, first) } }
    }.let { all -> if (all.isEmpty()) "" else "${all.size}:\n" + all.take(40).joinToString("\n") })

    @Test fun nothingIsBehindTheWordsAsTheFirstPage() = check(RadioPages.Page.QUESTION, RadioPages.Page.ZIGBEE, first = true)
    @Test fun nothingIsBehindTheQuestion() = check(RadioPages.Page.QUESTION, RadioPages.Page.STARTING, first = false)
    @Test fun nothingIsBehindTheCard() = check(RadioPages.Page.ZIGBEE, RadioPages.Page.BORDER, first = false)
    @Test fun nothingIsBehindAnyOtherAnswer() = check(RadioPages.Page.JOINING, RadioPages.Page.JOINED, RadioPages.Page.ERROR, first = false)

    /** Turned around, or without Android's bars: the devices go along. */
    @Test fun theDevicesFollowTheScreen() {
        val upright = RadioPages.Screen(750, 1334, 240)
        val s = RadioPages.show(upright, "en", RadioPages.Page.ZIGBEE)
        val was = SetupEyes.stage(s).around
        Mockup.layout(s, 1334, 750)
        val beside = SetupEyes.stage(s).around
        val scroll = SetupEyes.box(s, SetupEyes.scroll(s))
        for (r in beside) assertEquals("$r is beside the words $scroll", true, r.right < scroll.left)
        Mockup.layout(s, 750, 1334)
        assertEquals(was, SetupEyes.stage(s).around)
    }
}
