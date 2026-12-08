// node --test tools/vitro-parity/test/branches.test.mjs
// The branch extractor (branches.mjs) on a made-up card: each kind of branch on a config field gives its arms.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { HA_READS, configReads, dumpReads, extractTarget, haReads, typeIndex } from '../branches.mjs';

const TYPES = `
import { MODES } from "./values";
export type Layout = "default" | "horizontal" | "vertical";
export interface DemoCardConfig extends LovelaceCardConfig {
  entity: string;
  icon?: string;
  name?: string;
  layout?: Layout;
  mode?: string;
  show_state?: boolean;
  entities?: string[];
  tap_action?: ActionConfig;
  unused?: string;
  density?: (typeof MODES)[number];
  detail?: number;
  shade?: string;
}`;

// a constant array in a file with no types: the type above reads it
const VALUES = `export const MODES = ["compact", "wide"] as const;`;

const CARD = `
export class DemoCard extends LitElement {
  @state() private _config?: DemoCardConfig;
  protected render() {
    if (!this._config.icon) return nothing;
    const layout = this._config.layout ?? "default";
    const primary = this.getValue("name");
    switch (this._config.mode) { case "compact": break; case "wide": break; }
    const showState = this._config.show_state !== false;
    const n = this._config.entities?.length;
    const d = this._config.density;
    const det = this._config.detail;
    const shade = this._config.shade;
    // a callback with a parameter of the same name: its comparison isn't about the card's field
    [1, 2].map((shade) => shade === "unrelated");
    switch (this._config.layout) { case LAYOUT_CONST: break; }
    return html\`\${primary ? html\`<b>\${primary}</b>\` : nothing}\`;
  }
}`;

const EDITOR = `const SCHEMA = [{ name: "mode", selector: { select: { options: [{ value: "compact" }, { value: "tall" }] } } },
  { name: "detail", selector: { boolean: {} } }];`;

function extract() {
  const root = mkdtempSync(join(tmpdir(), 'branches-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/types.ts'), TYPES);
  writeFileSync(join(root, 'src/values.ts'), VALUES);
  writeFileSync(join(root, 'src/demo-card.ts'), CARD);
  writeFileSync(join(root, 'src/demo-card-editor.ts'), EDITOR);
  const native = { cards: { 'custom:demo-card': { keys: { entity: 'any', icon: 'any' } } }, defs: {} };
  const t = { source: 'demo', files: ['src/demo-card.ts'], editors: ['src/demo-card-editor.ts'] };
  return extractTarget('card:custom:demo-card', t, root, typeIndex(root, ['src']), native);
}

const values = (f) => f.arms.map((a) => a.value);

test('a truthiness test gives set, unset and empty', () => {
  const r = extract();
  assert.equal(r.type, 'DemoCardConfig');
  assert.deepEqual(values(r.fields.icon).sort(), ['', '$set', '$unset']);
  assert.match(r.fields.icon.arms[0].from[0], /src\/demo-card\.ts:5 truthiness/);
});

test('a default gives unset and the default, and the enum type its values', () => {
  const v = values(extract().fields.layout);
  for (const want of ['$unset', 'default', 'horizontal', 'vertical']) assert.ok(v.includes(want), want);
});

test('a switch and the editor give each value', () => {
  const v = values(extract().fields.mode);
  for (const want of ['compact', 'wide', 'tall', '$unset']) assert.ok(v.includes(want), want);
});

test('a comparison with false gives false; a boolean is never "$set"', () => {
  const v = values(extract().fields.show_state);
  assert.ok(v.includes(false));
  assert.ok(!v.includes('$set'));
});

test('a string-keyed getter and its local are reads of the field', () => {
  const r = extract();
  assert.ok(r.fields.name.reads.length >= 2, JSON.stringify(r.fields.name.reads));
  assert.ok(values(r.fields.name).includes(''));
});

test('a length gives an empty list', () => {
  assert.ok(extract().fields.entities.arms.some((a) => Array.isArray(a.value) && a.value.length === 0));
});

