import { describe, expect, it } from 'vitest';
import { javaVersion } from '../src/doctor.ts';
import { about, glassworksApps, ready } from '../src/panel.ts';
import { entry, type Check } from '../src/submit.ts';

const check: Check = {
  passed: true, id: 'doorbell', name: 'Doorbell', version: '1.2.0', publisher: 'Ada', key: 'aa bb', fingerprint: '3f2a 91c0', apiVersion: 1, minApp: '1.2.0', minSdk: 26, abis: [], uses: ['speaker'],
};
const listing = { description: 'Rings.', category: 'doorbell', license: 'MIT', source: 'https://github.com/ada/doorbell-shard' };
const gwp = { url: 'https://x', sha256: 'ab', size: 1 };

describe('the tools around a shard', () => {
  it('reads what java and adb say', () => {
    expect(javaVersion('openjdk version "17.0.21" 2026-10-15')).toBe(17);
    expect(javaVersion('java version "1.8.0_402"')).toBe(8);
    expect(javaVersion('')).toBe(0);
    expect(ready('List of devices attached\nPANEL-1\tdevice\nPANEL-2\tunauthorized\n192.0.2.7:5555\tdevice\n')).toEqual(['PANEL-1', '192.0.2.7:5555']);
    expect(glassworksApps('package:dev.glassworks.generic_android\npackage:dev.glassworksx.y\n')).toEqual(['dev.glassworks.generic_android']);
  });

  it("knows a shard's lines in the panel's log", () => {
    expect(about('I Glassworks.Shards: Shard doorbell started', 'doorbell')).toBe(true);
    expect(about('W Glassworks.Shards: refused shard doorbell: too new', 'doorbell')).toBe(true);
    expect(about('I Glassworks.Shards: Shard doorbell2 started', 'doorbell')).toBe(false);
    expect(about('I doorbell: hello', 'doorbell')).toBe(false);
  });

  it('makes an entry from the package and the listing', () => {
    expect(entry(check, listing, gwp)).toMatchObject({ id: 'doorbell', version: '1.2.0', key: '3f2a 91c0', publicKey: 'aa bb', uses: ['speaker'], requires: [], gwp });
  });

  it("won't submit a listing nobody filled in", () => {
    for (const bad of [{ description: 'One or two sentences on what it does.' }, { description: 'x'.repeat(201) }, { category: 'fun' }, { license: '' }, { source: 'https://github.com/you/x' }, { source: 'http://example.com' }]) {
      expect(() => entry(check, { ...listing, ...bad }, gwp), JSON.stringify(bad)).toThrow(/listing\.json/);
    }
  });
});
