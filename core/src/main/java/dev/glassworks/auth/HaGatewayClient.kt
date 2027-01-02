/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.CompatibilityChecks
import dev.glassworks.dashboard.DashboardCheck
import dev.glassworks.dashboard.DashboardHome
import dev.glassworks.dashboard.HomeDashboards
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.dashboard.orNull
import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.HaGateway
import dev.glassworks.manage.HaUser
import dev.glassworks.manage.WhoIs
import dev.glassworks.pocket.HomeFacts
import dev.glassworks.pocket.HomeProof
import dev.glassworks.theme.Themes
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("auth")

/**
 * Home Assistant for the Manage page's sign-in and the dashboard sign-in row: the token endpoint,
 * `auth/current_user` over the websocket, revoke.
 */
class HaGatewayClient(private val tokens: HaTokenClient, private val connect: (String) -> HaSocket) : HaGateway {
    override fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String): HaGateway.Tokens =
        when (val r = tokens.exchangeCode(haBase, clientId, code, codeVerifier)) {
            is TokenResult.Ok -> HaGateway.Tokens.Ok(r.accessToken, r.refreshToken, r.expiresIn)
            is TokenResult.Error -> HaGateway.Tokens.Failed(r.code, invalidCode = r.isInvalidCode, unreachable = r.httpStatus <= 0)
        }

    override fun currentUser(haBase: String, accessToken: String): HaUser? = (whoIs(haBase, accessToken) as? WhoIs.Known)?.user

    // Any failure to connect is no answer: the lookup's own thread must not die of it.
    override fun whoIs(haBase: String, accessToken: String): WhoIs =
        signedIn<WhoIs>(haBase, accessToken, refusedMeans = WhoIs.Refused) { ws, _ ->
            val u = ask(ws, 1, JSONObject().put("type", "auth/current_user"))?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
            u?.let { WhoIs.Known(HaUser(it.optString("name").ifEmpty { T("auth.user.ha") }, it.optBoolean("is_admin", false), it.optString("id").ifEmpty { null })) }
        } ?: WhoIs.NoAnswer

    override fun refresh(haBase: String, clientId: String, refreshToken: String): HaGateway.Tokens =
        when (val r = tokens.refresh(StoredAuth(haBase, clientId, refreshToken))) {
            is TokenResult.Ok -> HaGateway.Tokens.Ok(r.accessToken, null, r.expiresIn)
            // invalid_grant with HA's 400: HA no longer has this sign-in (a proxy's 5xx with that body isn't HA saying so). access_denied (an account turned off) keeps it: it may come back,
            // and it must stay revocable (CodeRabbit on #534). Anything else is an outage.
            is TokenResult.Error -> HaGateway.Tokens.Failed(r.code, invalidCode = r.isInvalidCode, unreachable = r.httpStatus <= 0, refused = r.code == "invalid_grant" && r.httpStatus == 400,
                denied = r.code == "access_denied" && r.httpStatus == 403)
        }

    override fun revoke(haBase: String, clientId: String, refreshToken: String): Boolean =
        tokens.revoke(StoredAuth(haBase, clientId, refreshToken))

    override fun createLongLived(haBase: String, accessToken: String, name: String, days: Int): String? =
        signedIn(haBase, accessToken) { ws, _ ->
            val m = ask(ws, 1, JSONObject().put("type", "auth/long_lived_access_token").put("lifespan", days).put("client_name", name))
            m?.takeIf { it.optBoolean("success", false) }?.optString("result")?.takeIf { it.isNotEmpty() }
        }

    override fun endLongLived(haBase: String, token: String): Boolean =
        signedIn(haBase, token, refusedMeans = true) { ws, _ ->
            // This connection is signed in with the token itself, so HA lists it as the current one: its id is all we need.
            val list = ask(ws, 1, JSONObject().put("type", "auth/refresh_tokens"))?.takeIf { it.optBoolean("success", false) }
                ?.optJSONArray("result") ?: return@signedIn false
            val id = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optBoolean("is_current") }
                ?.optString("id")?.takeIf { it.isNotEmpty() } ?: return@signedIn false
            ask(ws, 2, JSONObject().put("type", "auth/delete_refresh_token").put("refresh_token_id", id))?.optBoolean("success", false) == true
        } ?: false

    override fun answers(haBase: String): Boolean = tokens.answers(haBase)

    /**
     * Fetches the Lovelace dashboards visible to [accessToken]'s user (`auth/current_user` + `lovelace/dashboards/list`),
     * leaving out `require_admin` dashboards for non-administrators just like the kiosk web extension does.
     * Null when Home Assistant didn't answer or refused the request.
     */
    fun dashboards(haBase: String, accessToken: String): List<Dashboard>? =
        signedIn(haBase, accessToken) { ws, _ ->
            val user = ask(ws, 1, JSONObject().put("type", "auth/current_user")) ?: return@signedIn null
            val isAdmin = user.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")?.optBoolean("is_admin", false) == true
            val res = ask(ws, 2, JSONObject().put("type", "lovelace/dashboards/list")) ?: return@signedIn null
            if (!res.optBoolean("success", false)) return@signedIn null
            val list = res.optJSONArray("result") ?: return@signedIn null
            DashboardOptions.fromJson(list, includeAdmin = isAdmin)
        }

    /** Who signed in, by first name if they gave one, and the two colors of Home Assistant's default theme. Null: HA didn't say. */
    class Greeting(val name: String?, val primary: String?, val accent: String?, val accentChosen: Boolean = accent != null)

    /**
     * For setup's "Hi" (#1878): [accessToken]'s user, and the signed-in person's resolved Home Assistant theme colors
     * ([HomeLook.of] from `frontend/get_themes` and `frontend/get_user_data` key `theme`). Home Assistant's untouched
     * stock theme leaves colors null so setup keeps Glassworks' brand glow; a missing or failed user-data read never
     * fails the greeting.
     */
    internal fun greeting(haBase: String, accessToken: String): Greeting? =
        signedIn(haBase, accessToken) { ws, _ ->
            val user = ask(ws, 1, JSONObject().put("type", "auth/current_user"))?.optJSONObject("result") ?: return@signedIn null
            val themes = runCatching { ask(ws, 2, JSONObject().put("type", "frontend/get_themes"))?.optJSONObject("result") }.getOrNull()
            val own = runCatching {
                ask(ws, 3, JSONObject().put("type", "frontend/get_user_data").put("key", "theme"))
                    ?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")?.optJSONObject("value")
            }.getOrNull()
            val name = user.optString("name").trim().takeIf { it.isNotEmpty() }
            val look = orNull { HomeLook.of(themes, own, night = true) }?.takeIf { it.hasCustomColors }
            Greeting(name, look?.let { Themes.hex(it.primary) }, look?.let { Themes.hex(it.accent) }, look?.accentChosen == true)
        }

    /** One short-lived socket, one config at a time. get_panels applies per-user overrides absent from the dashboard list. */
    internal fun checkDashboards(
        base: String, token: String, paths: List<String>, screen: HomeScreen, current: () -> Boolean, publish: (String, DashboardCheck) -> Unit,
        clock: () -> Long = System::nanoTime,
        plan: (userId: String, resources: JSONArray, config: JSONObject) -> Int?,
    ) {
        var start = clock()
        fun active() = clock() - start < 10_000_000_000L && current()
        if (!active()) return
        try {
            signedIn<Unit>(base, token, current = ::active) { ws, _ ->
                var id = 0
                fun read(message: JSONObject): Any? {
                    if (!active()) return null
                    ws.send(message.put("id", ++id).toString())
                    val text = ws.receive() ?: return null
                    if (text.length > 512 * 1024 || !active()) return null
                    val reply = JSONObject(text)
                    if (reply.optString("type") != "result" || reply.optInt("id") != id || !reply.optBoolean("success")) return null
                    return reply.opt("result")
                }
                fun read(type: String) = read(JSONObject().put("type", type))
                val user = read("auth/current_user") as? JSONObject ?: return@signedIn Unit
                val userId = (user.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: return@signedIn Unit
                val panels = read("get_panels") as? JSONObject ?: return@signedIn Unit
                val all = HomeDashboards(user, panels, screen, ::read)
                var opens: String? = null
                var opened: JSONObject? = null
                if (CompatibilityChecks.DEFAULT in paths) {
                    val look = orNull { all.look() } ?: HomeLook.of(null, null, screen.night)
                    opens = orNull { all.default }
                    opened = orNull { opens?.takeIf { all.lovelace(it) != null }?.let(all::config) }
                    val outline = orNull { opens?.let { all.outline(it, opened) } }
                    val home = DashboardHome(look, orNull { opens?.let(all::title) }.orEmpty(), opens.orEmpty())
                    if (active()) publish(CompatibilityChecks.DEFAULT, DashboardCheck(null, outline, home))
                    // On a slow connection the others still get their time.
                    start = clock()
                }
                val resources = read("lovelace/resources") as? JSONArray
                for (path in paths) {
                    if (all.lovelace(path) == null) continue
                    if (!active()) break
                    val config = (if (path == opens) opened else orNull { all.config(path) }) ?: continue
                    val outline = orNull { all.outline(config) }
                    val count = try { resources?.let { plan(userId, it, config) } } catch (_: Exception) { null }
                    if (active()) publish(path, DashboardCheck(count, outline))
                }
            }
        } catch (_: StackOverflowError) {
            // Deeply nested JSON can exhaust the parser's stack. Leave the remaining dashboards unchecked.
        }
    }

    /** HA media-source identifiers stay in Core. The shard gets a handle scoped to the listing. */
    internal fun photos(base: String, token: String, folder: String): List<Pair<String, String>>? =
        signedIn(base, token) { ws, _ ->
            val request = JSONObject().put("type", "media_source/browse_media").put("media_content_id", folder)
            val answer = ask(ws, 1, request)?.takeIf { it.optBoolean("success") } ?: return@signedIn null
            val children = answer.optJSONObject("result")?.optJSONArray("children") ?: return@signedIn null
            buildList {
                for (i in 0 until children.length()) {
                    val item = children.optJSONObject(i) ?: continue
                    if (item.optString("media_class") == "image") {
                        add(item.optString("media_content_id") to item.optString("title"))
                    }
                }
            }
        }

    /**
     * The states of ESPHome `sensor` entities whose state starts with [prefix]: a shard's published peer values on the
     * other panels ([dev.glassworks.shard.PeerDirectory]). Only ESPHome's: another integration that can make a sensor
     * with a chosen state (an MQTT client through discovery) never counts. The platform comes from the entity
     * registry's display list, which any signed-in user may read; when it can't be read, nothing is listed rather than
     * trusting the states alone. Nothing else of HA's states leaves this call.
     */
    internal fun peerStates(base: String, token: String, prefix: String): List<String>? =
        signedIn(base, token) { ws, _ ->
            val registry = ask(ws, 1, JSONObject().put("type", "config/entity_registry/list_for_display"))
                ?.takeIf { it.optBoolean("success") }?.optJSONObject("result")?.optJSONArray("entities") ?: return@signedIn null
            val esphome = HashSet<String>()
            for (i in 0 until registry.length()) {
                val e = registry.optJSONObject(i) ?: continue
                if (e.optString("pl") == "esphome") esphome += e.optString("ei")
            }
            val answer = ask(ws, 2, JSONObject().put("type", "get_states"))?.takeIf { it.optBoolean("success") } ?: return@signedIn null
            val states = answer.optJSONArray("result") ?: return@signedIn null
            buildList {
                for (i in 0 until states.length()) {
                    val s = states.optJSONObject(i) ?: continue
                    val id = s.optString("entity_id")
                    val state = s.optString("state")
                    if (id.startsWith("sensor.") && id in esphome && state.startsWith(prefix)) add(state)
                }
            }
        }

    /**
     * Every entity's id and name (its friendly_name, or the id when it has none), for a shard setting's entity picker
     * (`Setting.EntityPicker`): what the owner picks from, never their states. Only well-formed ids
     * (`domain.object_id`, lowercase letters, digits and underscores) are listed, each name at most [MAX_NAME] characters.
     * Null when Home Assistant didn't answer.
     */
    internal fun entityNames(base: String, token: String): List<Pair<String, String>>? =
        signedIn(base, token) { ws, _ ->
            val answer = ask(ws, 1, JSONObject().put("type", "get_states"))?.takeIf { it.optBoolean("success") } ?: return@signedIn null
            val states = answer.optJSONArray("result") ?: return@signedIn null
            buildList {
                for (i in 0 until states.length()) {
                    val s = states.optJSONObject(i) ?: continue
                    val id = s.optString("entity_id").takeIf { ENTITY_ID.matches(it) } ?: continue
                    val name = s.optJSONObject("attributes")?.optString("friendly_name").orEmpty().trim().ifEmpty { id }
                    add(id to name.take(MAX_NAME))
                }
            }
        }

    /** Resolve only a previously listed image. HA's resolve_media has no target size parameter. */
    internal fun resolvePhoto(base: String, token: String, id: String): String? =
        signedIn(base, token) { ws, _ ->
            val request = JSONObject().put("type", "media_source/resolve_media").put("media_content_id", id)
            val result = ask(ws, 1, request)?.takeIf { it.optBoolean("success") }?.optJSONObject("result")
            result?.takeIf { it.optString("mime_type").startsWith("image/") }?.optString("url")
        }

    /** The profile's answer to [profileLanguage]: [tag] is null when the profile has no language saved. */
    data class ProfileLanguage(val tag: String?)

    /**
     * The HA user's profile language (`frontend/get_user_data` key `language`, its `language`), as HA's frontend reads
     * it (docs/i18n.md). Null when HA didn't answer; a [ProfileLanguage] with no tag when the profile has none, which
     * means the browser's language, on a panel the Android one. HA's server-wide `language` is never read.
     */
    fun profileLanguage(haBase: String, accessToken: String): ProfileLanguage? =
        signedIn(haBase, accessToken) { ws, _ ->
            val m = ask(ws, 1, JSONObject().put("type", "frontend/get_user_data").put("key", "language")) ?: return@signedIn null
            if (!m.optBoolean("success", false)) return@signedIn null
            val value = m.optJSONObject("result")?.optJSONObject("value")
            ProfileLanguage(value?.takeUnless { it.isNull("language") }?.optString("language")?.trim()?.takeIf { it.isNotEmpty() })
        }

    /** What Home Assistant says of itself ([HomeFacts]), or null when it didn't answer. */
    fun homeFacts(haBase: String, accessToken: String): HomeFacts? =
        signedIn(haBase, accessToken) { ws, _ ->
            fun result(id: Int, type: String) = ask(ws, id, JSONObject().put("type", type))?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
            val config = result(1, "get_config") ?: return@signedIn null
            HomeFacts.of(config, cloud = result(2, "cloud/status"))
        }

    /** What tells this Home Assistant from any other ([HomeProof]), or null when it didn't answer. */
    fun homeProof(haBase: String, accessToken: String): HomeProof? =
        signedIn(haBase, accessToken) { ws, _ ->
            fun result(id: Int, msg: JSONObject) = ask(ws, id, msg)?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result")
            val config = result(1, JSONObject().put("type", "get_config")) ?: return@signedIn null
            val signed = result(2, JSONObject().put("type", "auth/sign_path").put("path", HomeProof.CONFIG).put("expires", HomeProof.SECONDS))
            val path = signed?.optString("path")?.takeIf { it.startsWith(HomeProof.CONFIG + "?") } ?: return@signedIn null
            HomeProof(HomeProof.mark(config) ?: return@signedIn null, path, localOnly = !config.has("external_url"))
        }

    /**
     * [body] on a websocket signed in with [token]; null when HA didn't answer. When HA refuses the token itself, the
     * answer is [refusedMeans] (a token HA no longer takes is as good as deleted), else null.
     */
    private fun <T> signedIn(
        haBase: String, token: String, refusedMeans: T? = null, current: () -> Boolean = { true },
        body: (HaSocket, JSONObject) -> T?,
    ): T? {
        val url = HaThreadClient.websocketUrl(haBase) ?: return null
        val ws = try { connect(url) } catch (e: Exception) { return null }
        try {
            if (next(ws)?.optString("type") != "auth_required" || !current()) return null
            ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
            val auth = next(ws) ?: return null
            return when (auth.optString("type")) {
                "auth_ok" -> body(ws, auth)
                "auth_invalid" -> refusedMeans
                else -> null
            }
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { ws.close() }
        }
    }

    /** Sends [msg] as call [id] and waits for its result (other messages skipped); null when the connection ended. */
    private fun ask(ws: HaSocket, id: Int, msg: JSONObject): JSONObject? {
        ws.send(msg.put("id", id).toString())
        while (true) {
            val m = next(ws) ?: return null
            if (m.optString("type") == "result" && m.optInt("id", -1) == id) return m
        }
    }

    private fun next(ws: HaSocket): JSONObject? = ws.receive()?.let(::JSONObject)

    private companion object {
        /** An entity id as Home Assistant makes them: `domain.object_id`. */
        val ENTITY_ID = Regex("^[a-z0-9_]+\\.[a-z0-9_]+$")

        /** The longest name an entity picker or a home shows. */
        const val MAX_NAME = 120
    }
}
