# MCP Server Shard

> [!NOTE]
> **Status: beta.** The optional MCP Server shard (`shards/mcp`) comes with the Google Play version and starts out turned off. On builds that load shard packages, choose **Install and enable** in the official catalog. If you upload a `.gwp` file, turn it on after installing. Use MCP for local diagnostics and administration. Home Assistant handles home control over ESPHome ([Principles](principles.md)).

The MCP Server shard runs a local [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) Streamable HTTP server directly on the panel (`http://<panel-ip>:8100/mcp` by default). It lets a local MCP client inspect panel health, read redacted logs and shard diagnostics (such as Intercom SIP audio-without-video), preview and apply allowed settings changes, and run safe panel actions—with no cloud account, Home Assistant add-on, or separate server.

## Architecture and security model

- **Authorization stays 100% in Core:** The shard never receives Home Assistant admin tokens, never exposes the panel's Home Assistant sign-in, and never reads other shards' private settings. Every request forwards the caller's `Authorization: Bearer gwc_...` token to Core's loopback [Local Manage API](manage-api.md) (`127.0.0.1:8099/manage/api/*`) with `X-Glassworks-Service: mcp`.
- **Service-bound tokens:** Core enforces `service = "mcp"` on loopback shard calls and `service = "manage-api"` on LAN `/manage/api/*` calls (ignoring `X-Glassworks-Service` from non-loopback addresses). A `manage-api` token cannot be used on MCP, and an `mcp` token cannot be used directly on the LAN Manage API.
- **No HA admin passthrough:** Both the MCP shard and Core reject non-`gwc_` bearer tokens (including Home Assistant access tokens) on the MCP path.
- **Stateless JSON-RPC over Streamable HTTP:** `POST /mcp` returns `application/json` (`202 Accepted` for notifications), `DELETE /mcp` tears down the session, and `GET /mcp` returns `405 Method Not Allowed` (no long-lived SSE streams).
- **DNS rebinding and cross-origin protection:** Strict `Host` validation allows only the panel's own IP addresses, loopback, and `.local` hostname. `Origin` is optional for native CLI/desktop MCP clients; when present, only local-network origins are accepted.
- **Instant cutoff:** Disabling or stopping the shard closes the TCP listener and drops every active `MCP-Session-Id` immediately. Pressing **Disconnect all** in the shard's settings drops active sessions without restarting the app. Revoking a client token in **Manage → Security** takes effect on the very next request.

## Discovery and pairing

### 1. Discover the panel through Home Assistant

Discovery is Home Assistant only (no separate mDNS/DNS-SD discovery beyond Home Assistant):

1. Find the panel in Home Assistant's device registry (`configuration_url` points to `http://<panel-ip>:8099/`).
2. Confirm the address is on your local network and verify identity with `GET http://192.0.2.40:8099/manage/api/hello` (`glassworks: true`, matching `model`).

### 2. Enable the MCP Server shard

1. Open **Manage → Shards** (or **Settings → Shards** on the panel).
2. On Google Play builds, turn on **MCP Server**. On other shard-capable builds, install and enable it. Glassworks restarts when you turn it on.
3. Open **MCP Server** settings to see the listening endpoint (`http://192.0.2.40:8100/mcp`), adjust the port if needed (port `8099` is reserved for Manage), and monitor or disconnect active sessions.

### 3. Enroll a scoped MCP client token

**Direct enrollment with a Home Assistant admin token** (no extra on-panel confirmation):

```sh
curl -sS -X POST http://192.0.2.40:8099/manage/api/clients \
  -H "Authorization: Bearer <ha-admin-access-token>" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Local MCP Assistant",
    "service": "mcp",
    "scopes": ["diagnostics"],
    "expires_in": 604800
  }'
```

The response includes the one-shot `gwc_...` token (stored only as a SHA-256 hash on the panel). Start with `["diagnostics"]` for read-only troubleshooting, and add `"settings"`, `"actions"`, `"software"`, or `"screen"` only when needed.

