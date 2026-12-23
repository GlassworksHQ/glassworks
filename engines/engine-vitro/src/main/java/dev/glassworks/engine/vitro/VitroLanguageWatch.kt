/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaLocale

/**
 * [VitroEngine.watchLanguage]: the HA profile's language as Vitro's own connection hears it ([HaLocale.profileLanguage]),
 * live, for the panel's own words (docs/i18n.md). One listener per engine: a new [watch] replaces the last, and closing
 * what it returns lets go.
 */
internal class VitroLanguageWatch {
    /** The listener [watch] added, if any. Guarded by this. */
    private var listener: (() -> Unit)? = null

    fun watch(changed: (String) -> Unit): AutoCloseable {
        val l: () -> Unit = { HaLocale.profileLanguage?.let(changed) }
        synchronized(this) {
            listener?.let(HaLocale::removeListener)
            listener = l
            HaLocale.addListener(l)
        }
        HaLocale.profileLanguage?.let(changed)
        return AutoCloseable {
            synchronized(this) {
                HaLocale.removeListener(l)
                if (listener === l) listener = null
            }
        }
    }
}
