/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.componentInk
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeBackground
import java.util.Collections
import java.util.IdentityHashMap

/**
 * A January dashboard can lay its cards out immediately if only individual state bindings are waiting.
 * Keep the normal wait for layout dependencies (visibility, groups, dynamic lists and custom cards).
 * Never replace a usable card when a later subscription resets its snapshot.
 */
internal class LoadingSlots(private val page: VitroView) {
    internal val waits = HashMap<Int, FirstStates>()
    private val sizes = android.util.LruCache<SlotKey, List<Piece>>(100)

    private fun enabled(): Boolean {
        val session = page.session ?: return false
        return HaRelease.hasReported(HaChange.CARD_PLACEHOLDERS, session.haConfig())
    }

    fun begin(index: Int, config: ViewConfig, refs: Set<String>): Boolean {
        if (!enabled()) return false
        val pending = refs.filterTo(HashSet()) { !page.store.isSettled(it) }
        val waiting = Collections.newSetFromMap(IdentityHashMap<CardConfig, Boolean>())
        CardRouter.viewRoots(config).forEach { if (it.card.entity in pending && keepsItsSize(config, it) && unitFits(config, it)) waiting += it.card }
        // Anything else that reads one of them would be built on a guess.
        if (CardRouter.scanReferencedEntities(config, primaryOf = waiting).any { it in pending }) return false
        waits[index]?.stop()
        waits[index] = first(config, pending)
        return true
    }

    /**
     * An entity card's unit (`--ha-font-size-l`) comes with its state, on the value's line (`--ha-font-size-3xl`). At the theme's or
     * the card's own sizes it can be larger than the value and make the card taller, where its slot doesn't hold it.
     */
    private fun unitFits(view: ViewConfig, root: CardRouter.ViewRoot): Boolean {
        if (root.card.type != "entity" || holdsAnything(root)) return true
        val card = root.card.asRefused() ?: root.card
        val sizes = listOf(PageSize.L, PageSize.XXXL)
        val ctx = page.cardContext(page.resolveViewTheme(view), view.index, view.type) ?: return false
        val theme = page.effectiveTheme(card, ctx)
        if (theme.themeDeclared["card-mod-card"]?.let { css -> sizes.any { it.variable in css } && ("{{" in css || "{%" in css) } == true) return false
        // As the card is built ([makeCard]): without its own style while a template in it is unanswered. The answer can then still
        // bring another size, by that variable or through one of the style's own.
        val template = templatedCardMod(card, inModCard = false)
        if (template != null && (sizes.any { it.variable in template } || SETS_VARIABLE.containsMatchIn(template))) return false
        val themed = VitroCardContext(ctx.session, if (theme === ctx.theme) ctx.scope else ctx.scope.withCardTheme(theme))
        val mod = if (template == null) cardModAround(card, theme, themed.styleVars(), inModCard = false) else cardModUntilAnswered(card, themed)
        val own = VitroCardContext(ctx.session, themed.scope.withLocalVars(mod.declarations))
        return own.pageCssPx(PageSize.L) <= own.pageCssPx(PageSize.XXXL)
    }

    private fun first(config: ViewConfig, pending: MutableSet<String>) =
        FirstStates(page, page.viewCache.viewKey(config), pending, sizes,
            config.background == null && config.backgroundObject == null)

    fun forRead(card: CardSurface, config: CardConfig): LoadingSlot? {
        val index = card.cardScope.build.viewIndex
        val view = page.dashboard?.views?.getOrNull(index) ?: return null
        if (!enabled() || !opened(index)) return null
        // An earlier visit's wait is over: this read has a half second of its own.
        val wait = waits[index]?.takeUnless(FirstStates::over) ?: first(view, HashSet()).also { waits[index] = it }
        val pending = config.entity?.takeIf { it in wait.pending && !page.store.isSettled(it) }
        return LoadingSlot(wait, card, config, pending).also { card.loadingSlot = it }
    }

    /** A page made while the panel rests has nobody waiting for it: its cards get no slot and no timer. */
    private fun opened(index: Int) = index == page.currentViewIndex

    fun inPlace(index: Int, card: CardConfig): Boolean =
        opened(index) && waits[index]?.let { card.entity in it.pending } == true

    fun bind(index: Int, config: CardConfig, card: CardSurface) {
        if (card.loadingSlot != null || card.loadingClosed || card.failure != null || !opened(index)) return
        val wait = waits[index] ?: return
        val id = config.entity ?: return
        if (id !in wait.pending || page.store.isSettled(id)) return
        // An error tile or web fallback has no state observer to release it.
        if (card is TileCardView || card is ButtonCardView || card is EntityCardView || card is GaugeCardView) {
            card.loadingSlot = LoadingSlot(wait, card, config, id)
        }
    }

    fun forget() {
        waits.values.forEach { it.stop() }
        waits.clear()
    }

