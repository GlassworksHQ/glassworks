// GW_VITRO_MORE_INFO_E2E=1 node --test tools/vitro-parity/test/more-info-continuation.e2e.test.mjs
// Real HA dialogs and services against the parity fake. Only Gecko's content-script compartment and port are simulated.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { startFake } from '../lib/fake.mjs';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const gecko = join(root, 'engines/engine-gecko/src/main');
const manifest = JSON.parse(readFileSync(join(gecko, 'extension/manifest.json'), 'utf8'));
const helper = manifest.content_scripts[0].js.map(file =>
  readFileSync(join(gecko, 'assets/extension', file), 'utf8')).join('\n');
const player = 'media_player.den';
const vacuum = 'vacuum.hall';
const siren = 'siren.door';
const scene = 'scene.evening';
const member = 'input_text.greeting';
const track = { title: 'Sample track', media_content_id: 'example', media_content_type: 'music', media_class: 'track', can_play: true, can_expand: false };

async function visit(browser, fake, entityId, { admin = true, mapped = false, early = false } = {}) {
  const states = {
    [scene]: { state: 'unknown', attributes: { entity_id: [member] } },
    [member]: { state: 'Hello', attributes: { min: 0, max: 100 } },
    [player]: { state: 'idle', attributes: { supported_features: 131584 } },
    [siren]: { state: 'off', attributes: { supported_features: 19 } },
    [vacuum]: { state: 'idle', attributes: { supported_features: 16384 } },
  };
  const op = { vacuum: { area_mapping: mapped ? { hall: ['1'] } : {} } };
  await fake.post('/vitro-parity/case', { id: 'probe', fixture: {
    states, admin, areas: [{ area_id: 'hall', name: 'Hall' }], entities: [{ ei: vacuum, pl: 'example', op }],
  } });
  const page = await browser.newPage();
  page.setDefaultTimeout(8000);
  const calls = [];
  let serviceSent;
  const firstCall = new Promise(resolve => { serviceSent = resolve; });
  await page.routeWebSocket('**/api/websocket', socket => {
    const server = socket.connectToServer();
    socket.onMessage(raw => {
      const msg = JSON.parse(raw);
      const reply = result => socket.send(JSON.stringify({ id: msg.id, type: 'result', success: true, result }));
      if (msg.type === 'media_player/browse_media') {
        assert.equal(msg.entity_id, player);
        reply({ title: 'Library', media_content_id: '', media_content_type: 'library', media_class: 'directory',
          can_play: false, can_expand: true, children: [track] });
      } else if (msg.type === 'call_service') {
        calls.push([msg.domain, msg.service, msg.service_data]);
        serviceSent();
        reply({});
      } else server.send(raw);
    });
  });
  await page.addInitScript(({ origin }) => {
    localStorage.setItem('hassTokens', JSON.stringify({ access_token: 'probe', token_type: 'Bearer', expires_in: 1e9,
      hassUrl: origin, clientId: origin + '/', expires: Date.now() + 1e12, refresh_token: 'x' }));
    for (const target of [window, Element.prototype, Event.prototype]) {
      Object.defineProperty(target, 'wrappedJSObject', { get() { return this; } });
    }
    window.cloneInto = x => structuredClone(x);
    window.browser = { runtime: { connectNative: () => ({
      onMessage: { addListener(fn) { window.deliver = fn; } }, onDisconnect: { addListener() {} }, postMessage() {},
    }) } };
  }, { origin: fake.origin });
  if (early) {
    const message = { type: 'watchMoreInfo', visit: 1, continuation: {
      kind: 'clean_areas', entityId, origin: fake.origin, userId: 'owner', parents: [],
    } };
    await page.addInitScript({ content: helper + '\nwindow.deliver(' + JSON.stringify(message) + ');' });
  } else await page.addInitScript({ content: helper });
  await page.goto(fake.origin + fake.path + '?more-info-entity-id=' + entityId);
  const dialog = page.locator('ha-more-info-dialog');
  await dialog.locator('.content.ha-scrollbar').first().waitFor();
  const send = (kind, changes = {}) => page.evaluate(m => window.deliver(m), {
    type: 'watchMoreInfo', visit: 1, continuation: { entityId, kind, origin: fake.origin, userId: 'owner', parents: [], ...changes },
  });
  const back = () => dialog.locator('[slot="headerNavigationIcon"]:not(slot)').click();
  return { page, dialog, send, back, calls, firstCall };
}

