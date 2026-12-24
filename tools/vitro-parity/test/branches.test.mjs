// node --test tools/vitro-parity/test/branches.test.mjs
// The branch extractor (branches.mjs) on a made-up card: each kind of branch on a config field gives its arms.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BASE_FIELDS, HA_READS, SITE_COMPAT, UNSWEPT, UNTYPED_FIELDS, configReads, dumpReads, extractTarget, haReads, targets, typeIndex, withSiteHaReads } from '../branches.mjs';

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
  { name: "detail", selector: { boolean: {} } },
  { name: "entities", selector: { object: { multiple: true, fields: {
    look: { selector: { select: { options: [{ value: "bold" }, { value: "faint" }] } } },
    pinned: { selector: { boolean: {} } } } } } }];`;

function extract() {
  const root = mkdtempSync(join(tmpdir(), 'branches-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/types.ts'), TYPES);
  writeFileSync(join(root, 'src/values.ts'), VALUES);
  writeFileSync(join(root, 'src/demo-card.ts'), CARD);
  writeFileSync(join(root, 'src/demo-card-editor.ts'), EDITOR);
  const t = { source: 'demo', files: ['src/demo-card.ts'], editors: ['src/demo-card-editor.ts'] };
  return extractTarget('card:custom:demo-card', t, root, typeIndex(root, ['src']));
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

test("an object selector's own fields' options are theirs, not the list's", () => {
  // `buttons: [{appearance: "filled"}]` in HA's empty-state editor: "filled" is a button's, never `buttons: "filled"`.
  const v = values(extract().fields.entities);
  for (const not of ['bold', 'faint', true, false]) assert.ok(!v.includes(not), JSON.stringify(v));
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
    return html\`\${[1].map((config) => html\`<hui-other .config=\${config}></hui-other>\`)}\`;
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
  // an item callback's own `config` (a list item bound to another element) isn't an escape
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

test('configReads exempts WeakMap keys and Map lookups, but escapes on Map.set keys, values, or unresolved receivers', () => {
  const ok = reader('map-keys-ok', `
    const mapCache = new Map();
    export class KeyOnlyCard extends LitElement {
      private _keys = new WeakMap();
      render() {
        mapCache.get(this._config);
        mapCache.has(this._config);
        mapCache.delete(this._config);
        this._keys.set(this._config, "b");
        this._keys.has(this._config);
        this._keys.delete(this._config);
        return this._keys.get(this._config);
      }
    }`);
  assert.deepEqual(ok.escapes, []);

  const mapSetKey = reader('map-key-set-leak', `
    const mapCache = new Map();
    export class MapKeySetLeakCard extends LitElement {
      render() {
        mapCache.set(this._config, "a");
        for (const k of mapCache.keys()) return k.extra_option;
      }
    }`);
  assert.ok(mapSetKey.escapes.some((e) => e.includes('mapCache.set(config)')), `expected escape for Map.set key; got [${mapSetKey.escapes.join(' ; ')}]`);

  const val = reader('map-value-leak', `
    const cache = new Map();
    export class MapValueLeakCard extends LitElement {
      render() {
        cache.set("card", this._config);
        return cache.get("card").extra_option;
      }
    }`);
  assert.ok(val.escapes.some((e) => e.includes('cache.set(config)')), `expected escape for map value; got [${val.escapes.join(' ; ')}]`);

  const unknown = reader('map-unknown-receiver', `
    import { externalStore } from "some-package";
    export class UnknownReceiverCard extends LitElement {
      render() {
        return externalStore.get(this._config);
      }
    }`);
  assert.ok(unknown.escapes.some((e) => e.includes('externalStore.get(config)')), `expected escape for unresolved receiver; got [${unknown.escapes.join(' ; ')}]`);
});

test('configReads records an escape when an array holds the config parameter or config expression', () => {
  const r = reader('array-param', `
    function readViaArray(cfg) {
      const pair = [cfg];
      return pair[0].extra_option;
    }
    export class ArrayParamCard extends LitElement {
      render() { return readViaArray(this._config); }
    }`);
  assert.ok(r.escapes.some((e) => e.includes('[config]')), `expected [config] escape for parameter; got [${r.escapes.join(' ; ')}]`);

  const direct = reader('array-direct', `
    export class ArrayDirectCard extends LitElement {
      render() {
        const pair = [this._config];
        return pair[0].extra_option;
      }
    }`);
  assert.ok(direct.escapes.some((e) => e.includes('[config]')), `expected [config] escape for this._config; got [${direct.escapes.join(' ; ')}]`);
});

test('configReads records an escape when an untracked object wraps the config without recording wrapper keys', () => {
  const argWrap = reader('obj-arg-wrap', `
    import { someLib } from "some-package";
    export class ObjArgCard extends LitElement {
      render() {
        someLib({ options: this._config });
      }
    }`);
  assert.ok(argWrap.escapes.length > 0, `expected escape for wrapped object argument; got []`);
  assert.ok(!argWrap.reads.has('options'), `wrapper key "options" must not be recorded as a config read`);

  const shorthand = reader('obj-shorthand-wrap', `
    import { someLib } from "some-package";
    function forward(cfg) {
      someLib({ cfg });
    }
    export class ShorthandWrapCard extends LitElement {
      render() { forward(this._config); }
    }`);
  assert.ok(shorthand.escapes.length > 0, `expected escape for shorthand wrapped object; got []`);
  assert.ok(!shorthand.reads.has('cfg'), `wrapper key "cfg" must not be recorded as a config read`);

  const localWrap = reader('obj-local-wrap', `
    export class LocalWrapCard extends LitElement {
      render() {
        const box = { options: this._config };
        return box.options.legacy_option;
      }
    }`);
  assert.ok(localWrap.escapes.length > 0, `expected escape for local wrapped object; got []`);
  assert.ok(!localWrap.reads.has('options'), `wrapper key "options" must not be recorded as a config read`);

  // A local variable named `config` bound to a child/item (not the card's own config) must not trigger a false escape or read.
  const localShadow = reader('obj-local-shadow', `
    export class LocalShadowCard extends LitElement {
      render(ev) {
        const config = this._config.cards[0];
        const { config: other } = ev.currentTarget;
        return { item: config, other };
      }
      _onAction(ev) {
        const { config } = ev.currentTarget;
        return { config };
      }
    }`);
  assert.deepEqual(localShadow.escapes, []);
  assert.ok(localShadow.reads.has('cards'));
});

test('configReads records constructor calls (new Helper(config)) as escapes without false positives', () => {
  const direct = reader('new-direct', `
    import { Helper } from "some-package";
    export class DirectNewCard extends LitElement {
      render() { return new Helper(this._config); }
    }`);
  assert.equal(direct.escapes.length, 1, `expected one escape; got ${JSON.stringify(direct.escapes)}`);
  assert.match(direct.escapes[0], /new Helper\(config\)/);

  const spreadArg = reader('new-spread', `
    import { Helper } from "some-package";
    export class SpreadNewCard extends LitElement {
      render() { return new Helper("x", { ...this._config, extra: 1 }); }
    }`);
  assert.equal(spreadArg.escapes.length, 1, `expected single clean escape; got ${JSON.stringify(spreadArg.escapes)}`);
  assert.match(spreadArg.escapes[0], /new Helper\(config\)/);

  const returnedCopy = reader('new-returned-copy', `
    import { Helper } from "some-package";
    function copy(cfg) { return { ...cfg }; }
    export class ReturnedCopyNewCard extends LitElement {
      render() { return new Helper(copy(this._config)); }
    }`);
  assert.equal(returnedCopy.escapes.length, 1, `expected single clean escape; got ${JSON.stringify(returnedCopy.escapes)}`);
  assert.match(returnedCopy.escapes[0], /new Helper\(config\)/);

  const safe = reader('new-safe', `
    import { Helper } from "some-package";
    export class SafeNewCard extends LitElement {
      render() {
        const a = new Helper;
        const b = new Helper(this._config.entity);
        return [a, b];
      }
    }`);
  assert.deepEqual(safe.escapes, []);
  assert.ok(safe.reads.has('entity'));
});

test('configReads decodes quoted and computed destructured keys and escapes on unresolvable computed keys', () => {
  const decoded = reader('destructured-decoded', `
    const CONST_KEY = "const-option";
    function readParam({ "param-option": p, [CONST_KEY]: k }) { return p || k; }
    export class DestructuredCard extends LitElement {
      render() {
        const { "extra-option": a, 'single-quoted': b, [CONST_KEY]: c } = this._config;
        return a || b || c || readParam(this._config);
      }
    }`);
  assert.deepEqual(decoded.escapes, []);
  for (const k of ['extra-option', 'single-quoted', 'const-option', 'param-option']) {
    assert.ok(decoded.reads.has(k), `expected decoded key ${k}; got [${[...decoded.reads.keys()].join(', ')}]`);
  }
  for (const bad of ['"extra-option"', "'single-quoted'", '"param-option"', '[CONST_KEY]']) {
    assert.ok(!decoded.reads.has(bad), `unexpected raw key ${bad}`);
  }

  const dynLocal = reader('destructured-dyn-local', `
    export class DynLocalCard extends LitElement {
      render(dynamicKey) {
        const { [dynamicKey]: v } = this._config;
        return v;
      }
    }`);
  assert.ok(dynLocal.escapes.length > 0, `expected escape for unresolvable local computed key; got []`);
  assert.ok(!dynLocal.reads.has('[dynamicKey]'), `unresolvable computed key must not be recorded as a read`);

  const dynParam = reader('destructured-dyn-param', `
    let dynamicKey = "x";
    function readDyn({ [dynamicKey]: v }) { return v; }
    export class DynParamCard extends LitElement {
      render() { return readDyn(this._config); }
    }`);
  assert.ok(dynParam.escapes.length > 0, `expected escape for unresolvable parameter computed key; got []`);
  assert.ok(!dynParam.reads.has('[dynamicKey]'), `unresolvable computed key must not be recorded as a read`);
});

test('configReads tracks block-scoped declarations separately so nested shadowing does not suppress outer parameter reads or escapes', () => {
  const r = reader('block-shadow-param', `
    import { someLib } from "some-package";
    function readParam(cfg, flag) {
      if (flag) {
        const cfg = { inner_only: 1 };
        void cfg.inner_only;
      }
      for (const cfg of [{ loop_only: 2 }]) {
        void cfg.loop_only;
      }
      return cfg.outer_option;
    }
    function leakAfterBlock(cfg, flag) {
      if (flag) {
        const cfg = { inner_only: 1 };
        someLib(cfg);
      }
      someLib(cfg);
    }
    export class BlockShadowCard extends LitElement {
      render(flag) {
        readParam(this._config, flag);
        leakAfterBlock(this._config, flag);
      }
    }`);
  assert.ok(r.reads.has('outer_option'), `expected outer_option read; got [${[...r.reads.keys()].join(', ')}]`);
  assert.ok(!r.reads.has('inner_only'), 'block-shadowed inner_only must not count as a config read');
  assert.ok(!r.reads.has('loop_only'), 'loop-shadowed loop_only must not count as a config read');
  assert.equal(r.escapes.length, 1, r.escapes.join(' ; '));
  assert.ok(r.escapes[0].includes('someLib(config)'), r.escapes.join(' ; '));
});

test('configReads resolves computed keys by lexical scope and escapes when a local shadows a module constant', () => {
  const paramShadow = reader('computed-param-shadow', `
    const KEY = "module_option";
    function readShadowed(cfg, KEY) {
      const { [KEY]: v } = cfg;
      return v;
    }
    export class ComputedParamShadowCard extends LitElement {
      render(k) { return readShadowed(this._config, k); }
    }`);
  assert.ok(paramShadow.escapes.length > 0, 'parameter shadowing module constant must escape');
  assert.ok(!paramShadow.reads.has('module_option'), 'must not resolve shadowed computed key to module constant');

  const letShadow = reader('computed-let-shadow', `
    const KEY = "module_option";
    export class ComputedLetShadowCard extends LitElement {
      render(dyn) {
        let KEY = dyn;
        const { [KEY]: v } = this._config;
        return v + this._config[KEY];
      }
    }`);
  assert.equal(letShadow.escapes.length, 2, letShadow.escapes.join(' ; '));
  assert.ok(!letShadow.reads.has('module_option'), 'must not resolve let-shadowed computed key to module constant');

  const constShadow = reader('computed-const-shadow', `
    const KEY = "module_option";
    export class ComputedConstShadowCard extends LitElement {
      render() {
        const KEY = "local_option";
        const { [KEY]: v } = this._config;
        return v;
      }
    }`);
  assert.deepEqual(constShadow.escapes, []);
  assert.ok(constShadow.reads.has('local_option'), `expected local_option; got [${[...constShadow.reads.keys()].join(', ')}]`);
  assert.ok(!constShadow.reads.has('module_option'), 'must not resolve inner const to outer module constant');
});

test('configReads dispatches inherited this calls to the concrete derived override while keeping super relative to declaring class', () => {
  const root = mkdtempSync(join(tmpdir(), 'inherit-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/base.ts'), `
    export class BaseCard extends LitElement {
      prepare(c) { return this.renderOption(c); }
      renderOption(c) { return c.base_option; }
    }`);
  writeFileSync(join(root, 'src/derived.ts'), `
    import { BaseCard } from "./base";
    export class DerivedCard extends BaseCard {
      render() { return this.prepare(this._config); }
      renderOption(c) { return c.legacy_option; }
    }`);
  const r = configReads(root, ['src/derived.ts']);
  assert.ok(r.reads.has('legacy_option'), `expected derived override read legacy_option; got [${[...r.reads.keys()].join(', ')}]`);
  assert.ok(!r.reads.has('base_option'), `overridden base_option must not be read when concrete receiver is DerivedCard`);
  assert.deepEqual(r.escapes, []);

  // Three-level hierarchy: MidCard's super.run resolves on GrandBase (declaring class's base),
  // while GrandBase's this.leaf still dispatches to concrete LeafCard.
  writeFileSync(join(root, 'src/grandbase.ts'), `
    export class GrandBase extends LitElement {
      run(c) { return this.leaf(c); }
      leaf(c) { return c.grand_option; }
    }`);
  writeFileSync(join(root, 'src/mid.ts'), `
    import { GrandBase } from "./grandbase";
    export class MidCard extends GrandBase {
      run(c) { return super.run(c); }
    }`);
  writeFileSync(join(root, 'src/leaf.ts'), `
    import { MidCard } from "./mid";
    export class LeafCard extends MidCard {
      render() { return this.run(this._config); }
      leaf(c) { return c.leaf_option; }
    }`);
  const r3 = configReads(root, ['src/leaf.ts']);
  assert.ok(r3.reads.has('leaf_option'), `expected leaf_option through super + this; got [${[...r3.reads.keys()].join(', ')}]`);
  assert.ok(!r3.reads.has('grand_option'), `overridden grand_option must not be read when concrete receiver is LeafCard`);
  assert.deepEqual(r3.escapes, []);

  // Uncertain dynamic dispatch (non-arrow function rebinding `this`, or unresolvable override) records an escape.
  writeFileSync(join(root, 'src/uncertain.ts'), `
    import { BaseCard } from "./base";
    import { extFn } from "some-package";
    export class ShadowCard extends BaseCard {
      render() { return this.prepare(this._config); }
      renderOption = extFn;
    }`);
  const rShadow = configReads(root, ['src/uncertain.ts']);
  assert.ok(rShadow.escapes.length > 0, `expected escape when derived overrides with unresolvable property; got []`);
});

test('configReads records an escape when .config is bound on a plain HTML element while exempting own custom elements', () => {
  const root = mkdtempSync(join(tmpdir(), 'plain-el-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src/actions.ts'), `export function handleAction(c) { return c.camera_image; }`);
  writeFileSync(join(root, 'src/plain-card.ts'), `
    import { handleAction } from "./actions";
    @customElement("hui-plain-card")
    export class PlainCard extends LitElement {
      render() {
        return html\`<div @action=\${this._handleAction} .config=\${this._config}></div>\`;
      }
      _handleAction(ev) {
        const config = (ev.currentTarget as any).config;
        handleAction(config);
      }
    }`);
  const plain = configReads(root, ['src/plain-card.ts']);
  assert.ok(plain.escapes.some((e) => e.includes('<div> ${config}')), `expected plain <div> escape; got [${plain.escapes.join(' ; ')}]`);

  writeFileSync(join(root, 'src/own-child.ts'), `
    @customElement("hui-own-child")
    export class OwnChild extends LitElement {
      render() { return this.config.child_opt; }
    }`);
  writeFileSync(join(root, 'src/parent-card.ts'), `
    @customElement("hui-parent-card")
    export class ParentCard extends LitElement {
      render() { return html\`<hui-own-child .config=\${this._config}></hui-own-child>\`; }
    }`);
  const own = configReads(root, ['src/parent-card.ts', 'src/own-child.ts']);
  assert.deepEqual(own.escapes, []);
  assert.ok(own.reads.has('child_opt'));

  writeFileSync(join(root, 'src/ext-card.ts'), `
    @customElement("hui-ext-card")
    export class ExtCard extends LitElement {
      render() { return html\`<hui-other-child .config=\${this._config}></hui-other-child>\`; }
    }`);
  const ext = configReads(root, ['src/ext-card.ts']);
  assert.ok(ext.escapes.some((e) => e.includes('<hui-other-child> ${config}')), ext.escapes.join(' ; '));
});

