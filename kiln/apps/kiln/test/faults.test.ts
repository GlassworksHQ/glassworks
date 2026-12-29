// A failure names the frame, flow, one-based step in the clean trace, command and cut.
// Rerun with vitest run test/faults.test.ts -t '<frame>' from kiln/apps/kiln.
// Register a new frame in KILN with its recipe and simulation. Its steps and Undo
// depths are discovered here. For a new transport, add a fixture below that records
// commands and keeps the panel's durable bytes across fresh sessions.
import { afterEach, beforeEach, describe, it, vi } from 'vitest';
import { KILN } from '@glassworks/frames/kiln';
import type { KilnFrame } from '@glassworks/kiln-core';
import { fastboot } from './faults/fastboot';
import { images } from './faults/images';
import { rockusb } from './faults/rockusb';
import { slots } from './faults/slots';
import { run, sweep } from './faults/wizard';
import type { Fixture } from './faults/panel';
import { check } from './faults/recorder';
import { apps } from './faults/android';

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'], now: new Date('2026-01-01T12:00:00Z') });
  const timer = globalThis.setTimeout;
  vi.spyOn(globalThis, 'setTimeout').mockImplementation(((fn: () => void, ms: number) => {
    const id = timer(fn, ms);
    if (ms <= 2000) queueMicrotask(() => vi.advanceTimersByTime(ms)); // FEL settling and Android polling
    return id;
  }) as typeof setTimeout);
  vi.spyOn(console, 'error').mockImplementation(() => {}); // Session.fail logs the simulated disconnect
});

afterEach(() => { vi.restoreAllMocks(); vi.useRealTimers(); });

async function fixture(frame: KilnFrame): Promise<Fixture> {
  if (!frame.usb) return fastboot(frame);
  if (frame.recipe.backup.restoreBoot) return slots();
  return rockusb(frame);
}

// Vitest inverts the result of it.fails. Only the exact known failure should pass.
function known(name: string, signature: RegExp, reproduce: () => Promise<unknown>) {
  it.fails(name, async () => {
    try { await reproduce(); }
    catch (e) {
      if (e instanceof Error && signature.test(e.message)) throw e;
      console.warn('Unexpected failure in', name, e);
    }
  });
}

for (const [id, load] of Object.entries(KILN)) {
  const entry = await load();
  it(`${id} Android install`, () => apps(entry, false));
  it(`${id} Android Undo`, () => apps(entry, true));
  if (entry.kind === 'device') {
    for (const recipe of entry.frame.imageFlow.recipes) {
      it(`${id} ${recipe.id} install`, () => images(entry, recipe, false), 30000);
      if (recipe.mode === 'in-place') {
        it(`${id} ${recipe.id} Undo`, () => images(entry, recipe, true), 30000);
        known(`${id} #5053 Undo waits for stock startup`, /Done without observed stock startup/, () => images(entry, recipe, true, true));
      }
    }
  }
  if (entry.kind !== 'wizard') continue;
  const { frame } = entry;
  describe(id, () => {
    it('install', async () => { await sweep(frame, await fixture(frame), 'install'); }, 30000);
    for (const depth of frame.wayBack?.depths ?? ['keep', 'factory'] as const) {
      it(`Undo ${depth}`, async () => {
        const device = await fixture(frame);
        const installed = await run(frame, device, 'install');
        await sweep(frame, device, depth, installed);
      }, 30000);
    }

    if (frame.recipe.backup.restoreBoot) {
      // Mirror 1.1 treats a failed send like a lost reply. Keep Undo shows Done
      // while the panel is still in the RAM helper and needs a manual restart.
      known('Undo keep, cable pulled before RAM helper reboot', /reboot \[before\]: success without restart/, async () => {
        const device = await fixture(frame);
        await sweep(frame, device, 'keep', await run(frame, device, 'install'), true);
      });
    }
    if (frame.wayBack?.wipe) {
      for (const retry of ['keep', 'install'] as const) {
        known(`#5189 refuses ${retry} after disconnect before factory restart`, /^settings erased$/, async () => {
          const device = await fixture(frame);
          const installed = await run(frame, device, 'install');
          const { trace, parts } = await run(frame, device, 'factory', installed);
          const at = trace.findIndex(s => s.name === 'reboot') + 1;
          await run(frame, device, 'factory', installed, { cut: { at, fault: 'before' }, trace, expected: parts }, retry);
        });
      }
    }
    if (id === 'shelly-wall-display-xl') {
      known('#5179 saves and verifies the loader checkpoint before changing Copy A', /^missing checkpoint$/, async () => {
        const clean = await run(frame, await fixture(frame), 'install');
        check(clean.checkpoint === true, 'missing checkpoint');
      });
    }
  });
}
