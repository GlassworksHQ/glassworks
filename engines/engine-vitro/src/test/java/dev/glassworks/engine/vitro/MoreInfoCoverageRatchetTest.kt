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
 *   HA's frontend (humidifier's) draws nothing to compare, and is left out.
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

    /** The domains whose dialog the sheet draws: a presenter's, unless it hands the whole dialog to HA's frontend. */
    private val drawn: Set<String> by lazy {
        MoreInfoPresenters.domains.filterTo(sortedSetOf()) { d ->
            MoreInfoPresenters[d]!!.handOff("$d.probe", EntityState("$d.probe", "on", emptyMap())) == null
        }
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

    private companion object {
        const val CORPUS = "src/test/parity/corpus"

        /**
         * The dialogs the sheet draws with no parity case on 2026-12-11 (main at 96b726a78): all hand-built before the
         * "port from HA's source, test from HA's branches" rule, each to be ported (or handed off feature by feature)
         * with its cases, #1908's order. Climate's cases come with its port (#1917).
         */
        val UNCOVERED = setOf(
            "camera", "climate", "fan", "input_boolean", "light", "lock", "media_player", "script", "siren", "switch",
        )
    }
}