test('a field the render never reads has no arms and no claimed flag is emitted', () => {
  const r = extract();
  assert.deepEqual(r.fields.unused.arms, []);
  assert.equal('claimed' in r.fields.icon, false);
  assert.equal('claimed' in r.fields.layout, false);
  assert.equal(r.fields.entity.required, true);
});

test('changing native-options does not change extracted output or branches.json', () => {
  const root = mkdtempSync(join(tmpdir(), 'branches-native-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/types.ts'), TYPES);
  writeFileSync(join(root, 'src/values.ts'), VALUES);
  writeFileSync(join(root, 'src/demo-card.ts'), CARD);
  writeFileSync(join(root, 'src/demo-card-editor.ts'), EDITOR);
  const idx = typeIndex(root, ['src']);
  const t = { source: 'demo', files: ['src/demo-card.ts'], editors: ['src/demo-card-editor.ts'] };
  const nativeA = { cards: { 'custom:demo-card': { keys: { entity: 'any', icon: 'any' } } }, defs: {} };
  const nativeB = { cards: { 'custom:demo-card': { keys: { entity: 'any', icon: 'any', layout: 'any', mode: 'any', show_state: 'any' } } }, defs: {} };
  const a = extractTarget('card:custom:demo-card', t, root, idx, nativeA);
  const b = extractTarget('card:custom:demo-card', t, root, idx, nativeB);
  const c = extractTarget('card:custom:demo-card', t, root, idx);
  assert.deepEqual(a, b);
  assert.deepEqual(a, c);
  for (const field of Object.values(a.fields)) assert.equal('claimed' in field, false);

  const here = dirname(fileURLToPath(import.meta.url));
  const branches = JSON.parse(readFileSync(join(here, '../../../engines/engine-vitro/src/test/parity/branches.json'), 'utf8'));
  assert.equal('native-options.json' in branches.inputs, false);
  for (const [id, target] of Object.entries(branches.targets)) {
    assert.notEqual(target.fieldsFrom, 'native-options.json', id);
    assert.equal('gap' in target, false, id);
    for (const [name, field] of Object.entries(target.fields || {})) {
      assert.equal('claimed' in field, false, `${id}.${name}`);
    }
  }
});

test('a constant array in a file with no types gives the values of a type that reads it', () => {
  const v = values(extract().fields.density);
  for (const want of ['compact', 'wide']) assert.ok(v.includes(want), want);
});

test('a parameter that shadows a local holding a field is not a read of the field', () => {
  assert.ok(!values(extract().fields.shade).includes('unrelated'));
});

test('an editor toggle on a field that is not a boolean gives no true or false', () => {
  const v = values(extract().fields.detail);
  assert.ok(!v.includes(true) && !v.includes(false), JSON.stringify(v));
});

// ---- what HA reads beyond the config type (configReads), for ha-reads.json

const HELPER = `
export const handleIt = (config, action) => { if (config.camera_image) return config.entity; };
export function migrate(config) { const { legacy_key, ...rest } = config; return { ...rest, other: legacy_key }; }
export const cloneConfig = (config) => ({ ...config });`;

const READER = `
import { handleIt, migrate } from "./helper";
import { someLib } from "some-package";
export class ReaderCard extends LitElement {
  setConfig(config) { this._config = { tap_action: { action: "none" }, ...migrate(config) }; }
  render() {
    const c = this._config;
    handleIt(this._config, "tap");
    this._renderThing(this._config);
    return html\`\${[1].map((config) => html\`<hui-other .config=\${config}></hui-other>\`)}<div .config=\${this._config}></div>\`;
  }
  _renderThing = memoizeOne((config) => config.untyped_key);
  _later() { return this._config.typed_key + this._config["quoted_key"]; }
}`;

const RETURNED_COPY = `
import { cloneConfig, handleIt, migrate } from "./helper";
export class MigratedCard extends LitElement {
  render() {
    const c = migrate(this._config);
    handleIt(c, "tap");
    const { destructured_key } = migrate(this._config);
    const cloned = cloneConfig(this._config);
    return c.legacy_option + destructured_key + cloned.cloned_option + migrate(this._config).direct_option;
  }
}`;

