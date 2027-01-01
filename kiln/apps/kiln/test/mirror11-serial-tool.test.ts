// @vitest-environment jsdom
// The lululemon Mirror 1.1's serial tool (frames/lululemon-mirror-1.1/tools/uart-booti-test.html), its real page and script
// over a simulated U-Boot. A Mirror whose storage doesn't fit the system that starts asks for recovery again about 20
// seconds after every start, so clearing that request must leave it at `u-boot=>`, where Kiln's Undo takes over.
import { readFileSync } from 'node:fs';
import { afterEach, expect, it, vi } from 'vitest';
import { WebSerialUbootLoader } from '../../../../frames/lululemon-mirror-1.1/installer/src/usb';

const PAGE = readFileSync(`${process.cwd()}/../../../frames/lululemon-mirror-1.1/tools/uart-booti-test.html`, 'utf8');
const enc = new TextEncoder();
const REQUEST = [enc.encode('boot-recovery'), enc.encode('recovery\n--prompt_and_wipe_data\n')] as const;
const MISC_LBA = 0x48000;

/** U-Boot 2019 at its prompt, as far as the tool and Kiln's Connect use it, over a serial port that can be opened again. */
class Uboot {
  misc = new Uint8Array(4096).fill(0x5a, 0x800);
  readonly ram = new Map<number, number>();
  readonly commands: string[] = [];
  opened = 0;
  private line = '';
  private out?: ReadableStreamDefaultController<Uint8Array>;
  readable: ReadableStream<Uint8Array> | null = null;
  writable: WritableStream<Uint8Array> | null = null;

  constructor() { this.request(); }
  request() { this.misc.set(REQUEST[0]); this.misc.set(REQUEST[1], 64); }
  /** What `printenv` answers. */
  env = '';

  async open() {
    this.opened++;
    this.readable = new ReadableStream({ start: (c) => { this.out = c; } });
    this.writable = new WritableStream({ write: (b) => { for (const c of new TextDecoder().decode(b)) this.key(c); } });
  }
  async setSignals() {}
  async close() { this.readable = this.writable = null; }

  private key(c: string) {
    if (c !== '\r') { this.line += c; return; }
    const line = this.line;
    this.line = '';
    if (line) this.commands.push(line);
    this.out!.enqueue(enc.encode(`${line}\r\n${this.run(line)}u-boot=> `));
  }

  private run(line: string): string {
    const [cmd, ...a] = line.split(' ');
    const n = a.map((x) => Number.parseInt(x, 16));
    const at = (i: number) => this.ram.get(i) ?? 0;
    if (line === 'mmc dev 2') return 'switch to partitions #0, OK\r\nmmc2(part 0) is current device\r\n';
    if (cmd === 'mmc' && (a[0] === 'read' || a[0] === 'write')) {
      const [, ram, lba, count] = n as [number, number, number, number];
      for (let i = 0; i < count * 512; i++) {
        const disk = (lba - MISC_LBA) * 512 + i;
        if (a[0] === 'read') this.ram.set(ram + i, this.misc[disk]!); else this.misc[disk] = at(ram + i);
      }
      return `\r\nMMC ${a[0]}: dev # 2, block # ${lba}, count ${count} ... ${count} blocks ${a[0] === 'read' ? 'read' : 'written'}: OK\r\n`;
    }
    if (cmd === 'mw.b') { for (let i = 0; i < n[2]!; i++) this.ram.set(n[0]! + i, n[1]!); return ''; }
    if (cmd === 'cmp.b') {
      for (let i = 0; i < n[2]!; i++) if (at(n[0]! + i) !== at(n[1]! + i)) return `byte at 0x${(n[0]! + i).toString(16)} differs\r\n`;
      return `Total of ${n[2]} byte(s) were the same\r\n`;
    }
    if (cmd === 'md.b') {
      let out = '';
      for (let i = 0; i < n[1]!; i += 16) {
        const row = Array.from({ length: 16 }, (_, k) => at(n[0]! + i + k));
        out += `${(n[0]! + i).toString(16)}: ${row.map((b) => b.toString(16).padStart(2, '0')).join(' ')}    ${row.map((b) => (b >= 32 && b < 127 ? String.fromCharCode(b) : '.')).join('')}\r\n`;
      }
      return out;
    }
    if (cmd === 'printenv') return this.env;
    // any start: Android can't open its storage and asks for recovery again
    if (/^(boot|run|reset)/.test(line)) { this.request(); return ''; }
    return '';
  }
}

