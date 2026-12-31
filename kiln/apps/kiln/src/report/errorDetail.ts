import { BackupIntegrityError, BackupRefused } from '@glassworks/kiln-core';
import { detailLimit } from '../../../../../gather/worker/public/install-stats.mjs';
import { usbContext } from '../../../../packages/usbContext';

export interface ErrorContext {
  connection?: unknown;
  serial?: string;
  otherSerials?: readonly (string | undefined)[];
  ssid?: string;
  password?: string;
  address?: string;
  token?: string;
  firmware?: string;
  bootloader?: string;
  backupCheck?: boolean;
  backupNames?: readonly (string | undefined)[];
}

const marker = (word: string) => '<' + word + '>';
const address = marker('address');

function publicHost(host: string) {
  const name = host.toLowerCase().replace(/:\d+$/, '');
  return /^[\w.-]+$/.test(name) && ['glassworks.dev', 'github.com', 'githubusercontent.com']
    .some(domain => name === domain || name.endsWith('.' + domain));
}

function redactIpv6(candidate: string) {
  if (candidate === '::' || !candidate.includes(':')) return candidate;
  const sides = candidate.split('::');
  const groups = sides.flatMap(side => side ? side.split(':') : []);
  if (groups.some(group => !group || group.length > 4)) return candidate;
  const valid = sides.length === 1 ? groups.length === 8 : sides.length === 2 && groups.length < 8;
  return valid ? address : candidate;
}

const hex = (id: number) => id.toString(16).padStart(4, '0');

function descriptor(d: USBDevice) {
  const { vendorId, productId, usbVersionMajor: major, usbVersionMinor: minor, usbVersionSubminor: sub } = d;
  const bcd = major === undefined ? '' : ' bcdUSB 0x' + hex((major << 8) | (minor << 4) | sub);
  return 'USB ' + hex(vendorId) + ':' + hex(productId) + bcd;
}

/** Only the original exception chain and facts available at the stop. Never serialize an error, stack, log or device. */
export function errorDetail(error: unknown, context: ErrorContext = {}): string | undefined {
  if (error == null) return;
  try {
    const chain: string[] = [];
    const facts = new Set<string>();
    let backupCheck = context.backupCheck;
    const serials = new Set([context.serial, ...(context.otherSerials ?? []), (context.connection as { serial?: string } | undefined)?.serial]);
    let device = usbContext(context.connection)?.device;
    serials.add(device?.serialNumber ?? undefined);
    const seen = new Set<unknown>();
    for (let e: unknown = error; e != null && !seen.has(e) && seen.size < 12;) {
      seen.add(e);
      if (typeof e !== 'object') { chain.push(String(e)); break; }
      if (e instanceof BackupIntegrityError || e instanceof BackupRefused) backupCheck = true;
      const usb = usbContext(e);
      if (usb) {
        device = usb.device;
        serials.add(device.serialNumber ?? undefined);
        if (usb.operation) facts.add(usb.operation);
      }
      const { name, message, cause, status, operation } = e as { name?: unknown; message?: string; cause?: unknown; status?: unknown; operation?: unknown };
      if (typeof message === 'string') chain.push((typeof name === 'string' ? name + ': ' : '') + message);
      if (typeof operation === 'string') facts.add(operation);
      if ((typeof status === 'string' || typeof status === 'number') && !message?.includes(String(status))) facts.add('status ' + status);
      e = cause;
    }
    if (!chain.length) return;
    if (device) facts.add(descriptor(device));
    if (context.firmware) facts.add('firmware ' + context.firmware);
    if (context.bootloader) facts.add(context.bootloader);
    const known: [string | undefined, string][] = [
      ...Array.from(serials, (s): [string | undefined, string] => [s, 'serial']),
      ...(context.backupNames ?? []).map((s): [string | undefined, string] => [s, 'backup']),
      [context.address, 'address'], [context.ssid, 'network'], [context.password, 'password'], [context.token, 'token'],
    ];
    let text = [chain.join(' → '), ...facts].join(' · ');
    for (const [value, word] of known.sort(([a], [b]) => (b?.length ?? 0) - (a?.length ?? 0))) {
      if (value) text = text.replaceAll(value, marker(word));
    }
    // Replace known values in full before bounding the work for shape checks, so a cut can't split a serial.
    text = text.slice(0, 4000);
    // In-place keys are <serial>-<digest> or <serial>-restore-<digest>. Other saved copies use a timestamp, a loader's with a UUID.
    if (backupCheck) text = text
      .replace(/(?<![\w.-])[\w.-]{1,256}-(?:restore-)?[\da-f]{64}\b/gi, marker('backup'))
      .replace(/(?<![\w.-])[\w.-]{1,128}-\d{8}-\d{6}(?:-[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}|-\d+|\b)(?:\.zip)?\b/g, marker('backup'))
      .replace(/\b[\da-f]{64}\b/gi, marker('digest'))
      .replace(/\b\d{4}-\d\d-\d\d[T_][\d:.-]+Z?\b/g, marker('date'));
    return text
      .replace(/\b([a-z][a-z0-9+.-]*:\/\/)([^/?#\s<>"']+)/gi, (_, scheme: string, host: string) =>
        scheme + (publicHost(host) ? host : address))
      .replace(/([\\/](?:Users|home)[\\/])[^\\/\r\n]+/gi, '$1' + marker('user'))
      .replace(/\b(Bearer\s+)[\w.~+/-]+=*/gi, '$1' + marker('token'))
      .replace(/\beyJ[\w-]+\.[\w-]+\.[\w-]+/g, marker('token'))
      .replace(/[\w.+-]{1,64}@[\w.-]+\.[\w-]+/g, marker('email'))
      .replace(/\b(?:[a-f\d][a-f\d][:-]){5}[a-f\d]{2}\b|\b[a-f\d]{4}\.[a-f\d]{4}\.[a-f\d]{4}\b/gi, address)
      .replace(/\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b/g, (ip, at: number, line: string) =>
        /(?:firmware|U-Boot|version)\s*$/i.test(line.slice(0, at)) || ip.split('.').some((n) => +n > 255) ? ip : address)
      .replace(/(?<![\w:])[\da-f:]{3,39}(?![\w:])/gi, redactIpv6)
      .slice(0, detailLimit);
  } catch {
    return undefined; // A broken exception getter must not affect the install or even cost a count.
  }
}
