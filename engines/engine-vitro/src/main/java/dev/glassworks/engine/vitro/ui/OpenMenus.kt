/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View

/**
 * The menus open now. Each is a window of its own, which hiding its button doesn't close: it would wait over another
 * view, HA's frontend, the screensaver's photos, or a panel that woke after hours. So a menu closes once nobody can see
 * its button, and none opens then. Main thread.
 */
internal object OpenMenus {
    class Menu(val anchor: View, val close: () -> Unit)

    private val open = ArrayList<Menu>(1)

    fun add(menu: Menu) { open += menu }
    fun remove(menu: Menu) { open -= menu }

    /** One of [owner]'s is open. */
    fun any(owner: VitroView): Boolean = open.any { ownerOf(it.anchor) === owner }

    /** [owner]'s dashboard shows ([onScreen]) or not, or shows another view. */
    fun follow(owner: VitroView, onScreen: Boolean) {
        if (open.isEmpty()) return
        for (m in open.toList()) if (ownerOf(m.anchor) === owner && !(onScreen && m.anchor.isShown)) m.close()
    }

    /** Whether somebody can see [anchor], as far as its dashboard knows. */
    fun canSee(anchor: View): Boolean = anchor.isAttachedToWindow && anchor.isShown && ownerOf(anchor)?.let { it.dashboardShown && it.activityShown && !it.cover.covered } != false

    private fun ownerOf(anchor: View): VitroView? = generateSequence(anchor.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView?
}