const $ = (id: string) => document.getElementById(id)!;
const click = (id: string) => { ($(id) as HTMLButtonElement).click(); };
const free = (id: string) => vi.waitFor(() => { expect(($(id) as HTMLButtonElement).disabled).toBe(false); }, { timeout: 15_000, interval: 20 });

afterEach(() => { vi.unstubAllGlobals(); });

/** The real page and its script, over `uboot`. */
function open(uboot: Uboot) {
  Object.defineProperty(navigator, 'serial', { configurable: true, value: { requestPort: async () => uboot } });
  const page = new DOMParser().parseFromString(PAGE, 'text/html');
  const scripts = [...page.querySelectorAll('script')];
  expect(scripts).toHaveLength(1);
  scripts[0]!.remove();
  document.replaceChild(document.importNode(page.documentElement, true), document.documentElement);
  new Function(scripts[0]!.textContent)();
  ($('paceInput') as HTMLInputElement).value = '1';
}
const term = () => $('term').textContent!;
async function type(cmd: string) {
  ($('manualCmd') as HTMLInputElement).value = cmd;
  click('btnSendManual');
  await free('btnSendManual');
}

it('clears a waiting request, stays at u-boot=>, says what comes next, and Kiln connects from there', async () => {
  const uboot = new Uboot();
  open(uboot);
  click('btnConnect'); await free('btnCatch');
  click('btnCatch'); await free('btnCheckMisc');
  click('btnCheckMisc'); await free('btnClearMisc');
  expect($('miscPill').textContent).toBe('boot-recovery found in misc');
  expect($('btnClearMisc').textContent).not.toMatch(/boot stock/i);
  click('btnClearMisc');
  await vi.waitFor(() => { expect($('miscPill').textContent).toBe('BCB cleared & verified'); }, { timeout: 15_000 });
  await free('btnDisconnect');

  expect(uboot.commands.filter((c) => /^(boot|run|reset|go)/.test(c))).toEqual([]);
  expect(uboot.misc.subarray(0, 0x400).every((b) => b === 0)).toBe(true);
  expect(uboot.misc.subarray(0x800).every((b) => b === 0x5a)).toBe(true);
  expect($('miscNext').textContent).toMatch(/don.t unplug/i);
  expect($('miscNext').textContent).toMatch(/Disconnect.*Undo in Kiln/s);

  click('btnDisconnect'); await free('btnConnect');
  // Kiln's own Connect, on the same port: no need to power the Mirror on again
  const loader = await WebSerialUbootLoader.request();
  const log: string[] = [];
  loader.log = (l) => log.push(l);
  await (loader as unknown as { ensurePrompt(): Promise<void> }).ensurePrompt();
  expect(log).toEqual([]); // it never had to ask for the Mirror to be switched on
  expect(uboot.misc[0]).toBe(0);
  await loader.close();
}, 60_000);

it('with no request waiting, the Clear button stays locked and nothing is written', async () => {
  const uboot = new Uboot();
  uboot.misc.fill(0, 0, 0x400);
  const before = uboot.misc.slice();
  open(uboot);
  click('btnConnect'); await free('btnCheckMisc');
  click('btnCheckMisc');
  await vi.waitFor(() => { expect($('miscPill').textContent).toBe('No boot-recovery BCB'); }, { timeout: 15_000 });
  await free('btnCheckMisc');
  expect(($('btnClearMisc') as HTMLButtonElement).disabled).toBe(true);
  $('btnClearMisc').dispatchEvent(new Event('click')); // even past the lock
  await new Promise((r) => setTimeout(r, 200));
  expect(uboot.commands.filter((c) => /^(mw|mmc write)/.test(c))).toEqual([]);
  expect(uboot.misc).toEqual(before);
}, 60_000);

