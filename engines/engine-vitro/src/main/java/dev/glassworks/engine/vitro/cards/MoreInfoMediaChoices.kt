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
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.search.FuseIndex
import dev.glassworks.engine.vitro.panels.search.FuseKey
import dev.glassworks.engine.vitro.panels.search.MultiTermSearch
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.Typed
import org.json.JSONObject

/** HA's Source and Sound mode buttons. Up to four items use a dropdown, longer lists a searchable, unsorted picker. */
internal class MediaChoices(private val host: MoreInfoHost, private val id: String) {
    private val ctx = host.ctx
    private val popup = HaDropdownPopup()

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
        val options = items.zip(labels(s, attribute, items))
        popup.options(anchor, ctx.theme, options, s.attributes[attribute] as? String, HaDropdown.Placement.Start, pick = ::pick)
    }

    fun dismiss() = popup.dismiss()

    private fun picker(
        title: String,
        initial: EntityState,
        attribute: String,
        feature: Int,
        pick: (String) -> Unit,
        initialFilter: Typed? = null,
    ) {
        val body = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
        }
        val filter = TypingField(ctx.context).apply {
            hint = HaText.ui("ui.common.search")
            setTextColor(ctx.theme.primaryTextColor)
            setHintTextColor(ctx.theme.secondaryTextColor)
            setSingleLine()
        }
        body.addView(filter, MATCH_PARENT, WRAP_CONTENT)
        val choices = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(choices, MATCH_PARENT, WRAP_CONTENT)
        // ha-picker-combo-box's default keys. Media's computeAttributeItems supplies no secondary text.
        val keys = listOf(FuseKey("primary", 10.0), FuseKey("secondary", 7.0), FuseKey("id", 3.0))
        var ids = emptyList<String>()
        var names = emptyList<String>()
        var index: FuseIndex? = null
        fun applyFilter() {
            val query = filter.text.toString().trim()
            // Match each term as HA does, then keep the player's order by filtering rows in place.
            val matches = if (query.isEmpty()) null else {
                val current = index ?: FuseIndex(keys, ids.mapIndexed { i, id ->
                    mapOf("id" to id, "primary" to names[i])
                }).also { index = it }
                MultiTermSearch.sorted(current, query) { ids[it] }.toSet()
            }
            for (i in 0 until choices.childCount) {
                choices.getChildAt(i).visibility = if (matches == null || i in matches) View.VISIBLE else View.GONE
            }
        }
        fun newRow(value: String) = cssLine(ctx, 16f, ctx.theme.primaryTextColor).apply {
            tag = value
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isFocusable = true
            applyHaRipple(this, ctx.px(8f).toFloat(), ctx.theme.dark)
            setOnGuardedClick {
                pick(value)
                host.closeChild()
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
            val translated = labels(state, attribute, items)
            if (items != ids || translated != names) {
                ids = items
                names = translated
                index = null
            }
            // Keep unchanged rows attached through playback and selection updates. Key by
            // the raw service value since distinct values can have the same translated label.
            translated.forEachIndexed { i, label ->
                val value = items[i]
                val old = (i until choices.childCount).firstOrNull { choices.getChildAt(it).tag == value }
                val row = if (old == null) newRow(value) else choices.getChildAt(old) as TextView
                if (old != i) {
                    if (old != null) choices.removeViewAt(old)
                    choices.addView(row, i, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(48f)))
                }
                if (!label.contentEquals(row.text)) row.text = label
                val selected = value == state.attributes[attribute]
                if (row.isSelected != selected) {
                    row.isSelected = selected
                    row.setTextColor(if (selected) ctx.theme.primaryColor else ctx.theme.primaryTextColor)
                }
            }
            // A removed option won't receive the gesture's final up event.
            for (i in choices.childCount - 1 downTo items.size) {
                choices.getChildAt(i).isPressed = false
                choices.removeViewAt(i)
            }
            applyFilter()
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = applyFilter()
        })
        bind(initial)
        initialFilter?.putIn(listOf(filter)) { et, text -> et.setText(text) }
        applyFilter()
        host.showChild(MoreInfoChild(
            title,
            body,
            bind = ::bind,
            rebuild = {
                val saved = Typed.of(listOf(filter), unsent = filter.length() > 0)
                picker(title, ctx.store[id] ?: initial, attribute, feature, pick, saved)
            },
        ))
    }
}