for (const release of ['2026.10', '2026.11', '2026.12']) {
  test('HA More Info continuation ' + release, { skip: process.env.GW_VITRO_MORE_INFO_E2E !== '1' }, async t => {
    // October predates the parity corpus. Use its verified wheel with the November fake as in ha-element-vars.mjs.
    process.env.GW_VITRO_PARITY_HA = release === '2026.10' ? '2026.11' : release;
    if (release === '2026.10') {
      process.env.GW_PERF_FRONTEND = execFileSync(process.env.PYTHON || 'python3', ['-c',
        'import sys; sys.path.insert(0,"tools/perf"); import hafrontend; ' +
        'print(hafrontend.root("20260930.5","9cc03b3d2a43e93c6e57cc20b322c98cce61be7a35d7c1df1021e279d22d1f9b"))',
      ], { cwd: root, encoding: 'utf8' }).trim();
    } else delete process.env.GW_PERF_FRONTEND;
    const { launch } = await import('../lib/browser.mjs');
    const browser = await launch();
    t.after(() => browser.close());
    const fake = await startFake(root, join(root, 'engines/engine-vitro/src/test/parity'), { cards: [], userId: 'owner' });
    t.after(() => fake.stop());
    const open = async (name, id, run, options) => t.test(name, { timeout: 20000 }, async sub => {
      const v = await visit(browser, fake, id, options);
      sub.after(() => v.page.close());
      await run(v);
    });
    await open('Browse plays only the selection on the original player', player, async ({ page, send, calls }) => {
      await send('browse_media');
      const picker = page.locator('dialog-media-player-browse');
      await picker.locator('ha-card').filter({ hasText: track.title }).locator('ha-icon-button').click();
      await picker.locator('[slot="actionItems"][data-dialog="close"]').click();
      await picker.waitFor({ state: 'hidden' });
      assert.deepEqual(calls, [['media_player', 'play_media', { entity_id: player, media_content_id: 'example', media_content_type: 'music' }]]);
    });
    await open('Browse cancel sends nothing', player, async ({ page, send, calls }) => {
      await send('browse_media');
      await page.locator('dialog-media-player-browse [slot="actionItems"][data-dialog="close"]').click();
      assert.deepEqual(calls, []);
    });
    await open('More controls can be cancelled without sounding the siren', siren, async ({ page, send, calls }) => {
      await send('siren_controls');
      await page.locator('ha-more-info-siren-advanced-controls ha-button[slot="secondaryAction"]').click();
      assert.deepEqual(calls, []);
    });
    await open('Only pressing Turn on sends the siren command', siren, async ({ page, send, calls, firstCall }) => {
      await send('siren_controls');
      const button = page.locator('ha-more-info-siren-advanced-controls ha-control-button').first();
      await button.waitFor();
      assert.deepEqual(calls, []);
      await button.click();
      await firstCall;
      assert.deepEqual(calls, [['siren', 'turn_on', { entity_id: siren }]]);
    });
    await open('Back skips a missing parent and returns to the scene, then closes', member, async ({ page, send, dialog, back }) => {
      const length = await page.evaluate(() => history.length);
      await send(null, { parents: [scene, 'scene.removed'] });
      await dialog.locator('ha-icon-button-prev').waitFor();
      await back();
      await page.waitForFunction(id => new URLSearchParams(location.search).get('more-info-entity-id') === id, scene);
      assert.equal(await page.evaluate(() => history.length), length);
      await back();
      await dialog.waitFor({ state: 'hidden' });
      // HA restores the address in _dialogClosed, after the surface disappears.
      await page.waitForURL(url => url.pathname === fake.path && !url.searchParams.has('more-info-entity-id'));
    });
    await open('Clean areas waits for HA at startup and opens only once', vacuum, async ({ send, dialog, back }) => {
      await dialog.locator('ha-more-info-view-vacuum-clean-areas').waitFor();
      await back();
      await dialog.locator('more-info-vacuum').waitFor();
      await send('clean_areas');
      assert.equal(await dialog.evaluate(el => el._childViewStack.length), 0);
    }, { early: true });
    await open('A member can choose an area and start cleaning', vacuum, async ({ send, dialog, calls }) => {
      await send('clean_areas');
      const areas = dialog.locator('ha-more-info-view-vacuum-clean-areas');
      await areas.locator('[data-area-id="hall"]').click();
      assert.deepEqual(calls, []);
      await areas.locator('.footer ha-button').click();
      await areas.waitFor({ state: 'hidden' });
      assert.deepEqual(calls, [['vacuum', 'clean_area', { entity_id: vacuum, cleaning_area_id: ['hall'] }]]);
    }, { admin: false, mapped: true });
    for (const mapped of [false, true]) {
      await open(mapped ? 'Mapping gear' : 'Configure', vacuum, async ({ dialog, send, back, calls }) => {
        await send('segment_mapping');
        await dialog.locator('ha-more-info-view-vacuum-segment-mapping').waitFor();
        await back();
        await dialog.locator('ha-more-info-view-vacuum-clean-areas').waitFor();
        await back();
        await dialog.locator('more-info-vacuum').waitFor();
        assert.deepEqual(calls, []);
      }, { mapped });
    }
    await open('A member cannot open mapping', vacuum, async ({ send, dialog, calls }) => {
      await dialog.locator('.clean-areas-button').waitFor();
      await send('segment_mapping');
      assert.equal(await dialog.evaluate(el => el._childViewStack.length), 0);
      assert.deepEqual(calls, []);
    }, { admin: false });
    await open('A missing opener leaves ordinary More Info', siren, async ({ send, dialog, page, calls }) => {
      const control = dialog.locator('more-info-siren');
      await control.locator('ha-button').waitFor();
      await control.evaluate(el => { el._showAdvancedControlsDialog = undefined; });
      await send('siren_controls');
      assert.equal(await page.locator('ha-more-info-siren-advanced-controls').count(), 0);
      assert.ok(await control.isVisible());
      assert.deepEqual(calls, []);
    });
    await open('A missing vacuum opener keeps the Settings fallback', vacuum, async ({ send, page, dialog, calls }) => {
      const control = dialog.locator('more-info-vacuum');
      await control.locator('.clean-areas-button').waitFor();
      await control.evaluate(el => { el._handleCleanAreas = undefined; });
      await send('segment_mapping');
      await page.waitForURL(url => url.searchParams.get('more-info-view') === 'settings');
      assert.deepEqual(calls, []);
    });
    for (const [name, changes] of [
      ['different signed-in user', { userId: 'other' }],
      ['another origin', { origin: 'https://other.invalid' }],
      ['different entity', { entityId: 'siren.other' }],
      ['an opener name instead of a kind', { kind: '_showAdvancedControlsDialog' }],
    ]) {
      await open(name, siren, async ({ send, dialog }) => {
        const control = dialog.locator('more-info-siren');
        await control.locator('ha-button').waitFor();
        await control.evaluate(el => { el._showAdvancedControlsDialog = () => { el.replayed = true; }; });
        await send('siren_controls', changes);
        assert.equal(await control.evaluate(el => !!el.replayed), false);
      });
    }
    await open('An address change supersedes a delayed request', siren, async ({ page, send, dialog }) => {
      const control = dialog.locator('more-info-siren');
      await control.locator('ha-button').waitFor();
      await control.evaluate(el => {
        el._showAdvancedControlsDialog = () => { el.replayed = true; };
        history.replaceState(history.state, '', '?more-info-entity-id=siren.other');
      });
      await send('siren_controls');
      assert.equal(await control.evaluate(el => !!el.replayed), false);
    });
    await open('Back cancels a request while the control is loading', siren, async ({ send, dialog, page }) => {
      const control = dialog.locator('more-info-siren');
      await control.locator('ha-button').waitFor();
      await control.evaluate(el => {
        el.saved = el.shadowRoot.querySelector('ha-button');
        el.saved.remove();
        el._showAdvancedControlsDialog = () => { el.replayed = true; };
      });
      await send('siren_controls');
      await page.evaluate(() => window.deliver({ type: 'cancelMoreInfo', visit: 1 }));
      await control.evaluate(el => el.shadowRoot.appendChild(el.saved));
      await page.evaluate(() => new Promise(resolve => setTimeout(resolve, 250)));
      assert.equal(await control.evaluate(el => !!el.replayed), false);
    });
  });
}
