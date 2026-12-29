import { test, expect, vi } from 'vitest';
import { buildGpt, FakeRockUsbDevice } from '@glassworks/rockusb/fakes';
import { RockUsbDevice, WebUsbRockUsb } from '@glassworks/rockusb';
import { checks, commands, androidResults, layoutResults, report } from './recipes.mjs';
import { readsOnly } from '../../tools/remote-bench/device-policy.mjs';
import { Panel, AdbAuthTimeout } from '@glassworks/adb';
import { FEL_FILTER, FelDevice } from '@glassworks/fel';
import { catalogScripts, validateScripts } from './frames.mjs';
import { newDevice, script, fromFragment } from './new-device.mjs';
import { readLayout, android, inspectDevice, runPath, listen } from './read.mjs';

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

vi.mock('@glassworks/adb', async (original) => ({ ...(await original()), loadOrCreateAdbKey: async () => ({}) }));

const device = {
  vendorId: 0x1234,
  productId: 0xab,
  configurations: [
    { interfaces: [{ alternates: [{ interfaceClass: 255, interfaceSubclass: 66, interfaceProtocol: 1 }] }] },
  ],
};

test('new device runs only the displayed reads, releases ADB and summarizes known fields', async () => {
  const values = [
    '10',
    '29',
    'rk3399',
    'arm64-v8a,armeabi-v7a,private-detail',
    'Physical size: 1920x1080\r\nOverride size: 960x540',
    'feature:android.hardware.touchscreen\nfeature:android.hardware.sensor.light\nfeature:private-detail',
  ];
  const run = vi.fn(async () => ({ code: 0, out: values.shift() + '\n' }));
  const close = vi.fn();
  const connect = vi.spyOn(Panel, 'connect').mockResolvedValueOnce({ run, close });
  try {
    const rows = await inspectDevice(newDevice, device, true);
    expect(connect).toHaveBeenCalledWith({}, device, { authMs: 15000 });
    expect(close).toHaveBeenCalledOnce();
    const executed = run.mock.calls.map(([cmd]) => cmd);
    expect(readsOnly('adb', executed)).toBe(true);
    expect(executed.map((cmd) => 'adb shell ' + cmd).join('\n')).toBe(commands(newDevice));
    expect(rows).toEqual([
      ['USB vendor/product', '1234:00ab'],
      ['ADB', 'Connected'],
      ['Android', '10'],
      ['Android API', '29'],
      ['Platform', 'rk3399'],
      ['CPU architectures', 'arm64-v8a, armeabi-v7a'],
      ['Screen', '1920x1080'],
      ['Features reported by Android', 'Touch, Ambient light'],
    ]);
  } finally {
    connect.mockRestore();
  }
});

test('USB evidence survives missing authorization, busy devices and interrupted Android reads', async () => {
  const connect = vi.spyOn(Panel, 'connect').mockRejectedValueOnce(new AdbAuthTimeout());
  try {
    expect(await inspectDevice(newDevice, { ...device, opened: true }, true)).toContainEqual(['ADB', 'Busy']);
    expect(connect).not.toHaveBeenCalled();
    expect(await inspectDevice(newDevice, device, true)).toEqual([
      ['USB vendor/product', '1234:00ab'],
      ['ADB', 'Authorization timed out'],
    ]);
    const run = vi.fn().mockResolvedValueOnce({ code: 0, out: '11' }).mockRejectedValueOnce(Error('private-detail'));
    const rows = await android(newDevice, { run });
    expect(rows[0]).toEqual(['Android', '11']);
    expect(rows.slice(1).every(([, v]) => v === 'Read unavailable')).toBe(true);
    const invalid = androidResults(
      newDevice,
      newDevice.commands.map(() => 'private-detail'),
    );
    expect(invalid.every(([, v]) => v === 'Read, not recognized')).toBe(true);
  } finally {
    connect.mockRestore();
  }
});

