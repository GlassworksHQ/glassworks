/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.compat.CompatWarmup
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.DashboardConfig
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
        val lang = HaLocale.current.language
        val cl = IdleWarmup::class.java.classLoader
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
}
