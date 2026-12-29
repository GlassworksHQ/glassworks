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
const script = 'script.renamed';
const unregistered = 'script.local';
const fields = {
  message: { name: 'Message', required: true, default: 'Default', selector: { text: {} } },
  room: { name: 'Room', required: true, selector: { text: {} } },
  urgent: { name: 'Urgent', required: true, selector: { boolean: {} } },
};
const editors = [
  ['light.desk', 'edit_colors', 'on', { supported_color_modes: ['hs'], color_mode: 'hs', hs_color: [60, 50], brightness: 200 }],
  ['cover.shade', 'edit_positions', 'open', { supported_features: 15, current_position: 50 }],
  ['valve.water', 'edit_positions', 'open', { supported_features: 7, current_position: 50 }],
  ['timer.pasta', 'edit_presets', 'idle', { duration: '0:05:00', remaining: '0:05:00' }],
];
const track = { title: 'Sample track', media_content_id: 'example', media_content_type: 'music', media_class: 'track', can_play: true, can_expand: false };

async function visit(browser, fake, entityId, { admin = true, mapped = false, early = false } = {}) {
  const states = {
    [scene]: { state: 'unknown', attributes: { entity_id: [member] } },
    [member]: { state: 'Hello', attributes: { min: 0, max: 100 } },
    [player]: { state: 'idle', attributes: { supported_features: 131584 } },
    [siren]: { state: 'off', attributes: { supported_features: 19 } },
    [vacuum]: { state: 'idle', attributes: { supported_features: 16384 } },
  };
  const scriptForm = entityId === script || entityId === unregistered;
  if (scriptForm) states[entityId] = { state: 'off', attributes: { current: 0, mode: 'single' } };
  const editor = editors.find(([id]) => id === entityId);
  if (editor) states[entityId] = { state: editor[2], attributes: editor[3] };
  const entities = editor ? [{ ei: entityId, pl: 'example', op: {} }] : [];
  const op = { vacuum: { area_mapping: mapped ? { hall: ['1'] } : {} } };
  await fake.post('/vitro-parity/case', { id: 'probe', fixture: {
    states, admin, areas: [{ area_id: 'hall', name: 'Hall' }], entities: [{ ei: vacuum, pl: 'example', op }, ...entities],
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
      if (scriptForm && msg.type === 'subscribe_system_state') {
        reply(null);
      } else if (scriptForm && msg.type === 'manifest/get') {
        reply({ domain: msg.integration, name: 'Script' });
      } else if (scriptForm && msg.type === 'get_services') {
        reply({ script: { [entityId === script ? 'announce' : 'local']: { name: 'Announcement', description: '', fields } } });
      } else if (entityId === script && msg.type === 'config/entity_registry/get' && msg.entity_id === script) {
        reply({ entity_id: script, unique_id: 'announce', platform: 'script', options: {} });
      } else if (msg.type === 'media_player/browse_media') {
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
      ...(entityId === script ? { scriptFields: JSON.stringify({ message: 'Welcome', removed: 'Unused' }) } : { kind: 'segment_mapping' }),
      entityId, origin: fake.origin, userId: 'owner', parents: [],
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

async function withFrontend(run) {
  const { launch } = await import('../lib/browser.mjs');
  const fake = await startFake(root, join(root, 'engines/engine-vitro/src/test/parity'), { cards: [], userId: 'owner' });
  let browser;
  try {
    browser = await launch();
    await run(browser, fake);
  } finally {
    fake.stop();
    await browser?.close();
  }
}

// Use the nearest available parity fake for releases outside the corpus.
for (const [release, fakeRelease, version, sha] of [
  ['2026.10', '2026.11', '20260930.5', '9cc03b3d2a43e93c6e57cc20b322c98cce61be7a35d7c1df1021e279d22d1f9b'],
  ['2026.11', '2026.11'],
  ['2026.12', '2026.12'],
  ['2027.1', '2026.12', '20261223.0', '0f0d068f01d62fc2ceb6266365776f7e1e6ff3d82d675e7e55fff4a6be233e44'],
]) {
  test('HA More Info continuation ' + release, { skip: process.env.GW_VITRO_MORE_INFO_E2E !== '1' }, async t => {
    process.env.GW_VITRO_PARITY_HA = fakeRelease;
    delete process.env.GW_PERF_FRONTEND;
    if (version) {
      process.env.GW_PERF_FRONTEND = execFileSync(process.env.PYTHON || 'python3', ['-c',
        'import sys; sys.path.insert(0,"tools/perf"); import hafrontend; ' +
        'print(hafrontend.root(sys.argv[1],sys.argv[2]))', version, sha,
      ], { cwd: root, encoding: 'utf8' }).trim();
    }
    await withFrontend((browser, fake) => scenarios(t, browser, fake));
  });

  async function scenarios(t, browser, fake) {
    const open = async (name, id, run, options) => t.test(name, { timeout: 20000 }, async sub => {
      const v = await visit(browser, fake, id, options);
      sub.after(() => v.page.close());
      await run(v);
    });
    for (const [name, payload] of [['absent', undefined], ['empty', {}], ['removed fields only', { removed: true }]]) {
      await open('Script field defaults when initial data is ' + name, script, async ({ dialog, send, calls }) => {
        const input = dialog.locator('more-info-script ha-selector-text input').first();
        await input.waitFor();
        assert.ok(await input.inputValue() === 'Default');
        await send(null, payload === undefined ? {} : { scriptFields: JSON.stringify(payload) });
        assert.ok(await input.inputValue() === (payload === undefined ? 'Default' : ''));
        assert.ok(await dialog.locator('ha-more-info-info').evaluate((el, absent) =>
          absent ? el.data == null : el.data != null && !('message' in el.data) && !('removed' in el.data),
          payload === undefined));
        assert.equal(calls.length, 0);
      });
    }
    for (const run of [false, true]) {
      await open(run ? 'Only Run sends the edited fields' : 'Opening, editing and closing a script sends nothing',
        script, async ({ page, dialog, send, calls, back, firstCall }) => {
          const control = dialog.locator('more-info-script');
          const inputs = control.locator('ha-selector-text input');
          await inputs.first().waitFor();
          if (run) await send(null, { scriptFields: JSON.stringify({ message: 'Welcome', removed: 'Unused' }) });
          await page.waitForFunction(() => document.querySelector('home-assistant').shadowRoot
            .querySelector('ha-more-info-dialog').shadowRoot.querySelector('ha-more-info-info').data?.message === 'Welcome');
          assert.ok(await inputs.first().inputValue() === 'Welcome');
          assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => !('removed' in el.data)));
          assert.ok(await page.evaluate(() => ![location.href, JSON.stringify(history.state)].some(s => s?.includes('Welcome'))));
          await inputs.first().fill('Hello');
          await inputs.nth(1).fill('Den');
          assert.equal(calls.length, 0);
          if (run) {
            await control.locator('.run-button').click();
            await firstCall;
            assert.equal(calls.length, 1);
            const [domain, service, data] = calls[0];
            assert.ok(domain === 'script' && service === 'announce');
            assert.ok(data.message === 'Hello' && data.room === 'Den' && data.urgent === false && Object.keys(data).length === 3);
          } else {
            await back();
            await dialog.waitFor({ state: 'hidden' });
            assert.equal(calls.length, 0);
          }
        }, { early: !run });
    }
    await open('A script with no registry entry uses the object ID', unregistered, async ({ dialog, send, calls }) => {
      const input = dialog.locator('more-info-script ha-selector-text input').first();
      await input.waitFor();
      await send(null, { scriptFields: JSON.stringify({ message: 'Welcome' }) });
      assert.ok(await input.inputValue() === 'Welcome');
      assert.equal(calls.length, 0);
    });
    await open('Back while a script registry lookup is pending discards the fields', script, async ({ page, dialog, send, calls }) => {
      const control = dialog.locator('more-info-script');
      await control.locator('ha-service-control').waitFor();
      await control.evaluate(el => {
        el.previous = el.entry;
        el.entry = undefined;
      });
      await send(null, { scriptFields: JSON.stringify({ message: 'Welcome' }) });
      await page.evaluate(() => window.deliver({ type: 'cancelMoreInfo', visit: 1 }));
      await control.evaluate(el => { el.entry = el.previous; });
      await page.evaluate(() => new Promise(resolve => setTimeout(resolve, 250)));
      assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => el.data == null));
      assert.equal(calls.length, 0);
    });
    await open('A script selector receives a declared value unchanged', script, async ({ dialog, send, calls }) => {
      await dialog.locator('more-info-script ha-service-control').waitFor();
      await send(null, { scriptFields: JSON.stringify({ message: [false, null, 0, { nested: 'text' }] }) });
      assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => {
        const data = el.data?.message;
        return data?.[0] === false && data[1] === null && data[2] === 0 && data[3]?.nested === 'text';
      }));
      assert.equal(calls.length, 0);
    });
    for (const [name, changes] of [['different user', { userId: 'other' }], ['different script', { entityId: unregistered }]]) {
      await open('Discard script fields for a ' + name, script, async ({ dialog, send, calls }) => {
        await dialog.locator('more-info-script ha-service-control').waitFor();
        await send(null, { scriptFields: JSON.stringify({ message: 'Welcome' }), ...changes });
        assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => el.data == null));
        assert.equal(calls.length, 0);
      });
    }
    await open('A delayed request never overwrites a script edit', script, async ({ dialog, send, calls }) => {
      const input = dialog.locator('more-info-script ha-selector-text input').first();
      await input.fill('Edited');
      await send(null, { scriptFields: JSON.stringify({ message: 'Welcome' }) });
      assert.ok(await input.inputValue() === 'Edited');
      assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => el.data == null));
      assert.equal(calls.length, 0);
    });
    for (const [name, invalid] of [
      ['oversize', { room: 'é'.repeat(8192) }],
      ['unpaired surrogate', { room: '\ud800' }],
      ['unsafe key', { room: { constructor: {} } }],
      ['too deep', { room: [[[[[[[[0]]]]]]]] }],
      ['too many values', { room: Array(512).fill(false) }],
      ['too many fields', Object.fromEntries(Array.from({ length: 64 }, (_, i) => ['field' + i, 0]))],
    ]) {
      await open('No partial script prefill for ' + name, script, async ({ dialog, send, calls }) => {
        await dialog.locator('more-info-script ha-service-control').waitFor();
        await send(null, { scriptFields: JSON.stringify({ message: 'Welcome', ...invalid }) });
        assert.ok(await dialog.locator('ha-more-info-info').evaluate(el => el.data == null));
        assert.equal(calls.length, 0);
      });
    }
    if (release === '2027.1') return; // January coverage here is for script fields.
    const editItem = 'ha-dropdown-item[value="toggle_edit"]';
    const done = 'ha-more-info-favorites ha-outlined-icon-button.button';
    for (const [id, kind] of editors) {
      await open('Admin edit opens without applying a favorite on ' + id, id, async ({ send, dialog, calls }) => {
        await dialog.locator(editItem).waitFor({ state: 'attached' });
        await dialog.evaluate(el => el.addEventListener('toggle-edit-mode', ev => { el.editRequest = ev.detail; }));
        await send(kind);
        await dialog.locator(done).last().waitFor();
        assert.equal(await dialog.evaluate(el => el.editRequest), true);
        assert.deepEqual(calls, []);
      });
    }
    await open('An editor already opened by the user stays open', 'light.desk', async ({ send, dialog, calls }) => {
      await dialog.locator(editItem).waitFor({ state: 'attached' });
      await dialog.evaluate(el => el._toggleInfoEditMode());
      await dialog.locator(done).last().waitFor();
      await dialog.evaluate(el => {
        el.addEventListener('toggle-edit-mode', () => { el.toggledAgain = true; });
        el._toggleInfoEditMode = () => { el.toggledAgain = true; };
      });
      await send('edit_colors');
      assert.equal(await dialog.evaluate(el => el._infoEditMode && !el.toggledAgain), true);
      assert.deepEqual(calls, []);
    });
    await open('A user entering edit mode while the registry loads keeps it on', 'light.desk', async ({ send, dialog, page, calls }) => {
      await dialog.locator(editItem).waitFor({ state: 'attached' });
      await dialog.evaluate(el => {
        el.saved = el._entry;
        el._entry = undefined;
        el.addEventListener('toggle-edit-mode', () => { el.requested = true; });
      });
      await send('edit_colors');
      await dialog.evaluate(el => el._toggleInfoEditMode());
      await page.waitForFunction(() => document.querySelector('home-assistant').shadowRoot.querySelector('ha-more-info-dialog')._infoEditMode);
      await dialog.evaluate(el => { el._entry = el.saved; });
      await dialog.locator(done).last().waitFor();
      assert.equal(await dialog.evaluate(el => el._infoEditMode && !el.requested), true);
      assert.deepEqual(calls, []);
    });
    for (const reason of ['member', 'missing opener', 'wrong editor', 'missing menu action', 'missing registry entry']) {
      await open('No edit for ' + reason, 'light.desk', async ({ send, dialog, calls }) => {
        await dialog.locator('more-info-light').waitFor();
        if (reason !== 'member') await dialog.locator(editItem).waitFor({ state: 'attached' });
        if (reason === 'missing registry entry') await dialog.evaluate(el => { el._entry = null; });
        if (reason === 'missing opener') await dialog.evaluate(el => { el._handleToggleInfoEditModeEvent = undefined; });
        if (reason === 'missing menu action') await dialog.locator(editItem).evaluate(el => el.remove());
        await dialog.evaluate(el => el.addEventListener('toggle-edit-mode', () => { el.requested = true; }));
        await send(reason === 'wrong editor' ? 'edit_presets' : 'edit_colors');
        assert.equal(await dialog.evaluate(el => !!el.requested), false);
        assert.equal(await dialog.evaluate(el => el._infoEditMode), false);
        assert.deepEqual(calls, []);
      }, { admin: reason !== 'member' });
    }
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
    await open('Mapping waits for HA at startup and opens only once', vacuum, async ({ send, dialog, back }) => {
      await dialog.locator('ha-more-info-view-vacuum-segment-mapping').waitFor();
      await back();
      await dialog.locator('ha-more-info-view-vacuum-clean-areas').waitFor();
      await back();
      await dialog.locator('more-info-vacuum').waitFor();
      await send('segment_mapping');
      assert.equal(await dialog.evaluate(el => el._childViewStack.length), 0);
    }, { early: true });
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
  }
}