const RETURNED_COPY_LEAKS = `
import { migrate } from "./helper";
import { someLib } from "some-package";
export class ReturnedLeakCard extends LitElement {
  _stash() { this._saved = migrate(this._config); }
  _wrap() { return [migrate(this._config)]; }
  _expose() { return migrate(this._config); }
  _external() { someLib(migrate(this._config)); }
  _aliasLeak() { const c = migrate(this._config); this._other = c; }
}`;

const ESCAPES = `
import { someLib } from "some-package";
export class LeakCard extends LitElement {
  render() { someLib(this._config); return html\`<hui-elsewhere .config=\${this._config}></hui-elsewhere>\`; }
}`;

function reader(name, text) {
  const root = mkdtempSync(join(tmpdir(), 'reads-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/helper.ts'), HELPER);
  writeFileSync(join(root, `src/${name}.ts`), text);
  return configReads(root, [`src/${name}.ts`]);
}

test('configReads follows the config into helpers, copies and memoized methods', () => {
  const r = reader('reader', READER);
  for (const k of ['camera_image', 'entity', 'legacy_key', 'untyped_key', 'typed_key', 'quoted_key']) assert.ok(r.reads.has(k), k);
  assert.match(r.reads.get('camera_image')[0], /^src\/helper\.ts:2$/);
  // an item callback's own `config` (a list item bound to another element) and a plain element's `.config` aren't escapes
  assert.deepEqual(r.escapes, []);
});

test("configReads reports where the whole config goes that it can't follow", () => {
  const r = reader('leak', ESCAPES);
  assert.equal(r.escapes.length, 2, r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes('someLib(config)')));
  assert.ok(r.escapes.some((e) => e.includes('<hui-elsewhere>')));
});

test("configReads follows a copy returned by a helper into the caller's variable", () => {
  const r = reader('migrated', RETURNED_COPY);
  for (const k of ['legacy_option', 'destructured_key', 'cloned_option', 'direct_option', 'camera_image', 'entity', 'legacy_key']) {
    assert.ok(r.reads.has(k), `expected read of ${k}; got [${[...r.reads.keys()].join(', ')}] and escapes [${r.escapes.join(' ; ')}]`);
  }
  assert.deepEqual(r.escapes, []);
});

test('configReads records an escape when a returned copy cannot be followed', () => {
  const r = reader('returned-leak', RETURNED_COPY_LEAKS);
  assert.equal(r.escapes.length, 5, r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes('someLib(config)')), r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes(':5 ')), r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes(':6 ')), r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes(':7 ')), r.escapes.join(' ; '));
  assert.ok(r.escapes.some((e) => e.includes(':9 ')), r.escapes.join(' ; '));
});

test("haReads lists only the frontend's own cards with fully known reads, each with the base fields and `style`", () => {
  const branches = {
    sources: { frontend: { ref: '1' } },
    view: { keys: ['title', 'type'] },
    targets: {
      'card:markdown': { source: 'frontend', type: 'MarkdownCardConfig', fields: { content: {} }, untyped: { extra: [] } },
      'card:picture-elements': { source: 'frontend', type: 'X', fields: { image: {} }, escapes: ['a.ts:1 config[…]'] },
      'card:custom:mushroom-entity-card': { source: 'mushroom', type: 'Y', fields: { entity: {} } },
      'row:text': { source: 'frontend', type: 'Z', fields: { name: {} } },
    },
  };
  const r = haReads(branches);
  assert.deepEqual(Object.keys(r.cards), ['markdown']);
  for (const k of ['content', 'extra', 'type', 'visibility', 'grid_options', 'style']) assert.ok(r.cards.markdown.includes(k), k);
  assert.deepEqual(r.view, ['title', 'type']);
});

test('the committed ha-reads.json is what the committed branches.json gives', () => {
  const here = dirname(fileURLToPath(import.meta.url));
  const branches = JSON.parse(readFileSync(join(here, '../../../engines/engine-vitro/src/test/parity/branches.json'), 'utf8'));
  assert.equal(readFileSync(HA_READS, 'utf8'), dumpReads(haReads(branches)), 'run node tools/vitro-parity/branches.mjs');
});