test('configReads guards mapKindReceiver and mapKindMember against shadowing, static members, and subclass overrides', () => {
  const reader = (name, src) => {
    const root = mkdtempSync(join(tmpdir(), `${name}-`));
    mkdirSync(join(root, 'src'));
    writeFileSync(join(root, `src/${name}.ts`), src);
    return configReads(root, [`src/${name}.ts`]);
  };

  const cases = [
    ['destructured', `const cache = new WeakMap(); export class C { render(obj) { const { cache } = obj; cache.set(this._config, 1); } }`],
    ['for-of', `const cache = new WeakMap(); export class C { render(xs) { for (const cache of xs) { cache.set(this._config, 1); } } }`],
    ['catch-param', `const cache = new WeakMap(); export class C { render() { try {} catch (cache) { cache.set(this._config, 1); } } }`],
    ['fn-decl', `const cache = new WeakMap(); export class C { render() { function cache() {} cache.set(this._config, 1); } }`],
    ['class-decl', `const cache = new WeakMap(); export class C { render() { class cache {} cache.set(this._config, 1); } }`],
    ['hoisted-var', `const cache = new WeakMap(); export class C { render(cond) { cache.set(this._config, 1); if (cond) { var cache = new Map(); } } }`],
    ['later-const', `const cache = new WeakMap(); export class C { render() { cache.set(this._config, 1); const cache = new Map(); } }`],
    ['switch-case-block', `const cache = new WeakMap(); export class C { render(x) { switch (x) { case 1: cache.set(this._config, 1); break; case 2: let cache = new Map(); break; } } }`],
    ['static-member', `export class C { static _cache = new WeakMap(); render() { this._cache.set(this._config, 1); } }`],
    ['subclass-override', `export class Base { _cache = new WeakMap(); render() { this._cache.set(this._config, 1); } } export class Sub extends Base { _cache = new Map(); }`],
  ];
  for (const [label, src] of cases) {
    const r = reader(`map-guard-${label}`, src);
    assert.ok(r.escapes.length > 0, `expected escape for ${label}; got []`);
  }

  // Subclass static member with the same name does not mask Base's instance WeakMap.
  const ok = reader('map-guard-static-sub', `
    export class Base {
      _cache = new WeakMap();
      render() { this._cache.set(this._config, 1); }
    }
    export class Sub extends Base {
      static _cache = new Map();
    }`);
  assert.deepEqual(ok.escapes, []);
});

