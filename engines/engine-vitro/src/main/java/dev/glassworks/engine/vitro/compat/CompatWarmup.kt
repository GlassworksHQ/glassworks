/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Routes every card of a freshly parsed dashboard on a background thread, the view about to open first, so the UI
 * thread building it finds each answer ready. It computes the same lazy values the build reads ([CardConfig.nativeOnly],
 * [CardConfig.compat], and each view's [ViewConfig.webFallbackReason]): a card is never checked twice, and its answer
 * can't differ ([CardCompat.check] and [WebFallback.viewReason] read the config alone, and the caches are synchronized).
 * A card or view the build reaches first is checked there, and this thread waits for it.
 */
object CompatWarmup {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-compat").apply { isDaemon = true } }
    private val generation = AtomicInteger()
    private val processWarmed = AtomicBoolean(false)
    private val idleWarmGen = AtomicInteger()

    /**
     * Reads HA's own theme variables ([dev.glassworks.engine.vitro.theme.HaRootVars], ~55 KB of JSON) on this thread,
     * so the first theme the main thread resolves finds them read.
     */
    fun warmTheme() {
        executor.execute { runCatching { dev.glassworks.engine.vitro.theme.HaRootVars.warm() } }
    }

    /** Run optional diagnostics behind routing, never ahead of the view about to open. */
    internal fun afterWarmup(task: Runnable): Future<*> = executor.submit(task)

    /**
     * Warms thread-safe lookup tables, pure-initializer card/layout classes, and per-view lazy config caches off the
     * main thread during the idle wait so the first off-screen slice avoids one-time I/O and ART class-loading stalls.
     */
    internal fun warmIdle(
        cfg: DashboardConfig,
        currentIndex: Int,
        warmViews: Boolean,
        runTask: (() -> Unit) -> Unit = { task -> afterWarmup(Runnable(task)) },
    ) {
        val warmProcess = processWarmed.compareAndSet(false, true)
        if (!warmProcess && !warmViews) return
        val gen = idleWarmGen.incrementAndGet()
        val lang = HaLocale.current.language
        val cl = CompatWarmup::class.java.classLoader
        runTask {
            if (warmProcess) {
                runCatching { HaIntl.of(lang) }
                runCatching { HaIntl.of("en-US") }
                runCatching { NativeOptions.schema }
                runCatching { NativeOptions.haReads }
                runCatching { CardSpecs["tile"] }
                if (cl != null) {
                    for (name in WARMUP_CLASSES) {
                        if (idleWarmGen.get() != gen) return@runTask
                        runCatching { Class.forName(name, true, cl) }
                    }
                }
            }
            if (warmViews) {
                val limit = cfg.views.size.coerceAtMost(MAX_WARM_VIEWS)
                for (i in 0 until limit) {
                    if (idleWarmGen.get() != gen) return@runTask
                    if (i == currentIndex) continue
                    val v = cfg.views[i]
                    runCatching {
                        v.asksMedia
                        v.popUps
                    }
                }
            }
        }
    }

    private const val MAX_WARM_VIEWS = 24

    /** Pure-initializer card and layout classes warmed off-thread during the idle wait. */
    private val WARMUP_CLASSES = listOf(
        "dev.glassworks.engine.vitro.cards.EntitiesCardView",
        "dev.glassworks.engine.vitro.cards.EntityRowView",
        "dev.glassworks.engine.vitro.cards.EntityRowControls",
        "dev.glassworks.engine.vitro.cards.HaSwitchView",
        "dev.glassworks.engine.vitro.cards.FractionalColumn",
        "dev.glassworks.engine.vitro.cards.EntitiesHeaderFooter",
        "dev.glassworks.engine.vitro.cards.SpecialRows",
        "dev.glassworks.engine.vitro.cards.ToggleCommands",
        "dev.glassworks.engine.vitro.cards.EntityCardView",
        "dev.glassworks.engine.vitro.cards.GraphFooterView",
        "dev.glassworks.engine.vitro.cards.LinkCutText",
        "dev.glassworks.engine.vitro.cards.HaGraph",
        "dev.glassworks.engine.vitro.cards.PictureCardView",
        "dev.glassworks.engine.vitro.cards.PhotoView",
        "dev.glassworks.engine.vitro.cards.CssFilteredImage",
        "dev.glassworks.engine.vitro.cards.BrokenPicture",
        "dev.glassworks.engine.vitro.cards.PictureFooterBoth",
        "dev.glassworks.engine.vitro.cards.PictureAspect",
        "dev.glassworks.engine.vitro.cards.CssFilter",
        "dev.glassworks.engine.vitro.cards.ButtonCardView",
        "dev.glassworks.engine.vitro.cards.TileCardView",
        "dev.glassworks.engine.vitro.cards.GaugeCardView",
        "dev.glassworks.engine.vitro.cards.HeadingCardView",
        "dev.glassworks.engine.vitro.cards.MarkdownCardView",
        "dev.glassworks.engine.vitro.cards.MarkdownRenderer",
        "dev.glassworks.engine.vitro.ui.SizedPicture",
        "dev.glassworks.engine.vitro.ui.MediaSourceResolver",
        "dev.glassworks.engine.vitro.ui.SubviewToolbar",
        "dev.glassworks.engine.vitro.ui.SubviewFrame",
        "dev.glassworks.engine.vitro.ui.HeaderButtons",
        "dev.glassworks.engine.vitro.ui.SectionsViewLayout",
        "dev.glassworks.engine.vitro.ui.HaGridLayout",
        "dev.glassworks.engine.vitro.ui.MasonryColumnsLayout",
        "dev.glassworks.engine.vitro.ui.ViewMedia",
        "dev.glassworks.engine.vitro.model.HomeDashboardStrategy",
    )

    /** Starts routing [config]'s cards, [firstViewPath]'s first; a later call stops this one between cards. */
    fun start(config: DashboardConfig, firstViewPath: String?): Future<*> {
        val gen = generation.incrementAndGet()
        return executor.submit { warm(config, firstViewPath) { generation.get() != gen } }
    }

    /** What [start] runs: every card's routing, the view [firstViewPath] opens on first (as the view resolves it). */
    internal fun warm(config: DashboardConfig, firstViewPath: String?, cancelled: () -> Boolean = { false }) {
        val views = config.views
        // The renderer's own choice: a null or blank path is the first view, never one without a path.
        val first = config.viewIndex(firstViewPath)
        for (i in listOf(first) + views.indices.filter { it != first }) {
            val view = views.getOrNull(i) ?: continue
            for (root in CardRouter.viewRoots(view)) {
                if (!warm(root.card, cancelled)) return
            }
            // The view's own verdict ([ViewConfig.webFallbackReason]): config alone, read on every open of it.
            if (cancelled()) return
            view.webFallbackReason
        }
    }

    /**
     * [card] and the cards inside it, as the build routes them ([CardConfig.inIsland]), checking [cancelled] before
     * each one: a new dashboard doesn't wait behind the rest of a large stack. False once cancelled.
     */
    private fun warm(card: CardConfig, cancelled: () -> Boolean): Boolean {
        if (cancelled()) return false
        if (!card.nativeOnly) card.compat
        for (child in card.childCards) if (!warm(child, cancelled)) return false
        return true
    }
}
