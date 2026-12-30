/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.cards.HaMotion

/**
 * Shows or hides a conditional card. Detached (first bind, tests) it flips at once; on screen it fades its
 * opacity over [durationMs] (`card_mod` `transition: opacity …`, else 300 ms) and only goes GONE at the end.
 * A condition is heard with the screen off or the screensaver up too: then it flips at once, as a fade counts from its
 * first frame, which may be the one that wakes the panel (#3917).
 */
internal fun VitroView.crossfade(view: View, show: Boolean, durationMs: Long) {
    view.animate().cancel()
    // A card fading in is itself GONE. Its parent tells us whether anyone will see the fade.
    if (!view.isAttachedToWindow || (view.parent as? View)?.isShown == false || durationMs <= 0L || !nativeShown || HaMotion.settling) {
        snapVisibility(view, show)
        return
    }
    val target = restingAlpha(view)
    if (show) {
        if (view.visibility != VISIBLE) {
            view.alpha = 0f
            view.visibility = VISIBLE
        }
        HorizontalStackRow.fades(view, true)
        view.animate().alpha(target).setDuration(durationMs).withEndAction { HorizontalStackRow.fades(view, false) }.start()
        notifyGrid(view)
    } else {
        if (view.visibility != VISIBLE) {
            snapVisibility(view, false)
            return
        }
        HorizontalStackRow.fades(view, true)
        view.animate().alpha(0f).setDuration(durationMs).withEndAction {
            HorizontalStackRow.fades(view, false)
            if (view.alpha == 0f) {
                view.visibility = GONE
                notifyGrid(view)
            }
        }.start()
    }
}

internal fun VitroView.snapVisibility(view: View, show: Boolean) {
    view.visibility = if (show) VISIBLE else GONE
    view.alpha = if (show) restingAlpha(view) else 0f
    HorizontalStackRow.fades(view, false)
    notifyGrid(view, snap = true)
}

/**
 * A grid's child was shown or hidden: the grid tells what depends on it ([HaGridLayout.childVisibilityChanged]). [snap]:
 * it changed with no fade, so its section doesn't fade either (a card shown on wake brings its section back at once).
 */
internal fun VitroView.notifyGrid(view: View, snap: Boolean = false) {
    (view.parent as? HaGridLayout)?.childVisibilityChanged(snap)
}

/**
 * A shown card's opacity: its `card_mod` `opacity` when it sets one, else fully opaque. A [ContainedCard] rests
 * opaque: the card inside it (a swipe-card's pager) keeps its own opacity.
 */
internal fun VitroView.restingAlpha(view: View): Float = (view as? CardSurface)?.activeCardMod?.opacity?.coerceIn(0f, 1f) ?: 1f
