/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import org.json.JSONObject
import kotlin.math.abs

/** What [TodoReorder] reads from its card and changes there. */
internal interface TodoReorderHost {
    /** The whole list, in Home Assistant's order. */
    var items: List<TodoItem>

    /** The items of the rows on screen while the mode is on, in their order. */
    val shown: List<TodoItem>
    fun render()

    /** Reads the list again. */
    fun read()
}

/**
 * The to-do card's "Reorder items" (`hui-todo-list-card.ts` and `ha-sortable.ts`, the same in 20260930.5, 20261028.8 and
 * 20261125.6, #3587): a mode from the header's menu in which every row that isn't done has a handle, and a row dragged by it
 * goes to another place. `todo/item/move` is sent as it's let go, with the item now above it on the card: with items left out
 * (`hide_completed`) or shown apart (the done ones), those keep their place in Home Assistant's list and the moved one
 * comes right after the one above it, or first of all.
 *
 * Not as there: the mode ends once nobody looks at the card ([OpenWindows]), a refused move is undone and told, the
 * dragged row follows the finger, and the handle has "Move up" and "Move down" for TalkBack. Main thread.
 */
internal class TodoReorder(
    private val ctx: VitroCardContext, private val entity: String, private val card: View, private val box: LinearLayout, private val host: TodoReorderHost,
) {
    var on = false
        private set

    val menuLabel: String get() = HaText.ui(if (on) "ui.panel.lovelace.cards.todo-list.exit_reorder_items" else "ui.panel.lovelace.cards.todo-list.reorder_items")

    private val drag = TodoDrag(ctx, box) { from, to -> drop(from, to) }

    fun toggle() = set(!on)

    /** The mode ends, and a drag with it. */
    fun end() = set(false)

    private fun set(on: Boolean) {
        if (this.on == on) return
        drag.cancel()
        this.on = on
        if (on) OpenWindows.add(OpenWindows.Window(ctx.context, card, showing = { this.on }, close = ::end))
        host.render()
    }

    /** The card wants to draw its rows anew. False while one is dragged: they wait until it's let go. */
    fun mayRender(): Boolean {
        if (drag.active) late = true
        return !drag.active
    }

    private var late = false

    /** The list can't be changed now: a row that's dragged goes back. */
    fun cancelDrag() {
        if (!drag.cancel()) return
        late = false
        host.render()
    }

    /** The row [from] of [TodoReorderHost.shown] was let go at place [to]. The list may be another by now. */
    private fun drop(from: Int, to: Int) {
        val shown = host.shown
        val uid = shown.getOrNull(from)?.uid
        val still = host.items.filter { it.named }.mapTo(HashSet()) { it.uid }
        if (from != to && uid in still) {
            val above = shown.filterIndexed { i, _ -> i != from }.take(to).lastOrNull { it.uid in still }
            move(uid!!, above?.uid)
        } else if (late) {
            host.render()
        }
        late = false
    }

    /** One place up (-1) or down (1), without a drag. */
    fun step(item: TodoItem, by: Int): Boolean {
        val named = host.shown.filter { it.named }
        val from = named.indexOfFirst { it.uid == item.uid }
        val to = from + by
        if (from < 0 || to !in named.indices || drag.active) return false
        move(item.uid, (named - named[from]).getOrNull(to - 1)?.uid)
        // The row was taken out and put back: TalkBack and the keyboard go on from its handle.
        (0 until box.childCount).firstNotNullOfOrNull { handleIn(box.getChildAt(it))?.takeIf { h -> h.uid == item.uid } }?.run {
            if (this@TodoReorder.card.hasWindowFocus()) requestFocus()
            performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
        return true
    }

    // --- what Home Assistant is told: one move after the other

    private class Move(val uid: String, val above: String?, val before: List<String>, val on: Any?)

    private val moves = ArrayDeque<Move>()

    /** The list as it came while a move was on its way, and whether one came before a later move was sent. */
    private var came: List<TodoItem>? = null
    private var missed = false

    /** Home Assistant's list. False while a move is on its way: it may be from before it, and waits for the last one's answer. */
    fun takes(list: List<TodoItem>): Boolean {
        if (moves.isEmpty()) return true
        came = list
        return false
    }

    private fun move(uid: String, above: String?) {
        val item = host.items.first { it.uid == uid }
        val rest = host.items - item
        moves += Move(uid, above, host.items.map { it.uid }, ctx.connection())
        // Not found (it went): -1, first of all, as there.
        val at = if (above == null) 0 else rest.indexOfFirst { it.uid == above } + 1
        host.items = rest.subList(0, at) + item + rest.subList(at, rest.size)
        host.render()
        if (moves.size == 1) send()
    }

    private fun send() {
        val m = moves.first()
        if (came != null) missed = true
        came = null
        val msg = JSONObject().put("type", "todo/item/move").put("entity_id", entity).put("uid", m.uid)
        if (m.above != null) msg.put("previous_uid", m.above)
        ctx.callWs(msg) { ok, _, error -> ctx.main.post { answered(m, ok, error) } }
    }

    private fun answered(m: Move, ok: Boolean, error: JSONObject?) {
        if (moves.firstOrNull() !== m) return
        moves.removeFirst()
        // Another connection by now, or none: it may be another user's or another Home Assistant's. What wasn't sent is dropped.
        val lost = ok && moves.isNotEmpty() && moves.first().on.let { it == null || it != ctx.connection() }
        if (ok && moves.isNotEmpty() && !lost) return send()
        if (lost) moves.clear()
        val list = came
        came = null
        if (!ok) {
            // The later ones counted on this one.
            moves.clear()
            val place = m.before.withIndex().associate { (i, uid) -> uid to i }
            host.items = host.items.sortedBy { place[it.uid] ?: Int.MAX_VALUE }
            host.render()
            ctx.showToast(HaToast(listOf(HaText.ui(FAILED), error?.text("message").orEmpty()).filter { it.isNotEmpty() }.joinToString(". "), durationMs = ServiceCallFailure.TOAST_MS))
            host.read()
        } else if (!lost && list != null) {
            // Another order may be the one from before the last move, and nothing newer has to come.
            val now = inOrder(list, host.items)
            host.items = now
            host.render()
            if (now != list) host.read()
        } else if (lost || missed) {
            host.read()
        }
        missed = false
    }

    /** [list] with those of its items that are in [order] too in that one's order. The others keep their places. */
    private fun inOrder(list: List<TodoItem>, order: List<TodoItem>): List<TodoItem> {
        val place = HashMap<String, Int>()
        for ((i, item) in order.withIndex()) place[item.uid] = i
        val both = list.filter { it.uid in place }.sortedBy { place.getValue(it.uid) }.iterator()
        return list.map { if (it.uid in place) both.next() else it }
    }

    // --- the handle

    /**
     * `ha-svg-icon.reorderButton`: a 24 px icon with 4 px at its sides in the row's end slot, the text's [gapCss] before it.
     * It takes touches 48 px wide, over the row's whole height: the rows meet, so there's no gap between two handles.
     */
    fun handle(item: TodoItem, row: View, enabled: Boolean, color: Int, gapCss: Float, slotCss: Float): View = TodoHandle(ctx.context, item.uid).apply {
        val into = ctx.px(HANDLE - slotCss - EARLY)
        addView(MdiIconView(ctx.context).apply { setIcon("mdi:drag-horizontal-variant", color) },
            FrameLayout.LayoutParams(ctx.px(ICON), ctx.px(ICON), Gravity.CENTER_VERTICAL or if (pageRtl(card)) Gravity.RIGHT else Gravity.LEFT).apply {
                val side = ctx.px(4f + EARLY)
                if (pageRtl(card)) rightMargin = side else leftMargin = side
            })
        contentDescription = listOf(HaText.ui("ui.panel.lovelace.cards.todo-list.drag_and_drop"), item.summary).filter { it.isNotEmpty() }.joinToString(", ")
        isEnabled = enabled
        isFocusable = enabled
        touched = { drag.touch(row, it) }
        stepped = { by -> step(item, by) }
        layoutParams = LinearLayout.LayoutParams(ctx.px(HANDLE), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            marginStart = ctx.px(gapCss - EARLY)
            marginEnd = -into
        }
    }

    private fun handleIn(row: View): TodoHandle? = (row as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it) as? TodoHandle } }

    companion object {
        /** The handle's touch area, CSS px, of which [EARLY] are in the gap before its icon. */
        private const val HANDLE = 48f
        private const val EARLY = 4f

        /** The handle's icon, CSS px. From 2026.12 a row is as high as it needs. */
        const val ICON = 24f

        /** Its place at the row's end from 2026.12, CSS px: the icon and 4 px on each side. */
        const val SLOT = 32f

        const val UP = "ui.panel.config.automation.editor.move_up"
        const val DOWN = "ui.panel.config.automation.editor.move_down"
        const val FAILED = "ui.panel.config.areas.dialog.reorder_failed"
    }
}

