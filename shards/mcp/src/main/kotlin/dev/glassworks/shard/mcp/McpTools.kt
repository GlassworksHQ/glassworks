/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import dev.glassworks.shard.ShardAssets
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID

/** Tool and parameter descriptions loaded from `src/main/shard/assets/tools.json`. */
internal class McpToolDocs(private val root: JSONObject) {
    fun description(tool: String): String =
        root.optJSONObject(tool)?.optString("description").orEmpty().ifEmpty { tool }

    fun param(tool: String, param: String): String =
        root.optJSONObject(tool)?.optJSONObject("params")?.optString(param).orEmpty().ifEmpty { param }

    companion object {
        val EMPTY = McpToolDocs(JSONObject())

        fun load(assets: ShardAssets): McpToolDocs = runCatching {
            val text = assets.open("tools.json").use { it.readBytes().toString(Charsets.UTF_8) }
            McpToolDocs(JSONObject(text))
        }.getOrDefault(EMPTY)

        fun parse(jsonText: String): McpToolDocs = runCatching {
            McpToolDocs(JSONObject(jsonText))
        }.getOrDefault(EMPTY)
    }
}

/**
 * Dynamic MCP tool registry and dispatcher backed exclusively by Core's Manage API (`/manage/api/`).
 *
 * Every tool maps 1:1 to a Core Manage API endpoint. Tool discovery intersects BOTH the panel's installed
 * capabilities (`available_via_api`) AND the caller token's granted scopes (`permitted`). No other shard can
 * register or impersonate tools here.
 */
internal class McpTools(private val docs: McpToolDocs = McpToolDocs.EMPTY) {

    sealed class CallOutcome {
        /** Tool executed cleanly (MCP `tools/call` result with `isError: false`). */
        class Ok(val result: JSONObject) : CallOutcome()

        /** Policy, validation, confirmation, or upstream failure surfaced as MCP tool error (`isError: true`). */
        class ToolError(val result: JSONObject) : CallOutcome()

        /** Authentication or service-binding failure that must fail the HTTP request and drop the session. */
        class AuthFailed(val status: Int, val code: String, val body: JSONObject) : CallOutcome()

        /** JSON-RPC `-32602` invalid params (unknown tool or missing required parameter). */
        class InvalidParams(val code: String) : CallOutcome()
    }

    /**
     * Builds the MCP `tools/list` array from Core's `GET /manage/api/capabilities` payload, advertising ONLY tools
     * whose backing Core operation is BOTH `available_via_api` AND `permitted` for the authenticated client.
     */
    fun listFromCapabilities(capabilities: JSONObject): JSONArray =
        listFromOperations(capabilities.optJSONArray("operations") ?: JSONArray())

    /**
     * Builds the MCP `tools/list` array from Core's `operations` matrix (from `GET /manage/api/capabilities` or
     * `GET /manage/api/clients/self`), advertising ONLY tools whose backing operation is BOTH `available_via_api` AND
     * `permitted` for the authenticated client.
     */
    fun listFromOperations(opsArray: JSONArray): JSONArray {
        val permittedOps = HashSet<String>()
        for (i in 0 until opsArray.length()) {
            val op = opsArray.optJSONObject(i) ?: continue
            if (op.optBoolean("available_via_api", false) && op.optBoolean("permitted", false)) {
                val id = op.optString("id")
                if (id.isNotEmpty()) permittedOps += id
            }
        }
        val out = JSONArray()
        if ("health" in permittedOps) out.put(toolHealth())
        if ("capabilities" in permittedOps) out.put(toolCapabilities())
        if ("diagnostics" in permittedOps) out.put(toolDiagnostics())
        if ("logs" in permittedOps) out.put(toolLogs())
        if ("settings_read" in permittedOps) out.put(toolSettings())
        if ("settings_preview" in permittedOps) out.put(toolPreviewSettingChange())
        if ("settings_write" in permittedOps) out.put(toolApplySettingChange())
        val allowedActions = buildList {
            if ("action_reload" in permittedOps) add("reload")
            if ("action_restart" in permittedOps) add("restart")
            if ("action_reboot" in permittedOps) add("reboot")
            if ("action_check_updates" in permittedOps) add("update")
            if ("action_install_update" in permittedOps) add("install")
            if ("action_install_frame" in permittedOps) add("install-frame")
        }
        if (allowedActions.isNotEmpty()) {
            out.put(toolRunPanelAction(allowedActions))
        }
        if ("action_identify" in permittedOps) out.put(toolIdentifyPanel())
        if ("shards_official_install" in permittedOps) out.put(toolInstallOfficialShard())
        if ("screen_capture" in permittedOps) out.put(toolCaptureScreen())
        return out
    }

