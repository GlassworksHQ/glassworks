// Every test name includes its one-based position in the clean setup trace.
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { address, LanRun, type Cut } from './faults/lan';
import { CODE, fakePanel } from './faults/lanPanel';
import { LanSession } from '../src/lan/lanSession';
import { known } from './faults/known';

beforeEach(() => { vi.useFakeTimers(); });
afterEach(() => { vi.useRealTimers(); });

async function record() {
  vi.useFakeTimers();
  try {
    const clean = new LanRun();
    await clean.run();
    return clean;
  } finally { vi.useRealTimers(); }
}

const clean = await record();
it('LAN setup saves each choice once and ends pairing before Done', () => {
  expect(clean.saves).toEqual(['wifi.join', 'set_ha', 'sign-in', 'ha.set_dashboard', 'panes.set', 'set_radio', 'done']);
});

async function replay(cut: Cut) {
  const run = new LanRun(cut);
  await run.run();
  expect(run.hit).toBe(true);
  expect(run.trace.slice(0, cut.at)).toEqual(clean.trace.slice(0, cut.at));
  if (cut.fault !== 'lose reply') {
    expect(run.saves).toEqual(clean.saves.slice(0, clean.savedAt[cut.at - 1]));
    return run.reopen();
  }
  expect(run.saves).toEqual(clean.saves);
  if (run.reportedDisconnectFailure) throw new Error('reported a failed disconnect after pairing ended');
}

for (const [i, step] of clean.trace.entries()) {
  const at = i + 1;
  const last = clean.saves[clean.savedAt[i]! - 1];
  for (const fault of ['close tab', 'restart', 'change Wi-Fi'] as const) {
    const name = `LAN ${at} ${step} [${fault}]`;
    const run = () => replay({ at, fault });
    if (last === 'ha.set_dashboard') known(`#5290 ${name}`, /^resume panes returned to ha without explanation$/, run);
    else if (last === 'panes.set') known(`#5290 ${name}`, /^resume radio returned to ha without explanation$/, run);
    else if (last === 'set_radio') known(`#5290 ${name}`, /^resume radio-next returned to ha without explanation$/, run);
    else it(name, run);
  }
  const name = `LAN ${at} ${step} [lose reply]`;
  const run = () => replay({ at, fault: 'lose reply' });
  const op = step.split(' / ')[1]!;
  if (op === 'POST /setup/done') {
    known(`#5291 ${name}`, /^reported a failed disconnect after pairing ended$/, run);
  } else if (clean.saves.includes(op)) {
    it(name, run);
  }
}

async function twoBrowsers(dropFirstSave = false) {
  const a = fakePanel({ online: true });
  const b = fakePanel({}, a.st);
  if (dropFirstSave) {
    a.deliver = op => {
      if (op !== 'set_ha') return true;
      a.deliver = () => true;
      return false;
    };
  }
  let newest = 0;
  function browser(panel: typeof a) {
    return new LanSession({
      ...panel,
      async openStream() {
        const stream = await panel.openStream();
        // LanSetup allows one unpaired reader. A new paired channel takes over
        // the single paired socket, leaving the previous browser's cookie valid.
        const mine = panel.paired ? ++newest : undefined;
        return {
          ...stream,
          async write(bytes) {
            if (mine && mine !== newest) throw new Error('channel replaced');
            await stream.write(bytes);
          },
        };
      },
    });
  }
  const first = browser(a);
  const second = browser(b);
  await first.start();
  await first.showCode();
  await first.enterCode(CODE);
  const saving = dropFirstSave ? first.saveHa(address) : undefined;
  await second.start();
  await vi.advanceTimersByTimeAsync(0);
  expect(second.state.view).toMatchObject({ at: 'pair', shown: false });
  expect(b.asked).toEqual(['state']);
  await second.showCode();
  await second.enterCode(CODE);
  expect(a.paired && b.paired).toBe(true);
  return { a, b, first, second, saving };
}

