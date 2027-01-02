/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.WindowManager
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.CalendarEventDialog
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testSession
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.os.Looper
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Rule
import dev.glassworks.engine.vitro.GraphWorkDrainRule

/**
 * Unit and synthetic report tests for action dialogs on the device runner (#2212):
 * verifies [VitroDump.dump] emits [HaConfirmDialog] and [HaCodeDialog] (numeric & text) as the single dialog slot with
 * chrome regions, and [DeviceParityReportTest] catches shifted, recolored, or unopened dialogs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceActionDialogReportTest {
    @get:Rule val graphWork = GraphWorkDrainRule()

    @After
    fun cleanup() {
        HaConfirmDialog.forget()
        HaCodeDialog.lastShown?.let { runCatching { if (it.isShowing) it.dismiss() } }
        HaCodeDialog.lastShown = null
        HaCodeDialog.lastView = null
    }

    private fun testCardContext(activity: Activity): Pair<VitroView, VitroCardContext> {
        val store = EntityStore()
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        activity.setContentView(vv)
        val ctx = VitroCardContext(
            context = activity,
            haBase = "http://192.0.2.1:8123",
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "test-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        return vv to ctx
    }

    private fun layoutDialog(root: View, w: Int = 900, h: Int = 600) {
        // Run Dialog.show()'s posted attach traversal so View.getLocationOnScreen() reflects child offsets.
        shadowOf(Looper.getMainLooper()).idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, w, h)
        // Draw once so View.setBackgroundBounds() runs and clipToOutline has non-empty bounds, as on a real screen.
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bmp))
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun vitroDumpEmitsConfirmDialogSlotRegionsAndTexts() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, ctx) = testCardContext(activity)
        HaConfirmDialog.ask(
            ctx,
            ActionConfig(action = "toggle"),
            ActionConfirmation(text = "Turn the hall lamp off?"),
        ) {}
        val view = HaConfirmDialog.lastView!!
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        view.panel.animate().cancel()
        view.panel.alpha = 1f
        view.panel.scaleX = 1f
        view.panel.scaleY = 1f
        layoutDialog(view)

        val dump = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "confirm")
        val slots = dump.getJSONArray("slots")
        assertEquals(1, slots.length())
        assertEquals("HaConfirmDialog", slots.getJSONObject(0).getString("type"))
        assertEquals("dialog", slots.getJSONObject(0).getString("mode"))
        val regions = dump.getJSONArray("regions")
        val regNames = (0 until regions.length()).map { regions.getJSONObject(it).getString("name") }.toSet()
        assertTrue("expected header region: $regNames", "header" in regNames)
        assertTrue("expected footer region: $regNames", "footer" in regNames)
        val texts = dump.getJSONArray("texts")
        val visible = (0 until texts.length()).map { texts.getJSONObject(it).getString("visible") }
        assertTrue("expected confirmation title in dump: $visible", visible.any { it.contains("Are you sure?") })
        assertTrue("expected confirmation body text in dump: $visible", visible.any { it.contains("Turn the hall lamp off?") })
        assertTrue("expected OK button in dump: $visible", visible.any { it == "OK" })
        assertTrue("expected Cancel button in dump: $visible", visible.any { it == "Cancel" })
    }

    @Test
    fun vitroDumpEmitsCodeTextDialogSlotRegionsAndTexts() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, ctx) = testCardContext(activity)
        HaCodeDialog.ask(ctx, codeFormat = "text", title = "Unlock", submitText = "Unlock") {}
        val view = HaCodeDialog.lastView!!
        layoutDialog(view, w = 480, h = 800)

        val dump = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "code-text")
        val slots = dump.getJSONArray("slots")
        assertEquals(1, slots.length())
        assertEquals("HaCodeDialog", slots.getJSONObject(0).getString("type"))
        val regions = dump.getJSONArray("regions")
        val regNames = (0 until regions.length()).map { regions.getJSONObject(it).getString("name") }.toSet()
        assertTrue("expected header region: $regNames", "header" in regNames)
        assertTrue("expected footer region for text code dialog: $regNames", "footer" in regNames)
        if (!view.wide) {
            assertTrue("expected bottom-sheet handle region: $regNames", "handle" in regNames)
        }
        val texts = dump.getJSONArray("texts")
        val visible = (0 until texts.length()).map { texts.getJSONObject(it).getString("visible") }
        assertTrue("expected Unlock title/button in dump: $visible", visible.any { it == "Unlock" })
        assertTrue("expected Cancel button in dump: $visible", visible.any { it == "Cancel" })
    }

    @Test
    fun vitroDumpEmitsTheSpeakersDialog() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, ctx) = testCardContext(activity)
        ctx.store.putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "supported_features" to 524288)))
        GroupSpeakersDialog.show(ctx, "media_player.den")
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        layoutDialog(GroupSpeakersDialog.lastView!!)
        val dump = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "speakers")
        val slot = dump.getJSONArray("slots").getJSONObject(0)
        assertEquals("GroupSpeakersDialog" to "dialog", slot.getString("type") to slot.getString("mode"))
        val names = dump.getJSONArray("regions").let { r -> (0 until r.length()).map { r.getJSONObject(it).getString("name") }.toSet() }
        assertEquals(setOf("header", "footer"), names)
        val said = dump.getJSONArray("texts").let { t -> (0 until t.length()).map { t.getJSONObject(it).getString("visible") } }
        assertTrue(said.toString(), said.containsAll(listOf("Media players", "Select all", "Den", "Cancel", "Apply")))
        assertSame(GroupSpeakersDialog.lastShown!!.window!!.decorView, VitroDump.captureWindowView(vv, "speakers"))
        GroupSpeakersDialog.lastShown!!.dismiss()
        assertSame("closed: the page's window", vv, VitroDump.captureWindowView(vv, "speakers"))
    }

    @Test
    fun vitroDumpEmitsACalendarEventsDetails() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, _) = testCardContext(activity)
        val ctx = testContext(activity)
        val event = dev.glassworks.engine.vitro.cards.CalendarCardView.parseEvents(JSONArray("""[{"summary":"Museum trip","start":"2026-11-12","end":"2026-11-13"}]"""), "calendar.a").single()
        val details = CalendarEventDialog(ctx, event, 0xff00aa00.toInt())
        details.show()
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        layoutDialog(details.shown!!, w = 480, h = 800)
        fun dump() = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "calendar-event")
        val slot = dump().getJSONArray("slots").getJSONObject(0)
        assertEquals("CalendarEventDialog", slot.getString("type"))
        assertEquals("dialog", slot.getString("mode"))
        val said = dump().getJSONArray("texts").let { t -> (0 until t.length()).map { t.getJSONObject(it).getString("visible") } }
        assertTrue(said.toString(), said.containsAll(listOf("Museum trip", "November 12, 2026")))
        val footer = dump().getJSONArray("regions").let { r -> (0 until r.length()).map { r.getJSONObject(it) } }.single { it.getString("name") == "footer" }.getJSONObject("box")
        assertEquals("the empty footer's room", 28.0, footer.getDouble("h"), 0.0)
        assertSame(details.window!!.decorView, VitroDump.captureWindowView(vv, "calendar-event"))
        details.close()
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        assertSame("closed: the page's window", vv, VitroDump.captureWindowView(vv, "calendar-event"))
        assertEquals(0, dump().getJSONArray("slots").length())
    }

    /** The run waits (`dialogPending`) until the detail has all it reads, so no picture has the spinner or a missing state. */
    @Test
    fun vitroDumpEmitsTheLogbookDetailOnceItHasReadEverything() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val asked = HashMap<String, (Boolean, Any?, JSONObject?) -> Unit>()
        val (vv, _) = testCardContext(activity)
        val ctx = testContext(activity, session = testSession(callWs = { msg, done -> asked[msg.getString("type")] = done }))
        val detail = LogbookDetailDialog(ctx, LogbookEntry("light.a", "Lamp", null, "on", 1_794_499_680.0), HaLogbook.Users.NONE)
        detail.show()
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        layoutDialog(detail.view!!, w = 480, h = 800)
        fun dump() = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "logbook-detail")
        assertEquals(1, dump().getInt("dialogPending"))
        asked.values.toList().forEach { it(true, JSONArray(), null) }
        shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
        layoutDialog(detail.view!!, w = 480, h = 800)
        val dump = dump()
        assertEquals(0, dump.getInt("dialogPending"))
        val slot = dump.getJSONArray("slots").getJSONObject(0)
        assertEquals("LogbookDetailDialog", slot.getString("type"))
        assertEquals("bottom-sheet", slot.getString("mode"))
        val names = dump.getJSONArray("regions").let { r -> (0 until r.length()).map { r.getJSONObject(it).getString("name") }.toSet() }
        assertEquals(setOf("handle", "header"), names)
        val said = dump.getJSONArray("texts").let { t -> (0 until t.length()).map { t.getJSONObject(it).getString("visible") } }
        assertTrue(said.toString(), said.containsAll(listOf("Activity details", "Lamp", "What happened")))
        assertSame(detail.window!!.decorView, VitroDump.captureWindowView(vv, "logbook-detail"))
        detail.close()
        assertSame("closed: the page's window", vv, VitroDump.captureWindowView(vv, "logbook-detail"))
        assertEquals(0, dump().getJSONArray("slots").length())
    }

    /**
     * #2806: on CI the text code dialog's keyboard opened after the runner had hidden it, because the window asks for it
     * (`SOFT_INPUT_STATE_VISIBLE`) when it gains focus, and that can come after the dialog is laid out. The keyboard
     * lifted the centered dialog by half its height in Vitro's capture. Holding it down has to take that request off
     * the window, not only hide a keyboard that's already open.
     */
    @Test
    @Config(qualifiers = "w720dp-h1200dp")
    fun holdingTheCodeTextKeyboardDownTakesTheWindowsRequestOff() {
        assertFalse("no code dialog is open", VitroDump.holdCodeDialogKeyboardDown())
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (_, ctx) = testCardContext(activity)
        HaCodeDialog.ask(ctx, codeFormat = "text", title = "Unlock", submitText = "Unlock") {}
        shadowOf(Looper.getMainLooper()).idle()
        val view = HaCodeDialog.lastView!!
        val window = HaCodeDialog.lastShown!!.window!!
        fun state() = window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE
        fun adjust() = window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        assertTrue("the text field autofocuses at this size", view.autofocus)
        assertEquals("as shown, the window opens the keyboard when it gains focus",
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE, state())

        assertTrue(VitroDump.holdCodeDialogKeyboardDown())

        assertEquals("a window focus after the hold must not open the keyboard",
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN, state())
        assertEquals("the dialog still resizes for a keyboard", WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, adjust())
        assertFalse(view.codeInput.showSoftInputOnFocus)
        assertFalse(view.codeInput.isCursorVisible)
    }

    /**
     * #2806, again after #2811: a code dialog's window stopped drawing, and the capture's last resort laid out the
     * page's window instead, drew a frame there and took that as the screen's fresh frame. The screenshot then held
     * the dialog window's stale frame, drawn while a keyboard was up, 284 px above where the dump put the dialog. The
     * last resort has to ask the window the capture's frames are awaited on: the open dialog's own.
     */
    @Test
    @Config(qualifiers = "w720dp-h1200dp")
    fun aForcedCaptureLayoutAsksTheOpenDialogsOwnWindow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, ctx) = testCardContext(activity)
        HaCodeDialog.ask(ctx, codeFormat = "text", title = "Unlock", submitText = "Unlock") {}
        shadowOf(Looper.getMainLooper()).idle()
        val dialogWindow = HaCodeDialog.lastShown!!.window!!.decorView
        assertSame("frames are awaited on the dialog's window", dialogWindow, VitroDump.captureWindowView(vv, "code-text"))
        assertSame("no dialog: the page's window", vv, VitroDump.captureWindowView(vv, null))
        assertSame("a dialog of another kind isn't showing: the page's window", vv, VitroDump.captureWindowView(vv, "confirm"))
        fun settle() {
            layoutDialog(vv.rootView, w = 720, h = 1200)
            layoutDialog(dialogWindow, w = 720, h = 1200)
            assertFalse(vv.rootView.isLayoutRequested)
            assertFalse(dialogWindow.isLayoutRequested)
        }
        settle()

        VitroDump.forceCaptureLayout(vv, "code-text")

        assertTrue("the dialog's window lays out again", dialogWindow.isLayoutRequested)
        assertFalse("the page's window is left alone", vv.rootView.isLayoutRequested)

        settle()
        VitroDump.forceCaptureLayout(vv, null)
        assertTrue("with no dialog, the page's window lays out again", vv.rootView.isLayoutRequested)
    }

    /** The runner's last resort (androidTest, DeviceParityRun) forces and then waits on that same window (#2806). */
    @Test
    fun theRunnersLastResortForcesAndAwaitsTheCaptureWindow() {
        val run = File("src/androidTest/java/dev/glassworks/engine/vitro/device/DeviceParityRun.kt").readText()
        assertTrue("fresh() waits on the capture window", run.contains("fun fresh(): Boolean = webSurface() || awaitFrame(captureView())"))
        val lastResort = run.substringAfter("val unframed = engine == \"vitro\" && !framed").substringBefore("val s = screenshot()")
        assertTrue(lastResort, lastResort.contains("VitroDump.forceCaptureLayout(page.view, if (dialogOpen) actionDialog else null)"))
        assertTrue(lastResort, lastResort.contains("awaitFrame(captureView(), UNFRAMED_WAIT_MS)"))
        assertFalse(lastResort, lastResort.contains("page.view.rootView"))
        assertFalse(lastResort, lastResort.contains("awaitFrame(page.view"))
    }

    @Test
    fun vitroDumpEmitsCodeNumberDialogSlotRegionsAndKeypadTexts() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val (vv, ctx) = testCardContext(activity)
        HaCodeDialog.ask(ctx, codeFormat = "number", title = "Arm home", submitText = "Arm home") {}
        val view = HaCodeDialog.lastView!!
        layoutDialog(view, w = 480, h = 800)

        val dump = VitroDump.dump(vv, density = 1f, dialog = true, dialogKind = "code-number")
        val slots = dump.getJSONArray("slots")
        assertEquals(1, slots.length())
        assertEquals("HaCodeDialog", slots.getJSONObject(0).getString("type"))
        val regions = dump.getJSONArray("regions")
        val regNames = (0 until regions.length()).map { regions.getJSONObject(it).getString("name") }.toSet()
        assertTrue("expected header region: $regNames", "header" in regNames)
        assertTrue("numeric code dialog has no footer: $regNames", "footer" !in regNames)
        val texts = dump.getJSONArray("texts")
        val visible = (0 until texts.length()).map { texts.getJSONObject(it).getString("visible") }
        assertTrue("expected dialog title in dump: $visible", visible.any { it == "Arm home" })
        assertTrue("expected keypad digits in dump: $visible", setOf("1", "5", "0").all { it in visible })
    }

    private fun runSyntheticDialogReport(
        webRect: IntArray?,
        vitroRect: IntArray?,
        vitroHeaderColor: Int = 0xff222222.toInt(),
        knownJson: String = "{}",
    ): JSONObject {
        val tmp = Files.createTempDirectory("vitro-action-dialog-report").toFile()
        val out = File(tmp, "report").apply { mkdirs() }
        val bDir = File(tmp, "b000").apply { mkdirs() }
        val w = 360; val h = 240; val d = 1f
        val bg = 0xff111111.toInt()
        val okColor = 0xff222222.toInt()

        fun draw(path: File, rect: IntArray?, color: Int) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(bg)
            if (rect != null) {
                val p = Paint().apply { this.color = color; style = Paint.Style.FILL }
                c.drawRect(rect[0].toFloat(), rect[1].toFloat(), (rect[0] + rect[2]).toFloat(), (rect[1] + rect[3]).toFloat(), p)
            }
            path.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        draw(File(bDir, "web.png"), webRect, okColor)
        draw(File(bDir, "vitro.png"), vitroRect, vitroHeaderColor)

        fun boxJson(r: IntArray) = JSONObject().put("x", r[0]).put("y", r[1]).put("w", r[2]).put("h", r[3])
        fun slotJson(r: IntArray, type: String) = boxJson(r).put("type", type).put("mode", "dialog").put("section", -1).put("island", false).put("islandIds", JSONArray())
        fun regJson(name: String, r: IntArray) = JSONObject().put("name", name).put("box", boxJson(r)).put("color", false)

        val webSlots = JSONArray().apply { if (webRect != null) put(slotJson(webRect, "dialog-box")) }
        val vitroSlots = JSONArray().apply { if (vitroRect != null) put(slotJson(vitroRect, "HaConfirmDialog")) }
        val webRegs = JSONArray().apply { if (webRect != null) put(regJson("header", intArrayOf(webRect[0], webRect[1], webRect[2], 32))) }
        val vitroRegs = JSONArray().apply { if (vitroRect != null) put(regJson("header", intArrayOf(vitroRect[0], vitroRect[1], vitroRect[2], 32))) }

        File(bDir, "batch.json").writeText(JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put("dialog-confirm-dark"))
            .put("dialog", "confirm").toString())
        File(bDir, "web.json").writeText(JSONObject()
            .put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("dpr", d).put("slots", webSlots).put("texts", JSONArray()).put("regions", webRegs)).toString())
        File(bDir, "vitro.json").writeText(JSONObject()
            .put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("slots", vitroSlots).put("texts", JSONArray()).put("described", JSONArray()).put("regions", vitroRegs)).toString())
        File(tmp, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 200)).toString())
        val knownFile = File(tmp, "device-known.json").apply { writeText(knownJson) }

        val prevDir = System.getProperty("vitro.device.dir")
        val prevOut = System.getProperty("vitro.device.report")
        val prevKnown = System.getProperty("vitro.device.known")
        try {
            System.setProperty("vitro.device.dir", tmp.path)
            System.setProperty("vitro.device.report", out.path)
            System.setProperty("vitro.device.known", knownFile.path)
            try {
                DeviceParityReportTest().report()
            } catch (_: AssertionError) {
                // Report writes report.json before asserting zero regressions.
            }
            return JSONObject(File(out, "report.json").readText())
        } finally {
            if (prevDir == null) System.clearProperty("vitro.device.dir") else System.setProperty("vitro.device.dir", prevDir)
            if (prevOut == null) System.clearProperty("vitro.device.report") else System.setProperty("vitro.device.report", prevOut)
            if (prevKnown == null) System.clearProperty("vitro.device.known") else System.setProperty("vitro.device.known", prevKnown)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun reportPassesMatchingDialogAndFailsShiftedOrUnopenedDialog() {
        val okRect = intArrayOf(60, 40, 240, 140)
        val match = runSyntheticDialogReport(okRect, okRect).getJSONArray("results").getJSONObject(0)
        assertEquals("match", match.getString("status"))

        // Mutant 1: shifted whole dialog (+12 px right) must fail dialog origin check.
        val shifted = runSyntheticDialogReport(okRect, intArrayOf(72, 40, 240, 140)).getJSONArray("results").getJSONObject(0)
        assertEquals("regression", shifted.getString("status"))

        // Mutant 2: neither side opens the dialog must fail as an error, never pass silently.
        val neither = runSyntheticDialogReport(null, null).getJSONArray("results").getJSONObject(0)
        assertEquals("error", neither.getString("status"))
        assertTrue("expected unopened dialog error: $neither", neither.getJSONArray("reasons").toString().contains("neither side opened the dialog"))

        // Mutant 3: only web opens the dialog must fail as a capture error (never excused by a seeded known entry).
        val seededKnown = """{"dialog/dialog-confirm-dark": {"chrome-pos": "#2330", "ink": "#2330", "region": "#2330", "shape": "#2330", "size": "#2330"}}"""
        val missingVitro = runSyntheticDialogReport(okRect, null).getJSONArray("results").getJSONObject(0)
        assertEquals("error", missingVitro.getString("status"))
        assertTrue("expected missing Vitro dialog error: $missingVitro", missingVitro.getJSONArray("reasons").toString().contains("Vitro's dialog didn't open"))
        val missingVitroWithKnown = runSyntheticDialogReport(okRect, null, knownJson = seededKnown).getJSONArray("results").getJSONObject(0)
        assertEquals("error", missingVitroWithKnown.getString("status"))
        val missingWebWithKnown = runSyntheticDialogReport(null, okRect, knownJson = seededKnown).getJSONArray("results").getJSONObject(0)
        assertEquals("error", missingWebWithKnown.getString("status"))

        // When both dialogs open, normal known-difference handling still applies.
        val bothOpenWithKnown = runSyntheticDialogReport(okRect, intArrayOf(60, 40, 240, 124), knownJson = seededKnown).getJSONArray("results").getJSONObject(0)
        assertEquals("open", bothOpenWithKnown.getString("status"))

        // Mutant 4: recolored dialog surface must fail the report.
        val recolored = runSyntheticDialogReport(okRect, okRect, vitroHeaderColor = 0xffcc2222.toInt()).getJSONArray("results").getJSONObject(0)
        assertEquals("regression", recolored.getString("status"))
    }

    @Test
    fun delayedFeatureWaitsWithoutClickingCardFallbackAndRetriesUntilDialogOpens() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        var unrelatedClicks = 0
        val unrelated = android.widget.Button(activity).apply {
            text = "Header action"
            setOnClickListener { unrelatedClicks++ }
        }
        card.addView(unrelated)
        activity.setContentView(card)
        layoutDialog(card, w = 400, h = 200)

        // Feature not attached yet: must NOT fall back to clicking the unrelated card control.
        assertEquals(null, VitroDump.findActionDialogTarget(card, "code-text"))
        assertEquals(null, VitroDump.findActionDialogTarget(card, "code-number"))

        // Attach the feature lazily on poll 2; require two clicks (first click ignored, retry opens dialog).
        var clock = 0L
        var polls = 0
        var featureClicks = 0
        var dialogOpened = false
        val opened = VitroDump.openActionDialogUntil(
            timeoutMs = 5_000L,
            pollMs = 200L,
            retryClickMs = 1_000L,
            nowMs = { clock },
            sleepMs = { dt ->
                clock += dt
                polls++
                if (polls == 2) {
                    val feat = android.widget.LinearLayout(activity).apply { tag = "tile-feature:lock-commands" }
                    val btn = android.widget.Button(activity).apply {
                        text = "Unlock"
                        setOnClickListener {
                            featureClicks++
                            if (featureClicks >= 2) dialogOpened = true
                        }
                    }
                    feat.addView(btn)
                    card.addView(feat)
                    layoutDialog(card, w = 400, h = 200)
                }
            },
            isOpen = { dialogOpened },
            tryTrigger = { VitroDump.findActionDialogTarget(card, "code-text")?.performClick() == true },
        )
        assertTrue("expected retry loop to open dialog once feature appeared", opened)
        assertEquals("unrelated card control must never be clicked", 0, unrelatedClicks)
        assertEquals("expected initial click plus retry click", 2, featureClicks)

        // When the feature never appears before the deadline, return false without touching unrelated controls.
        var clock2 = 0L
        val cardWithoutFeature = android.widget.LinearLayout(activity).apply { addView(android.widget.Button(activity).apply { setOnClickListener { unrelatedClicks++ } }) }
        activity.setContentView(cardWithoutFeature)
        layoutDialog(cardWithoutFeature, w = 400, h = 200)
        val timedOut = VitroDump.openActionDialogUntil(
            timeoutMs = 600L,
            pollMs = 200L,
            nowMs = { clock2 },
            sleepMs = { clock2 += it },
            isOpen = { false },
            tryTrigger = { VitroDump.findActionDialogTarget(cardWithoutFeature, "code-number")?.performClick() == true },
        )
        assertEquals(false, timedOut)
        assertEquals(0, unrelatedClicks)
    }
}
