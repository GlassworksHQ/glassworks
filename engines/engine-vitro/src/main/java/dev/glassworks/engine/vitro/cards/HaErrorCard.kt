/* SPDX-License-Identifier: MIT
 *
 * Ported from weather-card (bramkragten/weather-card, tag v1.5.0, Copyright (c) 2019 Bram Kragten) and swipe-card
 * (bramkragten/swipe-card, tag v5.0.0, MIT) with Swiper 6's pagination (MIT, Copyright (c) Vladimir Kharlampidi).
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; HA's error card added. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * HA's `hui-error-card` for a card config HA's own card rejects in `setConfig`: [ErrorCardView], keeping the message
 * HA logs (it shows it only in the editor's preview). An administrator sees "Configuration error", anyone else the icon.
 */
class HaErrorCardView(ctx: VitroCardContext, message: String) : ErrorCardView(ctx, null, message)
