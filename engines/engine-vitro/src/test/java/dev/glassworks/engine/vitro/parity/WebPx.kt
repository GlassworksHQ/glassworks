/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Where something on Home Assistant's page is, in device px. */
internal object WebPx {
    /**
     * [css] px at [dpr], a half up, as GeckoView draws it. Its own unit is a 60th of a px, and the page says it as a Float: a
     * dialog centered at 454 1/3 px says 454.33331, which is 681.49997 device px and not the 681.5 it's drawn at, 682. Read as
     * it says, such a dialog was compared from 1 px over its top.
     */
    fun of(css: Double, dpr: Double): Int = ((css * 60).roundToLong() * dpr / 60).roundToInt()
}
