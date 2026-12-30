/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** Builds one child card through `VitroView.buildCard`, visibility included. Containers get it from the view. */
typealias CardBuilder = (CardConfig) -> View

/**
 * Everything Vitro knows about one card type, declared next to its view. VitroView builds through [build], the layouts
 * size through [masonry], [gridMinimums] and [gridDefaults], and [CardSpecs] lists every spec. Which types are Tier 1
 * and Tier 2 stays in VitroSupport's literal sets, which the site publishes; CardSpecsTest holds the two to each other.
 *
 * Each lambda's receiver gives it what the `when` arm it was copied from had in scope (the probes: [HaCardSize.SizeProbe],
 * [HaCardSize.LiveSizeProbe], [HaGridSize.GridProbe], [HaConfigErrors.ConfigProbe], [CardCompat.OptionProbe]), so each
 * arm's text moved here unchanged and the order of checks around it stayed where it was.
 *
 * Each spec is an object of its own (`internal object TileCardSpec : CardSpec(…)`), never a top-level `val`: a `val`
 * lives in its file's facade class, so the registry's first lookup would run every card file's top-level initializers
 * (colors made through android.graphics among them), at cold start and in the layouts' plain JVM tests.
 */
internal abstract class CardSpec(
    val type: String,
    /** Null: Vitro sizes this type but never builds it (an island or HA's frontend draws it). */
    val build: (CardBuild.() -> View)?,
    /** HA's `getCardSize` for the type, as its masonry view and layout-card's masonry weigh it. */
    val masonry: MasonrySize = MasonrySize.Static { 1 },
    /** `getGridOptions()`'s `columns` and `rows` for the type. Null: `HaGridSize(12, null)`, HA's full width and auto rows. */
    val gridDefaults: (HaGridSize.GridProbe.() -> HaGridSize)? = null,
    /** `getGridOptions()`'s `min_columns` and `min_rows` for the type. Null: `HaGridSize(null, null)`, no minimum. */
    val gridMinimums: (HaGridSize.GridProbe.() -> HaGridSize)? = null,
    /** `getGridOptions()`'s `max_columns` and `max_rows` for the type. Null: no maximum. */
    val gridMaximums: (HaGridSize.GridProbe.() -> HaGridSize)? = null,
    /** HA_CARD_FULL_HEIGHT: the type's own `ha-card` is `height: 100%`, so a pinned card of this type fills its slot's height. */
    val fullHeight: Boolean = false,
    /** A card that starts a build chunk of its own (BuildScheduler.isHeavyCard). Null: its children decide. */
    val heavy: (CardConfig.(twoThirdsSpent: Boolean) -> Boolean)? = null,
    /**
     * HA's setConfig throw ([HaConfigErrors]), which HA's layouts size as `hui-error-card` and `VitroCardBuilder`
     * renders as [HaErrorCardView]. Every card type whose `setConfig` throws puts its check here, never only inside
     * [build] (guarded by `HaConfigErrorsTest`).
     */
    val configError: (HaConfigErrors.ConfigProbe.() -> String?)? = null,
    /** Mushroom's entity cards: no `entity`, an EmptyCardView in the slot (checked after [configError], before [build]). */
    val emptyWithoutEntity: Boolean = false,
    /** CardCompat's own checks of the type's options, past the strict rule every card has (NativeOptions). */
    val optionCheck: (CardCompat.OptionProbe.() -> Unit)? = null,
)

/** A card type's masonry size: whether an island's recorded answer can replace it decides which kind it is. */
internal sealed class MasonrySize {
    /** From the config alone. An island's recorded getCardSize wins when it has one (IslandCardSizes). */
    class Static(val size: HaCardSize.SizeProbe.() -> Number) : MasonrySize()

    /** From the state or the cards inside (HaCardSize.size asks it first). An island's answer never applies. */
    class Live(val size: HaCardSize.LiveSizeProbe.() -> Double) : MasonrySize()
}

/**
 * What one build of one card has to hand: VitroView's state for it, without VitroView. Its names are the ones the
 * build switch's arms used, so each arm's text is the same in its spec.
 */
internal class CardBuild(
    val ctx: VitroCardContext,
    val card: CardConfig,
    /** VitroView's own context, which the switch's arms used (an empty slot is made with it). */
    val context: Context,
    val fillViewport: Boolean,
    val islandGrid: IslandGrid?,
    /** Builds a child in this card's scope (VitroView's childBuilder). */
    val childBuilder: CardBuilder,
    private val host: CardHost,
    /** After the card's theme, before declarations on the inner ha-card. */
    val hostContext: VitroCardContext = ctx,
) {
    fun stateForBuild(c: CardConfig): EntityState? = host.stateForBuild(c)
    fun adoptIsland(key: String): WebIslandCardView.Island? = host.adoptIsland(key)

    /** The card in a web island: what VitroView builds for a type with no spec, or one it only sizes. */
    fun island(): View = host.island(this)

    /** HA's stacks and grid and the conditional card: their code stays in VitroView, which owns their gaps and padding. */
    fun verticalStack(): View = host.verticalStack(this)
    fun horizontalStack(): View = host.horizontalStack(this)
    fun grid(): View = host.grid(this)
    fun conditional(): View = host.conditional(this)
}

/** VitroView's side of a [CardBuild]. */
internal interface CardHost {
    fun stateForBuild(card: CardConfig): EntityState?
    fun adoptIsland(key: String): WebIslandCardView.Island?
    fun island(b: CardBuild): View
    fun verticalStack(b: CardBuild): View
    fun horizontalStack(b: CardBuild): View
    fun grid(b: CardBuild): View
    fun conditional(b: CardBuild): View
}