    fun clear() {
        forget()
        sizes.evictAll()
    }

    companion object {
        /** A custom property a style sets, its name a template's perhaps. */
        private val SETS_VARIABLE = Regex("""--[\w-]*(?:\s*:|\{[{%])""")

        // These cards update their primary binding through CardSurface.observe.
        private val LOCAL = setOf("tile", "entity", "button", "gauge")

        /** A section's slot of a fixed number of rows holds whatever the card shows. */
        private fun holdsAnything(root: CardRouter.ViewRoot) = root.section != null && HaGridSize.of(root.card).rows != null

        /** Whether [root]'s card is as large before its entity's state as with it, so nothing moves when the state comes. */
        private fun keepsItsSize(view: ViewConfig, root: CardRouter.ViewRoot): Boolean {
            val card = root.card
            val raw = card.raw
            if (card.type !in LOCAL) return false
            // Their columns are as wide as the text in them.
            if (view.type == "sidebar" || view.layoutCardType != null) return false
            if (holdsAnything(root)) return true
            return when (card.type) {
                // A feature shows only for a state that supports it. A vertical tile is as tall as its lines: the name must be sure to show.
                "tile" -> (raw.optJSONArray("features")?.length() ?: 0) == 0 &&
                    (!raw.optBoolean("vertical") && raw.text("layout") != "vertical" || !raw.has("primary") && (raw.isNull("name") || raw.opt("name") is String))
                // The name wraps, and without one of its own the card shows the entity's id first. The state is a line of its own.
                "button" -> !raw.optBoolean("show_state") && (!raw.defaultOn("show_name") || raw.opt("name") is String)
                "entity" -> raw.isNull("footer")
                // A gauge is a warning until it has a number.
                else -> false
            }
        }
    }
}

internal data class SlotKey(
    val user: String, val path: String, val config: String, val width: Int, val height: Int, val rtl: Boolean,
)

internal class FirstStates(
    val page: VitroView,
    val path: String,
    val pending: MutableSet<String>,
    val sizes: android.util.LruCache<SlotKey, List<Piece>>,
    val plainView: Boolean,
) {
    private val deadline = SystemClock.uptimeMillis() + 500L
    private val attached = LinkedHashSet<LoadingSlot>()
    // A read can start in a constructor, before the view is attached.
    val reads = mutableSetOf<LoadingSlot>()
    private var announced = false
    var stopped = false
        private set
    var elapsed = false
        private set
    internal val reveal = Runnable {
        elapsed = true
        attached.forEach { it.reveal() }
    }

    /** Nothing it waited for is left, so it only has an old deadline. */
    fun over() = attached.isEmpty() && reads.isEmpty() && pending.all(page.store::isSettled)

    fun add(slot: LoadingSlot) {
        if (stopped || !attached.add(slot)) return
        if (elapsed) slot.reveal()
        else if (attached.size == 1) page.mainHandler.postAtTime(reveal, deadline)
    }

    fun remove(slot: LoadingSlot) {
        attached.remove(slot)
        if (attached.isEmpty()) page.mainHandler.removeCallbacks(reveal)
    }

    fun announce() {
        if (announced || !page.nativeShown) return
        announced = true
        page.contentHost.announceForAccessibility(HaText.ui("ui.panel.lovelace.cards.energy.loading"))
    }

    fun stop() {
        stopped = true
        page.mainHandler.removeCallbacks(reveal)
        // A card whose view stays up shows what it has, rather than nothing.
        (attached + reads).forEach { it.release() }
        attached.clear()
    }
}

