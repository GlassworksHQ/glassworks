/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.annotation.TargetApi
import android.os.Build
import android.text.Layout
import android.text.StaticLayout

/** API-gated layout flags used when matching `BoringLayout` line extent to `Layout.drawText` (#3003). */
internal object LayoutExtentCompat {
    private object Api33 {
        @TargetApi(33)
        fun matchFallback(builder: StaticLayout.Builder, line: Layout) {
            builder.setUseLineSpacingFromFallbacks(line.isFallbackLineSpacingEnabled)
        }
    }

    private object Api35 {
        @TargetApi(35)
        fun useBoundsForWidth(line: Layout): Boolean = line.useBoundsForWidth

        @TargetApi(35)
        fun disableBoundsForWidth(builder: StaticLayout.Builder) {
            builder.setUseBoundsForWidth(false)
        }
    }

    fun useBoundsForWidth(line: Layout): Boolean =
        Build.VERSION.SDK_INT >= 35 && Api35.useBoundsForWidth(line)

    fun matchFallbackSpacing(builder: StaticLayout.Builder, line: Layout) {
        if (Build.VERSION.SDK_INT >= 33) Api33.matchFallback(builder, line)
    }

    fun disableBoundsForWidth(builder: StaticLayout.Builder) {
        if (Build.VERSION.SDK_INT >= 35) Api35.disableBoundsForWidth(builder)
    }
}