/** A row's drag handle. Without a finger: "Move up" and "Move down" for TalkBack, Alt and an arrow on a keyboard. */
@SuppressLint("ViewConstructor")
internal class TodoHandle(context: Context, val uid: String) : FrameLayout(context), DragControl {
    var touched: (MotionEvent) -> Unit = {}
    var stepped: (Int) -> Boolean = { false }

    @SuppressLint("ClickableViewAccessibility") // A tap does nothing here.
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (isEnabled) touched(ev)
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!isEnabled) return
        info.addAction(AccessibilityAction(android.R.id.accessibilityActionScrollUp, HaText.ui(TodoReorder.UP)))
        info.addAction(AccessibilityAction(android.R.id.accessibilityActionScrollDown, HaText.ui(TodoReorder.DOWN)))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when {
        !isEnabled -> super.performAccessibilityAction(action, arguments)
        action == android.R.id.accessibilityActionScrollUp -> stepped(-1)
        action == android.R.id.accessibilityActionScrollDown -> stepped(1)
        else -> super.performAccessibilityAction(action, arguments)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val by = when (keyCode) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        if (by == 0 || !event.isAltPressed || !isEnabled) return super.onKeyDown(keyCode, event)
        stepped(by)
        return true
    }
}

/**
 * Drags one of [box]'s rows up and down under a finger. The row and those that make room for it are only moved
 * (`translationY`), so no frame lays anything out. [dropped] gets the row's place before and after.
 */