    /**
     * Fallback tool list when a client was enrolled without `diagnostics` scope (so `GET /manage/api/capabilities`
     * returns `403 insufficient_scope` and only `GET /manage/api/clients/self` is readable).
     */
    fun listFromScopes(scopes: Set<String>): JSONArray {
        val out = JSONArray()
        if ("diagnostics" in scopes) {
            out.put(toolHealth())
            out.put(toolCapabilities())
            out.put(toolDiagnostics())
            out.put(toolLogs())
            out.put(toolSettings())
            out.put(toolPreviewSettingChange())
        }
        if ("settings" in scopes) out.put(toolApplySettingChange())
        val fallbackActions = buildList {
            if ("actions" in scopes) {
                add("reload")
                add("restart")
                add("reboot")
            }
            if ("software" in scopes) {
                add("update")
                add("install")
                add("install-frame")
            }
        }
        if (fallbackActions.isNotEmpty()) out.put(toolRunPanelAction(fallbackActions))
        if ("actions" in scopes) out.put(toolIdentifyPanel())
        if ("software" in scopes) out.put(toolInstallOfficialShard())
        if ("screen" in scopes) out.put(toolCaptureScreen())
        return out
    }

    fun call(name: String, args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val allowedKeys = ALLOWED_ARGS[name] ?: return CallOutcome.InvalidParams("unknown_tool")
        for (k in args.keys()) {
            if (k !in allowedKeys) return CallOutcome.InvalidParams("unknown_argument")
        }
        return when (name) {
            TOOL_PANEL_HEALTH -> dispatchJson(bridge.get("/manage/api/health", emptyMap(), token))
            TOOL_PANEL_CAPABILITIES -> dispatchJson(bridge.get("/manage/api/capabilities", emptyMap(), token))
            TOOL_PANEL_DIAGNOSTICS -> callDiagnostics(args, token, bridge)
            TOOL_PANEL_LOGS -> callLogs(args, token, bridge)
            TOOL_PANEL_SETTINGS -> callSettings(args, token, bridge)
            TOOL_PREVIEW_SETTING -> callPreviewSetting(args, token, bridge)
            TOOL_APPLY_SETTING -> callApplySetting(args, token, bridge)
            TOOL_RUN_ACTION -> callRunAction(args, token, bridge)
            TOOL_IDENTIFY_PANEL -> callIdentify(args, token, bridge)
            TOOL_INSTALL_SHARD -> callInstallShard(args, token, bridge)
            TOOL_CAPTURE_SCREEN -> callCaptureScreen(args, token, bridge)
            else -> CallOutcome.InvalidParams("unknown_tool")
        }
    }

    private fun callDiagnostics(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val q = LinkedHashMap<String, String>()
        optNonBlank(args, "shard")?.let { q["shard"] = it }
        if (args.has("log_limit") && !args.isNull("log_limit")) {
            val lim = args.optInt("log_limit", -1)
            if (lim < 0) return CallOutcome.InvalidParams("invalid_log_limit")
            q["log_limit"] = lim.coerceIn(0, 200).toString()
        }
        optNonBlank(args, "log_level")?.let { q["log_level"] = it }
        optNonBlank(args, "log_source")?.let { q["log_source"] = it }
        optNonBlank(args, "log_q")?.let { q["log_q"] = it }
        if (args.optBoolean("include_report", false)) q["include_report"] = "1"
        return dispatchJson(bridge.get("/manage/api/diagnostics", q, token))
    }

