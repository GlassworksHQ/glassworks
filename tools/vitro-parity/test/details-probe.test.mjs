import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { batchManifest, caseViewports, planBatches, VIEWPORTS } from '../lib/batches.mjs';
import { EDITOR_ONLY, moreInfoDialog, pageProbe } from '../lib/devicepage.mjs';

// The page's few elements the probe looks at: a tree with shadow roots, searched by name or by what [is] says a selector finds.
const el = (localName, { shadow = [], children = [], slot, label, width = 580, onClick } = {}) => {
  const e = { localName, slot, label, children, click: onClick, getBoundingClientRect: () => ({ x: 0, y: 0, width, height: 400 }) };
  if (shadow) e.shadowRoot = root(shadow);
  return e;
};
const root = (children, is = {}) => {
  const all = () => { const out = []; const walk = (l) => { for (const c of l) { out.push(c); walk(c.children); } }; walk(children); return out; };
  const pick = (sel) => (is[sel] ? Array(is[sel]).fill({}) : all().filter((e) => sel === '*' || e.localName === sel || `#${e.id}` === sel
    || (sel === 'ha-icon-button[slot="headerActionItems"]' && e.localName === 'ha-icon-button' && e.slot === 'headerActionItems')));
  return { querySelectorAll: pick, querySelector: (sel) => pick(sel)[0] || null, appendChild: (c) => { children.push(c); c.children ||= []; } };
};

const PARTS = { '#find-replace': 1, '#undo, #redo': 2, '#fullscreen': 1 };
const LINES = { '.cm-line': 9, '.yaml-string': 5, '.cm-foldGutter .cm-gutterElement': 4, '.cm-activeLine': 1 };

/** A page whose dialog shows the details; [parts] and [lines] are what its editor has. */
function page({ parts = PARTS, lines = LINES } = {}) {
  let clock = 1000;
  const toolbar = el('ha-icon-button-toolbar', { shadow: null }); toolbar.shadowRoot = root([], parts);
  const editor = el('ha-code-editor', { shadow: null }); editor.shadowRoot = root([toolbar], lines);
  const view = el('ha-more-info-details', { shadow: null }); const inside = [el('ha-grouped-list'), el('ha-grouped-list')]; view.shadowRoot = root(inside);
  const pressed = [];
  const braces = el('ha-icon-button', { slot: 'headerActionItems', label: 'Toggle YAML mode', onClick: () => { pressed.push(clock); inside.splice(0, 9, editor); } });
  const surface = el('dialog');
  const mi = el('ha-more-info-dialog', { shadow: [braces, view, el('wa-dialog', { shadow: [surface] })] });
  const sent = [];
  const state = { shown: false };
  const document = {
    querySelectorAll: () => (state.shown ? [mi] : []),
    querySelector: () => ({ dispatchEvent: (e) => { sent.push(e.detail); state.shown = true; } }),
    createElement: (localName) => ({ localName, children: [] }),
  };
  const globals = { document, window: {}, performance: { now: () => clock }, CustomEvent: class { constructor(type, init) { this.detail = init.detail; } } };
  const ask = (tab, editorOnly = EDITOR_ONLY) => {
    const kept = {};
    for (const [k, v] of Object.entries(globals)) { kept[k] = Object.getOwnPropertyDescriptor(globalThis, k); Object.defineProperty(globalThis, k, { value: v, configurable: true, writable: true }); }
    try { return moreInfoDialog({ moreInfo: 'light.desk', moreInfoTab: tab, editorOnly }); } finally {
      for (const [k, d] of Object.entries(kept)) { if (d) Object.defineProperty(globalThis, k, d); else delete globalThis[k]; }
    }
  };
  return { ask, sent, pressed, toolbar, editor, window: globals.window, pass: (ms) => { clock += ms; } };
}

test('the details open as a link opens them, and count once both lists are in (#2473)', () => {
  const p = page();
  assert.equal(p.ask('details'), null);
  assert.deepEqual(p.sent, [{ entityId: 'light.desk', view: 'details' }]);
  assert.equal(p.ask('details').tab, 'details');
  assert.equal(p.pressed.length, 0);
});

test('as YAML the button is pressed once, and what Vitro leaves out is hidden before the dialog counts', () => {
  const p = page();
  p.ask('details-yaml');
  assert.equal(p.ask('details-yaml'), null);
  assert.equal(p.pressed.length, 1);
  assert.equal(p.ask('details-yaml'), null, 'the page draws once more without them');
  p.pass(400);
  const { tab, mode } = p.ask('details-yaml');
  assert.deepEqual([tab, mode], ['details-yaml', 'dialog']);
  assert.equal(p.pressed.length, 1);
  const styles = [...p.toolbar.shadowRoot.querySelectorAll('style'), ...p.editor.shadowRoot.querySelectorAll('style')];
  assert.deepEqual(styles.map((s) => s.textContent).sort(), EDITOR_ONLY.map((e) => `${e.select} { ${e.css} !important; }`).sort(), 'each once');
});

/** CodeMirror as far as the probe meets it: a change parses [need] steps of the text for 20 ms by Date.now(), from the start, and colors what it got through to the end. */
function codeMirror(lines, need) {
  const sent = [];
  return {
    sent,
    state: { doc: { sliceString: (a, b) => 'entity_id'.slice(a, b) } },
    dispatch: (t) => {
      sent.push(t);
      const until = Date.now() + 20;
      let steps = 0;
      while (steps < need && !(Date.now() > until)) steps++;
      lines['.yaml-string'] = steps === need ? 5 : 0;
    },
  };
}

