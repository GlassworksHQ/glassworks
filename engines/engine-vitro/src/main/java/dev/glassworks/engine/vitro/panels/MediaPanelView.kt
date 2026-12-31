/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaDropdownPopup
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.cssWrap
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaOversize
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.BottomCover
import dev.glassworks.engine.vitro.ui.EndRoom
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.SafeArea
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.applySidebarInset
import dev.glassworks.engine.vitro.ui.headerBorder
import dev.glassworks.engine.vitro.ui.headerSurface
import dev.glassworks.engine.vitro.ui.headerText
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.sidebarSafeSides
import dev.glassworks.engine.vitro.ui.toolbarBottomPadding
import dev.glassworks.engine.vitro.ui.viewport
import dev.glassworks.web.HaPageStorage
import org.json.JSONObject

/**
 * ha-panel-media-browser for the one player it was opened for. It keeps the folder on screen and the one it was opened from,
 * as Home Assistant's page does, and for the others only how far they were scrolled. It plays on that player alone, once for
 * each tap. What it doesn't do itself (another player, searching, managing files) opens Home Assistant's page at the same folder, before anything is sent.
 */
@SuppressLint("ViewConstructor")
internal class MediaPanelView private constructor(
    private val ctx: VitroCardContext,
    private var route: MediaRoute,
    private val frontend: (String) -> Unit,
    private val restored: Restored?,
) : NativePanelView(ctx), MediaTaps {
    constructor(ctx: VitroCardContext, route: MediaRoute, frontend: (String) -> Unit) : this(ctx, route, frontend, null)
    internal class Restored(
        val folder: MediaFolder?,
        val failed: Boolean,
        val errorGone: Boolean,
        val errorWords: String,
        val kept: Pair<MediaRoute, MediaFolder>?,
        val places: Map<MediaRoute, Pair<Int, Int>>,
        val place: Pair<Int, Int>?,
        val filter: MediaHeader.TypedFilter?,
        val layout: MediaLayout,
        val playedAt: Long,
        val play: InFlightPlay?,
        val widthPx: Int,
    )

    internal class InFlightPlay(val at: Long, val spinAt: Long, val arriveAt: Long) {
        var refused = false
        var onRefuse: (() -> Unit)? = null
        fun refuse() {
            refused = true
            onRefuse?.invoke()
        }
    }

    val player = route.player
    override val sidebarPath = "media-browser"
    override val pageName get() = HaText.ui("panel.media_browser")
    override val isLoading get() = folder == null && !failed

    private val theme = ctx.theme
    private val modern = HaRelease.has(HaChange.MEDIA_PAGE_ROWS, ctx.haConfig())
    private val newest = HaRelease.has(HaChange.MEDIA_PAGE_ROOT_SEARCH, ctx.haConfig())
    private val admin get() = ctx.haUser().optBoolean("is_admin")
    private var layout = restored?.layout ?: MediaLayout.of(ctx.pageStorage()?.optString(MediaLayout.STORED))

    private var folder: MediaFolder? = restored?.folder
    private var failed = false
    private var errorState: Pair<Boolean, String>? = null
    private var kept: Pair<MediaRoute, MediaFolder>? = restored?.kept
    private val places = HashMap<MediaRoute, Pair<Int, Int>>().apply { restored?.places?.let(::putAll) }
    private var pendingPlace: Pair<Int, Int>? = restored?.place
    private var pendingFilter: MediaHeader.TypedFilter? = restored?.filter
    private var filter = MediaItem.fold(restored?.filter?.text.orEmpty())
    private var asked = 0
    private var playedAt = restored?.playedAt ?: -SAME_TAP_MS
    private var inFlightPlay: InFlightPlay? = null
    private val again = AskWhenBack(ctx)

    private val pictures: MediaPictures = MediaPictures(ctx, ::askAgain)
    private val popup = HaDropdownPopup()
    private val bar = TopBar(ctx)
    private val lead = icon(bar) { leave() }
    private val heading = mediaText(ctx, PageSize.XL, theme.headerText(panel = true)).apply {
        // HA's title is cut at its box, with no "…".
        ellipsize = null
        isSingleLine = true
        (this as? GeckoCutText)?.pageParagraph = true
    }
    private val manage = HaButton(ctx, accent = false, small = true, filled = true)
    private val body = FrameLayout(context)
    private val list: MediaList = MediaList(ctx, pictures, this, modern)
    private val room = EndRoom(list) { 0 }
    private var header: MediaHeader? = null
    private var message: View? = null
    private var rest: TextView? = null
    private val playerBar = MediaPlayerBar(ctx, player, modern) { handOff() }

    private var safe = SafeArea.NONE
    private var cover: Rect? = null
    private var lifted = 0
    private var docked = false
    private var stopWatching: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        isClickable = true
        clipChildren = false
        VitroAccess.notAControl(this)
        setBackgroundColor(theme.backgroundColor)
        // Its line is as high as the whole bar, border included.
        bar.addView(heading, LayoutParams(0, ctx.px(BAR), 1f).apply {
            // The title's section and the buttons' have 12 px each at their sides.
            rightMargin = ctx.px(24f)
        })
        manage.setLabel(HaText.ui("ui.components.media-browser.file_management.manage"))
        manage.setStartIcon("mdi:folder-edit")
        manage.setOnClickListener { handOff() }
        bar.addView(manage, LayoutParams(WRAP_CONTENT, ctx.px(32f)))
        icon(bar) { showLayouts(it) }.face("mdi:dots-vertical", HaText.ui("ui.common.menu"))
        addView(bar, LayoutParams(MATCH_PARENT, ctx.px(BAR)))
        body.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(body, LayoutParams(MATCH_PARENT, 0, 1f))
        addView(playerBar, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) = Unit
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) = scrolled()
        })
        ctx.store[player]?.let(playerBar::bind)
        restored?.play?.let(::restorePlay)
        show(restoring = restored != null)
    }

    private fun icon(into: LinearLayout, tap: (View) -> Unit) = FrameLayout(context).also { box ->
        box.addView(MdiIconView(context), FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        box.setOnClickListener { tap(box) }
        into.addView(box, LayoutParams(ctx.px(48f), ctx.px(48f)))
    }

    private fun FrameLayout.face(name: String, words: String) {
        (getChildAt(0) as MdiIconView).setIcon(name, theme.headerText(panel = true))
        VitroAccess.role(this, A11yRole.BUTTON, words)
    }

    /** Moves to [next], as the page does when its address changes. */
    fun open(next: MediaRoute) {
        val from = route
        folder?.let { now ->
            // Only a list or grid at its own top half says where it was. A filtered one is another list.
            places[from] = if (filter.isEmpty()) list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0) else 0 to 0
            val before = kept
            kept = if (next.parent == from) from to now else null
            folder = if (before != null && before.first == next && from.parent == next) before.second else null
        } ?: run { kept = null }
        // Where a folder was scrolled matters only on the way back to it.
        places.keys.retainAll { it.folders.size <= next.folders.size && next.folders.subList(0, it.folders.size) == it.folders }
        route = next
        show()
    }

    private fun show(restoring: Boolean = false) {
        asked++
        again.cancel()
        popup.dismiss()
        if (!restoring) {
            filter = ""
            pendingFilter = null
            pendingPlace = null
        }
        failed = false
        errorState = null
        val back = route.folders.isNotEmpty()
        if (back) lead.face(if (pageRtl(this)) "mdi:arrow-right" else "mdi:arrow-left", HaText.ui("ui.common.back"))
        else lead.face("mdi:menu", HaText.ui("ui.sidebar.sidebar_toggle"))
        lead.visibility = if (back || !docked) VISIBLE else GONE
        folder?.let { return draw(it, restoring) }
        if (restoring && restored?.failed == true) return alert(restored.errorGone, restored.errorWords)
        say(null)
        name(HaText.ui("ui.components.media-browser.media-player-browser"))
        manage.visibility = GONE
        body.addView(HaSpinner(ctx, SPINNER).also { message = it }, FrameLayout.LayoutParams(ctx.px(SPINNER), ctx.px(SPINNER), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = ctx.px(40f)
        })
        if (isAttachedToWindow) ask()
    }

    private fun name(words: String) = heading.setLine(ctx, words, ctx.pageSize(PageSize.XL), BAR / ctx.pageCssPx(PageSize.XL), right = pageRtl(this))

    /** One `media_player/browse_media`. Its answer is read off the main thread, and only what's shown of it is kept. */
    private fun ask() {
        val mine = ++asked
        val epoch = ctx.haConnectionEpoch()
        val request = JSONObject().put("type", "media_player/browse_media").put("entity_id", player)
        route.folders.lastOrNull()?.let { request.put("media_content_id", it.id).put("media_content_type", it.type) }
        ctx.callWs(request) { ok, answer, error ->
            val read = if (ok) runCatching { MediaFolder.of(answer as? JSONObject) }.getOrNull() else null
            ctx.main.post {
                if (mine != asked || !isAttachedToWindow || leaving) return@post
                when {
                    read != null -> {
                        folder = read
                        draw(read)
                    }
                    ok -> handOff()
                    // More than the socket reads. Home Assistant's own page takes any size.
                    error?.optString("code") == HaOversize.CODE -> handOff()
                    AskWhenBack.isLost(error) -> again.begin(epoch, ::ask)
                    else -> fail(error)
                }
            }
        }
    }

    private fun fail(error: JSONObject?) {
        val words = error?.optString("message").orEmpty()
        // A folder of Home Assistant's own files: its page says how to set one up.
        if (route.folders.lastOrNull()?.id?.startsWith(FILES) == true) return handOff()
        val gone = error?.optString("code") == "entity_not_found" && ctx.store[player]?.state == "unavailable"
        alert(gone, words)
    }

    /** In the folder's place: the player is [gone], or what Home Assistant said. */
    private fun alert(gone: Boolean, words: String = "") {
        failed = true
        errorState = gone to words
        say(null)
        val alert = HaAlert(ctx).apply {
            bind(if (gone) HaText.ui("ui.components.media-browser.media_player_unavailable") else words)
            if (!gone) setInk(theme.color("error-color"))
        }
        body.addView(alert.also { message = it }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            val side = ctx.px(16f)
            setMargins(side, side, side, 0)
        })
    }

    private fun draw(folder: MediaFolder, restoring: Boolean = false) {
        val item = folder.item
        // Collections have buttons of their own on the page, for administrators.
        if (newest && admin && item.id.id.startsWith("media-source://collection_image")) return handOffSoon()
        name(item.title)
        val id = item.id.id
        manage.visibility = if (id.startsWith(FILES) || admin && id.startsWith("media-source://image_upload")) VISIBLE else GONE
        header?.let(body::removeView)
        val find = find(folder)
        val savedFilter = if (restoring) pendingFilter else null
        val initial = if (find == MediaFind.FILTER) savedFilter?.text.orEmpty() else ""
        filter = MediaItem.fold(initial)
        header = if (!item.canPlay && find == MediaFind.NONE) null else
            MediaHeader(ctx, pictures, item, find, newest, ::filterBy, { handOff() }, { play(item) }, initialFilter = initial).also {
                body.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (savedFilter != null && find == MediaFind.FILTER) it.restoreFilterFocus(savedFilter)
            }
        drawItems(if (restoring) pendingPlace else places.remove(route))
    }

    private fun find(folder: MediaFolder): MediaFind {
        if (route.folders.isEmpty() && !newest) return MediaFind.NONE
        if (folder.item.canSearch) return if (folder.classes) MediaFind.SEARCH_CLASSES else MediaFind.SEARCH
        val filters = folder.children.size >= FILTER_FROM && HaRelease.has(HaChange.MEDIA_PAGE_FILTER, ctx.haConfig())
        return if (filters) MediaFind.FILTER else MediaFind.NONE
    }

    private fun filterBy(text: String) {
        val folded = MediaItem.fold(text)
        if (folded == filter) return
        filter = folded
        pendingPlace = null
        drawItems()
    }

    private fun drawItems(place: Pair<Int, Int>? = null) {
        val folder = folder ?: return
        val items = if (filter.isEmpty()) folder.children else folder.children.filter { filter in it.folded }
        say(when {
            items.isNotEmpty() || folder.notShown > 0 && filter.isEmpty() -> null
            filter.isNotEmpty() -> HaText.ui("ui.components.media-browser.filter.no_matches")
            folder.item.id.id == LOCAL -> HaText.ui("ui.components.media-browser.file_management.highlight_button")
            else -> HaText.ui("ui.components.media-browser.no_items")
        }, points = filter.isEmpty() && folder.item.id.id == LOCAL)
        if (message != null) return
        val grid = layout.grid(folder)
        val widthPx = body.width.takeIf { it > 0 } ?: restored?.widthPx?.takeIf { it > 0 } ?: ctx.viewport.widthPx
        list.show(folder, items, grid, widthPx, folder.notShown > 0, place?.first ?: 0, place?.second ?: 0)
        list.visibility = VISIBLE
        if (grid && folder.notShown > 0) rest = MediaRest.restText(ctx).apply {
            maxLines = 2
            cssWrap()
            setLine(ctx, MediaRest.notShown(folder.notShown), ctx.pageSize(PageSize.M), 1.6f)
            // Its box starts at the page's side and is as wide as its words: only lines that wrap are centered in it.
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            setPadding(ctx.px(16f), ctx.px(8f), ctx.px(16f), 0)
            val side = if (pageRtl(this@MediaPanelView)) Gravity.RIGHT else Gravity.LEFT
            body.addView(this, FrameLayout.LayoutParams(WRAP_CONTENT, ctx.px(REST), Gravity.BOTTOM or side))
        }
        requestLayout()
    }

    /** [words] in the list's place, or nothing there yet. [points]: up to the button that manages the files. */
    private fun say(words: String?, points: Boolean = false) {
        list.clear()
        list.visibility = GONE
        header?.scrolled = false
        rest?.let(body::removeView)
        rest = null
        message?.let(body::removeView)
        message = null
        if (folder == null) {
            header?.let(body::removeView)
            header = null
        }
        if (words == null) return
        val text = mediaText(ctx, PageSize.M, theme.primaryTextColor).apply {
            maxLines = Int.MAX_VALUE
            cssWrap()
            setLine(ctx, words, ctx.pageSize(PageSize.M), 1.6f)
            if (points) gravity = Gravity.RIGHT
        }
        val row = LinearLayout(context).apply {
            addView(text, LayoutParams(0, WRAP_CONTENT, 1f))
            if (points) addView(MdiIconView(context).apply { setIcon("mdi:arrow-top-right", theme.primaryTextColor) },
                LayoutParams(ctx.px(24f), ctx.px(24f)).apply { leftMargin = ctx.px(8f); rightMargin = ctx.px(48f) })
            setPadding(ctx.px(32f), ctx.px(16f), ctx.px(16f), ctx.px(16f))
        }
        body.addView(row.also { message = it }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** A list that moved by more than its header is high shrinks the header. A grid scrolls inside, and the page never hears. */
    private fun scrolled() {
        val header = header ?: return
        val top = list.getChildAt(0) ?: return
        val moved = if (list.grid) 0 else list.firstVisiblePosition * top.height - top.top
        val now = moved > header.height
        if (now != header.scrolled && moved != header.height) post { if (this.header === header) header.scrolled = now }
    }

    private fun showLayouts(anchor: View) = popup.actions(anchor, theme, MediaLayout.values().map { choice ->
        HaDropdownPopup.Action(choice.icon, HaText.ui("ui.components.media-browser." + choice.key), selected = choice == layout) {
            if (layout == choice) return@Action
            layout = choice
            store(MediaLayout.STORED, choice.key)
            pendingPlace = null
            if (folder != null) drawItems()
        }
    })

    private fun askAgain() {
        list.askAgain()
        header?.askAgain()
    }

    private fun store(key: String, value: String) =
        HaPageStorage.changeLater(context, ctx.haBase, key, JSONObject.quote(value), ctx.session.pageContext)

    private fun leave() {
        val parent = route.parent
        if (parent != null) ctx.navigate(parent.path) else (this.parent as? VitroView)?.sidebar?.toggle(byCard = true) ?: handOff()
    }

    override fun open(item: MediaItem) {
        if (item.canExpand) ctx.navigate(route.child(item.id).path) else play(item)
    }

    /**
     * One `media_player.play_media` on this connection, never sent again and never kept for the next one. A second tap while the
     * bar still waits, or right after the first, is the same one.
     */
    override fun play(item: MediaItem) {
        if (leaving) return
        if (!MediaRoute.ours(item.id)) return handOff()
        val now = SystemClock.elapsedRealtime()
        if (playerBar.expects || now - playedAt < SAME_TAP_MS) return
        if (!ctx.haConnected()) return ctx.showToast(HaToast(HaText.ui("ui.notification_toast.connection_lost")))
        playedAt = now
        val call = InFlightPlay(now, now + MediaPlayerBar.SPIN_MS, now + MediaPlayerBar.EXPECTED_MS)
        inFlightPlay = call
        call.onRefuse = { if (playedAt == now && isAttachedToWindow && !leaving) playerBar.arrived() }
        playerBar.expect()
        val data = JSONObject().put("entity_id", player).put("media_content_id", item.id.id).put("media_content_type", item.id.type)
        ctx.callServiceWithOutcome("media_player", "play_media", data, null, ctx.session.connection()) { outcome ->
            // The toast with Home Assistant's own words comes with the refusal.
            if (outcome != ServiceCallOutcome.ACCEPTED) call.refuse()
        }
    }

    private fun restorePlay(play: InFlightPlay) {
        if (play.refused) return
        val now = SystemClock.elapsedRealtime()
        val left = play.arriveAt - now
        if (left <= 0L) return
        inFlightPlay = play
        play.onRefuse = { if (playedAt == play.at && isAttachedToWindow && !leaving) playerBar.arrived() }
        playerBar.expect((play.spinAt - now).coerceAtLeast(0L), left)
    }

    override fun rebuildForLocale(ctx: VitroCardContext): NativePanelView? {
        if (leaving) return null
        val place = if (list.childCount > 0) list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0) else pendingPlace
        val typed = header?.typedFilter() ?: pendingFilter
        val savedPlay = inFlightPlay?.takeIf { playerBar.expects && !it.refused }
        return MediaPanelView(ctx, route, frontend, Restored(
            folder = folder,
            failed = failed,
            errorGone = errorState?.first == true,
            errorWords = errorState?.second.orEmpty(),
            kept = kept,
            places = HashMap(places),
            place = place,
            filter = typed,
            layout = layout,
            playedAt = playedAt,
            play = savedPlay,
            widthPx = body.width.takeIf { it > 0 } ?: restored?.widthPx ?: 0,
        ))
    }

    private fun handOffSoon() {
        post { if (isAttachedToWindow) handOff() }
    }

    private fun handOff() {
        if (leaving) return
        leaving = true
        frontend(route.path)
    }

    override fun accessChanged(allowed: Boolean) {
        if (!allowed) handOff()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val release = ctx.session.followWhile(setOf(player))
        val states = ctx.store.subscribe(player) { ctx.main.post(refresh) }
        val back = ctx.watchConnection { up -> if (up) ctx.main.post { if (isAttachedToWindow) askAgain() } }
        stopWatching = { states(); back(); release() }
        // The page remembers the player it showed last, for when it's opened with none.
        store("mediaBrowseEntityId", player)
        if (inFlightPlay?.refused == true) playerBar.arrived()
        refresh.run()
        if (folder == null && !failed) ask()
    }

    private val refresh = Runnable {
        if (!isAttachedToWindow || leaving) return@Runnable
        val state = ctx.store[player]
        if (state != null) {
            playerBar.bind(state)
            if (playerBar.visibility == VISIBLE) return@Runnable
            playerBar.visibility = VISIBLE
            show()
        } else if (ctx.store.isAnswered(player) && playerBar.visibility == VISIBLE) {
            // Removed. Home Assistant's page would go on with the browser as the player, which a panel isn't.
            asked++
            again.cancel()
            popup.dismiss()
            folder = null
            kept = null
            manage.visibility = GONE
            playerBar.visibility = GONE
            alert(gone = true)
        }
    }

    override fun stop() {
        asked++
        again.cancel()
        stopWatching?.invoke()
        stopWatching = null
        ctx.main.removeCallbacks(refresh)
        popup.dismiss()
        pictures.close()
        playerBar.stop()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun sidebar(owner: VitroView, docked: Boolean) {
        this.docked = docked
        lead.visibility = if (docked && route.folders.isEmpty()) GONE else VISIBLE
        if (applySidebarInset(owner)) forceLayout()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val area = SafeArea.of(insets, this)
        if (safe != area) { safe = area; requestLayout() }
        return super.onApplyWindowInsets(insets)
    }

    override fun applyBottomCover(area: Rect?) {
        cover = area
        lifted = BottomCover.lift(playerBar, area, lifted)
        room.cover(area)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        lifted = BottomCover.lift(playerBar, cover, lifted)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inset = (parent as? VitroView)?.sidebar?.inset ?: 0
        val (left, right) = sidebarSafeSides(safe)
        val narrow = (width + inset) / ctx.dp <= NativePanels.NARROW_MAX_CSS
        bar.setPadding(left + ctx.px(12f), safe.top, right + ctx.px(12f), toolbarBottomPadding(bar.border))
        bar.layoutParams.height = ctx.px(BAR) + safe.top
        heading.insetPanelTitle(ctx, width + inset)
        val inner = width - left - right
        for (part in listOf(body, playerBar)) (part.layoutParams as LayoutParams).apply { leftMargin = left; rightMargin = right }
        (playerBar.layoutParams as LayoutParams).bottomMargin = safe.bottom
        playerBar.fit(narrow)
        list.fit(inner)
        val top = header?.offsetHeight(inner / ctx.dp) ?: 0
        (list.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = ctx.px(top + if (list.grid) 0f else 10f)
            bottomMargin = if (rest == null) 0 else ctx.px(REST)
        }
        message?.takeIf { header != null }?.let { (it.layoutParams as FrameLayout.LayoutParams).topMargin = ctx.px(top.toFloat()) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** ha-top-app-bar-fixed, its bottom border inside its height. */
    private class TopBar(ctx: VitroCardContext) : MirrorLinearLayout(ctx.context) {
        private val rule = headerBorder(ctx.theme.vars["app-header-border-bottom"], ctx.theme.vars["divider-color"])
        val border = if (rule.first > 0) (rule.first * ctx.dp).toInt().coerceAtLeast(1) else 0
        private val paint = Paint().apply { color = rule.second }

        init {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ctx.theme.headerSurface())
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (border > 0) canvas.drawRect(0f, (height - border).toFloat(), width.toFloat(), height.toFloat(), paint)
        }
    }

    private companion object {
        const val BAR = 56f
        const val SPINNER = 48f
        const val REST = 36f

        /** Folders with at least this many items get a field to filter them by. */
        const val FILTER_FROM = 10

        /** The second tap of a double tap. */
        const val SAME_TAP_MS = 500L
        const val FILES = "media-source://media_source"
        const val LOCAL = "$FILES/local/."
    }
}
