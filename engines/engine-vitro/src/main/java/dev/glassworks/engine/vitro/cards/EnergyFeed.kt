/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.res.Configuration
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.EnergyCollection
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyPart
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageStorage
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport

/** The Energy card reads getComputedStyle(this) above ha-card. Keep its own :host rules over the stack. */
internal fun CardSurface.energyHostColor(host: VitroCardContext, name: String, inherited: Int): Int {
    val css = activeCardCss?.takeIf { ":host" in it } ?: return inherited
    val vars = host.scope.colors?.current() ?: host.styleVars()
    val value = ThemeResolver.parseCardMod(ThemeResolver.withoutHaCard(css), vars, host.theme).declarations[name]
    return value?.let(CssColors::parse) ?: inherited
}

/**
 * A card's subscription to its energy collection, as HA's `EnergyCollectionController`: from [start] (the card is on a
 * window) to [stop], once Home Assistant's config is known (the day's bounds are in its zone). Every card with the same
 * key shares one collection and its requests; [parts] is what this card shows beyond the energy itself. Main thread.
 */
internal class EnergyFeed(
    private val ctx: VitroCardContext,
    private val key: String,
    private val parts: Set<EnergyPart> = emptySet(),
    /** False for what reads only the energy settings. */
    private val energy: Boolean = true,
    /** Runs on the collection just before the card subscribes. */
    private val before: (EnergyCollection) -> Unit = {},
    private val onData: (EnergyData) -> Unit,
) {
    private var wanted = false
    private var configWatch: (() -> Unit)? = null
    private var subscription: (() -> Unit)? = null
    private var pageWatch: (() -> Unit)? = null

    /** The collection while the card follows it, for a card that changes its period. */
    var collection: EnergyCollection? = null
        private set

    fun start() {
        wanted = true
        if (subscription != null) return
        // The watcher first, then the check: a config that lands in between still starts it, once.
        if (configWatch == null) {
            configWatch = ctx.session.watchConfig { config -> ctx.main.post { if (wanted && config.has("time_zone")) subscribe() } }
        }
        if (ctx.haConfig().has("time_zone")) subscribe()
    }

    private fun subscribe() {
        configWatch?.invoke()
        configWatch = null
        if (subscription != null) return
        val kept = EnergyChoices(ctx)
        val collection = ctx.session.energyCollection(key, { kept.period(key) }, { kept.combine(key) })
        this.collection = collection
        before(collection)
        subscription = collection.subscribe(parts, energy, onData)
        // The page HA's web UI was just left on tells its last choices a moment after this card is back.
        pageWatch = HaPageStorage.of(ctx.context).watch {
            ctx.main.post { if (this.collection === collection && collection.follow(kept.period(key), kept.combine(key))) collection.refresh() }
        }
    }

    fun stop() {
        wanted = false
        configWatch?.invoke()
        configWatch = null
        pageWatch?.invoke()
        pageWatch = null
        subscription?.invoke()
        subscription = null
        collection = null
    }

    companion object {
        private const val PREFIX = "energy_"

        /** The card's `collection_key`, else its dashboard's own (`energy_<the panel's path>`, energy.ts). One that
         *  doesn't start with `energy_` is an error in HA, whose frontend shows it (native-options.json). */
        fun key(ctx: VitroCardContext, config: CardConfig): String =
            config.raw.truthyText("collection_key") ?: (PREFIX + (ctx.session.pageUrl()?.let { LovelaceParser.parseRoute(it).first } ?: "lovelace"))
    }
}

/**
 * A card that shows its energy collection's data ([show]): it follows the collection while its view is shown, as HA's
 * does while it's in the page. A cached view behind another one stays attached, hidden, and lets it go. Main thread.
 */
abstract class EnergyCardView internal constructor(ctx: VitroCardContext, config: CardConfig, parts: Set<EnergyPart> = emptySet()) : CardSurface(ctx), FollowsViewport {
    // A card that fails on its data mustn't keep the collection's other cards from theirs.
    private val feed = EnergyFeed(ctx, EnergyFeed.key(ctx, config), parts, before = ::beforeSubscribe) { d -> guarded("energy") { receive(d, parts.filter { it in d.missing }) } }

    /** Apply a card's defaults after reading saved choices, before the collection hands out data. */
    protected open fun beforeSubscribe(collection: EnergyCollection) = Unit

    /** All the card shows is here, or what's missing is only beside it ([besides]). */
    internal abstract fun show(d: EnergyData)

    /** Where the card says that something beside what it shows is missing: under it. */
    protected open val noticeSpot: LinearLayout? = null

    /** What the card can do without: a comparison, the grid's share of fossil fuel. Any other part is what it's about. */
    protected open val besides: Set<EnergyPart> = setOf(EnergyPart.COMPARE, EnergyPart.FOSSIL)

    /** Home Assistant's "Failed to load data" while something is missing, alone where there's nothing right to show. */
    private var notice: HaAlert? = null
    private var alone = false

    private fun receive(d: EnergyData, missing: List<EnergyPart>) {
        val below = noticeSpot?.takeIf { missing.all { it in besides } }
        if (missing.isEmpty() || below != null) show(d)
        notice?.let { (it.parent as? ViewGroup)?.removeView(it) }
        notice = null
        if (alone) others(shown = true)
        alone = missing.isNotEmpty() && below == null
        if (missing.isEmpty()) return
        val alert = HaAlert(ctx, "warning").apply { bind(HaText.ui("ui.components.data-table.load_error")) }
        if (below != null) {
            val side = ctx.px(16f)
            below.addView(alert, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, 0, side, side) })
        } else {
            others(shown = false)
            // Nothing over and under it: a gauge can be one row of a section, 56 px, and the words two lines there, or five.
            alert.fits = true
            addView(alert, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER).apply { setMargins(ctx.px(8f), 0, ctx.px(8f), 0) })
        }
        notice = alert
    }

    /** What the card has stays laid out behind the notice, so it keeps its size, but nobody sees or presses it. */
    private fun others(shown: Boolean) {
        for (i in 0 until childCount) getChildAt(i).apply {
            alpha = if (shown) 1f else 0f
            importantForAccessibility = if (shown) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    /** A touch on what's hidden behind the notice stops here. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = alone || super.onInterceptTouchEvent(ev)

    /** The collection the card follows now, null while it follows none. */
    internal val collection: EnergyCollection? get() = feed.collection

    /** Whether the card is where it shows: a card that hides itself still follows its collection. */
    protected open fun inView(): Boolean = isShown

    /** Lets go what the card follows beside its collection. */
    protected open fun stop() = feed.stop()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // What the window did while the card was out of it.
        guarded("resize") { resized() }
        follow()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) follow()
    }

    override fun onCardFailed() {
        stop()
        super.onCardFailed()
    }

    private fun follow() {
        if (failure == null && inView()) feed.start() else stop()
    }

    /** HA's `_isMobileSize` (mobile-aware-mixin.ts): the window is no wider or no taller than a phone's. */
    protected var mobileSize: Boolean = mobile()
        private set

    private fun mobile() = ctx.viewport.phoneSized

    /** [mobileSize] is another now: the window was turned, resized or split. Any other step of a resize isn't told. */
    protected open fun onMobileSize() {}

    private fun resized() {
        if (mobile() == mobileSize) return
        mobileSize = !mobileSize
        onMobileSize()
    }

    override fun viewportChanged() { guarded("resize") { resized() } }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        viewportChanged()
    }
}
