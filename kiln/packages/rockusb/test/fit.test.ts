// SPDX-License-Identifier: MIT
import { describe, expect, it } from 'vitest';
import { inspectUbootFit, parseFdt, patchUbootReadLimit } from '../src/index.ts';
import { buildFdt, buildUbootFit } from './fakes.ts';

const B_LS_40 = 0x54000149;
const B_40 = 0x1400000a;
const NOP = 0xd503201f;
const word = (b: Uint8Array, off: number) => new DataView(b.buffer, b.byteOffset, b.byteLength).getUint32(off, true);

describe('parseFdt', () => {
  it('stops at a tree that is far larger, deeper or wordier than any device has', () => {
    const node = (name: string, children: object[] = [], props: { name: string; data: number[] }[] = []) => ({ name, props, children });
    const deep = (n: number, name: string): object => { let at = node(name); for (let i = 0; i < n; i++) at = node(name, [at]); return node('', [at]); };
    const made = (root: object) => buildFdt(root as Parameters<typeof buildFdt>[0]).buf;
    expect(() => parseFdt(made(deep(100, 'a')))).toThrow(/too deep/);
    expect(() => parseFdt(made(deep(20, 'a'.repeat(200))))).toThrow(/too deep/);
    expect(() => parseFdt(made(node('', [node('n'.repeat(300))])))).toThrow(/unterminated/);
    expect(() => parseFdt(made(node('', [], Array.from({ length: 70_000 }, () => ({ name: 'p', data: [] })))))).toThrow(/too many/);
    const large = new Uint8Array(20 << 20); large.set(made(node(''))); new DataView(large.buffer).setUint32(4, large.length, false);
    expect(() => parseFdt(large)).toThrow(/too large/);
    expect(parseFdt(made(deep(20, 'node'))).props).toEqual([]);
  });
  it('rejects names outside the strings block or missing their terminator', async () => {
    const { fit } = await buildUbootFit();
    const v = new DataView(fit.buffer, fit.byteOffset, fit.byteLength);
    const nameField = parseFdt(fit).props[0]!.dataOffset - 4;
    const size = v.getUint32(32);
    v.setUint32(nameField, size);
    expect(() => parseFdt(fit)).toThrow(/string/i);
    v.setUint32(nameField, size - 1);
    expect(() => parseFdt(fit)).toThrow(/name/i);
    fit[v.getUint32(12) + size - 1] = 65;
    expect(() => parseFdt(fit)).toThrow(/terminat/i);
  });

  it('requires the root node to close before FDT_END', async () => {
    const { fit } = await buildUbootFit();
    const v = new DataView(fit.buffer, fit.byteOffset, fit.byteLength);
    v.setUint32(v.getUint32(8) + v.getUint32(36) - 8, 9); // END in place of END_NODE
    expect(() => parseFdt(fit)).toThrow(/open node/i);
  });

  it('respects the declared structure size only for versions that carry it', async () => {
    const { fit } = await buildUbootFit();
    const original = parseFdt(fit);
    const v = new DataView(fit.buffer, fit.byteOffset, fit.byteLength);
    v.setUint32(36, v.getUint32(36) - 4);
    expect(() => parseFdt(fit)).toThrow(/truncated/);
    v.setUint32(20, 16);
    expect(parseFdt(fit)).toEqual(original);
  });

  it('walks the tree and records property paths and data offsets', async () => {
    const { fit } = await buildUbootFit();
    const { props } = parseFdt(fit);
    const names = props.filter((p) => p.path === '/images/uboot').map((p) => p.name);
    expect(names).toEqual(expect.arrayContaining(['data-position', 'data-size']));
    expect(props.some((p) => p.path === '/images/uboot/hash' && p.name === 'value' && p.length === 32)).toBe(true);
  });
});

