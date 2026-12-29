/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.Draft
import dev.glassworks.engine.vitro.ui.PageHorizontalScrollView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.TypedField

/** Native HA `todo-list` card (`hui-todo-list-card`): live items, checkboxes, completed section and add row. */
class TodoListCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, Draft, TypedField {
    /** The list's `supported_features` ([TodoFeature]): what HA offers on it. */
    private var features = 0

    /**
     * hui-todo-list-card's `unavailable`: the list is unavailable or unknown, and every control on it is disabled (the
     * add field and its button, each row and its checkbox, drawn at half opacity) until it's back.
     */
    private var unavailable = false
    /**
     * HA 2026.12's rows (`ha-list-item-option`, an `ha-row-item`): 12 px above and below, a 1.6 line height, the text
     * 24 px after the checkbox, and no 8 px padding around the list; before, `ha-check-list-item` rows of 40 px (21 px
     * lines) in an 8 px-padded `mwc-list`. Measured on HA's own render (the parity corpus' `todo-list`).
     */
    private val modern = HaRelease.has(HaChange.TODO_LIST_ROWS, ctx.haConfig())
    private val titleView = cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
        tag = CARD_TITLE
        if (!modern) setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.titleSize())
    }
    private val activeMenu = HaDropdownPopup()
    private val activeHeader = sectionHeader(HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items")) { anchor ->
        activeMenu.action(anchor, ctx.theme, "sort", reorder.menuLabel) { if (!unavailable) reorder.toggle() }
    }
    private val activeBox = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }

    /** HA's "No status" section, for items whose `status` is null: its menu shows when there's no active section above. */
    private val noStatusDivider = divider()
    private val noStatusMenu = HaDropdownPopup()
    private val noStatusHeader = sectionHeader(HaText.ui("ui.panel.lovelace.cards.todo-list.no_status_items")) { anchor ->
        noStatusMenu.action(anchor, ctx.theme, "sort", reorder.menuLabel) { if (!unavailable) reorder.toggle() }
    }
    private val noStatusBox = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val completedDivider = divider()
    private val completedMenu = HaDropdownPopup()
    private val completedHeader = sectionHeader(HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items")) { anchor ->
        val label = HaText.ui("ui.panel.lovelace.cards.todo-list.clear_items")
        completedMenu.dangerAction(anchor, ctx.theme, "delete-sweep", label, ::confirmClearCompleted)
    }
    private val completedBox = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
    private val input = TypingField(ctx.context)
    override var draft: String
        get() = input.text?.toString().orEmpty()
        set(v) = input.setText(v)
    override val draftKey: String = config.raw.toString()
    override val typedName get() = "add"
    override fun typed(): Typed? = Typed.of(listOf(input), unsent = input.length() > 0)
    override fun putBack(typed: Typed) = typed.putIn(listOf(input)) { v, text -> v.setText(text) }
    internal var receivedItems = false
        private set
    private var items: List<TodoItem> = emptyList()
    private var fetchGeneration = 0
    private val hideCompleted = config.raw.optBoolean("hide_completed", false)
    /** `hide_create: true` drops the add-item row (display-only dashboards). */
    private val hideCreate = config.raw.optBoolean("hide_create", false)
    private val addRow: PageHorizontalScrollView
    private val plus: View

    private val sortMode = config.raw.text("display_order") ?: "none"
    /** `item_tap_action`: `edit` (HA's default) opens the edit dialog on row tap; `toggle` toggles completion. */
    private val rows = TodoRows(ctx, modern, toggles = config.raw.text("item_tap_action") == "toggle", host = object : TodoRowHost {
        override val features get() = this@TodoListCardView.features
        override val unavailable get() = this@TodoListCardView.unavailable
        override fun toggle(item: TodoItem) = this@TodoListCardView.toggle(item)
        override fun edit(item: TodoItem) = openEditDialog(item)
        override fun delete(item: TodoItem) = this@TodoListCardView.delete(item)
        override val reorder get() = this@TodoListCardView.reorder.takeIf { it.on }
    })

    /** The items in [activeBox]'s rows. */
    private var shown: List<TodoItem> = emptyList()
    private val reorder = TodoReorder(ctx, config.entity.orEmpty(), this, activeBox, object : TodoReorderHost {
        override var items
            get() = this@TodoListCardView.items
            set(v) { this@TodoListCardView.items = v; fetchGeneration++ }
        override val shown get() = this@TodoListCardView.shown
        override fun render() = renderItems()
        override fun read() { config.entity?.let { fetch(it) } }
    })
    internal val dueClock = TodoDueClock(ctx, rows) { !paused && isAttachedToWindow && failure == null }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        dueClock.restart()
    }

    internal var editDialog: TodoItemEditDialog? = null
        private set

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
        if (config.title != null) lineBox(ctx, titleView, ctx.titleSize(), 1.2f, gecko = true)
        col.addView(titleView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        addRow = PageHorizontalScrollView(ctx.context).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            // Shown once the list says it can create items (HA's CREATE_TODO_ITEM), unless `hide_create`.
            visibility = GONE
        }
        input.apply {
            hint = HaText.ui("ui.panel.lovelace.cards.todo-list.add_item")
            // ha-input uses the same condensed M line for the value and its placeholder on all three releases.
            val size = ctx.pageCssPx(PageSize.M)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, size)
            includeFontPadding = false
            setLineSpacing((1.2f * textSize).roundToInt() - paint.getFontMetricsInt(null).toFloat(), 1f)
            ctx.followTodoInput(this)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            takesOneLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            if (dev.glassworks.engine.vitro.ui.pageRtl(this)) setPadding(ctx.px(56f), 0, ctx.px(16f), 0)
            else setPadding(ctx.px(16f), 0, ctx.px(56f), 0)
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
            addView(ctx.todoIcon("mdi:plus") { ctx.formSecondary() },
                FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { addItem() }
            applyHaRipple(this, 999f, ctx.theme.dark)
        }
        val fieldHeight = (56f * ctx.dp).roundToInt()
        val field = dev.glassworks.engine.vitro.ui.MirrorFrameLayout(ctx.context).apply {
            // ha-input: a filled field with 4 px top corners and a 1 px indicator line along the bottom.
            val fill = GradientDrawable().apply {
                cornerRadii = floatArrayOf(4f * ctx.dp, 4f * ctx.dp, 4f * ctx.dp, 4f * ctx.dp, 0f, 0f, 0f, 0f)
            }
            val line = GradientDrawable()
            fun colors() {
                fill.setColor(ctx.formFill(disabled = false))
                line.setColor(ctx.formLine())
            }
            colors()
            ctx.onColors(this) { colors() }
            background = android.graphics.drawable.LayerDrawable(arrayOf(fill, line)).apply {
                setLayerInsetTop(1, fieldHeight - ctx.px(1f).coerceAtLeast(1))
            }
            addView(input, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(plus, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER_VERTICAL or Gravity.END).apply {
                marginEnd = ctx.px(16f)
            })
        }
        // ha-input grows in .addRow without shrinking below the text control's default 20 columns.
        // Keep the hint at the inline start and let a very narrow card scroll to the end button.
        val column = EntityRowControls.geckoColumnPx(input.paint, VitroFonts.faceFor(VitroFonts.familyOf(context)))
        val fieldMin = EntityRowControls.geckoInputWidthPx(20, column, ctx.dp).roundToInt() + input.paddingLeft + input.paddingRight
        addRow.addView(LinearLayout(context).apply {
            setPadding(ctx.px(16f), ctx.px(16f), ctx.px(16f), ctx.px(8f))
            addView(field, LinearLayout.LayoutParams(fieldMin, fieldHeight, 1f))
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        col.addView(addRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // The list starts 24 px under the field (measured: 8 px under the add row, then 16 to the first header).
        val list = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            if (modern) setPadding(0, ctx.px(TODO_LIST_TOP), 0, 0) else setPadding(0, ctx.px(16f), 0, ctx.px(8f))
        }
        list.addView(activeHeader, LinearLayout.LayoutParams(MATCH_PARENT, headerPx(activeHeader)))
        list.addView(activeBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.addView(noStatusDivider, dividerLp())
        list.addView(noStatusHeader, LinearLayout.LayoutParams(MATCH_PARENT, headerPx(noStatusHeader)))
        list.addView(noStatusBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.addView(completedDivider, dividerLp())
        list.addView(completedHeader, LinearLayout.LayoutParams(MATCH_PARENT, headerPx(completedHeader)))
        list.addView(completedBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        rows.followColors(col, ::renderItems)
        renderItems()
    }

    private fun divider() = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }

    /** `.divider`: 1 px, 10 px above and below. */
    private fun dividerLp() = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
        topMargin = ctx.px(10f); bottomMargin = ctx.px(10f)
    }

    private fun headerPx(h: LinearLayout) = (todoHeaderCss(ctx, h) * ctx.dp).roundToInt()

    /**
     * A section header (44.2 px: the 14 px / 500 title on a 21 px line, 11.6 px above and below) and its menu, which
     * makes it 48 px ([applyFeatures]).
     */
    private fun sectionHeader(title: String, onMenu: ((View) -> Unit)?): LinearLayout = headerRow().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
        addView(sectionTitle().apply {
            text = title
            ctx.onColors(this) { setTextColor(ctx.primaryInk) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(FrameLayout(ctx.context).apply {
            contentDescription = "$title ${HaText.ui("ui.common.menu").lowercase(java.util.Locale.ROOT)}"
            addView(ctx.todoIcon("mdi:dots-vertical") { ctx.primaryInk },
                FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            if (onMenu != null) {
                dev.glassworks.engine.vitro.ui.VitroAccess.role(this, dev.glassworks.engine.vitro.ui.A11yRole.BUTTON)
                applyHaRipple(this, 999f, ctx.theme.dark)
                setGuardedClickListener { onMenu(this) }
            }
        }, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
    }

    /** Made while [rows] may not be yet (the headers are the card's first fields). */
    private fun sectionTitle(): TextView = if (modern) {
        cssLabel(ctx, ctx.pageSize(PageSize.M), ctx.primaryInk, ctx.pageWeight(PageWeight.MEDIUM))
    } else {
        // Its longest word stays whole beside the menu, as a flex item's does.
        cssBlockText(ctx, 14f, ctx.primaryInk, ctx.pageWeight(PageWeight.MEDIUM)).apply { todoSpacing(modern, 14f) }
    }

    private fun headerRow() = if (modern) TodoHeaderRow(ctx.context) else dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context)

    private fun confirmClearCompleted() {
        val uids = items.filter { it.completed && it.named }.map { it.uid }
        if (uids.isEmpty() || unavailable) return
        val words = HaConfirmDialog.Words(
            title = HaText.ui("ui.panel.lovelace.cards.todo-list.delete_confirm_title"),
            text = HaText.ui("ui.panel.lovelace.cards.todo-list.delete_confirm_text", "number" to uids.size),
            dismiss = HaText.ui("ui.common.cancel"),
            confirm = HaText.ui("ui.common.delete"),
            destructive = true,
        )
        HaConfirmDialog.ask(ctx, words, onConfirm = { if (isAttachedToWindow && !unavailable) clearCompleted(uids) })
    }

    private fun clearCompleted(uids: List<String>) {
        val eid = config.entity ?: return
        val remove = uids.toHashSet()
        items = items.filter { it.uid !in remove }
        fetchGeneration++
        renderItems()
        val data = JSONObject()
            .put("entity_id", eid)
            .put("item", JSONArray(uids))
        // Matches HA's `_clearCompletedItems`: remove only the snapshotted UIDs confirmed in the dialog.
        callTodo("remove_item", data) { fetch(eid) }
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
                if (off) reorder.cancelDrag()
                input.isEnabled = !off
                plus.isEnabled = !off
                for (header in listOf(activeHeader, noStatusHeader, completedHeader)) header.getChildAt(1).isEnabled = !off
                renderItems()
            }
            if (!itemsLive) fetch(eid)
        }
        subscribeItems(eid)
        track { itemsSub?.invoke(); itemsSub = null; ctx.main.removeCallbacks(resubscribe); dueClock.stop(); endRead(); reorder.end(); editDialog?.close(); editDialog = null }
        dueClock.restart()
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
        dueClock.stop()
        endRead()
        editDialog?.close()
        editDialog = null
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
        val sub = ctx.whileShown.subscribeWs(JSONObject().put("type", "todo/item/subscribe").put("entity_id", eid), { ev ->
            val parsed = parseItems(ev)
            ctx.main.post {
                if (!isAttachedToWindow) return@post
                itemsLive = true
                // Newer than any one-shot read still on its way.
                fetchGeneration++
                if (!reorder.takes(parsed)) return@post
                receivedItems = true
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
        // A failed card reads nothing more; a healthy one whose item subscription was rejected still does. Off the screen
        // it doesn't either (an answer to a change can come that late): it reads the list again when it's back.
        if (failure != null || !isAttachedToWindow) return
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
                if (gen != fetchGeneration || !reorder.takes(parsed)) return@post
                receivedItems = true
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
        // unavailable list or one without UPDATE_TODO_ITEM takes no change (hui-todo-list-card.ts:937-941).
        if (!item.named || unavailable || features and TodoFeature.UPDATE == 0 || repeats.toggle(item.uid)) return
        // `status === "needs_action" ? "completed" : "needs_action"`: an item without a status becomes active.
        val now = !item.completed && !item.noStatus
        val flipped = item.copy(completed = now, noStatus = false)
        items = items.map { if (it.uid == item.uid) flipped else it }
        fetchGeneration++ // a fetch already in flight must not undo the optimistic flip
        renderItems()
        callTodo(
            "update_item",
            JSONObject().put("entity_id", eid).put("item", item.uid).put("status", if (now) "completed" else "needs_action").apply {
                // `updateItem` sends the name with it.
                if (item.summary.isNotEmpty()) put("rename", item.summary)
            },
        ) {
            // Rejected: undo this flip at once (unless the row changed since), then read the list to reconcile.
            if (items.any { it === flipped }) {
                items = items.map { if (it === flipped) item else it }
                renderItems()
            }
            fetch(eid)
        }
    }

    /** hui-todo-list-card's `_deleteItem`: gone at a tap, with no question. */
    private fun delete(item: TodoItem) {
        val eid = config.entity ?: return
        if (!item.named || unavailable || features and TodoFeature.DELETE == 0 || repeats.delete()) return
        val before = items
        items = items.filter { it.uid != item.uid }
        val without = items
        fetchGeneration++
        renderItems()
        // With no live list, this delete's place in line ([fetchGeneration]) may have dropped a read that an earlier, refused
        // one asked for.
        val done = { if (!itemsLive) fetch(eid) }
        callTodo("remove_item", JSONObject().put("entity_id", eid).put("item", JSONArray().put(item.uid)), done) {
            // Rejected: it's back, unless the list changed since.
            if (items === without) {
                items = before
                renderItems()
            }
            fetch(eid)
        }
    }

    internal fun openCreateDialog(): Boolean {
        val eid = config.entity ?: return false
        if (unavailable || features and TodoFeature.CREATE == 0 || editDialog != null) return false
        editDialog = TodoItemEditDialog(ctx, eid, null, features, onSaved = {}, onDeleted = {},
            onClosed = { editDialog = null }, onCreated = { if (!itemsLive) fetch(eid) }).takeIf { it.show() }
        return editDialog != null
    }

    private fun openEditDialog(item: TodoItem) {
        val eid = config.entity ?: return
        if (!item.named || unavailable || editDialog != null) return
        editDialog = TodoItemEditDialog(
            ctx,
            eid,
            item,
            features,
            onSaved = { patch ->
                items = items.map { if (it.uid == patch.uid) patch.apply(it) else it }
                fetchGeneration++
                renderItems()
            },
            onDeleted = { deleted ->
                items = items.filter { it.uid != deleted.uid }
                fetchGeneration++
                renderItems()
            },
            onClosed = { editDialog = null },
        ).takeIf { it.show() }
    }

    /** `todo.<service>` with HA's answer: a rejected write is told in HA's toast. [onDone] and [onFailed] run on the main thread. */
    private fun callTodo(service: String, data: JSONObject, onDone: () -> Unit = {}, onFailed: () -> Unit) =
        ctx.callServiceThen("todo", service, data, null) { ok -> ctx.main.post(if (ok) onDone else onFailed) }

    /** A second tap of a double tap, whose row moved away under the finger. */
    private val repeats = TodoRepeatTaps(ctx.px(TODO_TAP_SLOP))

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) repeats.down(ev.rawX, ev.rawY)
        return super.dispatchTouchEvent(ev)
    }

    private fun addItem() {
        val eid = config.entity ?: return
        if (unavailable) return
        val text = input.text?.toString().orEmpty()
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
        val next = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        val rowsChanged = (next xor features) and (TodoFeature.UPDATE or TodoFeature.DELETE) != 0
        features = next
        if (features and TodoFeature.MOVE == 0) reorder.end()
        addRow.visibility = if (!hideCreate && features and TodoFeature.CREATE != 0) VISIBLE else GONE
        placeMenus()
        for (h in listOf(activeHeader, noStatusHeader, completedHeader)) {
            val px = headerPx(h)
            (h.layoutParams as? LinearLayout.LayoutParams)?.takeIf { it.height != px }?.let { it.height = px; h.layoutParams = it }
        }
        if (rowsChanged && items.isNotEmpty()) renderItems() else snapList()
    }

    /** `_renderMenu`: reorder is in the first section's header, the active one's or, without it, the "No status" one's. */
    private fun placeMenus() {
        val reorders = features and TodoFeature.MOVE != 0 && sortMode == "none"
        activeHeader.getChildAt(1).visibility = if (reorders) VISIBLE else GONE
        noStatusHeader.getChildAt(1).visibility = if (reorders && items.none { it.active }) VISIBLE else GONE
        completedHeader.getChildAt(1).visibility = if (features and TodoFeature.DELETE != 0) VISIBLE else GONE
    }

    /** The rows [renderItems] put in each box, CSS px each ([TodoRows.rowHeightCss]), for [snapList]. */
    private var activeRowsCss = FloatArray(0)
    private var noStatusRowsCss = FloatArray(0)
    private var doneRowsCss = FloatArray(0)
    private var listBottomPx = Float.NaN
    override val exactHeightPx: Float
        get() = paddingTop + listBottomPx + (if (modern) 0f else 8f * ctx.dp) + paddingBottom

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
        var y = ((if (titleView.visibility == VISIBLE) 44f + (if (config.title.orEmpty().collapses()) 0f else 1.2f * ctx.titleSize() * (if (modern) ctx.theme.fontScale else 1f)) else 0f) +
            (if (addRow.visibility == VISIBLE) 80f else 0f) + (if (modern) TODO_LIST_TOP else 16f)) * d
        fun box(v: View, hPx: Float) {
            if (v is TodoRow) v.snap(y, hPx)
            val px = Math.round(y + hPx) - Math.round(y)
            y += hPx
            (v.layoutParams as? LinearLayout.LayoutParams)?.takeIf { it.height != px }?.let { it.height = px; v.layoutParams = it }
        }
        fun header(h: LinearLayout) {
            if (h.visibility != VISIBLE) return
            box(h, todoHeaderCss(ctx, h) * d)
        }
        fun boxes(b: LinearLayout, css: FloatArray): Boolean {
            if (b.visibility != VISIBLE) return true
            if (b.childCount != css.size) return false
            for (i in css.indices) box(b.getChildAt(i), css[i] * d)
            return true
        }
        header(activeHeader)
        listBottomPx = Float.NaN
        if (!boxes(activeBox, activeRowsCss)) {
            roundedCompletedSection()
            return
        }
        fun dividerRow(v: View) {
            if (v.visibility != VISIBLE) return
            val lp = v.layoutParams as LinearLayout.LayoutParams
            val above = Math.round(y)
            y += 10f * d
            val top = Math.round(y)
            val h = Math.round(y + d) - top
            y += d
            val below = Math.round(y + 10f * d) - Math.round(y)
            y += 10f * d
            if (lp.topMargin != top - above || lp.height != h || lp.bottomMargin != below) {
                lp.topMargin = top - above; lp.height = h; lp.bottomMargin = below
                v.layoutParams = lp
            }
        }
        dividerRow(noStatusDivider)
        header(noStatusHeader)
        if (!boxes(noStatusBox, noStatusRowsCss)) return
        dividerRow(completedDivider)
        header(completedHeader)
        if (boxes(completedBox, doneRowsCss)) listBottomPx = y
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
        if (!reorder.mayRender()) return
        // Nothing left to move: the menu that ends the mode would be gone too.
        if (reorder.on && items.all { it.completed }) return reorder.end()
        rows.clear()
        // The mode has the active items and those without a status in one list.
        val active = sortTodoItems(items.filter { it.active || reorder.on && it.noStatus }, sortMode)
        val open = if (reorder.on) emptyList() else sortTodoItems(items.filter { it.noStatus }, sortMode)
        shown = active
        (activeHeader.getChildAt(0) as TextView).run {
            val title = HaText.ui(if (reorder.on) "ui.panel.lovelace.cards.todo-list.reorder_items" else "ui.panel.lovelace.cards.todo-list.unchecked_items")
            if (text.toString() != title) text = title
        }
        val done = if (hideCompleted) emptyList() else sortTodoItems(items.filter { it.completed }, sortMode)
        activeRowsCss = fill(activeBox, active)
        noStatusRowsCss = fill(noStatusBox, open)
        doneRowsCss = fill(completedBox, done)
        rows.releaseRemovedRows()
        // A row that was kept says when it's due as of then.
        if (reorder.on) rows.refreshDue(ctx.now())
        if (active.isEmpty() && open.isEmpty()) {
            val emptySize = if (modern) ctx.pageSize(PageSize.M) else 14f
            activeBox.addView(rows.todoLabel(emptySize, ctx.primaryInk).emptyTodoMessage(ctx, modern))
        }
        fun show(v: View, on: Boolean) { v.visibility = if (on) VISIBLE else GONE }
        show(activeHeader, active.isNotEmpty())
        show(noStatusDivider, open.isNotEmpty() && active.isNotEmpty())
        for (v in listOf(noStatusHeader, noStatusBox)) show(v, open.isNotEmpty())
        for (v in listOf(completedDivider, completedHeader, completedBox)) show(v, done.isNotEmpty())
        placeMenus()
        snapList()
        dueClock.restart()
    }

    /** Puts [list]'s rows in [box]; their heights, CSS px. */
    private fun fill(box: LinearLayout, list: List<TodoItem>): FloatArray {
        val here = (0 until box.childCount).mapTo(HashSet(), box::getChildAt)
        val views = list.map(rows::row)
        // One that stays has its lines counted: it needn't be measured at another height first.
        val css = FloatArray(list.size) { i -> (if (views[i] in here) rows.wrappedHeightCss(views[i]) else null) ?: rows.rowHeightCss(list[i]) }
        val stay = views.toHashSet()
        for (i in box.childCount - 1 downTo 0) if (box.getChildAt(i) !in stay) box.removeViewAt(i)
        for ((i, v) in views.withIndex()) {
            // The one that moved on goes, and comes in at its new place. All others stay where they are.
            if (box.getChildAt(i) !== v && box.getChildAt(i + 1) === v) box.removeViewAt(i)
            if (box.getChildAt(i) !== v) {
                (v.parent as? ViewGroup)?.removeView(v)
                box.addView(v, i, v.layoutParams ?: LinearLayout.LayoutParams(MATCH_PARENT, rows.rowHeight(list[i])))
            }
        }
        return css
    }

    /**
     * Each multiline row's height from the lines its texts take at the card's width ([TodoRows.wrappedHeightCss]). Run after
     * a measure, when the texts have their layouts; true when a row's height or what it shows changed (the card measures
     * again).
     */
    private fun wrapRows(): Boolean {
        fun update(box: LinearLayout, css: FloatArray): Boolean {
            var changed = false
            for (i in css.indices) {
                val row = box.getChildAt(i)
                if (rows.clamp(row)) changed = true
                val h = rows.wrappedHeightCss(row) ?: continue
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
        val n = update(noStatusBox, noStatusRowsCss)
        val d = update(completedBox, doneRowsCss)
        val headers = listOf(activeHeader, noStatusHeader, completedHeader).map { (it as? TodoHeaderRow)?.updateLines() == true }
        if (!a && !n && !d && headers.none { it }) return false
        snapList()
        return true
    }

    /** The width the descriptions were cut at. */
    private var wrappedAt = 0

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (width != wrappedAt) { wrappedAt = width; rows.unclamp() }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // A description's cut can change its lines, and they its cut: twice settles it.
        var passes = 0
        while (passes++ < MAX_PASSES && wrapRows()) super.measureCard(widthMeasureSpec, heightMeasureSpec)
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

        /** How far apart two taps of a double tap land, CSS px: less than a row. */
        private const val TODO_TAP_SLOP = 32f

        private const val MAX_PASSES = 3

        /** The wait before a failed list read is tried again (once). */
        private const val RETRY_MS = 2_000L

        /** How long a rejected item subscription waits before it's asked for again. */
        private const val RESUBSCRIBE_MS = 30_000L

        /** Reads `{ items: [{ uid, summary, status }] }`, a `todo/item/subscribe` event. */
        fun parseItems(result: JSONObject?): List<TodoItem> {
            val arr = result?.optJSONArray("items") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                fun str(k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
                val summary = str("summary").orEmpty()
                val uid = str("uid").orEmpty()
                if (uid.isEmpty() && summary.isEmpty()) null else TodoItem(
                    uid,
                    summary,
                    o.optString("status") == "completed",
                    due = str("due"),
                    description = str("description"),
                    completedTime = str("completed"),
                    // `item.status || null`.
                    noStatus = str("status") == null,
                )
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
