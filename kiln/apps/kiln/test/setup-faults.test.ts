// Every command, stream and reply of set-up over USB, cut one at a time (test/faults/setup.ts). Whatever happens, the
// screen has a way on, says it in words for people, and Done is only shown once the panel has everything.
import { KILN } from '@glassworks/frames/kiln';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { standardOf, standardOfDevice, type StandardFrame } from '../src/standard/frame';
import { registry } from '../src/wizard/registry';
import { device, installed, page, READS } from './faults/firstStart';
import { SETUP_FAULTS, SetupRun } from './faults/setup';

beforeEach(() => {
  vi.useFakeTimers();
  vi.spyOn(console, 'error').mockImplementation(() => {});
  // the real one keeps its own time
  vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms) => {
    const ac = new AbortController();
    setTimeout(() => { ac.abort(new DOMException('The operation timed out.', 'TimeoutError')); }, ms);
    return ac.signal;
  });
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

// Set-up reads a frame's steps and whether it has touch, and nothing else of it: one frame for each combination.
const frames = new Map<string, StandardFrame>();
for (const load of Object.values(KILN)) {
  const entry = await load();
  if (entry.kind === 'usb') continue;
  const f = entry.kind === 'wizard' ? standardOf(entry.frame) : standardOfDevice(entry.frame);
  const key = `${f.steps.join(' ')} touch=${f.touch}`;
  if (!frames.has(key)) frames.set(key, f);
}

for (const [key, frame] of frames) {
  for (const joined of [false, true]) {
    it(`${key}, ${joined ? 'changing Wi-Fi' : 'no Wi-Fi yet'}`, async () => {
      const clean = await new SetupRun(frame, { joined }).complete();
      const bad: string[] = [];
      for (const [i, name] of clean.trace.entries()) {
        for (const fault of SETUP_FAULTS) {
          // before set-up has taken any device, another panel of this model is simply the one it starts on
          if (/twin|nameless/.test(fault) && i < clean.trace.findIndex((n) => n.startsWith('adb pm path'))) continue;
          // a tab that starts over before anything was set up, or after Done, starts on any panel (after an install: below)
          if (fault === 'reload-twin' && (i < clean.underWay.from || i >= clean.underWay.to)) continue;
          try { await new SetupRun(frame, { joined, cut: { at: i + 1, fault } }).complete(); }
          catch (e) { bad.push(`${i + 1} ${name} [${fault}]: ${(e as Error).message}`); }
        }
      }
      expect(bad).toEqual([]);
    }, 60_000);
  }
}

it('the tab starts over at any second of the first start after an install, with another panel plugged in: Kiln asks', async () => {
  const bad: string[] = [];
  // the panel comes up after 10 s and takes its time; 400 s: the page that says the start took too long
  for (const at of [...Array(45).keys(), 400]) {
    const t = await installed();
    await vi.advanceTimersByTimeAsync(at * 500);
    if (at * 500 >= 10_000) t.usb.on = [device({ serial: 'first-panel', booted: false })];
    if (at === 400) await vi.advanceTimersByTimeAsync(400_000);
    t.s.close();
    const other = device({ serial: 'other-panel' });
    const s = page({ on: [other] });
    void s.route('resume');
    await vi.advanceTimersByTimeAsync(5000);
    if (s.store.state.samePanel !== 'unsure') bad.push(`${at / 2} s: not asked, on ${s.store.state.screen} ${s.store.state.setup.phase}`);
    if (other.asked.some((c) => !READS.test(c))) bad.push(`${at / 2} s: ${other.asked.join(', ')}`);
    s.close();
    registry.clear();
  }
  expect(bad).toEqual([]);
});
