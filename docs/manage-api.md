# Local Manage API

Every Glassworks panel serves a local management HTTP API under `http://<panel-ip>:8099/manage/api/`. It powers [All panels](manage.md#other-panels-through-home-assistant) and lets authorized local tools discover a panel, inspect capabilities and redacted diagnostics, preview and apply allowed settings changes, and verify state across disconnects and restarts without parsing HTML or using ADB. If you use an AI agent, give it <https://www.glassworks.dev/agents/panel.md>, which has everything it needs.

> [!NOTE]
> Normal home control stays in Home Assistant over ESPHome ([Principles](principles.md)). The Manage API is for local panel administration and diagnostics only—nothing gets installed in Home Assistant, and there is no cloud service or fleet-wide secret.

## Get access

You need the panel's address and a yes from its owner. Nothing else, and no code from this repo. An AI agent or script does this:

1. **Check that it's a panel.** `GET http://192.0.2.40:8099/manage/api/hello` answers `"glassworks": true`.
2. **Ask for a token.** Ask only for the [scopes](#scopes) you need. `expires_in` is in seconds.
   ```sh
   curl -s http://192.0.2.40:8099/manage/api/clients/enroll -H 'Content-Type: application/json' \
     -d '{"name":"My AI agent","scopes":["diagnostics"],"expires_in":604800,"service":"manage-api"}'
   ```
   The answer has a `request_id`, a `poll_token` (keep it private) and a `verification_code`.
3. **Ask the owner to approve.** Give them the `verification_code` and `http://192.0.2.40:8099/security`. They sign in as a Home Assistant administrator, check that the code matches, and approve or deny. They have 10 minutes.
4. **Collect the token.** Send `{"request_id":"...","poll_token":"..."}` to `POST /manage/api/clients/enroll/poll` every 2 seconds. `202` means the owner hasn't answered yet. `200` has the `token`, once: save it in a file only you can read. `403` means no, and `410` means the request ran out.
5. **Use it.** Send `Authorization: Bearer gwc_...` with every request, such as `GET /manage/api/health`.

The panel says this too. `hello`, and a `401` for a request with no token or with a `gwc_...` token that no longer works, carry an `enroll` object with the paths, an example body, the scopes, what each poll status means and, in `docs`, the address of a guide an AI agent can read. App versions released before it don't have `enroll`, but the steps are the same.

## Compatibility policy

- **Wire version (`api: 1`) stays backwards-compatible.** Existing v1 endpoints (`/manage/api/hello`, `/manage/api/settings`, `/manage/api/health`, `/manage/api/backup`, `/manage/api/screen`, `/manage/api/identify`, `/manage/api/action`, `/manage/api/shards`) keep their v1 fields and status codes so All panels works across versions.
- **Extended schema (`schema_version: 2`) is additive.** New endpoints (`/manage/api/capabilities`, `/manage/api/settings/preview`, `/manage/api/diagnostics`, `/manage/api/logs`, `/manage/api/clients*`) and additive metadata fields (`code`, `status`, `writable`, `local_only`, `panel_step_required`) extend v1 without breaking older clients.
- **Detecting older panels safely:**
  1. Call `GET /manage/api/hello` (unauthenticated) to verify `glassworks: true` and confirm `model` matches Home Assistant's device registry.
  2. Probe `GET /manage/api/capabilities` (authenticated). A `200` with `schema_version >= 2` confirms preview, idempotency, structured diagnostics, and scoped client enrollment.
  3. A `404` means the panel runs an older v1 Manage API: fall back to `GET /manage/api/settings` and `GET /manage/api/health`. Because preview is a separate path (`POST /manage/api/settings/preview`), sending a preview to an older panel safely returns `404` instead of mutating a setting.

## Discovery

Panel discovery is Home Assistant only (no separate mDNS/DNS-SD discovery protocol beyond Home Assistant). Use Home Assistant's local WebSocket API (`config/device_registry/list`, `config_entries/get` filtered to `domain == "esphome"`) to find devices whose `configuration_url` points to `http://<local-host>:8099/`. Before sending any credentials to a device:

1. Verify the host is on your local network (private IP, link-local, loopback, or `.local` mDNS name).
2. Call `GET /manage/api/hello` without an `Authorization` header and verify `glassworks == true` and `model` matches the Home Assistant device registry entry.

## Authorization and permission model

Two authentication mechanisms are accepted on `/manage/api/*`. Browser session cookies are always ignored.

| Method | Header | Behavior |
|---|---|---|
| **Enrolled per-panel client** *(recommended)* | `Authorization: Bearer gwc_...` | Scoped to explicit least-privilege permissions, bound to this panel and its Home Assistant address, persisted only as a SHA-256 hash (`manage/clients.json`), expires automatically, and **continues working during Home Assistant outages** until expired or revoked. |
| **Home Assistant administrator** | `Authorization: Bearer <ha-access-token>` | Verified directly with this panel's local Home Assistant (`auth/current_user`, `is_admin == true`). Grants full API scopes and client enrollment/management. |

### Scopes

| Scope | Grants | Explicitly excluded |
|---|---|---|
| `diagnostics` | `GET /manage/api/capabilities`, `/health`, `/settings`, `/diagnostics`, `/logs`, `/backup`, `POST /manage/api/settings/preview` (read-only) | Any write, action, shard install, screenshot, or credential read |
| `settings` | `POST /manage/api/settings` for allowed panel settings | `perPanel` settings (HA URL, dashboard, relays), `Trusted HTTP addresses` (HA admin only), Wi-Fi, PIN, write-only `SignIn` credentials, physically-gated actions |
| `actions` | `POST /manage/api/action` (`reload`, `restart`, `reboot`), `POST /manage/api/identify` | `open-setup` / `close-setup` (HA admin only), factory reset |
| `software` | `POST /manage/api/action` (`update`, `install`, `install-frame`), `POST /manage/api/shards` (official catalog only) | Third-party `.gwp` uploads/links, shard removal |
| `screen` | `POST /manage/api/screen` (JPEG snapshot) | Remote touch control |

### Enrollment, inspection, and revocation

1. **Direct enrollment (HA administrator token):** `POST /manage/api/clients` with `Authorization: Bearer <ha-admin-token>` (verified fresh with Home Assistant, rate-limited per IP):
   ```json
   {
     "name": "Local Diagnostics CLI",
     "scopes": ["diagnostics", "settings"],
     "expires_in": 604800,
     "service": "manage-api"
   }
   ```
   Returns `201 Created` with `{ "token": "gwc_...", "client": { ... } }`. The raw token is returned once and never stored or retrievable again.
   - **Owner-approved enrollment (no HA token on client):**
     - Client calls `POST /manage/api/clients/enroll` with `{ "name", "scopes", "expires_in", "service" }`. Returns `202 Accepted` with `request_id`, `poll_token`, `verification_code`, `approval_url: "/security"`, and `expires_at`.
     - Owner signs into Manage → **Security** as a Home Assistant administrator, verifies `verification_code`, requested scopes, expiry duration, and service, and clicks **Approve** or **Deny**.
     - Client polls `POST /manage/api/clients/enroll/poll` with `{ "request_id", "poll_token" }` (`202` pending, `200` approved with one-shot token, `403` `enrollment_denied`, `410` `enrollment_expired`).
   - **Sign-in for MCP clients:** while the MCP Server shard runs, Core also serves OAuth 2.1 at `/.well-known/oauth-authorization-server` and `/oauth/*`, for `"service": "mcp"` only ([MCP Server](mcp.md#3-connect-an-app)).
   - **On a page:** **Manage → Security → Create a token**.
3. **Inspection and revocation:**
   - **Manage → Security** lists every enrolled client (name, scopes, approver, expiry) with one-click **Revoke**.
   - **API:** `GET /manage/api/clients` (HA admin), `GET /manage/api/clients/self`, `DELETE /manage/api/clients/<id>` (HA admin, or `self` for the caller), `POST /manage/api/clients/revoke`.
   - **Automatic invalidation:** Enrolled clients are invalidated on token expiry, revocation, Home Assistant address change (observed by Manage), or factory reset.
   - **No self-escalation:** An enrolled `gwc_...` client cannot directly enroll other clients (`POST /manage/api/clients`), list other clients, approve pending requests, or modify its own scopes.

### Transport, physical approvals, and HA outage recovery

- **Local LAN transport:** Manage runs on local HTTP port `8099` (like local Home Assistant) with strict `Host` header validation to block DNS rebinding and private-network CORS checks (`ManageApi.localOrigin`). Use only on a trusted LAN.
- **Manage-UI-only boundaries preserved:** Factory reset, Wi-Fi changes, Network ADB, third-party shard installs/uploads, and shard removal are never exposed through `/manage/api/*`. `GET /manage/api/capabilities` marks them `available_via_api: false, panel_step_required: true, reason_code: "physical_approval_required"`. Network setup control (`open-setup`, `close-setup`) and `Trusted HTTP addresses` remain restricted to live Home Assistant administrators (`ha_admin_required` for scoped clients).
- **When Home Assistant is offline:** Existing enrolled `gwc_...` clients keep working within their granted scopes until expiry or revocation. An owner standing at the panel can sign into Manage with the 6-digit panel code (and Settings PIN if set) to inspect and **revoke** any client or deny pending requests on `/security` without Home Assistant. Approving new clients still requires a Home Assistant administrator.

## Endpoints

Both `application/x-www-form-urlencoded` and `application/json` request bodies are accepted on `POST` endpoints.

| Method & Path | Scope | Purpose |
|---|---|---|
| `GET /manage/api/hello` | Public | Minimal panel identity (`api`, `glassworks`, `model`) and how to [get access](#get-access) (`enroll`) |
| `GET /manage/api/capabilities` | `diagnostics` | Panel metadata (including `git_commit` and `display` pixels/density when available), caller auth/scopes, feature flags, operation matrix, all panes, installed & offered shards |
| `GET /manage/api/settings` | `diagnostics` | Settings sections and items with types, allowed values, `writable`, `write_only`, `local_only`. Optional `?section=<id>&key=<key>` filters |
| `POST /manage/api/settings/preview` | `diagnostics` | Non-mutating validation & preview through Core's `SettingsChange.validate`. Reports `current`, `proposed`, `changed`, `restarts`, `requires_confirmation`, `panel_step_required`, `reason_code` |
| `POST /manage/api/settings` | `settings` | Apply a setting change with optional `Idempotency-Key` header / `request_id` and confirmation `answer` |
| `GET /manage/api/diagnostics` | `diagnostics` | Redacted, bounded panel metadata (including `git_commit` and `display`), tiles, panes, engine/Vitro view & browser-island breakdown, shard diagnostics (`?shard=<id>`), recent logs (`?log_limit=0..200&log_level=...`), optional text report (`?include_report=1`) |
| `GET /manage/api/logs` | `diagnostics` | Redacted, bounded log entries (`?level=info\|warning\|error&source=...&q=...&limit=1..200&since_ms=...`) |
| `GET /manage/api/health` | `diagnostics` | Compact panel health, `git_commit`, `display` (`width`, `height`, `density`, `dpi`), tiles, problem panes, updates, offered shards, actions |
| `GET /manage/api/backup` | `diagnostics` | Redacted settings backup JSON |
| `POST /manage/api/action` | `actions` / `software` / HA Admin | `reload`, `restart`, `reboot` (`actions`); `update`, `install`, `install-frame` (`software`); `open-setup`, `close-setup` (HA admin only) |
| `POST /manage/api/identify` | `actions` | Briefly show panel name on screen |
| `POST /manage/api/shards` | `software` | Install or update an official catalog shard |
| `POST /manage/api/screen` | `screen` | Capture JPEG snapshot (`size=small\|full`) |
| `POST /manage/api/clients` | HA Admin | Direct scoped client enrollment |
| `GET /manage/api/clients` | HA Admin | List enrolled clients (metadata only) |
| `GET /manage/api/clients/self` | Authenticated | Inspect caller identity, granted scopes, permitted `operations` availability matrix, and the panel's `model` |
| `DELETE /manage/api/clients/<id>` | HA Admin / self | Revoke a client immediately |
| `POST /manage/api/clients/enroll` | Public (rate-limited) | Start owner-approved enrollment request |
| `POST /manage/api/clients/enroll/poll` | `poll_token` | Poll enrollment request status and collect one-shot token |

## Preview, apply, confirmations, and idempotent retries

1. **Preview first (`POST /manage/api/settings/preview`):**
   ```json
   { "section": "screen", "key": "Turn off when idle", "value": "60" }
   ```
   Returns `200` with `status` (`"ready"`, `"unchanged"`, `"approval_required"`, `"invalid"`, `"blocked"`, or `"insufficient_scope"`), `valid`, `allowed`, `panel_step_required`, and `current`. Conditional fields depend on `status`: `proposed`, `changed`, `restarts`, and `requires_confirmation` are present when `valid == true` (omitted on `"invalid"` and `"blocked"`), `confirmation` is included when `requires_confirmation == true`, and `reason_code` / `problem` are included on `"invalid"`, `"blocked"`, and `"insufficient_scope"` (omitted on `"ready"`, `"unchanged"`, and `"approval_required"`).
2. **Apply (`POST /manage/api/settings`) with `Idempotency-Key`:**
   ```http
   POST /manage/api/settings HTTP/1.1
   Authorization: Bearer gwc_...
   Content-Type: application/json
   Idempotency-Key: idle-timeout-2026-12-27-01

   {"section":"screen","key":"Turn off when idle","value":"60"}
   ```
   Outcomes:
   - `200` `{ "ok": true, "status": "applied" | "unchanged", "changed": true|false, "restart": true|false, "section": ..., "key": ..., "value": ..., "shown": ... }`
   - `202` `{ "pending": true, "status": "pending", ... }`
   - `409` `{ "code": "confirmation_required" | "approval_expired" | "approval_mismatch", "status": ..., "ask": { "title", "detail", "action", "id", "expires_at" } }`
   - `409` `{ "code": "idempotency_conflict", "problem": ... }` when an `Idempotency-Key` is reused for a different change.
   - `422` `{ "code": "invalid_option" | "out_of_range" | "per_panel_protected" | "write_only_credential" | "physical_approval_required" | "apply_failed", "panel_step_required": ..., "problem": ... }`
3. **Safe retries across disconnects and restarts:** Completed writes keyed by `Idempotency-Key` (or `request_id`) are recorded in a bounded persistent journal (`manage/api-idempotency.json`, storing only SHA-256 request fingerprints and redacted responses—up to **64 entries shared across all callers** and at most **1 hour** TTL). Newer writes across callers can evict older entries before 1 hour, so 1 hour is a maximum TTL rather than guaranteed retention once the 64-entry ring fills. Retrying an unexpired, un-evicted request after a disconnect or restart returns the recorded redacted response with `"replayed": true` without re-applying.
4. **Verify:** Reconnect and call `GET /manage/api/settings?section=screen&key=Turn+off+when+idle` to confirm the live value.

### Screen sleep

`sleep_mode` in section `screen` is `off` (**Screen off** on the page), `dim` (**Dim**) or `none` (**Stay on**), and `dim_brightness`, how dark `dim` gets, is a percentage in steps of 5, with `0` for black. Both are always listed, so you can set the brightness before the mode. `Turn off when idle` and `Wake when someone's near` still work as before Sleep mode: `0` or `off` keeps the screen on, and a time or `on` lets it sleep again without changing `dim`. Copying settings and restoring a backup follow `sleep_mode` where the source has it, over those two. For a source without it (1.2 and older) the time decides: above `0` means `off`, and `0` means `none`.

`Turn off when idle` lists its `choices`, and takes any whole number of seconds from `min` to `max`, like **Idle timeout** in Home Assistant.

### Order

Settings are listed in the order to set them in. In `appearance` the theme comes last, because saving a custom color also picks the Custom theme. A text setting with nothing in it has an empty `value`, and `shown` says so in words.

## Machine-readable error codes

Every JSON error includes a stable `code` alongside the localized `problem` string so clients never parse translated UI copy:

- **Auth:** `unauthorized` (no token, or a wrong `poll_token`), `token_refused` (Home Assistant didn't confirm the token, with `"refused": true` when it turned the token away, so there's no point in sending it again; or the panel doesn't know this `gwc_...` token), `token_expired`, `token_revoked`, `not_admin`, `ha_admin_required`, `ha_not_configured`, `ha_address_changed`, `ha_busy`, `insufficient_scope`, `service_mismatch`, `rate_limited`
- **Routing & storage:** `not_found`, `method_not_allowed`, `persistence_failed`
- **Validation & policy:** `invalid_json`, `invalid_request`, `setting_missing`, `too_long`, `invalid_characters`, `not_available`, `invalid_number`, `invalid_color`, `invalid_decimal`, `invalid_boolean`, `out_of_range`, `invalid_option`, `invalid_time_range`, `unsupported_item`, `per_panel_protected`, `write_only_credential`, `physical_approval_required`, `local_only`, `confirmation_required`, `approval_expired`, `approval_mismatch`, `idempotency_conflict`, `apply_failed`
- **Enrollment:** `enrollment_pending`, `enrollment_denied`, `enrollment_expired`, `client_not_found`, `invalid_client_name`, `invalid_scope`, `invalid_service`, `invalid_ttl`
- **Fleet & screen:** `action_not_found`, `action_unavailable`, `shard_not_offered`, `shard_offer_changed`, `shards_unavailable`, `screen_unavailable`, `screen_busy`, `screen_dark`, `screen_private`, `screen_empty`, `screen_timeout`

## Engine & Vitro diagnostics

When the panel reports engine state, `GET /manage/api/diagnostics` includes an `engine` object (also returned by the MCP shard's `panel_diagnostics` tool) with live Vitro rendering details:

```json
{
  "engine": {
    "name": "Vitro",
    "vitro_enabled": true,
    "vitro_active": true,
    "sentinel_disabled": false,
    "shown": {
      "name": "Home",
      "mode": "mixed",
      "island_count": 1,
      "islands": [
        {
          "where": "home › section 2 › card 3 (custom:mushroom-media-player-card)",
          "why": "custom card"
        }
      ]
    },
    "views": [
      { "name": "Home", "mode": "mixed", "island_count": 1, "islands": [ ... ] },
      { "name": "Map", "mode": "frontend", "fallback_reason": "a `map` card", "island_count": 0, "islands": [] }
    ],
    "unread_icon_sets": ["phu"]
  }
}
```

- `mode` is `"native"` (all Vitro), `"mixed"` (Vitro with one or more browser-view islands), or `"frontend"` (full Home Assistant frontend fallback, with `fallback_reason`).
- All strings pass through `Redact.text`, and `views` (64), `islands` per view (32), and `unread_icon_sets` (32) are bounded with `*_truncated: true` when capped.
- When Vitro is disabled or inactive (`vitro_active: false`), `shown` is omitted and `views` / `unread_icon_sets` are empty.

## Shard diagnostics contract & Intercom example

Running shards can publish structured, redacted diagnostics through `ShardContext.diagnostics` (`ShardDiagnostics.Snapshot`, SDK `apiVersion` 2). Core (`ShardDiagnosticsStore`) enforces strict bounds (80-char summary, max 32 flat fields, 64-char keys, 160-char values), runs every value through `Redact.text`, attaches each snapshot under the shard's own entry (`shards[].diagnostics`), and clears snapshots automatically when the shard stops.

### Diagnosing a SIP door call with audio and no video

With a read-only `diagnostics` client token (`gwc_...`), query:

```http
GET /manage/api/diagnostics?shard=intercom HTTP/1.1
Authorization: Bearer gwc_...
```

Intercom reports redacted registration and current/last call pipeline fields (no SIP credentials, caller names/URIs, SDP, audio, video frames, or door controls):

```json
{
  "shards": [
    {
      "id": "intercom",
      "version": "1.1.0",
      "running": true,
      "diagnostics": {
        "schema_version": 1,
        "state": "problem",
        "summary": "video_packets_dropped",
        "fields": {
          "sip_registration": "registered",
          "panels_ready": "false",
          "call_state": "idle",
          "call_scope": "last",
          "call_direction": "incoming",
          "audio_established": "true",
          "video_offered": "true",
          "video_direction": "recvonly",
          "video_packets_received": "42",
          "video_packets_dropped": "42",
          "video_surface_attached": "true",
          "video_decoder_configured": "false",
          "video_first_frame_displayed": "false",
          "video_width": "0",
          "video_height": "0",
          "video_diagnosis": "packets_dropped"
        }
      }
    }
  ]
}
```

`video_diagnosis` cleanly distinguishes every failure stage (and stays readable via `call_scope: "last"` after the call ends):

| `video_diagnosis` | Meaning |
|---|---|
| `no_video_offer` | Audio call established, but remote side did not offer/negotiate incoming video |
| `no_packets_received` | Incoming video was negotiated, but zero video RTP packets arrived |
| `surface_not_attached` | Video packets arrived, but no display surface was attached |
| `packets_dropped` | Video packets arrived, but depacketizer/decoder rejected them and no frame displayed (e.g., H.264 packetization mismatch) |
| `display_failed` | Video packets arrived and surface attached, but MediaCodec failed to render a first frame |
| `displayed` | Incoming video negotiated, packets received, and first frame rendered (`video_width` × `video_height`) |

## Design decisions

### Settled in #4812

- **Discovery stays Home Assistant only:** Clients discover panels through Home Assistant's device/config registry and verify identity with `GET /manage/api/hello`. No separate mDNS/DNS-SD discovery layer is added.
- **Direct enrollment with Home Assistant OAuth (no extra confirmation):** Clients signed in with a Home Assistant administrator OAuth token can call the API directly or mint a scoped per-panel `gwc_...` token via `POST /manage/api/clients` with no on-panel tap confirmation. The `/manage/api/clients/enroll` + `/security` flow remains available only as an optional path for clients without a Home Assistant OAuth login.
- **Bounded snapshot polling over streaming:** Diagnostics and logs use stateless HTTP polling (`GET /manage/api/diagnostics` with top-level `generated_at` and per-shard `updated_at`, and `GET /manage/api/logs` with `since_ms`) rather than SSE or WebSocket streams. This avoids long-lived sockets on embedded panels and matches request/response tool calls used by CLI and agent clients.

### Follow-up and related docs

- **MCP Server shard ([`docs/mcp.md`](mcp.md), [#4813](https://github.com/GlassworksHQ/glassworks/issues/4813)):** The optional `shards/mcp` shard reuses Core's client permissions, revocation, and shard diagnostics over loopback with `X-Glassworks-Service: mcp` (enforced only on loopback addresses), without duplicating authorization or passing HA admin tokens into shards.
- **Optional local HTTPS/mTLS transport:** Manage currently serves plain HTTP on local port `8099` (consistent with local Home Assistant and browser LAN trust constraints). Optional local TLS or proof-of-possession can be evaluated alongside [#4813](https://github.com/GlassworksHQ/glassworks/issues/4813).
- **Per-panel write allowlist expansion:** Local-only settings (`perPanel` dashboard choice, relays, HA address) and write-only credentials remain protected on the panel/Manage UI by default; any future opt-in write capability for specific per-panel settings (such as dashboard selection) will be evaluated separately without weakening relay, Wi-Fi, or HA-address protections.