    private fun callLogs(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val q = LinkedHashMap<String, String>()
        optNonBlank(args, "level")?.let { q["level"] = it }
        optNonBlank(args, "source")?.let { q["source"] = it }
        optNonBlank(args, "q")?.let { q["q"] = it }
        if (args.has("limit") && !args.isNull("limit")) {
            val lim = args.optInt("limit", -1)
            if (lim < 1) return CallOutcome.InvalidParams("invalid_limit")
            q["limit"] = lim.coerceIn(1, 200).toString()
        }
        if (args.has("since_ms") && !args.isNull("since_ms")) {
            q["since_ms"] = args.optLong("since_ms", 0L).toString()
        }
        return dispatchJson(bridge.get("/manage/api/logs", q, token))
    }

    private fun callSettings(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val q = LinkedHashMap<String, String>()
        optNonBlank(args, "section")?.let { q["section"] = it }
        optNonBlank(args, "key")?.let { q["key"] = it }
        return dispatchJson(bridge.get("/manage/api/settings", q, token))
    }

    private fun callPreviewSetting(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val section = optNonBlank(args, "section") ?: return CallOutcome.InvalidParams("missing_section")
        val key = optNonBlank(args, "key")
        val path = optNonBlank(args, "path")
        if (key == null && path == null) return CallOutcome.InvalidParams("missing_key")
        val value = optStringValue(args, "value") ?: return CallOutcome.InvalidParams("missing_value")
        val body = JSONObject().put("section", section).put("value", value)
        if (key != null) body.put("key", key)
        if (path != null) body.put("path", path)
        return dispatchJson(bridge.postJson("/manage/api/settings/preview", body.toString(), token))
    }

    private fun callApplySetting(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val section = optNonBlank(args, "section") ?: return CallOutcome.InvalidParams("missing_section")
        val key = optNonBlank(args, "key")
        val path = optNonBlank(args, "path")
        if (key == null && path == null) return CallOutcome.InvalidParams("missing_key")
        val value = optStringValue(args, "value") ?: return CallOutcome.InvalidParams("missing_value")

        // Always send an Idempotency-Key header (callers should pass an explicit idempotency_key for retry safety).
        val rawIdem = optNonBlank(args, "idempotency_key")
        val idempotencyKey = if (rawIdem != null) {
            if (!isValidIdempotencyKey(rawIdem)) return CallOutcome.InvalidParams("invalid_idempotency_key")
            rawIdem
        } else {
            "mcp-" + UUID.randomUUID().toString()
        }

        val body = JSONObject().put("section", section).put("value", value)
        if (key != null) body.put("key", key)
        if (path != null) body.put("path", path)
        // Never auto-confirm: only forward an explicit caller-supplied answer token.
        optNonBlank(args, "answer")?.let { body.put("answer", it) }

        val headers = mapOf("Idempotency-Key" to idempotencyKey)
        return dispatchJson(bridge.postJson("/manage/api/settings", body.toString(), token, headers))
    }

    private fun callRunAction(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val action = optNonBlank(args, "action") ?: return CallOutcome.InvalidParams("missing_action")
        val body = JSONObject().put("action", action)
        return dispatchJson(bridge.postJson("/manage/api/action", body.toString(), token))
    }

    private fun callIdentify(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val body = JSONObject()
        optNonBlank(args, "name")?.let { body.put("name", it) }
        return dispatchJson(bridge.postJson("/manage/api/identify", body.toString(), token))
    }

    private fun callInstallShard(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val id = optNonBlank(args, "id") ?: return CallOutcome.InvalidParams("missing_id")
        val offer = optNonBlank(args, "offer") ?: return CallOutcome.InvalidParams("missing_offer")
        val uses = optStringValue(args, "uses") ?: return CallOutcome.InvalidParams("missing_uses")
        val body = JSONObject().put("id", id).put("offer", offer).put("uses", uses)
        return dispatchJson(bridge.postJson("/manage/api/shards", body.toString(), token))
    }

