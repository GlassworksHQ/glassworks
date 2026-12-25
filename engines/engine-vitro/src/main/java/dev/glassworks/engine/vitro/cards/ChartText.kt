/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * The labels' places follow Apache ECharts 6.1.0 (https://github.com/apache/echarts), Copyright 2017-2026 The Apache
 * Software Foundation, under the Apache License 2.0 (LICENSES/Apache-2.0.txt): `src/label/labelLayoutHelper.ts`,
 * `src/component/axis/AxisBuilder.ts` and `src/coord/cartesian/Grid.ts`. Changed: ported to Kotlin, and only what Home
 * Assistant's line and timeline charts use.
 */

package dev.glassworks.engine.vitro.cards

/**
 * The boxes ECharts 6 lays a 12 px axis label out in (CSS px). Its outer bounds (`outerBoundsMode: 'auto'`) keep every
 * box inside the chart, moving the grid in when one would leave it.
 */
internal object ChartText {
    /**
     * A 12 px label's box height: value and time labels and the axis name. zrender's line height is the canvas' width
     * of "国" in the label's font (`getLineHeight`, zrender 6.1.0 `src/contain/text.ts`), which GeckoView on Android
     * draws from Noto Sans CJK, one em: 12 px. (Desktop Chromium's fallback font measured 12.252.) The device run's
     * history graphs show it: HA's grid ends 8 + 12 = 20 px above the chart's bottom, not 20.25.
     */
    const val LABEL_H = 12f
    /** The axis name's box. */
    const val NAME_H = LABEL_H
    /** A time label's box below the axis. */
    const val X_LABEL_H = LABEL_H
    /** A label's box is its text plus this much on the left and the right. */
    const val LABEL_PAD_X = 3f
    /** ECharts' outerBoundsClampWidth keeps at least 25% of the configured plot width. */
    const val MIN_PLOT_FRACTION = 0.25f
    /**
     * The axis name moves up off the top value label it would overlap, until the two boxes overlap by no more than
     * ECharts' touch threshold (0.05 px for each box).
     */
    const val NAME_OVERLAP = 0.1f
}
