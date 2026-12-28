/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray

/** Shared handoff and mounting for single-target dialogs. Missing readings have an HA rendering of their own. */
internal abstract class MoreInfoTargetPresenter(
    domain: String,
    private val supported: Int,
    private val readings: List<String>,
) : MoreInfoPresenter {
    override val domains = setOf(domain)
    override val padding = MoreInfoPadding.CONTENT
    override val recheckOnUpdate = true

    override fun handOff(entityId: String, state: EntityState?): String? {
        MoreInfoRoute.customUi(state)?.let { return it }
        state ?: return null
        val raw = state.attributes["supported_features"]
        if (raw != null && (raw !is Number || raw.toDouble() != raw.toInt().toDouble() || raw.toInt() and supported.inv() != 0)) {
            return MoreInfoRoute.haDialog(state.domain, state)
        }
        for (key in readings) {
            val value = state.attributes[key] ?: continue
            if (value !is Number || !value.toDouble().isFinite()) return MoreInfoRoute.haDialog(state.domain, state)
        }
        return if (supportsDialog(state)) null else MoreInfoRoute.haDialog(state.domain, state)
    }

    protected fun validModes(modes: Any?): Boolean = when (modes) {
        null -> true
        is List<*> -> modes.all { it is String }
        is JSONArray -> (0 until modes.length()).all { modes.opt(it) is String }
        else -> false
    }

    protected abstract fun supportsDialog(state: EntityState): Boolean
    protected abstract fun column(ctx: VitroCardContext, entityId: String): MoreInfoDialColumn

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = column(host.ctx, entityId)
        view.unclipBody(host.body)
        MoreInfoFlex.mount(host, view)
        return view
    }
}

internal fun EntityState.reading(key: String): Double? = (attributes[key] as? Number)?.toDouble()
