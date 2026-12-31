/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.StrategyPanels
import org.json.JSONObject

/**
 * A dashboard config Home Assistant gave, read for the client's listener ([HaBootstrapMetadata]): one Vitro can't read
 * (the parser threw) is a failed config ([UNREADABLE]), which HA's frontend then shows, not a page left on Loading.
 */
internal object DashboardConfigRead {
    /** What a config HA gave but Vitro couldn't read fails with ([HaDashboardClient.Listener.onDashboardConfigFailed]). */
    const val UNREADABLE = "config_unreadable"

    /** Reads a config ([LovelaceParser.parseDashboard]); tests make it throw. */
    @Volatile internal var parse: (JSONObject) -> DashboardConfig = LovelaceParser::parseDashboard

    /**
     * Sends [msg], `lovelace/config` for [urlPath], with its answer to [answer]. Not for HA's Home panel or its summary
     * panels, which have no Lovelace config: their configs are their strategies ([HomeDashboardStrategy.config],
     * [StrategyPanels.config]), which [GeneratedDashboards.start] generates. Those are answered on the transport's timer, as HA's answer would
     * come, off the caller's locks.
     */
    fun requestConfig(transport: HaWsTransport, urlPath: String?, msg: JSONObject, answer: (JSONObject) -> Unit) {
        val own = when (urlPath) {
            HomeDashboardStrategy.PANEL -> HomeDashboardStrategy.config(null, null)
            in StrategyPanels.ALL -> StrategyPanels.config(urlPath!!)
            else -> null
        }
        if (own == null) transport.request(msg, onResult = answer)
        else transport.schedule(0) { answer(JSONObject().put("success", true).put("result", own)) }
    }

    /** Hands [config], read, to [listener] for [urlPath]; or, when it can't be read, its failure. */
    fun deliver(listener: HaDashboardClient.Listener, urlPath: String?, config: JSONObject) {
        val read = try {
            parse(config)
        } catch (e: Exception) {
            return unreadable(listener, urlPath, e)
        } catch (e: StackOverflowError) {
            return unreadable(listener, urlPath, e)
        }
        listener.onDashboardConfig(urlPath, read)
    }

    private fun unreadable(listener: HaDashboardClient.Listener, urlPath: String?, e: Throwable) {
        VitroFailures.report("dashboard config", null, e)
        listener.onDashboardConfigFailed(urlPath, UNREADABLE)
    }
}

/**
 * Remembers when HA's no-config default view ([GeneratedDashboards.defaultConfig]) is on screen together with the
 * heading text it went out with, so arriving words (from empty, partial, or a new language) refetch it on the normal
 * path without double delivery when the heading is unchanged (#5483).
 */
internal class DefaultConfigMark {
    private var shown: Triple<Int, String?, String>? = null

    private fun headingNow(): String = HaText.ui(DEFAULT_SECTION_TITLE)

    fun deliver(
        lock: OrderedLock,
        urlPath: String?,
        fetch: Int,
        allow: () -> Boolean,
        listener: HaDashboardClient.Listener,
    ) {
        val heading = lock.locked {
            if (!allow()) return@locked null
            headingNow().also { shown = Triple(fetch, urlPath, it) }
        } ?: return
        listener.onDashboardConfig(urlPath, GeneratedDashboards.defaultConfig(heading))
    }

    fun refetchIfChanged(lock: OrderedLock, current: () -> Pair<Int, String?>, refetch: () -> Unit) {
        val heading = headingNow()
        lock.locked {
            val (fetch, path) = current()
            val active = shown ?: return@locked
            if (active.first != fetch || active.second != path || active.third == heading) return@locked
            shown = null
            refetch()
        }
    }

    private companion object {
        const val DEFAULT_SECTION_TITLE = "ui.panel.lovelace.editor.section.default_section_title"
    }
}