    private fun callCaptureScreen(args: JSONObject, token: String, bridge: ManageBridge): CallOutcome {
        val size = optNonBlank(args, "size") ?: "small"
        if (size != "small" && size != "full") return CallOutcome.InvalidParams("invalid_size")
        val body = JSONObject().put("size", size)
        return when (val call = bridge.postJson("/manage/api/screen", body.toString(), token, maxBytes = ManageApiClient.MAX_IMAGE_BYTES)) {
            ManageCallResult.Timeout -> toolErrorJson(JSONObject().put("code", "upstream_timeout"))
            is ManageCallResult.Unreachable -> toolErrorJson(JSONObject().put("code", call.code))
            is ManageCallResult.Ok -> {
                val res = call.response
                checkAuthFailure(res)?.let { return it }
                if (res.status in 200..299 && res.contentType.lowercase().startsWith("image/")) {
                    val mime = res.contentType.substringBefore(';').trim()
                    val b64 = Base64.getEncoder().encodeToString(res.body)
                    val asleep = res.headers["x-glassworks-asleep"] == "1"
                    val meta = JSONObject()
                        .put("mime_type", mime)
                        .put("bytes", res.body.size)
                        .put("asleep", asleep)
                    val content = JSONArray()
                        .put(JSONObject().put("type", "image").put("data", b64).put("mimeType", mime))
                        .put(JSONObject().put("type", "text").put("text", meta.toString()))
                    CallOutcome.Ok(
                        JSONObject()
                            .put("content", content)
                            .put("structuredContent", meta)
                            .put("isError", false),
                    )
                } else {
                    wrapJsonResponse(res)
                }
            }
        }
    }

    private fun dispatchJson(call: ManageCallResult): CallOutcome = when (call) {
        ManageCallResult.Timeout -> toolErrorJson(JSONObject().put("code", "upstream_timeout"))
        is ManageCallResult.Unreachable -> toolErrorJson(JSONObject().put("code", call.code))
        is ManageCallResult.Ok -> {
            checkAuthFailure(call.response)?.let { return it }
            wrapJsonResponse(call.response)
        }
    }

    private fun checkAuthFailure(res: ManageResponse): CallOutcome.AuthFailed? {
        if (res.status == 401) {
            val parsed = parseJsonObject(res.text()) ?: JSONObject().put("code", "unauthorized")
            return CallOutcome.AuthFailed(401, parsed.optString("code", "unauthorized"), parsed)
        }
        if (res.status == 403) {
            val parsed = parseJsonObject(res.text())
            if (parsed?.optString("code") == "service_mismatch") {
                return CallOutcome.AuthFailed(403, "service_mismatch", parsed)
            }
        }
        return null
    }

    private fun wrapJsonResponse(res: ManageResponse): CallOutcome {
        val text = res.text()
        val parsed = parseJsonObject(text)
        val payload = parsed ?: JSONObject().put("status", res.status).put("code", "upstream_error")
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", payload.toString()))
        val isError = res.status !in 200..299
        val wrapped = JSONObject()
            .put("content", content)
            .put("structuredContent", payload)
            .put("isError", isError)
        return if (isError) CallOutcome.ToolError(wrapped) else CallOutcome.Ok(wrapped)
    }

    private fun toolErrorJson(obj: JSONObject): CallOutcome.ToolError = CallOutcome.ToolError(
        JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", obj.toString())))
            .put("structuredContent", obj)
            .put("isError", true),
    )

    // ------------------------------------------------------------------ tool schemas

