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
data class HomeFacts(
    val name: String?, val external: String?, val internal: String?, val cloud: String?,
    /** This account may only sign in from the home's own network. Home Assistant leaves [external] out for it. */
    val localOnly: Boolean = false,
    /** Home Assistant is still starting, or its cloud integration didn't answer: [cloud] may be there all the same. */
    val cloudUnsure: Boolean = false,
) {
    /**
     * The address to keep beside [base], where that one is [at] home, or away. From away only one over https: whoever is on
     * the way could read the token over plain http, and nobody chose that here. None for an account that only works at home.
     */
    fun other(base: String, at: Where): String? =
        (if (at == Where.AWAY) internal?.let(OAuth::origin)
        else if (localOnly) null
        else listOf(external, cloud).firstNotNullOfOrNull { it?.let(OAuth::origin)?.takeIf { url -> url != base && url.startsWith("https://") && !TypedAddress.atHome(host(url)) } })
            ?.takeIf { it != base }

    /**
     * [home] with what's new here. An address someone typed stays, whatever Home Assistant says. A name out on the internet
     * that only the home's own network knows looks like any other: Home Assistant says it is its internal one.
     */
    fun learntBy(home: Home): Home {
        val base = home.base ?: return home
        val typed = home.other != null && home.other.source != SOURCE
        val inside = !typed && internal?.let(OAuth::origin) == base && listOf(external, cloud).none { it?.let(OAuth::origin) == base }
        val at = if (inside) Where.AT_HOME else home.where
        val said = other(base, at)
        return home.copy(
            name = name ?: home.name, baseAt = at, localOnly = localOnly,
            other = when {
                typed && localOnly && at == Where.AT_HOME -> home.other?.copy(checked = false)
                typed -> home.other
                said == null -> home.other?.takeIf { cloudUnsure && at == home.where && !localOnly }
                said == home.other?.url -> home.other
                else -> HomeAddress(said, SOURCE)
            },
        )
    }

    companion object {
        /** [HomeAddress.source]: Home Assistant said it. */
        const val SOURCE = "home_assistant"

        private fun host(url: String) = runCatching { URI(url).host }.getOrNull().orEmpty()

        /**
         * An address or a name that only the home's own network knows. Not the range Tailscale gives out, which someone
         * reaches from anywhere with it on, and which Home Assistant doesn't take for local either (`is_local`).
         */
        fun onlyThere(host: String): Boolean {
            return TypedAddress.atHome(host) && !tailnet(host)
        }

        /** In the range Tailscale gives out, 100.64/10. Its VPN encrypts what goes there. Without it a phone's carrier may use the same addresses. */
        fun tailnet(host: String): Boolean = host.split('.').map { it.toIntOrNull() ?: -1 }.let { it.size == 4 && it[0] == 100 && it[1] in 64..127 && it.all { n -> n in 0..255 } }

        /**
         * Where alone Home Assistant takes a sign-in made as [clientId], or null when it takes it at each of its addresses:
         * one made at an IP address that isn't a local one only goes to that same address (`indieauth.verify_client_id`).
         */
        fun boundTo(clientId: String): String? {
            val host = host(clientId)
            val ip = host.startsWith("[") || host.split('.').let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 } }
            return if (ip && !onlyThere(host)) OAuth.origin(clientId) else null
        }

        /** From the answers to `get_config` and `cloud/status`, which has none without the cloud integration. */
        fun of(config: JSONObject, cloud: JSONObject?) = HomeFacts(
            name = (config.opt("location_name") as? String)?.trim()?.take(MAX_NAME)?.ifEmpty { null },
            external = config.opt("external_url") as? String, internal = config.opt("internal_url") as? String,
            cloud = cloud?.takeIf { it.optBoolean("logged_in") && it.optJSONObject("prefs")?.optBoolean("remote_enabled") == true }
                ?.let { it.opt("remote_domain") as? String }?.ifBlank { null }?.let { "https://$it" },
            localOnly = !config.has("external_url"),
            cloudUnsure = cloud == null && (config.optString("state", RUNNING) != RUNNING || config.optJSONArray("components")?.let { c -> (0 until c.length()).any { c.opt(it) == "cloud" } } == true),
        )

        private const val RUNNING = "RUNNING"

        private const val MAX_NAME = 80
    }
}

/**
 * How one Home Assistant is told from another without a sign-in going anywhere: what it says of itself over a connection
 * that works ([mark]), and a link to the same words that anyone may open for half a minute ([path], `auth/sign_path`). Only
 * the Home Assistant that made the link takes it, and one that takes everything still doesn't know the words. But whoever
 * gets the link and knows the real one's address can open it there and pass the words on. So it tells one's own address
 * from a stranger's by mistake, and not from someone in between.
 */
data class HomeProof(val mark: Mark, val path: String, val localOnly: Boolean) {
    data class Mark(val latitude: Double, val longitude: Double, val name: String, val zone: String, val version: String)

    companion object {
        /** What [HomeProof.path] leads to: any signed-in user may read it. */
        const val CONFIG = "/api/config"
        const val SECONDS = 30

        /** From `get_config` or [CONFIG], which are the same. Null when it isn't one. */
        fun mark(config: JSONObject): Mark? {
            fun text(key: String): String? = config.opt(key) as? String
            return Mark((config.opt("latitude") as? Number ?: return null).toDouble(), (config.opt("longitude") as? Number ?: return null).toDouble(),
                text("location_name") ?: return null, text("time_zone") ?: return null, text("version") ?: return null)
        }

        fun mark(text: String): Mark? = runCatching { JSONObject(text) }.getOrNull()?.let(::mark)
    }
}
