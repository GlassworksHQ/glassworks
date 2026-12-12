/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

/** HA's Source and Sound mode buttons. Up to four items use a dropdown, longer lists a searchable, unsorted picker. */
internal class MediaChoices(private val host: MoreInfoHost, private val id: String) {
    private val ctx = host.ctx
    private var popup: PopupMenu? = null

    private fun options(s: EntityState, attribute: String) =
        (s.attributes[attribute + "_list"] as? List<*>)?.filterIsInstance<String>().orEmpty()

    fun open(anchor: View, attribute: String, feature: Int) {
        val s = ctx.store[id] ?: return
        val items = options(s, attribute)
        if (items.isEmpty()) return
        val labels = items.map { HaDisplay.attributeLabel(s, attribute, it) ?: it }
        val selected = s.attributes[attribute] as? String
        fun pick(index: Int) {
            val value = items.getOrNull(index) ?: return
            val live = ctx.store[id] ?: return
            if (host.isDismissed || live.state == "unavailable" || !live.supports(feature)) return
            if (value.isEmpty() || value == live.attributes[attribute] || value !in options(live, attribute)) return
            val data = JSONObject().put("entity_id", id).put(attribute, value)
            ctx.callService("media_player", "select_$attribute", data, null)
        }
        if (items.size > 4) {
            picker(anchor.contentDescription.toString(), labels, items.indexOfFirst { it == selected }, ::pick)
            return
        }
        dismiss()
        val menu = PopupMenu(ctx.context, anchor)
        popup = menu
        labels.forEachIndexed { i, label ->
            menu.menu.add(0, i, i, label).apply {
                isCheckable = true
                isChecked = items[i] == selected
            }
        }
        menu.setOnMenuItemClickListener { item ->
            anchor.sheetGuarded("action") { pick(item.itemId) }
            true
        }
        menu.show()
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }

    private fun picker(title: String, labels: List<String>, selected: Int, pick: (Int) -> Unit) {
        val body = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
        }
        val filter = EditText(ctx.context).apply {
            hint = HaText.ui("ui.common.search")
            setTextColor(ctx.theme.primaryTextColor)
            setHintTextColor(ctx.theme.secondaryTextColor)
            setSingleLine()
        }
        body.addView(filter, MATCH_PARENT, WRAP_CONTENT)
        val rows = labels.mapIndexed { i, label ->
            cssLine(ctx, 16f, if (i == selected) ctx.theme.primaryColor else ctx.theme.primaryTextColor).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSelected = i == selected
                isFocusable = true
                text = label
                applyHaRipple(this, ctx.px(8f).toFloat(), ctx.theme.dark)
                setOnGuardedClick {
                    pick(i)
                    host.closeChild()
                }
                body.addView(this, MATCH_PARENT, ctx.px(48f))
            }
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s.toString().trim()
                for (row in rows) row.visibility = if (row.text.contains(query, ignoreCase = true)) View.VISIBLE else View.GONE
            }
        })
        host.showChild(MoreInfoChild(title, body))
    }
}