test('the checked Android device can receive one explicit reboot request, never a replacement device', async () => {
  const panel = {
    run: vi.fn(async () => ({ out: '10', code: 0 })),
    close: vi.fn(async () => {}),
    rebootToBootloader: vi.fn(),
  };
  const connect = vi.spyOn(Panel, 'connect').mockResolvedValue(panel);
  const check = script({ steps: ['port'], modeSwitch: 'fastboot' });
  const usb = { requestDevice: vi.fn(async () => device), getDevices: vi.fn(async () => [device]) };
  vi.stubGlobal('navigator', { usb });
  try {
    expect(fromFragment(check.fragment).modeSwitch).toBe('fastboot');
    expect((await runPath(newDevice, 'usb', true)).restart).toBeUndefined();
    expect((await runPath(check, 'usb', false)).restart).toBeUndefined();
    const first = await runPath(check, 'usb', true);
    usb.getDevices.mockResolvedValueOnce([{ ...device }]);
    await expect(first.restart()).rejects.toThrow(/changed/);
    await expect(first.restart()).rejects.toThrow(/Already/);
    const second = await runPath(check, 'usb', true);
    expect(panel.rebootToBootloader).not.toHaveBeenCalled();
    await second.restart();
    await expect(second.restart()).rejects.toThrow(/Already/);
    expect(panel.rebootToBootloader).toHaveBeenCalledOnce();
    await expect(runPath(check, 'fel')).rejects.toThrow(/Not in/);
  } finally {
    connect.mockRestore();
    vi.unstubAllGlobals();
  }
});

test('serial receives only, omits log content and always releases the port', async () => {
  const port = {
    readable: new ReadableStream({
      start(controller) {
        controller.enqueue(new TextEncoder().encode('U-Boot private-detail\nLinux version private-detail'));
        controller.close();
      },
    }),
    open: vi.fn(),
    close: vi.fn(),
    get writable() {
      throw Error('must never send');
    },
  };
  await expect(listen(port, 123)).rejects.toThrow();
  expect(port.open).not.toHaveBeenCalled();
  expect(await listen(port, 1500000)).toEqual([
    ['Serial speed', '1500000'],
    ['Serial', 'U-Boot, Linux version'],
  ]);
  expect(port.readable.locked).toBe(false);
  expect(port.close).toHaveBeenCalledOnce();
});

test('FEL and RockUSB use only the selected protocol, with no reset on a read', async () => {
  const check = script({ steps: ['fel', 'rockusb'] });
  const rock = { vendorId: 0x2207, usbVersionSubminor: 1, configurations: [] };
  const chip = new FakeRockUsbDevice({
    chipInfo: new Uint8Array([57, 57, 51, 51, ...Array(12).fill(0)]),
    totalSectors: 8388608,
  });
  const open = vi.spyOn(WebUsbRockUsb, 'open').mockResolvedValue(chip);
  const fel = { version: vi.fn(async () => ({ signature: 'AWUSBFEX', socId: 0x1234 })), close: vi.fn() };
  const fromDevice = vi.spyOn(FelDevice, 'fromDevice').mockResolvedValue(fel);
  const requestDevice = vi
    .fn()
    .mockResolvedValueOnce({ ...rock, usbVersionSubminor: 0 })
    .mockResolvedValueOnce(rock)
    .mockResolvedValueOnce(rock)
    .mockResolvedValueOnce(FEL_FILTER);
  vi.stubGlobal('navigator', { usb: { requestDevice } });
  try {
    await expect(runPath(check, 'rockusb')).rejects.toThrow(/mode/);
    expect(open).not.toHaveBeenCalled();
    expect(await runPath(check, 'rockusb')).toEqual({
      rows: [
        ['Rockchip type', '3399'],
        ['Storage', '4096 MiB'],
      ],
    });
    expect(chip.resetLog).toEqual([]);
    await expect(runPath(check, 'fel')).rejects.toThrow(/mode/);
    expect(fromDevice).not.toHaveBeenCalled();
    expect(await runPath(check, 'fel')).toEqual({ rows: [['Allwinner chip type', '0x1234']] });
    expect(fel.close).toHaveBeenCalledOnce();
  } finally {
    open.mockRestore();
    fromDevice.mockRestore();
    vi.unstubAllGlobals();
  }
});

