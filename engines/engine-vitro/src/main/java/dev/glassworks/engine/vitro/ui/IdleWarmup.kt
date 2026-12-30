/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.BrokenPicture
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.CssFilter
import dev.glassworks.engine.vitro.cards.CssFilteredImage
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntitiesHeaderFooter
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.EntityRowControls
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.FractionalColumn
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LinkCutText
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.PictureAspect
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PictureFooterBoth
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.ToggleCommands
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Warms thread-safe lookup tables, pure-initializer card/layout classes, and per-view lazy config caches off the
 * main thread during [IdleViewPreparer]'s idle wait so the first off-screen slice avoids one-time I/O and ART
 * class-loading stalls. Lives in `ui/` so `compat/` never reaches up into `cards/`.
 */
internal object IdleWarmup {
    private val processWarmed = AtomicBoolean(false)
    private val idleWarmGen = AtomicInteger()

    fun warmIdle(
        cfg: DashboardConfig,
        currentIndex: Int,
        warmViews: Boolean,
        runTask: (() -> Unit) -> Unit = { task -> CompatWarmup.afterWarmup(Runnable(task)) },
    ) {
        val warmProcess = processWarmed.compareAndSet(false, true)
        if (!warmProcess && !warmViews) return
        val gen = idleWarmGen.incrementAndGet()
        runTask {
            if (warmProcess && !warmShared { idleWarmGen.get() != gen }) return@runTask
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

    /** What every page shares, once a process. False when [cancelled] stopped it. */
    internal fun warmShared(cancelled: () -> Boolean): Boolean {
        runCatching { HaIntl.of(HaLocale.current.language) }
        runCatching { HaIntl.of("en-US") }
        runCatching { NativeOptions.schema }
        runCatching { NativeOptions.haReads }
        runCatching { CardSpecs["tile"] }
        runCatching { ClockCardView.warm() }
        for (type in runCatching { warmupClasses() }.getOrDefault(emptyList())) {
            if (cancelled()) return false
            // Runs its static initializer, which a reference alone doesn't.
            runCatching { Class.forName(type.name, true, type.classLoader) }
        }
        return true
    }

    private const val MAX_WARM_VIEWS = 24

    /**
     * Pure-initializer card and layout classes. As references, never as names: R8 renames some of them in the Play build,
     * and a name in a string would stay the old one (tools/release/check_class_names.py). Making the list loads them, so
     * only the warmup's thread may.
     */
    private fun warmupClasses(): List<Class<*>> = listOf(
        EntitiesCardView::class.java,
        EntityRowView::class.java,
        EntityRowControls::class.java,
        HaSwitchView::class.java,
        FractionalColumn::class.java,
        EntitiesHeaderFooter::class.java,
        SpecialRows::class.java,
        ToggleCommands::class.java,
        EntityCardView::class.java,
        GraphFooterView::class.java,
        LinkCutText::class.java,
        HaGraph::class.java,
        PictureCardView::class.java,
        PhotoView::class.java,
        CssFilteredImage::class.java,
        BrokenPicture::class.java,
        PictureFooterBoth::class.java,
        PictureAspect::class.java,
        CssFilter::class.java,
        ButtonCardView::class.java,
        TileCardView::class.java,
        GaugeCardView::class.java,
        HeadingCardView::class.java,
        MarkdownCardView::class.java,
        MarkdownRenderer::class.java,
        MdCascade::class.java,
        SizedPicture::class.java,
        MediaSourceResolver::class.java,
        SubviewToolbar::class.java,
        SubviewFrame::class.java,
        HeaderButtons::class.java,
        SectionsViewLayout::class.java,
        HaGridLayout::class.java,
        MasonryColumnsLayout::class.java,
        ViewMedia::class.java,
        HomeDashboardStrategy::class.java,
    )
}
