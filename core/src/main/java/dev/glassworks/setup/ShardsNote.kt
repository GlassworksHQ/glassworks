/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import dev.glassworks.i18n.Catalog
import dev.glassworks.settings.settingsText

private val T = Catalog("onboarding")

/**
 * What became of a shard picked in setup, told on the dashboard once setup is over (#1878): it couldn't be added and why,
 * or it is there and starts with the app. For what setup itself couldn't tell anymore, since a download never holds it
 * up. Main thread.
 */
class ShardsNote(context: Context) : DashboardNote(context) {
    /** What it says, about [those], and whether a restart of the app helps ([of]). */
    class Says(val title: String, val body: String, val those: List<ShardsInSetup.Fate>, val restart: Boolean)

    /** It was read. */
    var onTold: ((Says) -> Unit)? = null

    /** Restart now. */
    var onRestart: ((Says) -> Unit)? = null

    private var says: Says? = null

    init {
        onGo = { says?.let { onRestart?.invoke(it) } }
        onAside = { says?.let { onTold?.invoke(it) } }
    }

    /** Shows [now], or goes with null. */
    fun show(now: Says?) {
        says = now
        if (now == null) hide()
        else say(now.title, now.body, T("onboarding.extras.note.restart").takeIf { now.restart }, settingsText("settings.hint.dismiss"))
    }

    companion object {
        /** What there is to tell now: nothing while one still downloads, then what failed, then what is ready. */
        fun of(shards: ShardsInSetup): Says? {
            if (shards.busy) return null
            shards.failures.takeIf { it.isNotEmpty() }?.let { failed ->
                val why = if (failed.map { it.why }.distinct().size == 1) failed.first().why.orEmpty() else ShardsStep.said(failed)
                return Says(T("onboarding.extras.note.failed", "count" to failed.size, "names" to failed.joinToString { it.name }), "$why\n${T("onboarding.extras.note.settings")}", failed, restart = false)
            }
            shards.ready.takeIf { it.isNotEmpty() }?.let { ready ->
                return Says(T("onboarding.extras.note.ready", "count" to ready.size, "names" to ready.joinToString { it.name }), T("onboarding.extras.note.starts", "count" to ready.size), ready, restart = true)
            }
            return null
        }
    }
}