test('recognized versions and platforms stay distinct from absent or unknown values', () => {
  const check = script({ steps: ['adb-version', 'adb-platform', 'adb-features'] });
  for (const version of ['9', '10.1', '12.0.1']) {
    const rows = androidResults(check, [version, '30', 'mt8168', 'arm64-v8a', 'feature:android.hardware.wifi']);
    expect(rows[0][1]).toBe(version);
    expect(rows[2][1]).toBe('mt8168');
    expect(rows[4][1]).toBe('None of the checked features');
  }
  for (const name of ['kona', 'ums9230', 'sp9863a', 'ceres']) {
    const rows = androidResults(check, ['10.1.1.1', undefined, name]);
    expect(rows[0][1]).toBe('Read, not recognized');
    expect(rows[1][1]).toBe('Read unavailable');
    expect(rows[2][1]).toBe(name);
  }
});

test('an unknown step cannot hide supported scripts in an older Worker', () => {
  const scripts = [
    { title: 'Unsupported', steps: ['future-step'] },
    { title: 'Supported', steps: ['usb'] },
  ];
  expect(() => validateScripts(scripts)).toThrow();
  const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
  try {
    expect(catalogScripts('example', 'Example', scripts).map((item) => item.title)).toEqual(['Supported']);
    expect(warn).toHaveBeenCalledOnce();
  } finally {
    warn.mockRestore();
  }
});

test('the extended owner check performs the disclosed Android reads and discards private output', async () => {
  const check = script({
    steps: ['adb-version', 'adb-platform', 'adb-boot', 'adb-policy', 'adb-apps', 'adb-sensors', 'adb-partitions'],
  });
  const outputs = new Map([
    ['getprop ro.build.version.release', '11'],
    ['getprop ro.build.version.sdk', '30'],
    ['getprop ro.board.platform', 'mt8168'],
    ['getprop ro.product.cpu.abilist', 'arm64-v8a'],
    ['getprop ro.boot.verifiedbootstate', 'green'],
    ['getprop ro.boot.flash.locked', '1'],
    ['getprop ro.adb.secure', '1'],
    ['getprop ro.build.fingerprint', 'example/display/tablet:11/RQ1/42:user/release-keys'],
    ['dumpsys device_policy', 'Device Owner:\n  admin=ComponentInfo{com.ecoflow.owner/.Admin}\n  name=private-detail'],
    ['pm list packages -3', 'package:com.example.private\npackage:com.ecoflow.app'],
    [
      'dumpsys sensorservice',
      'Sensor List:\n type: android.sensor.light(5)\n android.sensor.proximity\n android.sensor.relative_humidity\nRecent Sensor events:\n android.sensor.ambient_temperature private-detail',
    ],
    ['ls -l /dev/block/by-name', 'lrwxrwxrwx boot_a -> /dev/private-detail\nlrwxrwxrwx vendor -> /dev/private-detail'],
  ]);
  const run = vi.fn(async (cmd) => ({ code: 0, out: outputs.get(cmd) }));
  const rows = await android(check, { run });
  expect(run.mock.calls.map(([cmd]) => cmd)).toEqual([...outputs.keys()]);
  expect(readsOnly('adb', check.commands)).toBe(true);
  expect(rows.slice(4).map(([, value]) => value)).toEqual([
    'green',
    'Yes',
    'Yes',
    'example/display/tablet:11/RQ1/42:user/release-keys',
    'EcoFlow package listed',
    '2 listed including 1 EcoFlow',
    'Relative humidity, Proximity, Ambient light',
    'boot_a, vendor',
  ]);
  expect(report(check, rows, 'Browser')).not.toContain('private');
  expect(
    androidResults(
      check,
      check.commands.map(() => 'Permission Denial: private-detail'),
    ).every(([, v]) => v === 'Read, not recognized'),
  ).toBe(true);
});