it('a second browser must pair separately and cannot end the first pairing', async () => {
  const { a, b, first, second } = await twoBrowsers();
  await second.finish();
  expect(b.paired).toBe(false);
  expect(a.paired).toBe(true);
  await first.saveHa('http://homeassistant.local:8123');
  expect(a.asked.filter(op => op === 'set_ha')).toHaveLength(1);
  expect(b.asked).not.toContain('set_ha');
  expect(first.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio' } });
  await first.finish();
  expect(a.paired).toBe(false);
});

it('#5289 a lost set_ha reply must not overwrite the other browser’s newer address', async () => {
  const { a, b, saving, first, second } = await twoBrowsers(true);
  expect(b.st.ha.url).toBe(address);
  const newer = 'http://homeassistant.local:8123';
  await second.saveHa(newer);
  expect(a.st.ha.url).toBe(newer);
  await vi.advanceTimersByTimeAsync(15_000);
  await saving;
  expect(b.st.ha.url).toBe(newer);
  expect(first.state.view).toMatchObject({ at: 'setup', setup: { phase: 'ha', error: expect.stringMatching(/Another device/) } });
});

it.each([
  ['http://HomeAssistant.local:80/', 'http://homeassistant.local'],
  ['https://HomeAssistant.local:443/', 'https://homeassistant.local'],
  ['http://HomeAssistant.local:8123/lovelace/0', 'http://homeassistant.local:8123'],
])('#5289 recognizes the saved origin after losing the reply to set_ha for %s', async (url, origin) => {
  const p = fakePanel({ online: true });
  p.paired = true;
  p.deliver = op => op !== 'set_ha' || p.asked.filter(name => name === op).length > 1;
  const page = new LanSession(p);
  await page.start();
  const saving = page.saveHa(url);
  await vi.advanceTimersByTimeAsync(15_000);
  await saving;
  expect(p.st.ha.url).toBe(origin);
  expect(p.asked.filter(op => op === 'set_ha')).toHaveLength(1);
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio' } });
});

it('#5289 recognizes Default and pane IDs in a different order after lost replies', async () => {
  const p = fakePanel({ online: true });
  p.paired = true;
  p.st.ha = { url: address, signedIn: true, dashboards: ['Default', 'Room'], dashboard: 'Room', engine: 'browser' };
  p.st.panes = ['assist', 'media'].map(id => ({ id, title: id, detail: '', on: false }));
  p.deliver = op => op === 'state' || p.asked.filter(name => name === op).length > 1;
  const page = new LanSession(p);
  await page.start();
  const dashboard = page.saveHa(address, 'Default', 'vitro');
  await vi.advanceTimersByTimeAsync(15_000);
  await dashboard;
  expect(p.st.ha).toMatchObject({ dashboard: 'Default', engine: 'vitro' });
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'panes' } });
  const panes = page.applyPanes(['media', 'assist']);
  await vi.advanceTimersByTimeAsync(35_000);
  await panes;
  expect(p.asked.filter(op => op !== 'state')).toEqual(['ha.set_dashboard', 'panes.set']);
  expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: 'radio' } });
});

for (const op of ['set_ha', 'ha.set_dashboard', 'panes.set', 'set_radio']) {
  for (const conflict of [false, true]) {
    it(`#5289 ${op} after timeout with ${conflict ? 'a competing change' : 'the old value'}`, async () => {
      const p = fakePanel({ online: true });
      p.paired = true;
      p.st.ha = { url: address, signedIn: true, dashboards: ['Default', 'Room'], dashboard: 'Default', engine: 'browser' };
      p.st.panes = ['assist', 'media'].map(id => ({ id, title: id, detail: '', on: false }));
      const before = structuredClone(p.st);
      const page = new LanSession(p);
      await page.start();
      if (op === 'panes.set') await page.panes();
      if (op === 'set_radio') await page.radio();
      p.deliver = request => {
        if (request !== op) return true;
        p.deliver = () => true;
        // The first write didn't stick. Someone else may change the same setting before reconnect.
        Object.assign(p.st, before);
        if (conflict) {
          if (op === 'set_ha') p.st.ha.url = 'http://homeassistant.local:8124'; // same host, different origin
          if (op === 'ha.set_dashboard') p.st.ha.engine = 'vitro';
          if (op === 'panes.set') p.st.panes![1]!.on = true;
          if (op === 'set_radio') p.st.radio.mode = 'thread';
        }
        return false;
      };
      const work = op === 'set_ha' ? page.saveHa('http://homeassistant.local:8123')
        : op === 'ha.set_dashboard' ? page.saveHa(address, 'Room', 'browser')
        : op === 'panes.set' ? page.applyPanes(['assist']) : page.applyRadio('zigbee_tcp');
      await vi.advanceTimersByTimeAsync(36_000);
      await work;
      expect(p.asked.filter(name => name === op)).toHaveLength(conflict ? 1 : 2);
      if (conflict) expect(page.state.view).toMatchObject({ at: 'setup', setup: { busy: false, error: expect.stringMatching(/Another device/) } });
      else expect(page.state.view).toMatchObject({ at: 'setup', setup: { phase: op === 'set_radio' ? 'radio-next' : op === 'panes.set' ? 'radio' : 'panes' } });
    });
  }
}
