import { test, expect, vi } from 'vitest';
import { buildGpt, FakeRockUsbDevice } from '@glassworks/rockusb/fakes';
import { RockUsbDevice } from '@glassworks/rockusb';
import { checks, commands, androidResults, layoutResults, report } from './recipes.mjs';
import { readLayout, android } from './read.mjs';

test('SONOFF reads the simulated stock table, only reports approved numeric fields and never writes', async () => {
  const partitions = [
    { name: 'ignored-owner-data', startLba: 1024, sectors: 4 },
    { name: 'userdata', startLba: 7981056, sectors: 6961119 },
  ];
  const usb = new FakeRockUsbDevice({
    gpt: buildGpt(partitions),
    totalSectors: 14942208,
    chipInfo: new Uint8Array([54, 50, 51, 51, ...Array(12).fill(0)]),
  });
  const device = new RockUsbDevice(usb);
  const writes = vi.spyOn(device, 'writeLba');
  const reads = vi.spyOn(device, 'readLba');
  const rows = await readLayout(device);
  expect(rows.slice(0, 4)).toEqual(layoutResults(partitions));
  expect(rows).toContainEqual(['Original size', 'Different']);
  expect(report(checks[0], rows, 'Browser')).not.toContain('ignored-owner-data');
  expect(writes).not.toHaveBeenCalled();
  expect(reads.mock.calls).toEqual([[0, 64]]);
  expect(usb.resetLog).toEqual([]);
});
test('missing, ambiguous or incompatible layouts fail closed', async () => {
  const u = { name: 'userdata', startLba: 10, sectors: 5 };
  expect(() => layoutResults([u, u])).toThrow();
  expect(() => layoutResults([])).toThrow();
  await expect(readLayout(new RockUsbDevice(new FakeRockUsbDevice()))).rejects.toThrow(/chip/);
});
test('Shelly preserves a partial result if ADB disappears and never reports exception text', async () => {
  const check = checks.find((c) => c.issue === 2291);
  const run = vi.fn().mockResolvedValueOnce({ code: 0, out: '0\n' }).mockRejectedValueOnce(Error('private output'));
  const rows = await android(check, { run });
  expect(rows).toEqual([
    ['Setup complete', 'No'],
    ['Provision package', 'Unknown'],
  ]);
  expect(run.mock.calls.map(([cmd]) => 'adb shell ' + cmd).join('\n')).toBe(commands(check));
  expect(report(check, rows, 'Browser')).not.toContain('private output');
});
test('manual output only becomes allowlisted values', () => {
  const check = checks.find((c) => c.issue === 2291);
  expect(androidResults(check, ['1', 'package:com.android.provision'])).toEqual([
    ['Setup complete', 'Yes'],
    ['Provision package', 'Found'],
  ]);
  expect(androidResults(checks[2], ['unknown data', 'no'])).toEqual([
    ['Android API', 'Unknown'],
    ['Startup complete', 'Unknown'],
  ]);
});
