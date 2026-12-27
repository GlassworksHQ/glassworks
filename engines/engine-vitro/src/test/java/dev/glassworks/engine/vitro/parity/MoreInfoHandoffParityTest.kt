/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A More Info case Vitro hands to HA's dialog (`more_info_handoff`, #1908): the host checks that it hands off, and a
 * sheet Vitro draws instead fails the case, as the device's HandoffProbe fails it there. The camera's cases are the
 * corpus's: a still and an unavailable camera hand off at open, a stream once HA's capabilities answer (no two-way
 * audio), replayed from HA's page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoHandoffParityTest {
    private val root = ParityFiles.committed
    private val shared = ParityShared.load(root)
    private val out: File = kotlin.io.path.createTempDirectory("handoff").toFile()

    private fun run(case: ParityCase, frame: ParityFrame): ParityResult {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        return ParityActivity.use(frame) { activity ->
            ParityHarnessCase.run("committed", root, frame, case, ParityRenderer(activity, frame, root, shared)::renderForHarness,
                ParityBaseline(File(root, "baseline.json")), ParityOpen(File(root, "open.json")), out, LinkedHashMap())
        }
    }

    @Test
    fun aCameraVitroHandsOffIsCheckedToHandOffOnEveryFrame() {
        // The Talk cases (#2880) are two-way cameras whose sheet Vitro draws itself, as a panel that can talk does; every
        // other camera dialog hands off.
        val (talk, cases) = ParityCase.loadAll(root).filter { it.id.startsWith("more-info-camera-") }.partition { it.id.startsWith("more-info-camera-talk-") }
        assertEquals(9, talk.size)
        assertTrue(talk.none { it.moreInfoHandoff })
        assertEquals(listOf("more-info-camera-still", "more-info-camera-stream", "more-info-camera-unavailable"), cases.map { it.id }.sorted())
        for (case in cases) for (frame in ParityFrame.load().filter { case.runsOn(it) }) {
            val r = run(case, frame)
            assertEquals("${r.key}: ${r.reasons}", ParityStatus.MATCH, r.status)
            assertTrue("${r.key}: ${r.notes}", r.notes.any { it.startsWith("Vitro hands More Info to HA's dialog (More Info: camera player controls)") })
        }
    }

    @Test
    fun aHandOffCaseWhoseSheetVitroDrawsFails() {
        // A blind Vitro draws a sheet for, said to hand off: the case fails, never a quiet match.
        val frame = ParityFrame.load().first { it.id == "s1" }
        val json = JSONObject(File(root, "corpus/more-info-cover-blind-tilt.json").readText()).put("more_info_handoff", true)
        val r = run(ParityCase.parse("more-info-cover-blind-tilt", json), frame)
        assertEquals("${r.key}: ${r.notes}", ParityStatus.ERROR, r.status)
        assertTrue("${r.key}: ${r.reasons}", r.reasons.any { "Vitro drew its own sheet for cover.bedroom_blind" in it })
    }

    @Test
    fun aHandOffThatHangsOnItsStateCollectsItsTemplatesBeforeThereIsAReference() {
        // Collecting what a case asks HA for (run.sh --refresh, before its first reference) renders without the
        // reference's states: an update that hands off only for its BACKUP bit gets Vitro's sheet there. That's not the
        // case failing; the hand-off is checked against the reference's states, in the compare (#1908's feature gate).
        val frame = ParityFrame.load().first { it.id == "s1" }
        val case = ParityCase.loadAll(root).first { it.id == "more-info-update-backup" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        ParityActivity.use(frame) { activity -> ParityRenderer(activity, frame, root, shared).render(case, null, bare = true) }
    }

    @Test
    fun aHandOffWithAGapInItsInputsFailsAsAnyCaseDoes() {
        // What the view asked for while it handed off (the card under the dialog: its templates, its pictures, its
        // graph calls) is checked as a sheet's is: a gap fails the case, never a quiet hand-off match (#2846 review).
        val frame = ParityFrame.load().first { it.id == "s1" }
        val case = ParityCase.loadAll(root).first { it.id == "more-info-camera-still" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        ParityActivity.use(frame) { activity ->
            fun handOff(templates: List<String> = emptyList(), images: List<String> = emptyList(), ws: List<String> = emptyList()) =
                ParityHarnessCase.run("committed", root, frame, case, { _, _ ->
                    VitroRender(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888), frame.density,
                        emptyList(), emptyList(), android.view.View(activity), emptyList(), templates, images, ws,
                        handedOff = "More Info: camera player controls")
                }, ParityBaseline(File(root, "baseline.json")), ParityOpen(File(root, "open.json")), out, LinkedHashMap())
            assertEquals(ParityStatus.MATCH, handOff().status)
            for ((what, r) in listOf(
                "a template HA never rendered" to handOff(templates = listOf("{{ states('sensor.a') }}")),
                "a picture the capture didn't save" to handOff(images = listOf("/api/camera_proxy/camera.front_porch")),
                "a graph call HA never made" to handOff(ws = listOf("history/history_during_period sensor.a")),
            )) assertEquals(what, ParityStatus.ERROR, r.status)
        }
    }

    @Test
    fun aHandOffNeedsADialogAndNoStepsInIt() {
        val camera = JSONObject().put("card", JSONObject().put("type", "tile").put("entity", "camera.a")).put("more_info_handoff", true)
        assertThrows(IllegalArgumentException::class.java) { ParityCase.parse("no-dialog", camera) }
        for (step in listOf("more_info_light_color", "more_info_clean_areas", "more_info_tab")) {
            val withStep = JSONObject(camera.toString()).put("more_info", "camera.a").put(step, if (step == "more_info_clean_areas") org.json.JSONArray() else "history")
            assertThrows(step, IllegalArgumentException::class.java) { ParityCase.parse("with-$step", withStep) }
        }
    }
}