    private fun toolHealth() = tool(
        name = TOOL_PANEL_HEALTH,
        properties = JSONObject(),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun toolCapabilities() = tool(
        name = TOOL_PANEL_CAPABILITIES,
        properties = JSONObject(),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun toolDiagnostics() = tool(
        name = TOOL_PANEL_DIAGNOSTICS,
        properties = JSONObject()
            .put("shard", prop(TOOL_PANEL_DIAGNOSTICS, "shard", "string"))
            .put("log_limit", prop(TOOL_PANEL_DIAGNOSTICS, "log_limit", "integer").put("minimum", 0).put("maximum", 200))
            .put("log_level", prop(TOOL_PANEL_DIAGNOSTICS, "log_level", "string").put("enum", JSONArray(listOf("info", "warning", "error"))))
            .put("log_source", prop(TOOL_PANEL_DIAGNOSTICS, "log_source", "string"))
            .put("log_q", prop(TOOL_PANEL_DIAGNOSTICS, "log_q", "string"))
            .put("include_report", prop(TOOL_PANEL_DIAGNOSTICS, "include_report", "boolean")),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun toolLogs() = tool(
        name = TOOL_PANEL_LOGS,
        properties = JSONObject()
            .put("level", prop(TOOL_PANEL_LOGS, "level", "string").put("enum", JSONArray(listOf("info", "warning", "error"))))
            .put("source", prop(TOOL_PANEL_LOGS, "source", "string"))
            .put("q", prop(TOOL_PANEL_LOGS, "q", "string"))
            .put("limit", prop(TOOL_PANEL_LOGS, "limit", "integer").put("minimum", 1).put("maximum", 200))
            .put("since_ms", prop(TOOL_PANEL_LOGS, "since_ms", "integer")),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun toolSettings() = tool(
        name = TOOL_PANEL_SETTINGS,
        properties = JSONObject()
            .put("section", prop(TOOL_PANEL_SETTINGS, "section", "string"))
            .put("key", prop(TOOL_PANEL_SETTINGS, "key", "string")),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun toolPreviewSettingChange() = tool(
        name = TOOL_PREVIEW_SETTING,
        properties = JSONObject()
            .put("section", prop(TOOL_PREVIEW_SETTING, "section", "string"))
            .put("key", prop(TOOL_PREVIEW_SETTING, "key", "string"))
            .put("value", prop(TOOL_PREVIEW_SETTING, "value", "string"))
            .put("path", prop(TOOL_PREVIEW_SETTING, "path", "string")),
        required = listOf("section", "value"),
        readOnly = true,
        idempotent = true,
        anyOfRequired = listOf("key", "path"),
    )

    private fun toolApplySettingChange() = tool(
        name = TOOL_APPLY_SETTING,
        properties = JSONObject()
            .put("section", prop(TOOL_APPLY_SETTING, "section", "string"))
            .put("key", prop(TOOL_APPLY_SETTING, "key", "string"))
            .put("value", prop(TOOL_APPLY_SETTING, "value", "string"))
            .put("idempotency_key", prop(TOOL_APPLY_SETTING, "idempotency_key", "string"))
            .put("answer", prop(TOOL_APPLY_SETTING, "answer", "string"))
            .put("path", prop(TOOL_APPLY_SETTING, "path", "string")),
        required = listOf("section", "value"),
        readOnly = false,
        idempotent = true,
        anyOfRequired = listOf("key", "path"),
    )

    private fun toolRunPanelAction(allowedActions: List<String>) = tool(
        name = TOOL_RUN_ACTION,
        properties = JSONObject()
            .put("action", prop(TOOL_RUN_ACTION, "action", "string").put("enum", JSONArray(allowedActions))),
        required = listOf("action"),
        readOnly = false,
        idempotent = false,
    )

    private fun toolIdentifyPanel() = tool(
        name = TOOL_IDENTIFY_PANEL,
        properties = JSONObject()
            .put("name", prop(TOOL_IDENTIFY_PANEL, "name", "string")),
        required = emptyList(),
        readOnly = false,
        idempotent = true,
    )

    private fun toolInstallOfficialShard() = tool(
        name = TOOL_INSTALL_SHARD,
        properties = JSONObject()
            .put("id", prop(TOOL_INSTALL_SHARD, "id", "string"))
            .put("offer", prop(TOOL_INSTALL_SHARD, "offer", "string"))
            .put("uses", prop(TOOL_INSTALL_SHARD, "uses", "string")),
        required = listOf("id", "offer", "uses"),
        readOnly = false,
        idempotent = false,
    )

    private fun toolCaptureScreen() = tool(
        name = TOOL_CAPTURE_SCREEN,
        properties = JSONObject()
            .put("size", prop(TOOL_CAPTURE_SCREEN, "size", "string").put("enum", JSONArray(listOf("small", "full")))),
        required = emptyList(),
        readOnly = true,
        idempotent = true,
    )

    private fun prop(tool: String, name: String, type: String): JSONObject =
        JSONObject().put("type", type).put("description", docs.param(tool, name))

    private fun tool(
        name: String,
        properties: JSONObject,
        required: List<String>,
        readOnly: Boolean,
        idempotent: Boolean,
        anyOfRequired: List<String> = emptyList(),
    ): JSONObject {
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("additionalProperties", false)
        if (required.isNotEmpty()) schema.put("required", JSONArray(required))
        if (anyOfRequired.isNotEmpty()) {
            schema.put("anyOf", JSONArray(anyOfRequired.map { JSONObject().put("required", JSONArray(listOf(it))) }))
        }
        val annotations = JSONObject()
            .put("readOnlyHint", readOnly)
            .put("destructiveHint", false)
            .put("idempotentHint", idempotent)
            .put("openWorldHint", false)
        return JSONObject()
            .put("name", name)
            .put("description", docs.description(name))
            .put("inputSchema", schema)
            .put("annotations", annotations)
    }

    private fun optNonBlank(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun optStringValue(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key)?.toString()
    }

    private fun parseJsonObject(text: String): JSONObject? = runCatching {
        if (text.isBlank()) null else JSONObject(text)
    }.getOrNull()

    companion object {
        const val TOOL_PANEL_HEALTH = "panel_health"
        const val TOOL_PANEL_CAPABILITIES = "panel_capabilities"
        const val TOOL_PANEL_DIAGNOSTICS = "panel_diagnostics"
        const val TOOL_PANEL_LOGS = "panel_logs"
        const val TOOL_PANEL_SETTINGS = "panel_settings"
        const val TOOL_PREVIEW_SETTING = "preview_setting_change"
        const val TOOL_APPLY_SETTING = "apply_setting_change"
        const val TOOL_RUN_ACTION = "run_panel_action"
        const val TOOL_IDENTIFY_PANEL = "identify_panel"
        const val TOOL_INSTALL_SHARD = "install_official_shard"
        const val TOOL_CAPTURE_SCREEN = "capture_screen"

        const val MAX_IDEMPOTENCY_KEY_LENGTH = 128

        /** Matches Core's `ApiIdempotency.validId`: 1..128 printable ASCII non-space characters. */
        fun isValidIdempotencyKey(raw: String): Boolean =
            raw.isNotEmpty() && raw.length <= MAX_IDEMPOTENCY_KEY_LENGTH && raw.all { it.code in 0x21..0x7E }

        private val ALLOWED_ARGS: Map<String, Set<String>> = mapOf(
            TOOL_PANEL_HEALTH to emptySet(),
            TOOL_PANEL_CAPABILITIES to emptySet(),
            TOOL_PANEL_DIAGNOSTICS to setOf("shard", "log_limit", "log_level", "log_source", "log_q", "include_report"),
            TOOL_PANEL_LOGS to setOf("level", "source", "q", "limit", "since_ms"),
            TOOL_PANEL_SETTINGS to setOf("section", "key"),
            TOOL_PREVIEW_SETTING to setOf("section", "key", "value", "path"),
            TOOL_APPLY_SETTING to setOf("section", "key", "value", "idempotency_key", "answer", "path"),
            TOOL_RUN_ACTION to setOf("action"),
            TOOL_IDENTIFY_PANEL to setOf("name"),
            TOOL_INSTALL_SHARD to setOf("id", "offer", "uses"),
            TOOL_CAPTURE_SCREEN to setOf("size"),
        )
    }
}
