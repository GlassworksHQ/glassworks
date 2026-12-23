/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyDistribution
import dev.glassworks.engine.vitro.energy.EnergyDistribution.Dot
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergySums
import dev.glassworks.engine.vitro.energy.StatisticValue
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the energy distribution card works out of a home's statistics, beside the sums `EnergyOracleTest` checks against HA's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class EnergyDistributionTest {
    /** A home with everything, and what each statistic grew by in each hour. */
    private fun home(vararg hours: Pair<String, List<Double>>): EnergyDistribution {
        val prefs = EnergyPrefs.parse(JSONObject().put("energy_sources", JSONArray("""[
            {"type": "grid", "stat_energy_from": "s.in", "stat_energy_to": "s.out"}, {"type": "solar", "stat_energy_from": "s.sun"},
            {"type": "battery", "stat_energy_from": "s.bat_out", "stat_energy_to": "s.bat_in"},
            {"type": "gas", "stat_energy_from": "s.gas"}, {"type": "water", "stat_energy_from": "s.water"}]""")))
        val stats = hours.toMap().mapValues { (_, grew) -> grew.mapIndexed { h, v -> StatisticValue(h * 3_600_000L, (h + 1) * 3_600_000L, v) } }
        return EnergyDistribution(EnergyData(0, null, prefs, EnergyInfo.EMPTY, stats, emptyMap()))
    }

    @Test
    fun everyFlowHasItsDotAsInHasSource() {
        // The sun feeds the home, the grid and the battery; the grid feeds the home and the battery; the battery feeds the
        // home and the grid; and something the preferences don't name feeds the grid.
        val d = home(
            "s.sun" to listOf(10.0, 0.0, 0.0, 0.0), "s.out" to listOf(3.0, 0.0, 0.5, 1.0), "s.in" to listOf(0.0, 4.0, 0.0, 0.0),
            "s.bat_in" to listOf(2.0, 1.5, 0.0, 0.0), "s.bat_out" to listOf(0.0, 0.0, 2.0, 0.0), "s.gas" to listOf(1.0), "s.water" to listOf(20.0),
        )
        // hui-energy-distribution-card.ts:888-934: `duration: 6 - (flow / totalLines) * 5`, 17 kWh in all here; its styles
        // (1096-1171) give each class its color, and gas and water take 2 seconds (536, 565, 785).
        fun s(flow: Double) = 6 - flow / 17 * 5
        val want = listOf(
            Dot("gas", "gas", 2.0), Dot("water", "water", 2.0),
            Dot("return", "grid-return", s(3.0)), Dot("solar", "solar", s(5.0)), Dot("grid", "grid-consumption", s(2.5)),
            Dot("grid", "grid-return", s(1.0), reverse = true), Dot("battery-solar", "battery-in", s(2.0)),
            Dot("battery-house", "battery-out", s(1.5)), Dot("battery-grid", "grid-consumption", s(1.5), reverse = true),
            Dot("battery-grid", "grid-return", s(0.5)),
        )
        fun round(dots: List<Dot>) = dots.map { it.copy(seconds = Math.round(it.seconds * 1e9) / 1e9) }
        assertEquals(round(want), round(d.dots()))
    }

    @Test
    fun aFlowThatRoundsToNothingHasNoDot() {
        // `hasFlow`: under half a watt hour is a sum's noise.
        val d = home("s.sun" to listOf(2.0), "s.out" to listOf(0.0004), "s.in" to listOf(1.0))
        assertEquals(listOf("solar", "grid"), d.dots().map { it.path })
    }

    @Test
    fun everyCircleIsInTheLargestsUnit() {
        fun shown(d: EnergyDistribution, kwh: Double) = EnergySums.formatConsumptionShort(FrontendLocale(), kwh, "kWh", d.unit).replace('\u00A0', ' ')
        val d = home("s.sun" to listOf(7.0), "s.bat_out" to listOf(0.62))
        assertEquals("kWh", d.unit)
        assertEquals(listOf("7 kWh", "0.62 kWh"), listOf(shown(d, 7.0), shown(d, 0.62)))
        assertEquals("Wh", home("s.sun" to listOf(0.62)).unit)
        assertEquals("MWh", home("s.sun" to listOf(1200.0)).unit)
        assertEquals("a home that used nothing", "Wh", home().unit)
    }
}
