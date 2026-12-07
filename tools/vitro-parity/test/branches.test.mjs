// node --test tools/vitro-parity/test/branches.test.mjs
// The branch extractor (branches.mjs) on a made-up card: each kind of branch on a config field gives its arms.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { extractTarget, typeIndex } from '../branches.mjs';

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

test('a field the render never reads has no arms; claimed follows native-options', () => {
  const r = extract();
  assert.deepEqual(r.fields.unused.arms, []);
  assert.equal(r.fields.icon.claimed, true);
  assert.equal(r.fields.layout.claimed, false);
  assert.equal(r.fields.entity.required, true);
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