test('configReads treats a switch CaseBlock as one lexical scope for computed keys', () => {
  const reader = (name, src) => {
    const root = mkdtempSync(join(tmpdir(), `${name}-`));
    mkdirSync(join(root, 'src'));
    writeFileSync(join(root, `src/${name}.ts`), src);
    return configReads(root, [`src/${name}.ts`]);
  };

  const letInSiblingCase = reader('switch-let', `
    const KEY = "module_option";
    export class C {
      render(x, dyn) {
        switch (x) {
          case 1: return this._config[KEY];
          case 2: let KEY = dyn; return KEY;
        }
      }
    }`);
  assert.ok(letInSiblingCase.escapes.length > 0, 'sibling case let must shadow outer const KEY');
  assert.ok(!letInSiblingCase.reads.has('module_option'));

  const laterConstInSiblingCase = reader('switch-const', `
    const KEY = "module_option";
    export class C {
      render(x) {
        switch (x) {
          case 1: { const { [KEY]: v } = this._config; return v; }
          case 2: const KEY = "later"; return KEY;
        }
      }
    }`);
  assert.ok(laterConstInSiblingCase.escapes.length > 0, 'later sibling case const must shadow outer const KEY');
  assert.ok(!laterConstInSiblingCase.reads.has('module_option'));

  const blockScopedCase = reader('switch-block', `
    const KEY = "module_option";
    export class C {
      render(x) {
        switch (x) {
          case 1: { const KEY = "block_only"; return KEY; }
          case 2: return this._config[KEY];
        }
      }
    }`);
  assert.deepEqual(blockScopedCase.escapes, []);
  assert.ok(blockScopedCase.reads.has('module_option'));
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

test('haReads excludes partially scanned card targets that have missing source files', () => {
  const branches = {
    sources: { frontend: { ref: '1' } },
    view: { keys: ['title', 'type'] },
    targets: {
      'card:vertical-stack': { source: 'frontend', type: 'StackCardConfig', fields: { cards: {} }, missing: ['src/panels/lovelace/cards/hui-stack-card.ts'] },
      'card:markdown': { source: 'frontend', type: 'MarkdownCardConfig', fields: { content: {} } },
    },
  };
  const r = haReads(branches);
  assert.deepEqual(Object.keys(r.cards), ['markdown']);
  assert.ok(!('vertical-stack' in r.cards), 'target with missing source files must stay strict');
});

test('the committed ha-reads.json is what the committed branches.json gives', () => {
  const here = dirname(fileURLToPath(import.meta.url));
  const branches = JSON.parse(readFileSync(join(here, '../../../engines/engine-vitro/src/test/parity/branches.json'), 'utf8'));
  assert.equal(readFileSync(HA_READS, 'utf8'), dumpReads(haReads(branches)), 'run node tools/vitro-parity/branches.mjs');
});

test('withSiteHaReads updates the published site copy from ha-reads.json without altering other fields', () => {
  const sample = '{\n  "version": "0.0.3",\n  "compact": {"a": 1, "b": 2},\n  "haReads": {\n    "frontend": "old",\n    "cards": {}\n  }\n}\n';
  const fresh = { frontend: 'new', cards: { markdown: ['content', 'style', 'type'] } };
  const updated = withSiteHaReads(sample, fresh);
  assert.ok(updated.includes('"compact": {"a": 1, "b": 2}'), 'keeps unrelated formatting intact');
  assert.deepEqual(JSON.parse(updated).haReads, fresh);
  // And the committed site manifest matches the engine ha-reads.json.
  assert.deepEqual(JSON.parse(readFileSync(SITE_COMPAT, 'utf8')).haReads, JSON.parse(readFileSync(HA_READS, 'utf8')));
});

test('withSiteHaReads falls back cleanly when regex replacement produces invalid JSON', () => {
  const sample = '{\n  "other": { "haReads": { "x": 1 } },\n  "haReads": {\n    "frontend": "old",\n    "cards": {}\n  }\n}\n';
  const fresh = { frontend: 'new', cards: { markdown: ['content', 'style', 'type'] } };
  const updated = withSiteHaReads(sample, fresh);
  const parsed = JSON.parse(updated);
  assert.deepEqual(parsed.other, { haReads: { x: 1 } });
  assert.deepEqual(parsed.haReads, fresh);
});

test('an untyped TypeScript target derives its fields from configReads', () => {
  const root = mkdtempSync(join(tmpdir(), 'branches-untyped-'));
  mkdirSync(join(root, 'src'));
  writeFileSync(
    join(root, 'src/generic-card.ts'),
    `export class GenericCard<T> extends LitElement {
      setConfig(config: T) { this._config = config; }
      render() { return this._config.heading ? html\`<h1>\${this._config.heading}</h1>\` : this._config.cards; }
    }`,
  );
  const r = extractTarget('card:generic', { source: 'demo', files: ['src/generic-card.ts'] }, root, typeIndex(root, ['src']));
  assert.equal(r.fieldsFrom, 'configReads');
  assert.deepEqual(Object.keys(r.fields).sort(), ['cards', 'heading']);
  assert.ok(values(r.fields.heading).includes('$unset'));
  assert.ok(values(r.fields.heading).includes('$set'));
});

// ---- completeness against native-options.json (test-time only; branches.json stays HA-only)

function loadNativeAndBranches() {
  const here = dirname(fileURLToPath(import.meta.url));
  const repo = join(here, '../../..');
  const native = JSON.parse(readFileSync(join(repo, 'engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json'), 'utf8'));
  const branches = JSON.parse(readFileSync(join(repo, 'engines/engine-vitro/src/test/parity/branches.json'), 'utf8'));
  return { native, branches };
}

function nativeTargets(native) {
  const out = new Set();
  for (const [type, spec] of Object.entries(native.cards)) {
    if (!spec?.gap) out.add(`card:${type}`);
  }
  for (const row of Object.keys(native.defs.rowConfig.cases)) out.add(`row:${row}`);
  for (const f of Object.keys(native.defs.tileFeature.cases)) out.add(`feature:${f}`);
  for (const [chip, spec] of Object.entries(native.defs.mushroomChipInner.cases)) {
    if (!spec?.gap) out.add(`chip:${chip}`);
  }
  return out;
}

function claimedKeys(id, native) {
  const [kind, name] = [id.slice(0, id.indexOf(':')), id.slice(id.indexOf(':') + 1)];
  const resolve = (spec) => (typeof spec === 'string' && spec.startsWith('@') ? native.defs[spec.slice(1)] : spec);
  let spec;
  if (kind === 'card') spec = native.cards[name];
  else if (kind === 'row') spec = resolve(native.defs.rowConfig.cases[name.startsWith('(entity') ? '(entity)' : name]);
  else if (kind === 'feature') spec = native.defs.tileFeature.cases[name];
  else if (kind === 'chip') spec = native.defs.mushroomChipInner.cases[name];
  const keys = new Set();
  const collect = (s) => {
    s = resolve(s);
    if (!s || typeof s !== 'object') return;
    if (s.keys) Object.keys(s.keys).forEach((k) => keys.add(k));
    if (s.cases) Object.values(s.cases).forEach(collect);
    if (s.anyOf) s.anyOf.forEach(collect);
  };
  collect(spec);
  return keys;
}

test('every native target in native-options.json is in branches.mjs or UNSWEPT', () => {
  const { native, branches } = loadNativeAndBranches();
  const catalog = targets();
  const claimed = nativeTargets(native);

  const missing = [...claimed].filter((id) => !(id in catalog) && !(id in UNSWEPT)).sort();
  assert.deepEqual(
    missing,
    [],
    `native-options.json claims target(s) missing from branches.mjs's catalog and UNSWEPT: ${missing.join(', ')}`,
  );

  const overlap = Object.keys(UNSWEPT).filter((id) => id in catalog).sort();
  assert.deepEqual(overlap, [], `UNSWEPT target(s) already in branches.mjs's catalog: ${overlap.join(', ')}`);

  const staleUnswept = Object.keys(UNSWEPT).filter((id) => !claimed.has(id) || !UNSWEPT[id]?.trim()).sort();
  assert.deepEqual(staleUnswept, [], `stale or undocumented UNSWEPT target(s): ${staleUnswept.join(', ')}`);

  const missingFromBranches = Object.keys(catalog).filter((id) => !(id in branches.targets)).sort();
  assert.deepEqual(
    missingFromBranches,
    [],
    `targets() entries missing from committed branches.json (run node tools/vitro-parity/branches.mjs): ${missingFromBranches.join(', ')}`,
  );

  const staleInBranches = Object.keys(branches.targets).filter((id) => !(id in catalog)).sort();
  assert.deepEqual(
    staleInBranches,
    [],
    `committed branches.json entries absent from targets() (run node tools/vitro-parity/branches.mjs): ${staleInBranches.join(', ')}`,
  );
});

test("Bubble Card's pop-up options come from its own files, and from no other card type's", () => {
  const { branches } = loadNativeAndBranches();
  const { fields, fieldsFrom } = branches.targets['card:custom:bubble-card'];
  assert.equal(fieldsFrom, 'configReads');
  for (const k of ['hash', 'cards', 'width_desktop', 'margin_top_mobile', 'slide_to_close', 'close_by_clicking_outside', 'auto_close']) {
    assert.ok(fields[k]?.reads.some((r) => r.startsWith('src/cards/pop-up/')), k);
    assert.ok(!UNTYPED_FIELDS['card:custom:bubble-card'].includes(k), `${k} needs no entry`);
  }
  // The calendar's and the horizontal stack's; and a method called on the pop-up's `cards`.
  for (const k of ['days', 'auto_order', 'some', 'forEach']) assert.equal(fields[k], undefined, k);
});

test('every claimed field on an untyped target is covered by configReads or UNTYPED_FIELDS', () => {
  const { native, branches } = loadNativeAndBranches();
  const missing = [];
  for (const [id, target] of Object.entries(branches.targets)) {
    // Untyped targets: no concrete TypeScript config interface resolved (fieldsFrom set, null type, or generic T).
    const isUntyped = Boolean(target.fieldsFrom) || !target.type || target.type === 'T';
    if (!isUntyped) continue;
    const fields = new Set(Object.keys(target.fields || {}));
    const listed = new Set(UNTYPED_FIELDS[id] || []);
    for (const k of claimedKeys(id, native)) {
      if (BASE_FIELDS.has(k)) continue;
      if (!fields.has(k)) missing.push(`${id}.${k} (not in branches.json fields)`);
      else if ((target.fieldsFrom === 'branches.mjs' || (target.fields[k]?.reads?.length ?? 0) === 0) && !listed.has(k)) {
        missing.push(`${id}.${k} (not in UNTYPED_FIELDS)`);
      }
    }
  }
  assert.deepEqual(
    missing,
    [],
    `untyped target(s) claim field(s) in native-options.json that are neither derived from configReads nor listed in UNTYPED_FIELDS: ${missing.join(', ')}`,
  );
});
