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
import dev.glassworks.engine.vitro.cards.CalendarPanelOptions
import dev.glassworks.engine.vitro.cards.CalendarCardView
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
import dev.glassworks.engine.vitro.data.subscriptionDisconnected
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.BottomCover
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaCheckbox
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.RoomyScrollView
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.applySidebarInset
import dev.glassworks.engine.vitro.ui.sidebarSafeSides
import dev.glassworks.engine.vitro.ui.headerText
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import dev.glassworks.web.HaPageStorage
import org.json.JSONArray
import org.json.JSONObject

/** ha-panel-calendar. Its picker follows the available entities, even those the user has unchecked. */
internal class CalendarPanelView(
    private val ctx: VitroCardContext,
    private val restored: Restored? = null,
    private val frontend: (String) -> Unit,
) : NativePanelView(ctx) {
    constructor(ctx: VitroCardContext, frontend: (String) -> Unit) : this(ctx, null, frontend)
    internal class Restored(val anchor: Long?, val initialView: String?, val excluded: Set<String>, val listScrollY: Int)

    override val sidebarPath = "calendar"
    override val pageName get() = HaText.ui("panel.calendar")
    private val theme = ctx.theme
    private val modern = HaRelease.has(HaChange.CALENDAR_LIST_OPTIONS, ctx.haConfig())
    private val title = HaText.ui("ui.components.calendar.my_calendars")
    private val createLabel = HaText.ui("ui.components.calendar.create_calendar")
    private val admin get() = ctx.haUser().optBoolean("is_admin")
    private val excluded = restored?.excluded?.toMutableSet() ?: calendarExclusions(ctx.pageStorage()?.optString(EXCLUDED))
    private var choices = emptyList<CalendarChoice>()
    private var options: CalendarPanelOptions? = null
    private var card: CalendarCardView? = null
    internal var report = CompatReport(emptyList())
        private set
    private var palette = emptyMap<String, Int>()
    private val rows = mutableSetOf<CalendarRow>()
    private val popup = HaDropdownPopup()
    private var stopWatching: (() -> Unit)? = null
    private var release: (() -> Unit)? = null
    private var followed = emptySet<String>()
    private var discovered: Set<String>? = null

    /** The store's calendars that weren't in Home Assistant's answer, until it sends them again. */
    private var gone = emptyMap<String, EntityState>()
    private var generation = 0

    /** Home Assistant has started, as this connection's config says. Until then its states leave out what isn't loaded. */
    private var running = false
    private var asking = false
    private val timeout = Runnable { if (card == null && isAttachedToWindow) handOff() }
    private val refresh = Runnable { if (isAttachedToWindow && !leaving) update() }
    override val isLoading get() = card?.panelReady != true || followed.any { !ctx.store.isAnswered(it) }

    private val bar = MirrorLinearLayout(context)
    private val lead: FrameLayout = iconButton("mdi:menu", HaText.ui("ui.sidebar.sidebar_toggle")) {
        (parent as? VitroView)?.sidebar?.toggle(byCard = true) ?: handOff()
    }
    private val heading = label(title, PageSize.XL, theme.headerText(panel = true), ctx.pageWeight(PageWeight.NORMAL))
    private val pickerName = label(title, PageSize.L, theme.color("ha-color-on-primary-loud"), ctx.pageWeight(PageWeight.MEDIUM))
    private val picker = TwoPanePicker(ctx, heading, pickerName)
    private val pane = LinearLayout(context).apply { orientation = VERTICAL }
    private val lists = LinearLayout(context).apply { orientation = VERTICAL }
    private val listScroll = RoomyScrollView(context)
    private val listScrollRestore = PanelScrollRestore()
    private val column = FrameLayout(context)
    private val add = plusButton(HaText.ui("ui.components.calendar.event.add"), large = true) { if (choices.any { it.create }) handOff() }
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
        picker.apply {
            VitroAccess.role(this, A11yRole.BUTTON, title)
            setOnClickListener { showPicker() }
        }
        bar.addView(FrameLayout(context).apply {
            addView(picker, FrameLayout.LayoutParams(WRAP_CONTENT, px(40), Gravity.CENTER_VERTICAL or
                if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT))
        }, LayoutParams(0, MATCH_PARENT, 1f))
        bar.addView(iconButton("mdi:refresh", HaText.ui("ui.common.refresh")) { discover(); card?.refreshPanel() }, LayoutParams(px(48), px(48)))
        addView(bar, LayoutParams(MATCH_PARENT, px(56)))
        val body = MirrorLinearLayout(context)
        listScroll.addView(lists, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        pane.addView(listScroll, LayoutParams(MATCH_PARENT, 0, 1f))
        body.addView(pane, LayoutParams(px(250) - px(1), MATCH_PARENT))
        body.addView(View(context).apply { setBackgroundColor(theme.dividerColor) }, LayoutParams(px(1), MATCH_PARENT))
        body.addView(TwoPaneContent(ctx, add).apply {
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(add, FrameLayout.LayoutParams(WRAP_CONTENT, px(48), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = px(16)
                bottomMargin = px(16)
            })
        }, LayoutParams(0, MATCH_PARENT, 1f))
        add.visibility = GONE
        addView(body, LayoutParams(MATCH_PARENT, 0, 1f))
        restored?.let { listScrollRestore.restore(listScroll, it.listScrollY) }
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
        options?.wide = desktop(width)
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
        if (changed && card == null && width > 0) ctx.main.post(refresh)
        lifted = BottomCover.lift(add, cover, lifted)
    }

    override fun applyBottomCover(area: Rect?) {
        cover = area
        lifted = BottomCover.lift(add, cover, lifted)
        listScroll.endRoom.cover(area)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val store = ctx.store
        val states = store.subscribeAny { ids -> if (ids.any { it.startsWith("calendar.") }) ctx.main.post(refresh) }
        var registered = registeredCalendars()
        val display = store.subscribe(EntityStore.DISPLAY_KEY) {
            ctx.main.post {
                val now = registeredCalendars()
                if (now != registered) { registered = now; discover() }
            }
            ctx.main.post(refresh)
        }
        val snapshot = store.subscribeSnapshot { ctx.main.post(refresh) }
        // Until this connection's config says it runs, Home Assistant may be starting.
        val connection = ctx.watchConnection { up -> ctx.main.post { running = false; if (up) discover() } }
        // hass.states grows while Home Assistant starts. A calendar without a registry entry is only there.
        running = runs(ctx.haConfig())
        val config = ctx.watchConfig { next ->
            ctx.main.post {
                val started = !running && runs(next)
                running = runs(next)
                // A question still out reached Home Assistant after the one this config answers, so it ran by then.
                if (started && !asking) discover()
                if (started) refresh.run()
            }
        }
        stopWatching = { states(); display(); snapshot(); connection(); config() }
        if (card == null) ctx.main.postDelayed(timeout, 5000L)
        discover()
        update()
    }

    private fun registeredCalendars() = HaDisplay.registry.keys.filterTo(mutableSetOf()) { it.startsWith("calendar.") }

    private fun runs(config: JSONObject) = config.optString("state", "RUNNING") == "RUNNING"

    /** Asks which calendars there are, when the store follows only some entities. The newest answer counts. */
    private fun discover() {
        val store = ctx.store
        if (!isAttachedToWindow || leaving || store.answeredAll) return
        val gen = ++generation
        asking = true
        // As it was when asked: what another subscription brings before the answer is newer than the answer.
        val had = store.orderedIds().filter { it.startsWith("calendar.") }.mapNotNull { store[it] }
        ctx.callWs(JSONObject().put("type", "get_states")) { ok, result, error ->
            val ids = if (ok && result is JSONArray) calendarStateIds(result) else null
            val lost = !ok && (subscriptionDisconnected(error) || !ctx.haConnected())
            ctx.main.post {
                if (gen != generation) return@post
                asking = false
                if (leaving || store.answeredAll) return@post
                if (ids != null) {
                    val before = discovered?.takeUnless { running }
                    discovered = before.orEmpty() + ids
                    gone = if (before != null) gone - ids else had.filter { it.entityId !in ids }.associateBy { it.entityId }
                    update()
                } else if (discovered == null && !lost) handOff() // One lost with the connection is asked again, until [timeout].
            }
        }
    }

    override fun stop() {
        generation++
        asking = false
        discovered = null
        ctx.main.removeCallbacks(timeout)
        stopWatching?.invoke()
        stopWatching = null
        release?.invoke()
        release = null
        followed = emptySet()
        popup.dismiss()
        listScrollRestore.cancel()
        ctx.main.removeCallbacks(refresh)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun accessChanged(allowed: Boolean) {
        if (!allowed) handOff() else rebuildPicker()
    }

    override fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? =
        if (leaving) null else CalendarPanelView(
            ctx,
            Restored(
                options?.anchor ?: restored?.anchor,
                options?.initialView ?: restored?.initialView,
                excluded.toSet(),
                listScrollRestore.target(listScroll),
            ),
            frontend,
        )

    private fun handOff() {
        if (leaving) return
        leaving = true
        frontend("/calendar")
    }

    private fun desktop(width: Int) = width + ((layoutParams as? FrameLayout.LayoutParams)?.marginStart ?: 0) > px(870)

    /** A dashboard may have subscribed to just its own entities. Borrow the rest of this domain until detach. */
    private fun update() {
        val ids = if (ctx.store.answeredAll) emptySet() else {
            val states = discovered ?: return
            states + registeredCalendars()
        }
        if (ids != followed) {
            val before = release
            followed = ids
            release = if (ids.isEmpty()) null else ctx.session.followWhile(ids)
            before?.invoke()
        }
        if (width == 0 || card == null && ids.any { !ctx.store.isAnswered(it) }) return
        val listed = ctx.calendarChoices(if (ctx.store.answeredAll) emptyMap() else gone)
        // As HA's page, which doesn't list them again for a state: those on it stay until Home Assistant runs.
        val next = if (running || card == null) listed
            else (listed + choices.filter { old -> listed.none { it.id == old.id } }).sortedBy { it.id }
        if (card != null && choices.size == next.size && choices.indices.all { choices[it].sameCalendar(next[it]) }) {
            if (choices != next) {
                choices = next
                rows.forEach { it.render() }
            }
            return
        }
        choices = next
        rebuildPicker()
        install(desktop(width))
    }

    private fun install(wide: Boolean) {
        val old = options
        val ids = choices.map { it.id }
        val next = CalendarPanelOptions(ids, excluded, wide, HaRelease.has(HaChange.CALENDAR_MONTH_ORDER, ctx.haConfig()),
            { id -> choices.firstOrNull { it.id == id }?.name ?: id },
            { color ->
                val colors = ids.associateWith(color)
                if (palette != colors) { palette = colors; rows.forEach { it.render() } }
            }, ::handOff)
        next.anchor = old?.anchor ?: restored?.anchor ?: ctx.now()
        (old?.initialView ?: restored?.initialView)?.let { next.initialView = it }
        options = next
        column.removeAllViews()
        val config = LovelaceParser.parseCard(JSONObject().put("type", "calendar").put("entities", JSONArray(ids)))
        report = if (ids.isEmpty()) CompatReport(emptyList()) else CompatChecker.checkPanelCard(sidebarPath, config)
        if (report.islands.isNotEmpty()) {
            post { if (isAttachedToWindow && options === next) handOff() }
            return
        }
        card = CalendarCardView(ctx, config, next).also { column.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        add.visibility = if (choices.any { it.create }) VISIBLE else GONE
        ctx.main.removeCallbacks(timeout)
    }

    private fun toggle(id: String) {
        if (leaving || choices.none { it.id == id }) return
        val selected = excluded.remove(id)
        if (!selected) excluded.add(id)
        card?.selectCalendar(id, selected)
        HaPageStorage.changeLater(context, ctx.haBase, EXCLUDED, JSONArray(excluded).toString(), ctx.session.pageContext)
        rows.forEach { if (it.calendarId == id) it.render() }
    }

    private fun showPicker() {
        val footer = if (admin) HaDropdownPopup.Action("plus", createLabel) { if (admin) handOff() } else null
        popup.checks(picker, theme, choices.indices.map { CalendarRow(it, false) }, footer)
    }

    private fun rebuildPicker() {
        popup.dismiss()
        lists.removeAllViews()
        for (i in choices.indices) lists.addView(CalendarRow(i, modern), LayoutParams(MATCH_PARENT, px(if (modern) 48 else 40)))
        if (pane.childCount > 1) pane.removeViewAt(1)
        if (!admin) return
        val create = plusButton(createLabel, false) { if (admin) handOff() }
        pane.addView(create, LayoutParams(if (modern) WRAP_CONTENT else MATCH_PARENT, px(if (modern) 40 else 48)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = if (modern) px(8) else 0
            bottomMargin = px(if (modern) 16 else 8)
        })
    }

    private inner class CalendarRow(private val index: Int, private val end: Boolean) : MirrorLinearLayout(ctx.context) {
        val calendarId = choices[index].id
        private val check = MdiIconView(context)
        private val box = FrameLayout(context)
        private val glyph = MdiIconView(context)
        init {
            gravity = Gravity.CENTER_VERTICAL
            // ha-list-item-option pads its row by 16 px, the older dropdown item by 12.
            val side = px(if (end) 16 else 12)
            setPadding(side, 0, side, 0)
            if (!end) addView(check, LayoutParams(px(20), px(20)).apply { marginEnd = px(8) })
            addView(glyph, LayoutParams(px(24), px(24)))
            val name = choices[index].name
            addView(label(name, PageSize.M, theme.primaryTextColor, Inter.REGULAR), LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = px(if (end) 16 else 10)
            })
            if (end) addView(box, LayoutParams(px(20), px(20)))
            VitroAccess.role(this, A11yRole.CHECKBOX, name) { calendarId !in excluded }
            setOnClickListener { if (isAttachedToWindow) toggle(calendarId) }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            rows.add(this)
            render()
        }

        override fun onDetachedFromWindow() {
            rows.remove(this)
            super.onDetachedFromWindow()
        }

        fun render() {
            val choice = choices.getOrNull(index)?.takeIf { it.id == calendarId } ?: return
            glyph.setIcon(choice.icon, palette[calendarId] ?: theme.secondaryTextColor)
            val checked = calendarId !in excluded
            if (end && (box.childCount == 0 || isSelected != checked)) {
                box.removeAllViews()
                box.addView(HaCheckbox(ctx, checked, mixed = false))
            }
            isSelected = checked
            check.setIcon("mdi:check", theme.primaryColor)
            check.visibility = if (checked) VISIBLE else INVISIBLE
        }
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
        HaButton(ctx, accent = large, filled = !large && modern, labelSize = ctx.pageSize(if (large) PageSize.L else PageSize.M)).apply {
            setLabel(words)
            setStartIcon("mdi:plus")
            VitroAccess.role(this, A11yRole.BUTTON, words)
            setOnClickListener { action() }
        }

    private companion object {
        const val EXCLUDED = "deSelectedCalendars"
    }
}
