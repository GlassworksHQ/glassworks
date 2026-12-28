/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/**
 * The attribute values `ha-attribute-value` (the same on frontend 20260930.5, 20261028.8 and 20261125.5) shows in a way
 * Vitro doesn't: an object, or a list that holds one, is a block of YAML. The config doesn't say what an attribute holds,
 * so an entity card or an entities row that shows one as its view opens sends the view to HA's page. One on screen stays,
 * whatever its attribute turns into: nobody's view jumps while they look at it. An http(s) address is a link, which Vitro
 * draws ([dev.glassworks.engine.vitro.cards.AttributeLink]) but between a row's `prefix` and `suffix`.
 */
internal object AttributeValues {
    fun reason(view: ViewConfig, lookup: (String) -> EntityState?): String? {
        val shown = view.shownAttributes
        return if (shown.any { s -> lookup(s.entity)?.attributes?.get(s.name).let { isObject(it) || s.affixed && isLink(it) } }) T("vitro.fallback.attributeValue") else null
    }

    /** An attribute [name] of [entity] on show; [affixed]: between a row's `prefix` or `suffix`. */
    internal data class Shown(val entity: String, val name: String, val affixed: Boolean)

    /** The entity and attribute of every entity card and entities row in [view] that shows one through `ha-attribute-value`. */
    fun shownIn(view: ViewConfig): List<Shown> {
        val out = ArrayList<Shown>()
        fun row(r: EntityRowConfig) {
            r.inner?.let(::row)
            // With a `time_format` it's a time (hui-attribute-row), unless the value isn't one.
            val name = r.attribute
            if (r.rowType == "attribute" && name != null && r.timeFormat == null) out += Shown(r.entity, name, !r.prefix.isNullOrEmpty() || !r.suffix.isNullOrEmpty())
        }
        fun card(c: CardConfig) {
            val entity = c.entity
            val name = c.raw.text("attribute")
            if (c.type == "entity" && entity != null && name != null) out += Shown(entity, name, affixed = false)
            if (c.type == "entities") c.entities().forEach(::row)
            CardRouter.producedCards(c, perEntity = false).forEach { card(it.value) }
        }
        CardRouter.viewRoots(view).forEach { card(it.card) }
        return out
    }

    /** How many times [isLink] ran its [LINK] regex (tests and benchmarks). */
    @Volatile internal var linkRegexCalls = 0
        private set

    fun isLink(value: Any?): Boolean {
        if (value !is String) return false
        if (!value.startsWith("http:") && !value.startsWith("https:")) return false
        linkRegexCalls++
        return LINK.containsMatchIn(value)
    }

    fun isObject(value: Any?): Boolean = when (value) {
        is Map<*, *> -> true
        is List<*> -> value.any { it is Map<*, *> || it is List<*> }
        else -> false
    }

    /** `value.startsWith("http")` that `new URL` takes, of the http or https scheme. */
    private val LINK = Regex("""^https?:[/\\\\]*[^/\\\\?#\s]""")
}
