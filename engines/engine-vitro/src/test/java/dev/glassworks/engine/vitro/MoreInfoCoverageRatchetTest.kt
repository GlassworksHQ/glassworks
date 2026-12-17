/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MoreInfoPresenters
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The More Info coverage gate (#1908): every dialog the sheet draws has a parity case, so nothing compares it with HA
 * only by luck. The climate's hand-built dialog went unnoticed for months (#1906) because no case ever opened it.
 *
 * - Every domain a [MoreInfoPresenter][dev.glassworks.engine.vitro.cards.MoreInfoPresenter] draws ([MoreInfoPresenters],
 *   the sheet's presenters and the ones split out of it) has at least one corpus case with `more_info` on an entity of
 *   that domain, or is in [UNCOVERED]: today's hand-built dialogs with none. A presenter that hands its whole dialog to
 *   HA's frontend ([WHOLE_HANDOFF], the humidifier's) draws nothing to compare, and is left out; the test checks it
 *   hands off in every state it probes.
 * - HA's default dialog ([MoreInfoPresenters.fallback]) has a case for some domain without a presenter of its own.
 * - [UNCOVERED] only shrinks: an entry whose domain has a case now, or no presenter any more, fails until it's removed.
 * - Every `supported_features` bit HA's dialog for a drawn domain branches on ([FEATURE_BRANCHES], read from HA's
 *   source at [FEATURES_FRONTEND]) has a case whose entity sets it, or is in [UNCOVERED_FEATURES], which only shrinks.
 *   The list is read again when the pin moves: [FEATURES_FRONTEND] must be the parity harness's pinned frontend.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MoreInfoCoverageRatchetTest {
    /** Each domain with More Info cases in the corpus, by how many. */
    private val covered: Map<String, Int> by lazy {
        File(CORPUS).listFiles { f -> f.name.endsWith(".json") }!!
            .mapNotNull { f -> JSONObject(f.readText()).optString("more_info").takeIf { it.contains('.') }?.substringBefore('.') }
            .groupingBy { it }.eachCount()
    }

    /** The domains whose dialog the sheet draws: every presenter's but [WHOLE_HANDOFF]'s. */
    private val drawn: Set<String> by lazy { MoreInfoPresenters.domains.filterTo(sortedSetOf()) { it !in WHOLE_HANDOFF } }

    /** States that reach a presenter's branches: plain, unavailable, every feature bit, members, a custom element aside. */
    private fun probes(d: String) = listOf(
        emptyMap(),
        mapOf("supported_features" to 0xFFFF),
        mapOf("supported_features" to 0xFFFF, "entity_id" to listOf("$d.a")),
    ).flatMap { attrs -> listOf("on", "off", "unavailable").map { EntityState("$d.probe", it, attrs) } }

    @Test
    fun aPresenterListedAsAWholeHandOffHandsOffInEveryState() {
        // Declared, not inferred from one state (Codacy on #1925): a listed presenter hands off whatever the state,
        // and one that draws for none of the probes but isn't listed is named, to list it or give it a case.
        for (d in WHOLE_HANDOFF) {
            val p = MoreInfoPresenters[d]
            assertTrue("$d is in WHOLE_HANDOFF but has no presenter", p != null)
            val drawing = probes(d).filter { p!!.handOff("$d.probe", it) == null }
            assertTrue("$d is in WHOLE_HANDOFF but the sheet draws it for $drawing", drawing.isEmpty())
        }
        val unlisted = MoreInfoPresenters.domains.filter { d ->
            d !in WHOLE_HANDOFF && probes(d).all { MoreInfoPresenters[d]!!.handOff("$d.probe", it) != null }
        }
        assertTrue("presenters that hand off in every probed state: list them in WHOLE_HANDOFF: $unlisted", unlisted.isEmpty())
    }

    @Test
    fun everyDialogTheSheetDrawsHasAParityCase() {
        val missing = drawn.filter { it !in covered && it !in UNCOVERED }
        assertTrue(
            "More Info dialogs with no parity case (add a corpus case with `more_info` on one, from HA's source): $missing",
            missing.isEmpty(),
        )
        assertTrue("the scan sees the corpus's More Info cases", covered.values.sum() > 40 && "cover" in covered)
    }

    @Test
    fun theDefaultDialogHasAParityCase() {
        val defaults = covered.keys.filter { MoreInfoPresenters[it] == null && it !in dev.glassworks.engine.vitro.cards.MoreInfoRoute.HA_DIALOGS }
        assertTrue("HA's default dialog (MoreInfoPresenters.fallback) has no parity case", defaults.isNotEmpty())
    }

    @Test
    fun theUncoveredListOnlyShrinks() {
        val stale = UNCOVERED.filter { it in covered || it !in drawn }
        assertTrue(
            "remove from UNCOVERED (a case covers it now, or the sheet no longer draws it): " +
                stale.joinToString { "$it (${covered[it] ?: 0} cases${if (it !in drawn) ", not drawn" else ""})" },
            stale.isEmpty(),
        )
    }

    /** Each feature bit's cases: the bits set on each More Info case's entity, by domain. */
    private val featureCases: Map<String, Map<Int, Int>> by lazy {
        val out = HashMap<String, HashMap<Int, Int>>()
        for (f in File(CORPUS).listFiles { f -> f.name.endsWith(".json") }!!) {
            val j = JSONObject(f.readText())
            val mi = j.optString("more_info").takeIf { it.contains('.') } ?: continue
            val d = mi.substringBefore('.')
            val sf = j.optJSONObject("fixture")?.optJSONObject("states")?.optJSONObject(mi)?.optJSONObject("attributes")
                ?.optInt("supported_features", 0) ?: 0
            for (bit in FEATURE_BRANCHES[d].orEmpty().values) if (sf and bit != 0) out.getOrPut(d) { HashMap() }.merge(bit, 1, Int::plus)
        }
        out
    }

    @Test
    fun everyDrawnDomainHasItsDialogsFeatureBranchesRead() {
        // A presenter added for a new domain gets its HA dialog's feature checks read into FEATURE_BRANCHES (an empty
        // map for a dialog that branches on none), and one gone takes its entry along.
        assertEquals("FEATURE_BRANCHES' domains are the ones the sheet draws", drawn, FEATURE_BRANCHES.keys.toSortedSet())
    }

    @Test
    fun everyFeatureBitHasAParityCase() {
        val missing = FEATURE_BRANCHES.flatMap { (d, bits) ->
            bits.filter { (name, bit) -> featureCases[d]?.get(bit) == null && "$d.$name" !in UNCOVERED_FEATURES }.keys.map { "$d.$it" }
        }
        assertTrue("feature bits HA's dialog branches on with no case setting them (add a corpus case, from HA's source): $missing", missing.isEmpty())
        assertTrue("the scan sees the corpus's feature bits", featureCases["media_player"].orEmpty().size > 10 && featureCases["cover"].orEmpty().size == 8)
    }

    @Test
    fun theUncoveredFeatureListOnlyShrinks() {
        val stale = UNCOVERED_FEATURES.filter { e ->
            val (d, name) = e.split('.', limit = 2)
            val bit = FEATURE_BRANCHES[d]?.get(name)
            bit == null || featureCases[d]?.get(bit) != null
        }
        assertTrue("remove from UNCOVERED_FEATURES (a case sets it now, or HA's dialog no longer branches on it): $stale", stale.isEmpty())
    }

    @Test
    fun theFeatureBranchesAreReadAtThePinnedFrontend() {
        // The parity harness's own release (frontend_pin.py's DEFAULT), the HA release Vitro follows: moving the pin
        // means reading each drawn domain's more-info-<domain>.ts again, at the new build.
        val pin = File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/frontend_pin.py").readText()
        val release = Regex("^DEFAULT = \"([^\"]+)\"", RegexOption.MULTILINE).find(pin)!!.groupValues[1]
        val frontend = Regex("\"" + Regex.escape(release) + "\": \\(\"([^\"]+)\"").find(pin)!!.groupValues[1]
        assertEquals(
            "the frontend pin moved: read FEATURE_BRANCHES again from HA's more-info controls at $frontend, then set FEATURES_FRONTEND",
            frontend, FEATURES_FRONTEND,
        )
    }

    @Test
    fun everyCoveredDomainHasBottomSheetDeviceViewportsAndWideCoverageExists() {
        val byDomain = HashMap<String, MutableSet<String>>()
        val allViewports = HashSet<String>()
        for (f in File(CORPUS).listFiles { f -> f.name.endsWith(".json") }!!) {
            val j = JSONObject(f.readText())
            val mi = j.optString("more_info").takeIf { it.contains('.') } ?: continue
            val domain = mi.substringBefore('.')
            val vps = j.optJSONArray("device_viewports") ?: continue
            val set = byDomain.getOrPut(domain) { HashSet() }
            for (i in 0 until vps.length()) {
                val vp = vps.optString(i)
                if (vp.isNotEmpty()) {
                    set += vp
                    allViewports += vp
                }
            }
        }
        val missingBottomSheets = covered.keys.sorted().filter { d ->
            val vps = byDomain[d].orEmpty()
            "narrow" !in vps || "compact" !in vps
        }
        assertTrue(
            "More Info domains missing narrow+compact device_viewports (#2210): $missingBottomSheets",
            missingBottomSheets.isEmpty(),
        )
        assertTrue(
            "At least one More Info case must include wide (1080x720) in device_viewports (#2210)",
            "wide" in allViewports,
        )
    }

    private companion object {
        const val CORPUS = "src/test/parity/corpus"

        /** Presenters that hand the whole dialog to HA's frontend: the humidifier's (more-info-humidifier is HA's). */
        val WHOLE_HANDOFF = setOf("humidifier")

        /**
         * The dialogs the sheet draws with no parity case on 2026-12-11 (main at 96b726a78): all hand-built before the
         * "port from HA's source, test from HA's branches" rule, each to be ported (or handed off feature by feature)
         * with its cases, #1908's order. Climate left it with its port (#1917). Camera left it with its hand-off cases
         * (`more_info_handoff`: a still, a stream without two-way audio, unavailable); its one sheet of its own, a
         * two-way camera's with native Talk, still has no case, which waits on HA's playback controls around it (#2347).
         */
        val UNCOVERED = emptySet<String>()

        /** The frontend build [FEATURE_BRANCHES] was read at: frontend_pin.py's pin for its DEFAULT release. */
        const val FEATURES_FRONTEND = "20261125.1"

        /**
         * The `supported_features` bits each drawn domain's More Info dialog branches on in HA's frontend at
         * [FEATURES_FRONTEND]: `supportsFeature` checks in `src/dialogs/more-info/controls/more-info-<domain>.ts` and the
         * controls it renders for the domain, with each enum's value from `src/data/<domain>.ts`. Only checks that change
         * what the dialog draws: a light's colour controls follow `supported_color_modes` instead, and bits that only
         * shape a service call (an update's SPECIFIC_VERSION) or a card outside More Info aren't listed.
         */
        val FEATURE_BRANCHES: Map<String, Map<String, Int>> = mapOf(
            "alarm_control_panel" to mapOf("ARM_HOME" to 1, "ARM_AWAY" to 2, "ARM_NIGHT" to 4, "ARM_CUSTOM_BYPASS" to 16, "ARM_VACATION" to 32),
            "automation" to emptyMap(),
            "button" to emptyMap(),
            "camera" to mapOf("STREAM" to 2),
            "climate" to mapOf(
                "TARGET_TEMPERATURE" to 1, "TARGET_TEMPERATURE_RANGE" to 2, "TARGET_HUMIDITY" to 4, "FAN_MODE" to 8,
                "PRESET_MODE" to 16, "SWING_MODE" to 32, "SWING_HORIZONTAL_MODE" to 512,
            ),
            "cover" to mapOf(
                "OPEN" to 1, "CLOSE" to 2, "SET_POSITION" to 4, "STOP" to 8,
                "OPEN_TILT" to 16, "CLOSE_TILT" to 32, "STOP_TILT" to 64, "SET_TILT_POSITION" to 128,
            ),
            "fan" to mapOf("SET_SPEED" to 1, "OSCILLATE" to 2, "DIRECTION" to 4, "PRESET_MODE" to 8, "TURN_OFF" to 16, "TURN_ON" to 32),
            "input_boolean" to emptyMap(),
            "input_button" to emptyMap(),
            "input_select" to emptyMap(),
            "light" to mapOf("EFFECT" to 4),
            "lock" to mapOf("OPEN" to 1),
            "media_player" to mapOf(
                "PAUSE" to 1, "SEEK" to 2, "VOLUME_SET" to 4, "VOLUME_MUTE" to 8, "PREVIOUS_TRACK" to 16, "NEXT_TRACK" to 32,
                "TURN_ON" to 128, "TURN_OFF" to 256, "VOLUME_STEP" to 1024, "SELECT_SOURCE" to 2048, "STOP" to 4096,
                "PLAY" to 16384, "SHUFFLE_SET" to 32768, "SELECT_SOUND_MODE" to 65536, "BROWSE_MEDIA" to 131072,
                "REPEAT_SET" to 262144, "GROUPING" to 524288,
            ),
            "scene" to emptyMap(),
            "script" to emptyMap(),
            "select" to emptyMap(),
            "siren" to mapOf("TONES" to 4, "VOLUME_SET" to 8, "DURATION" to 16),
            "switch" to emptyMap(),
            "timer" to emptyMap(),
            "update" to mapOf("INSTALL" to 1, "PROGRESS" to 4, "BACKUP" to 8, "RELEASE_NOTES" to 16),
            "vacuum" to mapOf(
                "PAUSE" to 4, "STOP" to 8, "RETURN_HOME" to 16, "FAN_SPEED" to 32, "STATUS" to 128, "LOCATE" to 512,
                "CLEAN_SPOT" to 1024, "STATE" to 4096, "START" to 8192, "CLEAN_AREA" to 16384,
            ),
            "weather" to mapOf("FORECAST_DAILY" to 1, "FORECAST_HOURLY" to 2, "FORECAST_TWICE_DAILY" to 4),
        )

        /** Feature branches with no case yet, as `domain.NAME`: each to get one, then leave the list. */
        val UNCOVERED_FEATURES = setOf(
            "alarm_control_panel.ARM_NIGHT",
            "alarm_control_panel.ARM_CUSTOM_BYPASS",
            "alarm_control_panel.ARM_VACATION",
            "update.BACKUP",
        )
    }
}
