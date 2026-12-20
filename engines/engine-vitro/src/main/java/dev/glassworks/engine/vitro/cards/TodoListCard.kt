/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl

/** One item of a `todo.*` list, as `todo/item/subscribe` sends it. */
/** [pending]: added here and not yet listed by Home Assistant (its [uid] is made up; a real one can look alike). */
/** [due]: a date (`2026-11-26`) or a date and time; [description] as HA keeps it. */
data class TodoItem(
    val uid: String,
    val summary: String,
    val completed: Boolean,
    val pending: Boolean = false,
    val due: String? = null,
    val description: String? = null,
)

/** Native HA `todo-list` card (`hui-todo-list-card`): live items, checkboxes, completed section and add row. */
class TodoListCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    /**
     * HA 2026.12's rows (`ha-list-item-option`, an `ha-row-item`): 12 px above and below, a 1.6 line height, the text
     * 24 px after the checkbox, and no 8 px padding around the list; before, `ha-check-list-item` rows of 40 px (21 px
     * lines) in an 8 px-padded `mwc-list`. Measured on HA's own render (the parity corpus' `todo-list`).
     */
    private val modern = HaRelease.has(HaChange.TODO_LIST_ROWS, ctx.haConfig())
    private val titleView = todoLabel(24f, ctx.theme.primaryTextColor)
    private val activeHeader = sectionHeader(HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items"), null)
    private val activeBox = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val completedDivider = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
    private val completedHeader = sectionHeader(HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items")) { anchor ->
        android.widget.PopupMenu(ctx.context, anchor).apply {
            menu.add(HaText.ui("ui.panel.lovelace.cards.todo-list.clear_items")).setOnMenuItemClickListener { clearCompleted(); true }
            show()
        }
    }
    private val completedBox = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val input = EditText(ctx.context)
    private var items: List<TodoItem> = emptyList()
    private var fetchGeneration = 0
    private val hideCompleted = config.raw.optBoolean("hide_completed", false)
    /** `hide_create: true` drops the add-item row (display-only dashboards). */
    private val hideCreate = config.raw.optBoolean("hide_create", false)
    private val addRow: LinearLayout
    private val plus: View

    /**
     * hui-todo-list-card's `unavailable`: the list is unavailable or unknown, and every control on it is disabled (the
     * add field and its button, each row and its checkbox, drawn at half opacity) until it's back.
     */
    private var unavailable = false

    /** The list's `supported_features` (CREATE 1, DELETE 2, UPDATE 4, MOVE 8): what HA offers on it. */
    private var features = 0
    private val sortMode = config.raw.optString("display_order", "none").ifEmpty { "none" }

    /**
     * hui-todo-list-card as measured in HA: the add field on top (a 56 px filled input with its + button, 16 px
     * in), then 48 px "Active" / "Completed" headers with their menus over 40 px rows with 20 px square
     * checkboxes, a divider between the sections, and no title unless the card sets one.
     */
    init {
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        // ha-card's `h1.card-header` (its `.header`): 24 px on a 1.2 line box, -0.012em, 20 / 16 / 24 around it; the
        // card's `.has-header` drops only ha-card's own top padding (parity cases s-todo-list-title-living-room,
        // s-shopping-list-title-living-room, #1044).
        titleView.setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
        titleView.visibility = if (config.title != null) VISIBLE else GONE
        titleView.text = config.title.orEmpty()
        titleView.setCssLetterSpacing(-0.012f)
        if (config.title != null) lineBox(ctx, titleView, 24f, 1.2f)
        col.addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        addRow = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(8f))
            // Shown once the list says it can create items (HA's CREATE_TODO_ITEM), unless `hide_create`.
            visibility = GONE
        }
        input.apply {
            hint = HaText.ui("ui.panel.lovelace.cards.todo-list.add_item")
            textSize = 14f
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
            setTextColor(ctx.theme.primaryTextColor)
            setHintTextColor(ctx.theme.secondaryTextColor)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(ctx.px(16f), 0, ctx.px(56f), 0)
            background = null
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    addItem()
                    true
                } else {
                    false
                }
            }
        }
        plus = FrameLayout(ctx.context).apply {
            isClickable = true
            contentDescription = HaText.ui("ui.panel.lovelace.cards.todo-list.add_item")
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:plus", 0xFFCCCCCC.toInt()) },
                FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { addItem() }
            applyHaRipple(this, 999f, ctx.theme.dark)
        }
        val field = FrameLayout(ctx.context).apply {
            // ha-input: a filled field with 4 px top corners and a 1 px indicator line along the bottom.
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply {
                    cornerRadii = floatArrayOf(4f * ctx.dp, 4f * ctx.dp, 4f * ctx.dp, 4f * ctx.dp, 0f, 0f, 0f, 0f)
                    setColor(if (ctx.theme.dark) 0xFF363636.toInt() else 0xFFF5F5F5.toInt())
                },
                GradientDrawable().apply { setColor(if (ctx.theme.dark) 0xFFB1B1B1.toInt() else 0xFF6B6B6B.toInt()) },
            )).apply { setLayerInsetTop(1, ctx.px(55f)) }
            addView(input, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(plus, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER_VERTICAL or Gravity.END).apply {
                marginEnd = ctx.px(16f)
            })
        }
        addRow.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(56f)))
        col.addView(addRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // The list starts 24 px under the field (measured: 8 px under the add row, then 16 to the first header).
        val list = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            if (modern) setPadding(0, ctx.px(8f), 0, 0) else setPadding(0, ctx.px(16f), 0, ctx.px(8f))
        }
        list.addView(activeHeader, LinearLayout.LayoutParams(MATCH_PARENT, headerPx(activeHeader)))
        list.addView(activeBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.addView(completedDivider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
            topMargin = ctx.px(10f); bottomMargin = ctx.px(10f)
        })
        list.addView(completedHeader, LinearLayout.LayoutParams(MATCH_PARENT, headerPx(completedHeader)))
        list.addView(completedBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        renderItems()
    }

    private fun todoLabel(size: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
        extLabel(ctx, size, color, weight, cut).apply {
            if (modern) setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * ctx.theme.fontScale)
        }

    // HA's h2 has .83em above and below it. Its menu, when visible, sets a fixed minimum.
    private fun headerCss(h: LinearLayout): Float {
        val title = if (h is TodoHeaderRow) 14f * ctx.theme.fontScale * (1.66f + 1.6f * h.lines) else 44.2f
        return if (h.getChildAt(1).visibility == VISIBLE) maxOf(48f, title) else title
    }

    private fun headerPx(h: LinearLayout) = (headerCss(h) * ctx.dp).roundToInt()

    /**
     * A section header (44.2 px: the 14 px / 500 title on a 21 px line, 11.6 px above and below) and its menu, which
     * makes it 48 px ([applyFeatures]).
     */
    private fun sectionHeader(title: String, onMenu: ((View) -> Unit)?): LinearLayout = headerRow().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        addView(todoLabel(14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply { text = title }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(FrameLayout(ctx.context).apply {
            contentDescription = "$title menu"
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:dots-vertical", ctx.theme.primaryTextColor) },
                FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            if (onMenu != null) {
                isClickable = true
                applyHaRipple(this, 999f, ctx.theme.dark)
                setGuardedClickListener { onMenu(this) }
            }
        }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
    }

    private fun headerRow() = if (modern) TodoHeaderRow(ctx.context) else LinearLayout(ctx.context)

    private fun clearCompleted() {
        val eid = config.entity ?: return
        items = items.filter { !it.completed }
        fetchGeneration++
        renderItems()
        // Rejected: the completed items are still on the server; read the list back so they (and the menu) return.
        callTodo("remove_completed_items", JSONObject().put("entity_id", eid)) { fetch(eid) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (failure != null) return
        val eid = config.entity ?: return
        // While the item subscription is down, an entity change reads the list again (the old path).
        observe(eid) { s ->
            // hui-todo-list-card: hui-warning instead of the card while the list doesn't exist.
            if (showEntityNotFound(eid, s)) return@observe
            applyFeatures(s)
            val off = s?.state == "unavailable" || s?.state == "unknown"
            if (off != unavailable) {
                unavailable = off
                input.isEnabled = !off
                plus.isEnabled = !off
                renderItems()
            }
            if (!itemsLive) fetch(eid)
        }
        subscribeItems(eid)
        track { itemsSub?.invoke(); itemsSub = null; ctx.main.removeCallbacks(resubscribe); endRead() }
    }

    /**
     * The one-shot read waiting for its first event ([fetch]), else null. The session renews every subscription on
     * each reconnect, so one left open when the card goes would stay on Home Assistant for the session: it ends on
     * detach, on failure, and when a newer read replaces it. Set on the main thread, ended from either.
     */
    private val read = AtomicReference<OneShotSubscription?>(null)

    private fun endRead() {
        read.getAndSet(null)?.end(ctx.main)
    }

    /** The item subscription now; null while it's down or the card is off screen. */
    private var itemsSub: (() -> Unit)? = null

    /** True while the item subscription is up: it brings every change, renames included. */
    private var itemsLive = true

    private val resubscribe = Runnable { config.entity?.let { if (isAttachedToWindow && itemsSub == null && failure == null) subscribeItems(it) } }

    override fun onCardFailed() {
        itemsSub?.invoke()
        itemsSub = null
        ctx.main.removeCallbacks(resubscribe)
        endRead()
        // A read already on its way lands on nothing.
        fetchGeneration++
    }

    /**
     * HA's card keeps one `todo/item/subscribe` while it shows: every event is the whole list, so a rename (which
     * leaves the entity's count alone) shows too. Rejected, it falls back to a read (and reads on entity changes)
     * and tries again later.
     */
    private fun subscribeItems(eid: String) {
        val mine = AtomicReference<(() -> Unit)?>(null)
        val sub = ctx.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", eid), { ev ->
            val parsed = parseItems(ev)
            ctx.main.post {
                if (!isAttachedToWindow) return@post
                itemsLive = true
                // Newer than any one-shot read still on its way.
                fetchGeneration++
                items = parsed
                renderItems()
            }
        }, { _ ->
            ctx.main.post {
                // Only this subscription's own end counts: one the card already ended (it went off screen and came
                // back) answering late mustn't drop the live one, or read and resubscribe beside it.
                if (itemsSub == null || itemsSub !== mine.get()) return@post
                itemsSub = null
                if (!isAttachedToWindow || failure != null) return@post
                itemsLive = false
                fetch(eid)
                ctx.main.postDelayed(resubscribe, RESUBSCRIBE_MS)
            }
        })
        mine.set(sub)
        itemsSub = sub
    }

    /**
     * Reads the list as HA's card does, through `todo/item/subscribe`: its first event is the whole list, and the
     * subscription is dropped right after (a state change reads it again, as before).
     */
    private fun fetch(eid: String, retry: Boolean = true) {
        // A failed card reads nothing more; a healthy one whose item subscription was rejected still does.
        if (failure != null) return
        val gen = ++fetchGeneration
        val one = OneShotSubscription()
        // A newer read replaces this one: the older one's answer would be dropped anyway (an older generation).
        read.getAndSet(one)?.end(ctx.main)
        fun finish(): Boolean {
            read.compareAndSet(one, null)
            return one.end(ctx.main)
        }
        val unsub = ctx.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", eid), { ev ->
            if (!finish()) return@subscribeWs
            val parsed = parseItems(ev)
            ctx.main.post {
                if (gen != fetchGeneration) return@post
                items = parsed
                renderItems()
            }
        }, { _ ->
            if (!finish()) return@subscribeWs
            // A row added here waits for this list to get its uid: ask once more rather than leave it untoggleable.
            if (retry) ctx.main.postDelayed({
                if (gen == fetchGeneration && isAttachedToWindow && items.any { it.pending }) fetch(eid, retry = false)
            }, RETRY_MS)
        })
        one.attach(unsub, ctx.main)
    }

    private fun toggle(item: TodoItem) {
        val eid = config.entity ?: return
        // A row just added has no Home Assistant uid yet: nothing to update until the list comes back with it. An
        // unavailable list takes no change (its rows are disabled; a tap already on its way lands here).
        if (item.pending || unavailable) return
        val now = !item.completed
        val flipped = item.copy(completed = now)
        items = items.map { if (it.uid == item.uid) flipped else it }
        fetchGeneration++ // a fetch already in flight must not undo the optimistic flip
        renderItems()
        callTodo(
            "update_item",
            JSONObject().put("entity_id", eid).put("item", item.uid).put("status", if (now) "completed" else "needs_action"),
        ) {
            // Rejected: undo this flip at once (unless the row changed since), then read the list to reconcile.
            if (items.any { it === flipped }) {
                items = items.map { if (it === flipped) item else it }
                renderItems()
            }
            fetch(eid)
        }
    }

    /** `todo.<service>` with HA's answer: a rejected write runs [onFailed] on the main thread. */
    private fun callTodo(service: String, data: JSONObject, onFailed: () -> Unit) {
        val msg = JSONObject().put("type", "call_service").put("domain", "todo").put("service", service)
            .put("service_data", data)
        ctx.callWs(msg) { ok, _, _ -> if (!ok) ctx.main.post(onFailed) }
    }

    private fun addItem() {
        val eid = config.entity ?: return
        if (unavailable) return
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        input.setText("")
        val local = TodoItem(uid = "$LOCAL_UID${System.nanoTime()}", summary = text, completed = false, pending = true)
        items = items + local
        fetchGeneration++
        renderItems()
        callTodo("add_item", JSONObject().put("entity_id", eid).put("item", text)) {
            // Rejected: take the row back out, and give the text back for another try.
            items = items.filter { it.uid != local.uid }
            renderItems()
            if (input.text.isNullOrEmpty()) input.setText(text)
            fetch(eid)
        }
    }

    /**
     * HA shows what the list supports: the add row with CREATE (and no `hide_create`), the reorder menu with MOVE
     * (unsorted), the clear menu with DELETE.
     */
    private fun applyFeatures(s: EntityState?) {
        features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        addRow.visibility = if (!hideCreate && features and CREATE != 0) VISIBLE else GONE
        activeHeader.getChildAt(1).visibility = if (features and MOVE != 0 && sortMode == "none") VISIBLE else GONE
        completedHeader.getChildAt(1).visibility = if (features and DELETE != 0) VISIBLE else GONE
        for (h in listOf(activeHeader, completedHeader)) {
            val px = headerPx(h)
            (h.layoutParams as? LinearLayout.LayoutParams)?.takeIf { it.height != px }?.let { it.height = px; h.layoutParams = it }
        }
        snapList()
    }

    /** The rows [renderItems] put in each box, CSS px each ([rowHeightCss]), for [snapList]. */
    private var activeRowsCss = FloatArray(0)
    private var doneRowsCss = FloatArray(0)

    /**
     * GeckoView lays the list out at fractional offsets and snaps each box's edges to device px, so a box is
     * `round(bottom) - round(top)` tall: 81.6 px rows (122.4 device px at 1.5) come out 122 and 123 in turn, not 122
     * each, which put the last rows up to 3 device px above HA's. Gives each header, row and the divider its snapped
     * height (and the divider its margins) from one fractional cursor down the card. A box with another line in it
     * ("No unchecked items") ends the walk: the boxes after it go back to their own rounded heights, which an
     * earlier walk over a list without that line may have snapped otherwise.
     */
    private fun snapList() {
        val d = ctx.dp
        // The title's 28.8 px line box and 20 + 24 px around it, the add row's 16 + 56 + 8, the list's top padding.
        var y = ((if (titleView.visibility == VISIBLE) 44f + 28.8f * (if (modern) ctx.theme.fontScale else 1f) else 0f) +
            (if (addRow.visibility == VISIBLE) 80f else 0f) + (if (modern) 8f else 16f)) * d
        fun box(v: View, hPx: Float) {
            if (v is TodoRow) v.snap(y, hPx)
            val px = Math.round(y + hPx) - Math.round(y)
            y += hPx
            (v.layoutParams as? LinearLayout.LayoutParams)?.takeIf { it.height != px }?.let { it.height = px; v.layoutParams = it }
        }
        fun header(h: LinearLayout) {
            if (h.visibility != VISIBLE) return
            box(h, headerCss(h) * d)
        }
        fun rows(b: LinearLayout, css: FloatArray): Boolean {
            if (b.visibility != VISIBLE) return true
            if (b.childCount != css.size) return false
            for (i in css.indices) box(b.getChildAt(i), css[i] * d)
            return true
        }
        header(activeHeader)
        if (!rows(activeBox, activeRowsCss)) {
            roundedCompletedSection()
            return
        }
        if (completedDivider.visibility != VISIBLE) return
        val lp = completedDivider.layoutParams as LinearLayout.LayoutParams
        val above = Math.round(y)
        y += 10f * d
        val top = Math.round(y)
        val h = Math.round(y + d) - top
        y += d
        val below = Math.round(y + 10f * d) - Math.round(y)
        y += 10f * d
        if (lp.topMargin != top - above || lp.height != h || lp.bottomMargin != below) {
            lp.topMargin = top - above; lp.height = h; lp.bottomMargin = below
            completedDivider.layoutParams = lp
        }
        header(completedHeader)
        rows(completedBox, doneRowsCss)
    }

    /** The divider's and the completed header's own rounded sizes, as [snapList] leaves them when its walk ends early. */
    private fun roundedCompletedSection() {
        val lp = completedDivider.layoutParams as LinearLayout.LayoutParams
        val h = ctx.px(1f).coerceAtLeast(1)
        val m = ctx.px(10f)
        if (lp.topMargin != m || lp.height != h || lp.bottomMargin != m) {
            lp.topMargin = m; lp.height = h; lp.bottomMargin = m
            completedDivider.layoutParams = lp
        }
        val px = headerPx(completedHeader)
        (completedHeader as? TodoHeaderRow)?.snap(0f, px.toFloat())
        (completedHeader.layoutParams as? LinearLayout.LayoutParams)?.takeIf { it.height != px }?.let {
            it.height = px; completedHeader.layoutParams = it
        }
    }

    private fun renderItems() {
        activeBox.removeAllViews()
        completedBox.removeAllViews()
        val active = items.filter { !it.completed }
        val done = items.filter { it.completed }
        active.forEach { activeBox.addView(itemRow(it), LinearLayout.LayoutParams(MATCH_PARENT, rowHeight(it))) }
        activeRowsCss = FloatArray(active.size) { rowHeightCss(active[it]) }
        activeHeader.visibility = if (active.isNotEmpty()) VISIBLE else GONE
        if (active.isEmpty()) {
            activeBox.addView(todoLabel(14f, ctx.theme.primaryTextColor).apply {
                text = HaText.ui("ui.panel.lovelace.cards.todo-list.no_unchecked_items")
                if (modern) {
                    // HA's p.empty has a 1em margin above and below, and 16px 32px padding. The list
                    // already supplies the first 8px. Its height sets the completed rows' origin.
                    val inset = 16f + 14f * ctx.theme.fontScale
                    setPadding(ctx.px(32f), ctx.px(inset - 8f), ctx.px(32f), ctx.px(inset))
                    cssWrap()
                    lineBox(ctx, this, 14f, 1.6f, cumulative = true, gecko = true)
                } else {
                    setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(12f))
                }
            })
        }
        val showCompleted = done.isNotEmpty() && !hideCompleted
        completedDivider.visibility = if (showCompleted) VISIBLE else GONE
        completedHeader.visibility = if (showCompleted) VISIBLE else GONE
        completedBox.visibility = if (showCompleted) VISIBLE else GONE
        if (showCompleted) {
            done.forEach { completedBox.addView(itemRow(it), LinearLayout.LayoutParams(MATCH_PARENT, rowHeight(it))) }
        }
        doneRowsCss = FloatArray(done.size) { rowHeightCss(done[it]) }
        snapList()
    }

    /** ha-check-list-item: 20 px in, a 20 px square checkbox, 8 px, then the summary (struck through when done). */
    private fun itemRow(item: TodoItem): View {
        val row = if (modern) TodoItemRow(ctx.context, item.completed) else LinearLayout(ctx.context)
        row.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(20f), 0, ctx.px(20f), 0)
            setGuardedClickListener { toggle(item) }
            // ha-list-item-option and its ha-checkbox are `disabled` while the list is unavailable.
            isClickable = !unavailable
            isEnabled = !unavailable
        }
        // ha-check-list-item: a checkbox named by its summary, checked once done.
        dev.glassworks.engine.vitro.ui.VitroAccess.role(row, dev.glassworks.engine.vitro.ui.A11yRole.CHECKBOX) { item.completed }
        val box = if (modern) HaCheckbox(ctx, item.completed, mixed = false) else FrameLayout(ctx.context).apply {
            background = GradientDrawable().apply {
                cornerRadius = 4f * ctx.dp
                setStroke(ctx.px(2f), if (item.completed) CHECKED else 0xFF7A7A7A.toInt())
                setColor(if (item.completed) CHECKED else Color.TRANSPARENT)
            }
            if (item.completed) addView(MdiIconView(ctx.context).apply { setIcon("mdi:check-bold", Color.WHITE) },
                FrameLayout.LayoutParams(ctx.px(14f), ctx.px(14f), Gravity.CENTER))
        }
        if (unavailable) box.alpha = 0.5f
        row.addView(box, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginEnd = ctx.px(if (modern) 24f else 8f) })
        // A one-line row's summary is clipped at its box with no "…": the ellipsis is on the item's text box, and the
        // summary sits in `.column`, a block of its own inside it, which the ellipsis never reaches (GeckoCutText.clip).
        // HA 2026.12: `ha-row-item`'s `.headline` (ha-row-item.ts:195-198) around `<div slot="headline" class="column">`
        // (hui-todo-list-card.ts:769-770, frontend 20261125.1). Before 2026.12: mwc's `.mdc-deprecated-list-item__text`
        // (mwc-list 0.27.0, mwc-list-item.css) around `.column` (hui-todo-list-card.ts:748-749, frontend 20261028.5).
        // A multiline row's summary: see below.
        val clipped = !isMultiline(item)
        val text = todoLabel(14f, ctx.theme.primaryTextColor, cut = clipped).apply {
            this.text = item.summary
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            if (!modern && item.completed) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            if (clipped) (this as GeckoCutText).clip = true
        }
        if (row is TodoItemRow) row.summary = text
        if (!isMultiline(item)) {
            row.addView(text, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            return row
        }
        // A multiline row: the summary and each extra line 21 px tall (14 / 12 px text), 8 px above and below. From HA
        // 2026.12, `.multiline .column { white-space: normal }` (hui-todo-list-card.ts, its styles): the summary and the
        // due line wrap on the row's 1.6 line height, and the description shows up to 3 lines (`-webkit-line-clamp: 3`),
        // so in a narrow card the row is as tall as its lines ([wrapRows]).
        val wraps = modern
        if (wraps) {
            text.maxLines = Int.MAX_VALUE
            text.ellipsize = null
            // Fill the first line before wrapping, as white-space: normal does (#3128).
            text.cssWrap()
            lineBox(ctx, text, 14f, 1.6f, cumulative = true)
        } else {
            // Before 2026.12, mwc's text box is `white-space: nowrap` for every line of the row: the summary is one line,
            // cut at the column's edge with no "…" (#2936). The same label and line box as before, so where it fits it
            // draws as it did. Until #2927 fixed #2882, the device run drew 2026.11 cases against HA 2026.12, which is
            // why this once read as wrapping in 2026.11 too.
            text.ellipsize = null
            text.setHorizontallyScrolling(true)
        }
        fun lineLp() = LinearLayout.LayoutParams(MATCH_PARENT, if (wraps) WRAP_CONTENT else ctx.px(21f))
        val column = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(text, lineLp())
        var descView: TextView? = null
        item.description?.let { d ->
            descView = todoLabel(12f, ctx.theme.secondaryTextColor).apply {
                this.text = d
                maxLines = if (wraps) 3 else 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                if (wraps) lineBox(ctx, this, 12f, 1.6f, cumulative = true)
            }
            column.addView(descView, lineLp())
        }
        var dueView: TextView? = null
        dueText(item)?.let { (label, overdue) ->
            // `.due`: a 14 px clock, then the time, in the secondary color (`--warning-color` once overdue, unless
            // the item is done: `.completed .due.overdue` is the secondary color again). A flex row centered on its
            // items: the clock stays in the middle of a time that wraps.
            val color = if (overdue && !item.completed) ctx.theme.color("warning-color") else ctx.theme.secondaryTextColor
            val time = todoLabel(12f, color).apply {
                this.text = label
                if (wraps) lineBox(ctx, this, 12f, 1.6f, cumulative = true) else {
                    // Before 2026.12, mwc's `white-space: nowrap`: the time is one line, cut at the column's edge (#2936).
                    maxLines = 1
                    setHorizontallyScrolling(true)
                }
            }
            dueView = time
            val clock = MdiIconView(ctx.context).apply { setIcon("mdi:clock", color) }
            if (row is TodoItemRow) row.clock = clock
            // `.due { display: flex; align-items: center }` in both: the clock (`ha-svg-icon`, 14 px wide, `flex-shrink: 1`) and
            // the time share the column, so in a narrow card the clock gives up width too and the time keeps more of it
            // than a fixed clock would leave ([DueRow]). Before 2026.12 the time doesn't wrap (mwc's `nowrap`): it keeps its
            // whole width, the clock shrinks to what's left, and the column clips a time that's wider still (#2936).
            column.addView(DueRow(ctx.context, ctx.px(14f), ctx.px(4f), nowrap = !wraps).apply {
                addView(clock)
                addView(time)
            }, lineLp())
        }
        row.addView(column, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (row is TodoItemRow) {
            row.description = descView
            row.due = dueView
        }
        return row
    }

    /**
     * A todo item's `.due` line: a flex row centered on its items, a clock of [iconPx] (4 px of margin after it) and the
     * time. Both shrink (`flex-shrink: 1`, each by its share of its width) when they don't fit the column, the clock
     * down to nothing and the time down to its longest word, so a clock in a narrow card is smaller and its time
     * gets the room (HA's "10 hours ago" keeps "10 hours" on a line in a 61 px column; a fixed 14 px clock wraps it).
     * [nowrap]: the time's text doesn't wrap (before 2026.12), so its least width is its whole width.
     */
    private class DueRow(context: Context, private val iconPx: Int, private val gapPx: Int, private val nowrap: Boolean = false) :
        ViewGroup(context) {
        private var iconW = iconPx

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val icon = getChildAt(0)
            val time = getChildAt(1) as TextView
            val basis = floatArrayOf(iconPx.toFloat(), PlantReadingsRow.maxContent(time))
            val min = floatArrayOf(0f, if (nowrap) basis[1] else PlantReadingsRow.minContent(time).coerceAtMost(basis[1]))
            val widths = PlantReadingsRow.flexShrink(basis, min, (width - gapPx).toFloat())
            iconW = Math.round(widths[0])
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            icon.measure(MeasureSpec.makeMeasureSpec(iconW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(iconPx, MeasureSpec.EXACTLY))
            time.measure(MeasureSpec.makeMeasureSpec(kotlin.math.ceil(widths[1]).toInt(), MeasureSpec.EXACTLY), unspecified)
            // A line of its own height (2026.12: wrap content); before 2026.12 the column gives each line 21 px (#2936).
            setMeasuredDimension(width, resolveSize(maxOf(iconPx, time.measuredHeight), heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val h = b - t
            val icon = getChildAt(0)
            val time = getChildAt(1)
            val iconTop = (h - icon.measuredHeight) / 2
            val timeTop = (h - time.measuredHeight) / 2
            // Right to left the flex row runs from the end: the clock at the right edge, the time to its left (#2936).
            if (pageRtl(this)) {
                val w = r - l
                icon.layout(w - icon.measuredWidth, iconTop, w, iconTop + icon.measuredHeight)
                val timeRight = w - icon.measuredWidth - gapPx
                time.layout(timeRight - time.measuredWidth, timeTop, timeRight, timeTop + time.measuredHeight)
                return
            }
            icon.layout(0, iconTop, icon.measuredWidth, iconTop + icon.measuredHeight)
            val timeLeft = icon.measuredWidth + gapPx
            time.layout(timeLeft, timeTop, timeLeft + time.measuredWidth, timeTop + time.measuredHeight)
        }
    }

    /**
     * Each wrapping row's height from the lines its texts take at the card's width, as HA's rows grow with their wrapped
     * lines: 24 + 16 px around a 22.4 px line per summary line and 19.2 px per description or due line. Run after a
     * measure, when the texts have their layouts; true when a row's height changed (the card measures again).
     */
    private fun wrapRows(): Boolean {
        if (!modern) return false
        fun lines(tv: TextView?): Int = if (tv == null) 0 else (tv.layout?.lineCount ?: 1).coerceAtLeast(1)
        fun update(box: LinearLayout, css: FloatArray): Boolean {
            var changed = false
            for (i in css.indices) {
                val row = box.getChildAt(i) as? TodoItemRow ?: continue
                if (row.summary.maxLines == 1) continue
                val h = multilineHeight(lines(row.summary), lines(row.description) + lines(row.due))
                if (abs(css[i] - h) <= 0.01f) continue
                css[i] = h
                changed = true
                // Its own rounded height, for a list [snapList] doesn't walk (one with another line in a box); a walk
                // snaps it after.
                (row.layoutParams as LinearLayout.LayoutParams).height = (h * ctx.dp).roundToInt()
            }
            return changed
        }
        val a = update(activeBox, activeRowsCss)
        val d = completedBox.visibility == VISIBLE && update(completedBox, doneRowsCss)
        val activeChanged = (activeHeader as TodoHeaderRow).updateLines()
        val doneChanged = (completedHeader as TodoHeaderRow).updateLines()
        if (!a && !d && !activeChanged && !doneChanged) return false
        snapList()
        return true
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        if (wrapRows()) super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    private fun isMultiline(item: TodoItem) = item.due != null || item.description != null

    private fun rowHeight(item: TodoItem): Int =
        if (modern) (rowHeightCss(item) * ctx.dp).roundToInt() else ctx.px(rowHeightCss(item))

    /** A row's height in CSS px. */
    private fun rowHeightCss(item: TodoItem): Float {
        val extra = (if (item.due != null) 1 else 0) + (if (item.description != null) 1 else 0)
        if (!modern) return if (isMultiline(item)) 16f + 21f * (1 + extra) else 40f
        // `ha-row-item`: 12 px above and below; a multiline row's column has 8 px more on each side.
        if (!isMultiline(item)) return 24f + maxOf(20f, 14f * 1.6f * ctx.theme.fontScale)
        return multilineHeight(1, extra)
    }

    // The column keeps its padding even when a supplied date has no displayable time.
    private fun multilineHeight(summaryLines: Int, extraLines: Int): Float =
        40f + (14f * summaryLines + 12f * extraLines) * 1.6f * ctx.theme.fontScale

    /**
     * HA's due line: "Today" for a date due today, else the relative time ("In 2 days", "Last week"), and whether
     * it's past. A date is due at the end of its day; a date and time at that instant.
     */
    private fun dueText(item: TodoItem): Pair<String, Boolean>? {
        val raw = item.due ?: return null
        val tz = HaLocale.deviceTimeZone()
        val dateOnly = 'T' !in raw
        val dueMs = if (dateOnly) {
            val parts = raw.split('-').mapNotNull { it.toIntOrNull() }
            if (parts.size < 3) return null
            Calendar.getInstance(tz).apply { clear(); set(parts[0], parts[1] - 1, parts[2], 23, 59, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
        } else {
            (EntityStore.parseTimestamp(raw) * 1000).toLong().takeIf { it > 0 } ?: return null
        }
        val now = ctx.now()
        val today = dateOnly && Calendar.getInstance(tz).run {
            timeInMillis = now
            val d = get(Calendar.YEAR) * 400 + get(Calendar.DAY_OF_YEAR)
            timeInMillis = dueMs
            d == get(Calendar.YEAR) * 400 + get(Calendar.DAY_OF_YEAR)
        }
        val label = if (today) HaText.ui("ui.panel.lovelace.cards.todo-list.today")
        else HaFormat.capitalize(HaFormat.relativeTime(dueMs, now, zone = tz))
        return label to (dueMs < now)
    }

    /** Test hooks: whether the add row shows, and the active box's rows. */
    internal val addRowVisible: Boolean get() = addRow.visibility == VISIBLE
    internal val activeRowCount: Int get() = activeBox.childCount

    /** Test hook: the divider's top margin, height and bottom margin, and the completed header's height, px. */
    internal val completedSectionPx: List<Int> get() {
        val lp = completedDivider.layoutParams as LinearLayout.LayoutParams
        return listOf(lp.topMargin, lp.height, lp.bottomMargin, completedHeader.layoutParams.height)
    }
    internal fun setItemsForTest(list: List<TodoItem>) {
        items = list
        renderItems()
    }

    companion object {
        /** The uid prefix of a row added here that Home Assistant hasn't listed yet. */
        private const val LOCAL_UID = "local-"

        /** The wait before a failed list read is tried again (once). */
        private const val RETRY_MS = 2_000L

        /** How long a rejected item subscription waits before it's asked for again. */
        private const val RESUBSCRIBE_MS = 30_000L
        /** HA's checked checkbox: its brand fill (#009ac7, measured). */
        private const val CHECKED = 0xFF009AC7.toInt()
        private const val CREATE = 1
        private const val DELETE = 2
        private const val MOVE = 8

        /** Reads `{ items: [{ uid, summary, status }] }`, a `todo/item/subscribe` event. */
        fun parseItems(result: JSONObject?): List<TodoItem> {
            val arr = result?.optJSONArray("items") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val summary = o.optString("summary", "")
                val uid = o.optString("uid", "").ifEmpty { summary }
                fun str(k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
                if (uid.isEmpty()) null else TodoItem(uid, summary, o.optString("status") == "completed", due = str("due"), description = str("description"))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// area
// ---------------------------------------------------------------------------------------------

internal object TodoListCardSpec : CardSpec(
    type = "todo-list",
    build = { TodoListCardView(ctx, card) },
    masonry = MasonrySize.Static { (if (titled()) 2 else 0) + 3 },
    fullHeight = true,
    configError = { inDomain("todo", message = "Specify an entity from within the todo domain") },
)
