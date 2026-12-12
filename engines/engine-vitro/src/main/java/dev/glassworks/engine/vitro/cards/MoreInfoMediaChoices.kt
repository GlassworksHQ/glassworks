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
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

/** HA's Source and Sound mode buttons. Up to four items use a dropdown, longer lists a searchable, unsorted picker. */
internal class MediaChoices(private val host: MoreInfoHost, private val id: String) {
    private val ctx = host.ctx
    private var popup: PopupMenu? = null

    private fun options(s: EntityState, attribute: String) =
        (s.attributes[attribute + "_list"] as? List<*>)?.filterIsInstance<String>().orEmpty()

    private fun labels(s: EntityState, attribute: String, items: List<String>) =
        items.map { HaStateDisplay.attributeValue(s, attribute, it, ctx.haConfig()) }

    fun open(anchor: View, attribute: String, feature: Int) {
        val s = ctx.store[id] ?: return
        val items = options(s, attribute)
        if (items.isEmpty() && attribute != "source") return
        fun pick(value: String) {
            val live = ctx.store[id] ?: return
            if (host.isDismissed || live.state == "unavailable" || !live.supports(feature)) return
            if (value.isEmpty() || value == live.attributes[attribute] || value !in options(live, attribute)) return
            val data = JSONObject().put("entity_id", id).put(attribute, value)
            ctx.callService("media_player", "select_$attribute", data, null)
        }
        if (items.size > 4) {
            picker(anchor.contentDescription.toString(), s, attribute, feature, ::pick)
            return
        }
        dismiss()
        val menu = PopupMenu(ctx.context, anchor)
        popup = menu
        labels(s, attribute, items).forEachIndexed { i, label ->
            menu.menu.add(0, i, i, label).apply {
                isCheckable = true
                isChecked = items[i] == s.attributes[attribute]
            }
        }
        menu.setOnMenuItemClickListener { item ->
            anchor.sheetGuarded("action") { pick(items[item.itemId]) }
            true
        }
        menu.show()
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }

    private fun picker(title: String, initial: EntityState, attribute: String, feature: Int, pick: (String) -> Unit) {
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
        val choices = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(choices, MATCH_PARENT, WRAP_CONTENT)
        // Keep the query as HA refreshes the options. Shared fuzzy matching follows in #1986.
        fun applyFilter() {
            val query = filter.text.toString().trim()
            for (i in 0 until choices.childCount) {
                val row = choices.getChildAt(i) as android.widget.TextView
                row.visibility = if (row.text.contains(query, ignoreCase = true)) View.VISIBLE else View.GONE
            }
        }
        var previous: EntityState? = null
        fun bind(state: EntityState?) {
            if (state == null || state.state == "unavailable" || !state.supports(feature)) {
                host.closeChild()
                return
            }
            if (state === previous) return
            previous = state
            val items = options(state, attribute)
            // HA keys the control by usePicker. Crossing the threshold replaces it with the dropdown.
            if (items.size <= 4) {
                host.closeChild()
                return
            }
            choices.removeAllViews()
            labels(state, attribute, items).forEachIndexed { i, label ->
                val value = items[i]
                val current = value == state.attributes[attribute]
                cssLine(ctx, 16f, if (current) ctx.theme.primaryColor else ctx.theme.primaryTextColor).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    isSelected = current
                    isFocusable = true
                    text = label
                    applyHaRipple(this, ctx.px(8f).toFloat(), ctx.theme.dark)
                    setOnGuardedClick {
                        pick(value)
                        host.closeChild()
                    }
                    choices.addView(this, MATCH_PARENT, ctx.px(48f))
                }
            }
            applyFilter()
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = applyFilter()
        })
        bind(initial)
        host.showChild(MoreInfoChild(title, body, bind = ::bind))
    }
}
