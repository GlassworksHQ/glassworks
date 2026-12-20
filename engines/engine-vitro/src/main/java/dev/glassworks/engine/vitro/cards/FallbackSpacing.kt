/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.StaticLayout
import dev.glassworks.platform.Platform

/** This builder with fallback line spacing where Android has it, as a TextView lays text out (API 28). */
internal fun StaticLayout.Builder.withFallbackSpacing(): StaticLayout.Builder =
    apply { if (Platform.hasFallbackLineSpacing) FallbackSpacingApi28.on(this) }

/**
 * Android 9's fallback line spacing call, in a class of its own: Android 8's verifier can't find it, and one inline
 * would leave the method that makes it uncompiled there, so a row's text would be laid out in the interpreter (#3059).
 */
private object FallbackSpacingApi28 {
    fun on(builder: StaticLayout.Builder) {
        builder.setUseLineSpacingFromFallbacks(true)
    }
}
