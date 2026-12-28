/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.annotation.TargetApi
import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.icu.util.ULocale
import android.os.Build
import java.util.Locale

/** API 24+ frozen ICU collator for [dev.glassworks.engine.vitro.model.HaStringCompare]. */
internal object IcuCollatorCompat {
    private object Api24 {
        @TargetApi(24)
        fun create(locale: Locale, caseInsensitive: Boolean, numeric: Boolean): Comparator<Any> =
            (Collator.getInstance(ULocale.forLocale(locale)) as RuleBasedCollator).apply {
                numericCollation = numeric
                if (caseInsensitive) strength = Collator.SECONDARY
                freeze()
            }
    }

    fun create(locale: Locale, caseInsensitive: Boolean, numeric: Boolean): Comparator<Any>? =
        if (Build.VERSION.SDK_INT >= 24) Api24.create(locale, caseInsensitive, numeric) else null
}
