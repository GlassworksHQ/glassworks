import { STAGE_TEXT } from "@glassworks/frame-card";
import { agentGuides } from "./agentGuides";
import { clarityFor, vitroFor } from "./clarity";
import { SOURCES } from "./docs/sources";
import { KILN, frames, installLink } from "./frames";
import libraries from "./libraries.json";
import { shardLine, shards } from "./shards";
import { links, panes, SITE } from "./site";
import { NATIVE_CORE_CARDS, NATIVE_HACS_CARDS } from "./vitroPage";

/*
 * /llms.txt: a compact, factual Markdown index of Glassworks generated at build time from the
 * repository's live catalogs (frame.json, pane.json, clarity.json, libraries.json, docs/sources.ts)
 * so AI coding/research agents always read accurate, up-to-date ground truth without scraping
 * interactive UI components.
 */
export function buildLlmsTxt(): string {
  const frameLines = frames.map((f) => {
    const clarity = clarityFor(f.id);
    const vitro = vitroFor(f);
    const grade =
      (clarity.state === "graded" ? `Clarity ${clarity.grade.grade}` : "Clarity unmeasured") +
      (vitro ? `, ${vitro.state === "graded" ? `Vitro ${vitro.grade.grade}` : "Vitro not graded yet"}` : "");
    const install = installLink(f);
    const via = install ? (install.kiln ? `Kiln: ${install.href}` : `Install: ${install.href}`) : "No installer yet";
    return `- [${f.name}](${SITE}/frames/${f.id}) (${STAGE_TEXT[f.status]}, ${grade}): ${f.summary} ${via}`;
  });

  const paneLines = panes.map((p) => {
    const scope = p.frame ? `, ${p.frame} only` : "";
    return `- [${p.name}](${SITE}/panes/${p.id}) (${STAGE_TEXT[p.status]}${scope}): ${p.does} Needs ${p.needs}.`;
  });

  const shardLines = shards.map((s) => `- [${s.name}](${SITE}/shards/${s.id}) (${s.version}, Android ${s.android}+): ${shardLine("en", s.id)}`);

  // A library listed before its README lands (its banner comes first) has no docs page yet: no link until it does.
  const docUrls = new Set(SOURCES.map((s) => s.url));
  const libLines = libraries.map((lib) => {
    const doc = `/docs/libraries/${lib.name}`;
    const name = docUrls.has(doc) ? `[${lib.name}](${SITE}${doc})` : lib.name;
    return `- ${name} (MIT): ${lib.description}`;
  });

  const researchCount = SOURCES.filter((s) => s.section === "notes" && s.url !== "/docs/notes").length;

  return `# Glassworks

> Open-source, device-neutral Home Assistant wall-panel core (MPL-2.0 core, MIT standalone libraries) and WebUSB browser installer (Kiln). Home Assistant is the brain, ESPHome is the wire, your existing dashboard is the UI, and nothing gets installed in Home Assistant—no HACS integration, no cloud, no account.

- Website: ${SITE}
- Browser installer (Kiln): ${KILN}
- Google Play closed beta (Android 8+): https://groups.google.com/g/glassworks-testers (opt-in: https://play.google.com/apps/testing/dev.glassworks.play, store: https://play.google.com/store/apps/details?id=dev.glassworks.play)
- GitHub repository: ${links.s1}
- Discord: ${links.discord}

## For AI agents

Guides to read when you need them. Each is one Markdown file that works by itself, with nothing to install and no clone of the repository.

${agentGuides.map((g) => `- [${g.title}](${SITE}${g.url}): ${g.about}`).join("\n")}

In short, for a panel: \`GET http://<panel>:8099/manage/api/hello\` needs no token and answers \`"glassworks": true\`. For the rest, \`POST http://<panel>:8099/manage/api/clients/enroll\` asks the owner for a token. They approve your code at \`http://<panel>:8099/security\`, and you collect the token from \`POST http://<panel>:8099/manage/api/clients/enroll/poll\`. Newer app versions explain this in an \`enroll\` object, in \`hello\` and in a \`401\`. Older ones don't, and the steps are the same.

To check a dashboard for Vitro without a panel, you can use our server. **This sends the dashboard to us.** We check it and forget it, and don't store or log it. Ask its owner first, and take out passwords, tokens and private addresses. To keep it on your own computer, use the script in the Vitro guide.

\`curl -sS --data-binary @dashboard.yaml ${SITE}/api/vitro/check\`

- [Manage API](${SITE}/docs/manage-api): Every endpoint, scope and error code.
- [MCP Server](${SITE}/docs/mcp): If the owner turned on the panel's MCP Server shard, connect an MCP client to \`http://<panel>:8100/mcp\`. It has its own sign-in, and a Manage API token doesn't work there.

## Why Glassworks (Architecture & Engineering)

- [Why Glassworks (technical overview & comparison)](${SITE}/docs/why-glassworks): Side-by-side comparison vs. Companion App, Fully Kiosk, Kiosk Satellite (CC BY-NC-ND 4.0), and ESPHome LVGL, plus full architectural details.
- [Glassworks Principles](${SITE}/docs/principles): Design rules and explicit non-goals.
- [Developers & 6-layer architecture](${SITE}/developers): Core, Frame, Pane API, Engine, Kiln, and MIT libraries.
- [Panel secrets & security](${SITE}/docs/secrets): Fail-closed AES-256-GCM Keystore sealing, SHA-256-hashed Manage sessions, PKCE S256, ESPHome Noise encryption, and zero-su Ed25519 root verification (\`s1kiosk_verify.c\`).
- [Clarity performance benchmark](${SITE}/docs/clarity) & [full spec](${SITE}/docs/perf): Open A+ to E wall-panel benchmark running Home Assistant's real frontend on fixed reference dashboards over a local mock HA server.
- [Open hardware research (${researchCount} notes)](${SITE}/research): Full bring-up logs, boot chains, DRAM timings, Mirror stock-firmware probe & \`dpmd\` kernel-module extraction, and dead ends.

## Key Technical Differentiators

- **Clean-room WebUSB hardware unlock (Kiln):** Browser-based Allwinner FEL, fastboot, OPFS-backed ext4/sparse editing, Rust/WASM Android boot patching, and in-browser DEX 035 patching—with stock partition backups, write verification, and a guided path back to stock (including Aqara S1 Plus unlocked from scratch and lululemon Studio Mirror stock-in-place with a byte-exact restore point).
- **Zero HA plugins & native updates:** Each panel joins Home Assistant as one native ESPHome device and updates itself under Home Assistant's *Settings → Updates*.
- **Feature parity without bloat (as of 1.2.0):** Native Lovelace rendering (**Vitro**, beta), on-device **microWakeWord** (plus custom model URLs), **Sendspin**, **AirPlay**, **Video/FCast**, **Manage** multi-panel settings copy, **Bluetooth proxy**, **camera motion presence**, **8 draft UI languages**, and opt-in **Shards (beta)** for **Photos** (Immich + HA media) and **Intercom** (encrypted panel-to-panel voice + SIP door stations with inbound H.264 video). Intentionally excluded: companion servers, user profiles/face recognition, and in-app dashboard editors.
- **True OSI open source:** MPL-2.0 file-level core + ${libraries.length} standalone MIT libraries published on Maven Central and npm.
- **Repeatable benchmarks:** The site publishes raw Clarity summaries and calculates grades at build time using the same thresholds for every frame.

## Vitro (Beta)

- [Vitro](${SITE}/vitro): Optional native Android renderer for the Home Assistant dashboard you already have, off by default under *Settings → Home Assistant & dashboard → Vitro (Beta)*. No browser process, nothing installed in Home Assistant, no dashboard rebuilding. Tier 1 draws ${NATIVE_CORE_CARDS.length} built-in Home Assistant cards and the Home overview natively, Tier 2 draws ${NATIVE_HACS_CARDS.length} popular HACS cards natively, and Tier 3 runs any other custom card in an isolated GeckoView island on 127.0.0.1.
- [Try Vitro](${SITE}/docs/vitro): Install, turn it on, and turn it back off.
- [Vitro compatibility checker](${SITE}/vitro#vitro-check): Paste Lovelace YAML or JSON, checked 100% in the browser; the rules are machine-readable at ${SITE}/vitro-compat.json.

## Supported Frames

${frameLines.join("\n")}

## Panes (Modular Hardware Features)

${paneLines.join("\n")}

## Shards (optional add-ons, beta)

A shard is a signed add-on an owner installs on the panel, never in Home Assistant. Overview: ${SITE}/shards. The SDK is a developer preview: ${SITE}/docs/shards. Its whole API on one page: ${SITE}/docs/shards/sdk. Authors run their shard on a simulated panel (${SITE}/docs/shards/studio) and list it with a pull request (${SITE}/docs/shards/marketplace). Every listed shard: ${SITE}/shards/index.json.

${shardLines.join("\n")}

## Standalone MIT Libraries

${libLines.join("\n")}

## Core Documentation

- [Getting Started](${SITE}/docs/getting-started)
- [The Manage page](${SITE}/docs/manage)
- [Voice and Timers](${SITE}/docs/voice-and-timers)
- [Music Assistant (Sendspin)](${SITE}/docs/sendspin)
- [AirPlay](${SITE}/docs/airplay)
- [Video & casting](${SITE}/docs/video)
- [Notifications](${SITE}/docs/notifications)
- [Blueprints](${SITE}/docs/blueprints)
- [ESPHome & Automations](${SITE}/docs/esphome)
- [Updates](${SITE}/docs/updates)
- [Writing a frame](${SITE}/docs/frames)
- [Pane API](${SITE}/docs/core/pane-api)
- [The frame agent](${SITE}/docs/frame-agent)
- [Kiln documentation](${SITE}/docs/kiln)

## Roadmap

- **1.1 (shipped) - Vitro (beta)** (https://github.com/GlassworksHQ/glassworks/issues/790): Native Kotlin/Android renderer for your existing Home Assistant Lovelace dashboard with zero browser process for native core/HACS cards, automatic loopback GeckoView micro-islands for unsupported custom cards, and a pixel-parity CI harness (4,400+ corpus cases). See ${SITE}/vitro.
- **1.2 (shipped) - Shards (beta)** (https://github.com/GlassworksHQ/glassworks/issues/940): Signed, opt-in add-ons starting with Photos (Immich + HA media) and Intercom (panel-to-panel + SIP door stations), custom microWakeWord models, 8 draft UI languages, and Vitro setup selection. SDK is a developer preview; third-party native Vitro cards remain deferred.
- **Next - Shard marketplace** (https://github.com/GlassworksHQ/glassworks/issues/941): Open, auditable Manage-page catalog with SHA-256 verification and crash-sentinel rollback.
`;
}
