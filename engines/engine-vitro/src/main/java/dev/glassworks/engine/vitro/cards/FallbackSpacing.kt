/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.StaticLayout
import dev.glassworks.platform.Platform

/** This builder with fallback line spacing where Android has it, as a TextView lays text out (API 28). */
internal fun StaticLayout.Builder.withFallbackSpacing(): StaticLayout.Builder =
    Platform.withFallbackSpacing(this)
