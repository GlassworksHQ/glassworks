/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A case with `panel_words` has no reference, so nothing about it may pass without a look ([PanelWords]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelWordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val mark = """{"issue": 3976, "why": "Chromium writes 2 Std.", "differs": ["unitNarrow.hour"], "texts": ["2h, 30 Min."]}"""

    @Test
    fun aMarkIsWholeAndOnANativeCaseTheDeviceDraws() {
        fun case(words: String, more: String = "") = runCatching { PanelWords.of("a", JSONObject("""{"panel_words": $words$more}""")) }
        assertEquals(listOf("2h, 30 Min."), case(mark).getOrThrow()!!.texts)
        for (key in listOf("issue", "why", "differs", "texts")) {
            assertTrue("no $key", case(JSONObject(mark).apply { remove(key) }.toString()).isFailure)
        }
        for (more in listOf(""","route": "island"""", ""","route": "frontend"""", ""","device": false""")) assertTrue(more, case(mark, more).isFailure)
        assertNull(PanelWords.of("a", JSONObject()))
    }

    @Test
    fun theHostWantsEachTextWordForWord() {
        val words = PanelWords.of("a", JSONObject("""{"panel_words": $mark}"""))!!
        assertEquals(emptyList<String>(), words.missing(listOf("Run", "2h,\u00a030 Min.")))
        assertEquals(listOf("2h, 30 Min."), words.missing(listOf("Run", "2 Std., 30 Min.")))
    }

    private val marked = PanelWords.marked(ParityFiles.committed)

    /** The device report on a run that planned [case], one line of text 200 px wide on each side; null when it passes. */
    private fun report(case: String, vitro: String? = "2h, 30 Min.", run: JSONObject.() -> Unit = {}): String? {
        val dir = tmp.newFolder()
        val out = tmp.newFolder()
        if (vitro != null) {
            val b = File(dir, "b000").apply { mkdirs() }
            val picture = Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888).apply {
                Canvas(this).apply {
                    drawColor(Color.BLACK)
                    drawRect(20f, 20f, 220f, 80f, Paint().apply { color = Color.rgb(28, 28, 28) })
                    drawText("2h, 30 Min.", 30f, 55f, Paint().apply { color = Color.WHITE; textSize = 20f })
                }
            }
            fun side(name: String, text: String) {
                File(b, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
                fun box(x: Int, y: Int, w: Int, h: Int) = JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)
                val dump = JSONObject().put("dpr", 1.0).put("viewX", 0).put("viewY", 0)
                    .put("slots", JSONArray().put(box(20, 20, 200, 60).put("type", "hui-entities-card").put("section", 0)))
                    .put("texts", JSONArray().put(JSONObject().put("slot", 0).put("text", text).put("visible", text).put("box", box(30, 38, 110, 24)).put("size", 20)))
                File(b, "$name.json").writeText(JSONObject().put("ready", true).put("stable", true).put("framed", true)
                    .put("screen", JSONObject().put("density", 1.0)).put("dump", dump).toString())
            }
            side("web", "2h, 30 Min.")
            side("vitro", vitro)
            File(b, "batch.json").writeText(JSONObject().put("cases", JSONArray().put(case)).put("sections", JSONArray().put(JSONObject().put("case", case).put("width", 324))).toString())
        }
        val drawn = if (vitro == null) JSONObject() else JSONObject().put("b000", 1)
        File(dir, "plan-0-of-1.json").writeText(JSONObject().put("screens", JSONArray()).put("cases", JSONArray().put(case)).toString())
        File(dir, "run-0-of-1.json").writeText(JSONObject().put("screenMs", drawn).apply(run).toString())
        val known = tmp.newFile().apply { writeText("""{"_comment": "none"}""") }
        val set = mapOf("dir" to dir.path, "report" to out.path, "known" to known.path, "updateKnown" to null, "pruneKnown" to null, "affected" to null).mapKeys { "vitro.device.${it.key}" }
        val saved = set.keys.associateWith { System.getProperty(it) }
        fun use(all: Map<String, String?>) = all.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        return try {
            use(set)
            DeviceParityReportTest().report()
            null
        } catch (e: AssertionError) {
            e.message
        } finally {
            use(saved)
        }
    }

    @Test
    fun aMarkedCaseWithAWrongWordFailsTheDeviceRun() {
        assertNull(report(CASE))
        val why = report(CASE, vitro = "2 Std., 30 Min.").orEmpty()
        assertTrue(why, "w324/$CASE" in why && "text-missing" in why)
    }

    @Test
    fun aMarkedCaseTheDeviceDidntCompareFailsWhereAnotherIsANote() {
        assertTrue(CASE in marked)
        val gone = report(CASE, vitro = null).orEmpty()
        assertTrue(gone, "$CASE: not compared (the run didn't draw it)" in gone)
        val skipped = report(CASE, vitro = null) { put("skipped", JSONObject().put(CASE, "HA's frontend draws it")) }.orEmpty()
        assertTrue(skipped, "$CASE: not compared (HA's frontend draws it)" in skipped)
        val unsettled: JSONObject.() -> Unit = { put("unsettled", JSONObject().put(CASE, JSONObject().put("why", "never settled").put("widths", JSONArray().put(498)))) }
        val moving = report(CASE, run = unsettled).orEmpty()
        assertTrue("one width of it", "$CASE: not compared (never settled)" in moving)
        assertNull("a case with a reference", report("locale-de-entities", vitro = null))
    }

    private companion object {
        const val CASE = "locale-de-durations"
    }
}
