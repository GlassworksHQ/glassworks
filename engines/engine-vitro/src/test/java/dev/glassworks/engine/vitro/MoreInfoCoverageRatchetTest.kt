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
 *   source at [FEATURES_FRONTEND]) has a case that reaches its branch: the entity sets the bit, and its state and
 *   attributes are ones HA's dialog draws that branch for ([FeatureBranch.reaches]: an update's progress bar only while it
 *   installs, a fan mode menu only with `fan_modes`). There's no list of exceptions: a bit with no case gets one. The list is read again when the pin moves: [FEATURES_FRONTEND] must be the parity harness's pinned
 *   frontend.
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

    /** Each feature branch's cases, by domain and branch name: the More Info cases whose entity reaches it. */
    private val featureCases: Map<String, Map<String, Int>> by lazy {
        val out = HashMap<String, HashMap<String, Int>>()
        for (f in File(CORPUS).listFiles { f -> f.name.endsWith(".json") }!!) {
            val j = JSONObject(f.readText())
            val mi = j.optString("more_info").takeIf { it.contains('.') } ?: continue
            val d = mi.substringBefore('.')
            val fixture = j.optJSONObject("fixture") ?: continue
            val st = fixture.optJSONObject("states")?.optJSONObject(mi) ?: continue
            val e = FeatureEntity(st.optString("state"), st.optJSONObject("attributes") ?: JSONObject(),
                fixture.optJSONObject("release_notes")?.optString(mi)?.takeIf { it.isNotEmpty() && it != "null" })
            for ((name, branch) in FEATURE_BRANCHES[d].orEmpty()) if (branch.counts(e)) out.getOrPut(d) { HashMap() }.merge(name, 1, Int::plus)
        }
        out
    }

    @Test
    fun aCaseCountsForABitOnlyWhereHaDrawsItsBranch() {
        // A bit set isn't a branch drawn (Codacy on #2872): HA's dialog also needs a state and, for some, an attribute.
        fun counts(domain: String, name: String, state: String, attrs: String, notes: String? = null) =
            FEATURE_BRANCHES.getValue(domain).getValue(name).counts(FeatureEntity(state, JSONObject(attrs), notes))
        // An update's progress bar only while it installs, and nothing at all when its state is unknown.
        assertTrue(counts("update", "PROGRESS", "on", "{supported_features: 4, in_progress: true}"))
        assertTrue(!counts("update", "PROGRESS", "on", "{supported_features: 4, in_progress: false}"))
        assertTrue(!counts("update", "INSTALL", "unknown", "{supported_features: 1}"))
        // A menu only with its list.
        assertTrue(counts("climate", "FAN_MODE", "cool", "{supported_features: 8, fan_modes: [auto, low]}"))
        assertTrue(!counts("climate", "FAN_MODE", "cool", "{supported_features: 8}"))
        assertTrue(!counts("media_player", "SELECT_SOUND_MODE", "playing", "{supported_features: 65536, sound_mode_list: []}"))
        // Unavailable draws no control; the arming modes give way to a Disarm button while it's arming.
        assertTrue(!counts("alarm_control_panel", "ARM_NIGHT", "unavailable", "{supported_features: 4}"))
        assertTrue(!counts("alarm_control_panel", "ARM_NIGHT", "arming", "{supported_features: 4}"))
        assertTrue(counts("alarm_control_panel", "ARM_NIGHT", "disarmed", "{supported_features: 4}"))
        // A media player off shows only its power button; its track controls need it playing or paused.
        assertTrue(counts("media_player", "TURN_ON", "off", "{supported_features: 128}"))
        assertTrue(!counts("media_player", "NEXT_TRACK", "off", "{supported_features: 32}"))
        // HA's siren dialog doesn't gate on state: its More controls are drawn at unknown too.
        assertTrue(counts("siren", "DURATION", "unknown", "{supported_features: 16}"))
        // And never without the bit.
        assertTrue(!counts("climate", "FAN_MODE", "cool", "{supported_features: 0, fan_modes: [auto]}"))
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
            bits.keys.filter { featureCases[d]?.get(it) == null }.map { "$d.$it" }
        }
        assertTrue("feature branches HA's dialog draws with no case reaching them (add a corpus case, from HA's source): $missing", missing.isEmpty())
        assertTrue("the scan sees the corpus's feature bits", featureCases["media_player"].orEmpty().size > 10 && featureCases["cover"].orEmpty().size == 8)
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
         * [FEATURES_FRONTEND], each with what else HA's branch needs before it draws: `supportsFeature` checks in
         * `src/dialogs/more-info/controls/more-info-<domain>.ts` and the controls it renders for the domain (for the media
         * player, `computeMediaControls`), with each enum's value from `src/data/<domain>.ts`. Only checks that change what
         * the dialog draws: a light's colour controls follow `supported_color_modes` instead, and bits that only shape a
         * service call (an update's SPECIFIC_VERSION) or a card outside More Info aren't listed.
         */
        val FEATURE_BRANCHES: Map<String, Map<String, FeatureBranch>> = mapOf(
            "alarm_control_panel" to listOf("ARM_HOME" to 1, "ARM_AWAY" to 2, "ARM_NIGHT" to 4, "ARM_CUSTOM_BYPASS" to 16, "ARM_VACATION" to 32)
                // Triggered, arming and pending show a status and a Disarm button instead of the modes.
                .associate { (n, bit) -> n to FeatureBranch(bit) { available && state !in setOf("triggered", "arming", "pending") } },
            "automation" to emptyMap(),
            "button" to emptyMap(),
            // HLS or WebRTC only once the camera's capabilities name a stream type.
            "camera" to mapOf("STREAM" to FeatureBranch(2) { available && truthy("frontend_stream_type") }),
            "climate" to mapOf(
                "TARGET_TEMPERATURE" to FeatureBranch(1) { available && present("temperature") },
                "TARGET_TEMPERATURE_RANGE" to FeatureBranch(2) {
                    available && !(has(1) && present("temperature")) && present("target_temp_low") && present("target_temp_high")
                },
                "TARGET_HUMIDITY" to FeatureBranch(4) { available },
                "FAN_MODE" to FeatureBranch(8) { available && truthy("fan_modes") },
                "PRESET_MODE" to FeatureBranch(16) { available && truthy("preset_modes") },
                "SWING_MODE" to FeatureBranch(32) { available && truthy("swing_modes") },
                "SWING_HORIZONTAL_MODE" to FeatureBranch(512) { available && truthy("swing_horizontal_modes") },
            ),
            "cover" to listOf("OPEN" to 1, "CLOSE" to 2, "SET_POSITION" to 4, "STOP" to 8).associate { (n, bit) -> n to FeatureBranch(bit) { available } } +
                // The tilt controls are the dialog's first view only for a cover without position controls; with them,
                // a Position/Tilt toggle the capture doesn't tap.
                listOf("OPEN_TILT" to 16, "CLOSE_TILT" to 32, "STOP_TILT" to 64, "SET_TILT_POSITION" to 128)
                    .associate { (n, bit) -> n to FeatureBranch(bit) { available && !has(1 or 2 or 4 or 8) } },
            "fan" to mapOf(
                "SET_SPEED" to FeatureBranch(1) { available },
                "OSCILLATE" to FeatureBranch(2) { available },
                "DIRECTION" to FeatureBranch(4) { available },
                "PRESET_MODE" to FeatureBranch(8) { available && truthy("preset_modes") },
                // The power button beside the speed slider: a slider, not buttons (more than 6 speeds).
                "TURN_OFF" to FeatureBranch(16) { available && has(1) && fanSpeeds > 6 },
                "TURN_ON" to FeatureBranch(32) { available && has(1) && fanSpeeds > 6 },
            ),
            "input_boolean" to emptyMap(),
            "input_button" to emptyMap(),
            "input_select" to emptyMap(),
            "light" to mapOf("EFFECT" to FeatureBranch(4) { available && truthy("effect_list") }),
            "lock" to mapOf("OPEN" to FeatureBranch(1) { available }),
            "media_player" to mapOf(
                "PAUSE" to FeatureBranch(1) { available && (state == "playing" || state == "on" || assumed) },
                // The position bar draws for any media_duration; SEEK lets it be dragged, while the player is active.
                "SEEK" to FeatureBranch(2) { active && attrs.optDouble("media_duration", 0.0) > 0 },
                "VOLUME_SET" to FeatureBranch(4) { active || assumed },
                "VOLUME_MUTE" to FeatureBranch(8) { has(4 or 1024) && (active || assumed) },
                "PREVIOUS_TRACK" to FeatureBranch(16) { playingOrPaused || assumed },
                "NEXT_TRACK" to FeatureBranch(32) { playingOrPaused || assumed },
                "TURN_ON" to FeatureBranch(128) { available && (assumed || !active) },
                "TURN_OFF" to FeatureBranch(256) { available && (active || assumed) },
                "VOLUME_STEP" to FeatureBranch(1024) { !has(4) && (active || assumed) },
                "SELECT_SOURCE" to FeatureBranch(2048) { available && truthy("source_list") },
                "STOP" to FeatureBranch(4096) { playingOrPaused || assumed },
                "PLAY" to FeatureBranch(16384) { available && (state in setOf("paused", "idle", "on") || assumed) },
                "SHUFFLE_SET" to FeatureBranch(32768) { playingOrPaused || assumed },
                "SELECT_SOUND_MODE" to FeatureBranch(65536) { available && (attrs.optJSONArray("sound_mode_list")?.length() ?: 0) > 0 },
                "BROWSE_MEDIA" to FeatureBranch(131072) { available },
                "REPEAT_SET" to FeatureBranch(262144) { playingOrPaused || assumed },
                "GROUPING" to FeatureBranch(524288) { available },
            ),
            "scene" to emptyMap(),
            "script" to emptyMap(),
            "select" to emptyMap(),
            // HA's siren dialog doesn't gate on state; the tones need their list.
            "siren" to mapOf(
                "TONES" to FeatureBranch(4) { available && truthy("available_tones") },
                "VOLUME_SET" to FeatureBranch(8) { available },
                "DURATION" to FeatureBranch(16) { available },
            ),
            "switch" to emptyMap(),
            "timer" to emptyMap(),
            // An update unknown or unavailable has an empty dialog.
            "update" to mapOf(
                "INSTALL" to FeatureBranch(1) { shown },
                "PROGRESS" to FeatureBranch(4) {
                    shown && truthy("in_progress") && !(attrs.has("update_percentage") && attrs.isNull("update_percentage"))
                },
                "BACKUP" to FeatureBranch(8) { shown },
                "RELEASE_NOTES" to FeatureBranch(16) { shown && releaseNotes != null },
            ),
            "vacuum" to mapOf(
                // The start button acts as pause while cleaning, or is the legacy start/pause without STATE or START.
                "PAUSE" to FeatureBranch(4) { available && (state in setOf("cleaning", "on") || !has(4096 or 8192)) },
                "STOP" to FeatureBranch(8) { available },
                "RETURN_HOME" to FeatureBranch(16) { available },
                "FAN_SPEED" to FeatureBranch(32) { available && truthy("fan_speed_list") },
                "STATUS" to FeatureBranch(128) { available && truthy("status") },
                "LOCATE" to FeatureBranch(512) { available },
                "CLEAN_SPOT" to FeatureBranch(1024) { available },
                "STATE" to FeatureBranch(4096) { available },
                "START" to FeatureBranch(8192) { available },
                "CLEAN_AREA" to FeatureBranch(16384) { available },
            ),
            "weather" to listOf("FORECAST_DAILY" to 1, "FORECAST_HOURLY" to 2, "FORECAST_TWICE_DAILY" to 4)
                .associate { (n, bit) -> n to FeatureBranch(bit) { available } },
        )
    }
}

