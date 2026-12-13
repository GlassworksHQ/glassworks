/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import java.util.Locale
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

/** ha-filter-entity-types: the search stays above a separately scrolling, controlled list. */
internal class TypeFilterView(
    private val ctx: VitroCardContext,
    private val selected: List<String>,
    private val restored: State,
    private val resolvedClasses: Map<String, Set<String>>?,
    disabled: Boolean,
    private val worker: Executor,
    private val onUnavailable: () -> Unit,
    private val onChange: (List<String>) -> Unit,
) : LinearLayout(ctx.context) {
    data class State(
        val expanded: Set<String>, val search: String = "", val focused: Boolean = false,
        val first: Int = 0, val top: Int = 0, val types: RecorderTypes? = null,
    ) {
        companion object {
            fun open(keys: List<String>) = State(keys.filter { '/' in it }.map { it.substringBefore('/') }.toSet())
        }
    }

    private val theme = ctx.theme
    private val expanded = restored.expanded.toMutableSet()
    private val search = EditText(context)
    private val list = ListView(context)

    var disabled: Boolean = disabled
        set(value) {
            if (field == value) return
            field = value
            for (i in 0 until list.childCount) (list.getChildAt(i) as? ViewGroup)?.let(::applyEnabled)
        }

    private fun applyEnabled(row: ViewGroup) {
        row.isEnabled = !disabled
        row.alpha = if (disabled) SourcesPaneView.DISABLED_ALPHA else 1f
        for (i in 0 until row.childCount) row.getChildAt(i).isEnabled = !disabled
    }

    private val progress = HaSpinner(ctx, 32f)
    private var types = restored.types
    private var rows = emptyList<RecorderTypes.Row>()
    val state get() = State(expanded.toSet(), search.text.toString(), search.hasFocus(), list.firstVisiblePosition,
        list.getChildAt(0)?.top ?: 0, types)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = !this@TypeFilterView.disabled
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = option(rows[position])
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        val field = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(9f), 0, ctx.px(9f), 0)
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp * 8
                setColor(theme.cardBackgroundColor)
                setStroke(ctx.px(1f).coerceAtLeast(1), theme.dividerColor)
            }
        }
        field.addView(icon("mdi:magnify"), LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginEnd = ctx.px(4f) })
        val clear = icon("mdi:close", theme.secondaryTextColor).apply {
            contentDescription = HaText.ui("ui.common.clear")
            glyphPx = 18f * ctx.dp
            visibility = if (restored.search.isEmpty()) GONE else VISIBLE
            setOnClickListener {
                search.text.clear()
                search.requestFocus()
            }
        }
        search.apply {
            background = null
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            textSize = 14f
            typeface = VitroFonts.typeface(context, Inter.REGULAR, 14f)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, focused ->
                (field.background as GradientDrawable).setStroke(ctx.px(1f).coerceAtLeast(1),
                    if (focused) theme.primaryColor else theme.dividerColor)
            }
            setHintTextColor(theme.disabledTextColor)
            setTextColor(theme.primaryTextColor)
            hint = HaText.ui("ui.common.search")
            setText(restored.search)
            setSelection(length())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    clear.visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
                    refresh()
                    list.setSelection(0)
                }
            })
        }
        field.addView(search, LayoutParams(0, MATCH_PARENT, 1f))
        field.addView(clear, LayoutParams(ctx.px(24f), MATCH_PARENT))
        addView(field, LayoutParams(MATCH_PARENT, ctx.px(40f)).apply {
            setMargins(ctx.px(8f), ctx.px(4f), ctx.px(8f), 0)
        })
        list.divider = null
        list.dividerHeight = 0
        list.isNestedScrollingEnabled = true
        list.adapter = adapter
        list.contentDescription = HaText.ui("ui.components.filter-entity-types.caption")
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(progress, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        if (restored.focused) search.requestFocus()
    }

    private var generation = 0
    private var active = false
    private var checking = false

    fun stop() {
        active = false
        checking = false
        generation++
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        active = true
        if (types != null) {
            refresh()
            list.setSelectionFromTop(restored.first, restored.top)
            return
        }
        val gen = generation
        val language = HaLocale.current.language.ifEmpty { "en" }
        val requests = buildList {
            for (category in listOf("title", "entity_component")) {
                add(JSONObject().put("type", "frontend/get_translations").put("language", language).put("category", category))
            }
            if (resolvedClasses == null) add(JSONObject().put("type", "get_states"))
        }
        val results = arrayOfNulls<Any>(requests.size)
        var remaining = requests.size
        requests.forEachIndexed { index, request ->
            ctx.callWs(request) { ok, result, _ ->
                ctx.main.post {
                    if (generation != gen) return@post
                    if (ok) results[index] = result
                    if (--remaining != 0) return@post
                    fun resources(i: Int) = (results[i] as? JSONObject)?.optJSONObject("resources")
                    val titles = resources(0) ?: return@post onUnavailable()
                    val components = resources(1) ?: return@post onUnavailable()
                    val states = results.getOrNull(2) as? JSONArray
                    if (resolvedClasses == null && states == null) return@post onUnavailable()
                    worker.execute {
                        val classes = resolvedClasses ?: RecorderTypes.classesOf(checkNotNull(states))
                        val catalog = RecorderTypes(classes, Locale.forLanguageTag(language), titles, components)
                        ctx.main.post publish@{
                            if (generation != gen) return@publish
                            types = catalog
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun choose(key: String) {
        val previous = types ?: return
        if (checking || !active || disabled || !isAttachedToWindow) return
        if ('/' !in key) return onChange(previous.toggle(selected, key))
        // A dashboard watches only its own entities. Recheck the complete sibling set before
        // promoting children to a domain or expanding a selected domain into its remaining classes.
        checking = true
        val gen = generation
        ctx.callWs(JSONObject().put("type", "get_states")) { ok, states, _ ->
            ctx.main.post {
                if (generation != gen) return@post
                if (!ok || states !is JSONArray) {
                    checking = false
                    return@post onUnavailable()
                }
                worker.execute {
                    val current = previous.refreshed(states)
                    ctx.main.post publish@{
                        if (generation != gen) return@publish
                        checking = false
                        types = current
                        refresh()
                        if (!disabled && current.hasClass(key)) onChange(current.toggle(selected, key))
                    }
                }
            }
        }
    }

    private fun refresh() {
        progress.visibility = if (types == null) VISIBLE else GONE
        rows = types?.rows(search.text.toString(), expanded) { key ->
            val domain = key.substringBefore('/')
            val dc = key.substringAfter('/', "")
            when (dc) {
                "" -> domain
                "none" -> HaText.ui("ui.components.filter-entity-types.no_device_class")
                else -> HaDisplay.deviceClassName(domain, dc) ?: dc
            }
        }.orEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun icon(name: String, color: Int = theme.primaryTextColor) = MdiIconView(context).apply { setIcon(name, color) }

    private fun option(item: RecorderTypes.Row): View {
        val key = item.key
        val domain = key.substringBefore('/')
        val dc = key.substringAfter('/', "")
        val checked = domain in selected || key in selected
        val mixed = dc.isEmpty() && !checked && selected.any { it.startsWith("$domain/") }
        val row = if (dc.isEmpty()) LinearLayout(context) else TreeRow(ctx, item.last)
        row.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(ctx.px(if (dc.isEmpty()) 16f else 48f), 0, ctx.px(16f), 0)
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH_PARENT, ctx.px(48f))
            tag = key
            contentDescription = item.label
            val partial = if (mixed) HaText.ui("ui.components.list-item-option.partly_selected") else null
            VitroAccess.role(this, A11yRole.CHECKBOX, stateDescription = partial) { checked }
            setOnClickListener { if (isAttachedToWindow) choose(key) }
        }
        val symbol = when {
            dc == "none" -> "mdi:shape"
            key == "sensor/battery" -> "mdi:battery"
            else -> MdiIcons.resolveIconName(null, EntityState("$domain.option", if (domain == "binary_sensor") "on" else "",
                if (dc.isEmpty()) emptyMap() else mapOf("device_class" to dc)))
        }
        row.addView(icon(symbol), LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = ctx.px(16f) })
        row.addView(cssText(ctx, 14f, theme.primaryTextColor).apply {
            text = item.label
            maxLines = 1
            lineBox(ctx, this, 14f, 1.6f)
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        if (item.expandable) {
            val arrow = icon(if (item.expanded) "mdi:chevron-up" else "mdi:chevron-down")
            arrow.contentDescription = if (item.expanded) HaText.ui("ui.components.filter-entity-types.collapse")
                else HaText.ui("ui.components.filter-entity-types.expand")
            arrow.setPadding(ctx.px(4f), ctx.px(4f), ctx.px(4f), ctx.px(4f))
            arrow.setOnClickListener {
                if (disabled) return@setOnClickListener
                if (!expanded.remove(domain)) expanded.add(domain)
                refresh()
            }
            row.addView(arrow, LayoutParams(ctx.px(32f), ctx.px(32f)).apply { marginEnd = ctx.px(16f) })
        }
        row.addView(checkbox(checked, mixed), LayoutParams(ctx.px(20f), ctx.px(20f)))
        applyEnabled(row)
        return row
    }

    /** ha-list-item-option's ha-checkbox, with the same 20 px box as ha-check-list-item. */
    private fun checkbox(checked: Boolean, mixed: Boolean) = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = 4f * ctx.dp
            if (checked || mixed) setColor(theme.primaryColor) else setStroke(ctx.px(2f), theme.disabledTextColor)
        }
        if (checked || mixed) {
            addView(icon(if (mixed) "mdi:minus" else "mdi:check-bold", android.graphics.Color.WHITE),
                FrameLayout.LayoutParams(ctx.px(14f), ctx.px(14f), Gravity.CENTER))
        }
    }
}
