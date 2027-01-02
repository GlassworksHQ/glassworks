// What a lost reply or a request that never left leaves behind, on a panel that behaves as the app does.
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { SetupState } from '@glassworks/setup-channel';
import { fakePanel } from './faults/lanPanel';
import { LanSession } from '../src/lan/lanSession';

const old = 'http://192.0.2.30:8123';
const found = 'http://192.0.2.20:8123';
const name = 'http://homeassistant.local:8123';

beforeEach(() => { vi.useFakeTimers(); });
afterEach(() => { vi.useRealTimers(); });

async function open(at?: 'panes' | 'radio', ha: Partial<SetupState['ha']> = {}) {
  const p = fakePanel({ online: true });
  p.paired = true;
  p.st.ha = { url: old, signedIn: true, dashboards: ['Default', 'Room', 'Weather'], dashboard: 'Default', engine: 'browser', ...ha };
  p.st.panes = [{ id: 'assist', title: 'Voice', detail: '', on: true }];
  const left: string[] = [];
  const page = new LanSession(Object.assign(p, { navigate: (path: string) => { left.push(path); } }));
  await page.start();
  if (at === 'panes') await page.panes();
  if (at === 'radio') await page.radio();
  /** Loses the next reply to `op`, once the panel has done what it asks; then `meanwhile`. */
  const lose = (op: string, meanwhile = () => {}) => {
    p.deliver = asked => {
      if (asked !== op) return true;
      p.deliver = () => true;
      meanwhile();
      return false;
    };
  };
  const settle = async (work: Promise<void>) => { await vi.advanceTimersByTimeAsync(60_000); await work; };
  const writes = (op: string) => p.asked.filter(o => o === op).length;
  /** Kiln didn't guess: the step is still there, says that the connection dropped, and shows what the panel has. */
  const asked = (phase: string, shows: object = {}) => {
    expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase, ...shows, error: expect.stringMatching(/^Check .+, then try again\. The connection dropped/) } });
    expect(page.state.view).not.toMatchObject({ setup: { busy: true } });
  };
  return { p, page, left, lose, settle, writes, asked };
}

// The panel's label can stay the same while its page changes (/lovelace/0 to /lovelace/1), so nothing is sent again by itself.
it.each([
  ['the same dashboard', 'Default', {}],
  ['another view of the same dashboard', 'Room', {}],
  ['a page of its own', 'Room', { dashboard: 'Custom' }],
  ['a dashboard picked meanwhile', 'Room', { dashboard: 'Weather' }],
])('a dashboard save that never left asks: %s', async (_, choice, ha) => {
  const { p, page, settle, writes, asked } = await open();
  p.unsent.set('ha.set_dashboard', () => { Object.assign(p.st.ha, ha); });
  await settle(page.saveHa(old, choice, 'browser'));
  expect(writes('ha.set_dashboard')).toBe(0);
  asked('ha', { ha: { dashboard: p.st.ha.dashboard } });
  await settle(page.saveHa(old, choice, 'browser'));
  expect([...p.answered]).toEqual(['dashboard']);
  expect(page.state.view).toMatchObject({ setup: { phase: 'panes' } });
});

it('a dropped dashboard save keeps the Panes switches that aren\'t saved yet', async () => {
  const { p, page, settle, asked } = await open();
  page.panesDraft = { assist: false };
  page.dashboardDraft = { dashboard: 'Room', engine: 'vitro' };
  p.unsent.set('ha.set_dashboard', () => {});
  await settle(page.saveHa(old, 'Room', 'vitro'));
  asked('ha');
  expect(page.dashboardDraft).toBeUndefined();
  expect(page.panesDraft).toEqual({ assist: false });
});

it('a dropped Panes choice keeps the dashboard choice that isn\'t saved yet', async () => {
  const { p, page, settle, asked } = await open('panes');
  page.dashboardDraft = { dashboard: 'Room', engine: 'vitro' };
  p.unsent.set('panes.change', () => {});
  await settle(page.applyPanes({ assist: false }));
  asked('panes');
  expect(page.dashboardDraft).toEqual({ dashboard: 'Room', engine: 'vitro' });
});

