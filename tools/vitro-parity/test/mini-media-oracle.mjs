#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Runs mini-media-player's own shortcuts, speaker list and text field (src/components/shortcuts.js, groupList.ts,
// groupItem.ts, tts.js, over src/model.ts and src/config/config.ts, MIT, at the release cards.json pins) on Vitro's
// fixture, and writes the service calls each tap makes next to it, as the answer Vitro must give (`MmpCommandsOracleTest`).
//
// A fixture case is a card's `config`, the `states` Home Assistant has, and what's tapped (`do`): a shortcut's number in
// `buttons` or `list`, a listed speaker's switch, one of the list's buttons, Send with a text, the volume or mute. A control the card
// draws disabled takes no tap here (its `pointer-events: none`). `rows` and `buttons` are the list as it's drawn.
//
// What it touches: reads the card's source from ~/.cache/glassworks-perf/src (branches.mjs fetch), reads and writes
// engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/mini-media/commands.json. No network, no Home Assistant.
//
//   node tools/vitro-parity/test/mini-media-oracle.mjs          # write each case's `expected`
//   node tools/vitro-parity/test/mini-media-oracle.mjs --check  # exit 1 when one differs from what the card does
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { register } from "node:module";
import { pathToFileURL } from "node:url";

const PIN = JSON.parse(fs.readFileSync(new URL("../cards.json", import.meta.url), "utf8")).cards.find((c) => c.name === "mini-media-player").version;
const CACHE = path.join(process.env.GW_PERF_CACHE || path.join(os.homedir(), ".cache", "glassworks-perf"), "src");
const SRC = path.join(CACHE, `kalkih__mini-media-player-${PIN}`, "src");

// Templates stay what they're made of: the card's own handlers are found in them, and nothing is drawn.
const LIT = `
export const html = (strings, ...values) => ({ strings, values });
export const css = () => null;
export const styleMap = () => null;
export const classMap = () => null;
export class LitElement { dispatchEvent(e) { this.sent = e; } }
export const customElement = (name) => (Card) => { customElements.define(name, Card); };
export const property = () => () => undefined;
export const state = property;`;
register(`data:text/javascript,${encodeURIComponent(`
import fs from "node:fs";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
const ts = createRequire(${JSON.stringify(new URL("../node_modules/", import.meta.url).href)})("typescript");
const LIT = "data:text/javascript," + encodeURIComponent(${JSON.stringify(LIT)});
const SRC = ${JSON.stringify(pathToFileURL(SRC + "/").href)};
export async function resolve(spec, ctx, next) {
  // An mmp-src: import is a file of the pinned source, never one outside it.
  if (spec.startsWith("mmp-src:")) {
    const file = new URL(spec.slice(8), SRC).href;
    if (!file.startsWith(SRC)) throw new Error(spec + " is outside mini-media-player's source");
    return { url: file, shortCircuit: true };
  }
  if (spec === "lit" || spec.startsWith("lit/")) return { url: LIT, shortCircuit: true };
  // Its colors come from a picture, which no command needs.
  if (spec.endsWith("/colorGenerator")) return { url: "data:text/javascript,export default () => { throw new Error('no picture here'); }", shortCircuit: true };
  if (spec.startsWith(".") && ctx.parentURL?.startsWith("file:")) {
    for (const ext of ["", ".ts", ".js"]) {
      const u = new URL(new URL(spec, ctx.parentURL).href + ext);
      if (fs.existsSync(fileURLToPath(u)) && fs.statSync(fileURLToPath(u)).isFile()) return { url: u.href, shortCircuit: true };
    }
  }
  return next(spec, ctx);
}
export async function load(url, ctx, next) {
  if (!url.startsWith("file:") || !/\\/src\\/.*\\.(ts|js)$/.test(url)) return next(url, ctx);
  const out = ts.transpileModule(fs.readFileSync(fileURLToPath(url), "utf8"), {
    fileName: fileURLToPath(url),
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, experimentalDecorators: true, useDefineForClassFields: false },
  });
  return { format: "module", source: out.outputText, shortCircuit: true };
}`)}`);

const elements = {};
globalThis.customElements = { get: (name) => elements[name], define: (name, Card) => { elements[name] = Card; } };
globalThis.CustomEvent = class { constructor(type, init) { this.type = type; this.detail = init?.detail; } stopPropagation() {} preventDefault() {} };

const { generateConfig } = await import("mmp-src:config/config.ts").catch((e) => {
  if (e.code !== "ERR_MODULE_NOT_FOUND" && e.code !== "ENOENT") throw e;
  console.error(`mini-media-player ${PIN} isn't fetched: node tools/vitro-parity/branches.mjs fetch`);
  process.exit(2);
});
const { default: MediaPlayerObject } = await import("mmp-src:model.ts");
await import("mmp-src:components/shortcuts.js");
await import("mmp-src:components/tts.js");
await import("mmp-src:components/groupList.ts");

