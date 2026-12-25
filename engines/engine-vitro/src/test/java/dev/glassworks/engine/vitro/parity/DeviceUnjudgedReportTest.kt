/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A card whose capture can't be judged (#1612): red in the run of a pull request that can change it, or a regression
 * could hide there, and a warning everywhere else (a push, the nightly, another pull request's run).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceUnjudgedReportTest {
    /** One side of a made-up screen of one card, the same on both, its result and dump changed by [change]. */
    private fun side(dir: File, name: String, change: (result: JSONObject, dump: JSONObject) -> Unit) {
        val bmp = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(0xff111111.toInt()) }.drawRect(20f, 100f, 260f, 156f, Paint().apply { color = 0xff1c1c1c.toInt() })
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val slot = JSONObject().put("x", 20).put("y", 100).put("w", 240).put("h", 56).put("type", "card").put("section", 0).put("island", false).put("islandIds", JSONArray())
        val dump = JSONObject().put("dpr", 1f).put("slots", JSONArray().put(slot)).put("texts", JSONArray()).put("described", JSONArray()).put("regions", JSONArray())
        val result = JSONObject().put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", 400).put("h", 200).put("density", 1f)).put("dump", dump)
        change(result, dump)
        File(dir, "$name.json").writeText(result.toString())
    }

    /** The card's status in a run whose pull request can change the cases [own] (null: a push or the nightly), and what failed the run. */
    private fun run(own: List<String>?, web: (JSONObject, JSONObject) -> Unit = { _, _ -> }, vitro: (JSONObject, JSONObject) -> Unit = { _, _ -> }): Pair<String, List<String>> {
        val tmp = Files.createTempDirectory("vitro-unjudged-report").toFile()
        val screen = File(tmp, "b000").apply { mkdirs() }
        File(screen, "batch.json").writeText(JSONObject().put("id", "b000").put("cases", JSONArray().put(CASE)).toString())
        side(screen, "web", web)
        side(screen, "vitro", vitro)
        File(tmp, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 200)).toString())
        val set = mapOf("vitro.device.dir" to tmp.path, "vitro.device.report" to File(tmp, "report").path,
            "vitro.device.known" to File(tmp, "device-known.json").apply { writeText("{}") }.path,
            "vitro.device.affected" to own?.let { File(tmp, "affected.txt").apply { writeText(it.joinToString("\n")) }.path }.orEmpty())
        val before = set.keys.associateWith { System.getProperty(it) }
        try {
            set.forEach { (k, v) -> System.setProperty(k, v) }
            val failed = try { DeviceParityReportTest().report(); emptyList() } catch (e: AssertionError) { e.message.orEmpty().lines().drop(1) }
            val row = JSONObject(File(tmp, "report/report.json").readText()).getJSONArray("results").getJSONObject(0)
            return row.getString("status") to failed
        } finally {
            before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
            tmp.deleteRecursively()
        }
    }

    private val neverDrawn = { result: JSONObject, _: JSONObject -> result.put("framed", false); Unit }
    private val moved = { result: JSONObject, _: JSONObject -> result.put("moving", JSONArray().put(0)); Unit }
    private val masonryOff = { _: JSONObject, dump: JSONObject -> dump.put("masonry", JSONArray().put(JSONObject().put("differs", 1))).put("masonryRelayouts", 3); Unit }

    private fun red(why: String) = "unsettled" to listOf("view/$CASE: not judged, run it again ($why). It's a case this pull request can affect, so it has to be compared")

    @Test
    fun aPullRequestsOwnCaseThatWasNeverDrawnIsRed() =
        assertEquals(red("Vitro's screen never drew the layout its dump holds, so its crop can't be trusted"), run(listOf(CASE), vitro = neverDrawn))

    @Test
    fun theNightlyOnlyWarnsAboutIt() {
        assertEquals("unsettled" to emptyList<String>(), run(null, vitro = neverDrawn))
        assertEquals("another pull request's run", "unsettled" to emptyList<String>(), run(listOf("tile-light"), vitro = neverDrawn))
    }

    @Test
    fun soIsOneThatWasStillChangingOnEitherSide() {
        assertEquals(red("it moved in Vitro"), run(listOf(CASE), vitro = moved))
        assertEquals(red("it moved on the web side"), run(listOf(CASE), web = moved))
        assertEquals("unsettled" to emptyList<String>(), run(null, vitro = moved))
    }

    @Test
    fun soIsAMasonryViewThatNeverSettled() {
        assertEquals(red("HA's masonry view never placed 1 card(s) where their settled sizes put them (3 re-layouts)"), run(listOf(CASE), web = masonryOff))
        assertEquals("unsettled" to emptyList<String>(), run(null, web = masonryOff))
    }

    @Test
    fun aCardThatCanBeJudgedStillMatches() = assertEquals("match" to emptyList<String>(), run(listOf(CASE)))

    private companion object {
        const val CASE = "view-badges-domains"
    }
}