/** Runs [body] with the run's held clock: 1 ms on each time it's read (holdClock in the parity extension). */
function held(body) {
  const real = Date.now;
  let reads = 0;
  const now = () => 1_800_000_000_000 + reads++;
  Date.now = now;
  try { body(() => reads); assert.equal(Date.now, now, 'the clock goes on afterwards'); } finally { Date.now = real; }
}

test('the editor colors its whole text at the first change, however long the text and few the clock\'s reads (#4977)', () => held((reads) => {
  const lines = { ...LINES, '.yaml-string': 0 };
  const p = page({ lines });
  const cm = p.editor.codemirror = codeMirror(lines, 5000);
  for (let i = 0; i < 4; i++) p.ask('details-yaml');
  assert.deepEqual(cm.sent, [{ changes: { from: 0, to: 1, insert: 'e' } }], 'one change that changes nothing');
  assert.ok(reads() < 5, `${reads()} reads`);
  p.pass(400);
  assert.equal(p.ask('details-yaml').tab, 'details-yaml');
  p.pass(5000); p.ask('details-yaml');
  assert.equal(cm.sent.length, 1, 'and is left alone from then on');
}));

test('an editor that has only some of its values colored is colored whole before it counts', () => held(() => {
  const lines = { ...LINES, '.yaml-string': 1 };
  const p = page({ lines });
  p.editor.codemirror = codeMirror(lines, 300);
  for (let i = 0; i < 4; i++) p.ask('details-yaml');
  p.pass(400);
  assert.equal(p.ask('details-yaml').tab, 'details-yaml');
  assert.equal(lines['.yaml-string'], 5);
}));

test('an editor that stays black is asked again each second, and the screen says why', () => {
  const lines = { ...LINES, '.yaml-string': 0 };
  const p = page({ lines });
  const sent = [];
  p.editor.codemirror = { state: { doc: { sliceString: () => 'e' } }, dispatch: (t) => sent.push(t) };
  for (let i = 0; i < 8; i++) { assert.equal(p.ask('details-yaml'), null); p.pass(500); }
  assert.ok(sent.length >= 3 && sent.length <= 4, `${sent.length} changes in 4 s`);
  assert.equal(p.window.__gwDetails.waits, 'the editor never colored its plain values');
});

test('a part that is gone keeps the screen from counting, and says which', () => {
  for (const [gone, words] of [[{ parts: { ...PARTS, '#fullscreen': 0 } }, 'fill the screen'], [{ parts: { ...PARTS, '#undo, #redo': 1 } }, 'undo'], [{ lines: { ...LINES, '.cm-activeLine': 0 } }, 'mark a line']]) {
    const p = page(gone);
    for (let i = 0; i < 40; i++) { assert.equal(p.ask('details-yaml'), null, words); p.pass(500); }
    assert.ok(p.window.__gwDetails.waits.includes(`the editor has no "${words}"`), p.window.__gwDetails.waits);
  }
});

test('each hidden part is one docs/vitro-differences.md names, and all it names are hidden', () => {
  const docs = readFileSync(new URL('../../../docs/vitro-differences.md', import.meta.url), 'utf8');
  const row = docs.split('\n').find((l) => l.startsWith("| An entity's details as YAML"));
  const can = row.match(/it can ([^(|]+) \(/)[1].split(/, | and /).sort();
  assert.deepEqual(EDITOR_ONLY.map((e) => e.word).sort(), can);
  assert.match(pageProbe.toString(), /dialogSwitchProblem/);
});

test('both cases run at their windows, one of them a phone, and say what they show', () => {
  const cases = ['more-info-details', 'more-info-details-yaml'].map((id) => ({ id, ...JSON.parse(readFileSync(new URL(`../../../engines/engine-vitro/src/test/parity/corpus/${id}.json`, import.meta.url), 'utf8')) }));
  assert.deepEqual(cases.map((c) => [c.more_info_tab, c.fixture.admin, c.dark]), [['details', true, true], ['details-yaml', false, false]]);
  assert.ok(caseViewports(cases[0]).includes('handset') && VIEWPORTS.handset.width <= 450);
  for (const b of planBatches(cases, { heightOf: () => 200, budget: 5400 })) assert.equal(batchManifest(b, cases).more_info_tab, cases.find((c) => c.id === b.cases[0]).more_info_tab);
});

test('every window of the run is one the report and the issue reporter know', () => {
  const read = (p) => readFileSync(new URL(`../../../${p}`, import.meta.url), 'utf8');
  const report = read('engines/engine-vitro/src/test/java/dev/glassworks/engine/vitro/parity/DeviceParityReportTest.kt').match(/VIEWPORT_UNITS = listOf\(([^)]+)\)/)[1].match(/[\w-]+/g);
  const issues = read('tools/vitro-parity/report_issues.py').match(/WIDTH_KEY_RE = re\.compile\(r"\^\(([^)]+)\)/)[1].split('|');
  for (const id of Object.keys(VIEWPORTS)) assert.ok(report.includes(id) && issues.includes(id), id);
});
