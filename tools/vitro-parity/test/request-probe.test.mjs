// Exercise device.mjs's control server without starting the emulator. The browser probe here
// returns its arguments so a missing flag in the script handed to the page is observable.
import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { planBatches } from '../lib/batches.mjs';
import { ProbeLog } from '../lib/capturelog.mjs';
import { controlServer } from '../lib/control.mjs';
import { captureFlags, probeMatchesBatch } from '../lib/devicepage.mjs';

test('POST /probe/request sends the active batch’s capture flags to the browser (#3264)', async (t) => {
  const cases = [
    { id: 'dashboard', view_config: { type: 'sections', sections: [] } },
    // A layout-card's minimum column width needs clear sides, so it gets its own screen.
    { id: 'lone', card: { type: 'custom:layout-card', cards: [] } },
    { id: 'neighbor', card: { type: 'markdown', content: 'Kitchen' } },
    { id: 'dialog', view_config: { type: 'sections', sections: [] }, more_info: 'climate.salon' },
  ];
  const batches = planBatches(cases, { heightOf: () => 100 });
  let page;
  if (process.env.GW_VITRO_DEVICEPAGE_E2E === '1') {
    const { launch } = await import('../lib/browser.mjs');
    const browser = await launch();
    t.after(() => browser.close());
    page = await browser.newPage();
  }
  const device = readFileSync(new URL('../device.mjs', import.meta.url), 'utf8');
  const start = device.indexOf('const probe = probeSource(');
  const end = device.indexOf('await new Promise((ok) => server.listen', start);
  assert.ok(start >= 0 && end > start);
  const context = {
    Buffer, URL, controlServer, ProbeLog, captureFlags, probeMatchesBatch,
    byId: new Map(cases.map((c) => [c.id, c])), startView: () => null, fake: { origin: 'http://homeassistant.local' },
    interBytes: () => null, topLevelViewCards: null, probeSource: () => 'opts => opts',
  };
  const server = vm.runInNewContext(device.slice(start, end) + "\nstage = 'web'; server", context);
  t.after(() => server.close());
  server.listen(0, 'localhost');
  await once(server, 'listening');
  const root = `http://localhost:${server.address().port}/probe`;
  for (const [id, align] of [['dashboard', false], ['lone', true], ['dialog', true]]) {
    const batch = batches.find((b) => b.cases.includes(id));
    assert.deepEqual(batch.cases, [id]);
    context.current = batch;
    const request = await fetch(`${root}/request`, {
      method: 'POST', body: JSON.stringify({ freeze: true, moreInfo: batch.more_info }),
    });
    assert.equal(request.status, 200);
    const next = await fetch(`${root}/next?batch=${batch.id}`);
    const { id: probeId, src } = await next.json();
    assert.equal(probeId, (await request.json()).id);
    const opts = page ? await page.evaluate(src) : vm.runInNewContext(src, {}, { timeout: 1000 });
    assert.equal(opts.referenceBatch, batch.id);
    assert.equal(opts.freeze, true);
    assert.equal(opts.align, align, id);
    assert.equal(opts.moreInfo, batch.more_info);
  }
});
