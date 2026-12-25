/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A color one side lacks fails its case, whichever side it's on, on CI as on a desk ([ColorCheck]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ColorCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone = TimeZone.getDefault()
    private val locale = Locale.getDefault()
    private val case = "calendar-list-events"
    private val blue = Color.rgb(0x42, 0x69, 0xD0)

    @Before fun font() {
        val f = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { f.readBytes() }
        Locale.setDefault(Locale.US)
    }

    @After fun home() {
        Locale.setDefault(locale)
        inZone(zone)
    }

    private fun inZone(z: TimeZone) {
        TimeZone.setDefault(z)
        dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
    }

    /** [b] with every px in (about) the calendar's blue in magenta. */
    private fun magenta(b: Bitmap): Bitmap {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        var changed = 0
        for (i in px.indices) {
            val p = px[i]
            if (abs(Color.red(p) - Color.red(blue)) + abs(Color.green(p) - Color.green(blue)) + abs(Color.blue(p) - Color.blue(blue)) > 12) continue
            px[i] = Color.MAGENTA
            changed++
        }
        assertTrue("the calendar's dots are recolored: $changed px", changed > 50)
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
    }

    /** The case run as the harness runs it, one side's calendar recolored. [listed]: device-known.json. */
    private fun run(vitroWrong: Boolean = false, haWrong: Boolean = false, onCi: Boolean = true, listed: String = "{}"): ParityResult {
        val committed = ParityFiles.committed
        val root = tmp.newFolder()
        File(root, "refs/s1").mkdirs()
        for (f in listOf("refs/shared.json", "refs/s1/$case.json", "refs/s1/$case.png")) File(committed, f).copyTo(File(root, f))
        File(root, "device-known.json").writeText(listed)
        if (haWrong) File(root, "refs/s1/$case.png").let { f ->
            val wrong = magenta(BitmapFactory.decodeFile(f.path))
            f.outputStream().use { wrong.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val shared = ParityShared.load(committed)!!
        inZone(TimeZone.getTimeZone(shared.haConfig!!.getString("time_zone")))
        return ParityActivity.use(frame) { activity ->
            val renderer = ParityRenderer(activity, frame, committed, shared)
            ParityHarnessCase.run("committed", root, frame, ParityCase.loadAll(committed).first { it.id == case }, { c, ref ->
                renderer.render(c, ref).let { r -> if (vitroWrong) r.recolored() else r }
            }, ParityBaseline(File(root, "baseline.json")), ParityOpen(File(root, "open.json")), File(root, "out"), LinkedHashMap(), onCi = onCi)
        }
    }

    private fun VitroRender.recolored(): VitroRender {
        val px = magenta(bitmap)
        IntArray(px.width * px.height).also { px.getPixels(it, 0, px.width, 0, 0, px.width, px.height); bitmap.setPixels(it, 0, px.width, 0, 0, px.width, px.height) }
        return this
    }

    @Test
    fun theSameColorsPass() {
        for (ci in listOf(true, false)) {
            val r = run(onCi = ci)
            assertEquals("${r.reasons}", ParityStatus.MATCH, r.status)
            assertEquals("a picture only off CI", ci, r.image == null)
        }
    }

    @Test
    fun aColorHomeAssistantDoesntHaveFails() {
        for (ci in listOf(true, false)) {
            val r = run(vitroWrong = true, onCi = ci)
            assertEquals(ParityStatus.REGRESSION, r.status)
            assertTrue(r.reasons.first(), Regex("a color Home Assistant doesn't have there: Vitro #ff00ff at \\(\\d+, \\d+\\), where Home Assistant has #[0-9a-f]{6}(; its nearest is #[0-9a-f]{6})?, Δ0\\.\\d\\d > 0\\.10").matches(r.reasons.first()))
            assertEquals(ColorCheck.HINT, r.reasons.last())
            assertNotNull("with its picture", r.image)
            assertEquals("no baseline update takes it in", listOf(r), fatalResults(listOf(r), acceptDrift = true))
        }
    }

    @Test
    fun aColorOnlyHomeAssistantHasFails() {
        val r = run(haWrong = true)
        assertEquals(ParityStatus.REGRESSION, r.status)
        assertTrue(r.reasons.first(), r.reasons.first().startsWith("a color Vitro doesn't have there: Home Assistant #ff00ff at ("))
    }

    @Test
    fun theMessageNamesWhatIsThereAndTheNearest() {
        val at = Rect(212, 96, 215, 99)
        assertEquals("a color Home Assistant doesn't have there: Vitro #ff00ff at (212, 96), where Home Assistant has #00c853; its nearest is #1c1c1c, Δ0.48 > 0.10",
            ColorCheck.describe(StrayColor.Found(0.48, at, Color.MAGENTA, Color.rgb(0x1C, 0x1C, 0x1C), Color.rgb(0, 0xC8, 0x53), ofFirst = false)))
        assertEquals("a color Vitro doesn't have there: Home Assistant #4269d0 at (212, 96), where Vitro has #1c1c1c, Δ0.30 > 0.10",
            ColorCheck.describe(StrayColor.Found(0.3, at, blue, Color.rgb(0x1C, 0x1C, 0x1C))))
    }

    @Test
    fun onlyTheDeviceRunsOwnEntryForItsColorExcusesACase() {
        fun known(json: String) = run(vitroWrong = true, listed = json)
        val r = known("""{"w324/$case": {"ink": "#1425", "region": "#1425"}}""")
        assertEquals(ParityStatus.DRIFT, r.status)
        assertTrue("${r.reasons}", "known: #1425" in r.reasons.single())
        for ((what, json) in listOf(
            "another case's" to """{"w324/$case-two": {"region": "#1425"}}""",
            "another check's" to """{"w324/$case": {"ink": "#1425"}}""",
            "one without an issue" to """{"w324/$case": {"region": "pending"}}""",
            "a borderline one" to """{"w324/$case": {"region": "#1425", "level": "borderline"}}""",
        )) assertEquals(what, ParityStatus.REGRESSION, known(json).status)
        val fixed = run(listed = """{"w324/$case": {"region": "#1425"}}""")
        assertEquals(ParityStatus.MATCH, fixed.status)
        assertTrue("an entry whose difference is gone is named: ${fixed.notes}", fixed.notes.any { "#1425" in it && "matches here now" in it })
    }

    @Test
    fun aDashboardOfOnesOwnIsNotJudged() {
        val found = StrayColor.Found(0.5, Rect(1, 2, 4, 5), Color.MAGENTA, blue)
        assertNull(ColorCheck.of("local", tmp.root).judge("a", found).wrong)
        assertNotNull(ColorCheck.of("committed", tmp.root).judge("a", found).failure)
    }

    @Test
    fun theRoomChromiumKeepsBesideANumberIsLeftOut() {
        // HA's number field starts some 20 px earlier in Chromium's picture than in GeckoView's, and Vitro follows GeckoView.
        val committed = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val c = ParityCase.loadAll(committed).first { it.id == "entities-number" }
        val ref = ParityReference.find(committed, frame, c)!!
        val delta = ParityActivity.use(frame) { activity ->
            ParityCompare.measureColor(c, frame, ref, ParityRenderer(activity, frame, committed, ParityShared.load(committed)!!).render(c, ref)).delta
        }
        assertTrue("$delta", delta < StrayColor.LIMIT / 2)
    }

    @Test
    fun theReportHoldsWhatFailed() {
        val r = run(vitroWrong = true)
        val dir = tmp.newFolder()
        ParityReportWriter.write(dir, listOf(r), "test")
        val json = JSONObject(File(dir, "report.json").readText()).getJSONArray("results").getJSONObject(0)
        assertEquals(r.reasons.first(), json.getString("strayColor"))
        assertTrue(r.reasons.first() in File(dir, "report.md").readText())
    }
}
