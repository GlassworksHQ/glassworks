/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.device.HeaderOverflowTap
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * End-to-end verification of dashboard header, overflow menu, and sidebar ChromeRegion checks through
 * [DeviceParityReportTest.report] (#2211): matching chrome passes, while a shifted header, a recoloured header,
 * a missing sidebar, a closed requested overlay in one or both renderers, or a wrong docked sidebar state must
 * each fail the report. Isolated from the repo's live `device-known.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceChromeReportTest {
    @Test
    fun theOverflowTriggerGetsOneTouchInScreenPixelsEvenWhileOpening() {
        val events = mutableListOf<String>()
        val tap = HeaderOverflowTap(
            send = { event ->
                assertEquals(InputDevice.SOURCE_TOUCHSCREEN, event.source)
                assertEquals(1048f, event.x, 0f)
                assertEquals(62f, event.y, 0f)
                events += MotionEvent.actionToString(event.action)
            },
            sleep = { ms -> events += "sleep:$ms" },
        )
        val probe = JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5}""")
        tap.web(probe)
        assertTrue(events.isEmpty())
        probe.put("overflowTap", JSONObject("""{"x":692,"y":28}"""))
        repeat(2) { tap.web(probe) }
        assertEquals(
            listOf("ACTION_DOWN", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_UP"),
            events,
        )
    }

    @Test
    fun aStuckActivePressRecoversOnceWithTouchCancelAndNeverRetaps() {
        val events = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        var clock = 1_000L
        val tap = HeaderOverflowTap(
            send = { event ->
                assertEquals(InputDevice.SOURCE_TOUCHSCREEN, event.source)
                assertEquals(1048f, event.x, 0f)
                assertEquals(62f, event.y, 0f)
                events += MotionEvent.actionToString(event.action)
            },
            sleep = { ms -> events += "sleep:$ms" },
            now = { clock },
            onRecover = { reasons += it },
        )
        // Initial tap when the menu is closed.
        tap.web(JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":692,"y":28},"overflowReason":"menu closed"}"""))
        assertEquals(listOf("ACTION_DOWN", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_UP"), events)
        events.clear()

        // Menu is open, button stays :active: wait RECOVER_AFTER_MS before recovering.
        val stuckActive = JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowReason":"still :active"}""")
        tap.web(stuckActive)
        clock += HeaderOverflowTap.RECOVER_AFTER_MS - 1
        tap.web(stuckActive)
        assertTrue("does not recover before RECOVER_AFTER_MS", events.isEmpty())

        // Past RECOVER_AFTER_MS: sends one ACTION_DOWN + sleep + ACTION_CANCEL (never ACTION_UP).
        clock += 1
        tap.web(stuckActive)
        assertEquals(
            listOf("ACTION_DOWN", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_CANCEL"),
            events,
        )
        assertEquals(listOf("still :active"), reasons)

        // Subsequent stuck polls never trigger a second recovery.
        events.clear()
        clock += 10_000L
        tap.web(stuckActive)
        tap.web(JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowReason":"fill not clear (rgb(32, 32, 32))"}"""))
        assertTrue("recovery runs at most once", events.isEmpty())
    }

    /** #5681: the button came back pressed once the menu was open and the screen ready, while it was captured. */
    @Test
    fun aPressThatComesBackWhileCapturingIsEndedOnceAndNeverCaptured() {
        val events = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        val tap = HeaderOverflowTap(send = { events += MotionEvent.actionToString(it.action) }, sleep = {}, onRecover = { reasons += it })
        tap.web(JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":692,"y":28},"overflowReason":"menu closed"}"""))
        events.clear()
        val open = JSONObject("{}")
        val active = JSONObject("""{"overflowReason":"still :active"}""")
        val fading = JSONObject("""{"overflowReason":"fill not clear (rgb(32, 32, 32))"}""")
        assertFalse("an open menu with its button let go", tap.pressedAgain(open, open))
        assertFalse(tap.pressedAgain(null, null))
        assertTrue("a fade is no capture either", tap.pressedAgain(open, fading))
        assertTrue("and ends by itself", events.isEmpty())

        assertTrue("pressed after the screenshot", tap.pressedAgain(open, active))
        assertEquals(listOf("ACTION_DOWN", "ACTION_CANCEL"), events)
        assertFalse("let go: this one counts", tap.pressedAgain(open, open))

        assertTrue("a press that comes back again is still none", tap.pressedAgain(active, active))
        assertEquals("and gets no second cancel", 2, events.size)
        assertEquals(listOf("still :active"), reasons)
    }

    @Test
    fun nonPressReasonsResetStuckTimerAndTransientFadeDoesNotRecover() {
        val events = mutableListOf<String>()
        var clock = 500L
        val tap = HeaderOverflowTap(
            send = { event -> events += MotionEvent.actionToString(event.action) },
            sleep = {},
            now = { clock },
        )
        tap.web(JSONObject("""{"viewX":0,"viewY":0,"dpr":1.5,"overflowTap":{"x":400,"y":28},"overflowReason":"menu closed"}"""))
        events.clear()

        // A transient fade that clears (or switches to not selected) resets the timer and never recovers early.
        tap.web(JSONObject("""{"overflowReason":"fill not clear (rgba(32, 32, 32, 0.3))"}"""))
        clock += 1_000L
        tap.web(JSONObject("""{"overflowReason":"not selected"}"""))
        clock += 1_000L
        tap.web(JSONObject("""{"overflowReason":"fill not clear (rgb(32, 32, 32))"}"""))
        clock += HeaderOverflowTap.RECOVER_AFTER_MS - 1
        tap.web(JSONObject("""{"overflowReason":"fill not clear (rgb(32, 32, 32))"}"""))
        assertTrue("timer restarted after non-press reason", events.isEmpty())

        clock += 1
        tap.web(JSONObject("""{"overflowReason":"fill not clear (rgb(32, 32, 32))"}"""))
        assertEquals(listOf("ACTION_DOWN", "ACTION_CANCEL"), events)
    }

    @Test
    fun aClosedMenuRetapsAtMostTwiceAfterDelayAndNeverTapsWhenOpen() {
        val events = mutableListOf<String>()
        val retaps = mutableListOf<Int>()
        var clock = 1_000L
        val tap = HeaderOverflowTap(
            send = { event -> events += "${MotionEvent.actionToString(event.action)}@${event.x.toInt()},${event.y.toInt()}" },
            sleep = { ms -> events += "sleep:$ms" },
            now = { clock },
            onRetap = { retaps += it },
        )
        val closed = JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":692,"y":28},"overflowReason":"menu closed"}""")
        tap.web(closed)
        assertEquals(listOf("ACTION_DOWN@1048,62", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_UP@1048,62"), events)
        assertTrue("initial tap does not log as retap", retaps.isEmpty())
        events.clear()

        // Still closed before the retap delay: no second tap yet.
        clock += HeaderOverflowTap.RETAP_AFTER_MS - 1
        tap.web(closed)
        assertTrue("must wait before retapping", events.isEmpty())

        // Past the delay with an updated trigger position: retap #1.
        clock += 1L
        val moved = JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":680,"y":30},"overflowReason":"menu closed"}""")
        tap.web(moved)
        assertEquals(listOf("ACTION_DOWN@1030,65", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_UP@1030,65"), events)
        assertEquals(listOf(1), retaps)
        events.clear()

        // Past the delay again: retap #2.
        clock += HeaderOverflowTap.RETAP_AFTER_MS
        tap.web(moved)
        assertEquals(listOf("ACTION_DOWN@1030,65", "sleep:${HeaderOverflowTap.HOLD_MS}", "ACTION_UP@1030,65"), events)
        assertEquals(listOf(1, 2), retaps)
        events.clear()

        // At most 2 retaps: no third retap even long after.
        clock += 30_000L
        tap.web(moved)
        assertTrue("bounded to at most 2 retaps", events.isEmpty())
        assertEquals(listOf(1, 2), retaps)
    }

    @Test
    fun anOpenMenuIsNeverRetappedAndReclosingWaitsBeforeRetap() {
        val events = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        val retaps = mutableListOf<Int>()
        var clock = 1_000L
        val tap = HeaderOverflowTap(
            send = { event -> events += MotionEvent.actionToString(event.action) },
            sleep = {},
            now = { clock },
            onRecover = { reasons += it },
            onRetap = { retaps += it },
        )
        val closed = JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":692,"y":28},"overflowReason":"menu closed"}""")
        tap.web(closed)
        events.clear()

        // Menu opens: even long past retap delay, never tap while open.
        clock += 10_000L
        tap.web(JSONObject("{}"))
        tap.web(JSONObject("""{"overflowReason":"menu hidden"}"""))
        tap.web(JSONObject("""{"overflowReason":"not selected"}"""))
        tap.web(JSONObject("""{"viewX":10,"viewY":20,"dpr":1.5,"overflowTap":{"x":692,"y":28},"overflowReason":"not selected"}"""))
        assertTrue("open menu must never be tapped", events.isEmpty())
        assertTrue("open menu must not log retap", retaps.isEmpty())

        // Menu closes again: wait full retap delay from when it closed before retapping.
        tap.web(closed)
        assertTrue("must not retap immediately after closing again", events.isEmpty())
        clock += HeaderOverflowTap.RETAP_AFTER_MS - 1
        tap.web(closed)
        assertTrue("must still wait full delay after closing again", events.isEmpty())
        clock += 1L
        tap.web(closed)
        assertEquals(listOf("ACTION_DOWN", "ACTION_UP"), events)
        assertEquals(listOf(1), retaps)
        events.clear()

        // Menu opens after retap and gets stuck :active: existing cancel recovery still runs.
        val active = JSONObject("""{"overflowReason":"still :active"}""")
        tap.web(active)
        clock += HeaderOverflowTap.RECOVER_AFTER_MS
        tap.web(active)
        assertEquals(listOf("ACTION_DOWN", "ACTION_CANCEL"), events)
        assertEquals(listOf("still :active"), reasons)
    }

    @get:Rule
    val tmp = TemporaryFolder()

    private fun paintRect(px: IntArray, w: Int, h: Int, x: Int, y: Int, rw: Int, rh: Int, color: Int) {
        for (yy in y.coerceAtLeast(0) until (y + rh).coerceAtMost(h)) {
            for (xx in x.coerceAtLeast(0) until (x + rw).coerceAtMost(w)) {
                px[yy * w + xx] = color
            }
        }
    }

    private fun savePng(file: File, w: Int, h: Int, px: IntArray) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, w, 0, 0, w, h)
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    private fun runReport(
        caseId: String = "chrome-sidebar-docked-dark",
        viewport: String = "compact",
        chromeObj: JSONObject? = JSONObject().put("sidebar", "docked"),
        headerShiftPx: Int = 0,
        headerRecolor: Boolean = false,
        dropVitroSidebar: Boolean = false,
        dropWebSidebar: Boolean = false,
        sidebarCssW: Int = 256,
        emitWebOverflow: Boolean = false,
        emitVitroOverflow: Boolean = false,
        knownEntries: Map<String, JSONObject> = emptyMap(),
        updateKnown: Boolean = false,
    ): File {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply {
            val root = JSONObject().put("_comment", "synthetic test known list")
            knownEntries.forEach { (k, v) -> root.put(k, v) }
            writeText(root.toString(1))
        }
        val bDir = File(dir, "b000").apply { mkdirs() }
        val d = 1.5
        val cssW = if (viewport == "narrow") 360 else 960
        val cssH = if (viewport == "narrow") 640 else 480
        val w = (cssW * d).toInt()
        val h = (cssH * d).toInt()
        val sbPx = (sidebarCssW * d).toInt()
        val bg = 0xff111111.toInt()
        val headerColor = 0xff101e24.toInt()
        val wrongHeaderColor = 0xff6e1e1e.toInt()
        val sidebarColor = 0xff1c1c1c.toInt()
        val menuColor = 0xff222222.toInt()
        val hasSidebar = !dropWebSidebar && (viewport != "narrow" && chromeObj?.optString("sidebar") in listOf("docked", "auto") || chromeObj?.optString("action") == "drawer")
        val headerX = if (viewport != "narrow" && hasSidebar) sbPx else 0
        val headerCssX = if (viewport != "narrow" && hasSidebar) sidebarCssW.toDouble() else 0.0

        val webPx = IntArray(w * h) { bg }
        if (hasSidebar) paintRect(webPx, w, h, 0, 0, sbPx, h, sidebarColor)
        paintRect(webPx, w, h, headerX, 0, w - headerX, 84, headerColor)
        if (emitWebOverflow) paintRect(webPx, w, h, w - 240, 84, 220, 180, menuColor)

        val vitPx = IntArray(w * h) { bg }
        if (!dropVitroSidebar && hasSidebar) paintRect(vitPx, w, h, 0, 0, sbPx, h, sidebarColor)
        paintRect(vitPx, w, h, headerX, headerShiftPx, w - headerX, 84, if (headerRecolor) wrongHeaderColor else headerColor)
        if (emitVitroOverflow) paintRect(vitPx, w, h, w - 240, 84, 220, 180, menuColor)

        savePng(File(bDir, "web.png"), w, h, webPx)
        savePng(File(bDir, "vitro.png"), w, h, vitPx)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put(caseId))
            .put("viewport", viewport)
            .put("canvas", JSONObject().put("width", cssW).put("height", cssH).put("density", d))
            .put("sections", JSONArray())
        if (chromeObj != null) batch.put("chrome", chromeObj)
        File(bDir, "batch.json").writeText(batch.toString())

        fun reg(name: String, x: Double, y: Double, rw: Double, rh: Double, color: Boolean) = JSONObject()
            .put("name", name)
            .put("box", JSONObject().put("x", x).put("y", y).put("w", rw).put("h", rh))
            .put("color", color)

        val webRegions = JSONArray()
            .put(reg("header", headerCssX, 0.0, cssW - headerCssX, 56.0, true))
        if (hasSidebar) webRegions.put(reg("sidebar", 0.0, 0.0, sidebarCssW.toDouble(), cssH.toDouble(), true))
        if (emitWebOverflow) webRegions.put(reg("overflow-menu", cssW - 160.0, 56.0, 146.7, 120.0, true))

        val vitRegions = JSONArray()
            .put(reg("header", headerX.toDouble(), headerShiftPx.toDouble(), (w - headerX).toDouble(), 84.0, true))
        if (!dropVitroSidebar && hasSidebar) vitRegions.put(reg("sidebar", 0.0, 0.0, sbPx.toDouble(), h.toDouble(), true))
        if (emitVitroOverflow) vitRegions.put(reg("overflow-menu", (w - 240).toDouble(), 84.0, 220.0, 180.0, true))

        val webJson = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", cssW).put("innerHeight", cssH)
                .put("slots", JSONArray().put(JSONObject().put("x", 0.0).put("y", 0.0).put("w", cssW.toDouble()).put("h", cssH.toDouble()).put("type", "chrome").put("section", -1)))
                .put("texts", JSONArray())
                .put("regions", webRegions))
        val vitJson = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("native", true)
                .put("slots", JSONArray().put(JSONObject().put("x", 0).put("y", 0).put("w", w).put("h", h).put("type", "VitroChrome").put("section", -1)))
                .put("texts", JSONArray())
                .put("regions", vitRegions))
        File(bDir, "web.json").writeText(webJson.toString())
        File(bDir, "vitro.json").writeText(vitJson.toString())
        File(dir, "run-0.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

        val props = listOf("vitro.device.dir", "vitro.device.report", "vitro.device.known", "vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected")
        val saved = props.associateWith { System.getProperty(it) }
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            System.setProperty("vitro.device.known", knownFile.absolutePath)
            System.setProperty("vitro.device.updateKnown", updateKnown.toString())
            System.clearProperty("vitro.device.pruneKnown")
            System.clearProperty("vitro.device.affected")
            DeviceParityReportTest().report()
            val reportJson = JSONObject(File(outDir, "report.json").readText())
            val cards = reportJson.getJSONArray("cards")
            assertTrue("expected chrome card in report.json, got ${cards.length()}", cards.length() == 1)
            val card = cards.getJSONObject(0)
            val key = "${card.getString("width")}/${card.getString("case")}"
            assertEquals("$viewport/$caseId", key)
            assertEquals("match", card.getString("verdict"))
            return knownFile
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    @Test
    fun matchingChromeScreenPassesReport() {
        runReport()
    }

    @Test
    fun shiftedHeaderRegionFailsReport() {
        try {
            runReport(headerShiftPx = 6)
            fail("shifted header region (+4 CSS px) must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome pos / header failure, got: $msg", msg.contains("chrome pos") && msg.contains("header"))
        }
    }

    @Test
    fun recoloredHeaderRegionFailsReport() {
        try {
            runReport(headerRecolor = true)
            fail("recoloured header region must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome color / header failure, got: $msg", msg.contains("chrome color") && msg.contains("header"))
        }
    }

    @Test
    fun missingSidebarRegionFailsReport() {
        try {
            runReport(dropVitroSidebar = true)
            fail("missing sidebar region must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected missing sidebar failure, got: $msg", msg.contains("sidebar missing in Vitro"))
        }
    }

    @Test
    fun aRequestedWelcomeMustBeOnBothPagesWithItsButton() {
        val batch = JSONObject("""{"chrome":{"welcome":true}}""")
        fun dump(vararg names: String) = JSONObject().put("regions", JSONArray().apply {
            for (name in names) put(JSONObject().put("name", name).put("box", JSONObject("""{"w":96,"h":32}""")))
        })
        val plain = dump("header")
        val bar = dump("header", "welcome")
        val full = dump("header", "welcome", "welcome-button")
        fun problem(web: JSONObject, vitro: JSONObject) = DeviceParityReportTest.chromeSurfaceError(batch, web, vitro, 1f)
        assertTrue(problem(plain, plain).orEmpty().contains("welcome missing in web and Vitro"))
        assertTrue(problem(full, bar).orEmpty().contains("welcome-button missing in Vitro"))
        assertEquals(null, problem(full, full))
    }

    @Test
    fun closedOverflowMenuInBothRenderersFailsReport() {
        try {
            runReport(
                caseId = "chrome-header-overflow-dark",
                viewport = "narrow",
                chromeObj = JSONObject().put("sidebar", "always_hidden").put("action", "overflow"),
                emitWebOverflow = false,
                emitVitroOverflow = false,
            )
            fail("two identical closed dashboards must fail an overflow chrome case")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue(
                "expected couldn't be compared naming overflow-menu missing in web and Vitro, got: $msg",
                msg.contains("couldn't be compared") && msg.contains("overflow-menu missing in web and Vitro"),
            )
        }
    }

    @Test
    fun closedDrawerInVitroFailsEvenWhenKnownListsCard() {
        try {
            runReport(
                caseId = "chrome-sidebar-drawer-dark",
                viewport = "narrow",
                chromeObj = JSONObject().put("sidebar", "always_hidden").put("action", "drawer"),
                dropVitroSidebar = true,
                knownEntries = mapOf("narrow/chrome-sidebar-drawer-dark" to JSONObject().put("ink", "#2211")),
            )
            fail("unopened narrow drawer in Vitro must fail as couldn't be compared even when known entry exists")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue(
                "expected couldn't be compared naming sidebar missing in Vitro, got: $msg",
                msg.contains("couldn't be compared") && msg.contains("sidebar missing in Vitro"),
            )
        }
    }

    @Test
    fun wrongDockedSidebarStateInBothRenderersFailsReport() {
        try {
            runReport(
                caseId = "chrome-sidebar-docked-dark",
                viewport = "compact",
                chromeObj = JSONObject().put("sidebar", "docked"),
                sidebarCssW = 56,
            )
            fail("collapsed 56 px sidebar on a docked expanded case must fail even if both renderers match")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue(
                "expected couldn't be compared naming sidebar not docked expanded, got: $msg",
                msg.contains("couldn't be compared") && msg.contains("sidebar not docked expanded"),
            )
        }
    }

    @Test
    fun delayedCardKeepsVitroChromePendingUntilCardLaysOut() {
        Robolectric.buildActivity(android.app.Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val vv = VitroView(activity, dev.glassworks.engine.vitro.data.EntityStore(), android.graphics.Color.BLACK).apply {
                hideHeader = false
            }
            activity.setContentView(vv)
            vv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            )
            vv.layout(0, 0, 1080, 720)
            vv.header.visibility = View.VISIBLE
            vv.header.layout(0, 0, 1080, 84)

            val beforeCard = VitroDump.dump(vv, density = 1.5f, chrome = true, wantOverflow = false, wantSidebar = false)
            assertTrue("chromePending must be > 0 before dashboard cards lay out", beforeCard.getInt("chromePending") > 0)

            // Attach a laid-out section grid with one visible card view under VitroView.
            val outer = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false)
            val section = FrameLayout(activity)
            val inner = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false)
            val card = FrameLayout(activity)
            inner.addView(card)
            section.addView(inner)
            outer.addView(section)
            vv.addView(outer)
            outer.layout(0, 84, 1080, 720)
            section.layout(0, 0, 1080, 636)
            inner.layout(0, 0, 1080, 636)
            card.layout(0, 0, 320, 120)

            val afterCard = VitroDump.dump(vv, density = 1.5f, chrome = true, wantOverflow = false, wantSidebar = false)
            assertEquals("chromePending must clear once header and underlying card are laid out", 0, afterCard.getInt("chromePending"))
        }
    }

    @Test
    fun isolatedKnownDoesNotTouchRepoBaselineUnderUpdateKnown() {
        val repoKnown = File(dev.glassworks.testing.RepoFiles.root, "engines/engine-vitro/src/test/parity/device-known.json")
        val before = repoKnown.readText()
        val key = "compact/chrome-sidebar-docked-dark"
        val updated = runReport(
            knownEntries = mapOf(key to JSONObject().put("ink", "#2211")),
            updateKnown = true,
        )
        assertFalse("the matching screen should lose its temporary exception", JSONObject(updated.readText()).has(key))
        assertEquals("synthetic report must never rewrite repo device-known.json", before, repoKnown.readText())
    }
}