/** One feature branch of HA's More Info dialog: its bit, and what else HA needs before it draws it ([reaches]). */
internal class FeatureBranch(val bit: Int, val reaches: FeatureEntity.() -> Boolean) {
    /** Whether a case with [e] as its More Info entity draws this branch: the bit set, and HA's other conditions met. */
    fun counts(e: FeatureEntity): Boolean = e.has(bit) && e.reaches()
}

/** A More Info case's entity as HA's dialog reads it: its state, its attributes (with `supported_features`) and the
 *  release notes the fake answers `update/release_notes` with. JavaScript's truthiness where HA's checks use it. */
internal class FeatureEntity(val state: String, val attrs: JSONObject, val releaseNotes: String? = null) {
    private val features = attrs.optInt("supported_features", 0)
    fun has(bits: Int) = features and bits != 0
    fun present(key: String) = attrs.has(key) && !attrs.isNull(key)
    fun truthy(key: String): Boolean = present(key) && when (val v = attrs.get(key)) {
        is Boolean -> v
        is String -> v.isNotEmpty()
        is Number -> v.toDouble() != 0.0
        else -> true
    }
    val assumed get() = attrs.optBoolean("assumed_state", false)
    /** Not unavailable: HA disables or hides the controls of an unavailable entity. */
    val available get() = state != "unavailable"
    /** Neither unavailable nor unknown, for a dialog that shows nothing at unknown (the update's). */
    val shown get() = available && state != "unknown"
    /** The media player's `stateActive`. */
    val active get() = state !in setOf("unavailable", "unknown", "off", "standby")
    val playingOrPaused get() = state == "playing" || state == "paused"
    /** A fan's speed count, `round(100 / (percentage_step ?? 1)) + 1`: over 6, a slider instead of buttons. */
    val fanSpeeds get() = Math.round(100 / attrs.optDouble("percentage_step", 1.0).let { if (it.isNaN()) 1.0 else it }) + 1
}