it.each(['lost', 'never sent'])('a Panes choice that was %s is asked for again, with the switches the panel has', async how => {
  const { p, page, lose, settle, writes, asked } = await open('panes');
  page.panesDraft = { assist: true };
  // someone else switched it, or the panel stored it and then failed: the switches alone don't say
  const meanwhile = () => { p.st.panes![0]!.on = false; p.answered.clear(); };
  if (how === 'lost') lose('panes.change', meanwhile); else p.unsent.set('panes.change', meanwhile);
  const fresh = page.fresh;
  await settle(page.applyPanes({ assist: true }));
  expect(writes('panes.change')).toBe(how === 'lost' ? 1 : 0);
  asked('panes', { panes: [{ id: 'assist', on: false }] });
  expect(page.panesDraft).toBeUndefined();
  expect(page.fresh).toBe(fresh + 1);
  await settle(page.applyPanes({ assist: false }));
  expect([...p.answered]).toEqual(['panes']);
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio' } });
});

it('switches that match after a lost reply don\'t count: storing Off can fail and leave the step open', async () => {
  const { p, page, lose, settle, asked } = await open('panes');
  lose('panes.change', () => { p.answered.clear(); });
  await settle(page.applyPanes({ assist: false }));
  asked('panes', { panes: [{ id: 'assist', on: false }] });
});

it('an unchanged Panes choice never turns off a radio that was switched on since', async () => {
  const { p, page, settle, writes, asked } = await open();
  p.st.panes = [{ id: 'radio', title: 'Radio', detail: '', on: false }];
  await page.panes();
  p.unsent.set('panes.change', () => { p.st.panes![0]!.on = true; });
  await settle(page.applyPanes({ assist: false }));
  expect(writes('panes.change')).toBe(0);
  asked('panes', { panes: [{ id: 'radio', on: true }] });
});

it('a radio mode the panel stored but couldn\'t apply is an error, also when the refusal is lost', async () => {
  const { p, page, lose, settle, writes } = await open('radio');
  p.radioError = 'error: zigbeed=stopped (wanted Zigbee coordinator)';
  lose('set_radio');
  await settle(page.applyRadio('zigbee_tcp'));
  const failed = { at: 'setup', setup: { phase: 'radio', busy: false, error: expect.stringContaining(p.radioError) } };
  expect(page.state.view).toMatchObject(failed);
  expect(writes('set_radio')).toBe(1);
  // Finish asks for it again, although the panel calls the stored mode answered. Lost once more, it isn't sent twice.
  lose('set_radio');
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject(failed);
  expect(writes('set_radio')).toBe(2);
  // Nor does a reload go on to the instructions.
  p.st.panes = undefined;
  p.st.ha = { url: old, signedIn: true };
  await page.start();
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio' } });
  p.radioError = undefined;
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio-next' } });
});

it.each([
  ['still applying', 'Zigbee coordinator: applying…'],
  ['the old mode\'s ok, not refreshed yet', 'ok Thread border router: running'],
  ['ok', 'ok Zigbee coordinator (TCP): listening'],
])('a radio request without an answer asks, whatever its status says: %s', async (_, status) => {
  const { p, page, lose, settle, writes, asked } = await open('radio');
  lose('set_radio', () => { p.st.radio.status = status; });
  await settle(page.applyRadio('zigbee_tcp'));
  asked('radio', { radio: { mode: 'zigbee_tcp' }, error: expect.stringContaining(status) });
  expect(writes('set_radio')).toBe(1);
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(2);
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio-next' } });
});

it('a reload goes on to the instructions only once the status is about the stored mode', async () => {
  const { p, page } = await open();
  p.st.panes = undefined;
  p.st.ha = { url: old, signedIn: true };
  Object.assign(p.st.radio, { mode: 'zigbee_tcp', answered: true, status: 'ok Thread border router: running' });
  await page.start();
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio' } });
  p.st.radio.status = 'ok Zigbee coordinator (TCP): listening';
  await page.start();
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio-next' } });
});

it('a radio choice that never left isn\'t sent by itself', async () => {
  const { p, page, settle, writes, asked } = await open('radio');
  p.unsent.set('set_radio', () => {});
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(0);
  asked('radio', { radio: { mode: 'off' } });
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio-next' } });
});

