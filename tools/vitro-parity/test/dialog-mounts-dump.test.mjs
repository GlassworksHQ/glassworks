// The probe's dump carries what the parity extension noted of More Info's dialog connects (`dialogMounts`, #2884):
// the window, HA's bottom-sheet query and the mode at each, which DeviceParityReportTest prints when the two sides'
// modes differ. Diagnostic only.
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageProbe } from '../lib/devicepage.mjs';

class Node {
  constructor(children = []) { this.children = children; this.childNodes = children; }
  all() { return this.children.flatMap((c) => [c, ...c.all()]); }
  querySelectorAll(sel) { return sel === '*' ? this.all() : this.all().filter((e) => e.localName === sel); }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
}

/** An empty sections view, with [mounts] as the parity extension left them on the page (or none). */
function page(mounts) {
  const view = new Node([]);
  Object.assign(view, { localName: 'hui-sections-view', shadowRoot: new Node([]), hasUpdated: true, getBoundingClientRect: () => ({ x: 0, y: 0, left: 0, top: 0, right: 1080, bottom: 720, width: 1080, height: 720 }) });
  view.matches = (sel) => sel === view.localName; view.closest = () => null; view.getAttribute = () => null; view.hasAttribute = () => false;
  globalThis.document = new Node([view]);
  globalThis.document.body = new Node([]);
  globalThis.document.documentElement = { scrollWidth: 1080, scrollHeight: 720 };
  globalThis.document.fonts = { ready: Promise.resolve() };
  globalThis.customElements = { get: () => true };
  globalThis.window = { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0, devicePixelRatio: 1.5, ...(mounts ? { __gwDialogMounts: mounts } : {}) };
  Object.assign(globalThis, { innerWidth: 1080, innerHeight: 720, scrollX: 0, scrollY: 0 });
  globalThis.getComputedStyle = () => ({ visibility: 'visible', display: 'block', opacity: '1' });
}

test("the dump carries the page's More Info dialog connects, as a copy (#2884)", async () => {
  const mounts = [{ at: 559, w: 1080, h: 5400, sheetQuery: false, mode: 'dialog' }];
  page(mounts);
  const dump = await pageProbe({}, () => []);
  assert.deepEqual(dump.dialogMounts, mounts);
  // A copy: a connect after the dump isn't in it.
  mounts.push({ at: 900, w: 720, h: 5400, sheetQuery: true, mode: 'bottom-sheet' });
  assert.equal(dump.dialogMounts.length, 1);
});

test('a page with no dialog connect noted dumps an empty list (#2884)', async () => {
  page(null);
  assert.deepEqual((await pageProbe({}, () => [])).dialogMounts, []);
});
