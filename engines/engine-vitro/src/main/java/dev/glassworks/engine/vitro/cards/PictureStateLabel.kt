/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.directionMark
import org.json.JSONObject

/** What hui-state-label-element writes (frontend 20261125.6), and what its warning says. */
internal object StateLabelText {
    /** `!(attribute in stateObj.attributes)`, for a state label with an `attribute`. */
    fun attributeMissing(el: PictureElement, s: EntityState): Boolean =
        el.raw.text("attribute").orEmpty().let { it.isNotEmpty() && !s.attributes.containsKey(it) }

    /** An attribute as the label's template writes it: nothing for null, a list's items one after another. */
    private fun attributeText(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is List<*> -> v.joinToString("") { attributeText(it) }
        is Double -> if (v == kotlin.math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    /**
     * A `state-label`'s text: `prefix`, the state (`formatEntityState`, not a tile's "65%") or the `attribute` as it
     * is, `suffix`; `…` until HA has answered for the entity.
     */
    fun of(el: PictureElement, s: EntityState?): String {
        val attr = el.raw.text("attribute").orEmpty()
        val value = when {
            s == null -> "…"
            attr.isNotEmpty() -> attributeText(s.attributes[attr])
            else -> s.plainState()
        }
        return "${el.prefix}$value${el.suffix}"
    }

    /** What HA's warning says, which a screen reader reads: the entity is missing, or the attribute is. */
    fun warning(el: PictureElement, s: EntityState?): String =
        if (s == null) HaText.ui("ui.card.common.entity_not_found")
        else HaText.ui("ui.panel.lovelace.warning.attribute_not_found", "attribute" to el.raw.text("attribute").orEmpty(), "entity" to s.entityId)
}

/** hui-state-label-element: its [label], or HA's hui-warning-element (an alert outline of [iconPx]) in its place. */
internal class StateLabelView(ctx: VitroCardContext, style: ElementTextStyle, private val iconPx: Int) :
    FrameLayout(ctx.context) {
    private var icon: MdiIconView? = null
    val label: TextView = ElementLabel(ctx, style)
    private val rtl = style.rtl

    init {
        // A shadow falls past the label's box.
        clipChildren = style.shadow == null
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    /** The element's own description, which the warning's stands in for while it shows. */
    private var described: CharSequence? = null
    private var warning: String? = null

    override fun setContentDescription(description: CharSequence?) {
        described = description
        super.setContentDescription(warning ?: description)
    }

    private fun setWarning(text: String?) {
        warning = text
        super.setContentDescription(text ?: described)
    }

    fun show(text: String) {
        setWarning(null)
        // Android takes a paragraph's direction from its text, so the element's own `direction` is a mark before it.
        label.text = rtl?.let { directionMark(label, it, text) }?.let { it + text } ?: text
        label.visibility = VISIBLE
        icon?.visibility = GONE
    }

    fun warn(color: Int, text: String) {
        setWarning(text)
        val v = icon ?: MdiIconView(context).also {
            icon = it
            addView(it, LayoutParams(iconPx, iconPx))
        }
        v.setIcon("mdi:alert-outline", color)
        v.visibility = VISIBLE
        label.visibility = GONE
    }
}