/** The real card owns layout, including section tracks, density, margins, radius and border. Only its paint waits. */
internal class LoadingSlot(
    private val wait: FirstStates,
    private val card: CardSurface,
    private val config: CardConfig,
    private val id: String?,
) : View.OnAttachStateChangeListener {
    var read: InitialRead? = null
        private set
    private var stateReady = id == null
    private val focusable = card.isFocusable
    private val descendants = card.descendantFocusability
    private val ctx = card.surfaceContext
    private var pieces: List<Piece>? = null
    private var measured: SlotKey? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        card.holdAccess(this)
        card.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        card.isFocusable = false
        card.addOnAttachStateChangeListener(this)
        if (card.isAttachedToWindow) wait.add(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (wait.stopped) return release()
        wait.add(this)
        if (id != null && ctx.store.isSettled(id)) updated(id)
    }

    override fun onViewDetachedFromWindow(v: View) {
        wait.remove(this)
        cancelRead()
    }

    fun beginRead(): () -> Unit {
        if (wait.stopped) return {}
        val current = read ?: InitialRead(ctx.session) { finish(it) }.also { read = it; wait.reads.add(this) }
        return current.begin()
    }

    fun cancelRead() { if (read != null) finish() }

    /** Ends the wait for good, without keeping the card's shape: it failed, or nobody waits any longer. */
    fun release() = finish(learn = false)

    fun updated(entity: String) {
        if (entity != id || !ctx.store.isSettled(entity)) return
        wait.pending.remove(entity)
        stateReady = true
        if (read?.pending != true) finish()
    }

    private fun finish(force: Boolean = true, learn: Boolean = true) {
        if (card.loadingSlot !== this || !force && !stateReady) return
        read?.close()
        wait.reads.remove(this)
        wait.remove(this)
        card.removeOnAttachStateChangeListener(this)
        card.loadingSlot = null
        card.loadingClosed = true
        card.letAccess(this)
        card.descendantFocusability = descendants
        card.isFocusable = focusable
        card.invalidate()
        if (learn && id?.let { ctx.store[it] != null } != false && plain() && card.isAttachedToWindow) {
            if (!card.isLayoutRequested && card.isLaidOut) return remember()
            card.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    card.removeOnLayoutChangeListener(this)
                    remember()
                }
            })
        }
    }

    private fun remember() {
        if (!wait.stopped && card.isShown && card.width > 0 && card.height > 0) {
            val key = key()
            if (key.config.length <= 4096) wait.sizes.put(key, piecesOf(card))
        }
    }

    private fun key() = SlotKey(ctx.haUser().optString("id"), wait.path, config.raw.toString(),
        card.width, card.height, card.layoutDirection == View.LAYOUT_DIRECTION_RTL)

    private fun plain() = wait.plainView && ctx.theme.background is ThemeBackground.Solid && ctx.theme.cardBackgroundLayers == null &&
        ctx.theme.cardMod.blurRadiusDp == null &&
        (card.background as? HaCardDrawable)?.solidColor?.let { Color.alpha(it) == 255 } == true

    fun reveal() {
        if (answered() || !card.isShown) return
        wait.announce()
        card.invalidate()
    }

    private fun answered() = read?.pending != true && id != null && ctx.store.isSettled(id)

    fun draw(canvas: Canvas) {
        if (!wait.elapsed || wait.stopped || answered()) return
        // The half second may have passed while another page was open.
        wait.announce()
        if (!plain()) return
        val previous = measured
        if (previous == null || previous.width != card.width || previous.height != card.height ||
            previous.rtl != (card.layoutDirection == View.LAYOUT_DIRECTION_RTL)) {
            measured = key()
            pieces = null
        }
        val saved = pieces ?: (wait.sizes.get(requireNotNull(measured)) ?: when {
            card is TileCardView && !config.raw.has("features") -> piecesOf(card)
            else -> emptyList()
        }).also { pieces = it }
        if (saved.isEmpty()) return
        paint.color = ctx.componentInk("ha-skeleton-color") ?: ctx.componentInk("ha-color-fill-neutral-normal-resting")
            ?: ctx.theme.color("ha-color-fill-neutral-normal-resting")
        card.drawCardBackground(canvas)
        for (part in saved) part.draw(canvas, paint)
    }
}

/** Only geometry is remembered. Never retain readings, bitmaps or views. */
internal data class Piece(val x: Float, val y: Float, val width: Float, val height: Float, val radius: Float) {
    fun draw(canvas: Canvas, paint: Paint) = canvas.drawRoundRect(x, y, x + width, y + height, radius, radius, paint)
}

private fun piecesOf(card: CardSurface): List<Piece> {
    val parts = ArrayList<Piece>()
    val dp = card.surfaceContext.dp
    fun visit(v: View, x: Float, y: Float) {
        if (v.visibility != View.VISIBLE || v.width <= 0 || v.height <= 0) return
        when {
            v is MdiIconView || card is TileCardView && v === card.iconFrame -> {
                val size = minOf(v.width.toFloat(), v.height.toFloat(), 40f * dp)
                parts += Piece(x + (v.width - size) / 2, y + (v.height - size) / 2, size, size, size / 2)
            }
            v is TextView -> {
                val h = minOf(v.height.toFloat(), v.textSize * 0.75f)
                val w = minOf(v.width.toFloat(), dp * if (card is TileCardView && v === card.stateView) 56f else 112f)
                val start = if (v.layoutDirection == View.LAYOUT_DIRECTION_RTL) x + v.width - w else x
                parts += Piece(start, y + (v.height - h) / 2, w, h, 4f * dp)
            }
            v is ViewGroup -> for (i in 0 until v.childCount) {
                val child = v.getChildAt(i)
                visit(child, x + child.x, y + child.y)
            }
        }
    }
    visit(card, 0f, 0f)
    return parts
}

internal fun CardSurface.drawCardBackground(canvas: Canvas) {
    background?.let { bg ->
        val b = bg.bounds
        if (b.left != 0 || b.top != 0 || b.right != width || b.bottom != height) {
            bg.setBounds(0, 0, width, height)
            invalidateOutline()
        }
        bg.draw(canvas)
    }
}
