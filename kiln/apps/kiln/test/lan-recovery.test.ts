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
  if (at) await page[at]();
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
  return { p, page, left, lose, settle, writes };
}

it.each(['dashboard', 'panes'] as const)('%s kept as they are, and the save never left: sent again, so the step is answered', async step => {
  const { p, page, settle } = await open(step === 'panes' ? 'panes' : undefined);
  p.unsent.set(step === 'panes' ? 'panes.set' : 'ha.set_dashboard', () => {});
  await settle(step === 'panes' ? page.applyPanes(['assist']) : page.saveHa(old, 'Default', 'browser'));
  expect([...p.answered]).toEqual([step]);
  expect(page.state.view).toMatchObject({ setup: { phase: step === 'panes' ? 'radio' : 'panes' } });
});

it('panes kept as they are, and the panel never got to the save: sent again', async () => {
  const { p, page, lose, settle } = await open('panes');
  lose('panes.set', () => { p.answered.clear(); });
  await settle(page.applyPanes(['assist']));
  expect([...p.answered]).toEqual(['panes']);
});

it('panes that someone else switched the same way meanwhile are still answered', async () => {
  const { p, page, settle } = await open('panes');
  p.unsent.set('panes.set', () => { p.st.panes![0]!.on = false; });
  await settle(page.applyPanes([]));
  expect([...p.answered]).toEqual(['panes']);
});

it('a radio mode the panel stored but couldn\'t apply is an error, also when the refusal is lost', async () => {
  const { p, page, lose, settle, writes } = await open('radio');
  p.radioError = 'error: zigbeed=stopped (wanted Zigbee coordinator)';
  lose('set_radio');
  await settle(page.applyRadio('zigbee_tcp'));
  const failed = { at: 'setup', setup: { phase: 'radio', busy: false, error: p.radioError } };
  expect(page.state.view).toMatchObject(failed);
  // The panel calls the stored mode answered. Finish asks for it again all the same.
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

it('waits for a radio that is still applying after a lost reply', async () => {
  const { p, page, lose, settle } = await open('radio');
  const error = 'error: otbr=stopped (wanted Zigbee coordinator)';
  lose('set_radio', () => {
    p.st.radio.status = 'Zigbee coordinator: applying…';
    setTimeout(() => { p.st.radio.status = error; }, 33_000);
  });
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', error } });
});

it('a refused mode with Off standing in for it is sent again for the panel\'s own answer', async () => {
  const { p, page, lose, settle } = await open('radio');
  const error = 'Zigbee coordinator needs the root helper (radio not installed); radio is Off.';
  lose('set_radio', () => { Object.assign(p.st.radio, { mode: 'off', answered: true, status: error }); p.radioError = error; });
  await settle(page.applyRadio('zigbee_tcp'));
  expect(page.state.view).toMatchObject({ setup: { phase: 'radio', error } });
});

it('.local on Android 12+: the found address was there before, so it doesn\'t prove the save', async () => {
  const { p, page, lose, settle, writes } = await open(undefined, { url: found, discovered: found, signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  lose('set_ha', () => { p.st.ha.url = found; }); // the save didn't stick
  await settle(page.saveHa(name));
  expect(writes('set_ha')).toBe(2);
  expect(p.st.ha.url).toBe(name);
});

it('.local on Android 12+: a panel that showed a name before never swaps it for an address', async () => {
  const { p, page, lose, settle, writes } = await open(undefined, { url: 'http://other.local:8123', discovered: found, signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  lose('set_ha', () => { p.st.ha.url = found; }); // someone else chose the address
  await settle(page.saveHa(name));
  expect(writes('set_ha')).toBe(1);
  expect(page.state.view).toMatchObject({ setup: { phase: 'ha', error: expect.stringMatching(/changed on the panel/) } });
});

it.each([
  ['a trailing dot', 'http://homeassistant.local.:8123', found],
  ['an address found by hand', name, undefined],
])('.local before Android 12 with %s is recognized after a lost reply', async (_, typed, discovered) => {
  const { p, page, lose, settle, writes } = await open(undefined, { url: old, discovered, signedIn: false, dashboards: undefined, dashboard: undefined, engine: undefined });
  p.substitute = found;
  lose('set_ha');
  await settle(page.saveHa(typed));
  expect(writes('set_ha')).toBe(1);
  expect(p.st.ha.url).toBe(found);
  expect(page.state.view).toMatchObject({ setup: { phase: 'panes' } });
});

it.each(['lost', 'never sent'])('an address save that was %s doesn\'t replace someone\'s newer dashboard', async how => {
  const { p, page, lose, settle, writes } = await open();
  const theirs = () => { p.st.ha.url = old; p.st.ha.dashboard = 'Weather'; };
  if (how === 'lost') lose('set_ha', theirs); else p.unsent.set('set_ha', theirs);
  await settle(page.saveHa(found));
  expect(writes('set_ha')).toBe(how === 'lost' ? 1 : 0);
  expect(p.st.ha).toMatchObject({ url: old, dashboard: 'Weather' });
  expect(page.state.view).toMatchObject({ setup: { phase: 'ha', ha: { dashboard: 'Weather' }, error: expect.stringMatching(/changed on the panel/) } });
});

it('a dashboard picked on the new address by someone else outlasts the rest of this save', async () => {
  const { p, page, lose, settle, writes } = await open(undefined, { engine: undefined });
  lose('set_ha', () => { p.st.ha.dashboard = 'Weather'; });
  await settle(page.saveHa(found, 'Room'));
  expect(writes('ha.set_dashboard')).toBe(0);
  expect(p.st.ha.dashboard).toBe('Weather');
  expect(page.state.view).toMatchObject({ setup: { phase: 'ha', error: expect.stringMatching(/changed on the panel/) } });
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
