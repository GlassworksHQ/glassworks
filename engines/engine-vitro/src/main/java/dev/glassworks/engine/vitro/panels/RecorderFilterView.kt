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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.borderNeutralQuiet
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.logbookUserBadge
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageFont
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FALLBACK_DOMAIN_ICONS
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.rtlByHand
import java.util.Locale
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

/** The controlled Sources lists. Only Type and Integrations have a search field above the rows. */
internal class RecorderFilterView(
    private val ctx: VitroCardContext,
    private val selected: List<String>,
    private val restored: State,
    private val resolvedClasses: Map<String, Set<String>>?,
    disabled: Boolean,
    private val worker: Executor,
    private val onUnavailable: () -> Unit,
    private val onChange: (List<String>) -> Unit,
) : LinearLayout(ctx.context) {
    enum class Kind(val caption: String) {
        TYPE("ui.components.filter-entity-types.caption"),
        INTEGRATIONS("ui.panel.config.integrations.caption"),
        CAUSES("ui.components.logbook.cause_filter.caption"),
    }

    data class State(
        val kind: Kind,
        val expanded: Set<String>, val search: String = "", val focused: Boolean = false,
        val first: Int = 0, val top: Int = 0, val options: RecorderOptions? = null,
    ) {
        companion object {
            fun open(kind: Kind, keys: List<String>, search: String) =
                State(kind, if (kind == Kind.TYPE) keys.filter { '/' in it }.map { it.substringBefore('/') }.toSet() else emptySet(), search)
        }
    }

    private val theme = ctx.theme
    private val bodySize = ctx.pageSize(PageSize.M)
    private val expanded = restored.expanded.toMutableSet()
    private val search = TypingField(context)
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
    private var options = restored.options
    private var rows = emptyList<RecorderOption>()
    val state get() = State(restored.kind, expanded.toSet(), search.text.toString(), search.hasFocus(), list.firstVisiblePosition,
        list.getChildAt(0)?.top ?: 0, options)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = !this@RecorderFilterView.disabled
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = option(rows[position])
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        if (restored.kind != Kind.CAUSES) addSearch()
        list.divider = null
        list.dividerHeight = 0
        list.isNestedScrollingEnabled = true
        list.adapter = adapter
        list.contentDescription = HaText.ui(restored.kind.caption)
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(progress, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, 0, 1f))
        if (restored.focused) search.requestFocus()
    }

    private fun addSearch() {
        val field = MirrorLinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(9f), 0, ctx.px(9f), 0)
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp * 8
                setColor(theme.plainCardColor)
                setStroke(ctx.px(1f).coerceAtLeast(1), borderNeutralQuiet(ctx))
            }
        }
        // ha-input-search centers 18px icons in the 40px field. Gecko rounds a half-pixel
        // inset right/down. LinearLayout and MdiIconView both floor it, so lead with the odd pixel.
        val fieldHeight = ctx.px(40f)
        val iconSize = ctx.px(18f)
        val clearWidth = ctx.px(24f)
        field.addView(icon("mdi:magnify"), LayoutParams(iconSize, iconSize).apply {
            topMargin = (fieldHeight - iconSize) % 2
            marginEnd = ctx.px(4f)
        })
        // ha-input gives its clear button the semantic text token, distinct from secondary-text-color.
        val clear = icon("mdi:close", inputSecondaryColor()).apply {
            contentDescription = HaText.ui("ui.common.clear")
            glyphPx = 18f * ctx.dp
            // The clear glyph keeps its fractional size. Round the inset, not the glyph.
            fun remainder(slot: Int) = (slot - glyphPx).toInt() % 2
            setPadding(remainder(clearWidth), remainder(fieldHeight), 0, 0)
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
            // Align the hint and typed value without adding direction marks to the query.
            if (rtlByHand(this)) gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            // Center the input line and its placeholder without Android's outer font padding.
            includeFontPadding = false
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
            pageFont(ctx, ctx.pageWeight(PageWeight.NORMAL))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, focused ->
                (field.background as GradientDrawable).setStroke(ctx.px(1f).coerceAtLeast(1),
                    if (focused) theme.primaryColor else borderNeutralQuiet(ctx))
            }
            setHintTextColor(theme.color("ha-color-neutral-60"))
            setTextColor(theme.primaryTextColor)
            hint = HaText.ui("ui.common.search")
            setText(restored.search)
            setSelection(length())
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    // Both HA filters bind the lowercased query back to the editor.
                    val text = s?.toString() ?: return
                    val lower = text.lowercase()
                    if (text != lower) {
                        s.replace(0, s.length, lower)
                        setSelection(s.length)
                        return
                    }
                    clear.visibility = if (s.isEmpty()) GONE else VISIBLE
                    refresh()
                    list.setSelection(0)
                }
            })
        }
        field.addView(search, LayoutParams(0, MATCH_PARENT, 1f))
        field.addView(clear, LayoutParams(clearWidth, MATCH_PARENT))
        addView(field, LayoutParams(MATCH_PARENT, fieldHeight).apply {
            setMargins(ctx.px(8f), ctx.px(4f), ctx.px(8f), 0)
        })
    }

    private val peopleWatches = mutableListOf<() -> Unit>()
    private var generation = 0
    private var active = false
    private var checking = false
    private var brands: HaBrandPictures? = null

    fun stop() {
        peopleWatches.forEach { it() }
        peopleWatches.clear()
        brands?.close()
        brands = null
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
        if (restored.kind == Kind.CAUSES) {
            followPeople()
            list.setSelectionFromTop(restored.first, restored.top)
            return
        }
        if (options != null) {
            refresh()
            list.setSelectionFromTop(restored.first, restored.top)
            return
        }
        val gen = generation
        val language = HaLocale.current.language.ifEmpty { "en" }
        val type = restored.kind == Kind.TYPE
        val requests = buildList {
            fun translations(category: String) = JSONObject().put("type", "frontend/get_translations")
                .put("language", language).put("category", category)
            add(translations("title"))
            if (type) {
                // HA loads English at startup. Its subsequent language load explicitly requests
                // component names outside config flows, while the title request stays unchanged.
                add(translations("entity_component").apply {
                    if (language != "en") put("config_flow", false)
                })
                if (resolvedClasses == null) add(JSONObject().put("type", "get_states"))
            } else add(JSONObject().put("type", "manifest/list"))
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
                    val locale = Locale.forLanguageTag(language)
                    val components = if (type) resources(1) ?: return@post onUnavailable() else null
                    val items = results.getOrNull(if (type) 2 else 1) as? JSONArray
                    if (items == null && (!type || resolvedClasses == null)) return@post onUnavailable()
                    worker.execute {
                        val catalog = if (type) {
                            val classes = resolvedClasses ?: RecorderTypes.classesOf(checkNotNull(items))
                            RecorderTypes(classes, locale, titles, components)
                        } else RecorderIntegrations(checkNotNull(items), titles, locale)
                        ctx.main.post publish@{
                            if (generation != gen) return@publish
                            options = catalog
                            refresh()
                        }
                    }
                }
            }
        }
    }

    // ha-filter-logbook-causes follows person states, never the administrator's user list.
    private fun followPeople() {
        val gen = generation
        fun update() {
            options = RecorderCauses(ctx.store.all().values, Locale.forLanguageTag(HaLocale.current.language))
            refresh()
        }
        fun watchMissing() {
            for (id in HaDisplay.registry.keys) if (id.startsWith("person.")) ctx.watchEntity(id)
        }
        peopleWatches += ctx.store.subscribeAny { ids ->
            if (ids.any { it.startsWith("person.") }) ctx.main.post { if (gen == generation) update() }
        }
        peopleWatches += ctx.store.subscribe(EntityStore.DISPLAY_KEY) {
            ctx.main.post { if (gen == generation) { watchMissing(); update() } }
        }
        watchMissing()
        update()
    }

    private fun choose(key: String) {
        val previous = options ?: return
        if (checking || !active || disabled || !isAttachedToWindow) return
        if (previous !is RecorderTypes || '/' !in key) return onChange(previous.toggle(selected, key))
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
                        options = current
                        refresh()
                        if (!disabled && current.hasClass(key)) onChange(current.toggle(selected, key))
                    }
                }
            }
        }
    }

    private fun refresh() {
        progress.visibility = if (options == null) VISIBLE else GONE
        rows = options?.rows(search.text.toString(), expanded).orEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun inputSecondaryColor(): Int = theme.color("ha-color-text-secondary")

    private fun icon(name: String, color: Int = theme.primaryTextColor) = MdiIconView(context).apply { setIcon(name, color) }

    /** ha-domain-icon with brand-fallback. An unavailable image still occupies the icon slot. */
    private fun integrationIcon(domain: String): View {
        val name = HaDisplay.domainIcon(EntityState("$domain.option", "", emptyMap()))
            ?: FALLBACK_DOMAIN_ICONS[domain]
        if (name != null) return icon(name)
        if (active && brands == null) {
            brands = HaBrandPictures(ctx) { adapter.notifyDataSetChanged() }.also { it.start() }
        }
        return brands?.icon(domain) ?: ImageView(context)
    }

    private fun option(item: RecorderOption): View {
        val key = item.key
        // A user/<id> cause is a flat key. Only Type has parent and child rows.
        val domain = if (restored.kind == Kind.TYPE) key.substringBefore('/') else key
        val dc = if (restored.kind == Kind.TYPE) key.substringAfter('/', "") else ""
        val checked = domain in selected || key in selected
        val mixed = restored.kind == Kind.TYPE && dc.isEmpty() && !checked && selected.any { it.startsWith("$domain/") }
        val row = if (dc.isEmpty()) MirrorLinearLayout(context) else TreeRow(ctx, item.last)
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
        val leading = when (restored.kind) {
            Kind.CAUSES -> when (key) {
                "automation" -> icon("mdi:robot")
                "script" -> icon("mdi:script-text")
                "integration" -> icon("mdi:puzzle")
                "other" -> icon("mdi:dots-horizontal")
                else -> logbookUserBadge(ctx, item.label, (options as RecorderCauses).picture(key), 10f)
            }
            Kind.INTEGRATIONS -> integrationIcon(domain)
            Kind.TYPE -> icon(when {
                dc == "none" -> "mdi:shape"
                key == "sensor/battery" -> "mdi:battery"
                else -> MdiIcons.resolveIconName(null, EntityState("$domain.option", if (domain == "binary_sensor") "on" else "",
                    if (dc.isEmpty()) emptyMap() else mapOf("device_class" to dc)))
            })
        }
        row.addView(leading, LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = ctx.px(16f) })
        row.addView(recorderText(ctx, bodySize, theme.primaryTextColor).apply {
            text = item.label
            maxLines = 1
            lineBox(ctx, this, bodySize, 1.6f)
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
        row.addView(HaCheckbox(ctx, checked, mixed), LayoutParams(ctx.px(20f), ctx.px(20f)))
        applyEnabled(row)
        return row
    }
}
