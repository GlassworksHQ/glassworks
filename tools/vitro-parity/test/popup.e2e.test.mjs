// The device probe's pop-up step (lib/devicepage.mjs, popUpState) against the real Bubble Card on HA's own frontend: it
// follows a pop-up's `#hash` as a link does and reads the open pop-up as the screen's one slot, in both of Bubble's
// formats (its own `cards`, and the older one, first in a vertical stack that holds the content).
//
// Needs Chromium, so it runs only with GW_VITRO_DEVICEPAGE_E2E=1 (CI's Node step skips it).
//
// Touches: the fake HA on 127.0.0.1 (stopped at the end) and a throwaway headless Chromium; the pinned frontend and
// Bubble Card from ~/.cache/glassworks-perf (downloaded on first use). Writes nothing.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { startFake } from '../lib/fake.mjs';
import { probeActions, probeSource } from '../lib/devicepage.mjs';
import { topLevelViewCards } from '../lib/slots.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const CORPUS = join(ROOT, 'engines', 'engine-vitro', 'src', 'test', 'parity');
const skip = process.env.GW_VITRO_DEVICEPAGE_E2E !== '1' && 'GW_VITRO_DEVICEPAGE_E2E=1 runs it';

const popUp = (hash, name, extra = {}) => ({ type: 'custom:bubble-card', card_type: 'pop-up', hash, name, icon: 'mdi:fridge', ...extra });
const inside = (content) => ({ type: 'markdown', content });
const CARDS = [
  { type: 'markdown', content: 'On the dashboard' },
  popUp('#kitchen', 'Kitchen', { cards: [inside('Kitchen lights')] }),
  { type: 'vertical-stack', cards: [popUp('#garage', 'Garage'), inside('Garage door')] },
];

test('the device probe opens a Bubble pop-up by its hash and reads it alone, in both formats', { skip }, async () => {
  const { launch } = await import('../lib/browser.mjs');
  const fake = await startFake(ROOT, CORPUS, { cards: CARDS });
  const browser = await launch();
  try {
    const page = await browser.newPage({ viewport: { width: 1080, height: 720 }, deviceScaleFactor: 1.5 });
    await page.addInitScript(({ origin }) => {
      if (location.origin !== origin) return;
      localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9, hassUrl: origin, clientId: `${origin}/`, expires: Date.now() + 1e12, refresh_token: 'probe' }));
      localStorage.setItem('dockedSidebar', '"always_hidden"');
    }, { origin: fake.origin });
    await page.goto(fake.origin + fake.path);
    const probe = (popup, freeze = false) => page.evaluate(`(${probeSource(topLevelViewCards)})(${JSON.stringify({ ...probeActions(freeze, {}, popup), ...(popup ? { popup } : {}) })})`);
    const settled = async (popup, ok) => {
      let r;
      for (const until = Date.now() + 60000; Date.now() < until;) {
        r = await probe(popup);
        if (ok(r)) return r;
        await page.waitForTimeout(250);
      }
      assert.fail(`${popup || 'the view'} never settled: ${JSON.stringify({ slots: r.slots, texts: r.texts.map((t) => t.visible), at: page.url() })}`);
    };
    await settled(null, (r) => r.texts.some((t) => t.visible === 'On the dashboard'));
    for (const [hash, name, content, other] of [['#kitchen', 'Kitchen', 'Kitchen lights', 'Garage door'], ['#garage', 'Garage', 'Garage door', 'Kitchen lights']]) {
      const open = await settled(hash, (r) => r.slots.length === 1 && r.texts.some((t) => t.visible === content));
      assert.equal(new URL(page.url()).hash, hash);
      const [slot] = open.slots;
      assert.equal(slot.type, 'bubble-pop-up');
      assert.ok(slot.w > 300 && slot.h > 300, JSON.stringify(slot));
      const texts = open.texts.filter((t) => t.slot === 0).map((t) => t.visible);
      assert.ok(texts.includes(name) && texts.includes(content), texts.join(', '));
      assert.ok(!open.texts.some((t) => t.visible === other || t.visible === 'On the dashboard'), 'only the open pop-up has texts');
      assert.deepEqual(open.regions.map((g) => g.name), ['popup']);
      // It stays open while the run looks again, past the time the link is asked for again, and through a capture.
      await page.waitForTimeout(5500);
      assert.equal((await probe(hash)).slots.length, 1);
      assert.equal((await probe(hash, true)).slots.length, 1);
    }
  } finally {
    await browser.close();
    fake.stop();
  }
});
