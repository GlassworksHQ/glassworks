/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ErrorCardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The card registry ([CardSpecs]) against the lists the site publishes (VitroSupport's Tier 1 and Tier 2 sets): a type
 * that's supported but has no builder, or a builder that isn't listed as supported, fails here (#1417).
 */
class CardSpecsTest {
    /** Types HA's layouts size but Vitro never builds. Adding one here is a decision, so the list is explicit. */
    private val sizingOnly = setOf("custom:mushroom-update-card", "distribution", "map", ErrorCardView.TYPE)

    @Test fun everySupportedTypeHasABuilder() =
        assertEquals((VitroSupport.CORE_CARD_TYPES + VitroSupport.HACS_CARD_TYPES).sorted(), CardSpecs.built.sorted())

    @Test fun everyOtherSpecIsSizingOnly() = assertEquals(sizingOnly, CardSpecs.types - CardSpecs.built)

    @Test fun containersAreSpecs() {
        assertTrue(CardRouter.CONTAINER_TYPES.filter { CardSpecs[it]?.build == null }.toString(), CardRouter.CONTAINER_TYPES.all { CardSpecs[it]?.build != null })
        assertTrue(LovelaceParser.CARDS_FIELD_TYPES.all { it in CardRouter.CONTAINER_TYPES })
    }

    /** The strict rule's per-type entries (native-options.json `cards`) name only types Vitro builds. */
    @Test fun nativeOptionsNameOnlySpecs() =
        assertEquals(emptySet<String>(), NativeOptions.declaredTypes - CardSpecs.built)
}