internal class TodoDrag(private val ctx: VitroCardContext, private val box: LinearLayout, private val dropped: (from: Int, to: Int) -> Unit) {
    private val slop = ViewConfiguration.get(ctx.context).scaledTouchSlop
    private val at = IntArray(2)

    /** The handle that's held, and by which finger: another one on it changes nothing. */
    private var held: View? = null
    private var finger = 0
    private var downX = 0f
    private var downY = 0f
    private var fingerY = 0f

    /** The finger's place in the row, from its top. */
    private var grip = 0f
    private var row: View? = null
    private var from = 0
    private var to = 0
    private var rows: List<View> = emptyList()

    /** How far each of [rows] is on its way to make room, px. */
    private var room = IntArray(0)
    private var plain: Look? = null

    /** What a dragged row looked like before. */
    private class Look(val background: Drawable?, val foreground: Drawable?, val layer: Int)

    val active: Boolean get() = row != null

    fun touch(v: View, ev: MotionEvent) {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (active) return // another finger, on another handle
            held = v
            finger = ev.getPointerId(0)
            downX = ev.rawX
            downY = ev.rawY
            // The page doesn't scroll under it.
            v.parent?.requestDisallowInterceptTouchEvent(true)
            return
        }
        val i = ev.findPointerIndex(finger)
        if (held !== v || i < 0) return
        // `rawX` and `rawY` are the first finger's of those that are down.
        val x = ev.rawX + ev.getX(i) - ev.x
        val y = ev.rawY + ev.getY(i) - ev.y
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                fingerY = y
                // In any direction: whoever takes the handle wants to drag.
                if (!active && (abs(y - downY) > slop || abs(x - downX) > slop)) start(v)
                if (row === v) place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (ev.actionIndex == i) {
                held = null
                if (row !== v) return
                fingerY = y
                place()
                val (a, b) = from to to
                stop()
                dropped(a, b)
            }
            MotionEvent.ACTION_CANCEL -> {
                held = null
                if (row !== v) return
                stop()
                dropped(from, from)
            }
        }
    }

    /** The row goes back. False when none was dragged. */
    fun cancel(): Boolean {
        held = null
        if (!active) return false
        stop()
        return true
    }

    private fun start(v: View) {
        rows = (0 until box.childCount).map(box::getChildAt)
        room = IntArray(rows.size)
        from = rows.indexOf(v).takeIf { it >= 0 } ?: return
        to = from
        row = v
        box.getLocationOnScreen(at)
        grip = downY - at[1] - v.top
        plain = Look(v.background, v.foreground, v.layerType)
        val radius = 4f * ctx.dp
        // `.sortable-drag`'s card color and `.sortable-ghost`'s ring. No shadow: with a finger Home Assistant shows none either.
        v.background = GradientDrawable().apply { setColor(ctx.theme.plainCardColor); cornerRadius = radius }
        v.foreground = GradientDrawable().apply { setStroke(ctx.px(2f), ctx.theme.primaryColor); cornerRadius = radius }
        // Over the others all the same.
        v.outlineProvider = null
        v.elevation = 6f * ctx.dp
        // Its texts are drawn once, however far it goes.
        v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        scrolledAt = 0L
        box.postOnAnimation(scroll)
    }

    private fun stop() {
        box.removeCallbacks(scroll)
        for (r in rows) { r.animate().cancel(); r.translationY = 0f }
        row?.run {
            plain?.let { background = it.background; foreground = it.foreground; setLayerType(it.layer, null) }
            elevation = 0f
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        rows = emptyList()
        row = null
        plain = null
    }

    /** Puts the row under the finger, inside the list, and lets the others make room: each once half of it is covered. */
    private fun place() {
        val v = row ?: return
        box.getLocationOnScreen(at)
        val top = (fingerY - at[1] - grip).coerceIn(rows.first().top.toFloat(), (rows.last().bottom - v.height).toFloat().coerceAtLeast(rows.first().top.toFloat()))
        v.translationY = top - v.top
        val now = rows.indices.count { it < from && rows[it].run { this.top + height / 2f } < top } +
            rows.indices.count { it > from && rows[it].run { this.top + height / 2f } < top + v.height }
        if (now == to) return
        to = now
        for ((i, r) in rows.withIndex()) {
            if (r === v) continue
            val by = if (i in to until from) v.height else if (i in from + 1..to) -v.height else 0
            // Only one that has somewhere to go: thirty animations at a time cost an S1 frames (#4355).
            if (by == room[i]) continue
            room[i] = by
            r.animate().translationY(by.toFloat()).setDuration(ROOM_MS).start()
        }
    }

    // --- near an edge, what scrolls the card scrolls on

    private var scrolledAt = 0L
    private var rest = 0f
    private val scroll = object : Runnable {
        override fun run() {
            if (!active) return
            val now = android.os.SystemClock.uptimeMillis()
            val ms = if (scrolledAt == 0L) 0L else (now - scrolledAt).coerceAtMost(MAX_FRAME_MS)
            scrolledAt = now
            follow(ms)
            box.postOnAnimation(this)
        }
    }

    private fun follow(ms: Long) {
        val v = generateSequence(box.parent) { it.parent }.filterIsInstance<View>()
            .firstOrNull { it.canScrollVertically(-1) || it.canScrollVertically(1) } ?: return
        v.getLocationOnScreen(at)
        val top = at[1]
        val bottom = top + v.height
        val zone = EDGE * ctx.dp
        box.getLocationOnScreen(at)
        // Only while there's more of the list that way.
        val deep = when {
            fingerY < top + zone && at[1] < top -> (fingerY - top - zone) / zone
            fingerY > bottom - zone && at[1] + box.height > bottom -> (fingerY - bottom + zone) / zone
            else -> 0f
        }.coerceIn(-1f, 1f)
        if (deep == 0f) { rest = 0f; return }
        rest += deep * SPEED * ctx.dp * ms / 1000f
        val px = rest.toInt()
        rest -= px
        if (px == 0 || !v.canScrollVertically(px)) return
        v.scrollBy(0, px)
        place()
    }

    private companion object {
        /** `ha-sortable`'s `animation`. */
        const val ROOM_MS = 150L

        /** Sortable's `scrollSensitivity`, CSS px, and its `scrollSpeed` of 20 every 24 ms, at the very edge. */
        const val EDGE = 30f
        const val SPEED = 833f
        const val MAX_FRAME_MS = 50L
    }
}