describe('inspectUbootFit', () => {
  it.each(['data-position', 'data-size'])('requires a four-byte %s property', async (name) => {
    const { fit } = await buildUbootFit();
    const field = parseFdt(fit).props.find((p) => p.name === name)!;
    new DataView(fit.buffer, fit.byteOffset, fit.byteLength).setUint32(field.dataOffset - 8, 3);
    await expect(inspectUbootFit(fit)).rejects.toThrow(`${name} is 3 bytes, expected 4`);
  });

  it('verifies a sha256 FIT and returns the payload location and digest', async () => {
    const built = await buildUbootFit();
    const info = await inspectUbootFit(built.fit);
    expect(info.hashAlgo).toBe('sha256');
    expect(info.dataPosition).toBe(built.dataPosition);
    expect(info.dataSize).toBe(built.dataSize);
    expect(info.stockSha256).toMatch(/^[0-9a-f]{64}$/);
  });

  it('refuses a copy whose payload hash does not match hash/value', async () => {
    const built = await buildUbootFit({ corruptHash: true });
    await expect(inspectUbootFit(built.fit)).rejects.toThrow(/does not match/);
  });

  it('refuses a signed FIT (configuration signature value present)', async () => {
    const built = await buildUbootFit({ signed: true });
    await expect(inspectUbootFit(built.fit)).rejects.toThrow(/signed/);
    const named = await buildUbootFit({ signed: true, signatureName: 'signature1' });
    await expect(inspectUbootFit(named.fit)).rejects.toThrow(/signed/);
  });
});

describe('patchUbootReadLimit', () => {
  it('flips the read guard from b.ls to an unconditional branch and re-hashes', async () => {
    const built = await buildUbootFit();
    expect(word(built.fit, built.readGuardOffset!)).toBe(B_LS_40);

    const res = await patchUbootReadLimit(built.fit);
    expect(res.readGuardOffset).toBe(built.readGuardOffset);
    expect(res.autoLoaderOffset).toBeUndefined();
    expect(word(res.patched, res.readGuardOffset)).toBe(B_40);
    expect(res.patchedSha256).not.toBe(res.stockSha256);

    // the patched copy still verifies against its own (updated) hash
    await expect(inspectUbootFit(res.patched)).resolves.toBeTruthy();
  });

  it('patches the bytes it inspected, even if the caller changes its buffer meanwhile', async () => {
    const built = await buildUbootFit();
    const want = await patchUbootReadLimit(built.fit.slice());
    const pending = patchUbootReadLimit(built.fit);
    built.fit.fill(0); // while inspection awaits its digest
    const res = await pending;
    expect(Buffer.from(res.patched).equals(Buffer.from(want.patched))).toBe(true);
  });

  it('changes only the branch word and the 32-byte hash', async () => {
    const built = await buildUbootFit();
    const res = await patchUbootReadLimit(built.fit);
    const diffs: number[] = [];
    for (let i = 0; i < res.patched.length; i++) if (res.patched[i] !== built.fit[i]) diffs.push(i);
    const inBranch = diffs.filter((o) => o >= res.readGuardOffset && o < res.readGuardOffset + 4);
    const inHash = diffs.filter((o) => o >= built.hashValueOffset && o < built.hashValueOffset + 32);
    expect(inBranch.length + inHash.length).toBe(diffs.length);
    expect(inBranch.length).toBeGreaterThan(0);
  });

  it('with autoLoader, also nops out the BOOT_LOADER b.ne', async () => {
    const built = await buildUbootFit({ autoLoader: true });
    const res = await patchUbootReadLimit(built.fit, { autoLoader: true });
    expect(res.autoLoaderOffset).toBe(built.autoLoaderOffset);
    expect(word(res.patched, res.readGuardOffset)).toBe(B_40);
    expect(word(res.patched, res.autoLoaderOffset!)).toBe(NOP);
    await expect(inspectUbootFit(res.patched)).resolves.toBeTruthy();
  });

  it('refuses when the read guard is missing (zero matches)', async () => {
    const built = await buildUbootFit({ noGuard: true });
    await expect(patchUbootReadLimit(built.fit)).rejects.toThrow(/exactly one 32 MiB read-guard/);
  });

  it('refuses when the read guard appears more than once', async () => {
    const built = await buildUbootFit({ duplicateGuard: true });
    await expect(patchUbootReadLimit(built.fit)).rejects.toThrow(/found 2/);
  });

  it('refuses autoLoader when the BOOT_LOADER compare is missing', async () => {
    const built = await buildUbootFit(); // no autoLoader pattern in the payload
    await expect(patchUbootReadLimit(built.fit, { autoLoader: true })).rejects.toThrow(/BOOT_LOADER/);
  });

  it('does not touch the original buffer', async () => {
    const built = await buildUbootFit();
    const before = built.fit.slice();
    await patchUbootReadLimit(built.fit);
    expect(built.fit).toEqual(before);
  });
});
