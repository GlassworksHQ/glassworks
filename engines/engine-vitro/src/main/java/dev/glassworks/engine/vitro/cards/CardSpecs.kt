/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.GapCardSpec
import dev.glassworks.engine.vitro.ui.LayoutBreakSpec
import dev.glassworks.engine.vitro.ui.MushroomEmptyCardSpec

/**
 * Every [CardSpec], by type. A plain list of objects: no reflection and no classpath scanning, so it works on
 * API 23 and would survive R8. A lookup replaces each `when (card.type)` the specs came from; those compiled to a
 * `hashCode` switch, so a lookup costs about the same.
 */
internal object CardSpecs {
    /** Every spec, one line each, sorted by name. CardSpecsTest checks this list against VitroSupport. */
    private val ALL: List<CardSpec> = listOf(
        AlarmPanelCardSpec,
        AlertCardSpec,
        AreaCardSpec,
        AutoEntitiesCardSpec,
        BarCardSpec,
        BubbleCardSpec,
        ButtonCardSpec,
        CalendarCardSpec,
        ClockCardSpec,
        ClockWeatherCardSpec,
        ConditionalCardSpec,
        CustomButtonCardSpec,
        DateCardSpec,
        DiscoveredDevicesCardSpec,
        DistributionCardSpec,
        EmptyStateCardSpec,
        EnergyCarbonConsumedGaugeCardSpec,
        EnergyCompareCardSpec,
        EnergyUsageGraphCardSpec,
        EnergySolarGraphCardSpec,
        EnergyGasGraphCardSpec,
        EnergyWaterGraphCardSpec,
        EnergyHeatGraphCardSpec,
        EnergyResourceGraphCardSpec,
        EnergyDevicesDetailGraphCardSpec,
        EnergyDevicesGraphCardSpec,
        GasDevicesGraphCardSpec,
        GasDevicesDetailGraphCardSpec,
        WaterDevicesGraphCardSpec,
        WaterDevicesDetailGraphCardSpec,
        HeatDevicesGraphCardSpec,
        HeatDevicesDetailGraphCardSpec,
        PowerSourcesGraphCardSpec,
        EnergySourcesTableCardSpec,
        EnergyGridBalanceCardSpec,
        EnergySankeyCardSpec,
        PowerSankeyCardSpec,
        WaterSankeyCardSpec,
        GasSankeyCardSpec,
        WaterFlowSankeyCardSpec,
        GasFlowSankeyCardSpec,
        HeatSankeyCardSpec,
        EnergyResourceSankeyCardSpec,
        EnergyResourceFlowSankeyCardSpec,
        EnergyDateSelectionCardSpec,
        EnergyDistributionCardSpec,
        EnergyGridNeutralityGaugeCardSpec,
        EnergySelfSufficiencyGaugeCardSpec,
        EnergySolarConsumedGaugeCardSpec,
        EntitiesCardSpec,
        EntityButtonCardSpec,
        EntityCardSpec,
        EntityFilterCardSpec,
        ErrorCardSpec,
        GapCardSpec,
        GaugeCardSpec,
        GlanceCardSpec,
        GridCardSpec,
        HomeSummaryCardSpec,
        HeadingCardSpec,
        HistoryGraphCardSpec,
        HorizonCardSpec,
        HorizontalStackCardSpec,
        HumidifierCardSpec,
        IframeCardSpec,
        LayoutBreakSpec,
        LayoutCardSpec,
        LegacyWeatherCardSpec,
        LightCardSpec,
        LogbookCardSpec,
        MapCardSpec,
        MarkdownCardSpec,
        MediaControlCardSpec,
        MiniGraphCardSpec,
        MiniMediaPlayerCardSpec,
        ModCardSpec,
        ModernCircularGaugeCardSpec,
        MushroomAlarmControlPanelCardSpec,
        MushroomChipsCardSpec,
        MushroomClimateCardSpec,
        MushroomCoverCardSpec,
        MushroomEmptyCardSpec,
        MushroomEntityCardSpec,
        MushroomFanCardSpec,
        MushroomHumidifierCardSpec,
        MushroomLightCardSpec,
        MushroomLockCardSpec,
        MushroomMediaPlayerCardSpec,
        MushroomNumberCardSpec,
        MushroomPersonCardSpec,
        MushroomSelectCardSpec,
        MushroomTemplateCardSpec,
        MushroomTitleCardSpec,
        MushroomUpdateCardSpec,
        MushroomVacuumCardSpec,
        PictureCardSpec,
        PictureElementsCardSpec,
        PictureEntityCardSpec,
        PictureGlanceCardSpec,
        PlantStatusCardSpec,
        RepairsCardSpec,
        SectionCardSpec,
        SensorCardSpec,
        ShoppingListCardSpec,
        ShortcutCardSpec,
        StackInCardSpec,
        StartingCardSpec,
        StatisticCardSpec,
        StatisticsGraphCardSpec,
        SwipeCardSpec,
        ThermostatCardSpec,
        TileCardSpec,
        TimerListCardSpec,
        TodoListCardSpec,
        ToggleGroupCardSpec,
        UpdatesCardSpec,
        VerticalStackCardSpec,
        VerticalStackInCardSpec,
        WeatherForecastCardSpec,
    )

    private val byType: Map<String, CardSpec> = HashMap<String, CardSpec>(ALL.size * 2).also { m ->
        for (s in ALL) check(m.put(s.type, s) == null) { "two CardSpecs for ${s.type}" }
    }

    operator fun get(type: String): CardSpec? = byType[type]

    val types: Set<String> get() = byType.keys

    /** The types Vitro builds natively (a non-null build). */
    val built: Set<String> by lazy { ALL.filter { it.build != null }.mapTo(LinkedHashSet()) { it.type } }
}
