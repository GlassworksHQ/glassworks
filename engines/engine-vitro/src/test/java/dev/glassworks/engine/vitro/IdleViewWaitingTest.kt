/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.KeptViews
import dev.glassworks.engine.vitro.ui.OpenDialogs
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.TimeUnit

/** A wall panel is left alone for hours, and the first tap after that should still find its page ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class IdleViewWaitingTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val built = mutableListOf<Int>()
    private var spare = 1_024L

    private fun page(store: EntityStore = EntityStore(), views: String): VitroView {
        val owner = VitroView(activity, store, Color.BLACK).apply {
            useTestSession()
            resourcesList = emptyList()
            idlePreparer.runWarmup = { it() }
            idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(spare shl 20, 128L shl 20, 2_048L shl 20, false) }
            idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
        }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        layout(owner)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$views]}""")), "home")
        return owner
    }

    private fun layout(owner: VitroView) {
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
    }

    private fun link(path: String) = """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/$path"}}"""
    private fun text(name: String) = """{"type":"markdown","content":"$name"}"""

    /** Home with a link to each of [paths], every one a subview of a few cards. */
    private fun rooms(vararg paths: String): String {
        val home = """{"path":"home","cards":[${paths.joinToString { link(it) }}]}"""
        return (listOf(home) + paths.map { """{"path":"$it","subview":true,"cards":[${text("$it one")},${text("$it two")}]}""" }).joinToString()
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun hours(n: Long) = idle(n * 3_600_000L)

    private fun VitroView.work() = listOf(idlePreparer.ticksRun, scheduler.chunksRun, built.size)

    @After fun done() {
        VitroClock.reset()
        HaLocale.reset()
    }

    @Test fun preparedPagesWaitForDaysAndNothingRunsMeanwhile() {
        val owner = page(views = rooms("a", "b"))
        idle(5_000)
        val trees = listOf(1, 2).associateWith { owner.viewCache.getValue(it) }
        assertEquals(setOf(1, 2), owner.viewCache.preparedViews)
        val before = owner.work()
        hours(48)
        assertEquals(before, owner.work())
        assertFalse(owner.idlePreparer.isScheduled)
        for ((index, tree) in trees) assertSame(tree, owner.viewCache[index])
    }

    @Test fun aVisitedPageThatWentAfterItsTimeWaitsAgainAndThatIsAll() {
        val owner = page(views = rooms("a", "b", "c"))
        idle(5_000)
        for (path in listOf("a", "b", "home")) {
            owner.navigateToView(path)
            idle(5_000)
        }
        val last = owner.viewCache.getValue(2)
        val visited = owner.viewCache.getValue(1)
        assertFalse(1 in owner.viewCache.preparedViews)
        built.clear()
        idle(KeptViews.KEEP_MS + 10_000)
        assertEquals("built again once, for the next tap", listOf(1), built)
        assertTrue(1 in owner.viewCache.preparedViews)
        assertNotEquals(visited, owner.viewCache[1])
        assertSame("the page visited last stays as it was", last, owner.viewCache[2])

        val settled = owner.work()
        val trees = owner.viewCache.values.toList()
        hours(24)
        assertEquals("no page goes and comes back in turns", settled, owner.work())
        assertEquals(trees, owner.viewCache.values.toList())
        assertFalse(owner.idlePreparer.isScheduled)
    }

    @Test fun aVisitedPageWithoutRoomForAnotherGoesOnce() {
        val owner = page(views = rooms("a", "b", "c", "d", "e", "f", "g", "h"))
        idle(8_000)
        for (path in listOf("a", "b", "home")) {
            owner.navigateToView(path)
            idle(8_000)
        }
        assertEquals("six wait on this panel", 6, owner.viewCache.preparedViews.size)
        built.clear()
        idle(KeptViews.KEEP_MS + 10_000)
        assertNull(owner.viewCache[1])
        assertEquals(emptyList<Int>(), built)
        val settled = owner.work()
        hours(24)
        assertEquals(settled, owner.work())
    }

    @Suppress("DEPRECATION")
    private fun VitroView.lowMemory() {
        mainHandler.post { keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }
        idle(2_000)
    }

    @Test fun afterLowMemoryPreparationStartsAgainWithoutATouch() {
        val owner = page(views = rooms("a", "b"))
        idle(5_000)
        owner.lowMemory()
        assertTrue(owner.viewCache.preparedViews.isEmpty())
        idle(IdleViewPreparer.LOW_MEMORY_COOLDOWN_MS - 10_000)
        assertTrue("not before the pause is over", owner.viewCache.preparedViews.isEmpty())
        idle(20_000)
        assertEquals(setOf(1, 2), owner.viewCache.preparedViews)
        val settled = owner.work()
        hours(24)
        assertEquals(settled, owner.work())
    }

    @Test fun memoryStillShortAfterThePauseIsLookedAtAgainLater() {
        val owner = page(views = rooms("a", "b"))
        idle(5_000)
        spare = 130
        owner.lowMemory()
        hours(3)
        assertTrue(owner.viewCache.preparedViews.isEmpty())
        assertTrue("a look now and then, no polling", owner.idlePreparer.ticksRun <= 10)
        spare = 1_024
        idle(IdleViewPreparer.LOW_MEMORY_COOLDOWN_MS + 10_000)
        assertEquals(setOf(1, 2), owner.viewCache.preparedViews)
    }

    private fun aNightCovered(cover: VitroView.(Boolean) -> Unit) {
        val owner = page(views = rooms("a", "b", "c"))
        idle(5_000)
        for (path in listOf("a", "b", "home")) {
            owner.navigateToView(path)
            idle(5_000)
        }
        val trees = (0..3).associateWith { owner.viewCache.getValue(it) }
        assertEquals(setOf(3), owner.viewCache.preparedViews)
        val before = owner.work()
        owner.cover(true)
        hours(8)
        assertEquals("nothing is built in the dark", before, owner.work())
        owner.cover(false)
        idle(300)
        for ((index, tree) in trees) assertSame("page $index", tree, owner.viewCache[index])
        built.clear()
        owner.navigateToView("a")
        assertSame(trees[1], owner.viewCache[1])
        owner.navigateToView("c")
        assertSame(trees[3], owner.viewCache[3])
        assertEquals("both taps found their page", emptyList<Int>(), built)
        // Seen again, the time goes on.
        owner.navigateToView("home")
        idle(KeptViews.KEEP_MS + 10_000)
        assertNotEquals(trees[1], owner.viewCache[1])
    }

    @Test fun aNightUnderTheScreensaverKeepsEveryPage() = aNightCovered { cover.set(it) }
    @Test fun aNightWithTheScreenDarkKeepsEveryPage() = aNightCovered { cover.setDark(it) }

    @Test fun lowMemoryStillFreesPagesInTheDark() {
        val owner = page(views = rooms("a", "b"))
        idle(5_000)
        owner.navigateToView("a")
        idle(5_000)
        owner.navigateToView("home")
        idle(5_000)
        owner.cover.set(true)
        owner.lowMemory()
        idle(5_000)
        assertEquals(setOf(0), owner.viewCache.keys)
    }

    private fun VitroView.sliced(): ArrayDeque<Runnable> {
        val frames = ArrayDeque<Runnable>()
        var clock = 0L
        scheduler.sliceClock = { clock += 20L; clock }
        scheduler.postSlice = { task, _ ->
            frames.addLast(task)
            val cancel = { frames.remove(task); Unit }
            cancel
        }
        return frames
    }

    private fun halfPrepared(tapAtOnce: Boolean) {
        val cards = (1..12).joinToString { text("Card $it") }
        val owner = page(views = """{"path":"home","cards":[${link("a")}]},{"path":"a","subview":true,"cards":[$cards]}""")
        val frames = owner.sliced()
        idle(IdleViewPreparer.IDLE_DELAY_MS + 100)
        repeat(6) { frames.removeFirstOrNull()?.run() }
        val tree = owner.viewCache.getValue(1)
        val left = owner.viewCache.unfinished.getValue(1).steps.size
        assertTrue("$left cards left", left in 1..11)
        owner.cover.setDark(true)
        frames.clear()
        hours(8)
        assertTrue(frames.isEmpty())
        assertSame(tree, owner.viewCache[1])
        assertEquals(left, owner.viewCache.unfinished.getValue(1).steps.size)
        owner.cover.setDark(false)
        if (tapAtOnce) {
            idle(300)
            owner.navigateToView("a")
        } else {
            idle(IdleViewPreparer.IDLE_DELAY_MS + 100)
        }
        while (frames.isNotEmpty()) {
            frames.removeFirst().run()
            layout(owner)
        }
        assertSame(tree, owner.viewCache[1])
        assertNull(owner.viewCache.unfinished[1])
        assertEquals(!tapAtOnce, 1 in owner.viewCache.preparedViews)
        owner.navigateToView("a")
        assertEquals((1..12).map { "Card $it" }, texts(tree).filter { it.startsWith("Card") }.sortedBy { it.substringAfter(' ').toInt() })
    }

    @Test fun aHalfPreparedPageFinishesOnATapRightAfterWaking() = halfPrepared(tapAtOnce = true)
    @Test fun aHalfPreparedPageGoesOnAfterWaking() = halfPrepared(tapAtOnce = false)

    private fun texts(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        view is TextView -> listOf(view.text.toString()).filter(String::isNotEmpty)
        view is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun spoken(view: View): List<String> = when {
        view.visibility != View.VISIBLE -> emptyList()
        else -> listOfNotNull(view.contentDescription?.toString()?.ifEmpty { null }) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { spoken(view.getChildAt(it)) } else emptyList()
    }

    private fun firstFrame(owner: VitroView): Bitmap {
        layout(owner)
        owner.viewTreeObserver.dispatchOnPreDraw()
        return Bitmap.createBitmap(1024, 600, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
    }

    /** Everything here changes with time alone, or changed while the page waited. */
    private val overnight = """
        {"type":"clock","clock_size":"medium"},
        {"type":"clock","date_format":["weekday-long","day-numeric","month-long"]},
        {"type":"tile","entity":"light.hall","state_content":["state","last_changed"]},
        {"type":"entity","entity":"sensor.washer"},
        {"type":"entities","entities":[{"entity":"light.hall","secondary_info":"last-changed"},{"entity":"sensor.backup","format":"relative"},"timer.oven"]},
        {"type":"glance","entities":[{"entity":"light.hall","show_last_changed":true}]},
        {"type":"markdown","content":"Evening","visibility":[{"condition":"time","after":"18:00","before":"23:00"}]},
        {"type":"markdown","content":"Morning","visibility":[{"condition":"time","after":"06:00","before":"10:00"}]},
        {"type":"markdown","content":"Hall is on","visibility":[{"condition":"state","entity":"light.hall","state":"on"}]},
        {"type":"custom:mushroom-light-card","entity":"light.hall","secondary_info":"last-changed"}
    """

    private fun put(store: EntityStore, id: String, state: String, at: Instant, attributes: Map<String, Any?> = emptyMap()) =
        store.putLocal(EntityState(id, state, attributes, at.epochSecond.toDouble(), at.epochSecond.toDouble()))

    private fun compareAfter(evening: String, morning: String, covered: Boolean) {
        HaLocale.applyConfig(JSONObject("""{"time_zone":"UTC"}"""))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        val start = Instant.parse(evening)
        val end = Instant.parse(morning)
        val store = EntityStore()
        put(store, "light.hall", "off", start.minusSeconds(120), mapOf("supported_color_modes" to listOf("onoff")))
        put(store, "sensor.washer", start.plusSeconds(3_600).toString(), start, mapOf("device_class" to "timestamp"))
        put(store, "sensor.backup", start.minusSeconds(600).toString(), start, mapOf("device_class" to "timestamp"))
        put(store, "timer.oven", "idle", start, mapOf("duration" to "0:10:00"))
        val views = """{"path":"home","cards":[${link("room")}]},{"path":"room","subview":true,"cards":[$overnight]}"""
        VitroClock.freeze(start.toEpochMilli())
        val waited = page(store, views)
        idle(5_000)
        assertTrue(1 in waited.viewCache.preparedViews)
        val tree = waited.viewCache.getValue(1)
        if (covered) waited.cover.set(true)
        idle(end.toEpochMilli() - start.toEpochMilli())
        VitroClock.freeze(end.toEpochMilli())
        put(store, "light.hall", "on", end.minusSeconds(3_600), mapOf("supported_color_modes" to listOf("onoff")))
        put(store, "sensor.washer", end.minusSeconds(1_800).toString(), end, mapOf("device_class" to "timestamp"))
        if (covered) waited.cover.set(false)
        idle(300)
        waited.navigateToView("room")
        assertSame(tree, waited.viewCache[1])
        val frame = firstFrame(waited)
        val said = texts(tree) to spoken(tree)

        val fresh = page(store, views).also { it.idlePreparer.stop() }
        fresh.navigateToView("room")
        val expected = firstFrame(fresh)
        val freshTree = fresh.viewCache.getValue(1)
        assertEquals(texts(freshTree) to spoken(freshTree), said)
        assertTrue("$said", "Morning" in said.first && "Evening" !in said.first && "Hall is on" in said.first)
        assertTrue("the first frame differs from a page built now", expected.sameAs(frame))
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun afterANightTheFirstFrameIsRight() = compareAfter("2026-12-29T22:15:20Z", "2026-12-30T06:20:40Z", covered = true)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun afterANightWithoutAScreensaverTheFirstFrameIsRight() = compareAfter("2026-12-29T22:15:20Z", "2026-12-30T06:20:40Z", covered = false)

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun afterDaysOverTheNewYearTheFirstFrameIsRight() = compareAfter("2026-12-30T21:00:00Z", "2027-01-02T07:00:00Z", covered = true)

    // ---- Nothing runs for a page nobody sees ----

    /** Texts that go by the clock and by a fast sensor, in what isn't a CardSurface: a heading's badges, a view's and Mushroom's chips. */
    private val badges = """
        "badges":[{"type":"entity","entity":"timer.oven","state_content":["remaining_time"]},{"type":"entity","entity":"light.hall","state_content":["last_changed"]}],
        "cards":[{"type":"heading","heading":"Kitchen","badges":[
            {"type":"entity","entity":"timer.oven","state_content":["remaining_time"]},
            {"type":"entity","entity":"light.hall","state_content":["last_changed"]},
            {"type":"entity","entity":"sensor.power"},
            {"type":"entity","entity":"light.hall","visibility":[{"condition":"time","after":"08:00","before":"09:00"}]}]},
            {"type":"custom:mushroom-chips-card","chips":[
                {"type":"entity","entity":"light.hall","content_info":"last-changed"},{"type":"entity","entity":"sensor.power"}]}]
    """

    private fun badgeStates(): EntityStore = EntityStore().also { store ->
        val now = Instant.ofEpochMilli(VitroClock.now())
        put(store, "timer.oven", "active", now, mapOf("duration" to "10:00:00", "remaining" to "10:00:00", "finishes_at" to now.plusSeconds(36_000).toString()))
        put(store, "light.hall", "on", now.minusSeconds(300))
        put(store, "sensor.power", "100", now, mapOf("unit_of_measurement" to "W"))
    }

    private val main get() = Shadows.shadowOf(Looper.getMainLooper())

    /** The main thread's messages in a minute, with the sensor changing each second: none are waiting, none come. */
    private fun messagesInAMinute(store: EntityStore): Int {
        var messages = 0
        repeat(60) { second ->
            put(store, "sensor.power", "${200 + second}", Instant.ofEpochMilli(VitroClock.now()), mapOf("unit_of_measurement" to "W"))
            if (!main.isIdle) messages++
            val next = main.nextScheduledTaskTime
            if (!next.isZero && next.toMillis() <= SystemClock.uptimeMillis() + 1_000L) messages++
            idle(1_000)
        }
        return messages
    }

    private fun badgesAtRest(views: String, hide: VitroView.() -> Unit, show: VitroView.() -> Unit, index: Int) {
        HaLocale.applyConfig(JSONObject("""{"time_zone":"UTC"}"""))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        VitroClock.freeze(Instant.parse("2027-01-04T07:00:00Z").toEpochMilli())
        val store = badgeStates()
        val owner = page(store, views)
        idle(5_000)
        owner.hide()
        idle(3_000)
        val tree = owner.viewCache.getValue(index)
        assertEquals("messages in a minute", 0, messagesInAMinute(store))
        VitroClock.freeze(Instant.parse("2027-01-04T08:30:00Z").toEpochMilli())
        owner.show()
        assertSame(tree, owner.viewCache[index])
        layout(owner)
        val first = texts(tree)
        assertTrue("$first", first.count { it.startsWith("259") } == 2 && first.count { it == "8:30:00" } == 2 && first.count { "2 hours ago" in it || "1 hour ago" in it } == 3)

        val fresh = page(store, views).also { it.idlePreparer.stop() }
        if (index != 0) fresh.navigateToView("room")
        layout(fresh)
        assertEquals(texts(fresh.viewCache.getValue(index)), first)
    }

    private val room get() = """{"path":"home","cards":[${link("room")}]},{"path":"room","subview":true,$badges}"""

    /** Six pages wait, as many as this panel prepares, each with the badges and chips, and with a clock, a graph's tile and rows. */
    @Test fun severalPreparedPagesRestTogether() {
        VitroClock.freeze(Instant.parse("2027-01-04T07:00:00Z").toEpochMilli())
        val more = """,{"type":"clock","show_seconds":true},{"type":"tile","entity":"sensor.power","features":[{"type":"trend-graph"}]},
            {"type":"entities","entities":[{"entity":"light.hall","secondary_info":"last-changed"},"timer.oven","sensor.power"]},
            {"type":"custom:mini-graph-card","entities":["sensor.power"]},{"type":"markdown","content":"High",
            "visibility":[{"condition":"numeric_state","entity":"sensor.power","above":230}]},{"type":"glance","entities":["light.hall","sensor.power"]}]"""
        val names = listOf("one", "two", "three", "four", "five", "six")
        val pages = names.joinToString { """{"path":"$it","subview":true,${badges.trimEnd().removeSuffix("]") + more}}""" }
        val store = badgeStates()
        val owner = page(store, """{"path":"home","cards":[${names.joinToString { link(it) }}]},$pages""")
        idle(10_000)
        assertEquals((1..6).toSet(), owner.viewCache.preparedViews)
        val before = owner.work()
        assertEquals("messages in a minute", 0, messagesInAMinute(store))
        assertEquals(before, owner.work())
    }

    @Test fun badgesOfAPreparedPageRest() =
        badgesAtRest(room, hide = { assertTrue(1 in viewCache.preparedViews) }, show = { navigateToView("room") }, index = 1)

    @Test fun badgesOfAVisitedPageRest() =
        badgesAtRest(room, hide = { navigateToView("room"); idle(3_000); navigateToView("home") }, show = { navigateToView("room") }, index = 1)

    @Test fun badgesUnderTheScreensaverRest() =
        badgesAtRest("""{"path":"home",$badges}""", hide = { cover.set(true) }, show = { cover.set(false) }, index = 0)

    // ---- Sizes, menus and dialogs ----

    @Test fun aPageTooLargeIsTriedAgainOnlyAtAnotherSize() {
        spare = 128 + 4 * 5
        val large = (1..80).joinToString { text("Card $it") }
        val owner = page(views = """{"path":"home","cards":[${link("a")}]},{"path":"a","subview":true,"cards":[$large]}""")
        idle(10_000)
        assertNull(owner.viewCache[1])
        assertEquals(listOf(1), built)
        repeat(3) {
            owner.idlePreparer.onUserActivity()
            idle(10_000)
        }
        assertEquals("the same size isn't tried again", listOf(1), built)
        fun width(px: Int) {
            owner.layoutParams.width = px
            owner.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, px, 600)
        }
        width(800)
        idle(20_000)
        assertEquals("once at the new one", listOf(1, 1), built)
        hours(1)
        assertEquals(listOf(1, 1), built)
        spare = 1_024
        width(1024)
        idle(10_000)
        assertTrue(1 in owner.viewCache.preparedViews)
    }

    private fun openForAnHour(open: VitroView.() -> () -> Unit) {
        val owner = page(views = rooms("a"))
        val close = owner.open()
        idle(3_000)
        val before = owner.idlePreparer.ticksRun
        hours(1)
        assertNull(owner.viewCache[1])
        assertTrue("${owner.idlePreparer.ticksRun - before} looks in an hour", owner.idlePreparer.ticksRun - before <= 13)
        close()
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertTrue("closed, it goes on at once", 1 in owner.viewCache.preparedViews)
    }

    @Test fun aMenuLeftOpenIsNotAskedAboutAllTheTime() = openForAnHour {
        header.menu.show(this, emptyList(), resolveViewTheme(dashboard!!.views[0]));
        { header.menu.close() }
    }

    @Test fun aDialogLeftOpenIsNotAskedAboutAllTheTime() = openForAnHour {
        val dialog = Dialog(activity)
        dialog.setContentView(View(activity))
        dialog.show()
        OpenDialogs.add(dialog.window!!);
        {
            dialog.dismiss()
            onWindowFocusChanged(true)
        }
    }
}
