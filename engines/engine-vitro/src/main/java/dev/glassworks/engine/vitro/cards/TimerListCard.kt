/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ListedTimer
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.RowSpill
import dev.glassworks.engine.vitro.ui.SpillTouch
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.max

/** `TimerListEntityFeature`: what a `timer_list` entity takes. */
internal object TimerListFeature {
    const val CREATE = 1
    const val PAUSE = 2
    const val CANCEL = 4
    const val ADD_TIME = 8
    const val REMOVE = 16
}

/**
 * HA 2026.12's `timer-list` card (`hui-timer-list-card.ts`, `ha-timer-list.ts`): the timers of a `timer_list` entity, live, each with the
 * time it has left, its name, a bar, and the buttons the entity takes: a minute more, pause or resume, and cancel (remove, once it has
 * finished). Over them a button that opens [TimerListCreateDialog], unless `hide_create`.
 *
 * It counts down on this device's clock between Home Assistant's messages, once a second while a timer runs and only while the card can
 * be seen. Nothing starts, stops or changes a timer but a tap.
 */
class TimerListCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val entityId = config.entity.orEmpty()
    private val column = CssColumn(ctx.context)
    private val list = CssColumn(ctx.context)
    private val rows = LinkedHashMap<String, Row>()
    private val create: HaButton? = if (truthy(config.raw.opt("hide_create"))) null else HaButton(ctx, accent = false, filled = true, wraps = true).apply {
        centersContent = true
        setLabel(HaText.ui("ui.components.timer-list.add_timer"))
        setStartIcon("mdi:plus")
        setGuardedClickListener { if (isEnabled) TimerListCreateDialog.show(ctx, entityId) }
    }
    private val message = cssText(ctx, ctx.pageSize(PageSize.M), ctx.secondaryInk).apply {
        gravity = Gravity.CENTER
        cssWrap()
        ctx.onColors(this) { setTextColor(ctx.secondaryInk) }
    }

    private var state: EntityState? = null

    /** Home Assistant's timers; null until they're here. */
    private var timers: List<ListedTimer>? = null
    private var unsubscribe: (() -> Unit)? = null

    /** What the rows show, for a second that only moves their time on. */
    private var listed: List<ListedTimer>? = null

    /** How many times the card was drawn in full, and how often only its times were (tests). */
    internal var draws = 0
        private set
    internal var seconds = 0
        private set

    /** Counts the subscriptions: what an ended one still brings is dropped. */
    private var turn = 0
    private val tick = PausableTimer(ctx.main) { guarded("tick") { countDown() } }

    /** Every button's: a tap moves its timer in the list, or takes it away, and the next one comes up under the finger. */
    private val repeats = TodoRepeatTaps(ctx.px(TAP_SLOP))

    /** The entity went away since the card subscribed. Set on the store's thread. */
    private val wentAway = AtomicBoolean()

    override val exactHeightPx: Float
        get() = paddingTop + paddingBottom + column.exactHeightPx

    init {
        config.title?.takeIf { it.isNotEmpty() }?.let { column.addView(haCardHeader(ctx, it), ctx.cssRow(MATCH_PARENT)) }
        val content = object : CssColumn(ctx.context) {
            override fun exactOf(c: View): Double = if (c === message) message.exactTextPx(LINE * message.textSize).toDouble() else super.exactOf(c)
        }
        content.cssPadding(ctx, ctx.px(16f), 16f, ctx.px(16f), 16f)
        create?.let { content.addView(it, ctx.cssRow(MATCH_PARENT, 40f, bottom = 16f)) }
        content.addView(message, ctx.cssRow(MATCH_PARENT, top = 16f, bottom = 16f))
        content.addView(list, ctx.cssRow(MATCH_PARENT))
        column.addView(content, ctx.cssRow(MATCH_PARENT))
        addView(column, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        observe(entityId) { s ->
            state = s
            if (!showEntityNotFound(entityId, s)) render()
            subscribe()
        }
        // [observe] tells a card that's out of sight only the last state, so one that went and came back meanwhile is noticed here.
        renewing {
            ctx.store.subscribe(entityId) { s ->
                if (s == null || s.state == "unavailable") wentAway.set(true)
                else if (wentAway.get()) ctx.main.post { guardedCallback("timers") { subscribe() } }
            }
        }
    }

    private val unavailable get() = state?.state == "unavailable"

    /**
     * `_updateSubscription`: Home Assistant takes no subscription to an unavailable entity, and drops the one it has as the entity goes
     * away, without a word: the one that comes back needs a new one. One it refused is asked for again when the entity changes.
     */
    private fun subscribe() {
        // Before the state is read: one that goes away from here on is noticed the next time.
        val again = wentAway.getAndSet(false)
        val now = ctx.store[entityId]
        val wanted = isAttachedToWindow && failure == null && now != null && now.state != "unavailable"
        if (unsubscribe != null && (!wanted || again)) end()
        if (!wanted || unsubscribe != null) return
        val mine = ++turn
        fun here(run: () -> Unit) = ctx.main.post { if (mine == turn) guardedCallback("timers", run) }
        val request = JSONObject().put("type", "timer_list/item/subscribe").put("entity_id", entityId)
        unsubscribe = ctx.whileShown.subscribeWs(request, { event ->
            here {
                timers = ListedTimer.apply(timers.orEmpty(), event)
                render()
            }
        }, { error -> if (error != null) here { end() } })
    }

    private fun end() {
        turn++
        unsubscribe?.invoke()
        unsubscribe = null
        timers = null
        if (failure == null) render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        subscribe()
        render()
    }

    override fun onDetachedFromWindow() {
        turn++
        unsubscribe?.invoke()
        unsubscribe = null
        tick.cancel()
        super.onDetachedFromWindow()
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        tick.setPaused(paused)
    }

    /** Hidden by its `visibility`, or with what holds it: it rests, and shows the time that is as it comes back. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) tick.cancel() else if (!tick.isScheduled && failure == null) render()
    }

    override fun onCardFailed() {
        super.onCardFailed()
        end()
        tick.cancel()
    }

    /** Whether the next second is waited for (tests). */
    internal val ticking: Boolean get() = tick.isPosted

    /** A second later: the times and bars alone, unless a timer came, went or changed its place. */
    private fun countDown() {
        val now = ctx.now()
        val shown = timers?.takeIf { !unavailable }?.let { ListedTimer.shown(it, now) }
        if (shown == null || shown != listed) return render()
        seconds++
        for (row in rows.values) row.count(now)
        waitForNext(shown, now)
    }

    private fun waitForNext(shown: List<ListedTimer>, now: Long) {
        val next = if (isAttachedToWindow && isShown) ListedTimer.nextChange(shown, now) else null
        if (next == null) tick.cancel() else tick.schedule(next)
    }

    private fun render() {
        draws++
        val now = ctx.now()
        val s = state
        val shown = if (unavailable) emptyList() else timers?.let { ListedTimer.shown(it, now) }
        create?.visibility = if (s.supports(TimerListFeature.CREATE)) VISIBLE else GONE
        create?.setState(enabled = !unavailable, loading = false)
        say(when {
            unavailable -> HaText.ui("state.default.unavailable")
            shown != null && shown.isEmpty() -> HaText.ui("ui.components.timer-list.no_timers")
            else -> null
        })
        place(shown.orEmpty())
        for (t in shown.orEmpty()) rows.getValue(t.id).bind(t, s, now)
        list.visibility = if (shown.isNullOrEmpty()) GONE else VISIBLE
        listed = shown
        waitForNext(shown.orEmpty(), now)
    }

    private fun say(words: String?) {
        message.visibility = if (words == null) GONE else VISIBLE
        if (words == null || message.text.toString() == words) return
        message.text = words
        lineBox(ctx, message, ctx.pageSize(PageSize.M), LINE, cumulative = true)
    }

    /** A row stays its timer's, wherever that goes in the list. */
    private fun place(shown: List<ListedTimer>) {
        if (shown.map { it.id } == rows.keys.toList()) return
        val before = HashMap(rows)
        rows.clear()
        list.removeAllViews()
        for (t in shown) {
            val row = before[t.id] ?: Row()
            list.addView(row, ctx.cssRow(MATCH_PARENT, top = if (rows.isEmpty()) 0f else 16f))
            rows[t.id] = row
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) repeats.down(ev.rawX, ev.rawY)
        return super.dispatchTouchEvent(ev)
    }

    private fun call(action: String, timer: ListedTimer, duration: JSONObject? = null) {
        val data = JSONObject().put("timer_id", timer.id)
        if (duration != null) data.put("duration", duration)
        ctx.callService("timer_list", action, data, JSONObject().put("entity_id", entityId))
    }

    /** One timer: a line with its time over its name and its buttons, and the bar under it. */
    internal inner class Row : CssColumn(ctx.context) {
        private lateinit var timer: ListedTimer
        private val timeCss = ctx.pageSize(PageSize.XXL)
        private val nameCss = ctx.pageSize(PageSize.M)
        val time: TextView = words(timeCss).apply { fontFeatureSettings = "tnum" }
        val name: TextView = words(nameCss).apply { ellipsize = TextUtils.TruncateAt.END }
        val addMinute = HaButton(ctx, accent = false, small = true).apply {
            setLabel(HaText.ui("ui.components.timer-list.add_minute_short"))
            setGuardedClickListener { if (!repeats.toggle(timer.id)) call("add_time", timer, JSONObject().put("minutes", 1)) }
        }
        val pause = iconButton {
            if (!repeats.toggle(timer.id)) call(if (timer.status == ListedTimer.Status.PAUSED) "unpause_timer" else "pause_timer", timer)
        }

        // Both are told of each tap. Here the same timer's second tap is one too many as well.
        val end = iconButton {
            val moved = repeats.toggle(timer.id)
            if (!repeats.delete() && !moved) call(if (timer.status == ListedTimer.Status.FINISHED) "remove_timer" else "cancel_timer", timer)
        }
        val bar = TimerBar(ctx)
        val line = Line()

        /**
         * `.row`: the name has what the buttons leave, down to nothing, and is cut to that. The buttons give nothing up, and the time
         * neither: in a card too narrow for them they lie over it and run past the card's edge, where they take their taps too.
         */
        inner class Line : ViewGroup(ctx.context), SpillTouch.Told {
            /** How far down the name's line starts, and how high the two lines are, px. */
            var below = 0f
            var words = 0f
            private val spill = RowSpill(this)
            private val buttons get() = listOf(addMinute, pause, end).filter { it.visibility == VISIBLE }

            /** How far the last button is past the line's end, px. */
            var over = 0
                private set

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                for (b in buttons) {
                    val lp = b.layoutParams
                    b.measure(if (lp.width > 0) MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY) else free, MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY))
                }
                val taken = buttons.sumOf { it.measuredWidth }
                val left = max(0, width - taken)
                name.measure(MeasureSpec.makeMeasureSpec(left, MeasureSpec.EXACTLY), free)
                time.measure(MeasureSpec.makeMeasureSpec(max(left, timeNeeds()), MeasureSpec.EXACTLY), free)
                over = max(0, taken - width)
                spill.set(over > 0)
                setMeasuredDimension(width, MeasureSpec.getSize(heightMeasureSpec))
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                spill.attached()
            }

            override fun onDetachedFromWindow() {
                spill.detached()
                super.onDetachedFromWindow()
            }

            /** One past the card's edge never comes through the card. */
            override fun spillTouched(down: MotionEvent) = repeats.down(down.rawX, down.rawY)

            fun timeNeeds() = ceil(CssFlex.width(time)).toInt()

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                val rtl = pageRtl(this)
                fun put(v: View, start: Int, top: Int) {
                    val x = if (rtl) width - start - v.measuredWidth else start
                    v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight)
                }
                val top = (height - words) / 2
                put(time, 0, Math.round(top))
                put(name, 0, Math.round(top + below))
                var x = name.measuredWidth
                for (button in buttons) {
                    put(button, x, (height - button.measuredHeight) / 2)
                    x += button.measuredWidth
                }
            }
        }

        init {
            val timeLine = CONDENSED * timeCss * ctx.theme.fontScale
            val nameLine = LINE * nameCss * ctx.theme.fontScale
            line.addView(time, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            line.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            line.addView(addMinute, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(32f)))
            for (b in listOf(pause, end)) line.addView(b, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
            line.below = timeLine * ctx.dp
            line.words = (timeLine + nameLine) * ctx.dp
            addView(line, ctx.cssRow(MATCH_PARENT, max(48f, timeLine + nameLine)))
            addView(bar, ctx.cssRow(MATCH_PARENT, BAR, top = 4f))
        }

        private fun words(css: Float): TextView = cssText(ctx, css, ctx.primaryInk).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            maxLines = 1
            gravity = if (pageRtl(this@TimerListCardView)) Gravity.RIGHT else Gravity.LEFT
        }

        private fun iconButton(onTap: () -> Unit) = FrameLayout(ctx.context).apply {
            addView(MdiIconView(ctx.context), LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { onTap() }
            VitroAccess.role(this, A11yRole.BUTTON)
        }

        private fun FrameLayout.show(icon: String, label: String) {
            (getChildAt(0) as MdiIconView).setIcon(icon, ctx.primaryInk)
            contentDescription = label
        }

        private fun TextView.say(words: String, css: Float, lineHeight: Float) {
            if (text.toString() == words) return
            text = words
            lineBox(ctx, this, css, lineHeight, gecko = true)
        }

        /** Its time and its bar at [now]. */
        fun count(now: Long) {
            time.say(ListedTimer.clock(timer.remaining(now)), timeCss, CONDENSED)
            // It has the name's width, which a second never changes, but where that's less than it needs.
            if (line.timeNeeds() > time.width) line.requestLayout()
            bar.fraction = timer.fraction(now)
        }

        fun bind(t: ListedTimer, s: EntityState?, now: Long) {
            timer = t
            val paused = t.status == ListedTimer.Status.PAUSED
            val finished = t.status == ListedTimer.Status.FINISHED
            val label = t.label()
            count(now)
            time.setTextColor(if (finished) ctx.liveColor("error-color") else if (paused) ctx.secondaryInk else ctx.primaryInk)
            name.say(when {
                finished -> HaText.ui("ui.components.timer-list.finished_name", "name" to label)
                paused -> HaText.ui("ui.components.timer-list.paused_name", "name" to label)
                else -> label
            }, nameCss, LINE)
            name.setTextColor(ctx.secondaryInk)
            addMinute.visibility = if (!finished && s.supports(TimerListFeature.ADD_TIME)) VISIBLE else GONE
            pause.visibility = if (!finished && s.supports(TimerListFeature.PAUSE)) VISIBLE else GONE
            end.visibility = if (s.supports(if (finished) TimerListFeature.REMOVE else TimerListFeature.CANCEL)) VISIBLE else GONE
            // Each says whose it is: TalkBack comes to a button without the row around it.
            addMinute.contentDescription = "${HaText.ui("ui.components.timer-list.add_minute")}, $label"
            pause.show(if (paused) "mdi:play" else "mdi:pause", "${HaText.ui(if (paused) "ui.components.timer-list.resume" else "ui.components.timer-list.pause")}, $label")
            end.show("mdi:close", "${HaText.ui(if (finished) "ui.components.timer-list.remove" else "ui.components.timer-list.cancel")}, $label")
        }
    }

    internal val shownRows: List<Row> get() = rows.values.toList()
    internal val createButton: View? get() = create
    internal val says: String? get() = message.text.toString().takeIf { message.visibility == VISIBLE }

    private companion object {
        /** `--ha-line-height-normal` and `--ha-line-height-condensed`. */
        const val LINE = 1.6f
        const val CONDENSED = 1.2f

        /** `--ha-progress-bar-track-height`. */
        const val BAR = 4f

        /** How far apart the taps of one double tap are, dp, as on the to-do list. */
        const val TAP_SLOP = 32f
    }
}

/** `ha-progress-bar`: a pill in HA's neutral fill, filled from the inline start. It moves with the countdown, a step a second. */
internal class TimerBar(private val ctx: VitroCardContext) : View(ctx.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var fraction = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    init {
        // The time over it says the same.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ctx.onColors(this) { invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = ctx.livePaint("ha-color-fill-neutral-normal-hover")
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        val filled = width * fraction
        if (filled <= 0f) return
        paint.color = ctx.livePaint("ha-color-on-primary-normal")
        val rtl = pageRtl(this)
        // `overflow: hidden` on the pill: a start that's narrower than its round end is cut by it.
        canvas.save()
        canvas.clipRect(if (rtl) width - filled else 0f, 0f, if (rtl) width.toFloat() else filled, height.toFloat())
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        canvas.restore()
    }
}

internal object TimerListCardSpec : CardSpec(
    type = "timer-list",
    configError = { inDomain("timer_list") },
    build = { TimerListCardView(ctx, card) },
    // hui-timer-list-card's getCardSize. It has no getGridOptions.
    masonry = MasonrySize.Static { if (!raw.truthyText("title").isNullOrEmpty()) 4 else 3 },
    fullHeight = true,
)
