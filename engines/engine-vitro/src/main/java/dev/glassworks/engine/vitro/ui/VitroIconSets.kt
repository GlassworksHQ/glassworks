/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.icons.IconSets
import dev.glassworks.web.HaPageData
import java.io.File
import java.lang.ref.WeakReference

/** One page's dashboards ([view], held weakly) and its Home Assistant ([session]) for [IconSets]. */
private class IconSetPage(view: VitroView, private val session: VitroSession) : IconSets.Host {
    private val view = WeakReference(view)
    override val base: String get() = session.haBase
    override val folder = File(view.context.cacheDir, HaPageData.ICONS_CACHE)

    override fun resources(): List<String> = view.get()?.resourcesList.orEmpty().map { it.url }

    override val app: String = view.context.run { packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString() }

    override fun named(): Set<String> = view.get()?.run { dashboard?.views?.getOrNull(currentViewIndex)?.namedIcons(IslandScripts.of(resourcesList)) }.orEmpty()

    override fun quiet(ms: Long): Boolean = session.haConnected() && session.stateDraws.leftAloneFor(ms) &&
        view.get()?.let { it.nativeShown && !it.scheduler.buildInProgress } == true

    /** Home Assistant's next connection, or [atMost] later, when it was there all the while and only its files weren't. */
    override fun onceBack(atMost: Long, then: () -> Unit) {
        var unwatch: (() -> Unit)? = null
        val back = {
            unwatch?.let {
                it()
                unwatch = null
                then()
            }
            Unit
        }
        unwatch = session.watchConnection { up -> if (up) session.main.post(back) }
        session.main.postDelayed(back, atMost)
    }
}

/**
 * This page's cards ask [IconSets] for the icons of [now]'s Home Assistant, or, with null, no longer; [before] is the session
 * it had. The session holds what asks, and [IconSets] only weakly: a page that's gone takes it along. Main thread.
 */
internal fun VitroView.followIcons(before: VitroSession?, now: VitroSession?) {
    before?.iconSets?.let(IconSets::leave)
    before?.iconSets = null
    if (now == null || now.haBase.isEmpty()) return
    now.iconSets = IconSetPage(this, now).also(IconSets::follow)
}
