import { describe, expect, it } from 'vitest';
import { javaVersion } from '../src/doctor.ts';
import { about, glassworksApps, ready } from '../src/panel.ts';
import { deflateRawSync } from 'node:zlib';
import { facts, unzip } from '../src/package.ts';
import { difference, entry, type Check } from '../src/submit.ts';

const check: Check = {
  passed: true, id: 'doorbell', name: 'Doorbell', version: '1.2.0', publisher: 'Ada', key: 'aa bb', fingerprint: '3f2a 91c0', apiVersion: 1, minApp: '1.2.0', minSdk: 26, abis: [], uses: ['speaker'],
};
const listing = { description: 'Rings.', category: 'doorbell', license: 'MIT', source: 'https://github.com/ada/doorbell-shard' };
const gwp = { url: 'https://x', sha256: 'ab', size: 1 };

/** A zip of [files], deflated, as the build writes one. */
function zip(files: Record<string, string>): Buffer {
  const parts: Buffer[] = [];
  const list: Buffer[] = [];
  let at = 0;
  for (const [name, text] of Object.entries(files)) {
    const data = deflateRawSync(text);
    const head = Buffer.alloc(30);
    head.writeUInt32LE(0x04034b50, 0); head.writeUInt16LE(8, 8); head.writeUInt16LE(name.length, 26);
    const row = Buffer.alloc(46);
    row.writeUInt32LE(0x02014b50, 0); row.writeUInt16LE(8, 10); row.writeUInt32LE(data.length, 20); row.writeUInt16LE(name.length, 28); row.writeUInt32LE(at, 42);
    list.push(row, Buffer.from(name));
    parts.push(head, Buffer.from(name), data);
    at += 30 + name.length + data.length;
  }
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(Object.keys(files).length, 10); end.writeUInt32LE(at, 16);
  return Buffer.concat([...parts, ...list, end]);
}

describe('the tools around a shard', () => {
  it('reads what java and adb say', () => {
    expect(javaVersion('openjdk version "17.0.21" 2026-10-15')).toBe(17);
    expect(javaVersion('java version "1.8.0_402"')).toBe(8);
    expect(javaVersion('')).toBe(0);
    expect(ready('List of devices attached\nPANEL-1\tdevice\nPANEL-2\tunauthorized\n192.0.2.7:5555\tdevice\n')).toEqual(['PANEL-1', '192.0.2.7:5555']);
    expect(glassworksApps('package:dev.glassworks.generic_android\npackage:dev.glassworksx.y\npackage:com.example\n')).toEqual(['dev.glassworks.generic_android']);
    // The Aqara S1 Plus's app keeps its first id. The builds without shards aren't a choice.
    expect(glassworksApps('package:sh.edm.s1kiosk\npackage:dev.glassworks.generic_android.legacy\npackage:dev.glassworks.play\n')).toEqual(['sh.edm.s1kiosk']);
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

  it("won't submit a release that isn't this folder's shard", () => {
    const { passed: _, key, fingerprint: __, ...manifest } = check;
    const released = (changes: object = {}, signer = key) => zip({ 'icon.svg': '<svg/>', 'manifest.json': JSON.stringify({ format: 1, main: 'a.B', ...manifest, ...changes }), SIGNATURE: `GLASSWORKS-SHARD-SIGNATURE 1\nkey ${signer}\nend\n` });
    expect(facts(released()).key).toBe('aa bb');
    expect(difference(check, released())).toBeUndefined();
    expect(difference({ ...check, uses: ['network', 'speaker'] }, released({ uses: ['speaker', 'network'] }))).toBeUndefined();
    expect(difference(check, released({}, 'cc dd'))).toMatch(/another key/);
    expect(difference(check, released({ uses: [] }))).toMatch(/its uses is \[\], and this folder's is \["speaker"\]/);
    for (const broken of [Buffer.from('<html>'), Buffer.alloc(0), released().subarray(40), zip({ 'manifest.json': '{}' })]) expect(() => facts(broken)).toThrow(/isn't a shard package/);
    expect(() => unzip(zip({ big: 'x'.repeat(2_000_000) }), 'big')).toThrow(/isn't a shard package/);
  });

  it("won't submit a listing nobody filled in", () => {
    for (const bad of [{ description: 'One or two sentences on what it does.' }, { description: 'x'.repeat(201) }, { category: 'fun' }, { license: '' }, { source: 'https://github.com/you/x' }, { source: 'http://example.com' },
      { source: 'https://github.com/ada/bell.git' }, { source: 'https://github.com/ada/..' }, { homepage: 'example.com' }, { requires: ['camera'] }, { requires: ['mic'] },
      { requires: 'speaker' as unknown as string[] }]) {
      expect(() => entry(check, { ...listing, ...bad }, gwp), JSON.stringify(bad)).toThrow(/listing\.json/);
    }
  });
});
