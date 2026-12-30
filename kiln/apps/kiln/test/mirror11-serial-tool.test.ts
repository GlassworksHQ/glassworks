// @vitest-environment jsdom
// The lululemon Mirror 1.1's serial tool (frames/lululemon-mirror-1.1/tools/uart-booti-test.html), its real page and script
// over a simulated U-Boot. A Mirror whose storage doesn't fit the system that starts asks for recovery again about 20
// seconds after every start, so clearing that request must leave it at `u-boot=>`, where Kiln's Undo takes over.
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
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
    // any start: Android can't open its storage and asks for recovery again
    if (/^(boot|run|reset)/.test(line)) { this.request(); return ''; }
    return '';
  }
}

const $ = (id: string) => document.getElementById(id)!;
const click = (id: string) => { ($(id) as HTMLButtonElement).click(); };
const free = (id: string) => vi.waitFor(() => { expect(($(id) as HTMLButtonElement).disabled).toBe(false); }, { timeout: 15_000, interval: 20 });

it('clears a waiting request, stays at u-boot=>, says what comes next, and Kiln connects from there', async () => {
  const uboot = new Uboot();
  Object.defineProperty(navigator, 'serial', { configurable: true, value: { requestPort: async () => uboot } });
  const page = new DOMParser().parseFromString(PAGE, 'text/html');
  const scripts = [...page.querySelectorAll('script')];
  expect(scripts).toHaveLength(1);
  scripts[0]!.remove();
  document.replaceChild(document.importNode(page.documentElement, true), document.documentElement);
  new Function(scripts[0]!.textContent)();
  ($('paceInput') as HTMLInputElement).value = '1';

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
