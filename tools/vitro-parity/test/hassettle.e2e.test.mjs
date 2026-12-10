// The device probe's `:host … :has()` restyle (lib/devicepage.mjs, hasSettle), in headless Chromium on a made-up page:
// stand-in checkboxes styled as Web Awesome's (`:host [part~=base]:has(input:disabled){opacity:.5}`), one through an
// adopted sheet (as Lit adopts its styles) and one through a <style>, next to a shadow root without such a rule.
// Chromium matches the rule again by itself, so this checks what the probe touches and that it leaves the page as it
// was; Gecko's stale style and its fix are in docs/research/vitro-device-parity.md (#1796). Needs Chromium, so it runs
// only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const run = process.env.GW_VITRO_DEVICEPAGE_E2E === '1';
const skip = !run && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const PAGE = `<body style="margin:0">
<script>
  const RULE = ':host [part~=base]:has(input:disabled){opacity:.5}';
  // Each shadow root counts the writes to its adoptedStyleSheets (window.writes, by id).
  window.writes = {};
  function box(id, how) {
    const host = document.createElement('div');
    host.id = id;
    const r = host.attachShadow({ mode: 'open' });
    const own = Object.getOwnPropertyDescriptor(ShadowRoot.prototype, 'adoptedStyleSheets');
    window.writes[id] = 0;
    Object.defineProperty(r, 'adoptedStyleSheets', { get() { return own.get.call(this); }, set(v) { window.writes[id]++; own.set.call(this, v); } });
    const inner = '<label part="base"><input type="checkbox"></label>';
    if (how === 'style') r.innerHTML = '<style>' + RULE + '</style>' + inner;
    else {
      const s = new CSSStyleSheet();
      // A rule inside @media counts too.
      s.replaceSync(how === 'adopted' ? '@media all { ' + RULE + ' }' : 'label{color:red}');
      own.set.call(r, [s]);
      r.innerHTML = inner;
    }
    document.body.append(host);
  }
  box('adopted', 'adopted');
  box('style', 'style');
  box('plain', 'plain');
</script>`;

async function open() {
  const { launch } = await import('../lib/browser.mjs');
  const browser = await launch();
  const page = await browser.newPage({ viewport: { width: 400, height: 300 } });
  await page.setContent(PAGE);
  return { browser, page };
}
const probe = (page, opts) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify(opts)})`);
const state = (page) => page.evaluate(() => Object.fromEntries(['adopted', 'style', 'plain'].map((id) => {
  const r = document.getElementById(id).shadowRoot;
  return [id, { sheets: r.adoptedStyleSheets.length, writes: window.writes[id], opacity: getComputedStyle(r.querySelector('label')).opacity }];
})));

test('hasSettle: each shadow root with a :host … :has() rule is restyled on every probe, and only those', { skip }, async () => {
  const { browser, page } = await open();
  try {
    const r = await probe(page, {});
    assert.equal(r.hasRestyled, 2);
    await probe(page, { freeze: true });
    // Two writes a probe (one more sheet, then its own again), on the two roots with the rule; none on the plain one.
    const s = await state(page);
    assert.deepEqual(s.adopted, { sheets: 1, writes: 4, opacity: '1' });
    assert.deepEqual(s.style, { sheets: 0, writes: 4, opacity: '1' });
    assert.deepEqual(s.plain, { sheets: 1, writes: 0, opacity: '1' });
  } finally {
    await browser.close();
  }
});

test('hasSettle: a sheet changed after a probe is read again on the next one', { skip }, async () => {
  const { browser, page } = await open();
  try {
    assert.equal((await probe(page, {})).hasRestyled, 2);
    // The plain root's own sheet gains the rule after the first probe (insertRule, as a card's late style would).
    await page.evaluate(() => document.getElementById('plain').shadowRoot.adoptedStyleSheets[0].insertRule(':host [part~=base]:has(input:disabled){opacity:.5}'));
    assert.equal((await probe(page, {})).hasRestyled, 3);
    // And one whose rules are replaced, two for two (a memo keyed on the rule count wouldn't see it), loses it.
    await page.evaluate(() => {
      const sheet = document.getElementById('plain').shadowRoot.adoptedStyleSheets[0];
      if (sheet.cssRules.length !== 2) throw new Error(`expected 2 rules, got ${sheet.cssRules.length}`);
      sheet.replaceSync('label{color:red} label{color:blue}');
    });
    assert.equal((await probe(page, {})).hasRestyled, 2);
  } finally {
    await browser.close();
  }
});

test('hasSettle: a shadow root\'s <link rel=stylesheet> counts as its sheets do', { skip }, async () => {
  const { browser, page } = await open();
  try {
    await page.evaluate(() => new Promise((done) => {
      const host = document.createElement('div');
      host.id = 'linked';
      const r = host.attachShadow({ mode: 'open' });
      const url = URL.createObjectURL(new Blob([':host [part~=base]:has(input:disabled){opacity:.5}'], { type: 'text/css' }));
      r.innerHTML = '<label part="base"><input type="checkbox"></label>';
      const link = document.createElement('link');
      link.rel = 'stylesheet';
      link.href = url;
      link.onload = () => done();
      r.prepend(link);
      document.body.append(host);
    }));
    assert.equal((await probe(page, {})).hasRestyled, 3);
  } finally {
    await browser.close();
  }
});

test('hasSettle: the page keeps its own sheets and draws the state its checkboxes are in after the probe', { skip }, async () => {
  const { browser, page } = await open();
  try {
    await probe(page, {});
    await page.evaluate(() => ['adopted', 'style'].forEach((id) => { document.getElementById(id).shadowRoot.querySelector('input').disabled = true; }));
    for (let k = 0; k < 3; k++) assert.equal((await probe(page, {})).hasRestyled, 2);
    const s = await state(page);
    assert.deepEqual([s.adopted.sheets, s.adopted.opacity], [1, '0.5']);
    assert.deepEqual([s.style.sheets, s.style.opacity], [0, '0.5']);
    // The adopted sheet is the page's own, not a copy.
    assert.ok(await page.evaluate(() => document.getElementById('adopted').shadowRoot.adoptedStyleSheets[0].cssRules[0].cssText.includes(':has(')));
  } finally {
    await browser.close();
  }
});
