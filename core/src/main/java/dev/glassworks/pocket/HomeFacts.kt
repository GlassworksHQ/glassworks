/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import dev.glassworks.auth.OAuth
import dev.glassworks.pocket.setup.TypedAddress
import java.net.URI
import org.json.JSONObject

/**
 * What a home's Home Assistant says of itself to someone who's signed in: its [name], and where else it answers. [external]
 * and [internal] are the addresses someone set there (Settings > System > Network), [cloud] is Home Assistant Cloud's, while
 * remote access is on.
 */
data class HomeFacts(val name: String?, val external: String?, val internal: String?, val cloud: String?) {
    /**
     * The address to keep beside [base], the one the home has. From away only one over https: whoever is on the way could
     * read the token over plain http, and nobody chose that here. At home only one that means something there.
     */
    fun other(base: String): String? =
        if (TypedAddress.atHome(host(base))) listOf(external, cloud).firstNotNullOfOrNull { it?.let(OAuth::origin)?.takeIf { url -> url.startsWith("https://") && !TypedAddress.atHome(host(url)) } }
        else internal?.let(OAuth::origin)?.takeIf { TypedAddress.atHome(host(it)) }

    /** [home] with what's new here. An address someone typed stays, whatever Home Assistant says. */
    fun learntBy(home: Home): Home {
        val base = home.base ?: return home
        val typed = home.other != null && home.other.source != SOURCE
        return home.copy(name = name ?: home.name, other = if (typed) home.other else other(base)?.takeIf { it != base }?.let { HomeAddress(it, SOURCE) })
    }

    companion object {
        /** [HomeAddress.source]: Home Assistant said it. */
        const val SOURCE = "home_assistant"

        private fun host(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty()

        /** From the answers to `get_config` and `cloud/status`, which has none without the cloud integration. */
        fun of(config: JSONObject, cloud: JSONObject?) = HomeFacts(
            name = (config.opt("location_name") as? String)?.trim()?.take(MAX_NAME)?.ifEmpty { null },
            external = config.opt("external_url") as? String, internal = config.opt("internal_url") as? String,
            cloud = cloud?.takeIf { it.optBoolean("logged_in") && it.optJSONObject("prefs")?.optBoolean("remote_enabled") == true }
                ?.let { it.opt("remote_domain") as? String }?.ifBlank { null }?.let { "https://$it" },
        )

        private const val MAX_NAME = 80
    }
}
