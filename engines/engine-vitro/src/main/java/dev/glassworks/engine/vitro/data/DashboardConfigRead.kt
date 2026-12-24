/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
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