// The tool only recognizes boot-recovery, so the by-hand guide has people look at the command bytes themselves.
it('another request isn\'t recognized, but its bytes show where docs/restore-mirror-1.1.md says to look', async () => {
  const guide = readFileSync(`${process.cwd()}/../../../docs/restore-mirror-1.1.md`, 'utf8');
  expect(guide).toMatch(/find `md\.b 0x43000000 0x100` and the two lines under it that start with `43000000:` and `43000010:`/);
  const shown = async (command: string) => {
    const uboot = new Uboot();
    uboot.misc.fill(0, 0, 0x400);
    uboot.misc.set(enc.encode(command));
    open(uboot);
    click('btnConnect'); await free('btnCheckMisc');
    click('btnCheckMisc');
    await vi.waitFor(() => { expect($('miscPill').textContent).toBe('No boot-recovery BCB'); }, { timeout: 15_000 });
    await free('btnCheckMisc');
    const lines = term().split(/\r?\n/);
    const at = lines.findIndex((l) => l.endsWith('md.b 0x43000000 0x100'));
    expect(at).toBeGreaterThan(-1);
    const two = lines.slice(at + 1, at + 3);
    expect(two.map((l) => l.slice(0, 9))).toEqual(['43000000:', '43000010:']);
    return two.flatMap((l) => l.slice(10).split(/ {2,}/)[0]!.split(' '));
  };
  expect(await shown('')).toEqual(Array.from({ length: 32 }, () => '00'));
  expect((await shown('bootonce-bootloader')).some((b) => b !== '00')).toBe(true);
}, 60_000);

it('a request that is gone by the time Clear is clicked: it looks again and writes nothing', async () => {
  const uboot = new Uboot();
  open(uboot);
  click('btnConnect'); await free('btnCheckMisc');
  click('btnCheckMisc'); await free('btnClearMisc');
  uboot.misc.fill(0, 0, 0x400);
  const before = uboot.misc.slice();
  click('btnClearMisc');
  await vi.waitFor(() => { expect($('miscPill').textContent).toBe('Clear failed'); }, { timeout: 15_000 });
  expect(uboot.commands.filter((c) => /^(mw|mmc write)/.test(c))).toEqual([]);
  expect(uboot.misc).toEqual(before);
}, 60_000);

it('the command box sends only commands that read', async () => {
  const uboot = new Uboot();
  open(uboot);
  click('btnConnect'); await free('btnSendManual');
  const refused = [
    'mmc erase 0x48000 2', 'env save', 'saveenv', 'mmc write 0x43000000 0x48000 2', 'mmc  write 0x43000000 0x48000 2', 'mmc\twrite 0x43000000 0x48000 2',
    'mw.b 0x43000000 0 0x400', 'run bootcmd', 'boot', 'reset', 'setenv bootcmd x', 'env default -a', 'fastboot usb 0', 'ums 0 mmc 2', 'mmc dev 2 1',
    'mmc hwpartition', 'mmc bootbus 2 0 0 0', 'mmc partconf 2 0 1 0', 'printenv; mmc erase 0 1', 'printenv && saveenv', 'printenv || saveenv', 'printenv | saveenv', 'printenv ${x}', 'printenvx',
    'mm.b 0x43000000', 'nm 0x43000000', 'cp.b 0x1 0x2 0x3', 'fdt set / x y', 'help; saveenv', 'MMC ERASE 0 1', 'go 0x43000000',
  ];
  for (const cmd of refused) {
    await type(cmd);
    expect(term().split('\n').at(-2), cmd).toMatch(/only takes commands that read/);
  }
  expect(uboot.commands).toEqual([]);
  const read = ['printenv', 'printenv serial#', 'bdinfo', 'version', 'help mmc', 'mmc part', 'mmc dev 2', 'mmc info', 'mmc read 0x43000000 0x48000 5', 'md.b 0x43000000 0x100', 'cmp.b 0x43000000 0x43010000 0x400', 'fdt print /chosen'];
  for (const cmd of [...read, '  mmc   part ']) await type(cmd);
  expect(uboot.commands).toEqual([...read, 'mmc part']);
}, 60_000);

