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
  // Only the exact extra application is known. Missing saves, wrong values,
  // a different repeated request or a failure to finish still fail the test.
  const n = clean.savedAt[cut.at - 1]!;
  const duplicate = [...clean.saves];
  duplicate.splice(n, 0, clean.saves[n - 1]!);
  if (run.saves.join() === duplicate.join()) throw new Error('applied the unanswered save twice');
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
  } else if (['set_ha', 'ha.set_dashboard', 'panes.set', 'set_radio'].includes(op)) {
    known(`#5289 ${name}`, /^applied the unanswered save twice$/, run);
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

known('#5289 a lost set_ha reply must not overwrite the other browser’s newer address', /^stale retry overwrote address$/, async () => {
  const { a, b, saving, second } = await twoBrowsers(true);
  expect(b.st.ha.url).toBe(address);
  const newer = 'http://homeassistant.local:8123';
  await second.saveHa(newer);
  expect(a.st.ha.url).toBe(newer);
  await vi.advanceTimersByTimeAsync(15_000);
  await saving;
  if (b.st.ha.url === address && a.asked.filter(op => op === 'set_ha').length === 2) {
    throw new Error('stale retry overwrote address');
  }
  expect(b.st.ha.url).toBe(newer);
});
