// The registry lists every frame folder, loads each frame on the shared engine, and its ids and routes agree with the
// frames' own design data.
import { readdirSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { VTH_LAYOUT } from '@glassworks/dahua-vth5341g-installer';
import { X1I_LAYOUT } from '@glassworks/shelly-wall-display-x1i-installer';
import { X2I_LAYOUT } from '@glassworks/shelly-wall-display-x2i-installer';
import { XL_LAYOUT } from '@glassworks/shelly-wall-display-xl-installer';
import { LAYOUT as NSPANEL_120_LAYOUT } from '@glassworks/sonoff-nspanel-pro-120-installer';
import { GEN2_LAYOUT } from '@glassworks/sonoff-nspanel-pro-gen2-installer';
import { BACKUP_PREFIXES, ENGINE, FRAMES, INSTALLERS, LOADER_CHIPS, deriveClarity, detectFrameFromIdentity } from '../src/catalog';
import { KILN } from '../src/kiln';

const repo = join(import.meta.dirname, '../../..');

describe('the frames registry', () => {
  it('lists every frame folder', () => {
    const folders = readdirSync(join(repo, 'frames'), { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => d.name).sort();
    expect(FRAMES.map((f) => f.id).sort()).toEqual(folders);
  });

  it('loads every frame on the engine, and only those', async () => {
    expect(Object.keys(KILN).sort()).toEqual([...ENGINE].sort());
    for (const id of ENGINE) {
      const { kind, frame, sim } = await KILN[id]!();
      expect(frame.id).toBe(id);
      expect(['wizard', 'device', 'usb']).toContain(kind); // the install's kind: the page is the same for every frame
      expect(INSTALLERS[id]).not.toHaveProperty('page');
      expect(frame).not.toHaveProperty('sim');
      expect(sim).toBeTruthy();
      expect(INSTALLERS[id]!.route).toMatch(/^\/[a-z0-9.-]+$/);
    }
  });

  it('maps every recipe backup and in-place restore prefix to its catalog frame name', async () => {
    const expected: Record<string, string> = {};
    for (const id of ENGINE) {
      const name = FRAMES.find((f) => f.id === id)!.name;
      const loaded = await KILN[id]!();
      if (loaded.kind === 'wizard') {
        expected[loaded.frame.recipe.backup.idPrefix] = name;
      } else if (loaded.kind === 'device') {
        for (const r of loaded.frame.imageFlow.recipes) {
          if (r.mode === 'in-place') expected[r.id] = name;
        }
      }
    }
    expect(BACKUP_PREFIXES).toEqual(expected);
  });

  it('has the chips each RockUSB installer checks, for every one of them', () => {
    expect(LOADER_CHIPS).toEqual({
      'dahua-vth5341g': VTH_LAYOUT.chips, 'shelly-wall-display-x1i': X1I_LAYOUT.chips, 'shelly-wall-display-x2i': X2I_LAYOUT.chips,
      'shelly-wall-display-xl': XL_LAYOUT.chips, 'sonoff-nspanel-pro-120': NSPANEL_120_LAYOUT.chips, 'sonoff-nspanel-pro-gen2': GEN2_LAYOUT.chips,
    });
    const rockusb = Object.entries(INSTALLERS).filter(([, i]) => Object.values(i.flows ?? {}).some((f) => f.steps.some((s) => s.transport === 'rockusb'))).map(([id]) => id);
    expect(Object.keys(LOADER_CHIPS).sort()).toEqual(rockusb.sort());
  });

  it('gives each route to one frame', () => {
    const routes = Object.values(INSTALLERS).map((i) => i.route);
    expect(new Set(routes).size).toBe(routes.length);
  });

  it('deriveClarity preserves provisional, re-measure, and not-comparable states', () => {
    expect(deriveClarity({ schema: 'glassworks.perf-summary/3', clarity: 1, protocol_version: 1, measured_on: '2026-11-20', pages: {} }))
      .toMatchObject({ state: 'graded', provisional: true });
    expect(deriveClarity({ schema: 'glassworks.perf-summary/2', clarity: 1, protocol_version: 1, measured_on: '2026-11-20', pages: {} }))
      .toMatchObject({ state: 're-measure' });
    expect(deriveClarity({ schema: 'glassworks.perf-summary/3', clarity: 1, protocol_version: 1, measured_on: '2026-11-20', not_comparable: 'custom test', pages: {} }))
      .toMatchObject({ state: 'not-comparable', why: expect.stringMatching(/custom test/) });
  });

  it('recognizes a stock Shelly Wall Display X1i from ro.product.version before generic install', () => {
    expect(detectFrameFromIdentity({ hardware: 'rk30board', productVersion: 'shelly_x1i_1.0.0', packages: [] }))
      .toEqual({ id: 'shelly-wall-display-x1i', name: 'Shelly Wall Display X1i', route: '/shelly-wall-display-x1i', hasGlassworks: false });
    expect(detectFrameFromIdentity({ hardware: 'rk30board', productVersion: '', packages: [] })).toBeUndefined();
  });

  it('recognizes a stock Shelly Wall Display X2i from ro.hardware + ro.product.version before generic install', () => {
    expect(detectFrameFromIdentity({ hardware: 'rk30board', productVersion: 'shelly_x2_1.0.0', packages: [] }))
      .toEqual({ id: 'shelly-wall-display-x2i', name: 'Shelly Wall Display X2i', route: '/shelly-wall-display-x2i', hasGlassworks: false });
    expect(detectFrameFromIdentity({ hardware: 'mt6580', productVersion: 'shelly_x2_1.0.0', packages: [] })).toBeUndefined();
  });

  it('recognizes a stock SONOFF NSPanel Pro (Gen 2) from ro.product.version before generic install', () => {
    expect(detectFrameFromIdentity({ hardware: 'rk30board', productVersion: 'ns_relay_4.7.0', packages: [] }))
      .toEqual({ id: 'sonoff-nspanel-pro-gen2', name: 'SONOFF NSPanel Pro (Gen 2)', route: '/sonoff-nspanel-pro-gen2', hasGlassworks: false });
  });

  it('recognizes a Dahua VTH5341G-W by frame id or dedicated app package', () => {
    expect(detectFrameFromIdentity({ frameId: 'dahua-vth5341g' }))
      .toEqual({ id: 'dahua-vth5341g', name: 'Dahua VTH5341G-W', route: '/dahua-vth5341g', hasGlassworks: true });
    expect(detectFrameFromIdentity({ packages: ['dev.glassworks.dahua_vth5341g'] }))
      .toEqual({ id: 'dahua-vth5341g', name: 'Dahua VTH5341G-W', route: '/dahua-vth5341g', hasGlassworks: true });
  });
});