it.each([
  ['Turn off', 'off'],
  ['the role it had', 'thread'],
])('a refused mode the panel stored all the same can be left again: %s', async (_, then) => {
  const { p, page, settle } = await open('radio');
  Object.assign(p.st.radio, { mode: 'thread', answered: true, status: 'ok Thread border router: running' });
  p.st.radio.options.push({ id: 'thread', label: 'Thread border router', detail: '' });
  await settle(page.radio());
  p.radioError = 'error Zigbee coordinator (TCP): cpcd socket missing';
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', failed: 'zigbee_tcp', radio: { mode: 'zigbee_tcp' } } });
  p.radioError = undefined;
  await settle(page.applyRadio(then));
  expect(p.st.radio.mode).toBe(then);
});

it('after a dropped request too, a role somebody else picks meanwhile is shown, not asked back', async () => {
  const { p, page, lose, settle, writes } = await open('radio');
  lose('set_radio');
  await settle(page.applyRadio('zigbee_tcp'));
  // Away from the step, and back: it shows what the panel has.
  await settle(page.panes());
  await settle(page.radio());
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', radio: { mode: 'zigbee_tcp' } } });
  Object.assign(p.st.radio, { mode: 'thread', status: 'ok Thread border router: running' });
  p.push();
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(1);
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', radio: { mode: 'thread' } } });
});

it('a role that failed before opens as failed, and one without the radio\'s agent asks for nothing', async () => {
  const { p, page, settle, writes } = await open();
  const status = 'error Zigbee coordinator (TCP): cpcd socket missing';
  Object.assign(p.st.radio, { mode: 'zigbee_tcp', answered: true, status });
  await settle(page.radio());
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', failed: 'zigbee_tcp', error: status } });
  Object.assign(p.st.radio, { helper: false, status: 'Zigbee coordinator (TCP) needs the root helper (radio not installed); radio is Off.' });
  await settle(page.radio());
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio' } });
  expect(page.state.view).not.toMatchObject({ setup: { failed: expect.any(String) } });
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(0);
});

it('the radio\'s agent goes away while the page is open: Continue says what is left, and asks for nothing', async () => {
  const { p, page, settle, writes } = await open('radio');
  p.st.radio.helper = false;
  p.push();
  const before = page.fresh;
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(0);
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', radio: { helper: false }, note: expect.stringContaining('Not now') } });
  expect(page.fresh).toBe(before + 1); // the page starts over, on Not now
});

it('an agent that gave up and never answers Off ends the wait', async () => {
  const { p, page, settle, writes } = await open('radio');
  const status = 'error Zigbee coordinator (TCP): bridge stopped; stock Zigbee restored';
  Object.assign(p.st.radio, { mode: 'zigbee_tcp', answered: true, status });
  await settle(page.radio());
  p.radioError = status;
  await settle(page.applyRadio('off'));
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', busy: false, failed: 'off' } });
  expect(writes('set_radio')).toBeGreaterThan(3); // it looks every 3 s
  expect(writes('set_radio')).toBeLessThan(16);
});

it('a refused mode with Off standing in for it says what the panel says', async () => {
  const { p, page, lose, settle, writes } = await open('radio');
  const error = 'Zigbee coordinator needs the root helper (radio not installed); radio is Off.';
  lose('set_radio', () => { Object.assign(p.st.radio, { mode: 'off', answered: true, status: error }); });
  await settle(page.applyRadio('zigbee_tcp'));
  expect(writes('set_radio')).toBe(1);
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', error: expect.stringContaining(error) } });
});

// Android before 12 answers a name with an address, and someone else may have set that address: Kiln can't tell.
it.each([
  ['Android 12+, not saved', { url: found, discovered: found }, name, found],
  ['Android 12+, someone chose the address', { url: 'http://other.local:8123', discovered: found }, name, found],
  ['Android 12+, someone chose another address and nothing was found', { url: old, discovered: undefined }, name, 'http://192.0.2.40:8123'],
  ['before Android 12, saved', { url: old, discovered: found }, name, found],
  ['before Android 12, a trailing dot', { url: old, discovered: found }, 'http://homeassistant.local.:8123', found],
  ['before Android 12, an address found by hand', { url: old, discovered: undefined }, name, found],
])('.local after a lost reply on %s: says the address the panel has, and asks', async (_, ha, typed, now) => {
  const { p, page, lose, settle, writes, asked } = await open(undefined, { signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined, ...ha });
  lose('set_ha', () => { p.st.ha.url = now; });
  await settle(page.saveHa(typed));
  expect(writes('set_ha')).toBe(1);
  asked('ha', { ha: { url: now } });
  expect(page.state.view).toMatchObject({ setup: { error: expect.stringContaining(now) } });
  await settle(page.saveHa(typed));
  expect(page.state.view).toMatchObject({ setup: { phase: 'panes' } });
});

