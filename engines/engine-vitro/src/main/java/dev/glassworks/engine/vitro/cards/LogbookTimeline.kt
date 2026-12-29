/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.plainCardColor
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter

/**
 * `ha-logbook-renderer` with `virtualize` (frontend 20261125.5), for the logbook card and the Logbook panel: the rows in
 * view only ([LogbookList]), newest first under their days, and the day of the first of them pinned over the top.
 */
internal class LogbookTimeline(
    private val ctx: VitroCardContext,
    private val rows: LogbookRows,
    /** How much of its entity's name a row has. */
    private val detail: () -> HaLogbook.NameDetail,
    /** Where the list's exact top lies past its whole px, px; null for a list at a whole one (the panel's). */
    private val origin: (() -> Float)? = null,
    /** Told whether the newest row is in view as that changes: Home Assistant adds new rows only then. */
    private val onTop: (Boolean) -> Unit = {},
) : FrameLayout(ctx.context) {
    var entries: List<LogbookEntry> = emptyList()
        private set

    /** What the line under the oldest row opens; null for no such line. */
    private var more: (() -> Unit)? = null
    private val adapter = Entries()
    private var snapshot: (() -> Unit)? = null
    /** Whether the newest row is in view. */
    var top = true
        private set

    /** The next rows start at the top: a ListView without rows can't be sent there, and would stay where the old ones were. */
    private var toTop = false

    val list = LogbookList(context) { origin?.invoke() ?: 0f }.apply {
        divider = null
        dividerHeight = 0
        selector = ColorDrawable(0)
        isVerticalScrollBarEnabled = false
        // The dashboard scrolls too: a drag here is the list's until the list ends.
        isNestedScrollingEnabled = true
        adapter = this@LogbookTimeline.adapter
    }

    /** `.floating-date`: on the card's color, and wrapping like the days in the list. */
    private val floating = rows.dateView("").apply {
        setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), ctx.px(8f))
        setBackgroundColor(ctx.theme.plainCardColor)
        // First in the page and drawn over the list.
        translationZ = 1f
        outlineProvider = null
    }

    init {
        rows.onPictures = ::refresh
        // Android tells TalkBack what's drawn over the list last, after every row (#4060).
        list.id = View.generateViewId()
        floating.accessibilityTraversalBefore = list.id
        addView(floating, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        addView(list, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                updateDate()
                readDate()
                if (visible > 0 && top != (first == 0)) {
                    top = first == 0
                    onTop(top)
                }
            }
        })
    }

    fun show(entries: List<LogbookEntry>, more: (() -> Unit)? = null) {
        this.entries = entries
        this.more = more
        fractions = FloatArray(entries.size) { Float.NaN }
        refresh()
        if (toTop && entries.isNotEmpty()) {
            toTop = false
            list.setSelection(0)
        }
    }

    /** Draws the rows in view again: what they're named after, or the day they're counted from, changed. */
    fun refresh() {
        adapter.notifyDataSetChanged()
        pinnedDay = null
        updateDate()
    }

    /** Follows nothing more: the card or the panel stops showing. The rows stay as they are. */
    fun stop() {
        rows.stop()
        snapshot?.invoke()
        snapshot = null
    }

    /** Empty, and at the top for the rows of a new start. */
    fun clear() {
        stop()
        top = true
        toTop = true
        show(emptyList())
    }

    private fun date(entry: LogbookEntry) = LogbookCardView.dateHeader((entry.whenSec * 1000).toLong(), ctx.now(), HaLocale.timeZone())

    /** The day the pinned date says, and the one it was today then, in days; null to say it again. */
    private var pinnedDay: Pair<Long, Long>? = null

    /** How many times the pinned date was put into words (tests). */
    internal var datesWritten = 0
        private set

    /** Every frame of a scroll asks: only another day is put into words (#3827). */
    private fun updateDate() {
        val entry = entries.getOrNull(list.firstVisiblePosition) ?: entries.lastOrNull() ?: return
        val tz = HaLocale.timeZone()
        val days = LogbookCardView.dayOf((entry.whenSec * 1000).toLong(), tz) to LogbookCardView.dayOf(ctx.now(), tz)
        if (days == pinnedDay) return
        pinnedDay = days
        datesWritten++
        val label = date(entry)
        if (floating.tag == label) return
        floating.tag = label
        rows.setDate(floating, label)
    }

    /** TalkBack reads the pinned date only once the list's own line of that day has scrolled away: never both. */
    private fun readDate() {
        val item = list.getChildAt(0) as? LogbookItem
        val own = item?.getChildAt(0) as? LogbookDate
        val inSight = own != null && item.top + own.bottom > 0
        floating.importantForAccessibility = if (inSight) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        readDate()
        // `.floating-date` is at the list's exact top: one line's baseline snaps from there, as [LogbookDate]'s.
        val from = origin ?: return
        if (floating.lineCount != 1) return
        val dp = ctx.dp
        val line = GeckoSnap.baselineInLine(floating.paint, GeckoSnap.au(1.6f * ctx.pageCssPx(PageSize.M) * dp, dp), dp)
        floating.offsetTopAndBottom(GeckoSnap.snap(GeckoSnap.au(from() + 8f * dp, dp) + line, dp) - floating.top - floating.baseline)
    }

    /**
     * Each shown item's exact-top fraction ([LogbookItem.fraction]) by position, for the entries shown now. lit-virtualizer
     * puts an item at the sum of the measured heights above it, so the fraction is carried down from the item laid out
     * just above, which the ListView has measured when it asks for the next one. An item scrolled back into view keeps
     * the fraction it had; one never shown under a measured item starts at 0. Nothing off screen is measured. NaN is
     * "not known yet", so a known 0 stays one. Sized to the entries when they're shown.
     */
    private var fractions = FloatArray(0)

    /**
     * The fraction of the item at [position]. Both layouts stack so: the wide timeline's rows are whole px (72 CSS px at
     * least), and a narrow list row reports its exact height, its 22.4 and 19.2 CSS px lines unrounded, and puts its
     * lines and chevron where Gecko does from its exact top ([LogbookListLines], #3038).
     */
    private fun fractionAt(position: Int): Float {
        if (position == 0) return list.originOffset()
        val above = list.getChildAt(position - 1 - list.firstVisiblePosition) as? LogbookItem
        val cached = if (position < fractions.size) fractions[position] else Float.NaN
        val f = if (above != null && above.position == position - 1 && !above.isLayoutRequested) above.nextFraction
        else if (cached.isNaN()) 0f else cached
        if (position < fractions.size) fractions[position] = f
        return f
    }

    /** Follows an entity a row shows or names. When Home Assistant hasn't told about it yet, the rows in view are drawn again once it has. */
    private fun follow(entityId: String) {
        // The dashboard may not watch it. Asked for the entities scrolled into view only; and even for one with a state: a
        // dialog may have brought it, and takes it along when it closes.
        ctx.watchEntity(entityId)
        if (ctx.store.isAnswered(entityId)) return
        if (snapshot == null) snapshot = ctx.store.subscribeSnapshot {
            ctx.main.post {
                snapshot?.invoke() ?: return@post
                snapshot = null
                adapter.notifyDataSetChanged()
            }
        }
    }

    /** Like lit-virtualizer, each visible item owns its day's header if it starts the day. */
    private inner class Entries : BaseAdapter() {
        override fun getCount() = entries.size + if (more != null) 1 else 0
        override fun getItem(position: Int): Any? = entries.getOrNull(position)
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (position < entries.size) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val e = entries.getOrNull(position) ?: return (convertView as? TextView ?: moreView()).apply {
                // A recycled link may have been off screen when the parent answered.
                setTextColor(ctx.liveColor("primary-color"))
                setGuardedClickListener { more?.invoke() }
            }
            val tz = HaLocale.timeZone()
            val first = position == 0 || !LogbookCardView.sameDay(e, entries[position - 1], tz)
            val last = position == entries.lastIndex || !LogbookCardView.sameDay(e, entries[position + 1], tz)
            e.entityId?.let(::follow)
            HaLogbook.namedIn(e).forEach(::follow)
            // A row's trailing block may run past its end padding: only the list clips it.
            val box = convertView as? LogbookItem ?: LogbookItem(context).apply { clipChildren = false }
            box.removeAllViews()
            box.position = position
            box.fraction = fractionAt(position)
            if (first) box.addView(rows.dateView(date(e)), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val row = rows.row(e, first, last, detail())
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            return box
        }
    }

    /** Home Assistant's own "Show more", in its links' color, on a line a finger can hit. */
    private fun moreView(): TextView = extLabel(ctx, ctx.pageCssPx(PageSize.M), ctx.liveColor("primary-color"), Inter.MEDIUM).apply {
        ctx.onColors(this) { setTextColor(ctx.liveColor("primary-color")) }
        VitroAccess.role(this, A11yRole.BUTTON)
        text = HaText.ui("ui.dialogs.more_info_control.show_more")
        gravity = Gravity.CENTER
        minimumHeight = ctx.px(48f)
        layoutParams = AbsListView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    }
}

/**
 * The logbook's list. Its items stack from [originOffset], how far its exact top lies past its whole px: a card's title is
 * whole px of lines (43 for a 43.2 px title line), where Gecko's stack of them is not, so a card with a two-line title
 * starts its list 0.4 px lower than the px it sits on (`s-logbook-title-living-room`).
 */
internal class LogbookList(context: Context, val originOffset: () -> Float) : ListView(context), MeasuresFromOriginY {
    /** Items laid out already follow an origin that moved: a ListView asks its adapter only for new ones. */
    override fun layoutChildren() {
        if (firstVisiblePosition == 0) {
            var fraction = originOffset()
            for (i in 0 until childCount) {
                val item = getChildAt(i) as? LogbookItem ?: break
                if (item.fraction == fraction) break
                item.fraction = fraction
                item.measure(MeasureSpec.makeMeasureSpec(item.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                fraction = item.nextFraction
            }
        }
        super.layoutChildren()
    }
}
