// SPDX-License-Identifier: MIT
import { describe, expect, it } from 'vitest';
import { findPartition, parseGpt } from '../src/index.ts';
import { buildGpt } from './fakes.ts';

const PARTS = [
  { name: 'uboot', startLba: 0x4000, sectors: 0x2000 },
  { name: 'trust', startLba: 0x6000, sectors: 0x2000 },
  { name: 'boot', startLba: 0xc800, sectors: 0x14000 },
  { name: 'super', startLba: 0x4d7000, sectors: 0x614000 },
];

describe('parseGpt', () => {
  it('can parse the same Node Buffer twice without changing the header', () => {
    const bytes = buildGpt(PARTS);
    const buffer = Buffer.from(bytes);
    const first = parseGpt(buffer);
    expect(buffer.equals(bytes)).toBe(true);
    expect(parseGpt(buffer)).toEqual(first);
  });

  it('reads the signature, header fields and every entry', () => {
    const gpt = parseGpt(buildGpt(PARTS));
    expect(gpt.header.entrySize).toBe(128);
    expect(gpt.header.partitionEntryLba).toBe(2);
    expect(gpt.partitions.map((p) => p.name)).toEqual(['uboot', 'trust', 'boot', 'super']);
  });

  it('computes start, end, sectors and byte size from the entry LBAs', () => {
    const { partitions } = parseGpt(buildGpt(PARTS));
    const boot = findPartition(partitions, 'boot')!;
    expect(boot.startLba).toBe(0xc800);
    expect(boot.endLba).toBe(0xc800 + 0x14000 - 1);
    expect(boot.sectors).toBe(0x14000);
    expect(boot.bytes).toBe(0x14000 * 512);
  });

  it('decodes UTF-16LE names and trims the padding', () => {
    const name = 'baseparameter-été-系统';
    const gpt = parseGpt(buildGpt([{ name, startLba: 10, sectors: 2 }]));
    expect(gpt.partitions[0]!.name).toBe(name);
  });

  it('findPartition returns undefined for a name that is not there', () => {
    const { partitions } = parseGpt(buildGpt(PARTS));
    expect(findPartition(partitions, 'nope')).toBeUndefined();
  });

  it('throws when the signature is not "EFI PART"', () => {
    const buf = buildGpt(PARTS);
    buf[512] = 0; // corrupt the header signature
    expect(() => parseGpt(buf)).toThrow(/EFI PART/);
  });

  it('throws when the buffer is too short for the entry array', () => {
    const buf = buildGpt(PARTS).subarray(0, 512 + 92); // header only
    expect(() => parseGpt(buf)).toThrow(/past the buffer/);
  });

  it('throws when the header CRC32 does not match', () => {
    const buf = buildGpt(PARTS);
    buf[512 + 8] = buf[512 + 8]! ^ 0x01; // flip a header byte without updating header CRC32
    expect(() => parseGpt(buf)).toThrow(/header CRC32 mismatch/);
  });

  it('throws when a partition entry is corrupted without updating the entry-array CRC32', () => {
    const buf = buildGpt(PARTS);
    // Flip a byte in the boot entry's start LBA while keeping start <= end.
    const bootEntryOff = 2 * 512 + 2 * 128;
    buf[bootEntryOff + 32] = buf[bootEntryOff + 32]! ^ 0x01;
    expect(() => parseGpt(buf)).toThrow(/partition entry array CRC32 mismatch/);
  });
});