it('signed out, an address that never left isn\'t sent by itself', async () => {
  const { p, page, settle, writes, asked } = await open(undefined, { signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  p.unsent.set('set_ha', () => {});
  await settle(page.saveHa(found));
  expect(writes('set_ha')).toBe(0);
  asked('ha', { ha: { url: old } });
});

it('signed in, an address that never left isn\'t sent by itself either, and the form stays as it is', async () => {
  const { p, page, settle, writes, asked } = await open();
  p.unsent.set('set_ha', () => {}); // the view of the same dashboard may have changed: the panel doesn't say
  const fresh = page.fresh;
  await settle(page.saveHa(found));
  expect(writes('set_ha')).toBe(0);
  asked('ha', { ha: { url: old } });
  expect(page.fresh).toBe(fresh);
  await settle(page.saveHa(found));
  expect(page.state.view).toMatchObject({ setup: { phase: 'panes' } });
});

it.each(['lost', 'never sent'])('an address save that was %s doesn\'t replace someone\'s newer dashboard', async how => {
  const { p, page, lose, settle, writes } = await open();
  const theirs = () => { p.st.ha.url = old; p.st.ha.dashboard = 'Weather'; };
  if (how === 'lost') lose('set_ha', theirs); else p.unsent.set('set_ha', theirs);
  await settle(page.saveHa(found));
  expect(writes('set_ha')).toBe(how === 'lost' ? 1 : 0);
  expect(p.st.ha).toMatchObject({ url: old, dashboard: 'Weather' });
  expect(page.state.view).toMatchObject({ setup: { phase: 'ha', ha: { dashboard: 'Weather' }, error: expect.stringMatching(/^Check .+, then try again\. The connection dropped/) } });
});

it('a dashboard picked on the new address by someone else outlasts the rest of this save', async () => {
  const { p, page, lose, settle, writes } = await open(undefined, { engine: undefined });
  lose('set_ha', () => { p.st.ha.dashboard = 'Weather'; });
  await settle(page.saveHa(found, 'Room'));
  expect(writes('ha.set_dashboard')).toBe(0);
  expect(p.st.ha.dashboard).toBe('Weather');
  expect(page.state.view).toMatchObject({ setup: { phase: 'ha', error: expect.stringMatching(/^Check the dashboard.*picked another/) } });
});

it.each([false, true])('a sign-in skipped while it reconnects never writes its address (back on the step: %s)', async back => {
  const { p, page, left, writes } = await open(undefined, { url: old, signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  const openStream = p.openStream;
  let through = () => {};
  const held = new Promise<void>(resolve => { through = resolve; });
  p.openStream = async () => { await held; return openStream(); };
  p.unsent.set('set_ha', () => {});
  page.signIn(found);
  await vi.advanceTimersByTimeAsync(0);
  const skipped = page.skipHa('');
  await vi.advanceTimersByTimeAsync(0);
  if (back) await page.homeAssistant();
  through();
  await vi.advanceTimersByTimeAsync(60_000);
  await skipped;
  expect(writes('set_ha')).toBe(0);
  expect(p.st.ha.url).toBe(old);
  expect(left).toEqual([]);
  const { view } = page.state;
  expect(view).toMatchObject({ at: 'setup', setup: { phase: back ? 'ha' : 'panes' } });
  expect(view.at === 'setup' && 'error' in view.setup ? view.setup.error : undefined).toBeUndefined();
});

it('a skip that fails to save during a sign-in gives Sign in back', async () => {
  const { p, page, settle } = await open(undefined, { signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  p.unsent.set('set_ha', () => {});
  page.signIn(found);
  p.channelDead = true;
  await settle(page.skipHa(name));
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'ha', signingIn: false, busy: false, error: expect.any(String) } });
});
