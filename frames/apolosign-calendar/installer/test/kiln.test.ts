import { describe, expect, it } from 'vitest';
import { FakeAndroid, fakeGenericApk } from '@glassworks/generic-android-installer/fakes';
import { credits, identifyApolosign, installApolosign, planApolosign, undoApolosign } from '../src/index';
import { kilnFrame } from '../src/kiln';
import { kilnSim } from '../src/sim';

describe('apolosign-calendar installer', () => {
  it('declares empty credits and identifies without a brand picker', () => {
    expect(credits).toEqual({});
    const id = identifyApolosign();
    expect(id.pick).toBe(false);
    expect(id.tested).toBe(true);
    expect(id.model).toEqual({ name: 'Apolosign Digital Calendar', frame: 'apolosign-calendar' });
    expect(kilnFrame.id).toBe('apolosign-calendar');
    expect(kilnFrame.kind).toBe('usb');
  });

  it('plans, installs without reporting a camera grant, and undoes cleanly', async () => {
    const tablet = new FakeAndroid({
      manufacturer: 'Electron',
      model: 'Apolosign Calendar',
      release: '16',
      sdk: 36,
      abilist: 'arm64-v8a,armeabi-v7a,armeabi',
      hardware: 'rk30board',
    });
    const apk = fakeGenericApk();
    const plan = await planApolosign(tablet, apk);
    expect(plan.identified.model?.frame).toBe('apolosign-calendar');
    expect(plan.abi).toBe('arm64-v8a');

    const phases: string[] = [];
    const installed = await installApolosign(tablet, {
      apk,
      handoff: false,
      onPhase: (p) => {
        phases.push(p.step);
        if (p.step === 'granted') expect(p.grants.some((g) => g.what === 'camera')).toBe(false);
      },
    });
    expect(installed.plan.identified.model?.frame).toBe('apolosign-calendar');
    expect(installed.home.state).toBe('set');
    expect(installed.grants.some((g) => g.what === 'camera')).toBe(false);
    expect(phases).toContain('granted');

    const { removed } = await undoApolosign(tablet);
    expect(removed.map((a) => a.package)).toEqual(['dev.glassworks.generic_android']);
  });

  it('builds a simulated Apolosign calendar for Kiln demos', () => {
    const demo = kilnSim.demo('clean', { fast: true });
    expect(demo.usb.vendorId).toBe(0x2207);
    expect(demo.known).toBe(true);
    expect(kilnSim.panes?.some((p) => p.id === 'camera')).toBe(false);
  });
});
