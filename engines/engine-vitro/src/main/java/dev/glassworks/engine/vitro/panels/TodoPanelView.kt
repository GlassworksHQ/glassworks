/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.TodoFeature
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.CompatReport
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.BottomCover
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.RoomyScrollView
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.applySidebarInset
import dev.glassworks.engine.vitro.ui.headerText
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.sidebarSafeSides
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import dev.glassworks.web.HaPageStorage
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

/** ha-panel-todo. The picker can change without replacing the live card, its draft or its open editor. */
internal class TodoPanelView(
    private val ctx: VitroCardContext,
    private val route: TodoRoute,
    private val frontend: (String) -> Unit,
    private val moved: (String) -> Unit,
    private val restored: Restored? = null,
) : NativePanelView(ctx) {
    internal class Restored(val selected: String?, val drafts: Map<String, String>, val typed: Typed?, val scrollY: Int, val listScrollY: Int)

    override val sidebarPath = "todo"
    override val pageName get() = HaText.ui("panel.todo")
    private val theme = ctx.theme
    private val modern = HaRelease.has(HaChange.TODO_LIST_ROWS, ctx.haConfig())
    private val title = HaText.ui("panel.todo")
    private val createLabel = T("vitro.todo.create_list")
    private val admin get() = ctx.haUser().optBoolean("is_admin")
    private var selected: String? = null
    private var initialized = false
    private var choices = emptyList<TodoChoice>()
    private var card: TodoListCardView? = null
    internal var report = CompatReport(emptyList())
        private set
    private val drafts = mutableMapOf<String, String>()
    private var restoredTyped: Typed? = restored?.typed
    private var restoredScrollY: Int = restored?.scrollY ?: 0
    private val scrollRestore = PanelScrollRestore()
    private val listScrollRestore = PanelScrollRestore()
    private val popup = HaDropdownPopup()
    private var stopWatching: (() -> Unit)? = null
    private var release: (() -> Unit)? = null
    private var followed = emptySet<String>()

    /** Home Assistant's to-do lists while the store has only a dashboard's entities, null until it answers. */
    private var discovered: Set<String>? = null

    /** The store's lists that weren't in that answer, until Home Assistant sends them again. */
    private var gone = emptyMap<String, EntityState>()

    /** The moment `get_states` is asked: the connection, the entities registered, and [haStarted]. */
    private class Asked(val epoch: Long, val registered: Set<String>, var started: Boolean)

    /** The latest question, and the one [discovered] answers. */
    private var asked: Asked? = null
    private var heard: Asked? = null
    private var asking = false
    private var generation = 0
    private val refresh = Runnable { if (isAttachedToWindow && !leaving) update() }
    private val again = Runnable { discoverAgain() }
    private val timeout = Runnable { if (!initialized && isAttachedToWindow) handOff(originalPath()) }
    override val isLoading get() = !initialized || card?.receivedItems == false

    private val bar = MirrorLinearLayout(context)
    private val lead: FrameLayout = iconButton("mdi:menu", HaText.ui("ui.sidebar.sidebar_toggle")) {
        (parent as? VitroView)?.sidebar?.toggle(byCard = true) ?: handOff()
    }
    private val heading = label(title, PageSize.XL, theme.headerText(panel = true), ctx.pageWeight(PageWeight.NORMAL))
    private val pickerName = label("", PageSize.L, theme.color("ha-color-on-primary-loud"), ctx.pageWeight(PageWeight.MEDIUM))
    private val picker = TwoPanePicker(ctx, heading, pickerName)
    private val pane = LinearLayout(context).apply { orientation = VERTICAL }
    private val lists = LinearLayout(context).apply { orientation = VERTICAL }
    private val listScroll = RoomyScrollView(context)
    private val column = FrameLayout(context)
    private val scroll = RoomyScrollView(context)
    private val add: HaButton = plusButton(HaText.ui("ui.panel.lovelace.cards.todo-list.add_item"), large = true) { addItem() }
    private var safe = SafeArea.NONE
    private var cover: Rect? = null
    private var lifted = 0

    init {
        orientation = VERTICAL
        isClickable = true
        VitroAccess.notAControl(this)
        setBackgroundColor(theme.backgroundColor)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.background = PanelBarSurface(ctx)
        bar.addView(lead, LayoutParams(px(48), px(48)))
        bar.addView(heading, LayoutParams(0, MATCH_PARENT, 1f))
        picker.setOnClickListener { showPicker() }
        bar.addView(FrameLayout(context).apply {
            addView(picker, FrameLayout.LayoutParams(WRAP_CONTENT, px(40), Gravity.CENTER_VERTICAL or
                if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT))
        }, LayoutParams(0, MATCH_PARENT, 1f))
        bar.addView(iconButton("mdi:dots-vertical", HaText.ui("ui.common.menu")) { handOff() }, LayoutParams(px(48), px(48)))
        addView(bar, LayoutParams(MATCH_PARENT, px(56)))
        val body = MirrorLinearLayout(context)
        listScroll.addView(lists, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        pane.addView(listScroll, LayoutParams(MATCH_PARENT, 0, 1f))
        body.addView(pane, LayoutParams(px(250) - px(1), MATCH_PARENT))
        body.addView(View(context).apply { setBackgroundColor(theme.dividerColor) }, LayoutParams(px(1), MATCH_PARENT))
        column.setPadding(0, px(8), 0, px(78))
        scroll.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        body.addView(TwoPaneContent(ctx, add).apply {
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(add, FrameLayout.LayoutParams(WRAP_CONTENT, px(48), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = px(16)
                bottomMargin = px(16)
            })
        }, LayoutParams(0, MATCH_PARENT, 1f))
        add.visibility = GONE
        addView(body, LayoutParams(MATCH_PARENT, 0, 1f))
        restored?.let {
            drafts.putAll(it.drafts)
            listScrollRestore.restore(listScroll, it.listScrollY)
        }
        rebuildPicker()
    }

    private fun px(css: Int) = ctx.px(css.toFloat())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val wide = width > px(750)
        val (left, right) = sidebarSafeSides(safe)
        bar.setPadding(left + px(12), safe.top, right + px(12), 0)
        bar.layoutParams.height = px(56) + safe.top
        heading.visibility = if (wide) VISIBLE else GONE
        val trigger = bar.getChildAt(2)
        trigger.visibility = if (wide) GONE else VISIBLE
        (if (wide) heading else trigger).insetPanelTitle(ctx, width + ((parent as? VitroView)?.sidebar?.inset ?: 0))
        pane.visibility = heading.visibility
        val body = getChildAt(1) as LinearLayout
        body.getChildAt(1).visibility = pane.visibility
        body.setPadding(left, 0, right, safe.bottom)
        val room = width - left - right - (if (wide) px(250) else 0)
        val margin = maxOf(px(8), (room - px(500)) / 2)
        column.setPadding(margin, px(8), margin, px(78))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val area = SafeArea.of(insets, this)
        if (safe != area) { safe = area; requestLayout() }
        return super.onApplyWindowInsets(insets)
    }

    override fun sidebar(owner: VitroView, docked: Boolean) {
        lead.visibility = if (docked) GONE else VISIBLE
        if (applySidebarInset(owner)) forceLayout()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        lifted = BottomCover.lift(add, cover, lifted)
    }

    override fun applyBottomCover(area: Rect?) {
        cover = area
        lifted = BottomCover.lift(add, area, lifted)
        scroll.endRoom.cover(area)
        listScroll.endRoom.cover(area)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val store = ctx.store
        val states = store.subscribeAny { ids -> if (ids.any { it.startsWith("todo.") }) ctx.main.post(refresh) }
        val display = store.subscribe(EntityStore.DISPLAY_KEY) { ctx.main.post(refresh); ctx.main.post(again) }
        val snapshot = store.subscribeSnapshot { ctx.main.post(refresh) }
        // Read on each connection, and again once Home Assistant has started.
        val config = ctx.watchConfig { ctx.main.post(refresh); ctx.main.post(again) }
        stopWatching = { states(); display(); snapshot(); config() }
        update()
        if (!initialized) ctx.main.postDelayed(timeout, 5000L)
        if (!store.answeredAll) discover()
    }

    /**
     * A scoped dashboard has only part of hass.states, and the page can open before the entity registry is in, which
     * leaves out a list without a registry entry anyway. The registry was asked for first, so it's in with this answer.
     */
    private fun discover() {
        val store = ctx.store
        val gen = ++generation
        val question = Asked(ctx.haConnectionEpoch(), HaDisplay.registry.keys, haStarted())
        asked = question
        asking = true
        ctx.callWs(JSONObject().put("type", "get_states")) { ok, result, error ->
            val ids = if (ok && result is JSONArray) stateIds(result, "todo.") else null
            ctx.main.post {
                if (gen != generation) return@post
                asking = false
                if (store.answeredAll) asked = null
                if (leaving || store.answeredAll) return@post
                val unconfirmed = !complete() && selected !in discovered.orEmpty()
                if (ids != null) {
                    discovered = ids
                    heard = question
                    // The open list may only not be loaded yet while Home Assistant starts.
                    gone = store.orderedIds().filter { it.startsWith("todo.") && it !in ids && (question.started || it != selected) }
                        .mapNotNull { store[it] }.associateBy { it.entityId }
                }
                // A linked list can still come by itself, and a new connection asks again: [timeout] waits for both.
                val lost = if (ids == null) !initialized && route.entity == null && !AskWhenBack.isLost(error)
                    // As HA's page, which keeps a list that goes away while it's open.
                    else unconfirmed && gone.keys.any { it == selected }
                if (lost) handOff(if (selected == route.entity) originalPath() else path()) else update()
                discoverAgain()
            }
        }
    }

    /** While Home Assistant starts, `get_states` leaves out what isn't loaded yet. Its config may not be in either. */
    private fun haStarted() = ctx.haConfig().optString("state") == "RUNNING"

    /** Whether the lists known are all of them, and not only those a starting Home Assistant has so far. */
    private fun complete() = if (ctx.store.answeredAll) haStarted() else heard?.started == true

    /** Lists come and go with a new connection, a start and the registry. One without an entry has no event of its own. */
    private fun discoverAgain() {
        val last = asked ?: return
        if (leaving) return
        // Asked before this connection's config was in, by the last one's.
        if (!haStarted()) { last.started = false; return }
        if (last.epoch != ctx.haConnectionEpoch() || !asking && (!last.started || last.registered != HaDisplay.registry.keys)) discover()
    }

    override fun stop() {
        generation++
        discovered = null
        asked = null
        heard = null
        asking = false
        stopWatching?.invoke()
        stopWatching = null
        release?.invoke()
        release = null
        followed = emptySet()
        popup.dismiss()
        scrollRestore.cancel()
        listScrollRestore.cancel()
        ctx.main.removeCallbacks(refresh)
        ctx.main.removeCallbacks(again)
        ctx.main.removeCallbacks(timeout)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun accessChanged(allowed: Boolean) {
        if (!allowed) handOff() else rebuildPicker()
    }

    override fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? {
        if (leaving) return null
        if (!initialized) return TodoPanelView(ctx, route, frontend, moved, restored)
        val savedDrafts = HashMap(drafts)
        val scrollY = scrollRestore.target(scroll)
        val typed = restoredTyped ?: captureTyped(scrollY)
        return TodoPanelView(ctx, route, frontend, moved, Restored(selected, savedDrafts, typed, scrollY, listScrollRestore.target(listScroll)))
    }

    private fun captureTyped(scrollY: Int): Typed? {
        val typed = card?.typed() ?: return null
        if (typed.focused < 0) return typed
        val focused = card?.findFocus()
        return if (focused != null && isVisibleInScroll(scroll, focused, scrollY)) typed else typed.textOnly()
    }

    private fun originalPath() = path(route.entity) + if (route.add) (if (route.entity == null) "?" else "&") + "add_item=true" else ""
    private fun path(id: String? = selected) = id?.let { "/todo?entity_id=$it" } ?: "/todo"

    private fun handOff(url: String = path()) {
        if (leaving) return
        leaving = true
        frontend(url)
    }

    /** A dashboard may have subscribed to just its own entities. Borrow the rest of this domain until detach. */
    private fun update() {
        val store = ctx.store
        val ids = HaDisplay.registry.keys.filterTo(discovered.orEmpty().toMutableSet()) { it.startsWith("todo.") }
        route.entity?.let(ids::add)
        if (ids != followed) {
            val before = release
            followed = ids
            release = if (ids.isEmpty()) null else ctx.session.followWhile(ids)
            before?.invoke()
        }
        val old = if (store.answeredAll) emptyMap() else gone
        fun current(id: String) = store[id]?.takeIf { it !== old[id] }
        val next = ctx.todoChoices(old)
        if (choices != next) {
            choices = next
            rebuildPicker()
        }
        if (!initialized || (selected == null && choices.isNotEmpty())) {
            val initial = !initialized
            // Which list comes first takes them all. A linked one is known.
            if (route.entity == null && !store.answeredAll && discovered == null) return
            if (ids.any { !store.isAnswered(it) }) return
            if (route.entity != null && current(route.entity) == null) {
                post { if (isAttachedToWindow) handOff(originalPath()) }
                return
            }
            // A list to add to can still come: [timeout] waits for it.
            if (route.entity == null && route.add && restored == null && choices.isEmpty() && !complete()) return
            val remembered = ctx.pageStorage()?.optString(SELECTED)?.trim('"')?.takeIf { it.startsWith("todo.") && current(it) != null }
            val restoredId = restored?.selected?.takeIf { current(it) != null }
            val first = restoredId ?: route.entity ?: remembered ?: choices.firstOrNull()?.id
            // HA's page then looks for a list that takes items, and says which one doesn't or that there's none.
            if (initial && route.add && restored == null && !takesItems(first) && HaRelease.has(HaChange.TODO_ADD_FINDS_LIST, ctx.haConfig())) {
                post { if (isAttachedToWindow) handOff(originalPath()) }
                return
            }
            open(first, notifyMoved = restored == null)
            if (initial && route.add && restored == null) post {
                if (isAttachedToWindow && !leaving && add.visibility == VISIBLE && add.isEnabled) addItem()
            }
        } else updateTitle()
    }

    /** The page's first list, or the one tapped: one tapped before Home Assistant has answered stays. */
    private fun open(id: String?, notifyMoved: Boolean = true) {
        initialized = true
        ctx.main.removeCallbacks(timeout)
        select(id, notifyMoved)
    }

    private fun select(id: String?, notifyMoved: Boolean = true) {
        val old = selected
        if (old != null && old == id) return
        if (old != null) drafts[old] = card?.draft.orEmpty()
        selected = id
        column.removeAllViews()
        val typedToRestore = restoredTyped.also { restoredTyped = null }
        val scrollToRestore = restoredScrollY.also { restoredScrollY = 0 }
        card = id?.let {
            val raw = JSONObject().put("type", "todo-list").put("entity", it)
            val config = LovelaceParser.parseCard(raw)
            report = CompatChecker.checkPanelCard(sidebarPath, config)
            if (report.islands.isNotEmpty()) {
                post { if (isAttachedToWindow && selected == id) handOff() }
                return
            }
            TodoListCardView(ctx, config).apply {
                column.addView(this, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (typedToRestore != null && id == restored?.selected) {
                    putBack(typedToRestore)
                } else drafts.remove(it)?.let { text -> draft = text }
            }
        }
        if (scrollToRestore > 0) scrollRestore.restore(scroll, scrollToRestore) else {
            scrollRestore.cancel()
            scroll.scrollTo(0, 0)
        }
        updateTitle()
        rebuildPicker()
        if (id != null && notifyMoved) HaPageStorage.changeLater(context, ctx.haBase, SELECTED, JSONObject.quote(id), ctx.session.pageContext)
        if (notifyMoved) post { if (isAttachedToWindow && !leaving && selected == id) moved(path()) }
    }

    private fun updateTitle() {
        val state = selected?.let { ctx.store[it] }
        val text = state?.let { ctx.todoName(it) } ?: selected.orEmpty()
        pickerName.text = text
        VitroAccess.role(picker, A11yRole.BUTTON, text.ifEmpty { title })
        add.visibility = if (takesItems(selected)) VISIBLE else GONE
        add.isEnabled = state?.isUnavailable == false
        add.alpha = if (add.isEnabled) 1f else .5f
    }

    private fun takesItems(id: String?): Boolean {
        val features = (id?.let { ctx.store[it] }?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        return features and TodoFeature.CREATE != 0
    }

    private fun addItem() {
        if (add.isEnabled && card?.editDialog == null && card?.openCreateDialog() != true) handOff(path() + "&add_item=true")
    }

    private fun showPicker() {
        val options = choices.map { it.id to it.name }.toMutableList()
        if (admin) options.add("" to createLabel)
        if (options.isEmpty()) return handOff()
        popup.options(picker, theme, options, selected, icon = { id ->
            if (id.isEmpty()) "mdi:plus" else choices.firstOrNull { it.id == id }?.icon
        }) { id -> if (id.isEmpty()) handOff() else open(id) }
    }

    private fun rebuildPicker() {
        popup.dismiss()
        lists.removeAllViews()
        for (choice in choices) lists.addView(row(choice), LayoutParams(MATCH_PARENT, if (modern) px(48) else px(40)))
        if (pane.childCount > 1) pane.removeViewAt(1)
        if (!admin) return
        val create = if (modern) plusButton(createLabel, false) { handOff() } else row(TodoChoice("", createLabel, "mdi:plus"))
        pane.addView(create, LayoutParams(if (modern) WRAP_CONTENT else MATCH_PARENT, px(if (modern) 40 else 48)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = if (modern) px(8) else 0
            bottomMargin = px(if (modern) 16 else 8)
        })
    }

    private fun row(choice: TodoChoice) = MirrorLinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        val current = selected == choice.id
        isSelected = current
        setPadding(px(16), 0, px(16), 0)
        if (current) setBackgroundColor(theme.color("ha-color-fill-primary-quiet-resting"))
        val ink = if (current) theme.primaryColor else theme.primaryTextColor
        // December's ha-row-item inherits the text color. Earlier ha-dropdown-item icons have their own ink.
        val iconInk = when {
            current || modern -> ink
            choice.id.isEmpty() -> theme.secondaryTextColor
            else -> theme.color("ha-color-on-neutral-normal")
        }
        addView(icon(choice.icon, iconInk), LayoutParams(px(24), px(24)))
        addView(label(choice.name, PageSize.M, ink, Inter.REGULAR), LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = px(if (modern) 16 else 10)
        })
        VitroAccess.role(this, A11yRole.BUTTON, choice.name)
        setOnClickListener { if (choice.id.isEmpty()) handOff() else open(choice.id) }
    }

    private fun label(value: String, size: PageSize, ink: Int, weight: Int) = cssText(ctx, ctx.pageSize(size), ink, weight).apply {
        text = value
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        (this as? GeckoCutText)?.pageParagraph = true
        gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
    }

    private fun icon(name: String, ink: Int) = MdiIconView(context).apply { setIcon(name, ink) }

    private fun iconButton(name: String, words: String, action: () -> Unit) = FrameLayout(context).apply {
        addView(icon(name, theme.headerText(panel = true)), FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        VitroAccess.role(this, A11yRole.BUTTON, words)
        setOnClickListener { action() }
    }

    private fun plusButton(words: String, large: Boolean, action: () -> Unit): HaButton =
        HaButton(ctx, accent = large, filled = !large, labelSize = ctx.pageSize(if (large) PageSize.L else PageSize.M)).apply {
            setLabel(words)
            setStartIcon("mdi:plus")
            VitroAccess.role(this, A11yRole.BUTTON, words)
            setOnClickListener { action() }
        }

    private companion object {
        const val SELECTED = "selectedTodoEntity"
    }
}
