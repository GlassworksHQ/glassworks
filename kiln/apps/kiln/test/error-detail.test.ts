import { describe, expect, it } from 'vitest';
import { BackupIntegrityError, BackupRefused, backupId } from '@glassworks/kiln-core';
import { errorDetail } from '../src/report/errorDetail';
import { rememberUsb } from '../../../packages/usbContext';

describe('the error in a stopped count', () => {
  it.each([
    'the copy to the device stopped at 44%: its USB connection or adb restarted. Try again',
    "getvar:partition-size:boot: unexpected reply 'WHAT'",
    'USB write failed (stall)',
    'USB read timed out after 10 s',
    'FEL: unexpected USB status (no AWUS).',
    'Copy A read back differs from the temporary loader at byte 0x3188. Copy B is still the stock loader: Try again.',
    'HTTP 502 https://github.com/GlassworksHQ/glassworks/releases/download/v1.3.0/app.apk',
    'Download https://kiln.glassworks.dev/file failed SHA-256 ' + 'ab'.repeat(32),
    'U-Boot 2017.09 (Dec 09 2024) 4.5.3 opcode 0x17, 33554432 bytes',
    'An unknown kind of failure: ' + 'aB9+'.repeat(28),
  ])('keeps %s', (text) => expect(errorDetail(text)).toBe(text));

  it.each(['', 'restore-'])('removes in-place backup keys with the %s prefix even before a device connects', prefix => {
    const key = ['fixture', 'part', prefix + 'cd'.repeat(32)].join('-');
    expect(errorDetail('backup ' + key + ' lost restore/system', { backupCheck: true }))
      .toBe('backup <backup> lost restore/system');
  });

  it('cleans saved backup identifiers from install failures anywhere in the cause chain', () => {
    const key = 'test-panel-20261202-090000-2';
    const integrity = new BackupIntegrityError('backup ' + key + ' lost boot');
    expect(errorDetail(new Error('install stopped', { cause: integrity })))
      .toBe('Error: install stopped → BackupIntegrityError: backup <backup> lost boot');
    expect(errorDetail(new BackupRefused('cannot read ' + key + '.zip'))).toBe('Error: cannot read <backup>');
    // the copy of a loader: two of them must read the same, or every stop would be a message of its own
    const loader = backupId('test-panel-loader') + '-' + crypto.randomUUID();
    expect(errorDetail(new BackupIntegrityError('backup ' + loader + ' lost uboot'))).toBe('BackupIntegrityError: backup <backup> lost uboot');
  });

  it('bounds work on long backup errors and never trims a known value in the middle', () => {
    const input = 'x-'.repeat(50000);
    const start = performance.now();
    expect(errorDetail(input, { backupCheck: true })).toBe(input.slice(0, 600));
    expect(performance.now() - start).toBeLessThan(300);
    const id = 'test-key-'.repeat(502);
    expect(errorDetail('backup ' + id + ' lost boot', { backupNames: [id] })).toBe('backup <backup> lost boot');
  });

  it('keeps both original errors and USB facts, without serials, translated copy or stacks', () => {
    const serial = ['fake', 'test'].join('-');
    const usb = { vendorId: 0x2207, productId: 0x330d, usbVersionMajor: 2, usbVersionMinor: 0, usbVersionSubminor: 1, serialNumber: serial };
    const inner = new DOMException('A transfer error has occurred.', 'NetworkError');
    rememberUsb(inner, usb as USBDevice, 'transferIn');
    const error = new Error('USB ' + serial + ' disconnected', { cause: inner });
    expect(errorDetail(error)).toBe('Error: USB <serial> disconnected → NetworkError: A transfer error has occurred. · transferIn · USB 2207:330d bcdUSB 0x0201');
  });

  it('replaces known values and clear address and credential shapes without losing the surrounding text', () => {
    const mac = Array(6).fill('aa').join(':');
    const jwt = ['eyJfake', 'demo', 'example'].join('.');
    const input = 'adb 192.0.2.4:5555 ' + mac + ' [2001:db8::42] me@example.org https://example.org/api ' +
      'C:\\Users\\Example\\cache /home/example/file /Users/Example/app Bearer example ' + jwt;
    expect(errorDetail(input)).toBe('adb <address>:5555 <address> [<address>] <email> https://<address>/api ' +
      'C:\\Users\\<user>\\cache /home/<user>/file /Users/<user>/app Bearer <token> <token>');
    const values = { serial: 'example-panel', ssid: 'Demo Network', password: 'fake-pass', address: 'http://homeassistant.local:8123', token: 'example-token' };
    expect(errorDetail('Wi-Fi Demo Network (fake-pass) at http://homeassistant.local:8123, example-token, xexample-panely', values))
      .toBe('Wi-Fi <network> (<password>) at <address>, <token>, x<serial>y');
  });

  it('keeps USB identifiers and public download hosts while redacting IPv6 and private hosts', () => {
    expect(errorDetail('USB 2207:330d [2001:db8:0:0:0:0:0:1] [::1] [2001:db8::] name::value'))
      .toBe('USB 2207:330d [<address>] [<address>] [<address>] name::value');
    expect(errorDetail('https://objects.githubusercontent.com:443/file https://notgithub.com/file'))
      .toBe('https://objects.githubusercontent.com:443/file https://<address>/file');
  });

  it('keeps version numbers and hashes of release files', () => {
    const hash = 'c9'.repeat(32);
    expect(errorDetail('download mismatch ' + hash, { backupNames: ['example.zip'] })).toBe('download mismatch ' + hash);
    expect(errorDetail('mismatch ' + hash, { firmware: '4.5.80.7', bootloader: 'U-Boot 2017.09' }))
      .toBe('mismatch ' + hash + ' · firmware 4.5.80.7 · U-Boot 2017.09');
  });

  it('redacts before the cap, stops cycles and ignores a broken exception getter', () => {
    const e = new Error('x'.repeat(588) + 'example-panel-secret');
    e.cause = e;
    expect(errorDetail(e, { serial: 'example-panel-secret' })).not.toContain('example');
    expect(errorDetail(e, { serial: 'example-panel-secret' })!.length).toBeLessThanOrEqual(600);
    expect(errorDetail({ get message() { throw Error(); } })).toBeUndefined();
  });
});