it('a Bluetooth address that isn\'t one never reaches U-Boot, where it would be part of a setenv', async () => {
  const uboot = new Uboot();
  open(uboot);
  click('btnConnect'); await free('btnCatch');
  const vbmeta = new Uint8Array(256);
  vbmeta.set(enc.encode('AVB0'));
  Object.defineProperty($('vbmetaFile'), 'files', { value: [{ arrayBuffer: async () => vbmeta.buffer }] });
  $('vbmetaFile').dispatchEvent(new Event('change'));
  await free('btnRun');
  ($('btmacInput') as HTMLInputElement).value = "x'; mmc erase 0 1; '";
  click('btnRun');
  await vi.waitFor(() => { expect(term()).toContain('Nothing was sent.'); });
  await free('btnRun');
  expect(uboot.commands).toEqual([]);
}, 60_000);

it('the sanitized log has no address, Wi-Fi name, password or serial number, and keeps the rest', async () => {
  let saved = '';
  vi.stubGlobal('Blob', class { constructor(parts: string[]) { saved = parts.join(''); } });
  URL.createObjectURL = () => 'blob:x';
  URL.revokeObjectURL = () => {};
  const uboot = new Uboot();
  const secret = [
    '00:00:5e:00:53:01', '00-00-5E-00-53-02', '00:00:5e:ff:fe:00:53:03', '192.0.2.17', '2001:db8::17', '2001:db8:0:1:2:3:4:5', 'fe80::1',
    'Example Home', "Bob's Example", 'example-net', 'Example Guest', 'example-secret', 'EXAMPLE123', 'EXAMPLE456', 'EXAMPLE789', '00000000-0000-4000-8000-000000000001',
  ];
  uboot.env = [
    'ethaddr=00:00:5e:00:53:01', 'btaddr 00-00-5E-00-53-02: up', 'eui 00:00:5e:ff:fe:00:53:03', 'ipaddr=192.0.2.17', 'wlan0: inet6 2001:db8::17/64 scope global',
    'route 2001:db8:0:1:2:3:4:5 dev wlan0', 'from fe80::1%wlan0', 'wpa_supplicant: Trying to associate with SSID "Example Home"', "wlan0: Trying to associate (SSID='Bob's Example' freq=2412 MHz)",
    'essid:example-net', 'WifiConfig mSsid=Example Guest, security=2', 'psk=example-secret', 'androidboot.serialno=EXAMPLE123 init=/init', 'serial#=EXAMPLE123', 'usb 1-1: SerialNumber: EXAMPLE456', 'Serial Number = EXAMPLE789', 'guid 00000000-0000-4000-8000-000000000001',
    'processid 42 done at 12:34:56', 'android::base::Init ok', 'bootcmd=boota mmc2', 'mmc2(part 0) is current device', '43000000: 62 6f 6f 74 2d 72 65 63 6f 76 65 72 79 00 00 00    boot-recovery...', 'Linux version 5.4.47',
  ].join('\r\n') + '\r\n';
  open(uboot);
  click('btnConnect'); await free('btnSendManual');
  await type('printenv');
  click('btnSaveSan');
  for (const s of secret) expect(saved.toLowerCase(), s).not.toContain(s.toLowerCase());
  for (const s of ['ethaddr=[', 'processid 42 done at 12:34:56', 'android::base::Init ok', 'bootcmd=boota mmc2', '62 6f 6f 74 2d 72 65 63 6f 76 65 72 79 00 00 00    boot-recovery...', 'Linux version 5.4.47', 'init=/init']) expect(saved, s).toContain(s);
}, 60_000);
