// @vitest-environment jsdom
// The anonymous install counts, when Kiln checks which panel came back: a refused panel and a retry count nothing, and
// nothing that check reads (a serial, the other panel's frame) is in what is sent.
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { kilnFrame as frame } from '@glassworks/sonoff-nspanel-pro-gen2-installer/kiln';
import { forgetTries } from '../src/report/tries';
import { registry } from '../src/wizard/registry';
import { device, installed } from './faults/firstStart';

const A = 'serial-of-a', B = 'serial-of-b';
const send = vi.fn(async (_url: string, _init: RequestInit) => new Response(null, { status: 204 }));
const sent = () => send.mock.calls.map(([, init]) => JSON.parse(init.body as string) as Record<string, unknown>);
const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);

beforeEach(() => {
  vi.useFakeTimers();
  vi.spyOn(console, 'error').mockImplementation(() => {});
  localStorage.clear(); sessionStorage.clear(); send.mockClear(); forgetTries();
  vi.stubGlobal('location', { origin: 'https://kiln.glassworks.dev', search: '', pathname: '/' });
  vi.stubGlobal('fetch', send);
});
afterEach(() => { registry.clear(); vi.useRealTimers(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

/** Only the closed set of facts, all of them about the install that was started. */
function anonymous() {
  for (const x of sent()) {
    expect(Object.keys(x).filter((k) => !['frame', 'result', 'phase', 'reason', 'last', 'duration', 'firmware', 'build', 'android', 'try', 'system', 'step', 'kiln'].includes(k))).toEqual([]);
    expect(x.frame).toBe(frame.id);
    expect(JSON.stringify(x)).not.toMatch(/serial-of|aqara-s1-plus/);
  }
}

/** Panel A installed, on the App step, then unplugged. */
async function lost() {
  const t = await installed({ counted: true });
  await pass(16_000);
  const a = device({ serial: A });
  t.usb.on = [a];
  await pass(5000);
  expect(t.panel).toBe(a);
  a.epoch++; a.open = 0;
  return { t, a };
}

describe('the install counts', () => {
  it('another frame\'s panel that is refused counts nothing, dismissed or not; the install goes on being measured', async () => {
    const { t, a } = await lost();
    t.usb.on = [device({ serial: B, id: 'aqara-s1-plus' })];
    void t.s.installApp({ clock24: true, keyboard: false });
    await pass(3000);
    expect(t.s.store.state.wrongFrame).toMatchObject({ id: 'aqara-s1-plus' });
    t.s.dismissWrongFrame();
    await pass(1000);
    expect(t.s.store.state.screen).toBe('error');
    expect(sent()).toEqual([]);
    t.usb.on = [a];
    void t.s.route('resume');
    await pass(3000);
    expect(t.panel).toBe(a);
    expect(sent()).toEqual([]);
    t.s.close(); // the person leaves: that is the one thing to say about this install
    await pass(0);
    expect(sent()).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'leftFlow' })]);
    anonymous();
  });

  it.each([['other', B], ['unsure', undefined]] as const)('a panel of the same model that Kiln asks about (%s) counts nothing', async (ask, serial) => {
    const { t } = await lost();
    t.usb.on = [device({ serial })];
    void t.s.installApp({ clock24: true, keyboard: false });
    await pass(3000);
    expect(t.s.store.state.samePanel).toBe(ask);
    expect(sent()).toEqual([]);
    t.s.close(); // the person leaves at the question
    await pass(0);
    expect(sent()).toEqual([expect.objectContaining({ result: 'abandoned', reason: 'leftFlow' })]);
    anonymous();
  });

  it('a refused pick on the first start counts nothing', async () => {
    const t = await installed({ counted: true, on: [device({ serial: B })] });
    await pass(30_000);
    await t.pick(device({ id: 'aqara-s1-plus', serial: B }));
    expect(t.s.store.state.ask?.error).toBeTruthy();
    expect(sent()).toEqual([]);
  });

  it('a first start that took too long counts once, and only connecting again isn\'t another try', async () => {
    const t = await installed({ counted: true });
    const a = device({ serial: A, booted: false });
    t.usb.on = [a];
    await pass(7 * 60_000);
    expect(t.s.store.state.screen).toBe('error');
    expect(sent()).toEqual([expect.objectContaining({ result: 'failure', phase: 'startup', reason: 'startup' })]);
    a.booted = true;
    void t.s.route('resume');
    await pass(3000);
    t.s.answerSamePanel('same');
    await pass(3000);
    expect(t.panel).toBe(a);
    expect(sent()).toHaveLength(1); // connecting again is no try
    t.s.finish();
    t.s.close();
    await pass(0);
    expect(sent()).toHaveLength(1);
    anonymous();
  });

  it('an install that went on after a stop is counted when it finishes, as the next try', async () => {
    const t = await installed({ counted: true });
    const a = device({ serial: A, booted: false });
    t.usb.on = [a];
    await pass(7 * 60_000);
    a.booted = true;
    void t.s.route('resume');
    await pass(3000);
    t.s.answerSamePanel('same');
    await pass(3000);
    const inside = t.s as unknown as { getFlow: () => unknown };
    inside.getFlow = () => ({ setUpApp: async () => ({}) });
    void t.s.installApp({ clock24: true, keyboard: false });
    await pass(3000);
    expect(sent().map((x) => [x.result, x.try])).toEqual([['failure', 1], ['success', 2]]);
    anonymous();
  });
});
