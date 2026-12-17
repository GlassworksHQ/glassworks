/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MoreInfoPresenters
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject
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
    }
}