/** Every element of [template] that has attributes of its own: its tag, what's bound on it, and the templates after it. */
function elementsOf(template, out = []) {
  if (Array.isArray(template)) for (const t of template) elementsOf(t, out);
  if (!template?.strings) return out;
  let tag;
  template.values.forEach((value, i) => {
    const before = template.strings[i];
    const opened = [...before.matchAll(/<([a-z][a-z-]*)[^<>]*(?=$|>)/g)].pop();
    const bound = /([.@?]?[a-z]+)=["']?$/i.exec(before);
    if (opened && (bound || before.endsWith(">"))) { tag = { name: opened[1], bound: {}, text: [] }; out.push(tag); }
    if (bound) tag.bound[bound[1]] = value;
    else { if (tag && typeof value === "string") tag.text.push(value.trim()); elementsOf(value, out); }
  });
  return out;
}

const event = () => new CustomEvent("click");
const fx = JSON.parse(fs.readFileSync(new URL("../../../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/mini-media/commands.json", import.meta.url), "utf8"));

function run(c) {
  const calls = [];
  const hass = { language: "en", resources: { en: {} }, states: {}, callService: (domain, service, data) => { calls.push([domain, service, JSON.parse(JSON.stringify(data))]); } };
  for (const [id, s] of Object.entries(c.states)) hass.states[id] = { entity_id: id, ...s };
  const config = generateConfig({ type: "custom:mini-media-player", ...c.config });
  const player = new MediaPlayerObject(hass, config, hass.states[config.entity]);
  const other = hass.states[config.speaker_group.group_mgmt_entity];
  const make = (name, props) => Object.assign(new elements[name](), props);

  const list = make("mmp-group-list", { hass, visible: true, entities: config.speaker_group.entities, player: other ? new MediaPlayerObject(hass, config, other) : player });
  const drawn = elementsOf(list.render());
  const rows = drawn.filter((e) => e.name === "mmp-group-item").map((e) => e.bound);
  // A button's word is the first text after it opens.
  const buttons = [];
  for (const e of drawn) {
    if (e.name === "mmp-button") buttons.push({ word: "", disabled: Boolean(e.bound["?disabled"]), click: e.bound["@click"] });
    const word = e.text.find((t) => t);
    if (word && buttons.length && !buttons[buttons.length - 1].word) buttons[buttons.length - 1].word = word;
  }
  for (const what of c.do) {
    if ("shortcut" in what) make("mmp-shortcuts", { player, shortcuts: config.shortcuts }).handleShortcut(event(), config.shortcuts[what.of][what.shortcut]);
    if ("switch" in what) {
      const bound = rows.find((r) => r[".item"].entity_id === what.switch);
      const item = make("mmp-group-item", { hass, item: bound[".item"], checked: bound[".checked"], disabled: bound[".disabled"], master: bound[".master"] });
      item.handleClick(event());
      if (item.sent) bound["@change"].call(list, item.sent);
    }
    if ("button" in what) {
      const b = buttons.find((it) => it.word === what.button);
      if (b && !b.disabled) b.click(event());
    }
    if ("volume" in what) player.setVolume(event(), what.volume);
    if ("mute" in what) player.toggleMute(event());
    if ("say" in what) {
      const input = { value: what.say };
      const field = make("mmp-tts", { hass, config: config.tts, player });
      field.shadowRoot = { getElementById: () => input };
      field.handleTts(event());
      if (input.value !== "") throw new Error("the text stays");
    }
  }
  return {
    calls,
    ...(config.speaker_group.entities.length && {
      rows: rows.map((r) => ({ id: r[".item"].entity_id, on: Boolean(r[".checked"]), disabled: Boolean(r[".disabled"]), master: Boolean(r[".master"]) })),
      buttons: buttons.map(({ word, disabled }) => ({ word, disabled })),
    }),
  };
}

let differ = 0;
for (const c of fx.cases) {
  const expected = run(c);
  if (JSON.stringify(expected) !== JSON.stringify(c.expected)) { differ++; if (process.argv.includes("--check")) console.error(`${c.name}: the card does something else`); }
  c.expected = expected;
}
if (process.argv.includes("--check")) process.exit(differ ? 1 : 0);
fx.card = PIN;
fs.writeFileSync(new URL("../../../engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/mini-media/commands.json", import.meta.url), `${JSON.stringify(fx, null, 1)}\n`);
console.log(`${fx.cases.length} cases, ${differ} changed: commands.json`);