**Owner-approved enrollment without an HA token on the client:** Send `POST http://192.0.2.40:8099/manage/api/clients/enroll` with `"service": "mcp"` and approve the verification code in **Manage → Security** (see [Local Manage API](manage-api.md#enrollment-inspection-and-revocation)).

### 4. Connect your MCP client

Point any Streamable HTTP MCP client at `http://192.0.2.40:8100/mcp` with:

```http
Authorization: Bearer gwc_...
Content-Type: application/json
Accept: application/json
```

Protocol versions `2025-06-18` and `2025-03-26` are supported. Standard flow: `initialize` (returns `MCP-Session-Id`) → `notifications/initialized` → `tools/list` → `tools/call` → `DELETE /mcp` on shutdown.

## Dynamic tool catalog

`tools/list` queries Core's operation matrix (`GET /manage/api/capabilities`, or `GET /manage/api/clients/self` when `diagnostics` scope is not granted) and advertises **only** tools permitted by **both** the token's scopes and the panel's installed capabilities (for example, `capture_screen` and `identify_panel` are hidden on panels without a screen, `install` and `install-frame` are hidden when no update is available, and `install_official_shard` is hidden on Google Play builds). No other shard can register or impersonate MCP tools.

| Scope | Tool | Backing Manage API endpoint | Notes |
|---|---|---|---|
| `diagnostics` | `panel_health` | `GET /manage/api/health` | Compact health tiles, `git_commit`, physical `display` pixels/density, problem panes, updates, offered shards |
| `diagnostics` | `panel_capabilities` | `GET /manage/api/capabilities` | Panel metadata (`git_commit`, `display`), caller scopes, operation matrix, panes, shards |
| `diagnostics` | `panel_diagnostics` | `GET /manage/api/diagnostics` | Redacted panel metadata, tiles, panes, Vitro `engine` view/island breakdown, recent logs, and shard diagnostics (`shard: "intercom"`) |
| `diagnostics` | `panel_logs` | `GET /manage/api/logs` | Bounded, redacted log entries (`level`, `source`, `q`, `limit`, `since_ms`) |
| `diagnostics` | `panel_settings` | `GET /manage/api/settings` | Settings metadata and current values (never passwords or PINs) |
| `diagnostics` | `preview_setting_change` | `POST /manage/api/settings/preview` | Non-mutating validation, restart impact, confirmation/local-only checks |
| `settings` | `apply_setting_change` | `POST /manage/api/settings` | Always sends `Idempotency-Key` (pass an explicit `idempotency_key` for safe retries across disconnects/restarts); surfaces `confirmation_required` / `panel_step_required` without auto-confirming; never modifies `perPanel`, relays, Wi-Fi, or credentials |
| `actions` / `software` | `run_panel_action` | `POST /manage/api/action` | Allowed actions: `reload`, `restart`, `reboot` (`actions`, when supported), `update`, `install`, `install-frame` (`software`, when available); never factory reset or setup mode (`open-setup` / `close-setup`) |
| `actions` | `identify_panel` | `POST /manage/api/identify` | Briefly displays panel name on screen |
| `software` | `install_official_shard` | `POST /manage/api/shards` | Official catalog installs/updates only (never third-party uploads or removal) |
| `screen` | `capture_screen` | `POST /manage/api/screen` | Returns an MCP `image` (`image/jpeg`) block + `asleep` flag; refuses private screens |

HA-admin-only and physically-gated operations (setup mode `open-setup`/`close-setup`, factory reset, Wi-Fi changes, PIN changes, write-only credentials, third-party shard uploads, and shard removal) are never exposed as MCP tools.

## Common workflows

### Diagnosing a SIP door call with audio and no video

With a read-only `diagnostics` token (`service: "mcp"`), call `panel_diagnostics` with `{"shard": "intercom"}`. The redacted response reports `sip_registration`, `call_scope` (`"active"` or `"last"`), `audio_established`, `video_offered`, `video_packets_received`, `video_packets_dropped`, `video_surface_attached`, `video_first_frame_displayed`, and `video_diagnosis` (`no_video_offer`, `no_packets_received`, `surface_not_attached`, `packets_dropped`, `display_failed`, or `displayed`) without exposing SIP passwords, caller URIs, media frames, or door controls.

### Preview, apply, and verify a setting change

1. Call `preview_setting_change` (`{"section": "screen", "key": "Turn off when idle", "value": "60"}`) to confirm `status: "ready"` without changing anything.
2. Call `apply_setting_change` with the same parameters and an explicit `idempotency_key` (for example `"idle-timeout-60-1"`). Supplying the same `idempotency_key` on retry prevents double-application across disconnects and app restarts; if omitted, the shard generates a fresh key per call.
3. If Core returns `confirmation_required` with an `ask` prompt, show the prompt to the owner first and only retry with `answer: ask.id` after explicit approval. Never auto-confirm.
4. Call `panel_settings` (`{"section": "screen", "key": "Turn off when idle"}`) to verify the live value.

### Checking and verifying a Vitro dashboard

With `diagnostics` (plus optional `actions` and `screen`) scopes:

1. Call `panel_capabilities` to read `panel.display` (`width × height`, `density`, `dpi`) and `panel.git_commit` so you design at the panel's exact screen dimensions and audit against that exact Glassworks commit.
2. After reloading (`run_panel_action` with `{"action": "reload"}`), call `panel_diagnostics` (`{"log_limit": 0}`) and inspect `engine.shown` and `engine.views` to confirm every view reports `mode: "native"` and `island_count: 0` (no GeckoView islands or Home Assistant frontend fallbacks).
3. Optionally call `capture_screen` to visually verify the live panel layout without needing `adb`.

## Revocation and recovery

- **Revoke an MCP client at any time:** Open **Manage → Security** (`http://<panel-ip>:8099/security`) and click **Revoke** next to the client. Active MCP sessions fail immediately with `401 token_revoked`.
- **Disconnect active sessions without revoking tokens:** Open **Settings → Shards → MCP Server** (on the panel or on Manage) and press **Disconnect all**.
- **If the MCP shard stops or crashes:** Manage (`http://<panel-ip>:8099/`) and the panel's on-screen Settings menu keep running independently in Core.
  - Open **Manage → Shards** to inspect the shard's status line (including port conflicts or bind errors), view its structured diagnostics via `GET /manage/api/diagnostics?shard=mcp`, or turn it back on.
  - If two consecutive starts crash with shards enabled, Glassworks' crash sentinel automatically leaves shards off so the dashboard and Manage stay reachable.
- **If Home Assistant is offline:** Existing enrolled `gwc_...` MCP clients keep working within their scopes until expiry or revocation. You can still sign into Manage with the 6-digit code shown on the panel (plus Settings PIN if set) to inspect logs, disable the MCP shard, or revoke any MCP client in **Manage → Security**.
